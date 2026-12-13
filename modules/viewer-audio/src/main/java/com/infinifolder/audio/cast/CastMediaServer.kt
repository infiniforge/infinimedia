package com.infinifolder.audio.cast

import android.content.Context
import com.infinifolder.viewer.AudioTrack
import io.github.gretchycat.infinistream.PositionalReadable
import io.github.gretchycat.infinistream.SourceResource
import io.github.gretchycat.infinistream.ByteSource
import io.github.gretchycat.infinistream.Capability
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import java.util.concurrent.ExecutionException
import java.util.concurrent.CancellationException
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/** Serves the selected tracks to the Cast receiver over the local network. */
class CastMediaServer(private val context: Context,
    private val onVisualizationFailure: (String) -> Unit = {}) {
    private var socket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private var preparationExecutor: ExecutorService? = null
    private val running = AtomicBoolean(false)
    private val trackLock = Any()
    private val tracks = ConcurrentHashMap<String, AudioTrack>()
    private val sources = LinkedHashMap<String, SourceOwner>(4,0.75f,true)
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val visualizations = ConcurrentHashMap<String, CastVisualizationStream>()

    @Synchronized fun start(): Boolean {
        if (running.get()) return true
        return try {
            val listener = ServerSocket(0)
            socket = listener
            val workers = ThreadPoolExecutor(4,4,0,TimeUnit.MILLISECONDS,ArrayBlockingQueue<Runnable>(16))
            executor = workers
            preparationExecutor = ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
                ArrayBlockingQueue<Runnable>(4))
            running.set(true)
            Thread({
                while (running.get()) {
                    try {
                        val client = listener.accept()
                        clients.add(client)
                        if (!running.get()) { clients.remove(client); client.close(); continue }
                        try { workers.execute {
                            try { handle(client) }
                            catch (error: Exception) { android.util.Log.w("CastMediaServer","Client closed or failed",error) }
                        } }
                        catch (_: java.util.concurrent.RejectedExecutionException) { clients.remove(client); client.close() }
                    }
                    catch (_: Exception) { break }
                }
            }, "CastMediaServer").apply { isDaemon = true; start() }
            true
        } catch (e: Exception) {
            android.util.Log.w("CastMediaServer", "Cannot start server", e)
            false
        }
    }
    @Synchronized fun stop() {
        running.set(false)
        runCatching { socket?.close() }
        socket = null
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        executor?.shutdownNow()
        executor = null
        preparationExecutor?.shutdownNow()
        preparationExecutor = null
        val retired = synchronized(trackLock) { sources.values.toList().also { sources.clear(); tracks.clear() } }
        retired.forEach { it.retire() }
        visualizations.values.forEach { it.close() }
        visualizations.clear()
    }

    internal fun prepareVisualization(track: AudioTrack, positionMs: Long,
        settings: () -> com.infinifolder.viewer.FxPipelineSnapshot, cancelled: () -> Boolean,
        initiallyQueued: Boolean = false,
        complete: (Result<CastVisualizationStream>) -> Unit): Future<*>? {
        val workers = preparationExecutor ?: return null
        val task = FutureTask {
            var stream: CastVisualizationStream? = null
            try {
                stream = CastVisualizationStream.prepare(context, track, settings, initiallyQueued) {
                    !running.get() || cancelled() || Thread.currentThread().isInterrupted
                }
                stream.warm(positionMs)
                if (!running.get() || cancelled()) throw InterruptedIOException("Cast visualization superseded")
                complete(Result.success(stream))
                stream = null
            } catch (error: Exception) {
                complete(Result.failure(error))
            } finally { stream?.close() }
        }
        return try { workers.execute(task); task }
        catch (_: java.util.concurrent.RejectedExecutionException) { null }
    }

    @Synchronized
    internal fun registerVisualization(stream: CastVisualizationStream): String? {
        val ip = localAddress() ?: return null
        val port = socket?.localPort?.takeIf { running.get() } ?: return null
        val token = UUID.randomUUID().toString()
        visualizations[token] = stream
        return "http://${ip.hostAddress}:$port/$token/visual.m3u8"
    }

    private fun visualizationToken(url: String): String? =
        url.removeSuffix("/visual.m3u8").takeIf { it != url }?.substringAfterLast('/')

    internal fun activateVisualization(url: String, selection: () -> com.infinifolder.viewer.FxPipelineSnapshot) {
        visualizationToken(url)?.let { visualizations[it]?.activate(selection) }
    }

    internal fun canWarmNextVisualization(activeUrl: String, positionMs: Long): Boolean =
        visualizationToken(activeUrl)?.let { visualizations[it]?.canWarmNext(positionMs) } ?: true

    fun getStreamUrl(track: AudioTrack): String? {
        val ip = localAddress() ?: return null
        val token = UUID.randomUUID().toString()
        val port = socket?.localPort?.takeIf { running.get() } ?: return null
        synchronized(trackLock) {
            if (!running.get()) return null
            tracks[token] = track
            sources[token] = TrackSource(context, track) { !running.get() }
        }
        return "http://${ip.hostAddress}:$port/$token"
    }

    internal fun prepareContinuous(tracks: List<AudioTrack>, cancelled: () -> Boolean,
        complete: (Result<AudioTranscoder.PreparedContinuousAudio>) -> Unit): Future<*>? {
        val workers = preparationExecutor ?: return null
        val task = FutureTask {
            try {
                val prepared = AudioTranscoder.openContinuous(context, tracks) {
                    !running.get() || cancelled() || Thread.currentThread().isInterrupted
                }
                if (!running.get() || cancelled()) { prepared.close(); throw InterruptedIOException("Continuous Cast request was superseded") }
                complete(Result.success(prepared))
            } catch (error: Throwable) {
                complete(Result.failure(error))
            }
        }
        return try { workers.execute(task); task }
        catch (_: java.util.concurrent.RejectedExecutionException) { null }
    }

    internal fun registerContinuous(prepared: AudioTranscoder.PreparedContinuousAudio): String? {
        val first = prepared.timeline.firstOrNull()?.track ?: run { prepared.close(); return null }
        val ip = localAddress() ?: run { prepared.close(); return null }
        val port = socket?.localPort?.takeIf { running.get() } ?: run { prepared.close(); return null }
        val token = UUID.randomUUID().toString()
        synchronized(trackLock) {
            if (!running.get()) { prepared.close(); return null }
            tracks[token] = first
            sources[token] = ContinuousSourceOwner(prepared)
        }
        return "http://${ip.hostAddress}:$port/$token"
    }

    fun retire(url: String?) {
        if (url.isNullOrBlank()) return
        visualizationToken(url)?.let { token -> visualizations.remove(token)?.close(); return }
        val token = url.substringAfterLast('/')
        val owner = synchronized(trackLock) { sources.remove(token).also { tracks.remove(token) } }
        owner?.retire()
    }

    /** Return a leased view of the continuous PCM stream for on-device visualization. */
    fun analysisResource(url: String?): SourceResource? {
        if (url.isNullOrBlank()) return null
        visualizationToken(url)?.let { return visualizations[it]?.analysisResource }
        val token = url.substringAfterLast('/')
        val owner = synchronized(trackLock) { sources[token] } ?: return null
        return owner.analysisResource()
    }

    /** Prepare the next item and keep its seekable prefix for the receiver's first GET. */
    fun prepareNext(url: String) {
        val token = url.substringAfterLast('/')
        val workers = preparationExecutor ?: return
        try {
            workers.execute {
                val source = synchronized(trackLock) { sources[token] as? TrackSource } ?: return@execute
                try {
                    source.warm()
                } catch (error: Exception) {
                    synchronized(trackLock) { if (sources[token] === source) sources.remove(token) }
                    source.retire()
                    com.infinifolder.storage.DiagnosticLog.record("cast.queue.prepare.failed", error = error)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The receiver can still request the item on demand.
        }
    }

    private fun localAddress(): InetAddress? = try {
        val addresses = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .sortedByDescending { it.name.contains("wlan", true) }
            .flatMap { it.inetAddresses.toList() }
        addresses.firstOrNull { it is Inet4Address && it.isSiteLocalAddress && !it.isLoopbackAddress }
    } catch (_: Exception) { null }

    private fun handle(client: Socket) {
        var requestMethod = "unknown"
        var requestRange: String? = null
        var requestName: String? = null
        try { client.use { s ->
            val output = BufferedOutputStream(s.getOutputStream())
            var responseStarted = false
            try {
                s.soTimeout = 15000
                val input = BufferedInputStream(s.getInputStream())
                var headerBytes = 0
                fun readLine(): String? {
                    val line = ByteArrayOutputStream(128)
                    while (true) {
                        val byte = input.read()
                        if (byte < 0) { if (line.size() == 0) return null; throw IOException("Truncated HTTP headers") }
                        if (++headerBytes > 65536 || line.size() >= 8192) throw IOException("HTTP headers exceed limit")
                        if (byte == 10) return line.toString("US-ASCII").removeSuffix("\r")
                        line.write(byte)
                    }
                }
                val parts = (readLine() ?: return).split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                requestMethod = method
                var range: String? = null
                while (true) {
                    val line = readLine() ?: throw IOException("Truncated HTTP headers")
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
                }
                requestRange = range
                val token = parts[1].substringBefore('?').removePrefix("/")
                if ('/' in token) {
                    val stream = visualizations[token.substringBefore('/')]
                    if (stream == null) { error(output, 404, "Not Found"); return }
                    serveVisualization(output, stream, token.substringBefore('/'), token.substringAfter('/'), method, range)
                    return
                }
                if (method != "GET" && method != "HEAD") { error(output, 405, "Method Not Allowed"); return }
                val track = tracks[token]
                if (track == null) { error(output,404,"Not Found"); return }
                requestName = track.fileName
                com.infinifolder.storage.DiagnosticLog.record(
                    "cast.http.request",
                    "file=${track.fileName} method=$method range=${range ?: "full"}"
                )
                val acquire = synchronized(trackLock) {
                    if (!running.get() || tracks[token] !== track) throw InterruptedIOException("Cast source retired")
                    val selected = sources[token] ?: TrackSource(context,track) { !running.get() }.also { sources[token]=it }
                    // Pin before eviction can retire the entry. Preparation runs
                    // outside the cache lock; another range can use its own view.
                    val reservation = selected.reserve()
                    val retryable = {
                        try { reservation() }
                        catch (error: Exception) {
                            synchronized(trackLock) { if (sources[token] === selected) sources.remove(token) }
                            selected.retire()
                            throw error
                        }
                    }
                    retryable
                }
                acquire().use { lease ->
                    val metadata = lease.resource.metadata
                    val size = metadata.length
                    val mime = metadata.content.mimeType ?: throw IOException("Cast content type is unknown")
                    val seekable = size != null && Capability.POSITIONAL_READ in metadata.capabilities
                    com.infinifolder.storage.DiagnosticLog.record("cast.http.source",
                        "file=${track.fileName} mime=$mime bytes=$size seekable=$seekable")
                    responseStarted = true
                    val bounds = if (seekable) {
                        writeHeaders(output, mime, checkNotNull(size), range) ?: return
                    } else {
                        // Ignoring a Range on a pipe is valid HTTP. Replaying to a
                        // distant offset would delay startup by the whole prefix.
                        val length = size?.let { "Content-Length: $it\r\n" }.orEmpty()
                        output.write(("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\n" +
                            "Access-Control-Allow-Origin: *\r\nAccept-Ranges: none\r\n" +
                            "${length}Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                        null
                    }
                    output.flush()
                    var sent = 0L
                    if (method == "GET") lease.resource.open().use { source ->
                        val positional = if (seekable) source as? PositionalReadable
                            ?: throw IOException("Cast source lost positional access") else null
                        val start = bounds?.first ?: 0L
                        val count = if (size == 0L) 0L else bounds?.let { it.last - it.first + 1 } ?: size
                        if (mime.startsWith("video/")) {
                            val transfer = CastVideoTransfer.copy(start, count, output, running::get, progress = {
                                com.infinifolder.storage.DiagnosticLog.record("cast.video.transfer",
                                    "file=${track.fileName} start=$start bytes=${it.bytes} firstDataMs=${it.firstDataMs} " +
                                        "maxReadMs=${it.maxReadMs} maxWriteMs=${it.maxWriteMs}")
                            }) { position, buffer, wanted ->
                                if (positional != null) lease.readAt(positional, position, buffer, wanted)
                                else source.read(buffer, 0, wanted)
                            }
                            sent = transfer.bytes
                        } else {
                            val buffer = ByteArray(65536)
                            while (count == null || sent < count) {
                                if (!running.get() || Thread.currentThread().isInterrupted)
                                    throw InterruptedIOException("Cast stopped")
                                val wanted = count?.let { minOf(buffer.size.toLong(), it - sent).toInt() } ?: buffer.size
                                val read = if (positional != null) lease.readAt(positional, start + sent, buffer, wanted)
                                    else source.read(buffer, 0, wanted)
                                if (read < 0 && count == null) break
                                if (read <= 0 || read > wanted) throw IOException("Cast source ended before its declared length")
                                output.write(buffer, 0, read)
                                sent += read
                                if (sent == read.toLong()) output.flush()
                            }
                        }
                        output.flush()
                    }
                    com.infinifolder.storage.DiagnosticLog.record("cast.http.complete",
                        "file=${track.fileName} method=$method range=${range ?: "full"} bytes=$sent")
                }
            } catch (e: Exception) {
                if (e is java.net.SocketException && (e.message?.contains("Broken pipe", true) == true ||
                        e.message?.contains("Connection reset", true) == true || !running.get())) {
                    com.infinifolder.storage.DiagnosticLog.record("cast.http.disconnected", "method=$requestMethod")
                    return
                }
                if (!responseStarted) runCatching { error(output,500,"Stream Failed") }
                android.util.Log.w("CastMediaServer", "Stream request failed", e)
                com.infinifolder.storage.DiagnosticLog.record(
                    "cast.http.failed",
                    "file=${requestName ?: "unknown"} method=$requestMethod range=${requestRange ?: "full"}",
                    e
                )
            }
        } } finally { clients.remove(client) }
    }
    private fun serveVisualization(output: OutputStream, stream: CastVisualizationStream,
        token: String, file: String, method: String, range: String?) {
        if (method == "OPTIONS") {
            output.write(("HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nAccess-Control-Allow-Headers: Range\r\n" +
                "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
            output.flush()
            return
        }
        if (method != "GET" && method != "HEAD") { error(output, 405, "Method Not Allowed"); return }
        val mime: String
        val bytes = if (file == "visual.m3u8") {
            mime = "application/vnd.apple.mpegurl"
            stream.playlist()
        } else {
            mime = "video/mp2t"
            val index = file.removeSuffix(".ts").takeIf { file.endsWith(".ts") }?.toIntOrNull()
            try {
                index?.let(stream::segment) ?: run { error(output, 404, "Not Found"); return }
            } catch (failure: IOException) {
                if (running.get() && visualizations[token] === stream) onVisualizationFailure(token)
                throw failure
            }
        }
        val bounds = writeHeaders(output, mime, bytes.size.toLong(), range) ?: return
        if (method == "GET") output.write(bytes, bounds.first.toInt(), (bounds.last - bounds.first + 1).toInt())
        output.flush()
        if (method == "GET" && file.endsWith(".ts") && stream.needsAudioFallback && visualizations[token] === stream) {
            onVisualizationFailure(token)
        }
    }

    private fun writeHeaders(output: OutputStream, mime: String, size: Long, header: String?): LongRange? {
        val bounds = parseRange(header, size)
        if (bounds == null) {
            output.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            output.flush(); return null
        }
        val partial = header != null
        val length = if (size == 0L) 0 else bounds.last - bounds.first + 1
        val contentRange = if (partial) "Content-Range: bytes ${bounds.first}-${bounds.last}/$size\r\n" else ""
        output.write(("HTTP/1.1 ${if (partial) "206 Partial Content" else "200 OK"}\r\nContent-Type: $mime\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Expose-Headers: Content-Length, Content-Range\r\nAccept-Ranges: bytes\r\nContent-Length: $length\r\n${contentRange}Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
        return bounds
    }
    private fun error(output: OutputStream, code: Int, message: String) {
        output.write("HTTP/1.1 $code $message\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); output.flush()
    }
}

/** Copy only bytes already cached at this offset. The caller reads any remainder from the source. */
internal fun copyCastPrefix(prefix: ByteArray?, position: Long, buffer: ByteArray, wanted: Int): Int {
    if (prefix == null || position < 0 || position >= prefix.size) return 0
    val count = minOf(wanted, prefix.size - position.toInt())
    prefix.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
    return count
}

private class SourceLease(val resource: SourceResource, private val release: () -> Unit,
    private val prefix: () -> ByteArray? = { null }) : Closeable {
    fun readAt(source: PositionalReadable, position: Long, buffer: ByteArray, wanted: Int): Int {
        val cached = copyCastPrefix(prefix(), position, buffer, wanted)
        return if (cached > 0) cached else source.readAt(position, buffer, 0, wanted)
    }

    private val closed = AtomicBoolean(false)
    override fun close() { if (closed.compareAndSet(false, true)) release() }
}

private interface SourceOwner {
    fun reserve(): () -> SourceLease
    fun analysisResource(): SourceResource? = null
    fun retire()
}

/** One preparation per cached URL. Active requests retain evicted owners until they finish. */
private class TrackSource(context: Context, track: AudioTrack, private val serverStopped: () -> Boolean) : SourceOwner {
    private val lock = Any()
    private val retired = AtomicBoolean(false)
    private var active = 0
    private var prepared: AudioTranscoder.PreparedAudio? = null
    @Volatile private var prefix: ByteArray? = null
    private val work = FutureTask<AudioTranscoder.PreparedAudio> {
        val result = AudioTranscoder.open(context,track) {
            serverStopped() || (retired.get() && synchronized(lock) { active == 0 })
        }
        val keep = synchronized(lock) {
            if (serverStopped() || (retired.get() && active == 0)) false else { prepared=result; true }
        }
        if (!keep) { result.close(); throw InterruptedIOException("Cast source retired") }
        result
    }

    override fun reserve(): () -> SourceLease {
        synchronized(lock) {
            if (retired.get() || serverStopped()) throw InterruptedIOException("Cast source retired")
            active++
        }
        return ::acquireReserved
    }

    fun warm() {
        reserve().invoke().use { lease ->
            val metadata = lease.resource.metadata
            val size = minOf(metadata.length ?: 0L, 256L * 1024L).toInt()
            if (size <= 0 || Capability.POSITIONAL_READ !in metadata.capabilities || prefix != null) return
            lease.resource.open().use { opened ->
                val source = opened as? PositionalReadable ?: return
                val bytes = ByteArray(size)
                var filled = 0
                while (filled < size && !retired.get() && !serverStopped()) {
                    val read = source.readAt(filled.toLong(), bytes, filled, size - filled)
                    if (read <= 0 || read > size - filled) break
                    filled += read
                }
                if (filled > 0 && !retired.get()) prefix = if (filled == size) bytes else bytes.copyOf(filled)
            }
        }
    }

    /** Analyzer and receiver share the same prepared source, avoiding a second full decode. */
    override fun analysisResource(): SourceResource = object : SourceResource {
        override val metadata get() = preparedSource().metadata

        override fun open(): ByteSource {
            val lease = reserve().invoke()
            var source: ByteSource? = null
            try {
                if (Capability.POSITIONAL_READ !in lease.resource.metadata.capabilities)
                    throw IOException("Cast analysis source is not positional")
                val opened = lease.resource.open()
                source = opened
                val positional = opened as? PositionalReadable
                    ?: throw IOException("Cast analysis source is not positional")
                val closeOnce = AtomicBoolean(false)
                return object : ByteSource, PositionalReadable {
                    override val metadata = opened.metadata
                    override fun read(buffer: ByteArray, offset: Int, length: Int) =
                        opened.read(buffer, offset, length)
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int) =
                        positional.readAt(position, buffer, offset, length)
                    override fun close() {
                        if (closeOnce.compareAndSet(false, true)) {
                            try { opened.close() } finally { lease.close() }
                        }
                    }
                }
            } catch (error: Throwable) {
                runCatching { source?.close() }
                lease.close()
                throw error
            }
        }
    }

    private fun preparedSource(): SourceResource {
        work.run()
        return try {
            work.get().resource
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Cast analysis preparation interrupted").also { it.initCause(error) }
        } catch (error: ExecutionException) {
            throw IOException("Cannot prepare Cast analysis source", error.cause)
        }
    }

    private fun acquireReserved(): SourceLease {
        try {
            work.run()
            val result = work.get()
            if (serverStopped()) throw InterruptedIOException("Cast stopped")
            return SourceLease(result.resource, ::release) { prefix }
        } catch (error: Exception) {
            release()
            if (error is InterruptedException) Thread.currentThread().interrupt()
            when (error) {
                is InterruptedException, is CancellationException -> throw InterruptedIOException("Cast preparation cancelled").also { it.initCause(error) }
                is ExecutionException -> throw IOException("Cannot prepare Cast source",error.cause)
                else -> throw error
            }
        }
    }

    override fun retire() {
        retired.set(true)
        prefix = null
        if (serverStopped() || synchronized(lock) { active == 0 }) work.cancel(true)
        closeIfIdle()
    }
    private fun release() { synchronized(lock) { active-- }; closeIfIdle() }
    private fun closeIfIdle() {
        val closing = synchronized(lock) {
            if (retired.get() && active == 0) prepared.also { prepared=null } else null
        }
        runCatching { closing?.close() }.onFailure { android.util.Log.w("CastMediaServer","Source close failed",it) }
    }
}

/** Holds a prepared virtual playlist source while HTTP range requests are active. */
private class ContinuousSourceOwner(private val prepared: AudioTranscoder.PreparedContinuousAudio) : SourceOwner {
    private val lock = Any()
    private val retired = AtomicBoolean(false)
    private var active = 0
    private var closed = false

    override fun analysisResource(): SourceResource = object : SourceResource {
        override val metadata get() = prepared.resource.metadata

        override fun open(): ByteSource {
            val lease = reserve().invoke()
            var source: ByteSource? = null
            try {
                if (Capability.POSITIONAL_READ !in lease.resource.metadata.capabilities)
                    throw IOException("Cast analysis source is not positional")
                val opened = lease.resource.open()
                source = opened
                val positional = opened as? PositionalReadable
                    ?: throw IOException("Continuous Cast analysis source is not positional")
                val closeOnce = AtomicBoolean(false)
                return object : ByteSource, PositionalReadable {
                    override val metadata = opened.metadata
                    override fun read(buffer: ByteArray, offset: Int, length: Int) =
                        opened.read(buffer, offset, length)
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int) =
                        positional.readAt(position, buffer, offset, length)
                    override fun close() {
                        if (closeOnce.compareAndSet(false, true)) {
                            try { opened.close() } finally { lease.close() }
                        }
                    }
                }
            } catch (error: Throwable) {
                runCatching { source?.close() }
                lease.close()
                throw error
            }
        }
    }

    override fun reserve(): () -> SourceLease {
        synchronized(lock) {
            if (retired.get() || closed) throw InterruptedIOException("Continuous Cast source retired")
            active++
        }
        return {
            synchronized(lock) {
                if (closed) { active--; throw InterruptedIOException("Continuous Cast source retired") }
                SourceLease(prepared.resource, ::release)
            }
        }
    }

    override fun retire() {
        retired.set(true)
        closeIfIdle()
    }

    private fun release() {
        synchronized(lock) { active-- }
        closeIfIdle()
    }

    private fun closeIfIdle() {
        val shouldClose = synchronized(lock) {
            if (retired.get() && active == 0 && !closed) { closed = true; true } else false
        }
        if (shouldClose) runCatching { prepared.close() }
    }
}

internal fun parseRange(header: String?, size: Long): LongRange? {
    if (header == null) return 0L..(size - 1)
    if (size <= 0 || !header.startsWith("bytes=") || header.contains(',')) return null
    val pair = header.removePrefix("bytes=").split('-')
    if (pair.size != 2) return null
    if (pair[0].isEmpty()) {
        val suffix = pair[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
        return (size - minOf(suffix, size))..(size - 1)
    }
    val start = pair[0].toLongOrNull()?.takeIf { it >= 0 && it < size } ?: return null
    val end = if (pair[1].isEmpty()) size - 1 else pair[1].toLongOrNull() ?: return null
    if (end < start) return null
    return start..minOf(end, size - 1)
}
