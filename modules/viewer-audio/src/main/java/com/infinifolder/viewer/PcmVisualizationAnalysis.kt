package com.infinifolder.viewer

import com.infinifolder.audio.AudioAnalysisSession
import com.infinifolder.audio.AudioProcessing
import com.infinifolder.audio.FrameSeekablePcmStream
import com.infinifolder.audio.PcmStream
import com.infinifolder.audio.StreamAudioInput
import com.infinifolder.audio.analysis.SpectralOnsetDetector
import com.infinifolder.audio.stream.WavePcmDecoder
import io.github.gretchycat.infinistream.SourceResource
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Decode onsets along the player's presentation clock, using cached PCM when available. */
internal class PcmVisualizationAnalysis(
    private val resource: SourceResource,
    private val presentation: () -> AudioPresentation,
    private val timeline: OnsetPresentation,
    private val diagnostics: OnsetDiagnostics,
    private val onLevels: (FloatArray, Int, Int, Long) -> Unit,
    private val onFailure: (String, Throwable) -> Unit,
) : AudioAnalysisSession {
    private val stopped = AtomicBoolean(false)
    private val worker = Thread(::run, "PcmVisualizationAnalysis")
    private var meterAnalyzer: AudioAnalysisSession? = null

    override fun start() = worker.start()

    @Synchronized override fun stop() {
        stopped.set(true)
        timeline.clock = null
        // An in-flight read can be filling the same PCM cache as playback.
        // Let it finish so the decoder shared with the player stays usable.
        meterAnalyzer?.stop()
        meterAnalyzer = null
    }

    private fun run() {
        try {
            val input = StreamAudioInput(resource)
            val canonicalPcm = resource.metadata.content.mimeType == "audio/wav" &&
                resource.metadata.attributes.containsKey("bitsPerSample")
            val pcm = if (canonicalPcm) WavePcmDecoder.open(input) else try {
                AudioProcessing.openPcm(input)
            } catch (cancelled: InterruptedIOException) {
                throw cancelled
            } catch (_: IOException) {
                null
            }
            if (pcm?.use(::analyze) != true) startMeterFallback()
        } catch (_: InterruptedException) {
        } catch (_: InterruptedIOException) {
        } catch (failure: Exception) {
            if (!stopped.get()) onFailure("Playback PCM analysis unavailable", failure)
        }
    }

    /** Keep level visualization when the source cannot follow an exact PCM seek. */
    @Synchronized private fun startMeterFallback() {
        if (stopped.get()) return
        meterAnalyzer = AudioProcessing.createAnalyzer(resource, {
            presentation().let { (it.rate > 0f) to (it.mediaUs / 1_000L) }
        }, onFailure) { samples, channels, rate ->
            onLevels(samples, channels, rate, presentation().mediaUs / 1_000L)
        }.also { it.start() }
    }

    private fun analyze(pcm: PcmStream): Boolean {
        val (rate, channels, total) = pcm.format
        val seekable = (pcm as? FrameSeekablePcmStream)?.takeIf { total != null }
        val end = total ?: Long.MAX_VALUE
        val framesPerRead = (rate / 50).coerceIn(128, 2048)
        val ints = IntArray(framesPerRead * channels)
        val floats = FloatArray(ints.size)
        var cursor = 0L
        var previousClock: AudioPresentation? = null
        var seekFloorUs = 0L
        var lastLevelsNs = 0L
        val detector = SpectralOnsetDetector(rate, channels) { onset ->
            if (!stopped.get() && onset.presentationTimeUs >= seekFloorUs) {
                timeline.publish(onset)
                diagnostics.detected(timeline.epoch, onset)
            }
        }
        val trace = SpectralOnsetDetector.Diagnostics { time, flux, coverage, bands, thresholds ->
            diagnostics.hop(timeline.epoch, time, flux, coverage, bands, thresholds)
        }
        while (!stopped.get()) {
            val clock = presentation()
            val previous = previousClock
            previousClock = clock
            val mediaUs = clock.mediaUs
            val seek = previous == null || clock.revision != previous.revision ||
                abs(mediaUs - previous.mediaAt(clock.systemNanos)) > 180_000L
            if (seek) {
                timeline.clock = null
                timeline.reset()
                detector.reset()
                seekFloorUs = mediaUs
                if (seekable != null) {
                    cursor = ((mediaUs - 100_000L).coerceAtLeast(0L) * rate / 1_000_000L).coerceAtMost(end)
                    seekable.seekToFrame(cursor)
                } else if (previous != null || mediaUs > 1_000_000L) {
                    // A seek on unknown-length PCM could require replaying the whole track.
                    return false
                }
            }
            if (stopped.get()) break
            timeline.clock = clock
            if (clock.rate <= 0f) {
                Thread.sleep(25L)
                continue
            }

            val playFrame = (mediaUs * rate / 1_000_000).coerceAtMost(end)
            val aheadUs = (85_000L * clock.rate).toLong().coerceIn(80_000L, 200_000L)
            val target = (playFrame + aheadUs * rate / 1_000_000L).coerceAtMost(end)
            if (cursor < playFrame - rate / 3 && seekable != null) {
                cursor = (playFrame - rate / 10).coerceAtLeast(0L)
                seekable.seekToFrame(cursor)
            }
            if (seekable == null && cursor < playFrame - rate) {
                timeline.clock = null
                return false
            }
            while (cursor < target && !stopped.get()) {
                val want = minOf(framesPerRead.toLong(), target - cursor).toInt() * channels
                val count = pcm.read(ints, 0, want)
                if (count <= 0) return true
                val frames = count / channels
                for (i in 0 until count) floats[i] = ints[i] * (1f / 2147483648f)
                detector.push(floats, cursor, frames, trace.takeIf { diagnostics.enabled })
                cursor += frames
                if (cursor >= playFrame && clock.systemNanos - lastLevelsNs >= 30_000_000L) {
                    floats.fill(0f, count)
                    onLevels(floats, channels, rate, mediaUs / 1_000L)
                    lastLevelsNs = clock.systemNanos
                }
            }
            Thread.sleep(16L)
        }
        return true
    }
}
