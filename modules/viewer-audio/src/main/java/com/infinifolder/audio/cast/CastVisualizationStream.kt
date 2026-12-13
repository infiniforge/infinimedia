package com.infinifolder.audio.cast

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import com.infinifolder.audio.cast.CastAacSegment.Companion.AAC_FRAMES
import com.infinifolder.audio.cast.CastAacSegment.Companion.timeUs
import com.infinifolder.viewer.AudioTrack
import com.infinifolder.viewer.FxPipelineSnapshot
import io.github.gretchycat.infinistream.PositionalReadable
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Adjust the number of rendered frames while keeping the AAC and HLS timelines fixed. */
internal class CastSegmentPacing {
    var framesPerSecond = 10
        private set
    var canSpareEncoderTime = false
        private set
    var needsAudioFallback = false
        private set
    private var slowSegments = 0

    fun record(encodingMs: Long) {
        canSpareEncoderTime = encodingMs <= 1_200L
        val deadline = if (framesPerSecond == 10) 1_480L else 1_600L
        slowSegments = if (encodingMs >= deadline) slowSegments + 1 else 0
        if (framesPerSecond == 10 && slowSegments >= 2) {
            framesPerSecond = 5
            slowSegments = 0
        } else if (framesPerSecond == 5 && slowSegments >= 3) {
            needsAudioFallback = true
        }
    }
}

/** A seekable, on-demand video rendition of one track. Only a few requested segments are kept. */
internal class CastVisualizationStream private constructor(
    private val pcm: AudioTranscoder.PreparedContinuousAudio,
    private val track: AudioTrack,
    @Volatile private var selection: () -> FxPipelineSnapshot,
    initiallyQueued: Boolean,
) : Closeable {
    private val frames = pcm.timeline.single().frameCount
    private val segmentCount = ((frames + SEGMENT_FRAMES - 1) / SEGMENT_FRAMES).toInt()
    private val lock = Any()
    private val cached = LinkedHashMap<Int, ByteArray>(10, .75f, true)
    private val pending = mutableMapOf<Int, FutureTask<ByteArray>>()
    private val pacing = CastSegmentPacing()
    // During preloading the current song has priority over speculative graphics.
    private var readAheadLimit = if (initiallyQueued) 1 else READ_AHEAD_SEGMENTS
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
        { work -> Thread(work, "CastVisualization").apply { isDaemon = true } })
    @Volatile private var closed = false
    private var renderer: CastFxRenderer? = null
    private var previousIndex = -2
    // Protected by lock. Only one speculative task runs ahead of receiver requests.
    private var latestRequest = -1
    val durationMs: Long get() = pcm.durationMs
    val analysisResource get() = pcm.resource

    val needsAudioFallback: Boolean get() = synchronized(lock) { pacing.needsAudioFallback }

    fun activate(next: () -> FxPipelineSnapshot) {
        selection = next
        synchronized(lock) {
            readAheadLimit = READ_AHEAD_SEGMENTS
            readAheadLocked()
        }
    }

    fun canWarmNext(positionMs: Long): Boolean = synchronized(lock) {
        val index = indexAt(positionMs)
        pacing.canSpareEncoderTime && (index + 1..minOf(index + 3, segmentCount - 1)).all { it in cached }
    }

    private fun indexAt(positionMs: Long): Int =
        (positionMs.coerceIn(0L, durationMs) * 48 / SEGMENT_FRAMES)
            .coerceAtMost((segmentCount - 1).toLong()).toInt()

    fun warm(positionMs: Long) { checkNotNull(segment(indexAt(positionMs))) }

    fun playlist(): ByteArray = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-PLAYLIST-TYPE:VOD\n")
        append("#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-INDEPENDENT-SEGMENTS\n")
        for (index in 0 until segmentCount) {
            val duration = minOf(SEGMENT_FRAMES.toLong(), frames - index.toLong() * SEGMENT_FRAMES) / 48_000.0
            append(String.format(Locale.ROOT, "#EXTINF:%.6f,\n%d.ts\n", duration, index))
        }
        append("#EXT-X-ENDLIST\n")
    }.toByteArray(Charsets.US_ASCII)

    fun segment(index: Int): ByteArray? {
        if (index !in 0 until segmentCount) return null
        val task = synchronized(lock) {
            check(!closed) { "Cast visualization stopped" }
            latestRequest = index
            cached[index]?.let { bytes ->
                readAheadLocked()
                return bytes
            }
            pending[index] ?: enqueueLocked(index)
        }
        return try { task.get(30, TimeUnit.SECONDS) }
        catch (error: ExecutionException) { throw IOException("Cannot encode Cast video segment $index", error.cause) }
        catch (error: TimeoutException) { throw IOException("Cast video segment $index timed out", error) }
    }

    private fun enqueueLocked(index: Int): FutureTask<ByteArray> {
        val task = FutureTask {
            var completed = false
            try {
                val started = android.os.SystemClock.elapsedRealtime()
                val fps = synchronized(lock) { pacing.framesPerSecond }
                val bytes = encode(index, fps)
                val elapsed = android.os.SystemClock.elapsedRealtime() - started
                synchronized(lock) {
                    if (!closed) {
                        if ((index + 1L) * SEGMENT_FRAMES <= frames) pacing.record(elapsed)
                        if (elapsed > SEGMENT_FRAMES / 48L || pacing.framesPerSecond != fps) {
                            com.infinifolder.storage.DiagnosticLog.record("cast.visualization.segment.slow",
                                "segment=$index encodingMs=$elapsed fps=$fps nextFps=${pacing.framesPerSecond}")
                        }
                        cached[index] = bytes
                        if (cached.size > 10) cached.remove(cached.keys.first())
                    }
                }
                completed = true
                bytes
            } finally {
                synchronized(lock) {
                    pending.remove(index)
                    if (completed) readAheadLocked()
                }
            }
        }
        worker.execute(task)
        pending[index] = task
        return task
    }

    private fun readAheadLocked() {
        if (closed || latestRequest < 0 || pending.isNotEmpty() || pacing.needsAudioFallback) return
        val next = (latestRequest + 1..minOf(latestRequest + readAheadLimit, segmentCount - 1))
            .firstOrNull { it !in cached } ?: return
        enqueueLocked(next)
    }

    private fun encode(index: Int, fps: Int): ByteArray {
        checkRunning()
        val offsetFrames = index.toLong() * SEGMENT_FRAMES
        val frameCount = minOf(SEGMENT_FRAMES.toLong(), frames - offsetFrames).toInt()
        val segment = CastAacSegment(offsetFrames, frameCount, frames)
        val playback = ByteArray(segment.pcmFrames * 4)
        pcm.resource.open().use { raw ->
            val source = raw as PositionalReadable
            var bytes = 0
            while (bytes < segment.sourceFrames * 4) {
                checkRunning()
                val read = source.readAt(44 + segment.sourceStart * 4 + bytes, playback,
                    segment.sourceOffset * 4 + bytes, segment.sourceFrames * 4 - bytes)
                if (read <= 0) throw IOException("Cast PCM ended before the segment")
                bytes += read
            }
        }
        val samples = mutableListOf<EncodedSample>()
        // Finish audio before opening the AVC codec. Priming and trailing
        // encoder frames stay outside the segment's published AAC timeline.
        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AAC_FRAMES * 4)
        }
        val audioUnits = arrayOfNulls<ByteArray>(segment.accessUnits)
        var remainingUnits = audioUnits.size
        Encoder(audioFormat, false) { sample ->
            segment.unitAt(sample.timeUs)?.let { unit ->
                if (audioUnits[unit] == null) remainingUnits--
                audioUnits[unit] = sample.bytes
            }
        }.use { audio ->
            for (frame in 0 until segment.pcmFrames step AAC_FRAMES) {
                audio.enqueue(playback, frame * 4, AAC_FRAMES * 4, timeUs(frame.toLong()), false)
            }
            audio.enqueue(playback, 0, 0, timeUs(segment.pcmFrames.toLong()), true)
            // Some encoders return EOS during enqueue's opportunistic drain.
            // Padding after the last published unit is never needed by the muxer.
            audio.drain(true) { remainingUnits == 0 }
        }
        audioUnits.forEachIndexed { index, unit ->
            samples += EncodedSample(false, timeUs(index.toLong() * AAC_FRAMES),
                checkNotNull(unit) { "Cast AAC encoder left a gap at access unit $index" })
        }

        val fx = renderer ?: CastFxRenderer(WIDTH, HEIGHT, track.artwork ?: track.directoryArtwork).also { renderer = it }
        val framesBetweenImages = 48_000 / fps
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 550_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        }
        val startUs = timeUs(offsetFrames)
        val pcmOffset = segment.bodyOffsetFrames * 4
        Encoder(videoFormat, true, samples::add).use { video ->
            fx.begin(checkNotNull(video.surface), previousIndex + 1 != index, selection())
            try {
                fx.analyze(playback, pcmOffset, offsetFrames, frameCount)
                for (first in 0 until frameCount step framesBetweenImages) {
                    checkRunning()
                    val positionUs = timeUs(first.toLong())
                    fx.draw(playback, pcmOffset + first * 4, startUs + positionUs, positionUs,
                        (offsetFrames + first) / 4_800, 1f / fps)
                    video.drain(false)
                }
                video.finish()
            } finally { fx.end() }
        }
        check(samples.any { it.video }) { "Cast encoder returned an empty video track" }
        val mux = CastTransportStream()
        samples.sortedWith(compareBy<EncodedSample>({ it.timeUs }, { !it.video })).forEach { sample ->
            if (sample.video) mux.video(sample.bytes, startUs + sample.timeUs)
            else mux.audio(sample.bytes, startUs + sample.timeUs)
        }
        previousIndex = index
        return mux.finish()
    }

    private fun checkRunning() {
        if (closed || Thread.currentThread().isInterrupted) throw InterruptedIOException("Cast visualization stopped")
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            pending.values.forEach { it.cancel(true) }
            pending.clear()
            cached.clear()
            worker.queue.clear()
            worker.execute {
                try { renderer?.close() } finally { pcm.close() }
            }
            worker.shutdown()
        }
    }

    private data class EncodedSample(val video: Boolean, val timeUs: Long, val bytes: ByteArray)

    private inner class Encoder(format: MediaFormat, private val video: Boolean,
        private val onSample: (EncodedSample) -> Unit) : Closeable {
        private val codec = MediaCodec.createEncoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        var surface: android.view.Surface? = null
            private set
        private val info = MediaCodec.BufferInfo()
        private var config = ByteArray(0)
        private var firstVideo = true
        private var outputEnded = false

        init {
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                if (video) surface = codec.createInputSurface()
                codec.start()
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }

        fun enqueue(raw: ByteArray, offset: Int, size: Int, timeUs: Long, end: Boolean) {
            val deadline = System.nanoTime() + 3_000_000_000L
            while (true) {
                checkRunning()
                val input = codec.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    checkNotNull(codec.getInputBuffer(input)).apply { clear(); put(raw, offset, size) }
                    codec.queueInputBuffer(input, 0, size, timeUs, if (end) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    drain(false)
                    return
                }
                drain(false)
                check(System.nanoTime() < deadline) { "Cast audio encoder timed out" }
            }
        }

        fun finish() {
            codec.signalEndOfInputStream()
            drain(true)
        }

        fun drain(waitForEnd: Boolean, complete: () -> Boolean = { false }) {
            val deadline = System.nanoTime() + 4_000_000_000L
            while (!outputEnded && !complete()) {
                checkRunning()
                when (val output = codec.dequeueOutputBuffer(info, if (waitForEnd) 10_000 else 0)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> if (!waitForEnd) return
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> if (video) {
                        val actual = codec.outputFormat
                        config = listOf("csd-0", "csd-1").mapNotNull { key ->
                            actual.getByteBuffer(key)?.duplicate()?.let { buffer ->
                                annexB(ByteArray(buffer.remaining()).also { buffer.get(it) })
                            }
                        }.fold(ByteArray(0)) { all, part -> all + part }
                    }
                    else -> if (output >= 0) {
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        try {
                            if (info.size > 0) read(output)
                        } finally { codec.releaseOutputBuffer(output, false) }
                        if (outputEnded || complete()) return
                    }
                }
                if (waitForEnd) check(System.nanoTime() < deadline) {
                    "Cast ${if (video) "AVC" else "AAC"} encoder did not finish the segment"
                }
            }
        }

        private fun read(output: Int) {
            val buffer = checkNotNull(codec.getOutputBuffer(output))
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            val data = ByteArray(info.size).also { buffer.get(it) }
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
            val payload = if (video) annexB(data) else data
            if (video && firstVideo) {
                check(info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) { "Cast segment did not start with a keyframe" }
                firstVideo = false
                onSample(EncodedSample(true, info.presentationTimeUs.coerceAtLeast(0), config + payload))
            } else onSample(EncodedSample(video, info.presentationTimeUs, payload))
        }

        override fun close() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            surface?.release()
        }
    }

    private fun annexB(data: ByteArray): ByteArray {
        if (data.size >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() &&
            (data[2] == 1.toByte() || (data[2] == 0.toByte() && data[3] == 1.toByte()))) return data
        val copy = data.clone()
        var offset = 0
        while (offset + 4 <= copy.size) {
            val length = ((copy[offset].toInt() and 255) shl 24) or ((copy[offset + 1].toInt() and 255) shl 16) or
                ((copy[offset + 2].toInt() and 255) shl 8) or (copy[offset + 3].toInt() and 255)
            require(length in 1..(copy.size - offset - 4)) { "Invalid AVC access unit from the Cast encoder" }
            copy[offset] = 0; copy[offset + 1] = 0; copy[offset + 2] = 0; copy[offset + 3] = 1
            offset += length + 4
        }
        require(offset == copy.size) { "Truncated AVC access unit" }
        return copy
    }

    companion object {
        private const val WIDTH = 384
        private const val HEIGHT = 216
        private const val SEGMENT_FRAMES = 76_800 // 1.6 seconds and 75 AAC access units.
        private const val READ_AHEAD_SEGMENTS = 4

        fun prepare(context: Context, track: AudioTrack, selection: () -> FxPipelineSnapshot,
            initiallyQueued: Boolean, cancelled: () -> Boolean): CastVisualizationStream {
            val pcm = AudioTranscoder.openContinuous(context, listOf(track), cancelled)
            val stream = CastVisualizationStream(pcm, track, selection, initiallyQueued)
            try {
                if (cancelled()) throw InterruptedIOException("Cast visualization canceled")
                return stream
            } catch (failure: Throwable) {
                stream.close()
                throw failure
            }
        }
    }
}
