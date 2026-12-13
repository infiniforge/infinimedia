package com.infinifolder.viewer

import android.os.Handler
import android.os.Looper
import com.infinifolder.audio.analysis.AudioSignalAnalysis
import com.infinifolder.audio.analysis.AudioTempoEstimator
import com.infinifolder.audio.AudioAnalysisSession
import com.infinifolder.audio.AudioProcessing
import kotlin.math.max
import kotlin.math.min

/** Receives decoded playback PCM and exposes measurements to the visualizer views. */
class RealAudioVisualizerBridge internal constructor(
    private val diagnostics: OnsetDiagnostics = OnsetDiagnostics(),
    private val onUpdate: (() -> Unit)? = null
) {
    private var analyzer: AudioAnalysisSession? = null
    private var sourceId: Long = -1
    private var generation = 0L
    private val tempoEstimator = AudioTempoEstimator()
    @Volatile private var tempoBpm: Float? = null
    @Volatile internal var onsetPresentation = OnsetPresentation()
        private set
    @Volatile var hasStereoVu: Boolean = false
        private set

    val bandCount = 16
    private val rawBands = FloatArray(bandCount)
    private val smoothBands = FloatArray(bandCount)
    private val peakBands = FloatArray(bandCount)
    private val peakFallSpeed = FloatArray(bandCount)

    private val waveformPoints = FloatArray(128)
    private var vuLeft: Float = 0f
    private var vuRight: Float = 0f
    private var peakVuLeft: Float = 0f
    private var peakVuRight: Float = 0f

    private val mainHandler = Handler(Looper.getMainLooper())
    private val updateRunnable = Runnable {
        onUpdate?.invoke()
    }

    @Synchronized
    internal fun attach(source: AudioPlayerService.AnalysisSource, presentation: () -> AudioPresentation) {
        if (source.id == sourceId && analyzer != null) return
        detach()
        sourceId = source.id
        val thisGeneration = generation
        val onFailure: (String, Throwable) -> Unit = { message, error ->
            com.infinifolder.storage.DiagnosticLog.record("audio.visualizer.failure", message, error)
        }
        val onSamples: (FloatArray, Int, Int, Long) -> Unit = samples@{ samples, channels, rate, positionMs ->
            synchronized(this) {
                if (generation != thisGeneration) return@samples
                val levels = AudioSignalAnalysis.pcm(samples, channels, rate, waveformPoints, rawBands)
                val tempo = tempoEstimator.update(positionMs, rawBands)
                tempoBpm = tempo.bpm
                hasStereoVu = levels.stereo
                vuLeft = (levels.left.rms * 1.8f).coerceIn(0f, 1f)
                vuRight = (levels.right.rms * 1.8f).coerceIn(0f, 1f)
                peakVuLeft = max(levels.left.peak, peakVuLeft - 0.03f).coerceIn(0f, 1f)
                peakVuRight = max(levels.right.peak, peakVuRight - 0.03f).coerceIn(0f, 1f)
                mainHandler.removeCallbacks(updateRunnable)
                mainHandler.post(updateRunnable)
            }
        }
        val next = source.resource?.let {
            PcmVisualizationAnalysis(it, presentation, onsetPresentation, diagnostics, onSamples, onFailure)
        } ?: AudioProcessing.createAnalyzer(source.path, {
            presentation().let { (it.rate > 0f) to (it.mediaUs / 1_000L) }
        }, onFailure) { pcm, channels, rate ->
            onSamples(pcm, channels, rate, presentation().mediaUs / 1_000L)
        }
        analyzer = next
        next.start()
    }

    @Synchronized
    fun detach() {
        generation++
        analyzer?.stop()
        analyzer = null
        sourceId = -1
        onsetPresentation = OnsetPresentation()
        mainHandler.removeCallbacks(updateRunnable)
        reset()
    }

    fun getTempoBpm(): Float? = tempoBpm

    @Synchronized
    fun reset() {
        rawBands.fill(0f); smoothBands.fill(0f); peakBands.fill(0f); peakFallSpeed.fill(0f)
        waveformPoints.fill(0f)
        tempoEstimator.reset()
        tempoBpm = null
        vuLeft = 0f; vuRight = 0f; peakVuLeft = 0f; peakVuRight = 0f
        hasStereoVu = false
    }

    /**
     * Updates physics and fills destination spectrum array.
     */
    @Synchronized
    fun getSpectrum(outBands: FloatArray, outPeaks: FloatArray? = null, isPlaying: Boolean = true) {
        val count = min(bandCount, outBands.size)
        for (i in 0 until count) {
            val target = if (isPlaying) rawBands[i] else 0f
            smoothBands[i] += (target - smoothBands[i]) * 0.35f
            outBands[i] = smoothBands[i]

            if (outPeaks != null && i < outPeaks.size) {
                if (smoothBands[i] >= peakBands[i]) {
                    peakBands[i] = smoothBands[i]
                    peakFallSpeed[i] = 0f
                } else {
                    peakFallSpeed[i] += 0.02f // Simulated gravity
                    peakBands[i] = (peakBands[i] - peakFallSpeed[i]).coerceAtLeast(0f)
                }
                outPeaks[i] = peakBands[i]
            }
        }
    }

    @Synchronized
    fun getWaveform(outWaveform: FloatArray, isPlaying: Boolean = true) {
        val count = min(waveformPoints.size, outWaveform.size)
        for (i in 0 until count) {
            outWaveform[i] = if (isPlaying) waveformPoints[i] else 0f
        }
    }

    @Synchronized
    fun getVuLevels(outVu: FloatArray, isPlaying: Boolean = true) {
        if (outVu.isNotEmpty()) outVu[0] = if (isPlaying) vuLeft else 0f
        if (outVu.size > 1) outVu[1] = if (isPlaying) vuRight else 0f
        if (outVu.size > 2) outVu[2] = if (isPlaying) peakVuLeft else 0f
        if (outVu.size > 3) outVu[3] = if (isPlaying) peakVuRight else 0f
    }
}
