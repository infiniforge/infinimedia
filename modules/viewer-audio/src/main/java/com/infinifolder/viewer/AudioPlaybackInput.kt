package com.infinifolder.viewer

import android.content.Context
import android.net.Uri
import com.infinifolder.archive.RangeCachedBlockDevice
import com.infinifolder.audio.AudioProcessing
import com.infinifolder.audio.AudioPreparationRequiredException
import com.infinifolder.audio.engine.EncodedAudioPlayback
import com.infinifolder.audio.AudioWaveSource
import com.infinifolder.audio.decoder.UniversalAudioDecoder
import com.infinifolder.storage.BlockDeviceSource
import com.infinifolder.storage.StreamBlockDevice
import io.github.gretchycat.infinistream.*
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean

/** Host-owned encoded input/lease. Parsers and codec decisions remain in Sound. */
class AudioPlaybackInput private constructor(
    private var shared: SharedPositionalResource?,
    private var staged: MediaSourceAdapter.StagedSource?,
    private val stage: () -> MediaSourceAdapter.StagedSource,
    private val preferPortable: Boolean = false,
    internal val canStreamEncoded: Boolean = false,
    private val sequential: SourceResource? = null,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    val metadata: StreamMetadata = shared?.metadata ?: sequential?.metadata
        ?: FileSourceResource(staged?.file ?: throw IOException("No audio input")).metadata
    val file: File? get() = synchronized(lock) { staged?.file }
    val resource: SourceResource get() = synchronized(lock) {
        checkOpen()
        shared ?: sequential ?: FileSourceResource(staged?.file ?: throw IOException("No audio input"))
    }
    val access: String get() = synchronized(lock) {
        when {
            shared != null -> "positional-source"
            sequential != null -> "sequential-source"
            else -> "file"
        }
    }
    private fun checkOpen() {
        if (closed.get() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Audio input closed or cancelled")
    }

    fun openWaveSource(output: File, fileOverride: File? = null, reportDiagnostics: Boolean = true,
        cancelled: () -> Boolean = { false }, outputOptions: com.infinifolder.audio.PcmOutputOptions? = null,
        allowFullPreparation: Boolean = true): AudioWaveSource {
        checkOpen()
        if (sequential != null) throw AudioPreparationRequiredException(sequential.metadata.name ?: "audio")
        fun decode(file: File?): AudioWaveSource = when {
            outputOptions != null && file != null -> AudioProcessing.openWaveSource(file,output,outputOptions,cancelled,allowFullPreparation)
            outputOptions != null -> AudioProcessing.openWaveSource(resource,output,outputOptions,cancelled,allowFullPreparation)
            file != null -> UniversalAudioDecoder.openWaveSource(file,output,reportDiagnostics,cancelled,allowFullPreparation)
            else -> UniversalAudioDecoder.openWaveSource(resource, output, reportDiagnostics, cancelled, preferPortable, allowFullPreparation)
        }
        val local = fileOverride ?: file
        if (local != null) return decode(local)
        try { return decode(null) }
        catch (cancel: InterruptedIOException) { throw cancel }
        catch (error: Exception) {
            checkOpen()
            if (cancelled()) throw InterruptedIOException("Audio input cancelled")
            if (!allowFullPreparation) throw error
            // Preserve decoders/providers which work only with the existing staged-file route.
            com.infinifolder.storage.DiagnosticLog.record("audio.source.staging", "reason=direct-open-failed", error)
            val old = synchronized(lock) { shared.also { shared = null } }
            runCatching { old?.close() }.onFailure { close ->
                com.infinifolder.storage.DiagnosticLog.record("audio.source.close.warning", error = close)
            }
            val replacement = stage()
            synchronized(lock) {
                if (closed.get() || cancelled() || Thread.currentThread().isInterrupted) {
                    replacement.close()
                    throw InterruptedIOException("Audio staging cancelled")
                }
                staged = replacement
            }
            return decode(replacement.file)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            val owners = synchronized(lock) { (shared to staged).also { shared = null; staged = null } }
            try { owners.first?.close() } finally { owners.second?.close() }
        }
    }

    companion object {
        fun open(context: Context, uri: Uri, name: String, requiresFile: Boolean = false,
            metadataOnly: Boolean = false, sourceUri: Uri = uri, streamingPlayback: Boolean = false): AudioPlaybackInput {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Audio input cancelled")
            val stage = { MediaSourceAdapter.stage(context, uri, name) }
            val canStream = streamingPlayback && !requiresFile && EncodedAudioPlayback.supports(name)
            if (requiresFile || MediaSourceAdapter.resolveLocalFile(context, uri)?.canRead() == true)
                return AudioPlaybackInput(null, stage(), stage, canStreamEncoded = canStream)
            val sequential = if (canStream) {
                { MediaSourceAdapter.resource(context, uri) }
            } else null
            val source = MediaSourceAdapter.openStreamingPositionalSource(context, uri)
                ?: return withoutPositional(stage, sequential, name)
            val remotePlayback = !metadataOnly && (sourceUri.scheme.equals("sftp", true) || sourceUri.scheme.equals("sshfs", true))
            return select(source, stage, if (metadataOnly) { { false } } else AudioProcessing::requiresLocalFileForPlayback,
                name, remotePlayback, sequential)
        }

        private fun withoutPositional(stage: () -> MediaSourceAdapter.StagedSource,
            streaming: (() -> SourceResource)?, name: String): AudioPlaybackInput {
            val source = streaming?.invoke() ?: return AudioPlaybackInput(null, stage(), stage)
            val description = source.metadata.copy(name = source.metadata.name ?: name,
                capabilities = setOf(Capability.READ, Capability.REOPEN))
            val sequential = object : SourceResource {
                override val metadata = description
                override fun open() = source.open()
            }
            return AudioPlaybackInput(null, null, stage, canStreamEncoded = true, sequential = sequential)
        }

        /** Also used by contract tests; unsupported capability is distinct from a read failure. */
        fun select(source: ByteSource, stage: () -> MediaSourceAdapter.StagedSource,
            needsFile: (SourceResource) -> Boolean, name: String = "audio", remotePlayback: Boolean = false,
            streaming: (() -> SourceResource)? = null): AudioPlaybackInput {
            val info = try {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Audio input cancelled")
                source.metadata
            } catch (error: Throwable) {
                try { source.close() } catch (close: Throwable) { if (close !== error) error.addSuppressed(close) }
                throw error
            }
            if (source !is PositionalReadable || info.length == null) {
                source.close()
                return withoutPositional(stage, streaming, name)
            }
            var shared: SharedPositionalResource? = null
            try {
                val description = info.copy(name = info.name ?: name)
                // Group small decoder reads before crossing the provider boundary.
                val input = if (remotePlayback) BlockDeviceSource(
                    RangeCachedBlockDevice(StreamBlockDevice(source), maxCachedBlocks = 8), description
                ) else source
                shared = SharedPositionalResource(input, description)
                val preferPortable = remotePlayback &&
                    name.substringAfterLast('.', "").lowercase() in setOf("mp3", "m4a", "m4b", "m4r")
                if (!needsFile(shared)) return AudioPlaybackInput(shared, null, stage, preferPortable,
                    canStreamEncoded = streaming != null)
            } catch (error: Throwable) {
                try { if (shared == null) source.close() else shared.close() }
                catch (close: Throwable) { if (close !== error) error.addSuppressed(close) }
                throw error
            }
            shared.close()
            return AudioPlaybackInput(null, stage(), stage)
        }
    }
}
