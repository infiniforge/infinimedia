package com.infinifolder.viewer

import com.infinifolder.audio.analysis.MusicalOnset
import org.junit.Assert.*
import org.junit.Test

class OnsetPresentationTest {
    @Test fun decodedHitsWaitForTheDisplayFrameThatMatchesTheAudioClock() {
        val timeline = OnsetPresentation()
        timeline.publish(hit(1_066_000))
        timeline.publish(hit(1_117_000))
        // The decoder has both hits, but a 2x playhead advances 2 ms every real millisecond.
        timeline.clock = AudioPresentation(1_000_000, 4_000_000_000, 2f)
        assertTrue(timeline.at(4_032_000_000).events.isEmpty())
        val first = timeline.at(4_036_000_000).events.single()
        assertEquals(1_066_000L, first.onset!!.mediaTimeUs)
        assertEquals(4_033_000_000L, first.timestampNanos)
        assertTrue(timeline.at(4_040_000_000).events.isEmpty())
        val second = timeline.at(4_061_000_000).events.single()
        assertTrue(second.id > first.id)
        assertEquals(4_058_500_000L, second.timestampNanos)
    }

    @Test fun pauseAndSeekCannotReleasePendingHits() {
        val timeline = OnsetPresentation()
        timeline.publish(hit(1_000_000))
        val initialEpoch = timeline.epoch
        timeline.clock = AudioPresentation(1_500_000, 6_000_000_000, 0f)
        assertTrue(timeline.at(6_010_000_000).events.isEmpty())
        timeline.reset()
        timeline.clock = AudioPresentation(2_000_000, 7_000_000_000, 1f)
        assertTrue(timeline.at(7_010_000_000).events.isEmpty())
        assertNotEquals(initialEpoch, timeline.epoch)
    }

    @Test fun staleClockDoesNotFireFromDecodeLead() {
        val timeline = OnsetPresentation()
        timeline.publish(hit(1_060_000))
        timeline.clock = AudioPresentation(1_000_000, 2_000_000_000, 1f)
        assertTrue(timeline.at(2_250_000_000).events.isEmpty())
    }

    private fun hit(pts: Long) = MusicalOnset(pts, .8f, .5f, .7f, listOf(.65f, .35f), .9f)
}
