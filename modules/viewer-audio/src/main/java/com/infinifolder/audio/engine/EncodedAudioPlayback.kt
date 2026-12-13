package com.infinifolder.audio.engine

import android.media.MediaDataSource
import android.media.MediaPlayer
import io.github.gretchycat.infinistream.ByteSource
import io.github.gretchycat.infinistream.Capability
import io.github.gretchycat.infinistream.PositionalReadable
import io.github.gretchycat.infinistream.SourceResource
import io.github.gretchycat.infinivideo.VideoStreamServer
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Native playback edge for formats that can start without planning an exact PCM timeline. */
internal object EncodedAudioPlayback {
    private val extensions = setOf("mp3", "aac", "m4a", "m4b", "m4r", "ogg", "oga", "opus", "flac", "wav", "wave")

    fun supports(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in extensions

    interface Lease : Closeable {
        val bytesRead: Long
    }

    fun attach(player: MediaPlayer, resource: SourceResource): Lease {
        if (Capability.POSITIONAL_READ in resource.metadata.capabilities && resource.metadata.length != null) {
            val dataSource = PositionalSource(resource.open())
            try {
                player.setDataSource(dataSource)
                return dataSource
            } catch (error: Throwable) {
                runCatching { dataSource.close() }.onFailure(error::addSuppressed)
                throw error
            }
        }
        val transport = openSequentialTransport(resource)
        try {
            player.setDataSource(transport.url)
            return object : Lease {
                override val bytesRead get() = transport.bytesRead
                override fun close() = transport.close()
            }
        } catch (error: Throwable) {
            transport.close()
            throw error
        }
    }

    internal fun openSequentialTransport(resource: SourceResource): VideoStreamServer {
        // A pipe cannot seek. Advertising ranges would let probes read a remote
        // file all the way to its tail before returning the first playable bytes.
        val sequential = object : SourceResource by resource {
            override val metadata = resource.metadata.copy(capabilities = setOf(Capability.READ))
        }
        return VideoStreamServer(sequential)
    }

    private class PositionalSource(private val source: ByteSource) : MediaDataSource(), Lease {
        private val readCount = AtomicLong()
        private val closed = AtomicBoolean()
        private val positional = source as? PositionalReadable
        override val bytesRead get() = readCount.get()

        override fun getSize(): Long = source.metadata.length ?: -1L

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
            (positional ?: throw IOException("Audio provider lost positional access"))
                .readAt(position, buffer, offset, size).also { if (it > 0) readCount.addAndGet(it.toLong()) }

        override fun close() { if (closed.compareAndSet(false, true)) source.close() }
    }
}
