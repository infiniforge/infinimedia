package com.infinifolder.audio.decoder

import com.infinifolder.audio.AudioBytes
import com.infinifolder.audio.AudioDecodeObserver
import com.infinifolder.audio.AudioDecodeRequest
import com.infinifolder.audio.AudioDecodeResult
import com.infinifolder.audio.AudioFileProcessor
import com.infinifolder.audio.AudioInput
import com.infinifolder.audio.AudioPreparation
import com.infinifolder.audio.AudioPreparationObserver
import com.infinifolder.audio.AudioProbe
import com.infinifolder.audio.AudioProcessing
import com.infinifolder.audio.AudioProcessor
import com.infinifolder.audio.AudioWaveSource
import com.infinifolder.audio.DecoderPreference
import com.infinifolder.audio.StreamAudioInput
import com.infinifolder.audio.diagnostics.AudioPlaybackDiagnostics
import com.infinifolder.audio.model.AudioPcmData
import io.github.gretchycat.infinistream.SourceResource
import java.io.File
import java.io.InterruptedIOException

/** Connects library decode events to the existing playback reports. */
object UniversalAudioDecoder {
    private val processor: AudioProcessor = AudioProcessing
    private val fileProcessor = AudioFileProcessor()
    private val diagnostics = object : AudioDecodeObserver {
        override fun decoded(result: AudioDecodeResult) {
            AudioPlaybackDiagnostics.recordDecoderResult(result.decoder, result.pcm, sourceFormat = result.sourceFormat)
        }
        override fun warning(decoder: String, error: Throwable) {
            AudioPlaybackDiagnostics.recordParserWarning("Decoder $decoder failed: ${error.message}", error)
        }
        override fun unsupported() {
            AudioPlaybackDiagnostics.recordDecoderResult("UniversalAudioDecoder", null)
        }
    }

    val SUPPORTED_EXTENSIONS: Set<String> get() = AudioProcessing.supportedExtensions

    fun isSupported(bytes: ByteArray, extension: String? = null): Boolean =
        processor.isSupported(AudioProbe(bytes, extension))

    fun decode(bytes: ByteArray, extension: String? = null, file: File? = null, reportDiagnostics: Boolean = true): AudioPcmData? =
        processor.decode(AudioDecodeRequest(bytes, extension, file), if (reportDiagnostics) diagnostics else null)?.pcm

    fun prepareForOutput(source: File, destination: File, reportDiagnostics: Boolean = true,
        cancelled: () -> Boolean = { false }): AudioPreparation =
        AudioProcessing.prepareForOutput(source, destination,
            observer = preparationObserver(reportDiagnostics, cancelled), cancelled = cancelled)

    fun openWaveSource(source: File, destination: File, reportDiagnostics: Boolean = true,
        cancelled: () -> Boolean = { false }, allowFullPreparation: Boolean = true): AudioWaveSource =
        AudioProcessing.openPlaybackSource(source, destination, preparationObserver(reportDiagnostics, cancelled),
            cancelled, allowFullPreparation)

    fun openWaveSource(source: SourceResource, destination: File, reportDiagnostics: Boolean = true,
        cancelled: () -> Boolean = { false }, preferPortable: Boolean = false,
        allowFullPreparation: Boolean = true): AudioWaveSource {
        val observer = preparationObserver(reportDiagnostics, cancelled)
        if (!preferPortable) return AudioProcessing.openPlaybackSource(source, destination, observer, cancelled, allowFullPreparation)
        // The portable AAC backend uses the MP4 sample table and decodes forward,
        // avoiding Android decoder seeks for each PCM block.
        val input = StreamAudioInput(source)
        val cancellable = object : AudioInput by input {
            override fun open(): AudioBytes {
                if (cancelled()) throw InterruptedIOException("Audio input cancelled")
                val bytes = input.open()
                return object : AudioBytes by bytes {
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                        if (cancelled()) throw InterruptedIOException("Audio input cancelled")
                        return bytes.readAt(position, buffer, offset, length)
                    }
                }
            }
        }
        return fileProcessor.openWaveSource(cancellable, destination, DecoderPreference.PORTABLE_FIRST,
            observer, cancelled, source.metadata, allowFullPreparation)
    }

    private fun preparationObserver(reportDiagnostics: Boolean, cancelled: () -> Boolean): AudioPreparationObserver? =
        if (reportDiagnostics) object : AudioPreparationObserver {
            override fun warning(decoder: String, error: Throwable) {
                if (!cancelled()) diagnostics.warning(decoder, error)
            }
            override fun prepared(result: AudioPreparation) {
                if (!cancelled()) AudioPlaybackDiagnostics.recordPreparationResult(result)
            }
        } else null
}
