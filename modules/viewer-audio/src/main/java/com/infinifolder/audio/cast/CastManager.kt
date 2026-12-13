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

/** Google Cast sender; session and playback callbacks live with the audio service. */
object CastManager {
    interface Listener {
        fun onCastStateChanged(isCasting: Boolean, device: String?)
        fun onCastPlaybackStateChanged(isPlaying: Boolean)
    }
    internal interface LocalVideo {
        fun pauseForCast(): Pair<Long, Boolean>
        fun resumeFromCast(positionMs: Long, playing: Boolean)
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
    val hasConnectedSession: Boolean get() = remote != null
    private var lastLoadedKey: String? = null
    private var completedKey: String? = null
    private var pendingLoad = false
    private var resumeAfterFailure = false
    private var suppressResume = false
    @Volatile private var loadSequence = 0L
    private var lastRemoteState: Pair<Int, Int>? = null
    private var activeUrl: String? = null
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
    private data class QueuedTrack(val track: AudioTrack, val url: String)
    private var queuedNext: QueuedTrack? = null
    private var queuedInsertPending = false
    private var refreshQueueAfterLoad = false

    fun addListener(listener: Listener) { listeners.addIfAbsent(listener) }
    fun removeListener(listener: Listener) { listeners.remove(listener) }

    private fun updateListeners() {
        listeners.forEach { it.onCastStateChanged(isCasting, deviceName); it.onCastPlaybackStateChanged(isRemotePlaying) }
    }

    private val progress = RemoteMediaClient.ProgressListener { position, duration ->
        updateReceiverPosition(position)
        if (activeUrl != null && remote?.mediaInfo?.contentId == activeUrl) {
            if (continuousTimeline != null) updateContinuousPosition(receiverPositionMs)
            else {
                positionMs = receiverPositionMs
                durationMs = duration.coerceAtLeast(0)
                service?.onCastProgress(positionMs, durationMs)
            }
        }
    }
    private val remoteCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val client = remote ?: return
            isRemotePlaying = client.isPlaying || client.isBuffering
            updateReceiverPosition(client.approximateStreamPosition)
            if (continuousTimeline == null) {
                positionMs = receiverPositionMs
                durationMs = client.streamDuration.coerceAtLeast(0)
            } else updateContinuousPosition(receiverPositionMs)
            val status = client.mediaStatus
            val receiverUrl = client.mediaInfo?.contentId ?: status?.queueItems
                ?.firstOrNull { it.itemId == status.currentItemId }?.media?.contentId
            val queued = queuedNext
            if (!pendingLoad && isCasting && queued != null && receiverUrl == queued.url) {
                queuedNext = null
                queuedInsertPending = false
                if (service?.onCastAdvanced(queued.track) == true) {
                    activeUrl = queued.url
                    isCastingVideo = false
                    failedUrl = null
                    lastLoadedKey = key(queued.track)
                    completedKey = null
                    service?.setCastAnalysisSource(server?.analysisResource(queued.url))
                    com.infinifolder.storage.DiagnosticLog.record("cast.queue.advanced", "file=${queued.track.fileName}")
                    removePlayedQueueItems(client)
                    appendNext(client)
                } else {
                    // The playlist changed while the receiver was transitioning.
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
                        load(track, positionMs, true, initial = false, attemptVisualization = false)
                    } else service?.onCastTrackFailed(track)
                }
                return
            }
            listeners.forEach { it.onCastPlaybackStateChanged(isRemotePlaying) }
            if (isCasting) service?.onCastStateUpdate(isRemotePlaying)
            val key = lastLoadedKey
            if (!pendingLoad && isCasting && client.playerState == MediaStatus.PLAYER_STATE_IDLE &&
                client.idleReason == MediaStatus.IDLE_REASON_FINISHED && key != null && completedKey != key) {
                val hasQueuedItem = queuedNext?.let { next ->
                    client.mediaStatus?.queueItems?.any { it.media?.contentId == next.url } == true
                } == true
                if (hasQueuedItem) return
                completedKey = key
                service?.onCastTrackComplete()
            }
        }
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
        attach(session)
        val player = service ?: return
        com.infinifolder.storage.DiagnosticLog.record(
            "cast.session.connected",
            "device=${session.castDevice?.friendlyName.orEmpty()} resumed=$resumed " +
                "remoteHasMedia=${remote?.hasMediaSession() == true} track=${player.currentTrack?.fileName.orEmpty()}"
        )
        player.resetCastFailures()
        if (resumed && remote?.hasMediaSession() == true) {
            positionMs = remote?.approximateStreamPosition ?: 0L
            isRemotePlaying = remote?.isPlaying == true
            isCasting = true
            player.pauseLocalForCast()
            if (player.currentTrack?.mediaKind == PlaylistMediaKind.VIDEO) localVideo?.pauseForCast()
            lastLoadedKey = player.currentTrack?.let(::key)
            val info = remote?.mediaInfo
            activeUrl = info?.contentId
            isCastingVideo = info?.contentType?.startsWith("video/") == true ||
                activeUrl?.endsWith("/visual.m3u8") == true
            player.startCastMetadataScan()
            updateListeners()
        } else {
            val track = player.currentTrack
            if (track == null || track.mediaKind !in setOf(PlaylistMediaKind.AUDIO, PlaylistMediaKind.VIDEO)) {
                isCasting = false
                isCastingVideo = false
                isRemotePlaying = false
                updateListeners()
                return
            }
            if (track.mediaKind == PlaylistMediaKind.VIDEO &&
                (!supportsVideoOutput || AudioTranscoder.videoMimeType(track) == null)
            ) {
                player.onCastError("This video needs a Cast screen and a compatible MP4 or WebM source")
                castContext?.sessionManager?.endCurrentSession(true)
                return
            }
            pausedLocalVideo = if (track.mediaKind == PlaylistMediaKind.VIDEO) localVideo?.pauseForCast() else null
            val wasPlaying = pausedLocalVideo?.second ?: (track.mediaKind == PlaylistMediaKind.VIDEO || player.isPlaying)
            val position = pausedLocalVideo?.first ?: player.currentPosition.toLong()
            resumeAfterFailure = wasPlaying
            // Stop handset playback as soon as the cast session connects. Waiting
            // until the receiver acknowledges its load can briefly play on both.
            player.pauseLocalForCast()
            load(track, position, wasPlaying, initial = true)
        }
    }
    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) = connect(session, false)
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = connect(session, true)
        override fun onSessionEnded(session: CastSession, error: Int) {
            val wasCasting = isCasting
            val position = positionMs
            val playing = isRemotePlaying
            val handoff = pausedLocalVideo
            val resumeInitialAudio = !wasCasting && resumeAfterFailure && pendingLoad
            remote?.unregisterCallback(remoteCallback)
            remote?.removeProgressListener(progress)
            remote = null
            loadSequence++
            isCasting = false
            isCastingVideo = false
            isRemotePlaying = false
            deviceName = null
            supportsVideoOutput = false
            lastLoadedKey = null
            activeUrl = null; failedUrl = null
            continuousTimeline = null
            service?.setCastAnalysisSource(null)
            prepareTask?.cancel(true); prepareTask = null
            service?.resetCastFailures()
            pendingLoad = false
            queuedNext = null; queuedInsertPending = false; refreshQueueAfterLoad = false
            server?.stop(); server = null
            updateListeners()
            if (!suppressResume) {
                if (wasCasting) {
                    if (service?.currentTrack?.mediaKind == PlaylistMediaKind.VIDEO) localVideo?.resumeFromCast(position, playing)
                    else service?.resumeLocalFromCast(position, playing)
                } else if (handoff != null) {
                    localVideo?.resumeFromCast(handoff.first, handoff.second)
                } else if (resumeInitialAudio) {
                    service?.play()
                }
            }
            pausedLocalVideo = null
            resumeAfterFailure = false
            suppressResume = false
        }
        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionStartFailed(session: CastSession, error: Int) { service?.onCastError("Could not connect to Cast device") }
        override fun onSessionEnding(session: CastSession) {}
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumeFailed(session: CastSession, error: Int) { service?.onCastError("Could not resume Cast session") }
        override fun onSessionSuspended(session: CastSession, reason: Int) {}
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
        service?.setCastAnalysisSource(null)
        remote = null; server?.stop(); server = null; service = null; castContext = null
        isCasting = false; isCastingVideo = false; isRemotePlaying = false; lastLoadedKey = null; deviceName = null
        supportsVideoOutput = false; pausedLocalVideo = null
        activeUrl = null; failedUrl = null
        continuousTimeline = null
        prepareTask?.cancel(true); prepareTask = null
        pendingLoad = false; queuedNext = null; queuedInsertPending = false; refreshQueueAfterLoad = false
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
        val entry = timeline.firstOrNull { current != null && sameTrack(it.track, current) }
            ?: timeline.firstOrNull()
            ?: return position.coerceAtLeast(0)
        return (entry.startMs + position.coerceAtLeast(0).coerceAtMost(entry.durationMs)).coerceAtMost(durationMsTotal(timeline))
    }

    private fun durationMsTotal(timeline: List<AudioTranscoder.TimelineEntry>): Long =
        timeline.lastOrNull()?.let { it.startMs + it.durationMs } ?: 0L

    private fun queueItem(track: AudioTrack, url: String, autoplay: Boolean): MediaQueueItem =
        MediaQueueItem.Builder(mediaInfo(track, url)).setAutoplay(autoplay).setPreloadTime(30.0).build()

    private fun nextQueueItem(): QueuedTrack? {
        // Screen playback prepares each visualization with the preset chosen at that song's start.
        if (supportsVideoOutput) return null
        val track = service?.nextCastTrack() ?: return null
        val url = server?.getStreamUrl(track) ?: return null
        server?.prepareNext(url, track)
        return QueuedTrack(track, url)
    }

    /** Retain only the current item and any future items on the receiver. */
    private fun removePlayedQueueItems(client: RemoteMediaClient) {
        val status = client.mediaStatus ?: return
        val current = status.currentItemId
        val items = status.queueItems
        val currentIndex = items.indexOfFirst { it.itemId == current }
        if (currentIndex <= 0) return
        val old = items.take(currentIndex).map { it.itemId }.toIntArray()
        runCatching { client.queueRemoveItems(old, null) }
    }

    private fun appendNext(client: RemoteMediaClient) {
        if (!isCasting || pendingLoad || queuedNext != null || queuedInsertPending) return
        val next = nextQueueItem() ?: return
        queuedNext = next
        queuedInsertPending = true
        val sequence = loadSequence
        try {
            client.queueAppendItem(queueItem(next.track, next.url, true), null).setResultCallback { result ->
                if (sequence != loadSequence || remote !== client || queuedNext !== next) return@setResultCallback
                queuedInsertPending = false
                if (!result.status.isSuccess) {
                    queuedNext = null
                    com.infinifolder.storage.DiagnosticLog.record("cast.queue.append.failed",
                        "file=${next.track.fileName} status=${result.status.statusCode}")
                }
                if (refreshQueueAfterLoad) { refreshQueueAfterLoad = false; refreshQueue() }
            }
        } catch (error: Exception) {
            queuedInsertPending = false
            queuedNext = null
            com.infinifolder.storage.DiagnosticLog.record("cast.queue.append.failed", "file=${next.track.fileName}", error)
        }
    }

    fun onQueueChanged() { main.post { refreshQueue() } }

    private fun refreshQueue() {
        if (!isCasting || supportsVideoOutput) return
        if (pendingLoad || queuedInsertPending) { refreshQueueAfterLoad = true; return }
        if (continuousTimeline != null) {
            val track = service?.currentTrack ?: return
            load(track, positionMs, isRemotePlaying, initial = false)
            return
        }
        val desired = service?.nextCastTrack()
        if (desired?.let(::key) == queuedNext?.track?.let(::key)) return
        val track = service?.currentTrack ?: return
        // Rebuild only when the next item changes. This also removes a stale
        // receiver item when shuffle, repeat or the playlist is edited.
        load(track, positionMs, isRemotePlaying, initial = false)
    }

    private fun load(track: AudioTrack, position: Long, autoplay: Boolean, initial: Boolean,
        attemptVisualization: Boolean = true) {
        val player = service ?: return
        val client = remote ?: return
        if (track.mediaKind == PlaylistMediaKind.VIDEO &&
            (!supportsVideoOutput || AudioTranscoder.videoMimeType(track) == null)
        ) {
            player.onCastError("This video needs a Cast screen and a compatible MP4 or WebM source")
            if (initial) {
                resumeLocalAfterCastFailure(player)
            } else player.onCastTrackFailed(track)
            return
        }
        val mediaServer = server ?: CastMediaServer(player.applicationContext).also { server = it }
        if (!mediaServer.start()) {
            player.onCastError("Could not start Cast stream")
            if (initial) {
                resumeLocalAfterCastFailure(player)
            }
            return
        }
        prepareTask?.cancel(true)
        val sequence = ++loadSequence
        pendingLoad = true
        queuedInsertPending = false
        queuedNext = null
        if (supportsVideoOutput) {
            if (!attemptVisualization || track.mediaKind != PlaylistMediaKind.AUDIO) {
                loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer)
                return
            }
            val task = mediaServer.prepareVisualization(track, position, { visualization },
                { sequence != loadSequence || remote !== client }) { result ->
                main.post {
                    val stream = result.getOrNull()
                    if (sequence != loadSequence || remote !== client) {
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
                        loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer)
                    } else {
                        loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer,
                            url to checkNotNull(stream).durationMs)
                    }
                }
            }
            if (task != null) prepareTask = task else
                loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer)
            return
        }
        val selections = player.continuousCastSelections()
        val candidates = selections.map { it.track }.ifEmpty { listOf(track) }
        val timelineIndexes = selections.map { it.playlistIndex }.ifEmpty { listOf(player.currentIndex) }
        // Starting a cast session must not wait for every remaining playlist
        // item to be decoded into the optional continuous PCM stream. Queue the
        // current item immediately; the receiver can begin playback while the
        // normal per-track queue handles subsequent items.
        if (initial || candidates.size > 1) {
            com.infinifolder.storage.DiagnosticLog.record(
                "cast.load.strategy",
                "mode=per-track initial=$initial queuedTracks=${candidates.size} file=${track.fileName}"
            )
            loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer)
            return
        }
        val task = mediaServer.prepareContinuous(candidates, { sequence != loadSequence || remote !== client }) { result ->
            main.post {
                if (sequence != loadSequence || remote !== client) {
                    result.getOrNull()?.close()
                    return@post
                }
                prepareTask = null
                val prepared = result.getOrNull()
                if (prepared == null) {
                    com.infinifolder.storage.DiagnosticLog.record("cast.continuous.prepare.failed", "file=${track.fileName}", result.exceptionOrNull())
                    loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer)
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
                        autoplay, initial, sequence, player, client, mediaServer)
                    return@post
                }
                queuedNext = null
                val startAt = selectedEntry.startMs +
                    if (selectedEntry.sourceOrdinal == 0 && sameTrack(selectedEntry.track, track))
                        position.coerceAtLeast(0).coerceAtMost(selectedEntry.durationMs) else 0L
                val info = continuousMediaInfo(selected, url, durationMsTotal(timeline))
                val request = MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(autoplay)
                    .setCurrentTime(startAt).build()
                com.infinifolder.storage.DiagnosticLog.record("cast.continuous.load.requested",
                    "tracks=${timeline.size} skipped=${prepared.skipped.size} durationMs=${durationMsTotal(timeline)} positionMs=$startAt")
                client.load(request).setResultCallback { response ->
                    if (sequence != loadSequence || remote !== client) return@setResultCallback
                    if (response.status.isSuccess) {
                        pendingLoad = false
                        if (!player.onCastContinuousPrepared(timeline, prepared.skipped)) {
                            continuousTimeline = null
                            mediaServer.retire(url)
                            refreshQueueAfterLoad = true
                            refreshQueue()
                            return@setResultCallback
                        }
                        val oldUrl = activeUrl
                        continuousTimeline = timeline
                        lastLoadedKey = key(selectedEntry.track); completedKey = null
                        activeUrl = url; failedUrl = null
                        updateReceiverPosition(startAt)
                        player.setCastAnalysisSource(mediaServer.analysisResource(url))
                        isCasting = true; isCastingVideo = false; isRemotePlaying = autoplay
                        updateContinuousPosition(startAt)
                        if (initial) player.pauseLocalForCast()
                        player.startCastMetadataScan()
                        com.infinifolder.storage.DiagnosticLog.record("cast.continuous.load.accepted",
                            "tracks=${timeline.size} status=${response.status.statusCode}")
                        mediaServer.retire(oldUrl)
                        updateListeners(); player.onCastStateUpdate(isRemotePlaying)
                        remoteCallback.onStatusUpdated()
                        if (refreshQueueAfterLoad) { refreshQueueAfterLoad = false; refreshQueue() }
                    } else {
                        mediaServer.retire(url)
                        continuousTimeline = null
                        com.infinifolder.storage.DiagnosticLog.record("cast.continuous.load.rejected",
                            "status=${response.status.statusCode} message=${response.status.statusMessage}")
                        val fallback = player.currentTrack ?: track
                        loadPerTrack(fallback, if (sameTrack(fallback, track)) position else 0L,
                            autoplay, initial, sequence, player, client, mediaServer)
                    }
                }
            }
        }
        if (task == null) {
            loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer)
        } else prepareTask = task
    }

    private fun loadPerTrack(track: AudioTrack, position: Long, autoplay: Boolean, initial: Boolean,
        sequence: Long, player: AudioPlayerService, client: RemoteMediaClient, mediaServer: CastMediaServer,
        visualStream: Pair<String, Long>? = null) {
        if (sequence != loadSequence || remote !== client) return
        continuousTimeline = null
        val url = visualStream?.first ?: mediaServer.getStreamUrl(track) ?: run {
            pendingLoad = false
            player.onCastError("Connect to Wi-Fi to cast media")
            if (initial) {
                resumeLocalAfterCastFailure(player)
            }
            return
        }
        val info = visualStream?.let { visualizationMediaInfo(track, url, it.second) } ?: mediaInfo(track, url)
        val request = MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(autoplay)
            .setCurrentTime(position.coerceAtLeast(0)).build()
        com.infinifolder.storage.DiagnosticLog.record(
            "cast.load.requested",
            "file=${track.fileName} mime=${info.contentType} autoplay=$autoplay positionMs=${position.coerceAtLeast(0)} durationMs=${track.durationMs}"
        )
        val requestedKey = key(track)
        queuedInsertPending = false
        val next = nextQueueItem()
        queuedNext = next
        val items = mutableListOf(MediaQueueItem.Builder(info).setAutoplay(autoplay).setPreloadTime(30.0).build())
        if (next != null) items.add(queueItem(next.track, next.url, true))
        fun complete(result: RemoteMediaClient.MediaChannelResult) {
            if (sequence != loadSequence || remote !== client) return
            pendingLoad = false
            if (result.status.isSuccess) {
                com.infinifolder.storage.DiagnosticLog.record(
                    "cast.load.accepted",
                    "file=${track.fileName} status=${result.status.statusCode} message=${result.status.statusMessage} autoplay=$autoplay"
                )
                val oldUrl = activeUrl
                player.setCastAnalysisSource(if (track.mediaKind == PlaylistMediaKind.AUDIO) mediaServer.analysisResource(url) else null)
                lastLoadedKey = requestedKey; completedKey = null
                activeUrl = url; failedUrl = null
                mediaServer.retire(oldUrl)
                isCasting = true
                isCastingVideo = visualStream != null || track.mediaKind == PlaylistMediaKind.VIDEO
                isRemotePlaying = autoplay; positionMs = position
                pausedLocalVideo = null
                resumeAfterFailure = false
                updateReceiverPosition(position)
                if (initial) player.pauseLocalForCast()
                player.startCastMetadataScan()
                updateListeners(); player.onCastStateUpdate(isRemotePlaying)
                remoteCallback.onStatusUpdated()
                if (refreshQueueAfterLoad) { refreshQueueAfterLoad = false; refreshQueue() }
            } else {
                com.infinifolder.storage.DiagnosticLog.record(
                    "cast.load.rejected",
                    "file=${track.fileName} status=${result.status.statusCode} message=${result.status.statusMessage}"
                )
                mediaServer.retire(url)
                if (visualStream != null) {
                    player.onCastError("Cast screen rejected the visualization. Playing audio instead.")
                    pendingLoad = true
                    loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer)
                    return
                }
                if (initial) {
                    player.onCastError("Cast device could not load this track")
                    resumeLocalAfterCastFailure(player)
                } else player.onCastTrackFailed(track)
            }
        }
        if (supportsVideoOutput) {
            try {
                client.load(request).setResultCallback { complete(it) }
            } catch (error: Exception) {
                mediaServer.retire(url)
                pendingLoad = false
                if (visualStream != null) {
                    player.onCastError("Cast visualization unavailable. Playing audio instead.")
                    pendingLoad = true
                    loadPerTrack(track, position, autoplay, initial, sequence, player, client, mediaServer)
                } else {
                    player.onCastError(error.message ?: "Cast load failed")
                    if (initial) {
                        resumeLocalAfterCastFailure(player)
                    } else player.onCastTrackFailed(track)
                }
            }
            return
        }
        try {
            client.queueLoad(items.toTypedArray(), 0, MediaStatus.REPEAT_MODE_REPEAT_OFF,
                position.coerceAtLeast(0), null).setResultCallback { result ->
                if (sequence != loadSequence || remote !== client) return@setResultCallback
                if (result.status.isSuccess) complete(result)
                else {
                    queuedNext = null
                    com.infinifolder.storage.DiagnosticLog.record("cast.queue.load.failed",
                        "file=${track.fileName} status=${result.status.statusCode}")
                    client.load(request).setResultCallback { complete(it) }
                }
            }
        } catch (error: Exception) {
            queuedNext = null
            com.infinifolder.storage.DiagnosticLog.record("cast.queue.load.failed", "file=${track.fileName}", error)
            client.load(request).setResultCallback { complete(it) }
        }
    }

    private fun resumeLocalAfterCastFailure(player: AudioPlayerService) {
        val video = pausedLocalVideo
        pausedLocalVideo = null
        val shouldResume = resumeAfterFailure
        resumeAfterFailure = false
        castContext?.sessionManager?.endCurrentSession(true)
        if (video != null) localVideo?.resumeFromCast(video.first, video.second)
        else if (shouldResume && !player.isPlaying) player.play()
    }

    fun onTrackChanged(track: AudioTrack?, positionMs: Long = 0L, autoplay: Boolean = true) {
        if (track == null) return
        main.post {
            if (remote != null) load(track, positionMs, autoplay, initial = !isCasting)
        }
    }
    fun play() { main.post { remote?.play() } }
    fun pause() { main.post { remote?.pause() } }
    fun togglePlayPause() { main.post { remote?.togglePlayback() } }
    fun seek(position: Long) {
        main.post {
            remote?.let { client ->
                analysisSeekRevision++
                client.seek(seekPosition(position))
            }
        }
    }
    /** Change the active receiver's volume for physical volume-key presses. */
    fun adjustVolume(direction: Int) {
        if (direction == 0) return
        main.post {
            val session = castContext?.sessionManager?.currentCastSession ?: return@post
            runCatching {
                val current = session.volume.coerceIn(0.0, 1.0)
                val next = (current + if (direction > 0) RECEIVER_VOLUME_STEP else -RECEIVER_VOLUME_STEP)
                    .coerceIn(0.0, 1.0)
                if (direction > 0 && session.isMute) session.setMute(false)
                session.volume = next
                com.infinifolder.storage.DiagnosticLog.record(
                    "cast.volume.changed", "volume=${"%.2f".format(java.util.Locale.ROOT, next)}"
                )
            }.onFailure { error ->
                android.util.Log.w("CastManager", "Could not change Cast receiver volume", error)
                com.infinifolder.storage.DiagnosticLog.record("cast.volume.change.failed", error = error)
            }
        }
    }
    fun disconnect() { main.post { castContext?.sessionManager?.endCurrentSession(true) } }
    fun stopCasting() {
        suppressResume = true
        val stop = { remote?.stop(); castContext?.sessionManager?.endCurrentSession(true); Unit }
        if (Looper.myLooper() == Looper.getMainLooper()) stop() else main.post { stop() }
    }

    private const val RECEIVER_VOLUME_STEP = 0.05
}
