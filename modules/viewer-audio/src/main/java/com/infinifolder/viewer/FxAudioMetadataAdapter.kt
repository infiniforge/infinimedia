package com.infinifolder.viewer

import org.infiniforge.fx.api.AudioFrameMetadata
import org.infiniforge.fx.api.FxAudioEvent
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/** Adapts the already-normalized visualizer bridge output; it performs no audio analysis. */
internal object FxAudioMetadataAdapter {
    private var smoothedAutoGain = 1f
    private var beatPhasePositionMs = -1L
    private var beatPhaseBpm: Float? = null
    private var trackedBeatPhase = 0f

    fun snapshot(
        bands: FloatArray,
        vu: FloatArray,
        timestampNanos: Long,
        bpm: Float? = null,
        onset: FxAudioEvent? = null,
        waveform: FloatArray = FloatArray(0),
        audioGain: Float = 1f,
        autoGain: Boolean = false,
        playbackPositionMs: Long = 0L,
    ): AudioFrameMetadata {
        val inputBands = bands.map(::finiteUnit)
        val inputWaveform = waveform.map(::finiteSigned)
        if (autoGain) {
            val waveformRms = if (inputWaveform.isEmpty()) 0f else
                sqrt(inputWaveform.sumOf { (it * it).toDouble() }.toFloat() / inputWaveform.size)
            val bandLevel = if (inputBands.isEmpty()) 0f else inputBands.average().toFloat() * 0.6f
            val measuredLevel = max(waveformRms, bandLevel)
            val targetGain = if (measuredLevel < 0.008f) 1f else (0.3f / measuredLevel).coerceIn(0.35f, 4f)
            val response = if (targetGain > smoothedAutoGain) 0.08f else 0.025f
            smoothedAutoGain += (targetGain - smoothedAutoGain) * response
        } else {
            smoothedAutoGain = 1f
        }
        val gain = finiteGain(audioGain) * smoothedAutoGain
        val normalizedBands = inputBands.map { finiteUnit(it * gain) }
        val normalizedWaveform = inputWaveform.map { finiteSigned(it * gain) }
        val low = average(normalizedBands, 0, 4)
        val mid = average(normalizedBands, 4, 10)
        val high = average(normalizedBands, 10, 16)
        val left = vu.getOrElse(0) { 0f }.let(::finiteUnit).let { finiteUnit(it * gain) }
        val right = vu.getOrElse(1) { 0f }.let(::finiteUnit).let { finiteUnit(it * gain) }
        val leftPeak = vu.getOrElse(2) { 0f }.let(::finiteUnit).let { finiteUnit(it * gain) }
        val rightPeak = vu.getOrElse(3) { 0f }.let(::finiteUnit).let { finiteUnit(it * gain) }
        return AudioFrameMetadata(
            timestampNanos = timestampNanos,
            rms = sqrt((left * left + right * right) * 0.5f),
            peak = max(leftPeak, rightPeak),
            bands = normalizedBands,
            lowEnergy = low,
            midEnergy = mid,
            highEnergy = high,
            bpm = bpm,
            beatPhase = phaseAt(playbackPositionMs.coerceAtLeast(0L), bpm),
            onsetEvents = onset?.let(::listOf).orEmpty(),
            waveform = normalizedWaveform,
        )
    }

    private fun phaseAt(positionMs: Long, bpm: Float?): Float? {
        val validBpm = bpm?.takeIf { it.isFinite() && it in 20f..400f }
        val previousPositionMs = beatPhasePositionMs
        if (previousPositionMs < 0L || positionMs < previousPositionMs || positionMs - previousPositionMs > 2_000L) {
            trackedBeatPhase = 0f
        } else {
            val elapsedMs = positionMs - previousPositionMs
            val tempo = when {
                validBpm != null && beatPhaseBpm != null -> (validBpm + beatPhaseBpm!!) * 0.5f
                validBpm != null -> validBpm
                else -> beatPhaseBpm
            }
            if (tempo != null) {
                val advanced = trackedBeatPhase.toDouble() + elapsedMs.toDouble() * tempo.toDouble() / 60_000.0
                trackedBeatPhase = (advanced - floor(advanced)).toFloat()
            }
        }
        beatPhasePositionMs = positionMs
        if (validBpm != null) beatPhaseBpm = validBpm
        return validBpm?.let { trackedBeatPhase }
    }

    private fun average(values: List<Float>, start: Int, end: Int): Float {
        val slice = values.subList(start.coerceAtMost(values.size), end.coerceAtMost(values.size))
        return if (slice.isEmpty()) 0f else slice.sum() / slice.size
    }

    private fun finiteUnit(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    private fun finiteSigned(value: Float): Float = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
    private fun finiteGain(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 4f) else 1f
}
