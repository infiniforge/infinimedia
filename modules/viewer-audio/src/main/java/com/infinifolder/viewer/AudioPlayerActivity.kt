package com.infinifolder.viewer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.TransitionDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.Choreographer
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.infinifolder.audio.cast.CastManager
import com.infinifolder.audio.cast.CastRouteActivity
import com.infinifolder.theme.AppThemeId
import com.infinifolder.theme.ThemeChangeListener
import com.infinifolder.theme.ThemeColors
import com.infinifolder.theme.ThemeManager
import com.infinifolder.viewer.audio.R
import com.infinimedia.spotify.SpotifyWorkspaceActivity
import io.github.gretchycat.infinistream.ContentType
import io.github.gretchycat.infinistream.Operations
import io.github.gretchycat.infinistream.RuntimeCapabilities
import io.github.gretchycat.infinistream.StreamMetadata
import io.github.gretchycat.infinivideo.VideoCapabilities
import io.github.gretchycat.infinivideo.VideoControls
import io.github.gretchycat.infinivideo.VideoPlayback
import io.github.gretchycat.infinivideo.VideoSurfacePlayback
import io.github.gretchycat.infiniselect.InfiniSelect
import io.github.gretchycat.infiniselect.FileSelectionContract
import io.github.gretchycat.infiniselect.MultipleSelectionDelivery
import io.github.gretchycat.infiniselect.OpenRequest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private const val REQUEST_OPEN_AUDIO = 29163
private const val REQUEST_SAVE_PLAYLIST = 29164

private sealed interface PlaylistDisplayRow {
    data class DirectoryImage(val track: AudioTrack) : PlaylistDisplayRow
    data class Track(val index: Int, val track: AudioTrack) : PlaylistDisplayRow
}

private data class DirectoryImageTag(val track: AudioTrack, val coverKey: String?)
private data class PlaylistPreviewTag(val uri: String)

private class AspectRatio16x9FrameLayout(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> resources.displayMetrics.widthPixels
            else -> MeasureSpec.getSize(widthMeasureSpec)
        }.coerceAtLeast(1)
        var height = (width * 9f / 16f).toInt().coerceAtLeast(1)
        val heightLimit = MeasureSpec.getSize(heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED && heightLimit > 0 && height > heightLimit) {
            height = heightLimit
            width = (height * 16f / 9f).toInt().coerceAtLeast(1)
        }
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, height)
    }
}

class AudioPlayerActivity : ViewerActivity(), AudioPlayerListener, ThemeChangeListener, DebugDumpObserver, CastManager.Listener {

    private val playlistLoadGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val playlistUiLoadGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val playlistUiLoadHandler = Handler(Looper.getMainLooper())
    @Volatile private var activePlaylistUiLoad = 0L
    @Volatile private var playlistUiLoadStartedAt = 0L
    @Volatile private var playlistUiLoadStage = ""
    @Volatile private var playlistUiLastLoggedStage = ""
    private var playlistUiExpectedTracks = -1
    private var playlistUiExpectedRows = -1
    private var playlistUiLayoutWaiter = 0L
    private var playlistUiCompletionToast: String? = null
    private val playlistUiElapsedTicker = object : Runnable {
        override fun run() {
            val loadId = activePlaylistUiLoad
            if (loadId == 0L || !::dockedPlaylistLoadingMessage.isInitialized) return
            val elapsed = ((android.os.SystemClock.elapsedRealtime() - playlistUiLoadStartedAt) / 1000L).coerceAtLeast(0L)
            dockedPlaylistLoadingMessage.text = "${playlistUiLoadStage}\n${elapsed}s"
            playlistUiLoadHandler.postDelayed(this, 1000L)
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (CastManager.hasConnectedSession &&
            (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                CastManager.adjustVolume(if (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) 1 else -1)
            }
            // Keep these keys from changing the handset volume while controlling a receiver.
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private lateinit var audioManager: AudioManager

    private lateinit var rootLayout: LinearLayout
    private var fullscreenVideoHost: FrameLayout? = null
    private var preFullscreenVisibility: Map<View, Int> = emptyMap()
    private var preFullscreenSystemUiVisibility: Int? = null
    private var fullscreenBlackBackdropActive = false
    private var fullscreenRootBackground: Drawable? = null
    private var fullscreenArtCardBackground: Drawable? = null
    private lateinit var topInsetArea: View
    private var titleMenuHitTarget: View? = null
    private var titleMenuHitHost: FrameLayout? = null
    private var menuPopupAnchor: View? = null

    private lateinit var consoleCard: LinearLayout
    private lateinit var timerLedView: TextView
    private lateinit var stereoBadge: TextView
    private lateinit var kbpsBadge: TextView
    private lateinit var khzBadge: TextView

    private lateinit var artCard: FrameLayout
    private lateinit var albumArtView: ImageView
    private lateinit var fxArtworkView: FxArtworkView
    private lateinit var castTvIndicator: ImageView
    private val fxPipeline = FxEffectPipeline()
    private val onsetDiagnostics = OnsetDiagnostics()
    private lateinit var onsetDiagnosticView: OnsetDiagnosticView
    private val onsetSettings by lazy { getSharedPreferences("onset_diagnostics", MODE_PRIVATE) }
    private val fxPresetStore by lazy { FxPipelinePresetStore(this, fxPipeline) }
    private var fxPipelineDialog: android.app.AlertDialog? = null
    private var lastFxPresetPlayback: Pair<AudioPlayerService, Long>? = null
    private lateinit var fullscreenVideoButton: TextView
    private var fullscreenVideoControls: LinearLayout? = null
    private var fullscreenPlayPauseControl: TextView? = null
    private lateinit var ansiTerminalView: AnsiTerminalView
    private lateinit var visualPaneMetadata: LinearLayout
    private lateinit var visualPaneAlbumArt: ImageView
    private lateinit var visualPaneTextColumn: LinearLayout
    private lateinit var visualPaneTitleText: TextView
    private lateinit var visualPaneDetailsText: TextView
    private lateinit var visualFxEditorOverlayButton: TextView
    private lateinit var visualizerView: VisualizerView
    private lateinit var trackTitleText: TextView
    private lateinit var trackArtistText: TextView
    private lateinit var technicalInfoText: TextView

    private lateinit var currentTimeText: TextView
    private lateinit var totalTimeText: TextView
    private lateinit var progressBar: SeekBar

    private lateinit var prevBtn: Button
    private lateinit var playPauseBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var nextBtn: Button
    private lateinit var shuffleBtn: Button
    private lateinit var repeatBtn: Button
    private lateinit var speedBtn: Button
    private lateinit var volumeBar: SeekBar
    private lateinit var loadingIndicator: ProgressBar

    private lateinit var winampMainWindowView: WinampMainWindowView
    private lateinit var skinContainer: LinearLayout
    private lateinit var skinLeftColumn: LinearLayout
    private lateinit var skinRightColumn: FrameLayout
    private lateinit var skinSpareColumn: FrameLayout
    private lateinit var skinDockedStack: LinearLayout
    private lateinit var dockedVisualWindow: WinampVisualFrameLayout
    private lateinit var dockedVisualBody: FrameLayout
    private lateinit var dockedEqualizerView: WinampEqualizerView
    private lateinit var detailsWindow: LinearLayout
    private lateinit var detailsTitle: WinampPlaylistTitleView
    private lateinit var detailsBody: LinearLayout
    private lateinit var detailsContent: LinearLayout
    private lateinit var detailsHeader: TextView
    private lateinit var detailsBottom: WinampPlaylistBottomView
    private lateinit var dockedCenterCol: LinearLayout
    private lateinit var dockedMetaRow: LinearLayout
    private lateinit var dockedToolScroll: HorizontalScrollView
    private lateinit var nonSkinScroll: ScrollView
    private lateinit var nonSkinColumn: LinearLayout
    private lateinit var dockedSubWindow: LinearLayout
    private lateinit var dockedSubTitleStrip: LinearLayout
    private lateinit var dockedTitleBarView: WinampPlaylistTitleView
    private lateinit var dockedBodyRow: LinearLayout
    private lateinit var dockedLeftBorder: WinampPlaylistBorderView
    private lateinit var dockedRightBorder: WinampPlaylistBorderView
    private lateinit var dockedPlaylistScroll: ScrollView
    private lateinit var dockedPlaylistLoadingOverlay: FrameLayout
    private lateinit var dockedPlaylistLoadingMessage: TextView
    private lateinit var dockedBottomBarView: WinampPlaylistBottomView
    private lateinit var mainColumn: LinearLayout
    private lateinit var dockedAlbumArt: ImageView
    private lateinit var dockedTrackTitle: TextView
    private lateinit var dockedTrackArtist: TextView
    private lateinit var dockedTrackDetails: TextView
    private lateinit var dockedDiagnosticsBtn: Button
    private lateinit var dockedClearBtn: Button
    private var dockedCastBtn: Button? = null
    private var pendingPlaylistInsertion = PlaylistInsertion.END
    private var selectedPlaylistIndex = -1
    private val selectedPlaylistIndices = linkedSetOf<Int>()
    private var hasExplicitPlaylistSelection = false
    private var playlistSelectionPending = false
    private val iconThemeManager by lazy { com.infinifolder.theme.IconThemeManager(applicationContext) }
    private val directoryCoverCache = object : android.util.LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val pendingDirectoryCovers = ConcurrentHashMap.newKeySet<String>()
    private val failedDirectoryCovers = ConcurrentHashMap.newKeySet<String>()
    private val directoryCoverExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AudioDirectoryCoverLoader").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private lateinit var dockedPlaylistHeader: TextView
    private lateinit var dockedPlaylistFooter: TextView
    private lateinit var dockedPlaylistItems: LinearLayout
    private var lastAutoScrolledDockedTrack: String? = null
    private lateinit var progressContainer: LinearLayout
    private lateinit var controlsRow: LinearLayout
    private lateinit var secondaryRow: LinearLayout
    private lateinit var volumeRow: LinearLayout
    private lateinit var wmpPlayerLayout: WmpPlayerLayout
    private lateinit var standardSeekThumb: android.graphics.drawable.Drawable
    private var visualizerBridge: RealAudioVisualizerBridge? = null
    private var winampVisualPaneOpen = true
    private var winampEqualizerWindowOpen = false
    private var visualVideoPlayback: VideoSurfacePlayback? = null
    private var visualVideoInput: VideoPlaybackInput? = null
    private var requestedCastVideo: Pair<Uri, Pair<Long, Boolean>>? = null
    private var pendingLocalVideoPlayback: Pair<Long, Boolean>? = null
    private val castLocalVideo = object : CastManager.LocalVideo {
        override fun pauseForCast(): Pair<Long, Boolean> {
            val playback = visualVideoPlayback
            val state = pendingLocalVideoPlayback ?: if (playback != null) {
                playback.positionMs to playback.isPlayRequested
            } else 0L to true
            pendingLocalVideoPlayback = null
            if (visualVideoInput != null) playback?.pause()
            return state
        }

        override fun resumeFromCast(positionMs: Long, playing: Boolean) {
            val track = AudioPlayerService.currentService?.currentTrack
                ?.takeIf { it.mediaKind == PlaylistMediaKind.VIDEO } ?: return
            val playback = visualVideoPlayback
            if (playback != null && visualVideoInput != null) {
                playback.view.visibility = View.VISIBLE
                playback.seekTo(positionMs)
                if (playing) playback.play() else playback.pause()
            } else {
                loadPlaylistVideo(track, visualLoadGeneration.get(), positionMs, playing)
            }
        }
    }
    private var visualVideoPlaying = false
    private var activeVisualTrackKey: String? = null
    private val visualLoadGeneration = java.util.concurrent.atomic.AtomicLong()
    private val visualImageAdvanceHandler = Handler(Looper.getMainLooper())
    private val visualImageAdvanceRunnable = object : Runnable {
        override fun run() {
            val service = AudioPlayerService.currentService
            if (service?.currentTrack?.mediaKind == PlaylistMediaKind.IMAGE) {
                if (service.repeatMode == RepeatMode.ONE) visualImageAdvanceHandler.postDelayed(this, 5_000L)
                else service.onVisualItemCompleted()
            }
        }
    }
    private val visualMediaExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "InfiniMediaVisualLoader").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val visualImageCache = object : android.util.LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val visualAnimationCache = ConcurrentHashMap<String, android.graphics.drawable.Drawable>()
    private val visualBitmapAnimationCache = ConcurrentHashMap<String, com.infinifolder.preview.BitmapAnimation>()
    private var visualImagePlayback: PlaylistImageAnimationPlayback? = null
    private var isShowingAnsiOverlay = false
    private var isPlayerResumed = false
    private val visualizerBands = FloatArray(16)
    private val visualizerWaveform = FloatArray(128)
    private var progressFramePosted = false
    private val progressFrameCallback = Choreographer.FrameCallback {
        progressFramePosted = false
        if (!isPlayerResumed) return@FrameCallback
        val service = AudioPlayerService.currentService ?: return@FrameCallback
        updateDisplayedProgress(service)
        if (service.isPlaying || visualVideoPlayback?.isPlaying == true) scheduleProgressFrame()
    }

    private var isUserSeeking = false
    private var showRemainingTime = false

    private var systemInsetLeft = 0
    private var systemInsetTop = 0
    private var systemInsetRight = 0
    private var systemInsetBottom = 0
    private var cutoutInsetLeft = 0
    private var cutoutInsetTop = 0
    private var cutoutInsetRight = 0
    private var cutoutInsetBottom = 0

    private fun getStatusBarHeight(): Int {
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else dp(24)
    }

    private fun updateRootPadding() {
        if (!::rootLayout.isInitialized) return
        val theme = ThemeManager.getAudioPlayerTheme(this)
        val isWinamp = (theme.id == AppThemeId.WINAMP_CLASSIC || theme.id == AppThemeId.CUSTOM_WSZ)
        val isWmp = theme.id == AppThemeId.WMP_GLASS
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val insetLeft = if (landscape) cutoutInsetLeft else systemInsetLeft
        val insetTop = if (landscape) cutoutInsetTop else systemInsetTop
        val insetRight = if (landscape) cutoutInsetRight else systemInsetRight
        val insetBottom = if (landscape) cutoutInsetBottom else systemInsetBottom
        val sidePadding = if (isWmp) 0 else dp(12)
        val padH = if (isWinamp) 0 else (sidePadding + insetLeft)
        val padRight = if (isWinamp) 0 else (sidePadding + insetRight)
        val effectiveTop = if (landscape) 0 else if (insetTop > 0) insetTop else getStatusBarHeight()
        val isSystemDark = ThemeManager.resolveIsDark(this)
        if (::topInsetArea.isInitialized) {
            topInsetArea.visibility = if (landscape) View.GONE else View.VISIBLE
            topInsetArea.layoutParams = LinearLayout.LayoutParams(-1, effectiveTop)
            topInsetArea.setBackgroundColor(if (isSystemDark) Color.BLACK else Color.WHITE)
        }
        val padT = if (isWinamp || isWmp) 0 else dp(6)
        val padB = (if (isWinamp || isWmp) 0 else dp(16)) + insetBottom
        rootLayout.setPadding(padH, padT, padRight, padB)
        updateTitleMenuHitTarget()
        updateMenuPopupAnchor()
    }

    /** Adds a standalone menu button in the former title-bar area when no skin title image is available. */
    private fun installTitleMenuHitTarget() {
        val host = findViewById<FrameLayout>(android.R.id.content) ?: return
        titleMenuHitHost = host
        val target = FrameLayout(this).apply {
            contentDescription = "Open menu"
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { showPlayerMenu() }
            val menuButton = TextView(this@AudioPlayerActivity).apply {
                text = "☰"
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(ThemeManager.getAudioPlayerTheme(this@AudioPlayerActivity).textPrimary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val selectable = android.util.TypedValue()
                if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, selectable, true)) {
                    setBackgroundResource(selectable.resourceId)
                }
            }
            addView(menuButton, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(4)
            })
        }
        titleMenuHitTarget = target
        host.addView(target, FrameLayout.LayoutParams(-1, dp(54), Gravity.TOP or Gravity.START))

        val popupAnchor = View(this).apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }
        menuPopupAnchor = popupAnchor
        host.addView(popupAnchor, FrameLayout.LayoutParams(dp(1), dp(1), Gravity.TOP or Gravity.START))

        updateTitleMenuHitTarget()
        updateMenuPopupAnchor()
        rootLayout.post {
            updateTitleMenuHitTarget()
            updateMenuPopupAnchor()
        }
    }

    private fun updateMenuPopupAnchor() {
        val anchor = menuPopupAnchor ?: return
        val host = titleMenuHitHost ?: return
        if (!::rootLayout.isInitialized) return
        val rootPosition = IntArray(2)
        val hostPosition = IntArray(2)
        rootLayout.getLocationOnScreen(rootPosition)
        host.getLocationOnScreen(hostPosition)
        val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val statusBarBottom = maxOf(
            hostPosition[1],
            rootPosition[1] + systemInsetTop,
            if (isLandscape) 0 else getStatusBarHeight()
        )
        val safeLeft = maxOf(hostPosition[0], rootPosition[0] + systemInsetLeft)
        val params = (anchor.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(dp(1), dp(1), Gravity.TOP or Gravity.START)
        params.width = dp(1)
        params.height = dp(1)
        params.gravity = Gravity.TOP or Gravity.START
        params.leftMargin = (safeLeft - hostPosition[0]).coerceAtLeast(0)
        params.topMargin = (statusBarBottom - hostPosition[1]).coerceAtLeast(0)
        anchor.layoutParams = params
    }

    private fun updateTitleMenuHitTarget() {
        val target = titleMenuHitTarget ?: return
        val host = titleMenuHitHost ?: return
        if (!::rootLayout.isInitialized) return
        val themeId = ThemeManager.getAudioPlayerTheme(this).id
        val usesSkinTitleBar = themeId == AppThemeId.WINAMP_CLASSIC || themeId == AppThemeId.CUSTOM_WSZ
        if (isLandscapeVideoFullscreen || usesSkinTitleBar) {
            target.visibility = View.GONE
            return
        }

        val rootPosition = IntArray(2)
        val hostPosition = IntArray(2)
        rootLayout.getLocationOnScreen(rootPosition)
        host.getLocationOnScreen(hostPosition)
        val insetHeight = if (::topInsetArea.isInitialized && topInsetArea.visibility == View.VISIBLE) {
            (topInsetArea.layoutParams?.height ?: topInsetArea.height).coerceAtLeast(0)
        } else 0
        val titleBarTop = rootPosition[1] - hostPosition[1] + rootLayout.paddingTop + insetHeight
        val params = (target.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(-1, dp(54), Gravity.TOP or Gravity.START)
        params.width = -1
        params.height = dp(54)
        params.gravity = Gravity.TOP or Gravity.START
        params.topMargin = titleBarTop.coerceAtLeast(0)
        target.layoutParams = params
        target.visibility = View.VISIBLE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.init(this)

        // Start warming the selected FluidLite bank while the player UI and
        // playlist/source are being prepared. The service repeats this safely
        // when it starts; FluidLite keeps one resident bank per process.
        com.infinifolder.audio.AudioProcessing.initialize(applicationContext)
        MidiSoundFontSettings.apply(applicationContext)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        setupUI()
        val audioTheme = ThemeManager.getAudioPlayerTheme(this)
        applyTheme(audioTheme)

        AudioPlayerService.addListener(this)
        ThemeManager.addListener(this)
        CastManager.localVideo = castLocalVideo
        CastManager.updateVisualization(fxPipeline.snapshot())
        CastManager.addListener(this)

        handleIntent(intent)
    }

    private var skinAnimationHost: java.io.Closeable? = null

    override fun onResume() {
        super.onResume()
        updateSystemBarsForOrientation()
        isPlayerResumed = true
        skinAnimationHost?.close()
        skinAnimationHost = ThemeManager.registerSkinAnimationHost {
            if (::winampMainWindowView.isInitialized) winampMainWindowView.invalidate()
            if (::dockedTitleBarView.isInitialized) dockedTitleBarView.invalidate()
            if (::dockedBottomBarView.isInitialized) dockedBottomBarView.invalidate()
            if (::dockedLeftBorder.isInitialized) dockedLeftBorder.invalidate()
            if (::dockedRightBorder.isInitialized) dockedRightBorder.invalidate()
            if (::dockedVisualWindow.isInitialized) dockedVisualWindow.invalidate()
            if (::dockedEqualizerView.isInitialized) dockedEqualizerView.invalidate()
        }
        applyTheme(ThemeManager.getAudioPlayerTheme(this))
        updateCastVisualPane()
        if (::fxArtworkView.isInitialized) {
            fxArtworkView.updateDisplayLead()
            fxArtworkView.onResume()
        }
        if (AudioPlayerService.currentService?.currentTrack?.mediaKind == PlaylistMediaKind.IMAGE) {
            (albumArtView.drawable as? android.graphics.drawable.Animatable)?.start()
            visualImagePlayback?.play()
        }
        updateCastButtonState()
        AudioPlayerService.currentService?.let {
            updateVisualizerCapture(it.audioSessionId)
            updateUIFromService(it)
            it.cacheFailure?.let { failure ->
                it.cacheFailure = null
                CacheFailureUi.offerCopy(this, failure.first, failure.second)
            }
        }
    }

    override fun onPause() {
        skinAnimationHost?.close(); skinAnimationHost = null
        isPlayerResumed = false
        (albumArtView.drawable as? android.graphics.drawable.Animatable)?.stop()
        visualImagePlayback?.pause()
        if (::ansiTerminalView.isInitialized) ansiTerminalView.setPlaying(false)
        AudioPlayerService.currentService?.prioritizeMetadataTracks(emptyList())
        stopProgressFrames()
        visualizerBridge?.detach()
        if (::fxArtworkView.isInitialized) {
            fxArtworkView.setAudioMetadata(null)
            fxArtworkView.releaseForHostPause()
            fxArtworkView.onPause()
        }
        if (::visualizerView.isInitialized) visualizerView.updateData(FloatArray(16))
        super.onPause()
    }

    private fun updateVisualizerCapture(sessionId: Int, explicitRequest: Boolean = false) {
        val service = AudioPlayerService.currentService
        val source = service?.analysisSource
        if (!isPlayerResumed || CastManager.isCastingVideo ||
            (!CastManager.isCasting && sessionId <= 0) || source == null
        ) {
            visualizerBridge?.detach()
            if (::visualizerView.isInitialized) visualizerView.updateData(FloatArray(16))
            return
        }
        visualizerBridge?.attach(source) {
            if (CastManager.isCasting) AudioPresentation(
                CastManager.analysisPositionMs * 1_000L, System.nanoTime(),
                if (CastManager.isRemotePlaying) 1f else 0f,
                revision = CastManager.analysisSeekRevision, source = "Cast receiver position estimate",
            ) else service.audioPresentation(source.id)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isLandscapeVideoFullscreen) {
            // Fullscreen is a UI state, not a side effect of landscape layout.
            // Keep the media host attached and let it remeasure for either
            // landscape rotation without rebuilding the hidden player windows.
            fullscreenVideoHost?.requestLayout()
            artCard.requestLayout()
            updateSystemBarsForOrientation()
            return
        }
        configureSkinLayout()
        applyTheme(ThemeManager.getAudioPlayerTheme(this))
        updateTrackView(AudioPlayerService.currentService?.currentTrack)
        updateSystemBarsForOrientation()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateSystemBarsForOrientation()
    }

    /** Hide Android's status and navigation bars in landscape, restoring them in portrait. */
    @Suppress("DEPRECATION")
    private fun updateSystemBarsForOrientation() {
        val immersive = isLandscapeVideoFullscreen ||
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let { controller ->
                controller.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (immersive) controller.hide(android.view.WindowInsets.Type.systemBars())
                else controller.show(android.view.WindowInsets.Type.systemBars())
            }
            if (::rootLayout.isInitialized) rootLayout.requestApplyInsets()
            return
        }
        val immersiveFlags = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        val decor = window.decorView
        decor.systemUiVisibility = if (immersive) decor.systemUiVisibility or immersiveFlags
        else decor.systemUiVisibility and immersiveFlags.inv()
        if (::rootLayout.isInitialized) rootLayout.requestApplyInsets()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        selectedPlaylistIndices.clear()
        hasExplicitPlaylistSelection = false
        retainPersistableReadGrants(intent)
        val directoryMimeHint = intent?.getStringExtra("mimeType") ?: intent?.type
            ?: intent?.data?.let { runCatching { contentResolver.getType(it) }.getOrNull() }
        val directoryAccessUri = intent?.getStringExtra(FileSelectionContract.EXTRA_RESULT_DIRECTORY)
            ?.takeIf(String::isNotBlank)?.let(Uri::parse)
            ?: intent?.data?.takeIf { directoryMimeHint == io.github.gretchycat.infiniselect.StorageAccess.DIRECTORY_MIME_TYPE }
        if (intent?.action == Intent.ACTION_SEND_MULTIPLE && directoryAccessUri == null) {
            val streams = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            if (streams.isNotEmpty()) {
                loadSharedMedia(intent, streams)
                return
            }
        }
        val requestedUri = directoryAccessUri ?: intent?.data ?: intent?.getStringExtra("uri")?.let { Uri.parse(it) }
        if (requestedUri == null) {
            val restoreIntent = Intent(this, AudioPlayerService::class.java).apply {
                action = AudioPlayerService.ACTION_RESTORE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(restoreIntent)
            else startService(restoreIntent)
            return
        }
        if (directoryAccessUri != null || directoryMimeHint == io.github.gretchycat.infiniselect.StorageAccess.DIRECTORY_MIME_TYPE) {
            val directoryUri = directoryAccessUri ?: requestedUri
            val directoryReference = intent?.getStringExtra(FileSelectionContract.EXTRA_RESULT_DIRECTORY_REFERENCE)
                ?: intent?.getStringExtra(FileSelectionContract.EXTRA_RESULT_AUTHORITATIVE_URI)
                ?: directoryUri.toString()
            val directoryName = intent?.getStringExtra(FileSelectionContract.EXTRA_RESULT_DIRECTORY_NAME)
                ?.takeIf(String::isNotBlank)
                ?: intent?.getStringExtra("displayName")?.removePrefix("Media from ")?.takeIf(String::isNotBlank)
                ?: "Media directory"
            val playlistTitle = intent?.getStringExtra("displayName")?.takeIf(String::isNotBlank) ?: directoryName
            loadDirectoryPlaylist(directoryUri, Uri.parse(directoryReference), playlistTitle, directoryName)
            return
        }
        val requestedReference = intent?.getStringExtra(FileSelectionContract.EXTRA_RESULT_AUTHORITATIVE_URI)
            ?: intent?.getStringArrayListExtra(FileSelectionContract.EXTRA_RESULT_AUTHORITATIVE_URIS)?.firstOrNull()
            ?: intent?.getStringArrayListExtra(FileSelectionContract.EXTRA_RESULT_SOURCE_REFERENCES)?.firstOrNull()
            ?: requestedUri.toString()
        val requestedName = intent?.getStringExtra("displayName") ?: requestedUri.lastPathSegment ?: "Audio Track"
        val requestedMime = intent?.getStringExtra("mimeType") ?: intent?.type
        val resolvedTarget = InfiniSelect.resolveSelectedSource(this, requestedUri, requestedReference,
            requestedName, requestedMime)
        val authoritativeTarget = resolvedTarget?.authoritativeUri
            ?: InfiniSelect.authoritativeUri(this, requestedReference)
            ?: InfiniSelect.authoritativeCandidate(null, requestedUri)
        val targetUri = resolvedTarget?.contentUri ?: requestedUri.takeIf {
            it.scheme.equals("content", true)
        }
        if (authoritativeTarget == null || targetUri == null) {
            Toast.makeText(this, "This storage location is not currently available", Toast.LENGTH_SHORT).show()
            return
        }
        if (intent?.action == ACTION_CAST_VIDEO) {
            queueStandaloneVideoForCast(targetUri, authoritativeTarget, requestedName, requestedMime,
                intent.getLongExtra(EXTRA_CAST_VIDEO_POSITION, 0L),
                intent.getBooleanExtra(EXTRA_CAST_VIDEO_PLAYING, true))
            return
        }
        val generation = playlistLoadGeneration.incrementAndGet()
        val displayName = requestedName

        val serviceIntent = Intent(this, AudioPlayerService::class.java).apply {
            action = AudioPlayerService.ACTION_LOAD
            data = targetUri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newRawUri(displayName, targetUri)
            putExtra("uri", targetUri.toString())
            putExtra("name", displayName)
            putExtra("mimeType", intent?.getStringExtra("mimeType") ?: intent?.type)
            putExtra(FileSelectionContract.EXTRA_RESULT_AUTHORITATIVE_URI, authoritativeTarget.toString())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }

        Thread {
            val tracks = mutableListOf<AudioTrack>()
            val playlistMime = intent?.getStringExtra("mimeType") ?: intent?.type
            val isDirectPlaylist = PlaylistExpander.isPlaylist(this, targetUri, displayName, playlistMime)

            if (isDirectPlaylist) {
                val playlistTracks = PlaylistExpander.expandPlaylist(this, targetUri,
                    authoritativePlaylistUri = authoritativeTarget)
                tracks.addAll(playlistTracks)
            } else {
                val parentUri = intent?.getStringExtra("parentUri")?.let { Uri.parse(it) }
                    ?: intent?.getStringExtra("extra_parent_uri")?.let { Uri.parse(it) }
                    ?: MediaSourceAdapter.getParentDirectory(this, targetUri)
                if (parentUri != null) {
                    try {
                        val siblings = MediaSourceAdapter.listFolder(this, parentUri)
                        tracks.addAll(PlaylistExpander.expandResourceEntries(this, siblings))
                    } catch (_: Exception) {}
                }
            }

            if (isDirectPlaylist) {
                com.infinifolder.storage.DiagnosticLog.record("audio.playlist.queued",
                    "format=${displayName.substringAfterLast('.', "").lowercase()} tracks=${tracks.size}")
                if (tracks.isEmpty()) runOnUiThread {
                    Toast.makeText(this, "No tracks found in this playlist", Toast.LENGTH_SHORT).show()
                }
            }

            if (tracks.none { it.authoritativeUri == authoritativeTarget }) {
                if (!isDirectPlaylist) {
                    tracks.add(0, AudioTrack(targetUri, displayName,
                        sourceReference = authoritativeTarget.toString()))
                }
            }

            var startIndex = tracks.indexOfFirst { it.authoritativeUri == authoritativeTarget }
            if (startIndex < 0) startIndex = 0
            if (generation != playlistLoadGeneration.get()) return@Thread

            runOnUiThread {
                if (generation != playlistLoadGeneration.get()) return@runOnUiThread
                fun applyPlaylistWhenServiceReady(attempt: Int) {
                    if (generation != playlistLoadGeneration.get() || isFinishing || isDestroyed) return
                    val service = AudioPlayerService.currentService
                    if (service == null) {
                        if (attempt < 20) {
                            window.decorView.postDelayed({ applyPlaylistWhenServiceReady(attempt + 1) }, 100)
                        } else {
                            com.infinifolder.storage.DiagnosticLog.record("audio.playlist.service_unavailable",
                                "format=${displayName.substringAfterLast('.', "").lowercase()}")
                        }
                        return
                    }
                    val isSameTrack = service.currentTrack?.authoritativeUri == authoritativeTarget
                    // The service may still regard the playlist document itself as
                    // current (for example when its URI had no useful extension and
                    // only the Activity's content sniff identified XSPF). Replacing
                    // the queue must discard that document, not preserve it as the
                    // active item at the end of the expanded track list.
                    if (isSameTrack && !isDirectPlaylist) {
                        service.updatePlaylistKeepCurrent(tracks, targetUri)
                        updateUIFromService(service)
                    } else {
                        service.setPlaylist(tracks, startIndex, preservePlaylistOrder = isDirectPlaylist)
                    }
                }
                applyPlaylistWhenServiceReady(0)
            }
        }.start()
    }

    private fun queueStandaloneVideoForCast(uri: Uri, reference: Uri, name: String, mime: String?,
        positionMs: Long, playing: Boolean) {
        val generation = playlistLoadGeneration.incrementAndGet()
        val start = positionMs.coerceAtLeast(0L) to playing
        requestedCastVideo = reference to start
        if (AudioPlayerService.currentService == null) {
            val restore = Intent(this, AudioPlayerService::class.java).setAction(AudioPlayerService.ACTION_RESTORE)
            startForegroundService(restore)
        }
        fun enqueue(attempt: Int) {
            if (generation != playlistLoadGeneration.get() || isFinishing || isDestroyed) return
            val service = AudioPlayerService.currentService
            if (service != null) {
                service.selectVideoForCast(AudioTrack(uri, name, mediaKind = PlaylistMediaKind.VIDEO,
                    sourceMimeType = mime, sourceReference = reference.toString()), start)
            } else if (attempt < 20) {
                window.decorView.postDelayed({ enqueue(attempt + 1) }, 100)
            } else {
                requestedCastVideo = null
                Toast.makeText(this, "Could not start the Cast player", Toast.LENGTH_LONG).show()
            }
        }
        enqueue(0)
    }

    private fun loadSharedMedia(intent: Intent, streams: List<Uri>) {
        val generation = playlistLoadGeneration.incrementAndGet()
        val authoritative = intent.getStringArrayListExtra(FileSelectionContract.EXTRA_RESULT_AUTHORITATIVE_URIS)
            ?: intent.getStringArrayListExtra(FileSelectionContract.EXTRA_RESULT_SOURCE_REFERENCES).orEmpty()
        val names = intent.getStringArrayListExtra(FileSelectionContract.EXTRA_RESULT_NAMES).orEmpty()
        val mimes = intent.getStringArrayListExtra(FileSelectionContract.EXTRA_RESULT_MIMES).orEmpty()
        Thread {
            val tracks = mutableListOf<AudioTrack>()
            val visitedPlaylists = mutableSetOf<String>()
            for ((index, contentUri) in streams.withIndex()) {
                if (generation != playlistLoadGeneration.get()) return@Thread
                val name = names.getOrNull(index)?.takeIf(String::isNotBlank)
                    ?: runCatching {
                        contentResolver.query(contentUri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                            null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        }
                    }.getOrNull() ?: contentUri.lastPathSegment.orEmpty()
                val mime = mimes.getOrNull(index)?.takeIf(String::isNotBlank)
                    ?: runCatching { contentResolver.getType(contentUri) }.getOrNull()
                    ?: "application/octet-stream"
                val reference = authoritative.getOrNull(index)?.takeIf(String::isNotBlank)
                    ?: InfiniSelect.authoritativeCandidate(null, contentUri)?.toString()
                    ?: continue
                val source = runCatching {
                    InfiniSelect.requireSelectedSource(this, contentUri, reference, name, mime)
                }.getOrNull() ?: continue
                if (PlaylistExpander.isPlaylist(name, mime)) {
                    tracks += PlaylistExpander.expandPlaylist(this, source.contentUri, visitedPlaylists,
                        authoritativePlaylistUri = source.authoritativeUri)
                    continue
                }
                val kind = when {
                    AnsiPlaybackSupport.isAnsiFile(name, mime) -> PlaylistMediaKind.ANSI
                    else -> when (MediaTypeDetector.detect(name, mime)) {
                        MediaType.VIDEO -> PlaylistMediaKind.VIDEO
                        MediaType.IMAGE -> PlaylistMediaKind.IMAGE
                        else -> PlaylistMediaKind.AUDIO
                    }
                }
                tracks += AudioTrack(source.contentUri, name, fileName = name,
                    sourceReference = source.authoritativeUri.toString(), mediaKind = kind, sourceMimeType = mime)
            }
            runOnUiThread {
                if (generation == playlistLoadGeneration.get()) {
                    replacePlaylistFromGeneratedTracks(tracks, generation, "No readable media was selected", preservePlaylistOrder = true)
                }
            }
        }.start()
    }

    private fun loadDirectoryPlaylist(
        directoryAccessUri: Uri,
        directoryReference: Uri,
        title: String,
        directoryName: String,
    ) {
        val generation = playlistLoadGeneration.incrementAndGet()
        Toast.makeText(this, "Scanning directory for media…", Toast.LENGTH_SHORT).show()
        Thread {
            val outcome = runCatching { DirectoryPlaylistGenerator.generate(this, directoryReference, directoryName) }
            if (generation != playlistLoadGeneration.get()) return@Thread
            runOnUiThread {
                if (generation != playlistLoadGeneration.get() || isFinishing || isDestroyed) return@runOnUiThread
                outcome.fold(
                    { result ->
                        com.infinifolder.storage.DiagnosticLog.record(
                            "audio.playlist.directory-generated",
                            "title=$title folders=${result.foldersVisited} tracks=${result.tracks.size} skipped=${result.unavailableItems} truncated=${result.truncated}")
                        if (result.truncated || result.unavailableItems > 0) {
                            val detail = if (result.truncated) "scan limit reached" else "some items were unavailable"
                            Toast.makeText(this, "Queued ${result.tracks.size} items; $detail", Toast.LENGTH_LONG).show()
                        }
                        replacePlaylistFromGeneratedTracks(result.tracks, generation,
                            "No supported audio, video, or image files were found", preservePlaylistOrder = true)
                    },
                    { error ->
                        com.infinifolder.storage.DiagnosticLog.record(
                            "audio.playlist.directory-scan.failed", "directory=$directoryAccessUri", error)
                        Toast.makeText(this, "Could not scan this directory: ${error.message ?: "unavailable"}",
                            Toast.LENGTH_LONG).show()
                    },
                )
            }
        }.start()
    }

    private fun replacePlaylistFromGeneratedTracks(
        tracks: List<AudioTrack>,
        generation: Long,
        emptyMessage: String,
        preservePlaylistOrder: Boolean = false,
    ) {
        if (tracks.isEmpty()) {
            Toast.makeText(this, emptyMessage, Toast.LENGTH_SHORT).show()
            return
        }
        val serviceIntent = Intent(this, AudioPlayerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
        else startService(serviceIntent)
        fun applyPlaylist(attempt: Int) {
            if (generation != playlistLoadGeneration.get() || isFinishing || isDestroyed) return
            val service = AudioPlayerService.currentService
            if (service == null) {
                if (attempt < 30) window.decorView.postDelayed({ applyPlaylist(attempt + 1) }, 100)
                else Toast.makeText(this, "The media queue could not be started", Toast.LENGTH_LONG).show()
                return
            }
            service.setPlaylist(tracks, 0, preservePlaylistOrder = preservePlaylistOrder)
            updateUIFromService(service)
        }
        applyPlaylist(0)
    }

    private fun openMediaSelection() {
        if (isFinishing || isDestroyed) return
        playlistSelectionPending = true
        val formats = buildList {
            addAll(runCatching {
                RuntimeCapabilities.library("sound").supportedFormats(Operations.PLAY).map { it.format }
            }.getOrDefault(emptyList()))
            addAll(runCatching {
                RuntimeCapabilities.library("canvas").supportedFormats(Operations.THUMBNAIL).map { it.format }
            }.getOrDefault(emptyList()))
            addAll(runCatching {
                RuntimeCapabilities.library("video").supportedFormats(Operations.PLAY).map { it.format }
            }.getOrDefault(emptyList()))
        }
        val categoryMimes = listOf("audio/*", "video/*", "image/*") + AnsiPlaybackSupport.mimeTypes
        val mimes = (categoryMimes + formats.flatMap { it.mimeTypes })
            .filter { it.isNotBlank() && it != "*/*" }.distinct().sorted()
        val extensions = (formats.flatMap { it.extensions } + AnsiPlaybackSupport.extensions)
            .map { it.removePrefix(".").lowercase(Locale.ROOT) }.filter(String::isNotBlank).distinct().sorted()
        InfiniSelect.open(this, OpenRequest(
            clientId = "infinimedia",
            displayName = "InfiniMedia",
            mimeTypes = mimes,
            allowMultiple = true,
            supportedExtensions = extensions,
            hideUnsupported = extensions.isNotEmpty(),
            multipleSelectionDelivery = MultipleSelectionDelivery.ITEM_URIS,
            // Media assembles its own queue from the selected resource identities.
            allowRecursiveAudioDirectories = true,
            progressReceiver = object : android.os.ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    if (!playlistSelectionPending) return
                    val data = resultData ?: Bundle()
                    val folders = data.getInt(io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_PROGRESS_FOLDERS)
                    val tracks = data.getInt(io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_PROGRESS_TRACKS)
                    when (resultCode) {
                        io.github.gretchycat.infiniselect.FileSelectionContract.RESULT_LOADING_STARTED ->
                            showPlaylistLoading("Scanning media files…")
                        io.github.gretchycat.infiniselect.FileSelectionContract.RESULT_LOADING_PROGRESS -> {
                            val label = data.getString(io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_PROGRESS_LABEL)
                            showPlaylistLoading(label?.takeIf { it.startsWith("Using ") }
                                ?: "Scanning folders…  $folders folders · $tracks items")
                        }
                        io.github.gretchycat.infiniselect.FileSelectionContract.RESULT_LOADING_FAILED -> {
                            com.infinifolder.storage.DiagnosticLog.record(
                                "audio.playlist.selection.failed",
                                "folders=$folders tracks=$tracks label=${data.getString(io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_PROGRESS_LABEL).orEmpty()}")
                            hidePlaylistLoading()
                            Toast.makeText(this@AudioPlayerActivity,
                                data.getString(io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_PROGRESS_LABEL)
                                    ?: "No supported media files were found", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            },
        ), REQUEST_OPEN_AUDIO)
    }

    private fun showPlaylistLoading(message: String) {
        if (!::dockedPlaylistLoadingOverlay.isInitialized || isFinishing || isDestroyed) return
        dockedPlaylistLoadingMessage.text = message
        dockedPlaylistLoadingOverlay.visibility = View.VISIBLE
    }

    private fun beginPlaylistUiLoad(message: String): Long {
        val loadId = playlistUiLoadGeneration.incrementAndGet()
        activePlaylistUiLoad = loadId
        playlistUiLoadStartedAt = android.os.SystemClock.elapsedRealtime()
        playlistUiLoadStage = ""
        playlistUiLastLoggedStage = ""
        playlistUiExpectedTracks = -1
        playlistUiExpectedRows = -1
        playlistUiLayoutWaiter = 0L
        playlistUiCompletionToast = null
        playlistUiLoadHandler.removeCallbacks(playlistUiElapsedTicker)
        setPlaylistUiLoadStage(loadId, message, "phase=begin")
        playlistUiLoadHandler.postDelayed(playlistUiElapsedTicker, 1000L)
        return loadId
    }

    private fun setPlaylistUiLoadStage(loadId: Long, message: String, detail: String = "", logStage: Boolean = true) {
        if (loadId == 0L || loadId != activePlaylistUiLoad) return
        val elapsedMs = (android.os.SystemClock.elapsedRealtime() - playlistUiLoadStartedAt).coerceAtLeast(0L)
        playlistUiLoadStage = message
        if (logStage && playlistUiLastLoggedStage != message) {
            playlistUiLastLoggedStage = message
            com.infinifolder.storage.DiagnosticLog.record(
                "audio.playlist.loading.stage",
                "generation=$loadId elapsedMs=$elapsedMs stage=$message $detail")
        }
        runOnUiThread {
            if (loadId != activePlaylistUiLoad || !::dockedPlaylistLoadingOverlay.isInitialized || isFinishing || isDestroyed) return@runOnUiThread
            val elapsed = ((android.os.SystemClock.elapsedRealtime() - playlistUiLoadStartedAt) / 1000L).coerceAtLeast(0L)
            dockedPlaylistLoadingMessage.text = "$message\n${elapsed}s"
            dockedPlaylistLoadingOverlay.visibility = View.VISIBLE
        }
    }

    private fun completePlaylistUiLoad(loadId: Long, outcome: String) {
        if (loadId == 0L || loadId != activePlaylistUiLoad) return
        val elapsedMs = (android.os.SystemClock.elapsedRealtime() - playlistUiLoadStartedAt).coerceAtLeast(0L)
        com.infinifolder.storage.DiagnosticLog.record(
            "audio.playlist.loading.$outcome",
            "generation=$loadId elapsedMs=$elapsedMs tracks=$playlistUiExpectedTracks rows=$playlistUiExpectedRows")
        val completionToast = playlistUiCompletionToast
        activePlaylistUiLoad = 0L
        playlistUiLoadStartedAt = 0L
        playlistUiLoadStage = ""
        playlistUiLastLoggedStage = ""
        playlistUiCompletionToast = null
        playlistUiLoadHandler.removeCallbacks(playlistUiElapsedTicker)
        if (::dockedPlaylistLoadingOverlay.isInitialized) dockedPlaylistLoadingOverlay.visibility = View.GONE
        if (!completionToast.isNullOrBlank() && !isFinishing && !isDestroyed) {
            Toast.makeText(this, completionToast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun hidePlaylistLoading() {
        activePlaylistUiLoad = 0L
        playlistUiLoadStartedAt = 0L
        playlistUiLoadStage = ""
        playlistUiLastLoggedStage = ""
        playlistUiCompletionToast = null
        playlistUiLoadHandler.removeCallbacks(playlistUiElapsedTicker)
        if (::dockedPlaylistLoadingOverlay.isInitialized) dockedPlaylistLoadingOverlay.visibility = View.GONE
    }

    private fun retainPersistableReadGrants(source: Intent?) {
        source ?: return
        if (source.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION == 0) return
        val flags = source.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (flags == 0) return
        val uris = linkedSetOf<Uri>()
        source.data?.takeUnless(InfiniSelect::isTemporaryAccessUri)?.let(uris::add)
        source.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) clip.getItemAt(index).uri
                ?.takeUnless(InfiniSelect::isTemporaryAccessUri)
                ?.let(uris::add)
        }
        source.getStringArrayListExtra(io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_RESULT_URIS)
            ?.mapNotNullTo(uris) { runCatching { Uri.parse(it) }.getOrNull() }
        uris.removeAll(InfiniSelect::isTemporaryAccessUri)
        uris.forEach { uri -> runCatching { io.github.gretchycat.infiniselect.StorageAccess.retain(this, uri, flags) } }
    }

    private fun savePlaylistExternally() {
        val service = AudioPlayerService.currentService ?: return
        val snapshot = synchronized(service.playlist) { service.playlist.toList() }
        if (snapshot.isEmpty()) {
            Toast.makeText(this, "The playlist is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val formats = AudioPlaylistExportFormat.entries
        val formatPicker = Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@AudioPlayerActivity,
                android.R.layout.simple_spinner_item,
                formats.map { it.label },
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(formats.indexOf(AudioPlaylistExportFormat.JSPF))
        }
        val nameInput = android.widget.EditText(this).apply {
            setSingleLine(true)
            setText("InfiniMedia Playlist.jspf")
            setSelection(text.length)
            hint = "Playlist filename"
        }
        formatPicker.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val format = formats.getOrNull(position) ?: return
                val updated = format.filename(nameInput.text.toString())
                if (updated != nameInput.text.toString()) {
                    nameInput.setText(updated)
                    nameInput.setSelection(updated.length)
                }
            }
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
            addView(TextView(this@AudioPlayerActivity).apply {
                text = "Playlist format"
                textSize = 13f
            })
            addView(formatPicker)
            addView(TextView(this@AudioPlayerActivity).apply {
                text = "Filename"
                textSize = 13f
                setPadding(0, dp(8), 0, 0)
            })
            addView(nameInput)
        }
        ThemeManager.createDialogBuilder(this)
            .setTitle("Save playlist")
            .setMessage("JSPF is the default and preserves InfiniMedia playlist metadata.")
            .setView(form)
            .setPositiveButton("Choose location") { _, _ ->
                val format = formats.getOrNull(formatPicker.selectedItemPosition)
                    ?: AudioPlaylistExportFormat.JSPF
                val name = format.filename(nameInput.text.toString())
                val bytes = runCatching { format.encode(snapshot, name.substringBeforeLast('.')) }.getOrElse {
                    Toast.makeText(this, "Could not create playlist: ${it.message ?: "encoding failed"}", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val source = runCatching {
                    InfiniSelect.createDocument(this, name, format.mimeType, bytes)
                }.getOrElse {
                    Toast.makeText(this, "Could not prepare playlist for saving: ${it.message ?: "failed"}", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val request = runCatching { io.github.gretchycat.infiniselect.SaveRequest(
                    clientId = "infinimedia",
                    displayName = "InfiniMedia",
                    fileName = name,
                    mimeType = format.mimeType,
                    sourceUri = source,
                    sourceSizeBytes = bytes.size.toLong(),
                ) }.getOrElse {
                    Toast.makeText(this, it.message ?: "Invalid filename", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                runCatching { InfiniSelect.save(this, request, REQUEST_SAVE_PLAYLIST) }
                    .onFailure { Toast.makeText(this, "Could not open a save location: ${it.message ?: "unavailable"}", Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddTracksDialog() {
        val service = AudioPlayerService.currentService
        val (trackCount, currentIndex) = if (service == null) 0 to -1 else synchronized(service.playlist) {
            service.playlist.size to service.currentIndex
        }
        if (!shouldAskPlaylistInsertion(trackCount, currentIndex)) {
            pendingPlaylistInsertion = PlaylistInsertion.END
            openMediaSelection()
            return
        }
        ThemeManager.createDialogBuilder(this)
            .setTitle("Queue media")
            .setItems(arrayOf("After the current item", "At the end of the queue")) { _, which ->
                pendingPlaylistInsertion = if (which == 0) PlaylistInsertion.AFTER_CURRENT else PlaylistInsertion.END
                openMediaSelection()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Add the chooser result to the existing queue; it never replaces the active playlist. */
    private fun enqueueSelection(data: Intent, loadId: Long) {
        val insertion = pendingPlaylistInsertion
        pendingPlaylistInsertion = PlaylistInsertion.END
        setPlaylistUiLoadStage(loadId, "Reading selected media…", "phase=read-selection")
        val selectionStartedAt = android.os.SystemClock.elapsedRealtime()
        val selectionResult = runCatching { InfiniSelect.readResult(this, data) }
        val selection = selectionResult.getOrNull()
        com.infinifolder.storage.DiagnosticLog.record(
            "audio.playlist.selection.received",
            "elapsedMs=${android.os.SystemClock.elapsedRealtime() - selectionStartedAt} items=${selection?.items?.size ?: 0} hasPlaylist=${selection?.playlistUri != null}",
            selectionResult.exceptionOrNull())
        val items = selection?.items.orEmpty()
        if (items.isEmpty() && selection?.playlistUri == null) {
            completePlaylistUiLoad(loadId, "empty")
            Toast.makeText(this, "No media files were selected", Toast.LENGTH_SHORT).show()
            return
        }
        setPlaylistUiLoadStage(loadId, "Preparing ${items.size} selected item${if (items.size == 1) "" else "s"}…", "phase=prepare")
        Thread {
            try {
                val preparationStartedAt = android.os.SystemClock.elapsedRealtime()
                val tracks = mutableListOf<AudioTrack>()
                val selectedPlaylist = selection?.playlistUri
                val isGeneratedSelectionPlaylist = data.hasExtra(
                    io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_RESULT_PLAYLIST_URI)
                var sortElapsedMs = 0L
                var playlistExpansionElapsedMs = 0L
                var playlistItemsFound = 0
                if (selectedPlaylist != null && !isGeneratedSelectionPlaylist) {
                    // A playlist file's order is authored content. Keep its track order
                    // intact when appending it to the current queue.
                    setPlaylistUiLoadStage(loadId, "Reading playlist document…", "phase=expand-playlist")
                    val expansionStartedAt = android.os.SystemClock.elapsedRealtime()
                    playlistItemsFound = 1
                    tracks += PlaylistExpander.expandPlaylist(this, selectedPlaylist,
                        authoritativePlaylistUri = items.firstOrNull()?.authoritativeUri)
                    playlistExpansionElapsedMs = android.os.SystemClock.elapsedRealtime() - expansionStartedAt
                    com.infinifolder.storage.DiagnosticLog.record(
                        "audio.playlist.prepare.playlist-expanded",
                        "source=selected-playlist tracks=${tracks.size} elapsedMs=$playlistExpansionElapsedMs")
                } else {
                    // Recursive selections stay grouped by source directory, with each
                    // album's files alphabetical inside the group and its cover first.
                    setPlaylistUiLoadStage(loadId, "Sorting ${items.size} selected items…", "phase=sort")
                    val sortStartedAt = android.os.SystemClock.elapsedRealtime()
                    val recursive = items.any { it.directoryUri != null && it.directoryArtworkMetadataResolved }
                    val orderedItems = if (recursive) {
                        items.sortedWith(compareBy<io.github.gretchycat.infiniselect.SelectionItem>(
                            { it.directoryName.orEmpty().lowercase(Locale.ROOT) },
                            { it.directoryReference ?: it.directoryUri?.toString().orEmpty() },
                            { it.name.lowercase(Locale.ROOT) },
                            { it.name },
                        ))
                    } else {
                        items.sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }, { it.name }))
                    }
                    sortElapsedMs = android.os.SystemClock.elapsedRealtime() - sortStartedAt
                    com.infinifolder.storage.DiagnosticLog.record(
                        "audio.playlist.prepare.sorted",
                        "items=${items.size} recursive=$recursive elapsedMs=$sortElapsedMs")

                    val coverDirectories = mutableSetOf<String>()
                    for (item in orderedItems) {
                        val directoryIdentity = item.directoryReference
                            ?: item.directoryUri?.toString()
                        val coverUri = item.directoryCoverUri
                        val coverReference = item.directoryCoverReference?.let { Uri.parse(it) }
                            ?: coverUri?.let { coverAccessUri ->
                                InfiniSelect.authoritativeUri(this, coverAccessUri.toString()) ?: coverAccessUri
                            }
                        val coverIdentity = coverReference?.let { reference ->
                            (InfiniSelect.authoritativeUri(this, reference.toString()) ?: reference).toString()
                        }
                        if (recursive && directoryIdentity != null && coverDirectories.add(directoryIdentity) &&
                            coverUri != null && coverIdentity != null) {
                            val coverName = InfiniSelect.displayName(this, coverReference ?: coverUri)
                                ?.takeIf(String::isNotBlank)
                                ?: coverUri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)
                                ?: "cover"
                            val coverMime = com.infinifolder.mime.MimeRegistry.guess(coverName)
                                .takeIf { it.startsWith("image/", ignoreCase = true) } ?: "image/*"
                            tracks += AudioTrack(uri = coverUri, title = coverName, fileName = coverName,
                                sourceReference = coverIdentity,
                                directoryUri = item.directoryUri, directoryName = item.directoryName,
                                directoryReference = item.directoryReference,
                                directoryCoverUri = coverUri,
                                directoryCoverReference = coverIdentity,
                                directoryArtworkMetadataResolved = true,
                                mediaKind = PlaylistMediaKind.IMAGE, sourceMimeType = coverMime)
                        }
                        val itemIdentity = InfiniSelect.authoritativeUri(this, item.authoritativeUri.toString())
                            ?: item.authoritativeUri
                        if (recursive && coverIdentity != null && itemIdentity.toString() == coverIdentity) {
                            continue
                        }
                        // Choose playlist handling from the filename extension only. The
                        // post-enqueue metadata work validates the actual content; probing
                        // each URI here can turn a multi-file selection into hundreds of
                        // slow provider reads before playback starts.
                        val itemIsPlaylist = PlaylistExpander.isPlaylist(item.name)
                        if (itemIsPlaylist) {
                            playlistItemsFound++
                            val before = tracks.size
                            val expansionStartedAt = android.os.SystemClock.elapsedRealtime()
                            tracks += PlaylistExpander.expandPlaylist(this, item.uri,
                                authoritativePlaylistUri = item.authoritativeUri)
                            val expansionElapsedMs = android.os.SystemClock.elapsedRealtime() - expansionStartedAt
                            playlistExpansionElapsedMs += expansionElapsedMs
                            com.infinifolder.storage.DiagnosticLog.record(
                                "audio.playlist.prepare.playlist-expanded",
                                "name=${item.name} added=${tracks.size - before} elapsedMs=$expansionElapsedMs")
                        } else {
                            val kind = when {
                                AnsiPlaybackSupport.isAnsiFile(item.name, item.mimeType) -> PlaylistMediaKind.ANSI
                                else -> when (MediaTypeDetector.detect(item.name, item.mimeType)) {
                                    MediaType.IMAGE -> PlaylistMediaKind.IMAGE
                                    MediaType.VIDEO -> PlaylistMediaKind.VIDEO
                                    else -> PlaylistMediaKind.AUDIO
                                }
                            }
                            val sourceReference = item.authoritativeUri.toString()
                            val sourceUri = item.contentUri
                            val coverReference = item.directoryCoverReference
                            val coverUri = item.directoryCoverUri
                            tracks += AudioTrack(uri = sourceUri, title = item.name, fileName = item.name,
                                sourceReference = sourceReference,
                                directoryUri = item.directoryUri, directoryName = item.directoryName,
                                directoryReference = item.directoryReference,
                                directoryCoverUri = coverUri,
                                directoryCoverReference = coverReference,
                                directoryArtworkMetadataResolved = item.directoryArtworkMetadataResolved,
                                mediaKind = kind, sourceMimeType = item.mimeType)
                        }
                    }
                }
                com.infinifolder.storage.DiagnosticLog.record(
                    "audio.playlist.selection.prepared",
                    "items=${items.size} tracks=${tracks.size} playlistItems=$playlistItemsFound sortMs=$sortElapsedMs playlistExpansionMs=$playlistExpansionElapsedMs elapsedMs=${android.os.SystemClock.elapsedRealtime() - preparationStartedAt}")
                if (loadId != activePlaylistUiLoad) return@Thread
                setPlaylistUiLoadStage(loadId, "Sending ${tracks.size} media items to the player…", "phase=prepared")
                runOnUiThread {
                    if (isFinishing || isDestroyed || loadId != activePlaylistUiLoad) return@runOnUiThread
                    if (tracks.isEmpty()) {
                        completePlaylistUiLoad(loadId, "empty")
                        Toast.makeText(this, "No supported media was found", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    try {
                        val serviceIntent = Intent(this, AudioPlayerService::class.java)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
                        else startService(serviceIntent)
                        setPlaylistUiLoadStage(loadId, "Waiting for the media service…", "phase=service-start")
                        fun addWhenReady(attempt: Int) {
                            if (isFinishing || isDestroyed || loadId != activePlaylistUiLoad) return
                            val service = AudioPlayerService.currentService
                            if (service == null) {
                                if (attempt < 20) {
                                    if (attempt == 0 || attempt == 10) {
                                        setPlaylistUiLoadStage(loadId, "Waiting for the media service…", "phase=service-wait attempt=$attempt")
                                    }
                                    window.decorView.postDelayed({ addWhenReady(attempt + 1) }, 100)
                                } else {
                                    completePlaylistUiLoad(loadId, "service-unavailable")
                                    Toast.makeText(this, "The media queue could not be started", Toast.LENGTH_SHORT).show()
                                }
                                return
                            }
                            setPlaylistUiLoadStage(loadId, "Adding ${tracks.size} media items to the queue…", "phase=enqueue")
                            val selectedTracks = synchronized(service.playlist) {
                                selectedPlaylistIndices.mapNotNull { service.playlist.getOrNull(it) }
                            }
                            service.enqueueAll(tracks, insertion)
                            remapPlaylistSelection(service, selectedTracks)
                            val queued = synchronized(service.playlist) { ArrayList(service.playlist) }
                            playlistUiExpectedTracks = queued.size
                            playlistUiExpectedRows = playlistDisplayRows(queued).size
                            playlistUiCompletionToast = "Added ${tracks.size} media ${if (tracks.size == 1) "item" else "items"}"
                            setPlaylistUiLoadStage(loadId, "Showing ${queued.size} tracks…", "phase=rows-queued expectedRows=$playlistUiExpectedRows")
                        }
                        addWhenReady(0)
                    } catch (error: Exception) {
                        com.infinifolder.storage.DiagnosticLog.record("audio.playlist.selection.enqueue-failed", error = error)
                        completePlaylistUiLoad(loadId, "failed")
                        Toast.makeText(this, "Could not add the selected media", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (error: Exception) {
                com.infinifolder.storage.DiagnosticLog.record("audio.playlist.selection.prepare-failed", error = error)
                runOnUiThread {
                    if (loadId != activePlaylistUiLoad || isFinishing || isDestroyed) return@runOnUiThread
                    completePlaylistUiLoad(loadId, "failed")
                    Toast.makeText(this, "Could not prepare the selected media", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private var isLandscapeVideoFullscreen = false
    private var previousRequestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var previousWindowedConfigurationOrientation = android.content.res.Configuration.ORIENTATION_UNDEFINED
    private var previousWindowedDisplayRotation = android.view.Surface.ROTATION_0
    private val fullscreenButtonHandler = Handler(Looper.getMainLooper())
    private val hideFullscreenButton = Runnable {
        if (::fullscreenVideoButton.isInitialized) fullscreenVideoButton.visibility = View.GONE
        if (::visualFxEditorOverlayButton.isInitialized) visualFxEditorOverlayButton.visibility = View.GONE
        fullscreenVideoControls?.visibility = View.GONE
    }

    private fun toggleLandscapeVideoFullscreen() {
        if (isLandscapeVideoFullscreen) {
            exitLandscapeVideoFullscreen()
        } else if (canShowVisualFullscreen()) {
            enterLandscapeVideoFullscreen()
        }
    }

    private fun showFullscreenVideoButton() {
        if ((!isLandscapeVideoFullscreen && !canShowVisualFullscreen()) || !::fullscreenVideoButton.isInitialized) return
        fullscreenVideoButton.text = if (isLandscapeVideoFullscreen) "⤡" else "⛶  Full screen"
        fullscreenVideoButton.contentDescription = if (isLandscapeVideoFullscreen) {
            "Return to windowed visual media"
        } else {
            "Open visual media full screen in landscape"
        }
        fullscreenVideoButton.visibility = View.VISIBLE
        if (::visualFxEditorOverlayButton.isInitialized) {
            visualFxEditorOverlayButton.visibility = if (canShowFxPipelineEditor()) View.VISIBLE else View.GONE
        }
        if (isLandscapeVideoFullscreen) {
            fullscreenVideoControls?.visibility = View.VISIBLE
            updateFullscreenPlayPauseControl()
        }
        fullscreenButtonHandler.removeCallbacks(hideFullscreenButton)
        fullscreenButtonHandler.postDelayed(hideFullscreenButton, 4_000L)
    }

    private fun enterLandscapeVideoFullscreen() {
        if (isLandscapeVideoFullscreen || !::artCard.isInitialized ||
            !canShowVisualFullscreen()) return
        isLandscapeVideoFullscreen = true
        updateTitleMenuHitTarget()
        previousRequestedOrientation = requestedOrientation
        previousWindowedConfigurationOrientation = resources.configuration.orientation
        previousWindowedDisplayRotation = currentDisplayRotation()
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        fullscreenButtonHandler.removeCallbacks(hideFullscreenButton)
        fullscreenVideoButton.visibility = View.GONE
        if (::visualFxEditorOverlayButton.isInitialized) visualFxEditorOverlayButton.visibility = View.GONE
        preFullscreenVisibility = (0 until rootLayout.childCount)
            .map { rootLayout.getChildAt(it) }
            .associateWith { it.visibility }
        preFullscreenSystemUiVisibility = window.decorView.systemUiVisibility
        preFullscreenVisibility.keys.forEach { it.visibility = View.GONE }
        (artCard.parent as? android.view.ViewGroup)?.removeView(artCard)
        val host = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            setOnClickListener { showFullscreenVideoButton() }
        }
        fullscreenVideoHost = host
        host.addView(artCard, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        fullscreenVideoControls = createFullscreenVideoControls().also { controls ->
            host.addView(controls, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(28)
            })
        }
        rootLayout.addView(host, LinearLayout.LayoutParams(-1, 0, 1f))
        applyFullscreenBlackBackdrop()
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    private fun applyFullscreenBlackBackdrop() {
        if (!isLandscapeVideoFullscreen) return
        if (!fullscreenBlackBackdropActive) {
            fullscreenBlackBackdropActive = true
            fullscreenRootBackground = rootLayout.background
            fullscreenArtCardBackground = artCard.background
        }
        rootLayout.setBackgroundColor(Color.BLACK)
        fullscreenVideoHost?.setBackgroundColor(Color.BLACK)
        artCard.setBackgroundColor(Color.BLACK)
    }

    private fun restoreFullscreenBackdrop() {
        if (!fullscreenBlackBackdropActive) return
        rootLayout.background = fullscreenRootBackground
        fullscreenRootBackground = null
        artCard.background = fullscreenArtCardBackground
        fullscreenArtCardBackground = null
        fullscreenBlackBackdropActive = false
    }

    private fun canShowVisualFullscreen(): Boolean = AudioPlayerService.currentService?.currentTrack != null

    private fun exitLandscapeVideoFullscreen() {
        if (!isLandscapeVideoFullscreen) return
        restoreFullscreenBackdrop()
        isLandscapeVideoFullscreen = false
        updateTitleMenuHitTarget()
        fullscreenButtonHandler.removeCallbacks(hideFullscreenButton)
        if (::fullscreenVideoButton.isInitialized) fullscreenVideoButton.visibility = View.GONE
        if (::visualFxEditorOverlayButton.isInitialized) visualFxEditorOverlayButton.visibility = View.GONE
        fullscreenVideoControls = null
        fullscreenPlayPauseControl = null
        fullscreenVideoHost?.let { host ->
            (artCard.parent as? android.view.ViewGroup)?.removeView(artCard)
            rootLayout.removeView(host)
        }
        fullscreenVideoHost = null
        val theme = ThemeManager.getAudioPlayerTheme(this)
        if (theme.id == AppThemeId.WINAMP_CLASSIC || theme.id == AppThemeId.CUSTOM_WSZ) {
            attachArtCardToVisualWindow(true)
        } else {
            attachArtCardToVisualWindow(false)
        }
        preFullscreenVisibility.forEach { (view, visibility) -> view.visibility = visibility }
        preFullscreenVisibility = emptyMap()
        preFullscreenSystemUiVisibility?.let {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = it
        }
        preFullscreenSystemUiVisibility = null
        requestedOrientation = windowedOrientationRequest(
            previousWindowedConfigurationOrientation,
            previousWindowedDisplayRotation,
            previousRequestedOrientation,
        )
        previousRequestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        previousWindowedConfigurationOrientation = android.content.res.Configuration.ORIENTATION_UNDEFINED
        previousWindowedDisplayRotation = android.view.Surface.ROTATION_0
    }

    @Suppress("DEPRECATION")
    private fun currentDisplayRotation(): Int = if (Build.VERSION.SDK_INT >= 30) {
        display?.rotation ?: windowManager.defaultDisplay.rotation
    } else {
        windowManager.defaultDisplay.rotation
    }

    private fun createFullscreenVideoControls(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(7), dp(8), dp(7))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(0xdd101318.toInt())
            setStroke(dp(1), 0x99ffffff.toInt())
        }
        elevation = dp(8).toFloat()
        isClickable = true
        isFocusable = true
        visibility = View.GONE

        addFullscreenControl("⏮", "Previous track") {
            AudioPlayerService.currentService?.playPrevious()
        }
        addFullscreenControl("−10", "Back 10 seconds") { seekFullscreenMediaBy(-10_000L) }
        fullscreenPlayPauseControl = addFullscreenControl("▶", "Play") {
            toggleCurrentMediaPlayback()
            updatePlayPauseButton(currentMediaIsPlaying())
        }
        addFullscreenControl("+10", "Forward 10 seconds") { seekFullscreenMediaBy(10_000L) }
        addFullscreenControl("⏭", "Next track") {
            AudioPlayerService.currentService?.playNext()
        }
    }

    private fun LinearLayout.addFullscreenControl(label: String, description: String, action: () -> Unit): TextView =
        TextView(this@AudioPlayerActivity).apply {
            text = label
            textSize = if (label.length > 2) 16f else 22f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = description
            isClickable = true
            isFocusable = true
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(52))
            setOnClickListener {
                action()
                if (isLandscapeVideoFullscreen) showFullscreenVideoButton()
            }
        }.also { addView(it) }

    private fun seekFullscreenMediaBy(offsetMs: Long) {
        val service = AudioPlayerService.currentService ?: return
        when (service.currentTrack?.mediaKind) {
            PlaylistMediaKind.VIDEO -> {
                if (CastManager.isCasting) {
                    CastManager.seek(VideoControls.seekPosition(CastManager.displayPositionMs + offsetMs,
                        CastManager.displayDurationMs.takeIf { it > 0L }))
                } else {
                    val playback = visualVideoPlayback ?: return
                    playback.seekTo(VideoControls.seekPosition(playback.positionMs + offsetMs, playback.durationMs))
                }
            }
            PlaylistMediaKind.AUDIO, PlaylistMediaKind.ANSI -> {
                val casting = CastManager.isCasting
                val position = if (casting) CastManager.displayPositionMs else service.currentPosition.toLong()
                val duration = (if (casting) CastManager.displayDurationMs else service.currentDuration.toLong())
                    .takeIf { it > 0L }
                val target = VideoControls.seekPosition(position + offsetMs, duration)
                if (casting) CastManager.seek(target) else service.seekTo(target.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
            else -> return
        }
        updateDisplayedProgress(service)
    }

    private fun currentMediaIsPlaying(): Boolean {
        val service = AudioPlayerService.currentService ?: return false
        return when (service.currentTrack?.mediaKind) {
            PlaylistMediaKind.VIDEO -> visualVideoPlayback?.isPlaying == true
            else -> if (CastManager.isCasting) CastManager.isRemotePlaying else service.isPlaying
        }
    }

    private fun updateFullscreenPlayPauseControl() {
        val control = fullscreenPlayPauseControl ?: return
        val playing = currentMediaIsPlaying()
        control.text = if (playing) "⏸" else "▶"
        control.contentDescription = if (playing) "Pause" else "Play"
    }

    private fun setupUI() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnApplyWindowInsetsListener { _, insets ->
                val safe = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                } else null
                val cutout = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
                systemInsetLeft = safe?.left ?: insets.systemWindowInsetLeft
                systemInsetTop = safe?.top ?: insets.systemWindowInsetTop
                systemInsetRight = safe?.right ?: insets.systemWindowInsetRight
                systemInsetBottom = safe?.bottom ?: insets.systemWindowInsetBottom
                cutoutInsetLeft = cutout?.safeInsetLeft ?: 0
                cutoutInsetTop = cutout?.safeInsetTop ?: 0
                cutoutInsetRight = cutout?.safeInsetRight ?: 0
                cutoutInsetBottom = cutout?.safeInsetBottom ?: 0
                updateRootPadding()
                insets
            }
        }

        // The former title/menu bar is removed; the skin title image or standalone button opens the menu.
        topInsetArea = View(this).apply {
            val isDark = ThemeManager.resolveIsDark(this@AudioPlayerActivity)
            setBackgroundColor(if (isDark) Color.BLACK else Color.WHITE)
        }
        rootLayout.addView(topInsetArea, LinearLayout.LayoutParams(-1, 0))

        // 1. Skin Player Container (Main Window docked at top, Playlist Window taking remaining height)
        skinContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        // Main Window (275x116 scaled to full width, fixed at top, not in scrollview)
        winampMainWindowView = WinampMainWindowView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        setupWinampMainWindow()
        // Docked Playlist Sub-Window (fills remaining vertical screen space)
        dockedSubWindow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        setupDockedSubWindow()
        setupDetailsWindow()
        rootLayout.addView(skinContainer)

        // 2. Non-Skin Fallback Container (Scrollable column for standard Material / AMOLED themes)
        nonSkinScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        nonSkinColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        mainColumn = nonSkinColumn

        // Winamp Digital Display Console / Screen
        consoleCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            val lp = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(10)
            }
            layoutParams = lp
        }

        val ledRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }

        timerLedView = TextView(this).apply {
            text = "00:00"
            textSize = 26f
            typeface = Typeface.MONOSPACE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                showRemainingTime = !showRemainingTime
                updateTimeDisplay()
            }
        }
        ledRow.addView(timerLedView)

        val spacer = View(this)
        ledRow.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))

        val badgesCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }

        stereoBadge = TextView(this).apply {
            text = "STEREO"
            textSize = 10f
            typeface = Typeface.MONOSPACE
        }
        badgesCol.addView(stereoBadge)

        val techRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        kbpsBadge = TextView(this).apply {
            text = "320 KBPS"
            textSize = 10f
            typeface = Typeface.MONOSPACE
        }
        techRow.addView(kbpsBadge)

        khzBadge = TextView(this).apply {
            text = "44 KHZ"
            textSize = 10f
            typeface = Typeface.MONOSPACE
        }
        techRow.addView(khzBadge, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(6)
        })
        badgesCol.addView(techRow)
        ledRow.addView(badgesCol)

        consoleCard.addView(ledRow)

        // Title, Artist & Marquee
        trackTitleText = TextView(this).apply {
            text = "Audio Title"
            textSize = 15f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.START
            maxLines = 1
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            isSelected = true
        }
        consoleCard.addView(trackTitleText, LinearLayout.LayoutParams(-1, -2))

        trackArtistText = TextView(this).apply {
            text = "Artist / Album"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.START
            setPadding(0, dp(2), 0, dp(2))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        consoleCard.addView(trackArtistText, LinearLayout.LayoutParams(-1, -2))

        // Animated Spectrum Visualizer (inside display console)
        visualizerView = VisualizerView(this).apply {
            val lp = LinearLayout.LayoutParams(-1, dp(38)).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
            layoutParams = lp
        }
        visualizerView.setOnClickListener {
            updateVisualizerCapture(AudioPlayerService.currentService?.audioSessionId ?: 0, explicitRequest = true)
        }
        consoleCard.addView(visualizerView)

        technicalInfoText = TextView(this).apply {
            text = "Audio information unavailable"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.START
            setOnClickListener { showDiagnosticsDialog() }
        }
        consoleCard.addView(technicalInfoText, LinearLayout.LayoutParams(-1, -2))

        mainColumn.addView(consoleCard)

        // Headerless visual media pane. Audio art is the first content type; the
        // surface leaves room for video and other visual media sources to be added.
        artCard = AspectRatio16x9FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            }
            clipToOutline = true
            setOnClickListener { showFullscreenVideoButton() }
        }

        ansiTerminalView = AnsiTerminalView(this) {
            val service = AudioPlayerService.currentService ?: return@AnsiTerminalView
            service.activeAnsiOverlay?.let(service::completeAnsiOverlay)
        }.apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        artCard.addView(ansiTerminalView)

        albumArtView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            contentDescription = "Visual media"
            setOnClickListener { showFullscreenVideoButton() }
        }
        artCard.addView(albumArtView)
        fxArtworkView = FxArtworkView(this).apply {
            setImageSourceWidthScale(fxPipeline.imageGeneratorWidthScale())
            setGraph(fxPipeline.graph(hasImageSource = false))
        }
        artCard.addView(fxArtworkView, FrameLayout.LayoutParams(-1, -1))
        fxArtworkView.onsetPresentation = { visualizerBridge?.onsetPresentation }
        onsetDiagnosticView = OnsetDiagnosticView(this, onsetDiagnostics) { visualizerBridge?.onsetPresentation }
        artCard.addView(onsetDiagnosticView, FrameLayout.LayoutParams(-1, -1))
        setOnsetDiagnostics(onsetSettings.getBoolean("enabled", false), persist = false)

        // The MTV-style lower third keeps the cover and metadata in one fading card.
        visualPaneMetadata = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(0x26000000.toInt())
            }
        }
        visualPaneAlbumArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Album artwork"
            visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(4).toFloat() }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                marginEnd = dp(8)
            }
        }
        visualPaneMetadata.addView(visualPaneAlbumArt)
        visualPaneTextColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        visualPaneTitleText = TextView(this).apply {
            text = ""
            textSize = 10f
            typeface = Typeface.DEFAULT
            includeFontPadding = false
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        visualPaneTextColumn.addView(visualPaneTitleText, LinearLayout.LayoutParams(-2, -2))
        visualPaneDetailsText = TextView(this).apply {
            text = ""
            textSize = 10f
            typeface = Typeface.DEFAULT
            includeFontPadding = false
            setTextColor(0xFFE0E0E0.toInt())
            maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        visualPaneTextColumn.addView(visualPaneDetailsText, LinearLayout.LayoutParams(-2, -2))
        visualPaneMetadata.addView(visualPaneTextColumn, LinearLayout.LayoutParams(-2, -2))
        visualPaneTextColumn.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val size = bottom - top
            if (size > 0) {
                val artParams = visualPaneAlbumArt.layoutParams as LinearLayout.LayoutParams
                if (artParams.width != size || artParams.height != size) {
                    artParams.width = size
                    artParams.height = size
                    visualPaneAlbumArt.layoutParams = artParams
                }
            }
        }
        artCard.addView(visualPaneMetadata, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = dp(8)
            bottomMargin = dp(8)
        })
        visualPaneMetadata.bringToFront()
        artCard.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val textMax = ((right - left) * 0.72f).toInt().coerceAtLeast(dp(80))
            visualPaneTitleText.maxWidth = textMax
            visualPaneDetailsText.maxWidth = textMax
        }

        loadingIndicator = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = View.GONE
            val lp = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
            layoutParams = lp
        }
        artCard.addView(loadingIndicator)
        castTvIndicator = ImageView(this).apply {
            setImageResource(R.drawable.ic_cast_tv)
            scaleType = ImageView.ScaleType.CENTER
            setBackgroundColor(Color.BLACK)
            contentDescription = getString(R.string.video_playing_on_tv)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            visibility = View.GONE
        }
        artCard.addView(castTvIndicator, FrameLayout.LayoutParams(-1, -1))
        fullscreenVideoButton = TextView(this).apply {
            text = "⛶  Full screen"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(0xD9000000.toInt())
                setStroke(dp(1), 0x99ffffff.toInt())
            }
            contentDescription = "Open video full screen in landscape"
            visibility = View.GONE
            setOnClickListener { toggleLandscapeVideoFullscreen() }
        }
        artCard.addView(fullscreenVideoButton, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(10)
            rightMargin = dp(10)
        })

        visualFxEditorOverlayButton = TextView(this).apply {
            text = "EDIT FX"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(0xD9000000.toInt())
                setStroke(dp(1), 0x9979DFFF.toInt())
            }
            contentDescription = "Edit visual effect chain"
            visibility = View.GONE
            setOnClickListener { showFxPipelineEditor() }
        }
        artCard.addView(visualFxEditorOverlayButton, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(10)
            rightMargin = dp(154)
        })
        visualPaneMetadata.bringToFront()

        mainColumn.addView(artCard)
        setupDockedVisualWindow()
        setupDockedEqualizerWindow()

        // Progress Bar & Timers
        progressContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }

        progressBar = SeekBar(this).apply {
            max = 1000
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = AudioPlayerService.currentService?.currentDuration ?: 0
                        val targetMs = (progress / 1000f * dur).toInt()
                        currentTimeText.text = formatTime(targetMs)
                        timerLedView.text = formatTime(targetMs)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = true
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = false
                    val dur = AudioPlayerService.currentService?.currentDuration ?: 0
                    val targetMs = (progressBar.progress / 1000f * dur).toInt()
                    if (!CastManager.isCasting &&
                        AudioPlayerService.currentService?.currentTrack?.mediaKind == PlaylistMediaKind.VIDEO
                    ) {
                        val videoDuration = visualVideoPlayback?.durationMs ?: 0L
                        visualVideoPlayback?.seekTo((progressBar.progress / 1000f * videoDuration).toLong())
                        return
                    }
                    AudioPlayerService.currentService?.seekTo(targetMs)
                }
            })
        }
        standardSeekThumb = progressBar.thumb
        progressContainer.addView(progressBar, LinearLayout.LayoutParams(-1, -2))

        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        currentTimeText = TextView(this).apply {
            text = "00:00"
            textSize = 13f
            isClickable = true
            setOnClickListener {
                showRemainingTime = !showRemainingTime
                updateTimeDisplay()
            }
        }
        timeRow.addView(currentTimeText, LinearLayout.LayoutParams(0, -2, 1f))

        totalTimeText = TextView(this).apply {
            text = "00:00"
            textSize = 13f
            gravity = Gravity.END
        }
        timeRow.addView(totalTimeText, LinearLayout.LayoutParams(0, -2, 1f))
        progressContainer.addView(timeRow)

        mainColumn.addView(progressContainer)

        // Main Controls Row (Shuffle, Prev, Play/Pause, Stop, Next, Repeat)
        controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(10))
        }

        shuffleBtn = Button(this).apply {
            text = "🔀"
            textSize = 15f
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                AudioPlayerService.currentService?.let {
                    it.toggleShuffle()
                    Toast.makeText(this@AudioPlayerActivity, if (it.isShuffleEnabled) "Shuffle: On" else "Shuffle: Off", Toast.LENGTH_SHORT).show()
                }
                updateControlsAppearance()
            }
        }
        controlsRow.addView(shuffleBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            marginEnd = dp(6)
        })

        prevBtn = Button(this).apply {
            text = "⏮"
            textSize = 20f
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                val s = AudioPlayerService.currentService
                if (s != null && s.playlist.isNotEmpty()) {
                    s.playPrevious()
                } else {
                    handleIntent(intent)
                }
            }
        }
        controlsRow.addView(prevBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        playPauseBtn = Button(this).apply {
            text = "▶"
            textSize = 22f
            setOnClickListener { toggleCurrentMediaPlayback() }
        }
        controlsRow.addView(playPauseBtn, LinearLayout.LayoutParams(dp(54), dp(54)).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        })

        stopBtn = Button(this).apply {
            text = "⏹"
            textSize = 18f
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                stopCurrentMediaPlayback()
            }
        }
        controlsRow.addView(stopBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            marginEnd = dp(6)
        })

        nextBtn = Button(this).apply {
            text = "⏭"
            textSize = 20f
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                val s = AudioPlayerService.currentService
                if (s != null && s.playlist.isNotEmpty()) {
                    s.playNext()
                } else {
                    handleIntent(intent)
                }
            }
        }
        controlsRow.addView(nextBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        repeatBtn = Button(this).apply {
            text = "🔁"
            textSize = 15f
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                AudioPlayerService.currentService?.let {
                    it.cycleRepeatMode()
                    val label = when (it.repeatMode) {
                        RepeatMode.NONE -> "Repeat: Off"
                        RepeatMode.ALL -> "Repeat: All"
                        RepeatMode.ONE -> "Repeat: One track"
                    }
                    Toast.makeText(this@AudioPlayerActivity, label, Toast.LENGTH_SHORT).show()
                }
                updateControlsAppearance()
            }
        }
        controlsRow.addView(repeatBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            marginStart = dp(6)
        })

        mainColumn.addView(controlsRow)

        // Secondary Controls (Speed, Audio Routing)
        secondaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(12))
        }

        speedBtn = Button(this).apply {
            formatCompactButton(this, "1.0x", textSizeSp = 12f, padH = 12, padV = 4)
            setOnClickListener { showSpeedPicker() }
        }
        secondaryRow.addView(speedBtn, LinearLayout.LayoutParams(-2, dp(36)))

        mainColumn.addView(secondaryRow)

        // Volume Bar
        volumeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }

        val volIconLow = TextView(this).apply {
            text = "🔈"
            textSize = 13f
        }
        volumeRow.addView(volIconLow)

        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

        volumeBar = SeekBar(this).apply {
            max = maxVol
            progress = curVol
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        volumeRow.addView(volumeBar, LinearLayout.LayoutParams(0, -2, 1f))

        val volIconHigh = TextView(this).apply {
            text = "🔊"
            textSize = 13f
        }
        volumeRow.addView(volIconHigh)

        nonSkinColumn.addView(volumeRow, LinearLayout.LayoutParams(-1, -2))

        nonSkinScroll.addView(nonSkinColumn)
        rootLayout.addView(nonSkinScroll)
        wmpPlayerLayout = WmpPlayerLayout(this, WmpPlayerLayout.Content(
            consoleCard, artCard, progressContainer, controlsRow, secondaryRow, volumeRow,
            trackTitleText, trackArtistText, albumArtView, visualizerView, progressBar, volumeBar,
            shuffleBtn, prevBtn, playPauseBtn, stopBtn, nextBtn, repeatBtn))
        rootLayout.addView(wmpPlayerLayout)
        setContentView(rootLayout)
        configureSkinLayout()
        installTitleMenuHitTarget()

        // One capture bridge serves the InfiniFX chain and optional classic skins.
        visualizerBridge = RealAudioVisualizerBridge(onsetDiagnostics) {
            if (CastManager.isCastingVideo) return@RealAudioVisualizerBridge
            val playing = if (CastManager.isCasting) CastManager.isRemotePlaying
                else AudioPlayerService.currentService?.isPlaying == true
            visualizerBridge?.getSpectrum(visualizerBands, isPlaying = playing)
            if (::visualizerView.isInitialized) visualizerView.updateData(visualizerBands)
            if (::fxArtworkView.isInitialized) {
                if (playing) {
                    val vu = FloatArray(4)
                    visualizerBridge?.getVuLevels(vu, isPlaying = true)
                    val playbackPositionMs = if (CastManager.isCasting) CastManager.displayPositionMs
                        else AudioPlayerService.currentService?.currentPosition?.toLong() ?: 0L
                    visualizerBridge?.getWaveform(visualizerWaveform, isPlaying = true)
                    fxArtworkView.setAudioMetadata(
                        FxAudioMetadataAdapter.snapshot(
                            visualizerBands.copyOf(), vu, System.nanoTime().coerceAtLeast(0L),
                            bpm = visualizerBridge?.getTempoBpm(),
                            waveform = visualizerWaveform,
                            audioGain = fxPipeline.audioGain(),
                            autoGain = fxPipeline.autoGain(),
                            playbackPositionMs = playbackPositionMs,
                        )
                    )
                } else {
                    fxArtworkView.setAudioMetadata(null)
                }
            }
            if (::winampMainWindowView.isInitialized) winampMainWindowView.invalidate()
        }
        if (::winampMainWindowView.isInitialized) winampMainWindowView.visualizerBridge = visualizerBridge
    }

    private fun setupWinampMainWindow() {
        winampMainWindowView.visualizerBridge = visualizerBridge

        winampMainWindowView.callback = object : WinampMainWindowView.Callback {
            override fun onPlay() {
                playCurrentMediaPlayback()
            }
            override fun onPause() {
                toggleCurrentMediaPlayback()
            }
            override fun onStop() {
                stopCurrentMediaPlayback()
            }
            override fun onPrev() {
                val s = AudioPlayerService.currentService
                if (s != null && s.playlist.isNotEmpty()) {
                    s.playPrevious()
                } else {
                    handleIntent(intent)
                }
            }
            override fun onNext() {
                val s = AudioPlayerService.currentService
                if (s != null && s.playlist.isNotEmpty()) {
                    s.playNext()
                } else {
                    handleIntent(intent)
                }
            }
            override fun onEject() {
                openExternally()
            }
            override fun onSeek(positionMs: Int) {
                AudioPlayerService.currentService?.seekTo(positionMs)
            }
            override fun onVolumeChanged(volume: Float) {
                AudioPlayerService.currentService?.volume = volume
            }
            override fun onBalanceChanged(balance: Float) {
                AudioPlayerService.currentService?.balance = balance
            }
            override fun onToggleShuffle() {
                AudioPlayerService.currentService?.let {
                    it.toggleShuffle()
                    winampMainWindowView.isShuffle = it.isShuffleEnabled
                    Toast.makeText(this@AudioPlayerActivity, if (it.isShuffleEnabled) "Shuffle: On" else "Shuffle: Off", Toast.LENGTH_SHORT).show()
                }
                updateControlsAppearance()
            }
            override fun onToggleRepeat() {
                AudioPlayerService.currentService?.let {
                    it.cycleRepeatMode()
                    winampMainWindowView.isRepeat = (it.repeatMode != RepeatMode.NONE)
                    val label = when (it.repeatMode) {
                        RepeatMode.NONE -> "Repeat: Off"
                        RepeatMode.ALL -> "Repeat: All"
                        RepeatMode.ONE -> "Repeat: One track"
                    }
                    Toast.makeText(this@AudioPlayerActivity, label, Toast.LENGTH_SHORT).show()
                }
                updateControlsAppearance()
            }
            override fun onToggleDockedSubwindow() {
                dockedSubWindow.visibility = if (dockedSubWindow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            override fun onClose() {
                finish()
            }
            override fun onMenuRequested() {
                showPlayerMenu()
            }
            override fun onVisualizerRequested() {
                updateVisualizerCapture(AudioPlayerService.currentService?.audioSessionId ?: 0, explicitRequest = true)
            }
            override fun onEqualizerRequested() {
                showEqualizerDialog()
            }
        }
    }

    private fun setupDockedSubWindow() {
        // 1. Authentic Playlist Window Titlebar (275x20 scaled to full width)
        dockedTitleBarView = WinampPlaylistTitleView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            onMenuRequested = { showPlayerMenu() }
            onShadeToggle = {
                val isHidden = dockedBodyRow.visibility == View.GONE
                dockedBodyRow.visibility = if (isHidden) View.VISIBLE else View.GONE
                dockedBottomBarView.visibility = if (isHidden) View.VISIBLE else View.GONE
            }
        }
        dockedSubWindow.addView(dockedTitleBarView)

        // 2. Generic Title Strip (for non-skin fallback)
        dockedSubTitleStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        dockedPlaylistHeader = TextView(this).apply {
            text = "PLAYLIST & DETAILS"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.GREEN)
        }
        dockedSubTitleStrip.addView(dockedPlaylistHeader, LinearLayout.LayoutParams(0, -2, 1f))

        val shadeBtn = TextView(this).apply {
            text = "▲"
            textSize = 11f
            setPadding(dp(6), 0, dp(6), 0)
            setTextColor(Color.WHITE)
            setOnClickListener {
                val isHidden = dockedBodyRow.visibility == View.GONE
                dockedBodyRow.visibility = if (isHidden) View.VISIBLE else View.GONE
                dockedBottomBarView.visibility = if (isHidden) View.VISIBLE else View.GONE
                text = if (isHidden) "▲" else "▼"
            }
        }
        dockedSubTitleStrip.addView(shadeBtn)
        dockedSubWindow.addView(dockedSubTitleStrip)

        // 3. Middle Body Row (Left Border + Center Column + Right Border)
        dockedBodyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }

        dockedLeftBorder = WinampPlaylistBorderView(this, isLeft = true).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -1)
        }
        dockedBodyRow.addView(dockedLeftBorder)

        dockedCenterCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
        }

        // Static Current Playing Blurb (Album Art & Metadata)
        dockedMetaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(4))
        }

        dockedAlbumArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54)).apply {
                marginEnd = dp(8)
            }
        }
        dockedMetaRow.addView(dockedAlbumArt)

        val metaCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dockedTrackTitle = TextView(this).apply {
            text = "Track Title"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            isSelected = true
        }
        metaCol.addView(dockedTrackTitle)

        dockedTrackArtist = TextView(this).apply {
            text = "Artist / Album"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        metaCol.addView(dockedTrackArtist)

        dockedTrackDetails = TextView(this).apply {
            text = "44.1 kHz • Stereo • VFS"
            textSize = 9f
            typeface = Typeface.MONOSPACE
            setOnClickListener { showDiagnosticsDialog() }
        }
        metaCol.addView(dockedTrackDetails)
        dockedMetaRow.addView(metaCol, LinearLayout.LayoutParams(0, -2, 1f))
        dockedCenterCol.addView(dockedMetaRow)

        // Secondary controls share the available row width and can grow as actions are added.
        dockedToolScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(6), 0, dp(6), dp(4))
        }

        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        dockedToolScroll.addView(toolRow, FrameLayout.LayoutParams(-1, -2))

        dockedDiagnosticsBtn = Button(this).apply {
            formatCompactButton(this, "🔍 Technical", textSizeSp = 11f, padH = 8, padV = 3)
            setOnClickListener { showDiagnosticsDialog() }
        }
        toolRow.addView(dockedDiagnosticsBtn, LinearLayout.LayoutParams(0, dp(36), 1f).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        })

        val equalizerButton = Button(this).apply {
            formatCompactButton(this, "🎚 Equalizer", textSizeSp = 11f, padH = 8, padV = 3)
            setOnClickListener { showEqualizerDialog() }
        }
        toolRow.addView(equalizerButton, LinearLayout.LayoutParams(0, dp(36), 1f).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        })

        dockedCastBtn = Button(this).apply {
            formatCompactButton(this, "📡 Cast", textSizeSp = 11f, padH = 8, padV = 3)
            setOnClickListener { showCastDialog() }
        }
        toolRow.addView(dockedCastBtn, LinearLayout.LayoutParams(0, dp(36), 1f).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        })
        dockedClearBtn = Button(this).apply {
            formatCompactButton(this, "Clear", textSizeSp = 11f, padH = 6, padV = 3)
            contentDescription = "Clear playlist"
            setOnClickListener { confirmClearPlaylist("playlist-toolbar") }
        }
        toolRow.addView(dockedClearBtn, LinearLayout.LayoutParams(0, dp(36), 1f).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        })
        dockedCenterCol.addView(dockedToolScroll)

        // The ScrollView belongs strictly to JUST the playlist items
        dockedPlaylistScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnScrollChangeListener { _, _, _, _, _ ->
                loadVisibleDirectoryImages()
                if (::dockedRightBorder.isInitialized) dockedRightBorder.invalidate()
            }
        }

        dockedPlaylistItems = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        dockedPlaylistScroll.addView(dockedPlaylistItems)
        val playlistViewport = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        playlistViewport.addView(dockedPlaylistScroll)
        dockedPlaylistLoadingOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            setBackgroundColor(0xB0000000.toInt())
            contentDescription = "Loading tracks into playlist"
        }
        val loadingContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(0xFF252525.toInt())
            }
            addView(ProgressBar(this@AudioPlayerActivity).apply { isIndeterminate = true },
                LinearLayout.LayoutParams(dp(40), dp(40)).apply { gravity = Gravity.CENTER })
            dockedPlaylistLoadingMessage = TextView(this@AudioPlayerActivity).apply {
                text = "Scanning audio files…"
                textSize = 13f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            }
            addView(dockedPlaylistLoadingMessage, LinearLayout.LayoutParams(-2, -2))
        }
        dockedPlaylistLoadingOverlay.addView(loadingContent, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        playlistViewport.addView(dockedPlaylistLoadingOverlay, FrameLayout.LayoutParams(-1, -1))
        dockedCenterCol.addView(playlistViewport)

        // Static Playlist Total Blurb & Footer
        dockedPlaylistFooter = TextView(this).apply {
            text = "0 tracks • Total: 00:00"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        dockedCenterCol.addView(dockedPlaylistFooter)

        dockedBodyRow.addView(dockedCenterCol)

        dockedRightBorder = WinampPlaylistBorderView(
            this, isLeft = false, playlistScrollView = dockedPlaylistScroll).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -1)
        }
        dockedBodyRow.addView(dockedRightBorder)

        dockedSubWindow.addView(dockedBodyRow)

        // 4. Authentic Playlist Window Bottom Bar (275x38 scaled to full width)
        dockedBottomBarView = WinampPlaylistBottomView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            onAddToPlaylist = { showAddTracksDialog() }
            onRemoveFromPlaylist = { showPlaylistRemoveActions() }
            onSelectPlaylistItem = { showPlaylistSelectionActions() }
            onListOptions = { showPlaylistOptionsDialog() }
            onSavePlaylist = { savePlaylistExternally() }
        }
        dockedSubWindow.addView(dockedBottomBarView)
    }

    /** VIDEO title plus GEN edges surround the unchanged 16:9 media stage. */
    private fun setupDockedVisualWindow() {
        dockedVisualWindow = WinampVisualFrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        dockedVisualBody = dockedVisualWindow.body
    }

    private fun setupDockedEqualizerWindow() {
        dockedEqualizerView = WinampEqualizerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            visibility = View.GONE
            render(emptyEqualizerSnapshot())
            onEnabledChanged = { enabled ->
                AudioPlayerService.currentService?.let { service ->
                    service.setEqualizerEnabled(enabled)
                    service.equalizerSnapshot()?.let(::render)
                }
            }
            onBandChanged = { index, level ->
                AudioPlayerService.currentService?.setEqualizerBandLevel(index, level)
            }
            onPresetsRequested = { showEqualizerPresetMenu() }
            onCloseRequested = { setWinampEqualizerWindowOpen(false) }
        }
    }

    private fun attachArtCardToVisualWindow(attached: Boolean) {
        if (!::artCard.isInitialized || !::dockedVisualBody.isInitialized || !::nonSkinColumn.isInitialized) return
        val wantedParent: android.view.ViewGroup = if (attached) dockedVisualBody else nonSkinColumn
        if (artCard.parent === wantedParent) return
        (artCard.parent as? android.view.ViewGroup)?.removeView(artCard)
        if (attached) {
            dockedVisualBody.addView(artCard, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        } else {
            val beforeControls = nonSkinColumn.indexOfChild(progressContainer).takeIf { it >= 0 }
                ?: nonSkinColumn.childCount
            nonSkinColumn.addView(artCard, beforeControls, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            })
        }
    }

    private fun setupDetailsWindow() {
        skinLeftColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        skinRightColumn = FrameLayout(this)
        skinSpareColumn = FrameLayout(this)
        detailsWindow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        detailsTitle = WinampPlaylistTitleView(this).apply {
            onMenuRequested = { showPlayerMenu() }
            onShadeToggle = {
                val show = detailsBody.visibility != View.VISIBLE
                detailsBody.visibility = if (show) View.VISIBLE else View.GONE
                detailsBottom.visibility = if (show) View.VISIBLE else View.GONE
            }
        }
        detailsWindow.addView(detailsTitle, LinearLayout.LayoutParams(-1, -2))
        detailsBody = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        detailsBody.addView(WinampPlaylistBorderView(this, isLeft = true), LinearLayout.LayoutParams(-2, -1))
        detailsContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        detailsHeader = TextView(this).apply {
            text = "NOW PLAYING"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setPadding(dp(6), dp(6), dp(6), 0)
        }
        detailsContent.addView(detailsHeader)
        val detailsScroll = ScrollView(this).apply { isFillViewport = false; addView(detailsContent) }
        detailsBody.addView(detailsScroll, LinearLayout.LayoutParams(0, -1, 1f))
        detailsBody.addView(WinampPlaylistBorderView(this, isLeft = false), LinearLayout.LayoutParams(-2, -1))
        detailsWindow.addView(detailsBody, LinearLayout.LayoutParams(-1, 0, 1f))
        detailsBottom = WinampPlaylistBottomView(this).apply {
            onAddToPlaylist = { showAddTracksDialog() }
            onRemoveFromPlaylist = { showPlaylistRemoveActions() }
            onSelectPlaylistItem = { showPlaylistSelectionActions() }
            onListOptions = { showPlaylistOptionsDialog() }
            onSavePlaylist = { savePlaylistExternally() }
        }
        detailsWindow.addView(detailsBottom, LinearLayout.LayoutParams(-1, -2))
    }

    private fun configureSkinLayout() {
        if (!::detailsWindow.isInitialized) return
        val config = resources.configuration
        val landscape = config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val columns = audioPlayerColumnCount(config.smallestScreenWidthDp, landscape)
        (dockedMetaRow.parent as? android.view.ViewGroup)?.removeView(dockedMetaRow)
        (dockedToolScroll.parent as? android.view.ViewGroup)?.removeView(dockedToolScroll)
        skinContainer.removeAllViews()
        skinLeftColumn.removeAllViews()
        skinRightColumn.removeAllViews()
        skinSpareColumn.removeAllViews()
        if (!::skinDockedStack.isInitialized) skinDockedStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        skinDockedStack.removeAllViews()
        (dockedSubWindow.parent as? android.view.ViewGroup)?.removeView(dockedSubWindow)
        (dockedVisualWindow.parent as? android.view.ViewGroup)?.removeView(dockedVisualWindow)
        (dockedEqualizerView.parent as? android.view.ViewGroup)?.removeView(dockedEqualizerView)
        dockedEqualizerView.visibility = if (winampEqualizerWindowOpen) View.VISIBLE else View.GONE
        dockedTrackArtist.maxLines = if (columns > 1) 2 else 1
        if (columns > 1) {
            skinContainer.orientation = LinearLayout.HORIZONTAL
            skinLeftColumn.addView(winampMainWindowView, LinearLayout.LayoutParams(-1, -2))
            if (landscape) {
                skinLeftColumn.addView(dockedVisualWindow, LinearLayout.LayoutParams(-1, -2))
                skinLeftColumn.addView(dockedEqualizerView, LinearLayout.LayoutParams(-1, -2))
                dockedCenterCol.addView(dockedMetaRow, 0)
                dockedCenterCol.addView(dockedToolScroll, 1)
                skinRightColumn.addView(dockedSubWindow, FrameLayout.LayoutParams(-1, -1))
                skinContainer.addView(skinLeftColumn, LinearLayout.LayoutParams(0, -1, 1f))
                skinContainer.addView(skinRightColumn, LinearLayout.LayoutParams(0, -1, 1f))
            } else {
                detailsContent.addView(dockedMetaRow)
                detailsContent.addView(dockedToolScroll)
                skinLeftColumn.addView(dockedEqualizerView, LinearLayout.LayoutParams(-1, -2))
                skinLeftColumn.addView(detailsWindow, LinearLayout.LayoutParams(-1, 0, 1f))
                skinContainer.addView(skinLeftColumn, LinearLayout.LayoutParams(0, -1, 1f))
                skinRightColumn.addView(dockedSubWindow, FrameLayout.LayoutParams(-1, -1))
                skinContainer.addView(skinRightColumn, LinearLayout.LayoutParams(0, -1, 1f))
            }
        } else {
            skinContainer.orientation = LinearLayout.VERTICAL
            dockedCenterCol.addView(dockedToolScroll, 0)
            skinContainer.addView(winampMainWindowView, LinearLayout.LayoutParams(-1, -2))
            skinDockedStack.addView(dockedVisualWindow, LinearLayout.LayoutParams(-1, -2))
            skinDockedStack.addView(dockedEqualizerView, LinearLayout.LayoutParams(-1, -2))
            skinDockedStack.addView(dockedSubWindow, LinearLayout.LayoutParams(-1, 0, 1f))
            skinContainer.addView(skinDockedStack, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun updateDockedPlaylist(forceRebuild: Boolean = false) {
        if (!::dockedPlaylistItems.isInitialized) return
        val service = AudioPlayerService.currentService ?: return
        val loadId = activePlaylistUiLoad
        val rowBuildStartedAt = android.os.SystemClock.elapsedRealtime()
        val theme = ThemeManager.getAudioPlayerTheme(this)
        val list = synchronized(service.playlist) { ArrayList(service.playlist) }
        val displayRows = playlistDisplayRows(list)
        if (loadId != 0L) {
            setPlaylistUiLoadStage(loadId, "Building playlist rows (${list.size} tracks)…", "phase=build-rows rows=${displayRows.size}")
        }
        val curIdx = service.currentIndex
        if (selectedPlaylistIndex !in list.indices) selectedPlaylistIndex = curIdx.takeIf { it in list.indices } ?: -1
        selectedPlaylistIndices.removeAll { it !in list.indices }
        val currentTrack = list.getOrNull(curIdx)
        val currentTrackKey = currentTrack?.let {
            "$curIdx:${it.uri}:${it.startByte}:${it.lengthBytes}"
        }
        if (currentTrackKey == null) lastAutoScrolledDockedTrack = null

        var totalMs = 0L
        for (track in list) {
            if (track.durationMs > 0L) totalMs += track.durationMs
        }

        val sameRowShape = dockedPlaylistItems.childCount == displayRows.size && displayRows.indices.all { rowIndex ->
            val tag = dockedPlaylistItems.getChildAt(rowIndex)?.tag
            when (val displayRow = displayRows[rowIndex]) {
                is PlaylistDisplayRow.DirectoryImage -> tag == "directory-image"
                is PlaylistDisplayRow.Track -> tag == displayRow.index
            }
        }
        if (!forceRebuild && sameRowShape) {
            for ((rowIndex, displayRow) in displayRows.withIndex()) {
                val row = dockedPlaylistItems.getChildAt(rowIndex) as? LinearLayout ?: continue
                when (displayRow) {
                    is PlaylistDisplayRow.DirectoryImage -> {
                        row.setBackgroundColor(theme.alternateBackground)
                        val image = row.getChildAt(0) as? ImageView
                        if (image != null) bindDirectoryImage(image, displayRow.track, dp(40))
                        (row.getChildAt(1) as? TextView)?.text = directoryDisplayName(displayRow.track)
                    }
                    is PlaylistDisplayRow.Track -> {
                        val index = displayRow.index
                        val track = displayRow.track
                        val isCurrent = (index == curIdx)
                        val isSelected = index in selectedPlaylistIndices
                        row.setBackgroundColor(if (isCurrent || isSelected) theme.selectionBackground else Color.TRANSPARENT)
                        (row.getChildAt(0) as? TextView)?.apply {
                            text = (if (isSelected) "✓ " else "  ") + String.format("%2d. ", index + 1)
                            setTextColor(if (isCurrent || isSelected) theme.selectionText else theme.textSecondary)
                        }
                        val displayTitle = if (!track.artist.isNullOrBlank() && track.artist != "Unknown Artist") {
                            "${track.artist} - ${track.title}"
                        } else track.title
                        val mediaPrefix = when (track.mediaKind) {
                            PlaylistMediaKind.ANSI -> "[ANSI] "
                            PlaylistMediaKind.IMAGE -> "[IMAGE] "
                            PlaylistMediaKind.VIDEO -> "[VIDEO] "
                            PlaylistMediaKind.AUDIO -> ""
                        }
                        (row.getChildAt(1) as? TextView)?.apply {
                            text = (if (isCurrent) "▶ " else "") + mediaPrefix + displayTitle
                            setTextColor(if (isCurrent || isSelected) theme.selectionText else theme.textPrimary)
                        }
                        (row.getChildAt(2) as? TextView)?.apply {
                            text = if (track.durationMs > 0) formatTime(track.durationMs.toInt()) else "--"
                            setTextColor(if (isCurrent || isSelected) theme.selectionText else theme.textSecondary)
                        }
                    }
                }
            }
        } else {
            dockedPlaylistItems.removeAllViews()
            for (displayRow in displayRows) {
                when (displayRow) {
                    is PlaylistDisplayRow.DirectoryImage -> {
                        val track = displayRow.track
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(8), dp(4), dp(8), dp(4))
                            contentDescription = "Directory image for ${directoryDisplayName(track)}. Tap to show it above."
                            tag = "directory-image"
                            isClickable = true
                            isFocusable = true
                            setBackgroundColor(theme.alternateBackground)
                            setOnClickListener { showDirectoryImage(track) }
                        }
                        val image = ImageView(this).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        }
                        bindDirectoryImage(image, track, dp(40))
                        row.addView(image, LinearLayout.LayoutParams(dp(40), dp(40)))
                        row.addView(TextView(this).apply {
                            text = directoryDisplayName(track)
                            textSize = 12f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(theme.textPrimary)
                            setPadding(dp(10), 0, 0, 0)
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        dockedPlaylistItems.addView(row)
                    }
                    is PlaylistDisplayRow.Track -> {
                        val index = displayRow.index
                        val track = displayRow.track
                        val isCurrent = index == curIdx
                        val isSelected = index in selectedPlaylistIndices
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(8), dp(4), dp(8), dp(4))
                            contentDescription = "${track.mediaKind.name.lowercase()} ${track.title}" +
                                (if (isSelected) ". Selected" else "") +
                                ". Hold and move to reorder; hold and release for track options."
                            tag = index
                            isClickable = true
                            isFocusable = true
                            setBackgroundColor(if (isSelected || isCurrent) theme.selectionBackground else Color.TRANSPARENT)
                            setOnClickListener {
                                selectedPlaylistIndex = index
                                if (!hasExplicitPlaylistSelection) {
                                    selectedPlaylistIndices.clear()
                                    selectedPlaylistIndices.add(index)
                                }
                                service.jumpTo(index)
                                updateDockedPlaylist()
                            }
                            setOnDragListener { _, event ->
                                val isCurrentRow = index == (AudioPlayerService.currentService?.currentIndex ?: -1)
                                val restingColor = if (isCurrentRow) theme.selectionBackground else Color.TRANSPARENT
                                when (event.action) {
                                    DragEvent.ACTION_DRAG_STARTED -> event.localState is Int
                                    DragEvent.ACTION_DRAG_ENTERED -> { setBackgroundColor(theme.selectionBackground); true }
                                    DragEvent.ACTION_DRAG_LOCATION -> true
                                    DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                                        setBackgroundColor(restingColor); true
                                    }
                                    DragEvent.ACTION_DROP -> {
                                        setBackgroundColor(restingColor)
                                        val from = event.localState as? Int
                                        if (from != null) reorderPlaylistItem(from, index)
                                        true
                                    }
                                    else -> false
                                }
                            }
                        }
                        installPlaylistGesture(row, index)
                        row.addView(TextView(this).apply {
                            text = (if (isSelected) "✓ " else "  ") + String.format("%2d. ", index + 1)
                            textSize = 11f
                            typeface = Typeface.MONOSPACE
                            setTextColor(if (isSelected || isCurrent) theme.selectionText else theme.textSecondary)
                        }, LinearLayout.LayoutParams(-2, -2))
                        val displayTitle = if (!track.artist.isNullOrBlank() && track.artist != "Unknown Artist") {
                            "${track.artist} - ${track.title}"
                        } else track.title
                        val mediaPrefix = when (track.mediaKind) {
                            PlaylistMediaKind.ANSI -> "[ANSI] "
                            PlaylistMediaKind.IMAGE -> "[IMAGE] "
                            PlaylistMediaKind.VIDEO -> "[VIDEO] "
                            PlaylistMediaKind.AUDIO -> ""
                        }
                        row.addView(TextView(this).apply {
                            text = (if (isCurrent) "▶ " else "") + mediaPrefix + displayTitle
                            textSize = 11f
                            typeface = Typeface.MONOSPACE
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setTextColor(if (isSelected || isCurrent) theme.selectionText else theme.textPrimary)
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        row.addView(TextView(this).apply {
                            text = if (track.durationMs > 0) formatTime(track.durationMs.toInt()) else "--"
                            textSize = 10f
                            typeface = Typeface.MONOSPACE
                            gravity = Gravity.END
                            setTextColor(if (isSelected || isCurrent) theme.selectionText else theme.textSecondary)
                        }, LinearLayout.LayoutParams(-2, -2))
                        dockedPlaylistItems.addView(row)
                    }
                }
            }
        }

        dockedPlaylistHeader.text = "PLAYLIST (${list.size} ITEMS)"
        dockedPlaylistFooter.text = "${list.size} items • Total: ${formatTime(totalMs)}"

        // Add the folder rows immediately; resolve only cover URIs that are on screen.
        // This keeps a large recursive selection from serially opening every album
        // image before the playlist is usable.
        dockedPlaylistScroll.post {
            dockedRightBorder.invalidate()
            loadVisibleDirectoryImages()
        }

        if (::dockedBottomBarView.isInitialized) {
            dockedBottomBarView.totalDurationMs = totalMs
            val curTrackMs = if (curIdx in list.indices && list[curIdx].durationMs > 0L) list[curIdx].durationMs else 0L
            dockedBottomBarView.currentTrackDurationMs = curTrackMs
            dockedBottomBarView.invalidate()
        }

        if (currentTrackKey != null && currentTrackKey != lastAutoScrolledDockedTrack) {
            lastAutoScrolledDockedTrack = currentTrackKey
            dockedPlaylistScroll.post {
                val currentService = AudioPlayerService.currentService ?: return@post
                if (currentService.currentIndex != curIdx) return@post
                val activeTrack = synchronized(currentService.playlist) {
                    currentService.playlist.getOrNull(curIdx)
                } ?: return@post
                if ("$curIdx:${activeTrack.uri}:${activeTrack.startByte}:${activeTrack.lengthBytes}" != currentTrackKey) return@post
                val rowIndex = displayRows.indexOfFirst { it is PlaylistDisplayRow.Track && it.index == curIdx }
                if (rowIndex < 0) return@post
                val row = dockedPlaylistItems.getChildAt(rowIndex) ?: return@post
                val visibleTop = dockedPlaylistScroll.scrollY + dockedPlaylistScroll.paddingTop
                val visibleBottom = dockedPlaylistScroll.scrollY + dockedPlaylistScroll.height - dockedPlaylistScroll.paddingBottom
                val targetY = when {
                    row.top < visibleTop -> row.top - dockedPlaylistScroll.paddingTop
                    row.bottom > visibleBottom -> row.bottom - dockedPlaylistScroll.height + dockedPlaylistScroll.paddingBottom
                    else -> return@post
                }.coerceAtLeast(0)
                dockedPlaylistScroll.smoothScrollTo(0, targetY)
            }
        }

        if (loadId != 0L && loadId == activePlaylistUiLoad) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - rowBuildStartedAt
            com.infinifolder.storage.DiagnosticLog.record(
                "audio.playlist.rows.built",
                "generation=$loadId tracks=${list.size} rows=${displayRows.size} elapsedMs=$elapsed children=${dockedPlaylistItems.childCount}")
            if (playlistUiExpectedTracks >= 0 && list.size >= playlistUiExpectedTracks &&
                dockedPlaylistItems.childCount >= playlistUiExpectedRows) {
                setPlaylistUiLoadStage(loadId, "Waiting for playlist display…", "phase=layout-wait rows=${dockedPlaylistItems.childCount}")
                waitForPlaylistRowsToRender(loadId)
            } else {
                setPlaylistUiLoadStage(loadId, "Playlist rows ${dockedPlaylistItems.childCount} of $playlistUiExpectedRows…", "phase=rows-incomplete")
            }
        }
    }

    /** Keep the loading veil until the expected rows have passed through Android layout. */
    private fun waitForPlaylistRowsToRender(loadId: Long) {
        if (loadId == 0L || loadId != activePlaylistUiLoad || playlistUiLayoutWaiter == loadId ||
            playlistUiExpectedRows < 0) return
        playlistUiLayoutWaiter = loadId
        val observer = dockedPlaylistItems.viewTreeObserver
        if (!observer.isAlive) {
            playlistUiLayoutWaiter = 0L
            dockedPlaylistItems.postDelayed({ waitForPlaylistRowsToRender(loadId) }, 32L)
            return
        }
        val listener = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!observer.isAlive) return true
                if (loadId != activePlaylistUiLoad) {
                    observer.removeOnPreDrawListener(this)
                    if (playlistUiLayoutWaiter == loadId) playlistUiLayoutWaiter = 0L
                    return true
                }
                val lastRow = dockedPlaylistItems.getChildAt(dockedPlaylistItems.childCount - 1)
                val rowsReady = dockedPlaylistItems.isLaidOut && dockedPlaylistItems.height > 0 &&
                    dockedPlaylistItems.childCount >= playlistUiExpectedRows && lastRow?.isLaidOut == true
                if (rowsReady) {
                    observer.removeOnPreDrawListener(this)
                    playlistUiLayoutWaiter = 0L
                    completePlaylistUiLoad(loadId, "ready")
                }
                return true
            }
        }
        observer.addOnPreDrawListener(listener)
        dockedPlaylistItems.requestLayout()
        dockedPlaylistItems.invalidate()
    }

    private fun playlistDisplayRows(tracks: List<AudioTrack>): List<PlaylistDisplayRow> {
        val rows = ArrayList<PlaylistDisplayRow>(tracks.size + 8)
        var previousDirectory: String? = null
        tracks.forEachIndexed { index, track ->
            val identity = track.directoryUri?.toString()
                ?: track.directoryName?.takeIf(String::isNotBlank)?.let { "$it:${track.directoryCoverUri}" }
            val isQueuedDirectoryCover = track.mediaKind == PlaylistMediaKind.IMAGE &&
                track.directoryCoverReference != null &&
                track.authoritativeUri.toString() == track.directoryCoverReference
            if (identity != null && identity != previousDirectory && !isQueuedDirectoryCover) {
                rows += PlaylistDisplayRow.DirectoryImage(track)
            }
            rows += PlaylistDisplayRow.Track(index, track)
            previousDirectory = identity
        }
        return rows
    }

    private fun directoryDisplayName(track: AudioTrack): String =
        track.album?.takeIf(String::isNotBlank)
            ?: track.directoryName?.takeIf(String::isNotBlank)
            ?: track.filePath?.substringBeforeLast('/', "")?.takeIf(String::isNotBlank)
            ?: "Media directory"

    private fun directoryEntryBitmap(track: AudioTrack, sizePx: Int): Bitmap? =
        track.directoryArtwork ?: iconThemeManager.resolveFolderIcon(track.directoryName.orEmpty(), sizePx)
            ?: iconThemeManager.resolveLogicalIcon("folder", sizePx)
            ?: com.infinifolder.FileTypeIcons.folder(sizePx)

    /** Show a folder icon immediately; image bytes are read only for visible rows. */
    private fun bindDirectoryImage(image: ImageView, track: AudioTrack, sizePx: Int, forceLoad: Boolean = false) {
        val coverUri = track.directoryCoverUri
        val key = coverUri?.toString()
        image.tag = DirectoryImageTag(track, key)
        val cachedCover = key?.let(directoryCoverCache::get)
        image.setImageBitmap(track.directoryArtwork ?: cachedCover ?: directoryEntryBitmap(track, sizePx))
        if (coverUri == null || track.directoryArtwork != null || cachedCover != null) return
        val cacheKey = key ?: return
        if (cacheKey in failedDirectoryCovers) return
        if (!forceLoad) return
        if (!pendingDirectoryCovers.add(cacheKey)) return

        runCatching {
            directoryCoverExecutor.execute {
                val bitmap = decodeDirectoryCover(coverUri)
                pendingDirectoryCovers.remove(cacheKey)
                if (bitmap != null) directoryCoverCache.put(cacheKey, bitmap)
                else failedDirectoryCovers.add(cacheKey)
                runOnUiThread {
                    val tag = image.tag as? DirectoryImageTag
                    if (bitmap != null && tag?.coverKey == cacheKey && !isFinishing && !isDestroyed) {
                        image.setImageBitmap(bitmap)
                    }
                    // A row may have been rebuilt while the one-per-directory decode
                    // was running. Refresh its current ImageView from the new cache.
                    if (!isFinishing && !isDestroyed) updateDockedPlaylist()
                }
            }
        }.onFailure { pendingDirectoryCovers.remove(cacheKey) }
    }

    private fun loadVisibleDirectoryImages() {
        if (!::dockedPlaylistItems.isInitialized || !::dockedPlaylistScroll.isInitialized) return
        val service = AudioPlayerService.currentService
        val tracks = service?.let { player -> synchronized(player.playlist) { player.playlist.toList() } }.orEmpty()
        val visibleTracks = LinkedHashMap<String, AudioTrack>()
        fun remember(track: AudioTrack) {
            visibleTracks["${track.uri}:${track.startByte}:${track.lengthBytes}"] = track
        }
        val visibleRect = Rect()
        val top = dockedPlaylistScroll.scrollY
        val bottom = top + dockedPlaylistScroll.height
        var low = 0
        var high = dockedPlaylistItems.childCount
        while (low < high) {
            val mid = (low + high) ushr 1
            val row = dockedPlaylistItems.getChildAt(mid)
            if (row.bottom <= top) low = mid + 1 else high = mid
        }
        for (index in low until dockedPlaylistItems.childCount) {
            val row = dockedPlaylistItems.getChildAt(index) as? LinearLayout ?: continue
            if (row.top >= bottom) break
            if (!row.isShown || !row.getGlobalVisibleRect(visibleRect)) continue
            when (val rowTag = row.tag) {
                "directory-image" -> {
                    val image = row.getChildAt(0) as? ImageView ?: continue
                    val tag = image.tag as? DirectoryImageTag ?: continue
                    remember(tag.track)
                    bindDirectoryImage(image, tag.track, dp(40), forceLoad = true)
                }
                is Int -> tracks.getOrNull(rowTag)?.let(::remember)
            }
        }
        service?.prioritizeMetadataTracks(visibleTracks.values.toList())
    }

    private fun decodeDirectoryCover(uri: Uri): Bitmap? {
        fun open() = MediaSourceAdapter.openStream(applicationContext, uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { open().use { BitmapFactory.decodeStream(it, null, bounds) } }.getOrNull()
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = runCatching { open().use { BitmapFactory.decodeStream(it, null, options) } }.getOrNull()
        return decoded?.takeIf { it.width > 0 && it.height > 0 }
    }

    private fun showDirectoryImage(track: AudioTrack) {
        bindDirectoryImage(albumArtView, track, dp(256), forceLoad = true)
        albumArtView.visibility = View.VISIBLE
        albumArtView.alpha = 1f
        albumArtView.setBackgroundColor(Color.TRANSPARENT)
        if (::dockedAlbumArt.isInitialized) bindDirectoryImage(dockedAlbumArt, track, dp(256), forceLoad = true)
    }

    private fun stopVisualVideo() {
        pendingLocalVideoPlayback = null
        visualVideoPlaying = false
        runCatching { visualVideoPlayback?.stop() }
        visualVideoInput?.close()
        visualVideoInput = null
        visualVideoPlayback?.view?.visibility = View.GONE
    }

    private fun decodePlaylistImage(uri: Uri, targetPixels: Int): Bitmap? {
        visualImageCache.get(uri.toString())?.let { return it }
        return runCatching {
            val resource = MediaSourceAdapter.resource(applicationContext, uri)
            val frame = com.infinifolder.preview.CanvasStreams.decodeViewer(
                contentResolver, resource, uri, targetPixels.coerceIn(64, 1024)) ?: return null
            frame.animationDrawable?.let { visualAnimationCache[uri.toString()] = it }
        (frame.animation ?: frame.colorCycling)?.let { visualBitmapAnimationCache[uri.toString()] = it }
            val bitmap = frame.takeBitmap()
            frame.close()
            visualImageCache.put(uri.toString(), bitmap)
            bitmap
        }.getOrNull()
    }

    private fun loadPlaylistImage(track: AudioTrack, generation: Long) {
        val uri = track.uri
        albumArtView.visibility = View.VISIBLE
        albumArtView.setBackgroundColor(Color.BLACK)
        loadingIndicator.visibility = View.VISIBLE
        val cached = visualImageCache.get(uri.toString())
        if (cached != null) {
            loadingIndicator.visibility = View.GONE
            setPlaylistImageDrawable(uri, cached)
            startVisualImageAnimation(uri, cached)
            schedulePlaylistImageAdvance(generation)
            return
        }
        visualMediaExecutor.execute {
            val target = maxOf(256, artCard.width, artCard.height)
            val bitmap = decodePlaylistImage(uri, target)
            runOnUiThread {
                if (generation != visualLoadGeneration.get() || isFinishing || isDestroyed) return@runOnUiThread
                loadingIndicator.visibility = View.GONE
                if (bitmap != null) {
                    setPlaylistImageDrawable(uri, bitmap)
                    startVisualImageAnimation(uri, bitmap)
                } else {
                    showPlaylistImageDrawable(getDrawable(android.R.drawable.ic_menu_report_image))
                    visualPaneDetailsText.text = "Image could not be rendered"
                }
                schedulePlaylistImageAdvance(generation)
            }
        }
    }

    private fun schedulePlaylistImageAdvance(generation: Long) {
        if (generation != visualLoadGeneration.get()) return
        visualImageAdvanceHandler.removeCallbacks(visualImageAdvanceRunnable)
        visualImageAdvanceHandler.postDelayed(visualImageAdvanceRunnable, 5_000L)
    }

    private fun setPlaylistImageDrawable(uri: Uri, bitmap: Bitmap) {
        (albumArtView.drawable as? android.graphics.drawable.Animatable)?.stop()
        val target = visualAnimationCache[uri.toString()] ?: BitmapDrawable(resources, bitmap).apply { isFilterBitmap = true }
        val isAnimated = target is android.graphics.drawable.Animatable || visualBitmapAnimationCache.containsKey(uri.toString())
        fxArtworkView.setSourceBitmap(if (isAnimated) null else bitmap)
        showPlaylistImageDrawable(target)
        (target as? android.graphics.drawable.Animatable)?.start()
    }

    private fun showPlaylistImageDrawable(target: Drawable?) {
        if (target == null) return
        if (ansiTerminalView.visibility == View.VISIBLE && !isShowingAnsiOverlay) {
            crossfadeFromAnsiToAlbumArt(target)
            return
        }
        val previous = albumArtView.drawable
        albumArtView.animate().cancel()
        val duration = PlaylistVisualTiming.IMAGE_CROSSFADE_DURATION_MS
        if (previous != null && albumArtView.visibility == View.VISIBLE && albumArtView.alpha > 0f) {
            val transition = TransitionDrawable(arrayOf(previous, target)).apply { isCrossFadeEnabled = true }
            albumArtView.alpha = 1f
            albumArtView.setImageDrawable(transition)
            transition.startTransition(duration.toInt())
            albumArtView.postDelayed({
                if (albumArtView.drawable === transition) albumArtView.setImageDrawable(target)
            }, duration)
        } else {
            albumArtView.alpha = 0f
            albumArtView.setImageDrawable(target)
            albumArtView.animate().alpha(1f).setDuration(duration).start()
        }
    }

    private fun crossfadeFromAnsiToAlbumArt(drawable: Drawable?) {
        if (drawable == null) return
        val duration = PlaylistVisualTiming.IMAGE_CROSSFADE_DURATION_MS
        albumArtView.animate().cancel()
        albumArtView.setImageDrawable(drawable)
        albumArtView.setBackgroundColor(Color.TRANSPARENT)
        albumArtView.alpha = 0f
        albumArtView.visibility = View.VISIBLE
        ansiTerminalView.animate().cancel()
        ansiTerminalView.alpha = 1f
        ansiTerminalView.visibility = View.VISIBLE
        albumArtView.animate().alpha(1f).setDuration(duration).start()
        ansiTerminalView.animate().alpha(0f).setDuration(duration).withEndAction {
            if (!isShowingAnsiOverlay) {
                ansiTerminalView.visibility = View.GONE
                ansiTerminalView.alpha = 1f
                ansiTerminalView.setDocument(null)
            }
        }.start()
    }

    private fun startVisualImageAnimation(uri: Uri, bitmap: Bitmap) {
        stopVisualImageAnimation()
        val animation = visualBitmapAnimationCache[uri.toString()] ?: return
        fxArtworkView.setSourceBitmap(null)
        val playback = PlaylistImageAnimationPlayback(animation, bitmap,
            onFrame = { albumArtView.invalidate() },
            onFailure = { error ->
                if (!isFinishing && !isDestroyed) {
                    visualPaneDetailsText.text = "Image animation stopped"
                    com.infinifolder.storage.DiagnosticLog.record("audio.visual.image-animation.failed", error = error)
                }
            })
        visualImagePlayback = playback
        if (isPlayerResumed) playback.play()
    }

    private fun stopVisualImageAnimation() {
        visualImagePlayback?.close()
        visualImagePlayback = null
    }

    private fun ensureVisualVideoPlayback(track: AudioTrack): VideoSurfacePlayback {
        visualVideoPlayback?.let { return it }
        val mime = track.sourceMimeType ?: com.infinifolder.mime.MimeRegistry.guess(track.fileName)
        val playback = VideoCapabilities.create(this, StreamMetadata(name = track.fileName,
            content = ContentType(mimeType = mime)))
        playback.listener = object : VideoPlayback.Listener {
            override fun onReady(metadata: StreamMetadata) {
                runOnUiThread {
                    visualVideoInput?.let { input ->
                        com.infinifolder.storage.DiagnosticLog.record("audio.visual.video.ready",
                            "access=${input.access} readBytes=${playback.streamBytesRead} " +
                                "replayedBytes=${playback.replayedBytes} length=${input.metadata.length}")
                    }
                    loadingIndicator.visibility = View.GONE
                    val size = listOfNotNull(metadata.attributes["width"], metadata.attributes["height"])
                        .takeIf { it.isNotEmpty() }?.joinToString("×")
                    if (size != null) visualPaneDetailsText.text = "VIDEO  $size"
                    pendingLocalVideoPlayback?.let { (position, playing) ->
                        pendingLocalVideoPlayback = null
                        if (position > 0) playback.seekTo(position)
                        if (!playing || CastManager.canCastVideo(track)) playback.pause()
                    }
                    totalTimeText.text = formatTime(playback.durationMs ?: 0L)
                    AudioPlayerService.currentService?.let(::updateDisplayedProgress)
                }
            }
            override fun onBuffering(percent: Float) {
                runOnUiThread { if (!isFinishing && !isDestroyed) loadingIndicator.visibility = if (percent < 100f) View.VISIBLE else View.GONE }
            }
            override fun onPlayingChanged(playing: Boolean) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    visualVideoPlaying = playing
                    updateProgressAnimation(playing || (AudioPlayerService.currentService?.isPlaying == true))
                    updatePlayPauseButton(playing || (AudioPlayerService.currentService?.isPlaying == true))
                }
            }
            override fun onEnded() {
                runOnUiThread {
                    val service = AudioPlayerService.currentService ?: return@runOnUiThread
                    if (service.repeatMode == RepeatMode.ONE) {
                        playback.seekTo(0)
                        playback.play()
                    } else service.onVisualItemCompleted()
                }
            }
            override fun onError(message: String) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    loadingIndicator.visibility = View.GONE
                    visualVideoPlaying = false
                    visualPaneDetailsText.text = "Video unavailable: $message"
                    com.infinifolder.storage.DiagnosticLog.record("audio.visual.video.failed", message)
                    updatePlayPauseButton(AudioPlayerService.currentService?.isPlaying == true)
                }
            }
        }
        playback.view.visibility = View.GONE
        playback.view.isClickable = true
        playback.view.setOnClickListener { showFullscreenVideoButton() }
        artCard.addView(playback.view, 1, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        visualVideoPlayback = playback
        return playback
    }

    private fun loadPlaylistVideo(track: AudioTrack, generation: Long, startMs: Long = 0,
        autoplay: Boolean = true) {
        albumArtView.visibility = View.GONE
        loadingIndicator.visibility = View.VISIBLE
        pendingLocalVideoPlayback = startMs to autoplay
        val playback = try {
            ensureVisualVideoPlayback(track).also { it.view.visibility = View.VISIBLE }
        } catch (error: Exception) {
            loadingIndicator.visibility = View.GONE
            visualPaneDetailsText.text = "No video renderer: ${error.message ?: "unsupported format"}"
            com.infinifolder.storage.DiagnosticLog.record("audio.visual.video.backend-unavailable", error = error)
            return
        }
        visualMediaExecutor.execute {
            val source = runCatching { VideoPlaybackInput.open(applicationContext, track.uri) }
                .getOrElse { error ->
                    runOnUiThread {
                        if (generation == visualLoadGeneration.get() && !isFinishing && !isDestroyed) {
                            loadingIndicator.visibility = View.GONE
                            visualPaneDetailsText.text = "Video source unavailable: ${error.message ?: "cannot read"}"
                        }
                    }
                    return@execute
                }
            runOnUiThread {
                if (generation != visualLoadGeneration.get() || isFinishing || isDestroyed) {
                    source.close()
                    return@runOnUiThread
                }
                if (CastManager.canCastVideo(track)) {
                    source.close()
                    playback.view.visibility = View.GONE
                    loadingIndicator.visibility = View.GONE
                    return@runOnUiThread
                }
                val previousInput = visualVideoInput
                if (previousInput != null) {
                    try { playback.stop() } finally { previousInput.close() }
                }
                visualVideoInput = source
                playback.view.visibility = View.VISIBLE
                val prepareFrame = autoplay || startMs > 0
                if (!prepareFrame) loadingIndicator.visibility = View.GONE
                try {
                    val file = source.file
                    if (file != null) playback.openFile(file, source.metadata, autoPlay = prepareFrame)
                    else playback.openResource(source.resource, autoPlay = prepareFrame)
                } catch (error: Exception) {
                    stopVisualVideo()
                    loadingIndicator.visibility = View.GONE
                    visualPaneDetailsText.text = "Video could not be opened: ${error.message ?: "unsupported format"}"
                    com.infinifolder.storage.DiagnosticLog.record("audio.visual.video.open-failed", error = error)
                }
            }
        }
    }

    private fun applyTheme(theme: ThemeColors) {
        val isSystemDark = ThemeManager.resolveIsDark(this)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = if (isSystemDark) Color.BLACK else Color.WHITE
        window.navigationBarColor = if (isSystemDark) Color.BLACK else Color.WHITE
        if (Build.VERSION.SDK_INT >= 30) {
            // Accessing the decor creates it before PhoneWindow queries its controller.
            window.decorView
            val controller = window.insetsController
            if (isSystemDark) {
                controller?.setSystemBarsAppearance(
                    0,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            } else {
                controller?.setSystemBarsAppearance(
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            }
        } else if (Build.VERSION.SDK_INT >= 26) {
            val flags = if (isSystemDark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = flags
        } else if (Build.VERSION.SDK_INT >= 23) {
            val flags = if (isSystemDark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            window.decorView.systemUiVisibility = flags
        }

        if (::topInsetArea.isInitialized) {
            topInsetArea.setBackgroundColor(if (isSystemDark) Color.BLACK else Color.WHITE)
        }

        val density = resources.displayMetrics.density
        rootLayout.setBackgroundColor(theme.background)
        if (fullscreenBlackBackdropActive) {
            fullscreenRootBackground = rootLayout.background
            rootLayout.setBackgroundColor(Color.BLACK)
        }

        val isWinamp = (theme.id == AppThemeId.WINAMP_CLASSIC || theme.id == AppThemeId.CUSTOM_WSZ)
        val isWmp = theme.id == AppThemeId.WMP_GLASS
        dockedEqualizerView.visibility = if (isWinamp && winampEqualizerWindowOpen) View.VISIBLE else View.GONE
        dockedEqualizerView.invalidate()
        wmpPlayerLayout.setActive(isWmp)
        if (!isLandscapeVideoFullscreen) {
            if (isWinamp) attachArtCardToVisualWindow(true)
            else if (!isWmp) attachArtCardToVisualWindow(false)
        }

        if (isWinamp) {
            skinContainer.visibility = View.VISIBLE
            nonSkinScroll.visibility = View.GONE
            updateRootPadding()
            dockedVisualWindow.visibility = if (winampVisualPaneOpen) View.VISIBLE else View.GONE
            dockedVisualBody.visibility = View.VISIBLE
            consoleCard.visibility = View.VISIBLE
            artCard.visibility = View.VISIBLE
            winampMainWindowView.visibility = View.VISIBLE
            dockedSubWindow.visibility = View.VISIBLE
            dockedTitleBarView.visibility = View.VISIBLE
            dockedTitleBarView.invalidate()
            dockedLeftBorder.invalidate()
            dockedRightBorder.invalidate()
            dockedBottomBarView.invalidate()
            dockedSubTitleStrip.visibility = View.GONE
            dockedSubWindow.setBackgroundColor(theme.cardBackground)
            dockedVisualWindow.refreshTheme(theme)
            detailsWindow.setBackgroundColor(theme.cardBackground)
            detailsContent.setBackgroundColor(theme.cardBackground)
            skinSpareColumn.setBackgroundColor(theme.background)
            detailsHeader.setTextColor(theme.textSecondary)
            detailsTitle.invalidate()
            detailsBottom.invalidate()
            detailsBody.invalidate()
            dockedPlaylistScroll.setBackgroundColor(theme.cardBackground)
            dockedAlbumArt.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(theme.surface)
                setStroke((1 * density).toInt().coerceAtLeast(1), theme.cardStroke)
            }
            dockedAlbumArt.setPadding(dp(2), dp(2), dp(2), dp(2))
            dockedTrackTitle.setTextColor(theme.textPrimary)
            dockedTrackArtist.setTextColor(theme.textSecondary)
            dockedTrackDetails.setTextColor(theme.textHighlight)
            dockedPlaylistFooter.setBackgroundColor(theme.cardBackground)
            dockedPlaylistFooter.setTextColor(theme.textSecondary)

            dockedDiagnosticsBtn.background = ThemeManager.createButtonDrawable(theme, density)
            dockedDiagnosticsBtn.setTextColor(theme.buttonText)
            dockedCastBtn?.background = ThemeManager.createButtonDrawable(theme, density)
            dockedCastBtn?.setTextColor(theme.buttonText)
            dockedClearBtn.background = ThemeManager.createButtonDrawable(theme, density)
            dockedClearBtn.setTextColor(theme.buttonText)

            updateDockedPlaylist()
        } else {
            dockedVisualWindow.visibility = View.GONE
            skinContainer.visibility = View.GONE
            nonSkinScroll.visibility = if (isWmp) View.GONE else View.VISIBLE
            updateRootPadding()
            consoleCard.visibility = View.VISIBLE
            artCard.visibility = View.VISIBLE
            progressContainer.visibility = View.VISIBLE
            controlsRow.visibility = View.VISIBLE
            secondaryRow.visibility = View.VISIBLE
            volumeRow.visibility = View.VISIBLE
        }


        val font = if (theme.fontMonospace) Typeface.MONOSPACE else Typeface.DEFAULT
        val fontBold = if (theme.fontMonospace) Typeface.MONOSPACE else Typeface.DEFAULT_BOLD

        trackTitleText.typeface = fontBold
        trackTitleText.setTextColor(theme.textPrimary)

        trackArtistText.typeface = font
        trackArtistText.setTextColor(theme.textSecondary)

        technicalInfoText.typeface = font
        technicalInfoText.setTextColor(theme.textHighlight)

        currentTimeText.typeface = fontBold
        currentTimeText.setTextColor(theme.textPrimary)

        timerLedView.typeface = Typeface.MONOSPACE
        timerLedView.setTextColor(theme.textPrimary)
        if (isWinamp) {
            timerLedView.setShadowLayer(8f * density, 0f, 0f, theme.accentGlow)
        } else {
            timerLedView.setShadowLayer(0f, 0f, 0f, 0)
        }

        stereoBadge.typeface = Typeface.MONOSPACE
        stereoBadge.setTextColor(theme.textPrimary)
        kbpsBadge.typeface = Typeface.MONOSPACE
        kbpsBadge.setTextColor(theme.textPrimary)
        khzBadge.typeface = Typeface.MONOSPACE
        khzBadge.setTextColor(theme.textPrimary)

        totalTimeText.typeface = fontBold
        totalTimeText.setTextColor(theme.textSecondary)

        consoleCard.background = if (isWinamp) {
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 4 * density
                setColor(0xFF000000.toInt())
                setStroke((1 * density).toInt().coerceAtLeast(1), theme.cardStroke)
            }
        } else {
            ThemeManager.createCardDrawable(theme, density)
        }

        artCard.background = if (isWinamp) null else GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(4).toFloat()
            setColor(Color.BLACK)
            setStroke((1 * density).toInt().coerceAtLeast(1), theme.cardStroke)
        }
        if (fullscreenBlackBackdropActive) {
            fullscreenArtCardBackground = artCard.background
            artCard.setBackgroundColor(Color.BLACK)
        }

        // Visualizer styling
        visualizerView.applyTheme(theme)
        visualizerView.visibility = View.VISIBLE

        // Seekbar thumb
        val seekThumb = if (isWinamp) ThemeManager.createSeekThumbDrawable() else null
        progressBar.thumb = seekThumb ?: standardSeekThumb
        progressBar.thumbTintList = if (isWinamp) null else android.content.res.ColorStateList.valueOf(theme.accent)
        progressBar.progressTintList = android.content.res.ColorStateList.valueOf(theme.accent)
        progressBar.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(theme.cardStroke)
        volumeBar.thumbTintList = android.content.res.ColorStateList.valueOf(theme.accent)
        volumeBar.progressTintList = android.content.res.ColorStateList.valueOf(theme.accent)
        volumeBar.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(theme.cardStroke)

        // Buttons styling
        prevBtn.setTextColor(theme.textPrimary)
        stopBtn.setTextColor(theme.textPrimary)
        nextBtn.setTextColor(theme.textPrimary)

        if (isWinamp) {
            val prevBmp = ThemeManager.createCButtonDrawable(0)
            val stopBmp = ThemeManager.createCButtonDrawable(3)
            val nextBmp = ThemeManager.createCButtonDrawable(4)
            val shufBmp = ThemeManager.createShuffleDrawable()
            val repBmp = ThemeManager.createRepeatDrawable()

            if (prevBmp != null) {
                prevBtn.background = prevBmp
                prevBtn.text = ""
                prevBtn.layoutParams = LinearLayout.LayoutParams(dp(46), dp(36))
            } else {
                prevBtn.text = "⏮"
                prevBtn.background = ThemeManager.createButtonDrawable(theme, density)
                prevBtn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            }

            if (stopBmp != null) {
                stopBtn.background = stopBmp
                stopBtn.text = ""
                stopBtn.layoutParams = LinearLayout.LayoutParams(dp(46), dp(36))
            } else {
                stopBtn.text = "⏹"
                stopBtn.background = ThemeManager.createButtonDrawable(theme, density)
                stopBtn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            }

            if (nextBmp != null) {
                nextBtn.background = nextBmp
                nextBtn.text = ""
                nextBtn.layoutParams = LinearLayout.LayoutParams(dp(46), dp(36))
            } else {
                nextBtn.text = "⏭"
                nextBtn.background = ThemeManager.createButtonDrawable(theme, density)
                nextBtn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            }

            if (shufBmp != null) {
                shuffleBtn.background = shufBmp
                shuffleBtn.text = ""
                shuffleBtn.layoutParams = LinearLayout.LayoutParams(dp(50), dp(28)).apply { marginEnd = dp(6) }
            } else {
                shuffleBtn.text = "🔀"
                shuffleBtn.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(6) }
            }

            if (repBmp != null) {
                repeatBtn.background = repBmp
                repeatBtn.text = ""
                repeatBtn.layoutParams = LinearLayout.LayoutParams(dp(36), dp(28)).apply { marginStart = dp(6) }
            } else {
                repeatBtn.text = "🔁"
                repeatBtn.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(6) }
            }

            val isPlaying = AudioPlayerService.currentService?.isPlaying == true
            updatePlayPauseButton(isPlaying)
        } else {
            prevBtn.text = "⏮"
            prevBtn.background = ThemeManager.createButtonDrawable(theme, density)
            prevBtn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))

            stopBtn.text = "⏹"
            stopBtn.background = ThemeManager.createButtonDrawable(theme, density)
            stopBtn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(6) }

            nextBtn.text = "⏭"
            nextBtn.background = ThemeManager.createButtonDrawable(theme, density)
            nextBtn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))

            shuffleBtn.text = "🔀"
            shuffleBtn.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(6) }

            repeatBtn.text = "🔁"
            repeatBtn.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(6) }

            playPauseBtn.setTextColor(Color.WHITE)
            playPauseBtn.background = ThemeManager.createButtonDrawable(theme, density, isAccent = true)
            playPauseBtn.text = if (AudioPlayerService.currentService?.isPlaying == true) "⏸" else "▶"
            playPauseBtn.layoutParams = LinearLayout.LayoutParams(dp(54), dp(54)).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            }
        }

        speedBtn.setTextColor(theme.buttonText)
        speedBtn.background = ThemeManager.createButtonDrawable(theme, density)

        if (isWmp) wmpPlayerLayout.applyTheme(theme)
        updateControlsAppearance()
        if (isWmp) refreshWmpControls()
        updateSystemBarsForOrientation()
    }

    private fun toggleCurrentMediaPlayback() {
        val service = AudioPlayerService.currentService
        when (service?.currentTrack?.mediaKind) {
            PlaylistMediaKind.VIDEO -> {
                if (CastManager.isCasting) { CastManager.togglePlayPause(); return }
                val playback = visualVideoPlayback ?: return
                if (playback.isPlaying) playback.pause() else playback.play()
                visualVideoPlaying = playback.isPlaying
                updatePlayPauseButton(visualVideoPlaying)
            }
            PlaylistMediaKind.IMAGE -> service?.onVisualItemCompleted()
            else -> if (CastManager.isCasting) CastManager.togglePlayPause()
                else if (service != null && service.playlist.isNotEmpty()) service.togglePlayPause()
                else handleIntent(intent)
        }
    }

    private fun playCurrentMediaPlayback() {
        val service = AudioPlayerService.currentService
        when (service?.currentTrack?.mediaKind) {
            PlaylistMediaKind.VIDEO -> if (CastManager.isCasting) CastManager.play() else visualVideoPlayback?.play()
            PlaylistMediaKind.IMAGE -> service?.onVisualItemCompleted()
            else -> if (CastManager.isCasting) CastManager.play()
                else if (service != null && service.playlist.isNotEmpty()) service.play()
                else handleIntent(intent)
        }
    }

    private fun stopCurrentMediaPlayback() {
        val service = AudioPlayerService.currentService
        when (service?.currentTrack?.mediaKind) {
            PlaylistMediaKind.VIDEO -> {
                if (CastManager.isCasting) { CastManager.seek(0); CastManager.pause(); return }
                visualVideoPlayback?.pause()
                visualVideoPlayback?.seekTo(0)
                visualVideoPlaying = false
            }
            PlaylistMediaKind.IMAGE -> visualImageAdvanceHandler.removeCallbacks(visualImageAdvanceRunnable)
            PlaylistMediaKind.ANSI -> {
                service?.let { it.pause(); it.seekTo(0) }
                ansiTerminalView.resetOutput()
            }
            else -> {
                if (CastManager.isCasting) {
                    CastManager.seek(0)
                    CastManager.pause()
                }
                service?.let { it.pause(); it.seekTo(0) }
            }
        }
        updatePlayPauseButton(false)
        if (::winampMainWindowView.isInitialized) winampMainWindowView.isPlaying = false
    }

    private fun updatePlayPauseButton(isPlaying: Boolean) {
        val displayedPlaying = if (!CastManager.isCasting && AudioPlayerService.currentService?.currentTrack?.mediaKind == PlaylistMediaKind.VIDEO)
            visualVideoPlaying else isPlaying
        fullscreenPlayPauseControl?.let { control ->
            control.text = if (displayedPlaying) "⏸" else "▶"
            control.contentDescription = if (displayedPlaying) "Pause" else "Play"
        }
        val theme = ThemeManager.getAudioPlayerTheme(this)
        if (theme.id == AppThemeId.WMP_GLASS) {
            refreshWmpControls(displayedPlaying)
            return
        }
        val isWinamp = (theme.id == AppThemeId.WINAMP_CLASSIC || theme.id == AppThemeId.CUSTOM_WSZ)
        if (isWinamp) {
            val sprite = ThemeManager.createCButtonDrawable(if (displayedPlaying) 2 else 1)
            if (sprite != null) {
                playPauseBtn.background = sprite
                playPauseBtn.text = ""
                playPauseBtn.layoutParams = LinearLayout.LayoutParams(dp(46), dp(36)).apply {
                    marginStart = dp(6)
                    marginEnd = dp(6)
                }
                return
            }
        }
        playPauseBtn.text = if (displayedPlaying) "⏸" else "▶"
    }

    private fun showThemeChooser() {
        val bundledSkins = listOf("Infinimedia Default" to "skins/Infini.wsz")

        val names = mutableListOf<String>()
        bundledSkins.forEach { (name, _) -> names.add("⚡ $name") }
        names.add("🎨 Windows Media Player (Aero)")
        names.add("🎨 foobar2000 (Minimalist)")
        names.add("🎨 Modern Dark")
        names.add("📂 Import Winamp / XMMS Skin…")

        ThemeManager.createDialogBuilder(this)
            .setTitle("Select Application Theme")
            .setItems(names.toTypedArray()) { _, which ->
                when {
                    which < bundledSkins.size -> {
                        val (_, assetPath) = bundledSkins[which]
                        ThemeManager.loadBundledSkin(this, assetPath)?.let { parsed ->
                            ThemeManager.setAudioPlayerSkin(this, parsed.themeColors, parsed.artwork, prefKey = assetPath)
                        }
                    }
                    which == bundledSkins.size -> {
                        ThemeManager.setAudioPlayerSkin(this, ThemeColors.WMP_GLASS, emptyMap(), prefKey = AppThemeId.WMP_GLASS.name)
                    }
                    which == bundledSkins.size + 1 -> {
                        ThemeManager.setAudioPlayerSkin(this, ThemeColors.FOOBAR2000, emptyMap(), prefKey = AppThemeId.FOOBAR2000.name)
                    }
                    which == bundledSkins.size + 2 -> {
                        ThemeManager.setAudioPlayerSkin(this, ThemeColors.modern(true), emptyMap(), prefKey = AppThemeId.MODERN.name)
                    }
                    else -> {
                        promptImportWszSkin()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMidiSoundFontSettings() {
        val selected = MidiSoundFontSettings.selectedName(this)
        ThemeManager.createDialogBuilder(this)
            .setTitle("MIDI SoundFont")
            .setMessage(if (selected == null) "Using the built-in MIDI synthesizer. Import an SF2 or SF3 soundfont for General MIDI instruments."
                else "Using $selected. The soundfont is stored privately by InfiniFolder.")
            .setPositiveButton("Choose SF2/SF3…") { _, _ ->
                try {
                    startActivityForResult(io.github.gretchycat.infiniselect.StorageAccess.openIntent(this, "infinimedia", "InfiniMedia", "*/*"), 29162)
                } catch (_: Exception) {
                    Toast.makeText(this, "Cannot open file picker", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Use built-in synth") { _, _ ->
                MidiSoundFontSettings.useBuiltInSynth(this)
                Toast.makeText(this, "Built-in MIDI synthesizer selected", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun promptImportWszSkin() {
        val input = android.widget.EditText(this).apply {
            hint = "/sdcard/Download/classic.wsz"
        }
        val padding = dp(20)
        val container = FrameLayout(this).apply {
            setPadding(padding, padding / 2, padding, padding / 2)
            addView(input)
        }

        ThemeManager.createDialogBuilder(this)
            .setTitle("Import Winamp / XMMS Skin")
            .setMessage("Enter the local path or URI of a skin archive (ZIP, WSZ, TAR, TAR.GZ or TAR.BZ2):")
            .setView(container)
            .setPositiveButton("Import") { _, _ ->
                val path = input.text.toString().trim()
                if (path.isNotEmpty()) {
                    val skinUri = if (path.startsWith("/")) Uri.fromFile(java.io.File(path)) else Uri.parse(path)
                    importAudioSkin(skinUri)
                }
            }
            .setNeutralButton("Browse") { _, _ ->
                try {
                    startActivityForResult(io.github.gretchycat.infiniselect.StorageAccess.openIntent(this, "infinimedia", "InfiniMedia", "*/*"), 29161)
                } catch (error: Exception) {
                    Toast.makeText(this, "Cannot open file picker", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_OPEN_AUDIO) {
            playlistSelectionPending = false
            if (resultCode == Activity.RESULT_OK && data != null) {
                retainPersistableReadGrants(data)
                val loadId = beginPlaylistUiLoad("Reading selected media…")
                // Give Android a frame to draw the status veil before parsing or
                // expanding a potentially large multi-file selection.
                dockedPlaylistLoadingOverlay.postOnAnimation {
                    if (loadId == activePlaylistUiLoad) enqueueSelection(data, loadId)
                }
            } else hidePlaylistLoading()
            return
        }
        if (requestCode == REQUEST_SAVE_PLAYLIST) {
            if (resultCode == Activity.RESULT_OK && data?.getBooleanExtra(
                    io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_SAVE_SUCCESS, false) == true) {
                val savedName = data.getStringExtra(io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_SAVE_RESULT_NAME)
                    ?: "playlist.jspf"
                Toast.makeText(this, "Playlist saved as $savedName", Toast.LENGTH_LONG).show()
            } else if (data?.hasExtra(io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_SAVE_ERROR) == true) {
                Toast.makeText(this, "Could not save playlist: ${data.getStringExtra(
                    io.github.gretchycat.infiniselect.FileSelectionContract.EXTRA_SAVE_ERROR)}", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode == 29161 && resultCode == Activity.RESULT_OK) data?.data?.let { importAudioSkin(it) }
        if (requestCode == 29162 && resultCode == Activity.RESULT_OK) data?.data?.let { importMidiSoundFont(it) }
    }

    private fun importMidiSoundFont(uri: Uri) {
        Toast.makeText(this, "Importing MIDI soundfont…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = runCatching { MidiSoundFontSettings.import(applicationContext, uri) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val message = result.fold(
                    { "Using $it for new MIDI playback" },
                    { "Soundfont import failed: ${it.message ?: "invalid file"}" }
                )
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun importAudioSkin(uri: Uri) {
        Toast.makeText(this, "Importing skin…", Toast.LENGTH_SHORT).show()
        Thread {
            val imported = ThemeManager.importSkin(applicationContext, uri, audio = true)
            runOnUiThread {
                if (!isDestroyed) Toast.makeText(this,
                    if (imported != null) "Skin '${imported.name}' applied!" else "Failed to parse skin file",
                    Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    override fun onThemeChanged(theme: ThemeColors) {
        runOnUiThread {
            val audioTheme = ThemeManager.getAudioPlayerTheme(this)
            applyTheme(audioTheme)
            if (::winampMainWindowView.isInitialized) {
                winampMainWindowView.requestLayout()
                winampMainWindowView.invalidate()
            }
            if (::dockedTitleBarView.isInitialized) {
                dockedTitleBarView.requestLayout()
                dockedTitleBarView.invalidate()
            }
            if (::dockedLeftBorder.isInitialized) {
                dockedLeftBorder.requestLayout()
                dockedLeftBorder.invalidate()
            }
            if (::dockedRightBorder.isInitialized) {
                dockedRightBorder.requestLayout()
                dockedRightBorder.invalidate()
            }
            if (::dockedBottomBarView.isInitialized) {
                dockedBottomBarView.requestLayout()
                dockedBottomBarView.invalidate()
            }
            updateTrackView(AudioPlayerService.currentService?.currentTrack)
            updateControlsAppearance()
            updateDockedPlaylist()
        }
    }

    private fun updateUIFromService(service: AudioPlayerService) {
        val track = service.currentTrack
        service.equalizerSnapshot()?.let(dockedEqualizerView::render)
        updateTrackView(track)
        val isPlaying = when {
            CastManager.isCasting -> CastManager.isRemotePlaying
            track?.mediaKind == PlaylistMediaKind.VIDEO -> visualVideoPlaying
            else -> service.isPlaying
        }
        val overlayingAudio = service.activeAnsiOverlay?.followingAudio?.let {
            track?.mediaKind == PlaylistMediaKind.AUDIO &&
                it.authoritativeUri == track.authoritativeUri && it.startByte == track.startByte &&
                it.lengthBytes == track.lengthBytes
        } == true
        ansiTerminalView.setPlaying(overlayingAudio ||
            (track?.mediaKind == PlaylistMediaKind.ANSI && service.isPlaying))
        updateProgressAnimation(isPlaying)
        updatePlayPauseButton(isPlaying)
        loadingIndicator.visibility = if (service.isLoading) View.VISIBLE else View.GONE
        visualizerView.isPlaying = isPlaying && !CastManager.isCastingVideo

        if (::winampMainWindowView.isInitialized) {
            winampMainWindowView.isPlaying = isPlaying
            winampMainWindowView.isPaused = (!isPlaying && (if (CastManager.isCasting) true else service.currentPosition > 0))
            winampMainWindowView.currentPositionMs = service.currentPosition
            winampMainWindowView.durationMs = service.currentDuration
            val cur = service.currentTrack
            val displayTitle = if (cur != null) {
                if (!cur.artist.isNullOrBlank() && cur.artist != "Unknown Artist") "${cur.artist} - ${cur.title}" else cur.title
            } else "Infinifolder Media"
            winampMainWindowView.trackTitle = displayTitle
            winampMainWindowView.isShuffle = service.isShuffleEnabled
            winampMainWindowView.isRepeat = (service.repeatMode != RepeatMode.NONE)
            winampMainWindowView.volume = service.volume
            winampMainWindowView.balance = service.balance

            val rep = com.infinifolder.audio.diagnostics.AudioPlaybackDiagnostics.currentReport
            val curTrk = service.currentTrack
            val isBrRel = rep?.isBitrateRelevant ?: (curTrk?.isBitrateRelevant ?: true)
            val kbps = if (isBrRel) (rep?.bitrateKbps?.takeIf { it > 0 } ?: curTrk?.bitrateKbps) else null
            val isSrRel = rep?.isSampleRateRelevant ?: true
            val sampleRate = if (isSrRel) (rep?.sampleRate?.takeIf { it > 0 } ?: curTrk?.sampleRateHz) else null
            val ch = rep?.channels?.takeIf { it > 0 } ?: curTrk?.channels

            winampMainWindowView.channels = ch
            winampMainWindowView.khz = sampleRate?.let { (it / 1000f).toInt() }
            winampMainWindowView.kbps = kbps
        }

        updateControlsAppearance()
        updateTimeDisplay()
        updateDockedPlaylist()
    }

    private fun updateTimeDisplay() {
        val s = AudioPlayerService.currentService
        if (s == null) {
            renderProgress(0, 0)
            return
        }
        updateDisplayedProgress(s)
    }

    private fun updateDisplayedProgress(service: AudioPlayerService) {
        val visualVideo = if (!CastManager.isCasting && service.currentTrack?.mediaKind == PlaylistMediaKind.VIDEO)
            visualVideoPlayback else null
        val position = when {
            visualVideo != null -> visualVideo.positionMs
            CastManager.isCasting -> CastManager.displayPositionMs
            else -> service.currentPosition.toLong()
        }
        val duration = when {
            visualVideo != null -> visualVideo.durationMs ?: 0L
            CastManager.isCasting -> CastManager.displayDurationMs
            else -> service.currentDuration.toLong()
        }
        renderProgress(position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    private fun renderProgress(positionMs: Int, durationMs: Int) {
        val pos = positionMs.coerceAtLeast(0)
        val dur = durationMs.coerceAtLeast(0)
        val text = if (showRemainingTime && dur > 0) {
            val rem = (dur - pos).coerceAtLeast(0)
            "-${formatTime(rem)}"
        } else {
            formatTime(pos)
        }
        if (::currentTimeText.isInitialized && currentTimeText.text.toString() != text) currentTimeText.text = text
        if (::timerLedView.isInitialized && timerLedView.text.toString() != text) {
            timerLedView.text = text
        }
        if (::progressBar.isInitialized && !isUserSeeking) {
            val target = if (dur > 0) ((pos.toLong() * progressBar.max) / dur).toInt().coerceIn(0, progressBar.max) else 0
            if (progressBar.progress != target) progressBar.progress = target
        }
        if (::winampMainWindowView.isInitialized) {
            if (winampMainWindowView.currentPositionMs != pos) winampMainWindowView.currentPositionMs = pos
            if (winampMainWindowView.durationMs != dur) winampMainWindowView.durationMs = dur
        }
        if (::visualPaneMetadata.isInitialized) {
            val audioPane = AudioPlayerService.currentService?.currentTrack?.mediaKind == PlaylistMediaKind.AUDIO && !isShowingAnsiOverlay
            visualPaneMetadata.alpha = if (audioPane) VisualizationMetadataFade.alpha(pos.toLong(), dur.toLong()) else 1f
        }
    }

    private fun updateProgressAnimation(playing: Boolean) {
        if (playing && isPlayerResumed) scheduleProgressFrame() else stopProgressFrames()
    }

    private fun scheduleProgressFrame() {
        if (progressFramePosted || !isPlayerResumed) return
        progressFramePosted = true
        Choreographer.getInstance().postFrameCallback(progressFrameCallback)
    }

    private fun stopProgressFrames() {
        if (progressFramePosted) Choreographer.getInstance().removeFrameCallback(progressFrameCallback)
        progressFramePosted = false
    }

    private fun updateTrackView(track: AudioTrack?) {
        if (track == null) {
            if (activeVisualTrackKey != null) {
                activeVisualTrackKey = null
                visualLoadGeneration.incrementAndGet()
                visualImageAdvanceHandler.removeCallbacks(visualImageAdvanceRunnable)
                albumArtView.animate().cancel()
                (albumArtView.drawable as? android.graphics.drawable.Animatable)?.stop()
                stopVisualImageAnimation()
                stopVisualVideo()
                albumArtView.tag = null
                albumArtView.setImageDrawable(null)
                ansiTerminalView.animate().cancel()
                ansiTerminalView.setPlaying(false)
                ansiTerminalView.setDocument(null)
                ansiTerminalView.visibility = View.GONE
                isShowingAnsiOverlay = false
            }
            trackTitleText.text = "No track selected"
            trackArtistText.text = ""
            technicalInfoText.text = ""
            dockedAlbumArt.tag = null
            dockedAlbumArt.setImageDrawable(null)
            dockedTrackTitle.text = "No track selected"
            dockedTrackArtist.text = ""
            dockedTrackDetails.text = ""
            visualPaneTitleText.text = ""
            visualPaneDetailsText.text = ""
            visualPaneMetadata.visibility = View.GONE
            if (::visualPaneAlbumArt.isInitialized) {
                visualPaneAlbumArt.setImageDrawable(null)
                visualPaneAlbumArt.visibility = View.GONE
            }
            if (::fxArtworkView.isInitialized) {
                fxArtworkView.setSourceBitmap(null)
                fxArtworkView.setGraph(org.infiniforge.fx.api.FxGraph("empty-visual-chain", emptyList(), emptyList()))
            }
            if (::visualFxEditorOverlayButton.isInitialized) visualFxEditorOverlayButton.visibility = View.GONE
            if (::albumArtView.isInitialized) albumArtView.alpha = 1f
            if (::visualPaneMetadata.isInitialized) visualPaneMetadata.alpha = 1f
            applyFullscreenBlackBackdrop()
            updateCastVisualPane()
            return
        }
        val service = AudioPlayerService.currentService
        val ansiOverlay = service?.activeAnsiOverlay?.takeIf {
            track.mediaKind == PlaylistMediaKind.AUDIO &&
                it.followingAudio.authoritativeUri == track.authoritativeUri &&
                it.followingAudio.startByte == track.startByte &&
                it.followingAudio.lengthBytes == track.lengthBytes
        }
        val wasShowingAnsi = ansiTerminalView.visibility == View.VISIBLE
        val visualKey = "${service?.currentIndex ?: -1}:${track.mediaKind}:${track.uri}:${track.startByte}:${track.lengthBytes}"
        val randomizedPreset = track.mediaKind == PlaylistMediaKind.AUDIO &&
            service != null && randomizeFxPresetForTrack(service)
        val changedVisual = visualKey != activeVisualTrackKey
        if (randomizedPreset || changedVisual) CastManager.updateVisualization(fxPipeline.snapshot())
        if (changedVisual) {
            activeVisualTrackKey = visualKey
            if (::fxArtworkView.isInitialized) {
                fxArtworkView.setSourceBitmap(null)
                fxArtworkView.setGraph(fxPipeline.graph(hasImageSource = false), resetHistory = true)
            }
            visualLoadGeneration.incrementAndGet()
            visualImageAdvanceHandler.removeCallbacks(visualImageAdvanceRunnable)
            albumArtView.animate().cancel()
            (albumArtView.drawable as? android.graphics.drawable.Animatable)?.stop()
            stopVisualImageAnimation()
            stopVisualVideo()
            albumArtView.alpha = 1f
            visualPaneMetadata.alpha = 1f
        }
        val displayTitle = if (!track.artist.isNullOrBlank() && track.artist != "Unknown Artist") {
            "${track.artist} - ${track.title}"
        } else {
            track.title
        }
        trackTitleText.text = displayTitle
        val sub = listOfNotNull(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" • ")
        trackArtistText.text = if (sub.isNotBlank()) sub else "Infinifolder Media"
        visualPaneTitleText.text = track.title.ifBlank { track.fileName }
        visualPaneDetailsText.visibility = View.VISIBLE
        val metadataDetails = listOfNotNull(
            track.artist?.takeIf(String::isNotBlank)?.let { "ARTIST  $it" },
            track.album?.takeIf(String::isNotBlank)?.let { "ALBUM  $it" }
        ).joinToString("\n")

        val activeArtwork = track.artwork ?: track.directoryArtwork
            ?: if (track.mediaKind == PlaylistMediaKind.AUDIO && !track.directoryName.isNullOrBlank())
                directoryEntryBitmap(track, dp(256)) else null

        val generation = visualLoadGeneration.get()
        visualPaneAlbumArt.setImageDrawable(null)
        visualPaneAlbumArt.visibility = View.GONE
        when (track.mediaKind) {
            PlaylistMediaKind.ANSI -> {
                fxArtworkView.setSourceBitmap(null)
                fxArtworkView.setGraph(org.infiniforge.fx.api.FxGraph("ansi-visual-chain", emptyList(), emptyList()))
                visualFxEditorOverlayButton.visibility = View.GONE
                albumArtView.alpha = 1f
                visualPaneMetadata.alpha = 1f
                isShowingAnsiOverlay = false
                albumArtView.visibility = View.GONE
                ansiTerminalView.visibility = View.VISIBLE
                ansiTerminalView.alpha = 1f
                visualPaneMetadata.visibility = View.GONE
                val presentation = service?.currentAnsiPresentation
                ansiTerminalView.setDocument(presentation?.terminal)
                ansiTerminalView.setPlaying(service?.isPlaying == true)
                ansiTerminalView.setPlaybackPosition(service?.currentPosition?.toLong() ?: 0L)
                visualPaneDetailsText.text = buildString {
                    append(presentation?.encoding ?: "ANSI")
                    append(" · 80 columns · 9600 baud")
                    if (presentation?.terminal?.music?.isNotEmpty() == true) append(" · ANSI Music")
                }
            }
            PlaylistMediaKind.IMAGE -> {
                if (changedVisual) {
                    fxArtworkView.setSourceBitmap(null)
                    fxArtworkView.setGraph(org.infiniforge.fx.api.FxGraph("image-viewer-chain", emptyList(), emptyList()), resetHistory = true)
                }
                visualFxEditorOverlayButton.visibility = View.GONE
                visualPaneMetadata.alpha = 1f
                isShowingAnsiOverlay = false
                ansiTerminalView.setPlaying(false)
                if (!wasShowingAnsi) {
                    ansiTerminalView.visibility = View.GONE
                    ansiTerminalView.setDocument(null)
                }
                visualPaneMetadata.visibility = View.VISIBLE
                albumArtView.visibility = View.VISIBLE
                if (wasShowingAnsi) albumArtView.alpha = 0f
                visualPaneDetailsText.text = metadataDetails.ifBlank {
                    "IMAGE  ${track.sourceMimeType ?: com.infinifolder.mime.MimeRegistry.guess(track.fileName)}"
                }
                if (changedVisual) loadPlaylistImage(track, generation)
            }
            PlaylistMediaKind.VIDEO -> {
                fxArtworkView.setSourceBitmap(null)
                fxArtworkView.setGraph(org.infiniforge.fx.api.FxGraph("video-visual-chain", emptyList(), emptyList()))
                visualFxEditorOverlayButton.visibility = View.GONE
                visualPaneMetadata.alpha = 1f
                isShowingAnsiOverlay = false
                ansiTerminalView.setPlaying(false)
                if (!wasShowingAnsi) {
                    ansiTerminalView.visibility = View.GONE
                    ansiTerminalView.setDocument(null)
                }
                visualPaneMetadata.visibility = View.VISIBLE
                albumArtView.visibility = View.VISIBLE
                if (wasShowingAnsi) albumArtView.alpha = 0f
                visualPaneDetailsText.text = metadataDetails.ifBlank { "VIDEO" }
                val handoff = requestedCastVideo?.takeIf { it.first == track.authoritativeUri }?.second
                if (handoff != null) requestedCastVideo = null
                val remoteVideo = CastManager.canCastVideo(track)
                if ((changedVisual || handoff != null) && !remoteVideo) {
                    loadPlaylistVideo(track, generation, handoff?.first ?: 0L, handoff?.second ?: true)
                }
                if (handoff != null && !remoteVideo) {
                    startActivity(Intent(this, CastRouteActivity::class.java))
                }
            }
            PlaylistMediaKind.AUDIO -> {
                val audioArtwork = track.artwork ?: track.directoryArtwork
                val labelRows = MtvMetadataLabelFormatter.format(
                    fileName = track.fileName,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    recordCompany = track.recordCompany,
                    producer = track.producer,
                )
                visualPaneMetadata.visibility = View.VISIBLE
                visualPaneTitleText.text = labelRows.firstOrNull().orEmpty().ifBlank { "\u00A0" }
                val remainingRows = labelRows.drop(1)
                visualPaneDetailsText.visibility = if (remainingRows.isEmpty()) View.GONE else View.VISIBLE
                visualPaneDetailsText.text = remainingRows.joinToString("\n") { it.ifBlank { "\u00A0" } }
                if (ansiOverlay != null) {
                    fxArtworkView.setSourceBitmap(null)
                    fxArtworkView.setGraph(org.infiniforge.fx.api.FxGraph("ansi-visual-chain", emptyList(), emptyList()))
                    visualFxEditorOverlayButton.visibility = View.GONE
                    albumArtView.alpha = 1f
                    visualPaneMetadata.alpha = 1f
                    isShowingAnsiOverlay = true
                    albumArtView.visibility = View.GONE
                    ansiTerminalView.visibility = View.VISIBLE
                    ansiTerminalView.alpha = 1f
                    ansiTerminalView.setDocument(ansiOverlay.presentation.terminal)
                    ansiTerminalView.setPlaybackPosition(ansiOverlay.elapsedMs())
                    ansiTerminalView.setPlaying(ansiOverlay.elapsedMs() < ansiOverlay.durationMs)
                    visualPaneDetailsText.text = "ANSI output · ${metadataDetails.ifBlank { track.title }}"
                } else {
                    isShowingAnsiOverlay = false
                    ansiTerminalView.setPlaying(false)
                    if (!wasShowingAnsi) {
                        ansiTerminalView.visibility = View.GONE
                        ansiTerminalView.setDocument(null)
                    }
                    albumArtView.visibility = View.GONE
                    albumArtView.alpha = 1f
                    visualPaneAlbumArt.setImageBitmap(audioArtwork)
                    visualPaneAlbumArt.visibility = if (audioArtwork != null) View.VISIBLE else View.GONE
                    fxArtworkView.setSourceBitmap(audioArtwork)
                    fxArtworkView.setImageSourceWidthScale(fxPipeline.imageGeneratorWidthScale())
                    fxArtworkView.setGraph(
                        fxPipeline.graph(hasImageSource = audioArtwork != null),
                        resetHistory = changedVisual || randomizedPreset,
                    )
                }
            }
        }

        val rep = com.infinifolder.audio.diagnostics.AudioPlaybackDiagnostics.currentReport
        val isBrRel = rep?.isBitrateRelevant ?: (track.isBitrateRelevant)
        val kbps = if (isBrRel) (rep?.bitrateKbps?.takeIf { it > 0 } ?: track.bitrateKbps) else null
        val isSrRel = rep?.isSampleRateRelevant ?: true
        val sampleRate = if (isSrRel) (rep?.sampleRate?.takeIf { it > 0 } ?: track.sampleRateHz) else null
        val ch = rep?.channels?.takeIf { it > 0 } ?: track.channels

        stereoBadge.text = when {
            ch == 1 -> "MONO"
            ch != null && ch >= 2 -> "STEREO"
            else -> "--"
        }
        khzBadge.text = if (sampleRate != null && sampleRate > 0) "${(sampleRate / 1000f).toInt()} KHZ" else "--"
        kbpsBadge.text = if (kbps != null && kbps > 0) "$kbps KBPS" else "--"

        val theme = ThemeManager.getAudioPlayerTheme(this)
        stereoBadge.setTextColor(if (ch != null && ch > 0) theme.textPrimary else theme.textSecondary)
        khzBadge.setTextColor(if (sampleRate != null && sampleRate > 0) theme.textPrimary else theme.textSecondary)
        kbpsBadge.setTextColor(if (kbps != null && kbps > 0) theme.textPrimary else theme.textSecondary)

        val durSec = (track.durationMs / 1000).coerceAtLeast(0)
        val ext = track.title.substringAfterLast('.', "").uppercase()
        val engine = rep?.engineUsed ?: ext
        val parts = mutableListOf<String>()
        if (ext.isNotEmpty()) parts.add(ext)
        if (sampleRate != null && sampleRate > 0) parts.add("${sampleRate / 1000f} kHz")
        if (kbps != null && kbps > 0) parts.add("$kbps kbps")
        if (ch != null && ch > 0) parts.add(if (ch == 1) "Mono" else if (ch == 2) "Stereo" else "${ch}ch")
        if (engine.isNotBlank() && engine != ext) parts.add(engine)
        parts.add("${durSec}s")
        val health = if (rep != null && rep.healthStatus != com.infinifolder.audio.diagnostics.AudioHealthStatus.HEALTHY) " • ${rep.healthStatus}" else ""
        technicalInfoText.text = parts.joinToString(" • ") + health

        if (track != null) {
            if (::dockedAlbumArt.isInitialized) {
                if (activeArtwork != null) {
                    dockedAlbumArt.setImageBitmap(activeArtwork)
                } else {
                    dockedAlbumArt.setImageResource(android.R.drawable.ic_media_play)
                }
            }
            if (::dockedTrackTitle.isInitialized) {
                dockedTrackTitle.text = displayTitle
            }
            if (::dockedTrackArtist.isInitialized) {
                dockedTrackArtist.text = listOfNotNull(track.artist, track.album)
                    .filter { it.isNotBlank() }.distinct().joinToString(" • ")
                    .ifBlank { "Infinifolder Media" }
            }
            if (::dockedTrackDetails.isInitialized) {
                val khzStr = if (sampleRate != null && sampleRate > 0) "${(sampleRate / 1000f).toInt()} kHz" else "--"
                val chStr = when {
                    ch == 1 -> "Mono"
                    ch != null && ch >= 2 -> "Stereo"
                    else -> "--"
                }
                val brStr = if (kbps != null && kbps > 0) "$kbps kbps" else "--"
                dockedTrackDetails.text = "$khzStr • $chStr • $brStr • ${rep?.engineUsed ?: "Audio"} • ${durSec}s"
            }
            if (::winampMainWindowView.isInitialized) {
                winampMainWindowView.trackTitle = displayTitle
                winampMainWindowView.durationMs = track.durationMs.toInt()
                winampMainWindowView.channels = ch
                winampMainWindowView.khz = sampleRate?.let { (it / 1000f).toInt() }
                winampMainWindowView.kbps = kbps
            }
        }
        applyFullscreenBlackBackdrop()
        updateCastVisualPane()
        updateDockedPlaylist()
    }

    private fun canShowFxPipelineEditor(): Boolean =
        AudioPlayerService.currentService?.currentTrack?.mediaKind == PlaylistMediaKind.AUDIO && !isShowingAnsiOverlay

    private fun randomizeFxPresetForTrack(service: AudioPlayerService): Boolean {
        val revision = service.trackPlaybackRevision
        val playback = service to revision
        if (revision == 0L || playback == lastFxPresetPlayback || fxPipelineDialog?.isShowing == true) return false
        lastFxPresetPlayback = playback
        if (!fxPresetStore.randomizePerTrack()) return false

        return fxPipeline.restoreRandomPreset(fxPresetStore.load() + FxEffectPipeline.builtInPresets())
    }

    private fun setOnsetDiagnosticsFromEditor(enabled: Boolean) = setOnsetDiagnostics(enabled)

    private fun setOnsetDiagnostics(enabled: Boolean, persist: Boolean = true) {
        onsetDiagnostics.enabled = enabled
        fxArtworkView.triggerObserver = onsetDiagnostics.takeIf { enabled }
        if (persist) onsetSettings.edit().putBoolean("enabled", enabled).apply()
        updateOnsetDiagnosticsVisibility()
    }

    private fun updateOnsetDiagnosticsVisibility() {
        if (::onsetDiagnosticView.isInitialized) onsetDiagnosticView.visibility =
            if (onsetDiagnostics.enabled && !CastManager.isCastingVideo && canShowFxPipelineEditor()) View.VISIBLE else View.GONE
    }

    private fun showFxPipelineEditor() {
        if (fxPipelineDialog?.isShowing == true) return
        val dialog = FxPipelineEditor(this, fxPipeline, onsetDiagnostics.enabled, ::setOnsetDiagnosticsFromEditor) {
            CastManager.updateVisualization(fxPipeline.snapshot())
            if (::fxArtworkView.isInitialized) {
                fxArtworkView.setImageSourceWidthScale(fxPipeline.imageGeneratorWidthScale())
                fxArtworkView.setGraph(fxPipeline.graph(hasImageSource = fxArtworkView.hasSourceBitmap))
            }
        }.show()
        fxPipelineDialog = dialog
        dialog.setOnDismissListener {
            fxPipelineDialog = null
            val service = AudioPlayerService.currentService
            val track = service?.currentTrack
            if (service != null && track?.mediaKind == PlaylistMediaKind.AUDIO &&
                (service to service.trackPlaybackRevision) != lastFxPresetPlayback
            ) {
                updateTrackView(track)
            }
        }
    }

    private fun showDiagnosticsDialog() {
        val rep = com.infinifolder.audio.diagnostics.AudioPlaybackDiagnostics.currentReport
        val message = rep?.formattedSummary() ?: "No active audio diagnostics recorded yet."
        ThemeManager.createDialogBuilder(this)
            .setTitle("Audio Playback Diagnostics")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showEqualizerDialog() {
        val service = AudioPlayerService.currentService
        val themeId = ThemeManager.getAudioPlayerTheme(this).id
        if (themeId in setOf(AppThemeId.WINAMP_CLASSIC, AppThemeId.CUSTOM_WSZ)) {
            service?.equalizerSnapshot()?.let(dockedEqualizerView::render)
                ?: dockedEqualizerView.render(emptyEqualizerSnapshot())
            setWinampEqualizerWindowOpen(!winampEqualizerWindowOpen)
            return
        }
        val initial = service?.equalizerSnapshot() ?: emptyEqualizerSnapshot()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val enable = Switch(this).apply {
            text = "Enable equalizer"
            isChecked = initial.enabled
        }
        content.addView(enable, LinearLayout.LayoutParams(-1, -2))

        val presetPicker = Spinner(this)
        val presetLabels = listOf("Custom") + initial.presets
        presetPicker.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, presetLabels)
        val initialPreset = initial.presets.indexOfFirst { it.equals(initial.activePreset, ignoreCase = true) }
        presetPicker.setSelection(if (initialPreset >= 0) initialPreset + 1 else 0)
        content.addView(presetPicker, LinearLayout.LayoutParams(-1, -2))

        content.addView(TextView(this).apply {
            text = "Adjust each frequency band. Changes apply during playback and are saved for later tracks."
            textSize = 12f
            setPadding(0, dp(4), 0, dp(8))
        }, LinearLayout.LayoutParams(-1, -2))
        val bands = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bandScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(bands)
        }
        content.addView(bandScroll, LinearLayout.LayoutParams(-1, dp(300)))

        fun frequencyLabel(hz: Int): String = when {
            hz >= 1_000_000 -> String.format(Locale.US, "%.1f kHz", hz / 1_000_000f)
            hz >= 1_000 -> String.format(Locale.US, "%.1f kHz", hz / 1_000f)
            else -> "$hz Hz"
        }

        fun renderBands(snapshot: AudioEqualizerSnapshot) {
            bands.removeAllViews()
            snapshot.bands.forEachIndexed { index, band ->
                val level = if (band.supported) band.levelMillibels else 0
                val bandLabel = TextView(this).apply {
                    text = "${frequencyLabel(band.centerFrequencyHz)}  ${level / 100f} dB"
                    textSize = 12f
                }
                bands.addView(bandLabel, LinearLayout.LayoutParams(-1, -2))
                val seek = SeekBar(this).apply {
                    max = (snapshot.maxLevelMillibels - snapshot.minLevelMillibels).toInt().coerceAtLeast(1)
                    progress = (level - snapshot.minLevelMillibels).toInt().coerceIn(0, max)
                    isEnabled = band.supported
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                            val level = (snapshot.minLevelMillibels.toInt() + progress).toShort()
                            bandLabel.text = "${frequencyLabel(band.centerFrequencyHz)}  ${level / 100f} dB"
                            if (fromUser) {
                                service?.setEqualizerBandLevel(index, level)
                                if (presetPicker.selectedItemPosition != 0) presetPicker.setSelection(0)
                            }
                        }
                        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                    })
                }
                bands.addView(seek, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(6)
                })
            }
        }
        renderBands(initial)
        enable.setOnCheckedChangeListener { _, checked -> service?.setEqualizerEnabled(checked) }
        presetPicker.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == 0 || service?.useEqualizerPreset(position - 1) != true) return
                service.setEqualizerEnabled(true)
                enable.isChecked = true
                service?.equalizerSnapshot()?.let(::renderBands)
            }
        }

        val dialog = ThemeManager.createDialogBuilder(this)
            .setTitle("Equalizer")
            .setView(content)
            .setNeutralButton("Flat", null)
            .setPositiveButton("Close", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                service?.resetEqualizer()
                presetPicker.setSelection(0)
                service?.equalizerSnapshot()?.let(::renderBands)
            }
        }
        dialog.show()
    }

    private fun setWinampEqualizerWindowOpen(open: Boolean) {
        winampEqualizerWindowOpen = open
        if (::dockedEqualizerView.isInitialized) {
            dockedEqualizerView.visibility = if (open) View.VISIBLE else View.GONE
            dockedEqualizerView.requestLayout()
        }
    }

    private fun showEqualizerPresetMenu() {
        val service = AudioPlayerService.currentService ?: return
        val presets = service.equalizerSnapshot()?.presets.orEmpty()
        if (presets.isEmpty()) return
        ThemeManager.createDialogBuilder(this)
            .setTitle("Equalizer presets")
            .setItems(presets.toTypedArray()) { _, index ->
                if (service.useEqualizerPreset(index)) {
                    service.setEqualizerEnabled(true)
                    service.equalizerSnapshot()?.let(dockedEqualizerView::render)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun emptyEqualizerSnapshot(): AudioEqualizerSnapshot = AudioEqualizerSnapshot(
        enabled = false,
        minLevelMillibels = (-1500).toShort(),
        maxLevelMillibels = 1500,
        bands = listOf(60, 170, 310, 600, 1_000, 3_000, 6_000, 12_000, 14_000, 16_000)
            .map { AudioEqualizerBand(centerFrequencyHz = it, levelMillibels = 0, supported = false) },
        presets = emptyList(),
        activePreset = "Custom",
    )

    private fun refreshDockedEqualizer() {
        if (!::dockedEqualizerView.isInitialized) return
        AudioPlayerService.currentService?.equalizerSnapshot()?.let(dockedEqualizerView::render)
    }

    /** Emoji ignore text color, so active state is shown with an accent pill background + full opacity. */
    private fun setToggleState(btn: Button, active: Boolean) {
        val theme = ThemeManager.activeTheme
        btn.alpha = if (active) 1f else 0.4f
        btn.background = if (active) {
            android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(70, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)))
                setStroke(dp(1), theme.accent)
            }
        } else {
            android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }
    }

    private fun updateControlsAppearance() {
        val s = AudioPlayerService.currentService ?: return
        val speedStr = String.format(Locale.US, "%.2fx", s.playbackSpeed)
        speedBtn.text = speedStr
        if (ThemeManager.getAudioPlayerTheme(this).id == AppThemeId.WMP_GLASS) {
            refreshWmpControls()
            return
        }
        val theme = ThemeManager.activeTheme
        shuffleBtn.setTextColor(if (s.isShuffleEnabled) theme.accent else theme.textSecondary)
        setToggleState(shuffleBtn, s.isShuffleEnabled)
        repeatBtn.apply {
            when (s.repeatMode) {
                RepeatMode.NONE -> {
                    text = "🔁"
                    setTextColor(theme.textSecondary)
                }
                RepeatMode.ALL -> {
                    text = "🔁"
                    setTextColor(theme.accent)
                }
                RepeatMode.ONE -> {
                    text = "🔂"
                    setTextColor(theme.accent)
                }
            }
        }
        setToggleState(repeatBtn, s.repeatMode != RepeatMode.NONE)
    }

    private fun refreshWmpControls(playing: Boolean? = null) {
        if (!::wmpPlayerLayout.isInitialized) return
        val service = AudioPlayerService.currentService
        val effectivePlaying = playing ?: if (CastManager.isCasting) CastManager.isRemotePlaying
            else service?.isPlaying == true
        wmpPlayerLayout.updateControls(effectivePlaying, service?.isShuffleEnabled == true,
            service?.repeatMode ?: RepeatMode.NONE)
    }

    private fun showSpeedPicker() {
        val speeds = arrayOf("0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "2.0x")
        val values = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        ThemeManager.createDialogBuilder(this)
            .setTitle("Playback Speed")
            .setItems(speeds) { _, which ->
                AudioPlayerService.currentService?.setSpeed(values[which])
                updateControlsAppearance()
            }
            .show()
    }

    private fun showOutputRoutingDialog() {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { device ->
            when (device.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
                else -> false
            }
        }
        val names = listOf("System default") + devices.map { device ->
            val name = device.productName?.toString()?.trim().orEmpty()
            when (device.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
                else -> name.ifEmpty { "Audio device" }
            }
        }
        ThemeManager.createDialogBuilder(this)
            .setTitle("Audio output")
            .setItems(names.toTypedArray()) { _, which ->
                val player = AudioPlayerService.currentService
                if (player == null) {
                    Toast.makeText(this, "Start playback to choose an output", Toast.LENGTH_SHORT).show()
                } else if (player.setOutputDevice(if (which == 0) null else devices[which - 1])) {
                    if (CastManager.isCasting) CastManager.disconnect()
                } else {
                    Toast.makeText(this, "Could not select this audio output", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Bluetooth settings") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                catch (_: Exception) { Toast.makeText(this, "Bluetooth settings unavailable", Toast.LENGTH_SHORT).show() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private var playlistDialog: AlertDialog? = null
    private var playlistDialogAdapter: android.widget.ArrayAdapter<String>? = null

    private fun showPlayerMenu() {
        val anchor = menuPopupAnchor ?: return
        val popup = PopupMenu(this, anchor)
        popup.gravity = Gravity.TOP or Gravity.START
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            val spotifyMenu = popup.menu.addSubMenu("♫ Spotify")
            spotifyMenu.add("▶  Spotify workspace · connect").setOnMenuItemClickListener {
                openSpotifyWorkspace()
                true
            }
            spotifyMenu.add("⌕  Search Spotify catalog").setOnMenuItemClickListener {
                openSpotifyWorkspace(SpotifyWorkspaceActivity.SECTION_SEARCH)
                true
            }
            spotifyMenu.add("▤  Spotify playlists").setOnMenuItemClickListener {
                openSpotifyWorkspace(SpotifyWorkspaceActivity.SECTION_PLAYLISTS)
                true
            }
        }

        val playerMenu = popup.menu.addSubMenu("⏵ Player")
        playerMenu.add("▤  Playlist").setOnMenuItemClickListener { showPlaylistDialog(); true }
        playerMenu.add("＋  Add media to playlist").setOnMenuItemClickListener { showAddTracksDialog(); true }
        playerMenu.add("Clear playlist…").setOnMenuItemClickListener { confirmClearPlaylist("player-menu"); true }
        playerMenu.add("◉  Cast").setOnMenuItemClickListener { showCastDialog(); true }
        playerMenu.add("⇄  Audio output routing").setOnMenuItemClickListener { launchAudioOutput(); true }
        playerMenu.add("↗  Open with another app").setOnMenuItemClickListener { openExternally(); true }
        val themeId = ThemeManager.getAudioPlayerTheme(this).id
        val visualPaneItem = playerMenu.add(if (winampVisualPaneOpen) "▣  Hide visual media pane" else "▣  Show visual media pane")
        visualPaneItem.isVisible = themeId == AppThemeId.WINAMP_CLASSIC || themeId == AppThemeId.CUSTOM_WSZ
        visualPaneItem.setOnMenuItemClickListener {
            winampVisualPaneOpen = !winampVisualPaneOpen
            applyTheme(ThemeManager.getAudioPlayerTheme(this))
            true
        }

        val settingsMenu = popup.menu.addSubMenu("⚙ Settings")
        settingsMenu.add("◈  Theme").setOnMenuItemClickListener { showThemeChooser(); true }
        settingsMenu.add("♫  MIDI soundfont").setOnMenuItemClickListener { showMidiSoundFontSettings(); true }
        settingsMenu.add("≋  Equalizer").setOnMenuItemClickListener { showEqualizerDialog(); true }
        settingsMenu.add("⏩  Playback speed").setOnMenuItemClickListener { showSpeedPicker(); true }

        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            val debugMenu = popup.menu.addSubMenu("⚙ Debug")
            debugMenu.add("🐞  Offload debug information").setOnMenuItemClickListener {
                DebugTools.offload(this)
                true
            }
            debugMenu.add("⚙  Debug dump settings").setOnMenuItemClickListener {
                startActivity(Intent(this, DiagnosticsActivity::class.java))
                true
            }
        }
        popup.show()
    }

    private fun openSpotifyWorkspace(section: String? = null) {
        val intent = Intent(this, SpotifyWorkspaceActivity::class.java)
        if (section != null) intent.putExtra(SpotifyWorkspaceActivity.EXTRA_OPEN_SECTION, section)
        runCatching { startActivity(intent) }
            .onFailure { Toast.makeText(this, "Could not open Spotify workspace", Toast.LENGTH_SHORT).show() }
    }

    private fun showPlaylistDialog() {
        val service = AudioPlayerService.currentService
        if (service != null && selectedPlaylistIndex !in service.playlist.indices) selectedPlaylistIndex = service.currentIndex
        val adapter = android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, mutableListOf())
        playlistDialogAdapter = adapter
        val dialog = ThemeManager.createDialogBuilder(this)
            .setTitle("Playlist")
            .setAdapter(adapter) { _, which ->
                selectedPlaylistIndex = which
                if (!hasExplicitPlaylistSelection) {
                    selectedPlaylistIndices.clear()
                    selectedPlaylistIndices.add(which)
                }
                AudioPlayerService.currentService?.jumpTo(which)
                updateDockedPlaylist()
                refreshPlaylistDialog()
            }
            .setPositiveButton("Add to playlist") { _, _ -> showAddTracksDialog() }
            .setNeutralButton("Remove…", null)
            .setNegativeButton("Close", null)
            .create()
        playlistDialog = dialog
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { showPlaylistRemoveActions() }
            refreshPlaylistDialog()
            val listView = dialog.listView
            listView.setOnItemLongClickListener { _, row, position, _ ->
                showPlaylistItemMenu(row, position)
                true
            }
        }
        dialog.setOnDismissListener {
            if (playlistDialog === dialog) {
                playlistDialog = null
                playlistDialogAdapter = null
            }
        }
        refreshPlaylistDialog()
        dialog.show()
    }

    private fun removeSelectedPlaylistItem() {
        val service = AudioPlayerService.currentService ?: return
        val selected = selectedPlaylistIndices.ifEmpty {
            if (!hasExplicitPlaylistSelection) {
                selectedPlaylistIndex.takeIf { it in service.playlist.indices }?.let { setOf(it) }.orEmpty()
            } else emptySet()
        }
        if (selected.isEmpty()) {
            Toast.makeText(this, "Select playlist tracks to remove", Toast.LENGTH_SHORT).show()
            return
        }
        if (service.removePlaylistItems(selected)) {
            selectedPlaylistIndices.clear()
            hasExplicitPlaylistSelection = true
            selectedPlaylistIndex = service.currentIndex
            updateDockedPlaylist(forceRebuild = true)
            refreshPlaylistDialog()
        }
    }

    private fun showPlaylistRemoveActions() {
        val service = AudioPlayerService.currentService ?: return
        val playlistSize = synchronized(service.playlist) { service.playlist.size }
        val selectedCount = selectedPlaylistIndices.size.takeIf { it > 0 }
            ?: if (!hasExplicitPlaylistSelection && selectedPlaylistIndex in 0 until playlistSize) 1 else 0
        val items = arrayOf(
            "Remove selected ($selectedCount)",
            "Keep only the current track",
            "Clear playlist…",
        )
        ThemeManager.createDialogBuilder(this)
            .setTitle("Remove from playlist")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> removeSelectedPlaylistItem()
                    1 -> {
                        val current = service.currentIndex
                        if (current in service.playlist.indices) {
                            val remove = service.playlist.indices.filter { it != current }.toSet()
                            if (service.removePlaylistItems(remove)) {
                                selectedPlaylistIndices.clear()
                                hasExplicitPlaylistSelection = true
                                selectedPlaylistIndex = service.currentIndex
                                updateDockedPlaylist(forceRebuild = true)
                                refreshPlaylistDialog()
                            }
                        }
                    }
                    2 -> confirmClearPlaylist("remove-menu")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPlaylistSelectionActions() {
        val service = AudioPlayerService.currentService ?: return
        val items = arrayOf(
            "Select currently playing track",
            "Select all tracks",
            "Invert selection",
            "Select none",
        )
        ThemeManager.createDialogBuilder(this)
            .setTitle("Select playlist tracks")
            .setItems(items) { _, which ->
                synchronized(service.playlist) {
                    when (which) {
                        0 -> {
                            hasExplicitPlaylistSelection = true
                            selectedPlaylistIndices.clear()
                            if (service.currentIndex in service.playlist.indices) selectedPlaylistIndices.add(service.currentIndex)
                        }
                        1 -> {
                            hasExplicitPlaylistSelection = true
                            selectedPlaylistIndices.clear()
                            selectedPlaylistIndices.addAll(service.playlist.indices)
                        }
                        2 -> {
                            hasExplicitPlaylistSelection = true
                            val old = selectedPlaylistIndices.toSet()
                            selectedPlaylistIndices.clear()
                            selectedPlaylistIndices.addAll(service.playlist.indices.filterNot { it in old })
                        }
                        3 -> {
                            hasExplicitPlaylistSelection = true
                            selectedPlaylistIndices.clear()
                        }
                    }
                }
                if (which == 0) selectedPlaylistIndex = service.currentIndex
                updateDockedPlaylist()
                refreshPlaylistDialog()
                if (which == 0) scrollToSelectedPlaylistItem()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPlaylistOptionsDialog() {
        val service = AudioPlayerService.currentService
        if (service == null) {
            Toast.makeText(this, "The playlist service is not ready yet", Toast.LENGTH_SHORT).show()
            return
        }
        val items = arrayOf(
            "Sort by file name",
            "Sort by title",
            "Sort by artist",
            "Sort by album",
            "Reverse playlist order",
            "Shuffle: ${if (service.isShuffleEnabled) "On" else "Off"}",
            "Repeat: ${service.repeatMode.name.lowercase().replaceFirstChar { it.uppercase() }}",
        )
        ThemeManager.createDialogBuilder(this)
            .setTitle("Playlist List Options")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> sortPlaylistAndRemapSelection(service, PlaylistSortOrder.FILE_NAME)
                    1 -> sortPlaylistAndRemapSelection(service, PlaylistSortOrder.TITLE)
                    2 -> sortPlaylistAndRemapSelection(service, PlaylistSortOrder.ARTIST)
                    3 -> sortPlaylistAndRemapSelection(service, PlaylistSortOrder.ALBUM)
                    4 -> reversePlaylistAndRemapSelection(service)
                    5 -> {
                        service.toggleShuffle()
                        updateDockedPlaylist(forceRebuild = true)
                        Toast.makeText(this, "Shuffle ${if (service.isShuffleEnabled) "on" else "off"}", Toast.LENGTH_SHORT).show()
                    }
                    6 -> {
                        service.cycleRepeatMode()
                        Toast.makeText(this, "Repeat ${service.repeatMode.name.lowercase()}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun sortPlaylistAndRemapSelection(service: AudioPlayerService, order: PlaylistSortOrder) {
        val selectedTracks = synchronized(service.playlist) {
            selectedPlaylistIndices.mapNotNull { service.playlist.getOrNull(it) }
        }
        service.sortPlaylist(order)
        remapPlaylistSelection(service, selectedTracks)
        updateDockedPlaylist(forceRebuild = true)
        refreshPlaylistDialog()
    }

    private fun reversePlaylistAndRemapSelection(service: AudioPlayerService) {
        val selectedTracks = synchronized(service.playlist) {
            selectedPlaylistIndices.mapNotNull { service.playlist.getOrNull(it) }
        }
        service.reversePlaylist()
        remapPlaylistSelection(service, selectedTracks)
        updateDockedPlaylist(forceRebuild = true)
        refreshPlaylistDialog()
    }

    private fun remapPlaylistSelection(service: AudioPlayerService, selectedTracks: List<AudioTrack>) {
        selectedPlaylistIndices.clear()
        synchronized(service.playlist) {
            val claimed = mutableSetOf<Int>()
            selectedTracks.forEach { track ->
                val index = service.playlist.indices.firstOrNull { it !in claimed && service.playlist[it] === track }
                if (index != null) {
                    selectedPlaylistIndices.add(index)
                    claimed.add(index)
                }
            }
        }
        selectedPlaylistIndex = service.currentIndex
    }

    private fun confirmClearPlaylist(source: String) {
        com.infinifolder.storage.DiagnosticLog.record("audio.playlist.clear.dialog", "source=$source")
        ThemeManager.createDialogBuilder(this)
            .setTitle("Clear playlist?")
            .setMessage("This stops playback and clears the working playlist.")
            .setPositiveButton("Clear playlist") { _, _ ->
                // Invalidate imports before the request reaches the playback service.
                playlistLoadGeneration.incrementAndGet()
                hidePlaylistLoading()
                val command = Intent(this, AudioPlayerService::class.java)
                    .setAction(AudioPlayerService.ACTION_CLEAR_PLAYLIST)
                com.infinifolder.storage.DiagnosticLog.record("audio.playlist.clear.confirmed", "source=$source")
                try {
                    startService(command)
                } catch (error: IllegalStateException) {
                    com.infinifolder.storage.DiagnosticLog.record("audio.playlist.clear.dispatch.failed", error = error)
                    Toast.makeText(this, "Could not clear the playlist", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun scrollToSelectedPlaylistItem() {
        val selected = selectedPlaylistIndex
        if (selected < 0) return
        val rowIndex = (0 until dockedPlaylistItems.childCount).firstOrNull { index ->
            (dockedPlaylistItems.getChildAt(index)?.tag as? Int) == selected
        } ?: return
        dockedPlaylistScroll.post { dockedPlaylistScroll.smoothScrollTo(0, dockedPlaylistItems.getChildAt(rowIndex).top) }
    }

    private fun reorderPlaylistItem(from: Int, to: Int) {
        val service = AudioPlayerService.currentService ?: return
        if (!service.movePlaylistItem(from, to)) return
        val movedSelection = selectedPlaylistIndices.mapTo(linkedSetOf()) { index ->
            when {
                index == from -> to
                from < to && index in (from + 1)..to -> index - 1
                from > to && index in to until from -> index + 1
                else -> index
            }
        }
        selectedPlaylistIndices.clear()
        selectedPlaylistIndices.addAll(movedSelection)
        selectedPlaylistIndex = to
        updateDockedPlaylist(forceRebuild = true)
        refreshPlaylistDialog()
    }

    /** Hold and release opens the row menu; hold and move starts an Android drag. */
    private fun installPlaylistGesture(row: View, position: Int) {
        val handler = Handler(Looper.getMainLooper())
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f
        var downY = 0f
        var tracking = false
        var cancelled = false
        var longPressed = false
        var dragStarted = false
        val longPress = Runnable {
            if (tracking && !cancelled) {
                longPressed = true
                row.parent?.requestDisallowInterceptTouchEvent(true)
            }
        }

        row.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tracking = true
                    cancelled = false
                    longPressed = false
                    dragStarted = false
                    downX = event.x
                    downY = event.y
                    handler.removeCallbacks(longPress)
                    handler.postDelayed(longPress, longPressTimeout)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!tracking) return@setOnTouchListener false
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val moved = dx * dx + dy * dy > touchSlop * touchSlop
                    if (moved && longPressed && !dragStarted) {
                        val dragData = ClipData.newPlainText("playlist-position", position.toString())
                        dragStarted = row.startDragAndDrop(
                            dragData, View.DragShadowBuilder(row), position, 0
                        )
                        cancelled = true
                    } else if (moved && !longPressed) {
                        cancelled = true
                        handler.removeCallbacks(longPress)
                    }
                    dragStarted
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    val wasLongGesture = tracking && longPressed
                    val showMenu = wasLongGesture && !cancelled
                    val wasDragging = dragStarted
                    tracking = false
                    row.parent?.requestDisallowInterceptTouchEvent(false)
                    if (wasLongGesture && !wasDragging) {
                        if (showMenu) showPlaylistItemMenu(row, position)
                        true
                    } else wasDragging
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    tracking = false
                    cancelled = true
                    row.parent?.requestDisallowInterceptTouchEvent(false)
                    dragStarted
                }
                else -> dragStarted
            }
        }
    }

    private fun showPlaylistItemMenu(anchor: View, index: Int) {
        val service = AudioPlayerService.currentService ?: return
        val track = synchronized(service.playlist) { service.playlist.getOrNull(index) } ?: return
        selectedPlaylistIndex = index
        PopupMenu(this, anchor).apply {
            val selectionAction = if (index in selectedPlaylistIndices) "Deselect track" else "Select track"
            menu.add(selectionAction).setOnMenuItemClickListener {
                hasExplicitPlaylistSelection = true
                if (!selectedPlaylistIndices.add(index)) selectedPlaylistIndices.remove(index)
                updateDockedPlaylist()
                true
            }
            menu.add("Track information").setOnMenuItemClickListener {
                showPlaylistTrackInfo(track)
                true
            }
            menu.add("Remove from playlist").setOnMenuItemClickListener {
                if (service.removePlaylistItem(index)) {
                    selectedPlaylistIndices.clear()
                    hasExplicitPlaylistSelection = true
                    selectedPlaylistIndex = service.currentIndex
                    updateDockedPlaylist(forceRebuild = true)
                    refreshPlaylistDialog()
                }
                true
            }
            show()
        }
    }

    private fun showPlaylistTrackInfo(track: AudioTrack) {
        val details = buildString {
            appendLine(track.title)
            track.artist?.takeIf { it.isNotBlank() }?.let { appendLine("Artist: $it") }
            track.album?.takeIf { it.isNotBlank() }?.let { appendLine("Album: $it") }
            appendLine("File: ${track.filePath?.takeIf(String::isNotBlank) ?: track.fileName}")
            track.sourceMimeType?.let { appendLine("Type: $it") }
            appendLine("Duration: ${if (track.durationMs > 0) formatTime(track.durationMs) else "Unknown"}")
            track.bitrateKbps?.let { appendLine("Bitrate: $it kb/s") }
            track.sampleRateHz?.let { appendLine("Sample rate: ${it / 1000} kHz") }
            track.channels?.let { appendLine("Channels: $it") }
        }
        ThemeManager.createDialogBuilder(this)
            .setTitle("Track information")
            .setMessage(details.trim())
            .setPositiveButton("Close", null)
            .show()
    }

    private fun refreshPlaylistDialog() {
        val dialog = playlistDialog ?: return
        val adapter = playlistDialogAdapter ?: return
        val service = AudioPlayerService.currentService
        val list = service?.let { synchronized(it.playlist) { ArrayList(it.playlist) } }.orEmpty()
        val titles = list.mapIndexed { index, track ->
            val currentMark = if (index == service?.currentIndex) "▶" else " "
            val selectedMark = if (index in selectedPlaylistIndices) "✓" else " "
            val title = if (!track.artist.isNullOrBlank() && track.artist != "Unknown Artist") "${track.artist} - ${track.title}" else track.title
            val duration = if (track.durationMs > 0) formatTime(track.durationMs) else "--"
            "$currentMark$selectedMark ${index + 1}. $title  $duration"
        }
        val selectedCount = selectedPlaylistIndices.size.takeIf { it > 0 }
            ?: if (!hasExplicitPlaylistSelection && selectedPlaylistIndex in list.indices) 1 else 0
        dialog.setTitle("Playlist (${list.size} tracks, $selectedCount selected)")
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = list.isNotEmpty()
        adapter.clear()
        adapter.addAll(titles)
    }

    private fun openExternally() {
        val cur = AudioPlayerService.currentService?.currentTrack ?: return
        val extIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(cur.uri, "audio/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(extIntent, "Open with…"))
        } catch (_: Exception) {
            Toast.makeText(this, "No external audio player found", Toast.LENGTH_SHORT).show()
        }
    }

    // AudioPlayerListener Callbacks
    override fun onAudioSessionIdChanged(audioSessionId: Int) {
        runOnUiThread {
            updateVisualizerCapture(audioSessionId)
            refreshDockedEqualizer()
        }
    }

    override fun onTrackChanged(track: AudioTrack?, index: Int, total: Int) {
        runOnUiThread {
            if (track != null && AudioPlayerService.currentService?.currentTrack == null) return@runOnUiThread
            refreshDockedEqualizer()
            if (track == null && total == 0) {
                // Invalidate unfinished imports and the launch request before restoring the empty view.
                playlistLoadGeneration.incrementAndGet()
                hidePlaylistLoading()
                requestedCastVideo = null
                setIntent(Intent(this, AudioPlayerActivity::class.java))
                selectedPlaylistIndices.clear()
                hasExplicitPlaylistSelection = false
                if (isLandscapeVideoFullscreen) exitLandscapeVideoFullscreen()
            }
            selectedPlaylistIndex = index.takeIf { it in 0 until total } ?: -1
            if (!hasExplicitPlaylistSelection) {
                selectedPlaylistIndices.clear()
                if (selectedPlaylistIndex >= 0) selectedPlaylistIndices.add(selectedPlaylistIndex)
            }
            updateTrackView(track)
            updateControlsAppearance()
            updateTimeDisplay()
            totalTimeText.text = formatTime(track?.durationMs?.toInt() ?: 0)
            progressBar.progress = 0
            if (::winampMainWindowView.isInitialized) {
                val cur = track ?: AudioPlayerService.currentService?.currentTrack
                val displayTitle = if (cur != null) {
                    if (!cur.artist.isNullOrBlank() && cur.artist != "Unknown Artist") "${cur.artist} - ${cur.title}" else cur.title
                } else "Infinifolder Media"
                winampMainWindowView.trackTitle = displayTitle
                winampMainWindowView.durationMs = track?.durationMs?.toInt() ?: 0
                winampMainWindowView.currentPositionMs = 0

                val rep = com.infinifolder.audio.diagnostics.AudioPlaybackDiagnostics.currentReport
                val isBrRel = rep?.isBitrateRelevant ?: (cur?.isBitrateRelevant ?: true)
                val kbps = if (isBrRel) (rep?.bitrateKbps?.takeIf { it > 0 } ?: cur?.bitrateKbps) else null
                val isSrRel = rep?.isSampleRateRelevant ?: true
                val sampleRate = if (isSrRel) (rep?.sampleRate?.takeIf { it > 0 } ?: cur?.sampleRateHz) else null
                val ch = rep?.channels?.takeIf { it > 0 } ?: cur?.channels

                winampMainWindowView.channels = ch
                winampMainWindowView.khz = sampleRate?.let { (it / 1000f).toInt() }
                winampMainWindowView.kbps = kbps
            }
            updateDockedPlaylist()
            refreshPlaylistDialog()
        }
    }

    override fun onPlaybackStateChanged(isPlaying: Boolean, isLoading: Boolean) {
        runOnUiThread {
            refreshDockedEqualizer()
            val effectivePlaying = if (CastManager.isCasting) CastManager.isRemotePlaying else isPlaying || visualVideoPlaying
            val service = AudioPlayerService.currentService
            val overlayingAudio = service?.activeAnsiOverlay?.followingAudio?.let {
                service.currentTrack?.mediaKind == PlaylistMediaKind.AUDIO &&
                    it.authoritativeUri == service.currentTrack?.authoritativeUri &&
                    it.startByte == service.currentTrack?.startByte &&
                    it.lengthBytes == service.currentTrack?.lengthBytes
            } == true
            ansiTerminalView.setPlaying(overlayingAudio ||
                (isPlaying && service?.currentTrack?.mediaKind == PlaylistMediaKind.ANSI))
            updateProgressAnimation(effectivePlaying)
            if (effectivePlaying && !CastManager.isCasting) updateVisualizerCapture(AudioPlayerService.currentService?.audioSessionId ?: 0)
            updatePlayPauseButton(effectivePlaying)
            loadingIndicator.visibility = if (isLoading) View.VISIBLE else View.GONE
            visualizerView.isPlaying = effectivePlaying && !CastManager.isCastingVideo
            if (::winampMainWindowView.isInitialized) {
                winampMainWindowView.isPlaying = effectivePlaying
                winampMainWindowView.isPaused = (!effectivePlaying && ((AudioPlayerService.currentService?.currentPosition ?: 0) > 0 || CastManager.isCasting))
            }
        }
    }

    override fun onProgressUpdated(currentPositionMs: Int, durationMs: Int) {
        if (isUserSeeking) return
        runOnUiThread {
            renderProgress(currentPositionMs, durationMs)
            val durationText = formatTime(durationMs)
            if (totalTimeText.text.toString() != durationText) totalTimeText.text = durationText
        }
    }

    override fun onPlaylistUpdated(playlist: List<AudioTrack>) {
        runOnUiThread {
            updateControlsAppearance()
            val loadId = activePlaylistUiLoad
            if (loadId != 0L) {
                setPlaylistUiLoadStage(loadId, "Updating playlist view (${playlist.size} tracks)…", "phase=playlist-changed")
                // Allow the status overlay to be drawn before creating row views.
                dockedPlaylistItems.postDelayed({
                    if (loadId != activePlaylistUiLoad || isFinishing || isDestroyed) return@postDelayed
                    updateDockedPlaylist()
                    refreshPlaylistDialog()
                    waitForPlaylistRowsToRender(loadId)
                }, 80L)
            } else {
                updateDockedPlaylist()
                refreshPlaylistDialog()
            }
        }
    }

    override fun onError(message: String) {
        runOnUiThread {
            val service = AudioPlayerService.currentService
            service?.cacheFailure?.let { failure ->
                service.cacheFailure = null
                if (CacheFailureUi.offerCopy(this, failure.first, failure.second)) return@runOnUiThread
            }
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPlaybackComplete() {
        runOnUiThread {
            updatePlayPauseButton(false)
            visualizerView.isPlaying = false
            progressBar.progress = 1000
            currentTimeText.text = totalTimeText.text
            if (::timerLedView.isInitialized) {
                timerLedView.text = totalTimeText.text
            }
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSecs = (ms / 1000).coerceAtLeast(0)
        val hours = totalSecs / 3600
        val mins = (totalSecs % 3600) / 60
        val secs = totalSecs % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    private fun formatTime(ms: Int): String = formatTime(ms.toLong())

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDebugDumpFinished() {
        // Refresh UI state or post status if necessary
    }

    override fun debugDumpState(): String {
        val rep = com.infinifolder.audio.diagnostics.AudioPlaybackDiagnostics.currentReport
        return rep?.formattedSummary() ?: "No active audio diagnostics recorded"
    }

    private fun formatCompactButton(
        btn: Button,
        title: String,
        textSizeSp: Float = 11f,
        padH: Int = 8,
        padV: Int = 3
    ) {
        btn.text = title
        btn.textSize = textSizeSp
        btn.minHeight = 0
        btn.minimumHeight = 0
        btn.minWidth = 0
        btn.minimumWidth = 0
        btn.includeFontPadding = false
        btn.isAllCaps = false
        btn.gravity = Gravity.CENTER
        btn.setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
    }

    private fun updateCastButtonState() {
        val casting = CastManager.isCasting
        val connected = CastManager.hasConnectedSession
        dockedCastBtn?.let {
            it.text = when {
                casting -> "📻 ${CastManager.deviceName?.take(10) ?: "Casting"}"
                connected -> "📡 ${CastManager.deviceName?.take(10) ?: "Ready"}"
                else -> "📡 Cast"
            }
            it.includeFontPadding = false
            it.isAllCaps = false
        }
    }

    private fun launchAudioOutput() = showOutputRoutingDialog()

    private fun showCastDialog() {
        val items = mutableListOf("Google Cast", "Bluetooth and audio output")
        if (CastManager.isCasting) items.add("Disconnect from ${CastManager.deviceName ?: "Cast"}")
        ThemeManager.createDialogBuilder(this)
            .setTitle("Cast and audio output")
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, CastRouteActivity::class.java))
                    1 -> showOutputRoutingDialog()
                    2 -> CastManager.disconnect()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateCastVisualPane() {
        if (!::castTvIndicator.isInitialized) return
        val onTv = CastManager.isCastingVideo
        castTvIndicator.visibility = if (onTv) View.VISIBLE else View.GONE
        fxArtworkView.setRenderingEnabled(!onTv)
        updateOnsetDiagnosticsVisibility()
        if (onTv) {
            fxArtworkView.setAudioMetadata(null)
            visualizerView.isPlaying = false
            castTvIndicator.bringToFront()
            fullscreenVideoButton.bringToFront()
            visualFxEditorOverlayButton.bringToFront()
        }
        if (::winampMainWindowView.isInitialized) {
            winampMainWindowView.visualizerBridge = if (onTv) null else visualizerBridge
        }
    }

    override fun onCastStateChanged(isCasting: Boolean, device: String?) {
        runOnUiThread {
            updateCastButtonState()
            updateCastVisualPane()
            if (CastManager.isCastingVideo && AudioPlayerService.currentService?.currentTrack?.mediaKind == PlaylistMediaKind.VIDEO) {
                visualVideoPlayback?.view?.visibility = View.GONE
                loadingIndicator.visibility = View.GONE
            }
            updateVisualizerCapture(AudioPlayerService.currentService?.audioSessionId ?: 0)
            val playing = if (isCasting) CastManager.isRemotePlaying else (AudioPlayerService.currentService?.isPlaying == true)
            updateProgressAnimation(playing)
            AudioPlayerService.currentService?.let(::updateDisplayedProgress)
            updatePlayPauseButton(playing)
            if (::winampMainWindowView.isInitialized) winampMainWindowView.isPlaying = playing
        }
    }

    override fun onCastPlaybackStateChanged(isPlaying: Boolean) {
        runOnUiThread {
            updateProgressAnimation(isPlaying)
            AudioPlayerService.currentService?.let(::updateDisplayedProgress)
            if (CastManager.isCasting) {
                updateVisualizerCapture(AudioPlayerService.currentService?.audioSessionId ?: 0)
                updatePlayPauseButton(isPlaying)
                if (::winampMainWindowView.isInitialized) {
                    winampMainWindowView.isPlaying = isPlaying
                }
                visualizerView.isPlaying = isPlaying && !CastManager.isCastingVideo
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (isLandscapeVideoFullscreen) exitLandscapeVideoFullscreen() else returnToFileManager()
    }

    override fun onDestroy() {
        fullscreenButtonHandler.removeCallbacks(hideFullscreenButton)
        skinAnimationHost?.close(); skinAnimationHost = null
        activePlaylistUiLoad = 0L
        playlistUiLoadStartedAt = 0L
        playlistUiLoadHandler.removeCallbacks(playlistUiElapsedTicker)
        visualImageAdvanceHandler.removeCallbacks(visualImageAdvanceRunnable)
        visualLoadGeneration.incrementAndGet()
        visualMediaExecutor.shutdownNow()
        visualAnimationCache.values.forEach { (it as? android.graphics.drawable.Animatable)?.stop() }
        visualAnimationCache.clear()
        stopVisualImageAnimation()
        visualBitmapAnimationCache.clear()
        runCatching { visualVideoPlayback?.stop() }
        visualVideoInput?.close()
        visualVideoPlayback?.close()
        visualVideoInput = null
        visualVideoPlayback = null
        directoryCoverExecutor.shutdownNow()
        pendingDirectoryCovers.clear()
        failedDirectoryCovers.clear()
        super.onDestroy()
        stopProgressFrames()
        visualizerBridge?.detach()
        if (CastManager.localVideo === castLocalVideo) CastManager.localVideo = null
        CastManager.removeListener(this)
        AudioPlayerService.removeListener(this)
        ThemeManager.removeListener(this)
        // Back/close only hides the player: the service keeps the track (playing or paused) available
        // from its notification. Finished playback shuts the service down by itself.
    }

    companion object {
        const val ACTION_CAST_VIDEO = "com.infinimedia.action.CAST_VIDEO"
        const val EXTRA_CAST_VIDEO_POSITION = "com.infinimedia.extra.CAST_VIDEO_POSITION"
        const val EXTRA_CAST_VIDEO_PLAYING = "com.infinimedia.extra.CAST_VIDEO_PLAYING"
    }
}
