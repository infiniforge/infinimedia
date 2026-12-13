package com.infinifolder.viewer

import com.infinifolder.audio.AudioPreparationRequiredException
import com.infinifolder.audio.engine.EncodedAudioPlayback
import io.github.gretchycat.infinistream.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AudioPlaybackInputTest {
    @get:Rule val temporary = TemporaryFolder()
    private class Input(private val length: Long? = 6) : ByteSource, PositionalReadable {
        override val metadata = StreamMetadata(name = "song.flac", length = length,
            provenance = Provenance(source = "sftp:test/song.flac"), warnings = listOf("hint"))
        var closed = 0
        var reads = 0
        override fun read(buffer: ByteArray, offset: Int, length: Int) = readAt(0, buffer, offset, length)
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            reads++; val n = minOf(length, 6 - position.toInt())
            "abcdef".toByteArray().copyInto(buffer, offset, position.toInt(), position.toInt() + n)
            return n
        }
        override fun close() { closed++ }
    }
    @Test fun positionalPlaybackKeepsOneOwnerAndNeverStagesTheEncodedSource() {
        val input = Input()
        val session = AudioPlaybackInput.select(input, { error("Unexpected staging") }, { resource ->
            resource.open().use { view -> (view as PositionalReadable).readAt(2, ByteArray(1)) }; false
        })
        assertNull(session.file); assertEquals("positional-source", session.access)
        assertEquals("sftp:test/song.flac", session.resource.metadata.provenance.source)
        assertEquals(listOf("hint"), session.resource.metadata.warnings)
        assertEquals(1, input.reads); assertEquals(0, input.closed)
        val a = session.resource.open(); val b = session.resource.open(); a.close()
        assertEquals(1, b.read(ByteArray(1))); assertEquals(0, input.closed)
        val snapshot = session.metadata
        session.close(); session.close(); assertEquals(1, input.closed)
        assertSame(snapshot, session.metadata)
        assertThrows(IOException::class.java) { b.read(ByteArray(1)) }
        assertThrows(IOException::class.java) { session.resource }
    }
    @Test fun remotePlaybackSharesReadAheadAcrossParserAndDecoderViews() {
        val blockSize = 64 * 1024
        val bytes = ByteArray(blockSize * 2 + 7) { (it % 251).toByte() }
        val ranges = mutableListOf<Pair<Long, Int>>()
        var closes = 0
        val input = object : ByteSource, PositionalReadable {
            override val metadata = StreamMetadata(length = bytes.size.toLong())
            override fun read(buffer: ByteArray, offset: Int, length: Int) = error("Use range reads")
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                ranges += position to length
                val start = position.toInt()
                bytes.copyInto(buffer, offset, start, start + length)
                return length
            }
            override fun close() { closes++ }
        }
        AudioPlaybackInput.select(input, { error("Unexpected staging") }, { resource ->
            resource.open().use { assertEquals(4, (it as PositionalReadable).readAt(12, ByteArray(4))) }
            false
        }, remotePlayback = true).use { playback ->
            playback.resource.open().use { view ->
                val positional = view as PositionalReadable
                val sample = ByteArray(8)
                assertEquals(8, positional.readAt(100, sample))
                assertArrayEquals(bytes.copyOfRange(100, 108), sample)
                assertEquals(8, positional.readAt(blockSize.toLong() - 4, sample))
                assertArrayEquals(bytes.copyOfRange(blockSize - 4, blockSize + 4), sample)
                assertEquals(7, positional.readAt(2L * blockSize, sample))
                assertEquals(-1, positional.readAt(bytes.size.toLong(), sample))
            }
            assertEquals(listOf(0L to blockSize, blockSize.toLong() to blockSize, 2L * blockSize to 7), ranges)
        }
        assertEquals(1, closes)
    }

    @Test fun remoteMp4AacDecodesThroughTheLastFrameWithoutSwitchingDecoders() {
        val fixture = File(System.getProperty("infini.audio.fixtures"), "c_major_piano.m4a")
        val scratch = temporary.newFile()
        AudioPlaybackInput.select(FileSourceResource(fixture).open(), { error("Unexpected staging") },
            { false }, fixture.name, remotePlayback = true).use { playback ->
            playback.openWaveSource(scratch, reportDiagnostics = false).use { pcm ->
                assertEquals("Portable.AAC", pcm.preparation.decoder)
                assertTrue(pcm.progressive)
                val length = requireNotNull(pcm.metadata.length)
                val tail = ByteArray(32)
                assertEquals(tail.size, pcm.readAt(length - tail.size, tail, 0, tail.size))
                assertEquals(-1, pcm.readAt(length, tail, 0, tail.size))
                assertTrue(pcm.progressive)
            }
        }
    }

    @Test fun sequentialSourceStagesAndKeepsTheFileLeaseUntilClosed() {
        var sourceClosed = 0; var staged = 0; var leaseClosed = 0
        val source = object : ByteSource {
            override val metadata = StreamMetadata()
            override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
            override fun close() { sourceClosed++ }
        }
        val file = temporary.newFile("audio.mp3")
        AudioPlaybackInput.select(source, {
            staged++; assertEquals(1, sourceClosed)
            MediaSourceAdapter.StagedSource(file, Closeable { leaseClosed++ })
        }, { error("Cannot probe sequential source as positional") }).use { session ->
            assertEquals(file, session.file); assertEquals("file", session.access)
            assertEquals(0, leaseClosed)
        }
        assertEquals(1, staged); assertEquals(1, leaseClosed)
    }
    @Test fun streamingAudioCanReadItsFirstDataWhileTheRestOfTheFileIsUnavailable() {
        val probe = Input(null)
        val firstBytes = "first audio bytes".toByteArray()
        val release = CountDownLatch(1)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val resource = object : SourceResource {
            override val metadata = StreamMetadata(name = "track.mp3", length = 1_000_000,
                capabilities = setOf(Capability.READ, Capability.REOPEN))
            override fun open(): ByteSource {
                val description = metadata
                return object : ByteSource {
                    override val metadata = description
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (reads.incrementAndGet() == 1) {
                            firstBytes.copyInto(buffer, offset)
                            return firstBytes.size
                        }
                        release.await(4, TimeUnit.SECONDS)
                        return -1
                    }
                    override fun close() { release.countDown() }
                }
            }
        }
        AudioPlaybackInput.select(probe, { error("Streaming audio must not stage") },
            { error("Sequential input cannot be probed") }, "track.mp3", streaming = { resource }).use { playback ->
            assertEquals("sequential-source", playback.access)
            assertEquals(1, probe.closed)
            assertThrows(AudioPreparationRequiredException::class.java) {
                playback.openWaveSource(temporary.newFile(), allowFullPreparation = false)
            }
            assertEquals(0, reads.get())
            EncodedAudioPlayback.openSequentialTransport(playback.resource).use { server ->
                val connection = URL(server.url).openConnection() as HttpURLConnection
                connection.connectTimeout = 2000
                connection.readTimeout = 2000
                // Simulate a probe that could otherwise make the provider replay the entire prefix.
                connection.setRequestProperty("Range", "bytes=999000-")
                try {
                    assertEquals(200, connection.responseCode)
                    assertEquals("none", connection.getHeaderField("Accept-Ranges"))
                    val result = ByteArray(firstBytes.size)
                    DataInputStream(connection.inputStream).readFully(result)
                    assertArrayEquals(firstBytes, result)
                    assertEquals(0L, server.replayedBytes)
                    assertEquals(firstBytes.size.toLong(), server.bytesRead)
                } finally { connection.disconnect() }
            }
        }
    }

    @Test fun unknownLengthIsExplicitlyStaged() {
        val input = Input(null); var staged = 0
        AudioPlaybackInput.select(input, { staged++; MediaSourceAdapter.StagedSource(temporary.newFile()) }, { error("No known length") }).close()
        assertEquals(1, input.closed); assertEquals(1, staged); assertEquals(0, input.reads)
    }
    @Test fun libraryCanRequireAFileForCompanionResources() {
        val input = Input(); val file = temporary.newFile("module.it")
        AudioPlaybackInput.select(input, { assertEquals(1, input.closed); MediaSourceAdapter.StagedSource(file) }, { true }).use {
            assertEquals(file, it.file)
        }
        assertEquals(1, input.closed)
    }
    @Test fun cancelledPolicyNeverStagesAndClosesTheOpenedHandle() {
        val input = Input()
        assertThrows(InterruptedIOException::class.java) {
            AudioPlaybackInput.select(input, { error("Cancelled source must not stage") }, { throw InterruptedIOException("cancelled") })
        }
        assertEquals(1, input.closed)
    }
    @Test fun policyErrorsPropagateWithoutLeakingTheSource() {
        val input = Input()
        assertEquals("network failure", assertThrows(IOException::class.java) {
            AudioPlaybackInput.select(input, { error("Do not hide failures") }, { throw IOException("network failure") })
        }.message)
        assertEquals(1, input.closed)
    }
    @Test fun stagingFailureKeepsItsCauseAndClosesTheOriginalSource() {
        val input = Input(null)
        assertEquals("full cache", assertThrows(IOException::class.java) {
            AudioPlaybackInput.select(input, { throw IOException("full cache") }, { false })
        }.message)
        assertEquals(1, input.closed)
    }
    @Test fun failedMetadataDiscoveryClosesTheHandleAndKeepsTheOriginalError() {
        var closes = 0
        val problem = IOException("metadata failed")
        val source = object : ByteSource {
            override val metadata: StreamMetadata get() = throw problem
            override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
            override fun close() { closes++; throw IOException("close failed") }
        }
        val error = assertThrows(IOException::class.java) {
            AudioPlaybackInput.select(source, { error("No staging after metadata failure") }, { false })
        }
        assertSame(problem, error); assertEquals(1, closes)
        assertEquals("close failed", error.suppressed.single().message)
    }
    @Test fun alreadyInterruptedSelectionClosesWithoutProbingOrStaging() {
        val input = Input()
        Thread.currentThread().interrupt()
        try { assertThrows(InterruptedIOException::class.java) {
            AudioPlaybackInput.select(input, { error("No stage after cancellation") }, { error("No probe after cancellation") })
        } } finally { Thread.interrupted() }
        assertEquals(1, input.closed); assertEquals(0, input.reads)
    }

}
