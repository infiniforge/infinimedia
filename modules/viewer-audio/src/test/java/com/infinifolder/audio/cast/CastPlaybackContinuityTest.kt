package com.infinifolder.audio.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

class CastPlaybackContinuityTest {
    @Test fun oldReceiverStatusCannotEndAnAcceptedLoadBeforeTheCurrentItemAppears() {
        assertEquals(CastStatusTarget.WAIT, castStatusTarget("current", "old", "next", "old", false))
        assertEquals(CastStatusTarget.WAIT, castStatusTarget("current", "old", "next", null, false))
        assertEquals(CastStatusTarget.CURRENT, castStatusTarget("current", "old", "next", "current", false))
        assertEquals(CastStatusTarget.CURRENT, castStatusTarget("current", "old", "next", null, true))
    }

    @Test fun queuedAdvanceAndAnotherSendersPlaybackAreDistinct() {
        assertEquals(CastStatusTarget.QUEUED, castStatusTarget("current", "old", "next", "next", true))
        assertEquals(CastStatusTarget.REPLACED, castStatusTarget("current", "old", "next", "foreign", true))
    }

    @Test fun sustainedSlowSegmentsReduceVisualizationCadenceBeforeFallingBack() {
        val pacing = CastSegmentPacing()
        pacing.record(2_210)
        assertEquals(10, pacing.framesPerSecond)
        pacing.record(2_166)
        assertEquals(5, pacing.framesPerSecond)
        assertFalse(pacing.needsAudioFallback)

        pacing.record(2_130)
        pacing.record(1_907)
        assertFalse(pacing.needsAudioFallback)
        pacing.record(1_954)
        assertTrue(pacing.needsAudioFallback)
    }

    @Test fun fastSegmentsResetTheOverloadStreakAndAllowPrewarming() {
        val pacing = CastSegmentPacing()
        pacing.record(2_210)
        pacing.record(1_100)
        assertTrue(pacing.canSpareEncoderTime)
        pacing.record(2_130)
        assertEquals(10, pacing.framesPerSecond)
        assertFalse(pacing.canSpareEncoderTime)
        assertFalse(pacing.needsAudioFallback)
    }

    @Test fun precachedPrefixServesRangesAndStopsAtItsBoundary() {
        val prefix = byteArrayOf(10, 20, 30, 40)
        val buffer = ByteArray(4)
        assertEquals(2, copyCastPrefix(prefix, 2, buffer, 4))
        assertArrayEquals(byteArrayOf(30, 40, 0, 0), buffer)
        assertEquals(0, copyCastPrefix(prefix, 4, buffer, 4))
        assertEquals(0, copyCastPrefix(null, 0, buffer, 4))
    }

    @Test fun videoReadsAheadWhileTheReceiverIsStillWritingTheFirstBytes() {
        val nextRead = CountDownLatch(1)
        val bytes = ByteArray(384 * 1024) { (it % 251).toByte() }
        val start = 53L
        val result = ByteArrayOutputStream()
        val receiver = object : OutputStream() {
            override fun write(byte: Int) = error("Use buffered writes")
            override fun write(buffer: ByteArray, offset: Int, count: Int) {
                if (result.size() == 0) assertTrue(nextRead.await(2, SECONDS))
                result.write(buffer, offset, count)
            }
        }
        val stats = CastVideoTransfer.copy(start, bytes.size - start, receiver, { true }) { offset, buffer, wanted ->
            if (offset > start) nextRead.countDown()
            val available = minOf(wanted, bytes.size - offset.toInt())
            bytes.copyInto(buffer, 0, offset.toInt(), offset.toInt() + available)
            available
        }
        assertEquals(bytes.size - start, stats.bytes)
        assertArrayEquals(bytes.copyOfRange(start.toInt(), bytes.size), result.toByteArray())
    }

    @Test fun shortSequentialVideoReadsPlayFromTheStartAndStopOnEof() {
        val receiver = ByteArrayOutputStream()
        val stats = CastVideoTransfer.copy(0, null, receiver, { true }) { offset, buffer, _ ->
            if (offset >= 3) -1 else {
                buffer[0] = (offset + 7).toByte()
                1
            }
        }
        assertEquals(3L, stats.bytes)
        assertArrayEquals(byteArrayOf(7, 8, 9), receiver.toByteArray())
    }

    @Test fun truncatedKnownLengthVideoReportsTheFailure() {
        assertThrows(IOException::class.java) {
            CastVideoTransfer.copy(0, 6, ByteArrayOutputStream(), { true }) { _, _, _ -> -1 }
        }
    }

    @Test fun segmentContextWarmsAacWithoutPublishingExtraFrames() {
        val frames = 76_800
        val first = CastAacSegment(0, frames, 2L * frames)
        val next = CastAacSegment(frames.toLong(), frames, 2L * frames)
        assertEquals(0L, first.sourceStart)
        assertEquals(first.bodyOffsetFrames, first.sourceOffset)
        assertEquals(frames + first.bodyOffsetFrames, first.sourceFrames)
        assertEquals(frames.toLong() - next.bodyOffsetFrames, next.sourceStart)
        assertEquals(0, next.sourceOffset)
        assertEquals(75, first.accessUnits)
        assertEquals(75, next.accessUnits)
        val aacFrames = CastAacSegment.AAC_FRAMES
        for (segment in listOf(first, next)) {
            val start = segment.bodyOffsetFrames.toLong()
            assertNull(segment.unitAt(CastAacSegment.timeUs(start - aacFrames)))
            for (unit in 0 until segment.accessUnits)
                assertEquals(unit, segment.unitAt(CastAacSegment.timeUs(start + unit * aacFrames) + 2))
            assertNull(segment.unitAt(CastAacSegment.timeUs(start + frames)))
        }
        assertEquals(1_600_000L, CastAacSegment.timeUs(frames.toLong()))
    }

    @Test fun finalPartialAudioFrameIsRetainedWithOnlyTheNeededSourceBytes() {
        val segment = CastAacSegment(76_800, 1025, 77_825)
        assertEquals(2, segment.accessUnits)
        assertEquals(segment.bodyOffsetFrames + 1025, segment.sourceFrames)
        assertEquals(1, segment.unitAt(CastAacSegment.timeUs(segment.bodyOffsetFrames + 1024L)))
    }
}
