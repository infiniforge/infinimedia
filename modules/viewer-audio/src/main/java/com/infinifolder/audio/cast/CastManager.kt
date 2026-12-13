package com.infinifolder.audio.cast

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.HlsVideoSegmentFormat
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.infinifolder.viewer.AudioPlayerService
import com.infinifolder.viewer.AudioTrack
import com.infinifolder.viewer.FxEffectPipeline
import com.infinifolder.viewer.FxPipelineSnapshot
import com.infinifolder.viewer.PlaylistMediaKind
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Future

internal enum class CastStatusTarget { CURRENT, QUEUED, WAIT, REPLACED }

internal fun castStatusTarget(active: String, previous: String?, queued: String?, reported: String?,
    confirmed: Boolean): CastStatusTarget = when {
    reported == active -> CastStatusTarget.CURRENT
    reported != null && reported == queued -> CastStatusTarget.QUEUED
    reported == null -> if (confirmed) CastStatusTarget.CURRENT else CastStatusTarget.WAIT
    reported == previous || !confirmed -> CastStatusTarget.WAIT
    else -> CastStatusTarget.REPLACED
}

/** Google Cast sender; session and playback callbacks live with the audio service. */
object CastManager {
    interface Listener {
        fun onCastStateChanged(isCasting: Boolean, device: String?)
        fun onCastPlaybackStateChanged(isPlaying: Boolean)
    }
    internal interface LocalVideo {
        fun pauseForCast(): Pair<Long, Boolean>
        fun resumeFromCast(positionMs: Long, playing: Boolean)
        fun chooseNextVisualization(): FxPipelineSnapshot? = null
        fun applyQueuedVisualization(snapshot: FxPipelineSnapshot) {}
    }

    internal var localVideo: LocalVideo? = null
    @Volatile private var visualization = FxEffectPipeline.lineArtPreset()
    internal fun updateVisualization(selection: FxPipelineSnapshot) { visualization = selection }

    @Volatile var supportsVideoOutput = false
        private set
    internal fun canCastVideo(track: AudioTrack): Boolean =
        supportsVideoOutput && hasConnectedSession && AudioTranscoder.videoMimeType(track) != null
    private var pausedLocalVideo: Pair<Long, Boolean>? = null

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private var castContext: CastContext? = null
    private var service: AudioPlayerService? = null
    private var server: CastMediaServer? = null
    @Volatile private var remote: RemoteMediaClient? = null
    private var attachedSession: CastSession? = null
    @Volatile private var acceptsCommands = false
    @Volatile var isBuffering = false
        private set
    @Volatile var isCasting = false
        private set
    @Volatile var isCastingVideo = false
        private set
    @Volatile var isRemotePlaying = false
        private set
    @Volatile var positionMs = 0L
        private set
    @Volatile var durationMs = 0L
        private set
    @Volatile var deviceName: String? = null
        private set
    /** A connected receiver can be ready before there is a track to send. */
    val hasConnectedSession: Boolean get() = remote != null && acceptsCommands
    private var lastLoadedKey: String? = null
    private var completedKey: String? = null
    private var pendingLoad = false
    @Volatile private var playWhenReady = false
    val isPlayRequested: Boolean get() = playWhenReady
    private var pendingSeek: Long? = null
    private var loadingUrl: String? = null
    private var suppressResume = false
    @Volatile private var loadSequence = 0L
    private var lastRemoteState: Pair<Int, Int>? = null
    private var activeUrl: String? = null
    private var confirmedUrl: String? = null
    private var previousUrl: String? = null
    private var appendAttemptedFor: String? = null
    private var failedUrl: String? = null
    @Volatile private var continuousTimeline: List<AudioTranscoder.TimelineEntry>? = null
    @Volatile internal var analysisSeekRevision = 0L
        private set
    @Volatile private var receiverPositionMs = 0L
    @Volatile private var receiverPositionUpdatedAtMs = 0L
    /** Absolute position in the composite stream, used by the handset PCM analyzer. */
    val analysisPositionMs: Long get() {
        val position = receiverPositionMs
        val updatedAt = receiverPositionUpdatedAtMs
        if (!isRemotePlaying || updatedAt <= 0L) return position
        val elapsed = (SystemClock.elapsedRealtime() - updatedAt).coerceAtLeast(0L)
        val limit = continuousTimeline?.let(::durationMsTotal) ?: Long.MAX_VALUE
        return (position + elapsed).coerceAtMost(limit)
    }
    /** Track-relative interpolated position for smooth UI updates between receiver callbacks. */
    val displayPositionMs: Long get() {
        val timeline = continuousTimeline
        if (timeline.isNullOrEmpty()) return analysisPositionMs
        val absolute = analysisPositionMs
        val entry = timeline.lastOrNull { it.startMs <= absolute } ?: timeline.first()
        return (absolute - entry.startMs).coerceIn(0L, entry.durationMs)
    }
    val displayDurationMs: Long get() {
        val timeline = continuousTimeline
        if (timeline.isNullOrEmpty()) return durationMs
        val absolute = analysisPositionMs
        return (timeline.lastOrNull { it.startMs <= absolute } ?: timeline.first()).durationMs
    }
    private var prepareTask: Future<*>? = null
    private var nextPreparationTask: Future<*>? = null
    private var preparingContinuous = false
    private data class QueuedTrack(val track: AudioTrack, val url: String, val info: MediaInfo,
        val video: Boolean = track.mediaKind == PlaylistMediaKind.VIDEO,
        val visualization: FxPipelineSnapshot? = null,
        val timeline: List<AudioTranscoder.TimelineEntry>? = null)
    private var queuedNext: QueuedTrack? = null
    private var queuedInsertPending = false
    private var refreshQueueAfterLoad = false

    fun addListener(listener: Listener) { listeners.addIfAbsent(listener) }
    fun removeListener(listener: Listener) { listeners.remove(listener) }

    private fun updateListeners() {
        listeners.forEach { it.onCastStateChanged(isCasting, deviceName); it.onCastPlaybackStateChanged(isRemotePlaying) }
    }

    private val progress = RemoteMediaClient.ProgressListener { position, duration ->
        if (acceptsCommands && !pendingLoad && activeUrl != null && remote?.mediaInfo?.contentId == activeUrl) {
            updateReceiverPosition(position)
            if (continuousTimeline != null) updateContinuousPosition(receiverPositionMs)
            else {
                positionMs = receiverPositionMs
                durationMs = duration.coerceAtLeast(0)
                service?.onCastProgress(positionMs, durationMs)
            }
            remote?.let(::appendNext)
        }
    }
    private val remoteCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val client = remote ?: return
            if (!acceptsCommands || pendingLoad || !isCasting || activeUrl == null) return
            val status = client.mediaStatus
            val receiverUrl = client.mediaInfo?.contentId ?: status?.queueItems
                ?.firstOrNull { it.itemId == status.currentItemId }?.media?.contentId
            val current = activeUrl ?: return
            // A load result can arrive ahead of its status broadcast.
            when (castStatusTarget(current, previousUrl, queuedNext?.url, receiverUrl, confirmedUrl == current)) {
                CastStatusTarget.WAIT -> return
                CastStatusTarget.REPLACED -> { leaveReceiver(); return }
                CastStatusTarget.QUEUED -> Unit
                CastStatusTarget.CURRENT -> confirmedUrl = current
            }
            if (client.playerState == MediaStatus.PLAYER_STATE_IDLE &&
                client.idleReason in setOf(MediaStatus.IDLE_REASON_CANCELED, MediaStatus.IDLE_REASON_INTERRUPTED)) {
                leaveReceiver()
                return
            }
            if (client.playerState != MediaStatus.PLAYER_STATE_IDLE) {
                updateReceiverPosition(client.approximateStreamPosition)
                if (receiverUrl == activeUrl && continuousTimeline == null) {
                    positionMs = receiverPositionMs
                    durationMs = client.streamDuration.coerceAtLeast(0)
                } else if (receiverUrl == activeUrl) updateContinuousPosition(receiverPositionMs)
            }
            isRemotePlaying = client.isPlaying
            isBuffering = client.isBuffering
            when {
                isRemotePlaying -> playWhenReady = true
                client.isPaused -> playWhenReady = false
            }
            val queued = queuedNext
            if (!pendingLoad && isCasting && queued != null && receiverUrl == queued.url) {
                queuedNext = null
                queuedInsertPending = false
                continuousTimeline?.let { updateContinuousPosition(durationMsTotal(it)) }
                if (service?.onCastAdvanced(queued.track) {
                        queued.visualization?.let { localVideo?.applyQueuedVisualization(it) }
                    } == true) {
                    val oldUrl = activeUrl
                    previousUrl = oldUrl
                    activeUrl = queued.url
                    confirmedUrl = queued.url
                    appendAttemptedFor = null
                    continuousTimeline = queued.timeline
                    positionMs = receiverPositionMs
                    durationMs = client.streamDuration.coerceAtLeast(0)
                    isCastingVideo = queued.video
                    failedUrl = null
                    lastLoadedKey = key(queued.track)
                    completedKey = null
                    service?.setCastAnalysisSource(if (queued.track.mediaKind == PlaylistMediaKind.AUDIO)
                        server?.analysisResource(queued.url) else null)
                    queued.timeline?.let { updateContinuousPosition(receiverPositionMs) }
                    server?.activateVisualization(queued.url) { visualization }
                    server?.retire(oldUrl)
                    updateListeners()
                    com.infinifolder.storage.DiagnosticLog.record("cast.queue.advanced", "file=${queued.track.fileName}")
                    removePlayedQueueItems(client)
                    appendNext(client)
                } else {
                    // The playlist changed while the receiver was transitioning.
                    server?.retire(queued.url)
                    service?.onCastTrackComplete()
                    return
                }
            }
            val state = client.playerState to client.idleReason
            if (state != lastRemoteState) {
                lastRemoteState = state
                com.infinifolder.storage.DiagnosticLog.record(
                    "cast.receiver.status",
                    "state=${client.playerState} idleReason=${client.idleReason} playing=${client.isPlaying} buffering=${client.isBuffering} positionMs=$positionMs durationMs=$durationMs"
                )
            }
            val currentUrl = activeUrl
            if (!pendingLoad && isCasting && currentUrl != null && failedUrl != currentUrl &&
                client.playerState == MediaStatus.PLAYER_STATE_IDLE && client.idleReason == MediaStatus.IDLE_REASON_ERROR &&
                (receiverUrl == null || receiverUrl == currentUrl)) {
                service?.currentTrack?.takeIf { key(it) == lastLoadedKey }?.let { track ->
                    failedUrl = currentUrl
                    com.infinifolder.storage.DiagnosticLog.record("cast.track.skipped", "file=${track.fileName} reason=receiver-error")
                    if (currentUrl.endsWith("/visual.m3u8")) {
                        service?.onCastError("Cast visualization interrupted. Playing audio instead.")
                        load(track, positionMs, playWhenReady, initial = false, attemptVisualization = false)
                    } else if (continuousTimeline != null) {
                        load(track, positionMs, playWhenReady, initial = false, attemptContinuous = false)
                    } else service?.onCastTrackFailed(track)
                }
                return
            }
            listeners.forEach { it.onCastPlaybackStateChanged(isRemotePlaying) }
            if (isCasting) service?.onCastStateUpdate(isRemotePlaying, isBuffering)
            if (client.playerState != MediaStatus.PLAYER_STATE_IDLE) appendNext(client)
            val key = lastLoadedKey
            if (client.playerState == MediaStatus.PLAYER_STATE_IDLE &&
                client.idleReason == MediaStatus.IDLE_REASON_FINISHED && key != null && completedKey != key) {
                val hasQueuedItem = queuedNext?.let { next ->
                    client.mediaStatus?.queueItems?.any { it.media?.contentId == next.url } == true
                } == true
                if (!hasQueuedItem) finishTrack()
                else {
                    // Give the native queue its transition, but recover if it never advances.
                    val sequence = loadSequence
                    val url = activeUrl
                    main.postDelayed({
                        if (acceptsCommands && !pendingLoad && sequence == loadSequence && activeUrl == url &&
                            client.playerState == MediaStatus.PLAYER_STATE_IDLE &&
                            client.idleReason == MediaStatus.IDLE_REASON_FINISHED && completedKey != lastLoadedKey)
                            finishTrack()
                    }, 1_500L)
                }
            }
        }
    }
    private fun finishTrack() {
        continuousTimeline?.let { updateContinuousPosition(durationMsTotal(it)) }
        completedKey = lastLoadedKey
        service?.onCastTrackComplete()
    }

    private fun leaveReceiver() {
        acceptsCommands = false
        castContext?.sessionManager?.endCurrentSession(false)
    }

    private fun updateReceiverPosition(position: Long) {
        receiverPositionMs = position.coerceAtLeast(0)
        receiverPositionUpdatedAtMs = SystemClock.elapsedRealtime()
    }
    private fun attach(session: CastSession) {
        remote?.unregisterCallback(remoteCallback)
        remote?.removeProgressListener(progress)
        remote = session.remoteMediaClient
        lastRemoteState = null
        remote?.registerCallback(remoteCallback)
        remote?.addProgressListener(progress, 1000)
        deviceName = session.castDevice?.friendlyName
        supportsVideoOutput = session.castDevice?.hasCapability(CastDevice.CAPABILITY_VIDEO_OUT) == true
    }
    private fun connect(session: CastSession, resumed: Boolean) {
        attachedSession = session
        acceptsCommands = true
        attach(session)
        val player = service ?: return
        if (resumed) {
            val receiverUrl = remote?.mediaInfo?.contentId
            val ownedMedia = receiverUrl != null && (receiverUrl == activeUrl || receiverUrl == queuedNext?.url)
            if (ownedMedia) remoteCallback.onStatusUpdated()
            else if (isCasting) {
                // A receiver can advance during a reconnect. Only resume URLs
                // we own, including the next item, and leave foreign media alone.
                leaveReceiver()
                return
            }
            updateListeners()
            return
        }
        player.resetCastFailures()
        val track = player.currentTrack
        if (track == null || track.mediaKind !in setOf(PlaylistMediaKind.AUDIO, PlaylistMediaKind.VIDEO)) {
            updateListeners()
            return
        }
        if (track.mediaKind == PlaylistMediaKind.VIDEO && !canCastVideo(track)) {
            player.onCastError("This video needs a Cast screen and a compatible MP4 or WebM source")
            disconnect()
            return
        }
        pausedLocalVideo = if (track.mediaKind == PlaylistMediaKind.VIDEO) localVideo?.pauseForCast() else null
        val wasPlaying = pausedLocalVideo?.second ?: (track.mediaKind == PlaylistMediaKind.VIDEO || player.isPlaying)
        val position = pausedLocalVideo?.first ?: player.currentPosition.toLong()
        player.pauseLocalForCast(cancelLoad = true)
        load(track, position, wasPlaying, initial = true)
    }

    private fun cancelPendingLoad() {
        loadSequence++
        prepareTask?.cancel(true)
        prepareTask = null
        nextPreparationTask?.cancel(true)
        nextPreparationTask = null
        preparingContinuous = false
        server?.retire(loadingUrl)
        loadingUrl = null
        pendingLoad = false
        pendingSeek = null
    }

    private fun endPlayback(restoreLocal: Boolean) {
        val wasCasting = isCasting
        val returnPosition = if (pendingLoad) pausedLocalVideo?.first ?: positionMs
            else displayPositionMs
        cancelPendingLoad()
        isCasting = false
        isCastingVideo = false
        isRemotePlaying = false
        isBuffering = false
        playWhenReady = false
        lastLoadedKey = null
        activeUrl = null
        confirmedUrl = null
        previousUrl = null
        appendAttemptedFor = null
        failedUrl = null
        continuousTimeline = null
        queuedNext = null
        queuedInsertPending = false
        refreshQueueAfterLoad = false
        positionMs = 0L
        durationMs = 0L
        updateReceiverPosition(0L)
        service?.setCastAnalysisSource(null)
        service?.resetCastFailures()
        server?.stop()
        server = null
        pausedLocalVideo = null
        updateListeners()
        if (wasCasting) service?.onCastStateUpdate(false, false)
        if (wasCasting && restoreLocal) {
            if (service?.currentTrack?.mediaKind == PlaylistMediaKind.VIDEO)
                localVideo?.resumeFromCast(returnPosition, false)
            else service?.resumeLocalFromCast(returnPosition, false)
        }
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) = connect(session, false)
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = connect(session, true)
        override fun onSessionEnded(session: CastSession, error: Int) {
            if (attachedSession !== session) return
            acceptsCommands = false
            attachedSession = null
            remote?.unregisterCallback(remoteCallback)
            remote?.removeProgressListener(progress)
            remote = null
            deviceName = null
            supportsVideoOutput = false
            endPlayback(restoreLocal = !suppressResume)
            suppressResume = false
        }
        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionStartFailed(session: CastSession, error: Int) { service?.onCastError("Could not connect to Cast device") }
        override fun onSessionEnding(session: CastSession) {
            if (attachedSession !== session) return
            val stopOwnedPlayback = acceptsCommands && isCasting
            acceptsCommands = false
            if (stopOwnedPlayback) runCatching { remote?.stop() }
        }
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            if (attachedSession === session) onSessionEnded(session, error)
            service?.onCastError("Could not resume Cast session")
        }
        override fun onSessionSuspended(session: CastSession, reason: Int) {
            if (attachedSession !== session) return
            acceptsCommands = false
            updateReceiverPosition(analysisPositionMs)
            cancelPendingLoad()
            isRemotePlaying = false
            isBuffering = isCasting
            updateListeners()
            service?.onCastStateUpdate(false, isBuffering)
        }
    }
    fun initialize(context: Context, player: AudioPlayerService) {
        service = player
        try {
            castContext = CastContext.getSharedInstance(context.applicationContext)
            castContext?.sessionManager?.addSessionManagerListener(sessionListener, CastSession::class.java)
            castContext?.sessionManager?.currentCastSession?.takeIf { it.isConnected }?.let { connect(it, true) }
        } catch (error: Exception) {
            android.util.Log.w("CastManager", "Google Cast unavailable", error)
        }
    }
    fun release() {
        runCatching { castContext?.sessionManager?.removeSessionManagerListener(sessionListener, CastSession::class.java) }
        remote?.unregisterCallback(remoteCallback)
        remote?.removeProgressListener(progress)
        acceptsCommands = false
        attachedSession = null
        remote = null
        deviceName = null
        supportsVideoOutput = false
        endPlayback(restoreLocal = false)
        suppressResume = false
        service = null
        castContext = null
    }
    private fun key(track: AudioTrack) = "${track.uri}:${track.startByte}:${track.lengthBytes}"
    private fun sameTrack(a: AudioTrack, b: AudioTrack) = key(a) == key(b)
    private fun mediaInfo(track: AudioTrack, url: String): MediaInfo {
        val type = if (track.mediaKind == PlaylistMediaKind.VIDEO) MediaMetadata.MEDIA_TYPE_MOVIE
            else MediaMetadata.MEDIA_TYPE_MUSIC_TRACK
        val meta = MediaMetadata(type).apply {
            putString(MediaMetadata.KEY_TITLE, track.title)
            if (type == MediaMetadata.MEDIA_TYPE_MUSIC_TRACK) {
                track.artist?.let { putString(MediaMetadata.KEY_ARTIST, it) }
                track.album?.let { putString(MediaMetadata.KEY_ALBUM_TITLE, it) }
            }
        }
        return MediaInfo.Builder(url).setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(AudioTranscoder.castMimeType(track)).setMetadata(meta)
            .apply { if (track.durationMs > 0) setStreamDuration(track.durationMs) }.build()
    }

    private fun visualizationMediaInfo(track: AudioTrack, url: String, durationMs: Long): MediaInfo {
        val meta = MediaMetadata(MediaMetadata.MEDIA_TYPE_GENERIC).apply {
            putString(MediaMetadata.KEY_TITLE, track.title)
            track.artist?.let { putString(MediaMetadata.KEY_SUBTITLE, it) }
        }
        return MediaInfo.Builder(url).setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType("application/vnd.apple.mpegurl").setStreamDuration(durationMs)
            .setHlsVideoSegmentFormat(HlsVideoSegmentFormat.MPEG2_TS)
            .setHlsSegmentFormat(HlsSegmentFormat.TS_AAC)
            .setMetadata(meta).build()
    }

    private fun continuousMediaInfo(track: AudioTrack, url: String, duration: Long): MediaInfo {
        val meta = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
            putString(MediaMetadata.KEY_TITLE, "${track.title} and playlist")
            track.artist?.let { putString(MediaMetadata.KEY_ARTIST, it) }
            track.album?.let { putString(MediaMetadata.KEY_ALBUM_TITLE, it) }
        }
        return MediaInfo.Builder(url).setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType("audio/wav").setMetadata(meta).setStreamDuration(duration.coerceAtLeast(1)).build()
    }

    private fun updateContinuousPosition(position: Long) {
        val timeline = continuousTimeline ?: return
        if (timeline.isEmpty()) return
        val entry = timeline.lastOrNull { it.startMs <= position } ?: timeline.first()
        val relative = (position - entry.startMs).coerceIn(0, entry.durationMs)
        positionMs = relative
        durationMs = entry.durationMs
        lastLoadedKey = key(entry.track)
        service?.onCastTimelinePosition(entry.playlistIndex, entry.track, relative, entry.durationMs)
    }

    private fun seekPosition(position: Long): Long {
        val timeline = continuousTimeline ?: return position.coerceAtLeast(0)
        val current = service?.currentTrack
        val index = service?.currentIndex
        val entry = timeline.firstOrNull { it.playlistIndex == index && current != null && sameTrack(it.track, current) }
            ?: timeline.firstOrNull()
            ?: return position.coerceAtLeast(0)
        return (entry.startMs + position.coerceAtLeast(0).coerceAtMost(entry.durationMs)).coerceAtMost(durationMsTotal(timeline))
    }

    private fun durationMsTotal(timeline: List<AudioTranscoder.TimelineEntry>): Long =
        timeline.lastOrNull()?.let { it.startMs + it.durationMs } ?: 0L

    private fun queueItem(info: MediaInfo, autoplay: Boolean): MediaQueueItem =
        MediaQueueItem.Builder(info).setAutoplay(autoplay).setPreloadTime(45.0).build()

    private fun queuedMedia(track: AudioTrack, mediaServer: CastMediaServer): QueuedTrack? {
        val url = mediaServer.getStreamUrl(track) ?: return null
        mediaServer.prepareNext(url)
        return QueuedTrack(track, url, mediaInfo(track, url))
    }

    /** Retain only the current item and any future items on the receiver. */
    private fun removePlayedQueueItems(client: RemoteMediaClient) {
        val status = client.mediaStatus ?: return
        val items = status.queueItems
        val currentIndex = items.indexOfFirst { it.itemId == status.currentItemId }
        if (currentIndex <= 0) return
        val old = items.take(currentIndex).map { it.itemId }.toIntArray()
        runCatching { client.queueRemoveItems(old, null) }
    }

    private fun nextSelection() = service?.let { player ->
        player.nextCastSelection(continuousTimeline?.lastOrNull()?.playlistIndex ?: player.currentIndex)
    }

    private fun appendNext(client: RemoteMediaClient) {
        if (!acceptsCommands || !isCasting || pendingLoad || queuedNext != null ||
            queuedInsertPending || nextPreparationTask != null ||
            client.mediaInfo?.contentId != activeUrl || client.mediaStatus?.queueItems.isNullOrEmpty()) return
        val selection = nextSelection() ?: return
        val track = selection.track
        val mediaServer = server ?: return
        val currentUrl = activeUrl ?: return
        var warmVisualization = supportsVideoOutput && track.mediaKind == PlaylistMediaKind.AUDIO
        if (warmVisualization && currentUrl.endsWith("/visual.m3u8")) {
            val remaining = displayDurationMs - displayPositionMs
            if (remaining > 30_000L) return
            if (isBuffering || !mediaServer.canWarmNextVisualization(currentUrl, displayPositionMs)) {
                if (remaining > 5_000L) return
                // Keep the automatic transition queued when the renderer has no time to spare.
                warmVisualization = false
            }
        }
        if (appendAttemptedFor == key(track)) return
        appendAttemptedFor = key(track)
        val sequence = loadSequence
        fun publish(item: QueuedTrack) {
            queuedNext = item
            queuedInsertPending = true
            val request = runCatching { client.queueAppendItem(queueItem(item.info, true), null) }.getOrNull()
            if (request == null) {
                queuedInsertPending = false
                queuedNext = null
                mediaServer.retire(item.url)
                return
            }
            request.setResultCallback { result ->
                if (sequence != loadSequence || remote !== client || !acceptsCommands || queuedNext !== item)
                    return@setResultCallback
                queuedInsertPending = false
                if (!result.status.isSuccess) {
                    queuedNext = null
                    mediaServer.retire(item.url)
                    com.infinifolder.storage.DiagnosticLog.record("cast.queue.append.failed",
                        "file=${track.fileName} status=${result.status.statusCode}")
                }
                refreshDeferredQueue()
            }
        }
        if (warmVisualization) {
            val chosenPreset = localVideo?.chooseNextVisualization()
            val snapshot = chosenPreset ?: visualization
            nextPreparationTask = mediaServer.prepareVisualization(track, 0L, { snapshot },
                { sequence != loadSequence || remote !== client || !acceptsCommands }, initiallyQueued = true) { result ->
                main.post {
                    val stream = result.getOrNull()
                    if (sequence != loadSequence || remote !== client || !acceptsCommands) {
                        stream?.close()
                        return@post
                    }
                    nextPreparationTask = null
                    if (nextSelection()?.let { it.playlistIndex == selection.playlistIndex && sameTrack(it.track, track) } != true) {
                        stream?.close()
                        refreshDeferredQueue()
                        appendNext(client)
                        return@post
                    }
                    val url = stream?.let(mediaServer::registerVisualization)
                    if (url != null && stream != null) {
                        publish(QueuedTrack(track, url, visualizationMediaInfo(track, url, stream.durationMs),
                            video = true, visualization = chosenPreset))
                    } else {
                        stream?.close()
                        queuedMedia(track, mediaServer)?.let(::publish)
                    }
                    refreshDeferredQueue()
                }
            }
        } else if (!supportsVideoOutput) {
            val group = service?.continuousCastSelections(selection.playlistIndex).orEmpty()
            if (group.size < 2 || !sameTrack(group.first().track, track)) {
                queuedMedia(track, mediaServer)?.let(::publish)
                return
            }
            nextPreparationTask = mediaServer.prepareContinuous(group.map { it.track },
                { sequence != loadSequence || remote !== client || !acceptsCommands }) { result ->
                main.post {
                    val prepared = result.getOrNull()
                    if (sequence != loadSequence || remote !== client || !acceptsCommands) {
                        prepared?.close()
                        return@post
                    }
                    nextPreparationTask = null
                    val stillCurrent = nextSelection()?.let {
                        it.playlistIndex == selection.playlistIndex && sameTrack(it.track, track)
                    } == true
                    if (!stillCurrent) {
                        prepared?.close()
                    } else if (prepared != null && prepared.skipped.isEmpty() && !refreshQueueAfterLoad) {
                        val timeline = prepared.timeline.map { item ->
                            item.copy(playlistIndex = group[item.sourceOrdinal].playlistIndex)
                        }
                        val url = mediaServer.registerContinuous(prepared)
                        if (url != null) {
                            publish(QueuedTrack(track, url, continuousMediaInfo(track, url, durationMsTotal(timeline)),
                                timeline = timeline))
                        } else queuedMedia(track, mediaServer)?.let(::publish)
                    } else {
                        prepared?.close()
                        queuedMedia(track, mediaServer)?.let(::publish)
                    }
                    refreshDeferredQueue()
                }
            }
            if (nextPreparationTask == null) queuedMedia(track, mediaServer)?.let(::publish)
        } else queuedMedia(track, mediaServer)?.let(::publish)
    }

    /** Reuse an already buffered receiver item (or PCM group) for a manual Next. */
    internal fun skipToPrepared(track: AudioTrack, index: Int, onRejected: () -> Unit): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || pendingLoad || !acceptsCommands) return false
        val client = remote ?: return false
        if (client.mediaInfo?.contentId != activeUrl) return false
        val entry = continuousTimeline?.firstOrNull { it.playlistIndex == index && sameTrack(it.track, track) }
        val queued = queuedNext
        val item = client.mediaStatus?.queueItems?.firstOrNull {
            queued != null && sameTrack(queued.track, track) && it.media?.contentId == queued.url
        }
        if (entry == null && item == null) return false
        val sequence = loadSequence
        val request = runCatching {
            if (entry != null) client.seek(entry.startMs) else client.queueJumpToItem(checkNotNull(item).itemId, null)
        }.getOrNull() ?: return false
        request.setResultCallback { result ->
            if (sequence != loadSequence || remote !== client || !acceptsCommands) return@setResultCallback
            if (!result.status.isSuccess) main.post {
                if (sequence == loadSequence && acceptsCommands) onRejected()
            } else {
                analysisSeekRevision++
                setPlaying(true)
            }
        }
        return true
    }

    fun onQueueChanged() { main.post { refreshQueue() } }

    private fun refreshDeferredQueue() {
        if (!refreshQueueAfterLoad) return
        refreshQueueAfterLoad = false
        refreshQueue()
    }

    private fun refreshQueue() {
        val client = remote?.takeIf { acceptsCommands && isCasting } ?: return
        if (pendingLoad || queuedInsertPending || nextPreparationTask != null) {
            refreshQueueAfterLoad = true
            return
        }
        val current = service?.currentTrack ?: return
        val timeline = continuousTimeline
        if (timeline != null) {
            val remaining = timeline.dropWhile { it.playlistIndex != service?.currentIndex }.drop(1)
            val desired = service?.continuousCastSelections()?.drop(1).orEmpty()
            if (remaining.indices.any { desired.getOrNull(it)?.let { next ->
                    next.playlistIndex == remaining[it].playlistIndex && sameTrack(next.track, remaining[it].track)
                } != true }) {
                load(current, positionMs, playWhenReady, initial = false)
                return
            }
        }
        val desired = nextSelection()?.track
        val queued = queuedNext
        if (queued == null) {
            if (desired?.let(::key) != appendAttemptedFor) appendAttemptedFor = null
            appendNext(client)
            return
        }
        if (desired?.let { sameTrack(it, queued.track) } == true &&
            queued.timeline?.let { timeline ->
                val currentPlan = service?.continuousCastSelections(timeline.first().playlistIndex).orEmpty()
                timeline.indices.all { index -> currentPlan.getOrNull(index)?.let {
                    it.playlistIndex == timeline[index].playlistIndex && sameTrack(it.track, timeline[index].track)
                } == true }
            } != false) return
        val status = client.mediaStatus ?: return
        val item = status.queueItems.firstOrNull { it.media?.contentId == queued.url }
        if (item == null || item.itemId == status.currentItemId) {
            load(current, positionMs, playWhenReady, initial = false)
            return
        }
        val sequence = loadSequence
        queuedInsertPending = true
        val removal = runCatching { client.queueRemoveItems(intArrayOf(item.itemId), null) }.getOrNull()
        if (removal == null) {
            queuedInsertPending = false
            return
        }
        removal.setResultCallback { result ->
            if (sequence != loadSequence || remote !== client || !acceptsCommands || queuedNext !== queued)
                return@setResultCallback
            queuedInsertPending = false
            if (result.status.isSuccess) {
                queuedNext = null
                appendAttemptedFor = null
                server?.retire(queued.url)
                appendNext(client)
                refreshDeferredQueue()
            } else {
                load(current, positionMs, playWhenReady, initial = false)
            }
        }
    }

    private fun fallbackFromVisualization(token: String) {
        val url = activeUrl ?: return
        if (!acceptsCommands || pendingLoad || !url.endsWith("/$token/visual.m3u8") || failedUrl == url) return
        val player = service ?: return
        val track = player.currentTrack?.takeIf { key(it) == lastLoadedKey } ?: return
        failedUrl = url
        player.onCastError("Cast visualization interrupted. Playing audio instead.")
        load(track, displayPositionMs, playWhenReady, initial = false, attemptVisualization = false)
    }

    private fun load(track: AudioTrack, position: Long, autoplay: Boolean, initial: Boolean,
        attemptVisualization: Boolean = true, attemptContinuous: Boolean = true) {
        val player = service ?: return
        val client = remote?.takeIf { acceptsCommands } ?: return
        if (track.mediaKind == PlaylistMediaKind.VIDEO &&
            (!supportsVideoOutput || AudioTranscoder.videoMimeType(track) == null)
        ) {
            player.onCastError("This video needs a Cast screen and a compatible MP4 or WebM source")
            if (initial) {
                resumeLocalAfterCastFailure(player)
            } else player.onCastTrackFailed(track)
            return
        }
        val mediaServer = server ?: CastMediaServer(player.applicationContext) { token ->
            main.post { fallbackFromVisualization(token) }
        }.also { server = it }
        if (!mediaServer.start()) {
            player.onCastError("Could not start Cast stream")
            resumeLocalAfterCastFailure(player)
            return
        }
        cancelPendingLoad()
        val sequence = loadSequence
        playWhenReady = autoplay
        pendingLoad = true
        isCasting = true
        isBuffering = true
        isRemotePlaying = false
        positionMs = position
        durationMs = track.durationMs.coerceAtLeast(0)
        updateReceiverPosition(position)
        player.pauseLocalForCast()
        if (activeUrl != null && client.mediaInfo?.contentId == activeUrl) runCatching { client.pause() }
        updateListeners()
        player.onCastStateUpdate(false, true)
        queuedInsertPending = false
        appendAttemptedFor = null
        mediaServer.retire(queuedNext?.url)
        queuedNext = null
        if (supportsVideoOutput) {
            if (!attemptVisualization || track.mediaKind != PlaylistMediaKind.AUDIO) {
                loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
                return
            }
            val task = mediaServer.prepareVisualization(track, position, { visualization },
                { sequence != loadSequence || remote !== client || !acceptsCommands }) { result ->
                main.post {
                    val stream = result.getOrNull()
                    if (sequence != loadSequence || remote !== client || !acceptsCommands) {
                        stream?.close()
                        return@post
                    }
                    prepareTask = null
                    val url = stream?.let(mediaServer::registerVisualization)
                    if (url == null) {
                        stream?.close()
                        com.infinifolder.storage.DiagnosticLog.record("cast.visualization.prepare.failed",
                            error = result.exceptionOrNull())
                        player.onCastError("Cast visualization unavailable. Playing audio instead.")
                        loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
                    } else {
                        loadPerTrack(track, position, initial, sequence, player, client, mediaServer,
                            url to checkNotNull(stream).durationMs)
                    }
                }
            }
            if (task != null) prepareTask = task else
                loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
            return
        }
        val selections = player.continuousCastSelections()
        val candidates = selections.map { it.track }.ifEmpty { listOf(track) }
        val timelineIndexes = selections.map { it.playlistIndex }.ifEmpty { listOf(player.currentIndex) }
        // Exact-frame, positional sources can share one PCM stream across
        // adjacent tracks. Bound discovery so slow sources fall back to the SDK queue.
        if (!attemptContinuous || candidates.size < 2 || !sameTrack(candidates.first(), track)) {
            com.infinifolder.storage.DiagnosticLog.record(
                "cast.load.strategy",
                "mode=per-track initial=$initial queuedTracks=${candidates.size} file=${track.fileName}"
            )
            loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
            return
        }
        preparingContinuous = true
        val task = mediaServer.prepareContinuous(candidates, { sequence != loadSequence || remote !== client || !acceptsCommands }) { result ->
            main.post {
                if (!preparingContinuous || sequence != loadSequence || remote !== client || !acceptsCommands) {
                    result.getOrNull()?.close()
                    return@post
                }
                preparingContinuous = false
                prepareTask = null
                val prepared = result.getOrNull()
                if (prepared == null || prepared.skipped.isNotEmpty() || refreshQueueAfterLoad) {
                    prepared?.close()
                    com.infinifolder.storage.DiagnosticLog.record("cast.continuous.prepare.failed", "file=${track.fileName}", result.exceptionOrNull())
                    loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
                    return@post
                }
                val timeline = prepared.timeline.map { item ->
                    item.copy(playlistIndex = timelineIndexes.getOrElse(item.sourceOrdinal) { -1 })
                }
                val selectedEntry = timeline.firstOrNull { it.sourceOrdinal == 0 } ?: timeline.first()
                val selected = selectedEntry.track
                val url = mediaServer.registerContinuous(prepared)
                if (url == null) {
                    val fallback = selected
                    loadPerTrack(fallback, if (sameTrack(fallback, track)) position else 0L,
                        initial, sequence, player, client, mediaServer)
                    return@post
                }
                queuedNext = null
                val startAt = selectedEntry.startMs +
                    if (selectedEntry.sourceOrdinal == 0 && sameTrack(selectedEntry.track, track))
                        (pendingSeek ?: position).coerceIn(0L, selectedEntry.durationMs) else 0L
                val startPlaying = playWhenReady
                val info = continuousMediaInfo(selected, url, durationMsTotal(timeline))
                val request = MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(startPlaying)
                    .setCurrentTime(startAt).build()
                com.infinifolder.storage.DiagnosticLog.record("cast.continuous.load.requested",
                    "tracks=${timeline.size} skipped=${prepared.skipped.size} durationMs=${durationMsTotal(timeline)} positionMs=$startAt")
                loadingUrl = url
                fun complete(response: RemoteMediaClient.MediaChannelResult) {
                    if (sequence != loadSequence || remote !== client || !acceptsCommands) return
                    loadingUrl = null
                    if (response.status.isSuccess) {
                        pendingLoad = false
                        if (!player.onCastContinuousPrepared(timeline, prepared.skipped)) {
                            continuousTimeline = null
                            mediaServer.retire(url)
                            refreshQueueAfterLoad = true
                            refreshQueue()
                            return
                        }
                        val oldUrl = activeUrl
                        continuousTimeline = timeline
                        lastLoadedKey = key(selectedEntry.track); completedKey = null
                        previousUrl = oldUrl
                        activeUrl = url; confirmedUrl = null; failedUrl = null
                        updateReceiverPosition(startAt)
                        player.setCastAnalysisSource(mediaServer.analysisResource(url))
                        isCasting = true; isCastingVideo = false
                        applyPendingTransport(client, startPlaying, startAt)
                        updateContinuousPosition(startAt)
                        if (initial) player.pauseLocalForCast()
                        player.startCastMetadataScan()
                        com.infinifolder.storage.DiagnosticLog.record("cast.continuous.load.accepted",
                            "tracks=${timeline.size} status=${response.status.statusCode}")
                        mediaServer.retire(oldUrl)
                        updateListeners(); player.onCastStateUpdate(isRemotePlaying, isBuffering)
                        remoteCallback.onStatusUpdated()
                        appendNext(client)
                        if (refreshQueueAfterLoad) { refreshQueueAfterLoad = false; refreshQueue() }
                    } else {
                        mediaServer.retire(url)
                        continuousTimeline = null
                        com.infinifolder.storage.DiagnosticLog.record("cast.continuous.load.rejected",
                            "status=${response.status.statusCode} message=${response.status.statusMessage}")
                        val fallback = player.currentTrack ?: track
                        loadPerTrack(fallback, if (sameTrack(fallback, track)) position else 0L,
                            initial, sequence, player, client, mediaServer)
                    }
                }
                fun loadGroup() {
                    runCatching { client.load(request).setResultCallback(::complete) }.onFailure {
                        mediaServer.retire(url)
                        loadingUrl = null
                        loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
                    }
                }
                runCatching {
                    client.queueLoad(arrayOf(queueItem(info, startPlaying)), 0, MediaStatus.REPEAT_MODE_REPEAT_OFF,
                        startAt, null).setResultCallback { response ->
                        if (sequence != loadSequence || remote !== client || !acceptsCommands) return@setResultCallback
                        if (response.status.isSuccess) complete(response) else loadGroup()
                    }
                }.onFailure { loadGroup() }
            }
        }
        if (task == null) {
            preparingContinuous = false
            loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
        } else {
            prepareTask = task
            main.postDelayed({
                if (sequence != loadSequence || !preparingContinuous || !acceptsCommands) return@postDelayed
                preparingContinuous = false
                task.cancel(true)
                prepareTask = null
                loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
            }, 1_500L)
        }
    }

    private fun loadPerTrack(track: AudioTrack, position: Long, initial: Boolean,
        sequence: Long, player: AudioPlayerService, client: RemoteMediaClient, mediaServer: CastMediaServer,
        visualStream: Pair<String, Long>? = null) {
        if (sequence != loadSequence || remote !== client || !acceptsCommands) return
        continuousTimeline = null
        val url = visualStream?.first ?: mediaServer.getStreamUrl(track) ?: run {
            pendingLoad = false
            player.onCastError("Connect to Wi-Fi to cast media")
            resumeLocalAfterCastFailure(player)
            return
        }
        val info = visualStream?.let { visualizationMediaInfo(track, url, it.second) } ?: mediaInfo(track, url)
        val startAt = (pendingSeek ?: position).coerceAtLeast(0)
        val startPlaying = playWhenReady
        val request = MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(startPlaying)
            .setCurrentTime(startAt).build()
        com.infinifolder.storage.DiagnosticLog.record(
            "cast.load.requested",
            "file=${track.fileName} mime=${info.contentType} autoplay=$startPlaying positionMs=$startAt durationMs=${track.durationMs}"
        )
        loadingUrl = url
        val requestedKey = key(track)
        queuedInsertPending = false
        val next = if (!supportsVideoOutput) player.nextCastTrack()?.let { queuedMedia(it, mediaServer) } else null
        queuedNext = next
        val items = mutableListOf(queueItem(info, startPlaying))
        if (next != null) items.add(queueItem(next.info, true))
        fun complete(result: RemoteMediaClient.MediaChannelResult) {
            if (sequence != loadSequence || remote !== client || !acceptsCommands) return
            pendingLoad = false
            loadingUrl = null
            if (result.status.isSuccess) {
                com.infinifolder.storage.DiagnosticLog.record(
                    "cast.load.accepted",
                    "file=${track.fileName} status=${result.status.statusCode} message=${result.status.statusMessage} autoplay=$startPlaying"
                )
                val oldUrl = activeUrl
                player.setCastAnalysisSource(if (track.mediaKind == PlaylistMediaKind.AUDIO) mediaServer.analysisResource(url) else null)
                lastLoadedKey = requestedKey; completedKey = null
                previousUrl = oldUrl
                activeUrl = url; confirmedUrl = null; failedUrl = null
                mediaServer.retire(oldUrl)
                isCasting = true
                isCastingVideo = visualStream != null || track.mediaKind == PlaylistMediaKind.VIDEO
                positionMs = startAt
                applyPendingTransport(client, startPlaying, startAt)
                pausedLocalVideo = null
                updateReceiverPosition(startAt)
                if (initial) player.pauseLocalForCast()
                player.startCastMetadataScan()
                updateListeners(); player.onCastStateUpdate(isRemotePlaying, isBuffering)
                remoteCallback.onStatusUpdated()
                appendNext(client)
                refreshDeferredQueue()
            } else {
                com.infinifolder.storage.DiagnosticLog.record(
                    "cast.load.rejected",
                    "file=${track.fileName} status=${result.status.statusCode} message=${result.status.statusMessage}"
                )
                mediaServer.retire(url)
                mediaServer.retire(queuedNext?.url)
                queuedNext = null
                if (visualStream != null) {
                    player.onCastError("Cast screen rejected the visualization. Playing audio instead.")
                    pendingLoad = true
                    loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
                    return
                }
                if (initial) {
                    player.onCastError("Cast device could not load this track")
                    resumeLocalAfterCastFailure(player)
                } else player.onCastTrackFailed(track)
            }
        }
        fun loadSingle() {
            runCatching { client.load(request).setResultCallback { complete(it) } }.onFailure {
                if (sequence != loadSequence || remote !== client || !acceptsCommands) return@onFailure
                pendingLoad = false
                loadingUrl = null
                mediaServer.retire(url)
                if (visualStream != null) {
                    player.onCastError("Cast visualization unavailable. Playing audio instead.")
                    pendingLoad = true
                    loadPerTrack(track, position, initial, sequence, player, client, mediaServer)
                } else if (initial) {
                    player.onCastError(it.message ?: "Cast load failed")
                    resumeLocalAfterCastFailure(player)
                } else player.onCastTrackFailed(track)
            }
        }
        try {
            client.queueLoad(items.toTypedArray(), 0, MediaStatus.REPEAT_MODE_REPEAT_OFF,
                startAt, null).setResultCallback { result ->
                if (sequence != loadSequence || remote !== client || !acceptsCommands) return@setResultCallback
                if (result.status.isSuccess) complete(result)
                else {
                    mediaServer.retire(queuedNext?.url)
                    queuedNext = null
                    com.infinifolder.storage.DiagnosticLog.record("cast.queue.load.failed",
                        "file=${track.fileName} status=${result.status.statusCode}")
                    loadSingle()
                }
            }
        } catch (error: Exception) {
            mediaServer.retire(queuedNext?.url)
            queuedNext = null
            com.infinifolder.storage.DiagnosticLog.record("cast.queue.load.failed", "file=${track.fileName}", error)
            loadSingle()
        }
    }

    private fun resumeLocalAfterCastFailure(player: AudioPlayerService) {
        if (isCasting) disconnect() else {
            val video = pausedLocalVideo
            pausedLocalVideo = null
            disconnect()
            if (video != null) localVideo?.resumeFromCast(video.first, false)
            else player.onCastStateUpdate(false, false)
        }
    }

    /** Commands issued during preparation are applied to the newly loaded item only. */
    private fun applyPendingTransport(client: RemoteMediaClient, loadedWithAutoplay: Boolean, loadedAt: Long) {
        pendingSeek?.let { relative ->
            val target = seekPosition(relative)
            if (target != loadedAt) client.seek(target)
        }
        pendingSeek = null
        if (playWhenReady != loadedWithAutoplay) {
            if (playWhenReady) client.play() else client.pause()
        }
    }

    fun onTrackChanged(track: AudioTrack?, positionMs: Long = 0L, autoplay: Boolean = true) {
        if (track == null) return
        main.post {
            if (hasConnectedSession && service?.currentTrack?.let { sameTrack(it, track) } == true)
                load(track, positionMs, autoplay, initial = !isCasting)
        }
    }
    private fun setPlaying(playing: Boolean) {
        playWhenReady = playing
        if (!pendingLoad && acceptsCommands && isCasting) {
            runCatching { if (playing) remote?.play() else remote?.pause() }
        }
        if (pendingLoad || isBuffering) updateListeners()
    }
    fun play() { main.post { setPlaying(true) } }
    fun pause() { main.post { setPlaying(false) } }
    fun togglePlayPause() { main.post { setPlaying(!playWhenReady) } }
    fun seek(position: Long) {
        main.post {
            if (pendingLoad) pendingSeek = position
            else remote?.takeIf { acceptsCommands }?.let { client ->
                analysisSeekRevision++
                client.seek(seekPosition(position))
            }
        }
    }

    fun disconnect() = endSession(restoreLocal = true)

    fun stopCasting() = endSession(restoreLocal = false)

    private fun endSession(restoreLocal: Boolean) {
        val stop = {
            suppressResume = !restoreLocal
            acceptsCommands = false
            runCatching { remote?.stop() }
            val manager = castContext?.sessionManager
            if (attachedSession != null && manager != null) manager.endCurrentSession(true)
            else {
                endPlayback(restoreLocal)
                suppressResume = false
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) stop() else main.post { stop() }
    }
}
