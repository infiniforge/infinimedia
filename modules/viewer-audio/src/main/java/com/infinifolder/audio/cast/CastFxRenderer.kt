package com.infinifolder.audio.cast

import android.graphics.Bitmap
import android.graphics.Matrix
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.view.Surface
import com.infinifolder.audio.analysis.AudioSignalAnalysis
import com.infinifolder.audio.analysis.AudioTempoEstimator
import com.infinifolder.audio.analysis.SpectralOnsetDetector
import com.infinifolder.viewer.ArtworkPaletteDetector
import com.infinifolder.viewer.FxEffectPipeline
import com.infinifolder.viewer.FxPipelineSnapshot
import com.infinifolder.viewer.OnsetPresentation
import com.infinifolder.viewer.imageGeneratorGeometry
import org.infiniforge.fx.api.*
import org.infiniforge.fx.gles.GlesFxEngine
import java.io.Closeable
import java.io.InterruptedIOException
import kotlin.math.sqrt

/** Owns the encoder-thread EGL context and renders the selected graph, without recording the handset screen. */
internal class CastFxRenderer(
    private val width: Int,
    private val height: Int,
    framesPerSecond: Int,
    artwork: Bitmap?,
) : Closeable {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private lateinit var config: EGLConfig
    private var context = EGL14.EGL_NO_CONTEXT
    private var parking = EGL14.EGL_NO_SURFACE
    private var window = EGL14.EGL_NO_SURFACE
    private var engine: GlesFxEngine? = null
    private val textureNames = IntArray(1)
    private var texture: FxTexture? = null
    private val pipeline = FxEffectPipeline()
    private var snapshot: FxPipelineSnapshot? = null
    private var graph = pipeline.graph(hasImageSource = false)
    private val palette = FxMetadataChannels(artwork?.let { ArtworkPaletteDetector.detect(it).toChannels() }.orEmpty())
    private val tempo = AudioTempoEstimator()
    private val frameSeconds = 1f / framesPerSecond
    private val samples = FloatArray((48_000 / framesPerSecond) * 2)
    private val waveform = FloatArray(128)
    private val bands = FloatArray(16)
    private val smoothBands = FloatArray(16)
    private val onsets = OnsetPresentation()
    private val detector = SpectralOnsetDetector(48_000, 2, onsets::publish)
    private val analysisSamples = FloatArray(2048)
    private var beatPhase = 0f
    private var automaticGain = 1f

    init {
        try {
            check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0))
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val attributes = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE,
            )
            check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                "No recordable GLES 3 configuration"
            }
            config = checkNotNull(configs[0])
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            parking = EGL14.eglCreatePbufferSurface(display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            makeCurrent(parking)
            engine = GlesFxEngine()
            if (artwork != null && !artwork.isRecycled) upload(artwork)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun begin(surface: Surface, discontinuity: Boolean, selection: FxPipelineSnapshot) {
        check(window == EGL14.EGL_NO_SURFACE)
        window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        makeCurrent(window)
        if (snapshot != selection) {
            pipeline.restore(selection)
            graph = pipeline.graph(hasImageSource = texture != null)
            snapshot = selection
        }
        if (discontinuity) {
            tempo.reset()
            detector.reset()
            onsets.reset()
            smoothBands.fill(0f)
            beatPhase = 0f
            automaticGain = 1f
            engine?.resetHistory(FxDiscontinuity.SEEK)
        }
    }

    /** Analyze the segment once. The render loop releases hits on muxed video PTS. */
    fun analyze(pcm: ByteArray, pcmOffset: Int, startFrame: Long, frames: Int) {
        var position = 0
        while (position < frames) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Cast stopped")
            val count = minOf(analysisSamples.size / 2, frames - position)
            for (i in 0 until count * 2) analysisSamples[i] = sample16(pcm, pcmOffset + position * 4 + i * 2)
            detector.push(analysisSamples, startFrame + position, count)
            position += count
        }
    }

    private fun sample16(pcm: ByteArray, offset: Int): Float {
        val value = (pcm[offset].toInt() and 255) or (pcm[offset + 1].toInt() shl 8)
        return value / 32768f
    }

    fun draw(pcm: ByteArray, offset: Int, timelineUs: Long, encoderUs: Long, frameIndex: Long) {
        for (index in samples.indices) samples[index] = sample16(pcm, offset + index * 2)
        val levels = AudioSignalAnalysis.pcm(samples, 2, 48_000, waveform, bands)
        val sampleTime = timelineUs * 1000L
        val tempoUpdate = tempo.update(timelineUs / 1000L, bands)
        val bpm = tempoUpdate.bpm
        if (bpm != null) beatPhase = (beatPhase + bpm * frameSeconds / 60f) % 1f
        val rms = sqrt((levels.left.rms * levels.left.rms + levels.right.rms * levels.right.rms) * .5f)
        val selection = checkNotNull(snapshot)
        if (selection.autoGain) {
            val measured = maxOf(rms, (bands.average() * .6).toFloat())
            val target = if (measured < .008f) 1f else (.3f / measured).coerceIn(.35f, 4f)
            automaticGain += (target - automaticGain) * if (target > automaticGain) .08f else .025f
        } else automaticGain = 1f
        val gain = automaticGain * selection.audioGain
        for (i in bands.indices) smoothBands[i] += (bands[i] - smoothBands[i]) * .35f
        val scaledBands = smoothBands.map { (it * gain).coerceIn(0f, 1f) }
        val audio = AudioFrameMetadata(
            timestampNanos = sampleTime, rms = rms * gain * 1.8f,
            peak = maxOf(levels.left.peak, levels.right.peak) * gain,
            bands = scaledBands, lowEnergy = scaledBands.subList(0, 4).average().toFloat(),
            midEnergy = scaledBands.subList(4, 10).average().toFloat(),
            highEnergy = scaledBands.subList(10, 16).average().toFloat(),
            bpm = bpm, beatPhase = beatPhase.takeIf { bpm != null },
            onsetEvents = onsets.takeDue(timelineUs, sampleTime, 1f),
            waveform = waveform.map { it * gain },
        )
        val source = texture
        val imageGeometry = if (source != null) imageGeneratorGeometry(
            source.width, source.height, width, height, pipeline.imageGeneratorWidthScale(),
        ) else null
        val geometry = FxGeometry(source?.width ?: 1, source?.height ?: 1, width, height,
            contentRect = imageGeometry?.first ?: FxRect(0f, 0f, 1f, 1f),
            displayRect = imageGeometry?.second ?: FxRect(0f, 0f, 1f, 1f))
        // An empty graph has no output. A cleared encoder surface gives a valid black frame.
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (graph.nodes.isNotEmpty()) {
            val frame = FxFrameInput(sampleTime, frameSeconds, frameIndex, geometry, sourceTexture = source,
                audio = audio, channels = palette, onsetEpoch = onsets.epoch)
            val target = FxRenderTarget(0, width, height, alphaMode = FxAlphaMode.OPAQUE)
            val result = checkNotNull(engine).render(graph, frame, target)
            check(result !is FxRenderResult.Failure) { (result as FxRenderResult.Failure).message }
        }
        check(EGLExt.eglPresentationTimeANDROID(display, window, encoderUs * 1000L))
        check(EGL14.eglSwapBuffers(display, window)) { "Could not deliver the Cast video frame" }
    }

    fun end() {
        if (window == EGL14.EGL_NO_SURFACE) return
        try { makeCurrent(parking) } finally {
            EGL14.eglDestroySurface(display, window)
            window = EGL14.EGL_NO_SURFACE
        }
    }

    private fun makeCurrent(surface: EGLSurface) {
        check(surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, surface, surface, context)) {
            "Could not bind the Cast encoder EGL surface"
        }
    }

    private fun upload(artwork: Bitmap) {
        GLES30.glGenTextures(1, textureNames, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureNames[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        val scale = minOf(1f, 1280f / maxOf(artwork.width, artwork.height))
        val bitmap = Bitmap.createBitmap(artwork, 0, 0, artwork.width, artwork.height,
            Matrix().apply { setScale(scale, -scale) }, true)
        try {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            texture = FxTexture(textureNames[0], bitmap.width, bitmap.height,
                alphaMode = if (bitmap.isPremultiplied) FxAlphaMode.PREMULTIPLIED else FxAlphaMode.STRAIGHT,
                colorEncoding = FxColorEncoding.SRGB)
        } finally { if (bitmap !== artwork) bitmap.recycle() }
    }

    override fun close() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        runCatching { end() }
        if (parking != EGL14.EGL_NO_SURFACE && runCatching { makeCurrent(parking) }.isSuccess) {
            runCatching { engine?.close() }
            if (textureNames[0] != 0) GLES30.glDeleteTextures(1, textureNames, 0)
        }
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (parking != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, parking)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }
}
