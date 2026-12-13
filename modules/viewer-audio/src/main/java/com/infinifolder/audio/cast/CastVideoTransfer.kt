package com.infinifolder.audio.cast

import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.TimeUnit.SECONDS

/** Keeps a small amount of video in flight while the receiver drains the socket. */
internal object CastVideoTransfer {
    private const val CHUNK_BYTES = 128 * 1024
    private const val FIRST_CHUNK_BYTES = 32 * 1024
    private const val BUFFER_COUNT = 4

    data class Stats(val bytes: Long, val firstDataMs: Long, val maxReadMs: Long, val maxWriteMs: Long)

    private data class Block(val bytes: ByteArray? = null, val count: Int = 0,
        val readNs: Long = 0, val error: Exception? = null)

    fun copy(start: Long, length: Long?, output: OutputStream, active: () -> Boolean,
        progress: (Stats) -> Unit = {}, read: (position: Long, buffer: ByteArray, count: Int) -> Int): Stats {
        val free = ArrayBlockingQueue<ByteArray>(BUFFER_COUNT)
        repeat(BUFFER_COUNT) { free.add(ByteArray(CHUNK_BYTES)) }
        val ready = ArrayBlockingQueue<Block>(BUFFER_COUNT + 1)
        val started = System.nanoTime()
        val reader = Thread({
            try {
                var readBytes = 0L
                while (length == null || readBytes < length) {
                    if (!active()) throw InterruptedIOException("Cast stopped")
                    val buffer = free.take()
                    val limit = if (readBytes == 0L) FIRST_CHUNK_BYTES else buffer.size
                    val wanted = length?.let { minOf(limit.toLong(), it - readBytes).toInt() } ?: limit
                    val readStarted = System.nanoTime()
                    val count = read(start + readBytes, buffer, wanted)
                    val elapsed = System.nanoTime() - readStarted
                    if (count < 0 && length == null) break
                    if (count <= 0 || count > wanted) throw IOException("Cast source ended before its declared length")
                    ready.add(Block(buffer, count, elapsed))
                    readBytes += count
                }
                ready.add(Block())
            } catch (error: Exception) {
                ready.add(Block(error = error))
            }
        }, "CastVideoReadAhead").apply { isDaemon = true; start() }

        var sent = 0L
        var firstDataMs = 0L
        var maxReadNs = 0L
        var maxWriteNs = 0L
        var nextReport = started
        fun stats() = Stats(sent, firstDataMs, NANOSECONDS.toMillis(maxReadNs), NANOSECONDS.toMillis(maxWriteNs))
        try {
            while (true) {
                val block = ready.take()
                block.error?.let { throw it }
                val buffer = block.bytes ?: break
                if (!active()) throw InterruptedIOException("Cast stopped")
                val writeStarted = System.nanoTime()
                output.write(buffer, 0, block.count)
                output.flush()
                val now = System.nanoTime()
                if (sent == 0L) firstDataMs = NANOSECONDS.toMillis(now - started)
                maxWriteNs = maxOf(maxWriteNs, now - writeStarted)
                maxReadNs = maxOf(maxReadNs, block.readNs)
                sent += block.count
                free.add(buffer)
                if (now >= nextReport) {
                    progress(stats())
                    nextReport = now + SECONDS.toNanos(5)
                }
            }
        } finally {
            reader.interrupt()
        }
        return stats()
    }
}
