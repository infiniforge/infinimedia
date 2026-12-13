package com.infinifolder.viewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import com.infinifolder.audio.analysis.MusicalOnset
import com.infinifolder.audio.analysis.SpectralOnsetDetector
import org.infiniforge.fx.api.FxAudioEvent
import org.infiniforge.fx.api.FxTriggerObserver
import org.infiniforge.fx.api.FxTriggerResult

/** A short media-time trace. Audio writes into reusable slots, never waiting for Canvas drawing. */
internal class OnsetDiagnostics : FxTriggerObserver {
    class Sample {
        var timeUs = 0L
        var flux = 0f
        var coverage = 0f
        val bands = FloatArray(SpectralOnsetDetector.BAND_COUNT)
        val thresholds = FloatArray(bands.size)

        fun copyTo(sample: Sample) {
            sample.timeUs = timeUs
            sample.flux = flux
            sample.coverage = coverage
            bands.copyInto(sample.bands)
            thresholds.copyInto(sample.thresholds)
        }
    }

    data class Mark(val timeUs: Long, val result: FxTriggerResult?, val lateMs: Long = 0L)

    @Volatile var enabled = false
    private var epoch = -1L
    private val samples = Array(SLOTS) { Sample() }
    private val marks = ArrayDeque<Mark>(64)
    private var total = 0L
    private var lastSampleUs = Long.MIN_VALUE

    @Synchronized fun hop(currentEpoch: Long, timeUs: Long, flux: Float, coverage: Float,
        bands: FloatArray, thresholds: FloatArray) {
        if (!enabled || !enterEpoch(currentEpoch)) return
        val previous = if (total > 0) samples[((total - 1) % SLOTS).toInt()] else null
        if (previous != null && timeUs - lastSampleUs < 20_000L) {
            // Keep short flux peaks when reducing the trace for the display.
            if (flux < previous.flux) return
            record(previous, timeUs, flux, coverage, bands, thresholds)
        } else {
            record(samples[(total++ % SLOTS).toInt()], timeUs, flux, coverage, bands, thresholds)
            lastSampleUs = timeUs
        }
    }

    private fun record(slot: Sample, timeUs: Long, flux: Float, coverage: Float, bands: FloatArray, thresholds: FloatArray) {
        slot.timeUs = timeUs
        slot.flux = flux
        slot.coverage = coverage
        bands.copyInto(slot.bands)
        thresholds.copyInto(slot.thresholds)
    }

    @Synchronized fun detected(currentEpoch: Long, onset: MusicalOnset) {
        if (enabled && enterEpoch(currentEpoch)) mark(Mark(onset.presentationTimeUs, null))
    }

    @Synchronized override fun decision(nodeId: String, event: FxAudioEvent, renderTimeNanos: Long, result: FxTriggerResult) {
        val timeUs = event.onset?.mediaTimeUs ?: return
        if (enabled) mark(Mark(timeUs, result, (renderTimeNanos - event.timestampNanos) / 1_000_000L))
    }

    private fun enterEpoch(value: Long): Boolean {
        if (value < epoch) return false
        if (epoch != value) {
            epoch = value
            total = 0
            marks.clear()
        }
        return true
    }

    private fun mark(mark: Mark) {
        if (marks.size == 160) marks.removeFirst()
        marks.addLast(mark)
    }

    @Synchronized fun read(currentEpoch: Long, startUs: Long, endUs: Long, trace: Array<Sample>, points: MutableList<Mark>): Int {
        points.clear()
        if (currentEpoch != epoch) return 0
        var count = 0
        for (index in (total - SLOTS).coerceAtLeast(0L) until total) {
            val sample = samples[(index % SLOTS).toInt()]
            if (sample.timeUs in startUs..endUs) sample.copyTo(trace[count++])
        }
        for (mark in marks) if (mark.timeUs in startUs..endUs) points.add(mark)
        return count
    }

    companion object { const val SLOTS = 160 }
}

internal class OnsetDiagnosticView(
    context: Context,
    private val diagnostics: OnsetDiagnostics,
    private val presentation: () -> OnsetPresentation?,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trace = Array(OnsetDiagnostics.SLOTS) { OnsetDiagnostics.Sample() }
    private val points = ArrayList<OnsetDiagnostics.Mark>(80)
    private val density = resources.displayMetrics.density

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        contentDescription = "Onset diagnostics. Spectral flux, coverage, adaptive thresholds, and lightning decisions."
    }

    override fun onDraw(canvas: Canvas) {
        val timeline = presentation()
        val clock = timeline?.clock
        val pad = 8f * density
        val limit = minOf(height.toFloat(), 174f * density)
        val top = height - limit
        paint.color = 0xe8161921.toInt()
        canvas.drawRect(0f, top, width.toFloat(), height.toFloat(), paint)
        paint.textSize = 10f * density
        if (clock == null) {
            text(canvas, "Waiting for playback PCM", pad, top + 17f * density, WHITE)
        } else {
            val end = clock.mediaAt(System.nanoTime())
            val start = end - 3_000_000L
            val count = diagnostics.read(timeline.epoch, start, end, trace, points)
            val plotLeft = pad
            val plotRight = width - pad
            val plotTop = top + limit * .27f
            val plotBottom = top + limit * .61f
            fun x(time: Long) = plotLeft + (time - start) / 3_000_000f * (plotRight - plotLeft)
            val lastDecision = points.findLast { it.result != null }
            text(canvas, "Flux", pad, top + limit * .09f, BLUE)
            text(canvas, "Coverage", pad + 29f * density, top + limit * .09f, YELLOW)
            text(canvas, clock.source, pad + 85f * density, top + limit * .09f, WHITE)
            text(canvas, "Onset", pad, top + limit * .19f, WHITE)
            text(canvas, "Accepted", pad + 33f * density, top + limit * .19f, GREEN)
            text(canvas, "Rejected", pad + 84f * density, top + limit * .19f, RED)
            val status = lastDecision?.let {
                if (it.result == FxTriggerResult.ACCEPTED) "+${it.lateMs} ms to render" else reason(it.result)
            }
            if (status != null) text(canvas, status, pad + 133f * density, top + limit * .19f, WHITE)

            for (i in 1 until count) {
                val a = trace[i - 1]; val b = trace[i]
                val ax = x(a.timeUs); val bx = x(b.timeUs)
                paint.color = BLUE
                canvas.drawLine(ax, plotBottom - a.flux.coerceIn(0f, 1f) * (plotBottom - plotTop),
                    bx, plotBottom - b.flux.coerceIn(0f, 1f) * (plotBottom - plotTop), paint)
                paint.color = YELLOW
                canvas.drawLine(ax, plotBottom - a.coverage * (plotBottom - plotTop),
                    bx, plotBottom - b.coverage * (plotBottom - plotTop), paint)
            }
            for (mark in points) {
                val (vertical, color) = when (mark.result) {
                    null -> .25f to WHITE
                    FxTriggerResult.ACCEPTED -> .31f to GREEN
                    else -> .37f to RED
                }
                val y = top + limit * vertical
                paint.color = color
                canvas.drawLine(x(mark.timeUs), y, x(mark.timeUs), y + 6f * density, paint)
            }
            if (count > 0) {
                val sample = trace[count - 1]
                val barWidth = (plotRight - plotLeft) / sample.bands.size
                text(canvas, "Band flux and adaptive thresholds · low to high", pad, top + limit * .72f, WHITE)
                val bottom = top + limit * .96f
                val available = limit * .19f
                val scale = maxOf(.20f, sample.bands.maxOrNull() ?: 0f, sample.thresholds.maxOrNull() ?: 0f)
                for (i in sample.bands.indices) {
                    val left = plotLeft + barWidth * i
                    val right = left + barWidth * .8f
                    val value = (sample.bands[i] / scale).coerceIn(0f, 1f)
                    val threshold = (sample.thresholds[i] / scale).coerceIn(0f, 1f)
                    paint.color = BLUE
                    canvas.drawRect(left, bottom - value * available, right, bottom, paint)
                    paint.color = YELLOW
                    val y = bottom - threshold * available
                    canvas.drawLine(left, y, right, y, paint)
                }
            }
        }
        if (isShown) postInvalidateDelayed(40L)
    }

    private fun text(canvas: Canvas, value: String, x: Float, y: Float, color: Int) {
        paint.color = color
        canvas.drawText(value, x, y, paint)
    }

    private fun reason(result: FxTriggerResult?) = when (result) {
        FxTriggerResult.BELOW_SENSITIVITY -> "Below sensitivity"
        FxTriggerResult.COOLDOWN -> "Cooldown"
        FxTriggerResult.LATE -> "Late"
        FxTriggerResult.FRAME_COLLISION -> "Same video frame"
        else -> ""
    }

    companion object {
        private const val WHITE = 0xfff1f1f5.toInt()
        private const val BLUE = 0xff71cbff.toInt()
        private const val YELLOW = 0xffffd870.toInt()
        private const val GREEN = 0xff84f1a4.toInt()
        private const val RED = 0xffff978b.toInt()
    }
}
