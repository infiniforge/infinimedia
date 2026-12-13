package com.infinifolder.viewer

import com.infinifolder.audio.analysis.MusicalOnset
import org.infiniforge.fx.api.FxAudioEvent
import org.infiniforge.fx.api.FxOnsetFeatures
import java.util.concurrent.atomic.AtomicLong

/** A monotonic clock anchor supplied by playback or by the Cast media timeline. */
internal data class AudioPresentation(
    val mediaUs: Long,
    val systemNanos: Long,
    val rate: Float,
    val revision: Long = 0L,
    val source: String = "MediaPlayer timestamp",
) {
    fun mediaAt(systemTime: Long): Long =
        (mediaUs + ((systemTime - systemNanos).coerceIn(-120_000_000L, 120_000_000L) * rate / 1000.0).toLong())
            .coerceAtLeast(0L)
}

/** PCM may run ahead. Only hand off onsets that are due at the frame's presentation time. */
internal class OnsetPresentation {
    private val pending = ArrayDeque<MusicalOnset>(32)
    @Volatile var epoch = nextEpoch.incrementAndGet()
        private set
    private var idleFrame = RenderOnsets(epoch, emptyList())
    @Volatile var clock: AudioPresentation? = null

    @Synchronized fun reset() {
        pending.clear()
        epoch = nextEpoch.incrementAndGet()
        idleFrame = RenderOnsets(epoch, emptyList())
    }

    @Synchronized fun publish(onset: MusicalOnset) {
        if (pending.size == 64) pending.removeFirst()
        pending.addLast(onset)
    }

    /** Returns a batch in presentation order. Stale hits remain visible to the trigger diagnostics. */
    @Synchronized fun takeDue(mediaUs: Long, renderNanos: Long, rate: Float): List<FxAudioEvent> {
        if (rate <= 0f || pending.firstOrNull()?.let { it.presentationTimeUs <= mediaUs } != true) return emptyList()
        val events = ArrayList<FxAudioEvent>(4)
        while (pending.isNotEmpty() && pending.first().presentationTimeUs <= mediaUs) {
            val hit = pending.removeFirst()
            val ageNanos = ((mediaUs - hit.presentationTimeUs) * 1000.0 / rate).toLong()
            val eventTime = (renderNanos - ageNanos).coerceAtLeast(0L)
            if (events.size == 32) events.removeAt(0)
            events += FxAudioEvent(nextId.incrementAndGet(), eventTime, hit.strength,
                FxOnsetFeatures(hit.presentationTimeUs, hit.coverage, hit.steepness, hit.frequencyDistribution, hit.confidence))
        }
        return events
    }

    @Synchronized fun at(displayNanos: Long): RenderOnsets {
        val anchor = clock
        val events = if (anchor != null && anchor.rate > 0f && displayNanos - anchor.systemNanos <= 150_000_000L)
            takeDue(anchor.mediaAt(displayNanos), displayNanos, anchor.rate) else emptyList()
        return if (events.isEmpty()) idleFrame else RenderOnsets(epoch, events)
    }

    companion object {
        private val nextEpoch = AtomicLong()
        private val nextId = AtomicLong()
    }
}

internal data class RenderOnsets(val epoch: Long, val events: List<FxAudioEvent>)
