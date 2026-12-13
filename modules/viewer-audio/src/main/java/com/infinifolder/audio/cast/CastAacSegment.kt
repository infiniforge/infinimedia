package com.infinifolder.audio.cast

/** Gives the AAC encoder real neighboring PCM while publishing exactly the segment timeline. */
internal class CastAacSegment(startFrame: Long, frames: Int, totalFrames: Long) {
    val accessUnits = (frames + AAC_FRAMES - 1) / AAC_FRAMES
    val pcmFrames = (accessUnits + 2 * CONTEXT_UNITS) * AAC_FRAMES
    val bodyOffsetFrames = CONTEXT_UNITS * AAC_FRAMES
    private val contextStart = startFrame - bodyOffsetFrames
    val sourceStart = contextStart.coerceAtLeast(0)
    val sourceOffset = (sourceStart - contextStart).toInt()
    val sourceFrames = minOf(totalFrames - sourceStart, (pcmFrames - sourceOffset).toLong()).toInt()

    fun unitAt(presentationUs: Long): Int? {
        if (presentationUs < 0) return null
        val unit = ((presentationUs * SAMPLE_RATE + AAC_FRAMES * 500_000L) /
            (AAC_FRAMES * 1_000_000L)).toInt() - CONTEXT_UNITS
        return unit.takeIf { it in 0 until accessUnits }
    }

    companion object {
        const val AAC_FRAMES = 1024
        const val SAMPLE_RATE = 48_000
        private const val CONTEXT_UNITS = 8

        fun timeUs(frames: Long): Long = frames * 1_000_000L / SAMPLE_RATE
    }
}
