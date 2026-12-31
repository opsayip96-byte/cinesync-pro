@file:OptIn(UnstableApi::class)

package com.cinesync.pro

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.util.Rational
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import android.Manifest
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Base64
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import com.cinesync.pro.databinding.ActivityMainBinding
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val prefs by lazy { getSharedPreferences("cinesync_pro_prefs", MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newCachedThreadPool()
    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // Identity & Room
    private val myUserId = UUID.randomUUID().toString().take(8)
    private var myDisplayName = "Viewer"
    private var currentRoomCode = ""
    private var currentRoomPassword = ""
    private var roomCrypto: RoomCrypto? = null
    private var lastDecryptWarningMs = 0L
    private var isHost = false
    private var isFullscreen = false

    // VLC Controls & Gesture State
    private var vlcControlsVisible = false
    private var vlcScreenLocked = false
    private var isUserSeeking = false
    private var fullscreenTickerEnabled = true
    private var tickerLaneCounter = 0

    private enum class GestureMode { NONE, BRIGHTNESS, VOLUME, SEEK }
    private var gestureMode = GestureMode.NONE
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var initialBrightness = 0.5f
    private var initialVolume = 0
    private var maxVolume = 15
    private var initialSeekPosMs = 0L
    private var pendingSeekTargetMs = -1L

    // Media Engines
    private var exoPlayer: ExoPlayer? = null
    private var youtubePlayer: YouTubePlayer? = null
    private var youtubeReady = false
    private var pendingYouTubeId: String? = null
    private var pendingYouTubeStartSec: Float = 0f
    private var ytCurrentSecond: Float = 0f
    private var ytIsPlaying: Boolean = false

    // Active Media & Sync State
    private var activeSourceType = SourceType.NONE
    private var activeRawInput = ""
    private var activePlayableUrlOrId = ""
    private var activeLocalUri: Uri? = null
    private var externalSubOriginalUri: Uri? = null
    private var externalSubDelayMs: Long = 0L
    private var latestRemoteState: RoomState? = null
    private var hostSeekEpoch = 0
    private var lastAppliedSeekEpoch = -1
    private var suppressSyncBroadcast = false

    // Voice Recording & Playback State
    private var mediaRecorder: MediaRecorder? = null
    private var isRecordingVoice = false
    private var voiceRecordStartMs = 0L
    private var voiceOutputFile: File? = null
    private var voicePlayer: ExoPlayer? = null

    // Aspect Ratio Modes
    private val aspectModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill",
        AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH to "Wide"
    )
    private var aspectIndex = 0

    // Networking & Chat
    private var syncClient: MqttSyncClient? = null
    private var localMediaServer: LocalMediaServer? = null
    private var cloudflareTunnel: CloudflareTunnelManager? = null
    private var probingLocalMediaRaw: String? = null
    private var guestLocalWaitingRaw: String? = null
    private var guestLastLocalUrls: String = ""
    private var latestPendingLocalState: RoomState? = null
    private var guestUsingLocalCopy: Boolean = false
    private var hostClockOffsetMs: Long = 0L
    private var hasClockOffset: Boolean = false
    private var bestClockRttMs: Long = Long.MAX_VALUE
    private var curtainActive: Boolean = false
    private var curtainGoAtLocalMs: Long = 0L
    private var curtainLastNum: Int = -1
    private var bypassHostLoadHooks: Boolean = false
    private var pendingReplyMsg: ChatMessage? = null
    private var latestGuestDriftMs: Long = 0L
    private var latestSyncStatusLabel: String = "Ready"
    private val upNextQueue = mutableListOf<UpNextItem>()
    private val roomMembers = ConcurrentHashMap<String, MemberPresence>()
    private val typingUsers = ConcurrentHashMap<String, Pair<String, Long>>()
    private var socialListener: SocialNetworkManager.Listener? = null
    private val pickAvatarLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        Toast.makeText(this, "Cropping character portrait...", Toast.LENGTH_SHORT).show()
        Thread {
            val b64 = AvatarPhotoHelper.encodeUriToB64(this, uri)
            runOnUiThread {
                if (b64.isNullOrBlank()) {
                    Toast.makeText(this, "Could not load that image", Toast.LENGTH_SHORT).show()
                } else {
                    SocialStore.updateProfilePhoto(this, b64)
                    SocialNetworkManager.notifyProfileUpdated()
                    refreshSocialTabs()
                    Toast.makeText(this, "Character portrait saved & synced!", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun openAvatarPhotoOptions() {
        val me = SocialStore.getProfile(this)
        if (me.avatarPhotoB64.isBlank()) {
            pickAvatarLauncher.launch("image/*")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Avenger Profile Picture")
            .setItems(arrayOf("Choose New Character Image", "Remove Photo (Use Hero Emblem)")) { _, which ->
                if (which == 0) {
                    pickAvatarLauncher.launch("image/*")
                } else {
                    SocialStore.updateProfilePhoto(this, "")
                    SocialNetworkManager.notifyProfileUpdated()
                    refreshSocialTabs()
                    Toast.makeText(this, "Switched back to hero emblem", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
    private var roomMiniDmDialog: RoomMiniDmDialog? = null
    private var lastAvatarMemberCount: Int = 0
    private var pendingResumePosMs: Long = 0L
    private var pendingResumeDeadlineMs: Long = 0L
    private var lastVaultSavedPosMs: Long = -1L
    private val vaultCheckpointRunnable = object : Runnable {
        override fun run() {
            if (currentRoomCode.isNotBlank()) {
                saveCurrentScreeningProgress(force = false)
                mainHandler.postDelayed(this, 15_000L)
            }
        }
    }
    private val pendingResumeWatcher = object : Runnable {
        override fun run() {
            val target = pendingResumePosMs
            if (target <= 0L || currentRoomCode.isBlank() || System.currentTimeMillis() > pendingResumeDeadlineMs) {
                pendingResumePosMs = 0L
                return
            }
            val p = exoPlayer
            if (p != null && p.playbackState == androidx.media3.common.Player.STATE_READY) {
                val dur = p.duration
                val safeTarget = if (dur > 10_000L) target.coerceIn(0L, dur - 5_000L) else target
                pendingResumePosMs = 0L
                p.seekTo(safeTarget)
                Toast.makeText(this@MainActivity, "⚡ Resumed at ${ScreeningVault.formatTime(safeTarget)}", Toast.LENGTH_SHORT).show()
                return
            }
            mainHandler.postDelayed(this, 400L)
        }
    }
    private var selectedProfileAvatar: String = "🎬" 
    private var isCurrentlyTyping: Boolean = false
    private var lastTypingSentMs: Long = 0L
    private var typingDotStep: Int = 0
    private val stopTypingBroadcastTask = Runnable { broadcastTypingState(false) }
    private val typingAnimTask = object : Runnable {
        override fun run() {
            if (!updateTypingIndicatorUI()) return
            typingDotStep = (typingDotStep + 1) % 3
            mainHandler.postDelayed(this, 420L)
        }
    }
    private var lastResumeSavedAtMs: Long = 0L
    private val presenceTask = object : Runnable {
        override fun run() {
            if (currentRoomCode.isNotBlank() && syncClient != null) {
                broadcastMyPresence()
                mainHandler.postDelayed(this, 5000L)
            }
        }
    }
    private val curtainTickTask = object : Runnable {
        override fun run() {
            if (!curtainActive) return
            val rem = curtainGoAtLocalMs - System.currentTimeMillis()
            if (rem <= 0L) {
                finishCurtainAndPlay()
                return
            }
            val sec = ((rem + 999L) / 1000L).toInt().coerceIn(1, 5)
            if (sec != curtainLastNum) {
                curtainLastNum = sec
                binding.tvCurtainNumber.text = sec.toString()
                binding.tvCurtainNumber.scaleX = 1.45f
                binding.tvCurtainNumber.scaleY = 1.45f
                binding.tvCurtainNumber.animate().scaleX(1f).scaleY(1f).setDuration(260L).start()
            }
            mainHandler.postDelayed(this, 90L)
        }
    }
    private var lastGuestHardSeekAtMs: Long = 0L
    private var lastHostJumpAtMs: Long = 0L
    private var barrierHoldActive: Boolean = false
    private var lastBarrierTriggeredAtMs: Long = 0L
    private val bufferingGuests = ConcurrentHashMap<String, Long>()
    private val barrierReleaseTask = Runnable { releaseHostBufferBarrier() }
    private val timeSyncTask = object : Runnable {
        override fun run() {
            if (!isHost && syncClient != null) {
                sendTimeSyncPing()
                mainHandler.postDelayed(this, 25_000L)
            }
        }
    }
    private val guestLocalRetryTask = Runnable {
        if (!isHost && guestLocalWaitingRaw != null && probingLocalMediaRaw == null) {
            latestPendingLocalState?.let { applyRemoteState(it, forceSeek = true) }
        }
    }
    private lateinit var chatAdapter: ChatAdapter
    private val tickerPalette = listOf(
        "#FF9E2C", "#38BDF8", "#F472B6", "#34D399", "#A78BFA", "#FBBF24"
    )

    private val hideVlcHudRunnable = Runnable { hideVlcControls() }
    private val hideUnlockPillRunnable = Runnable { binding.btnVlcUnlock.visibility = View.GONE }
    private val hideGestureHudRunnable = Runnable { binding.vlcGestureHud.visibility = View.GONE }

    private val vlcProgressUpdater = object : Runnable {
        override fun run() {
            updateVlcProgressUI()
            mainHandler.postDelayed(this, 500L)
        }
    }

    private val voiceTimerUpdater = object : Runnable {
        override fun run() {
            if (isRecordingVoice) {
                val elapsedSec = ((System.currentTimeMillis() - voiceRecordStartMs) / 1000L).toInt()
                binding.tvVoiceTimer.text = String.format(
                    Locale.US, "🔴 Recording %d:%02d", elapsedSec / 60, elapsedSec % 60
                )
                if (elapsedSec >= 30) {
                    stopAndSendVoiceRecording()
                } else {
                    mainHandler.postDelayed(this, 250L)
                }
            }
        }
    }

    // Host sync heartbeat every 2 seconds for ultra-tight lockstep viewing
    private val hostHeartbeat = object : Runnable {
        override fun run() {
            if (isHost && activeSourceType != SourceType.NONE && !barrierHoldActive && !curtainActive) {
                broadcastCurrentState(bumpEpoch = false)
                maybeAutoSaveResumeProgress()
            }
            val playing = when (activeSourceType) {
                SourceType.YOUTUBE -> ytIsPlaying
                else -> exoPlayer?.playWhenReady == true
            }
            mainHandler.postDelayed(this, if (playing) 1500L else 6000L)
        }
    }

    // SAF & Permission Launchers
    private val pickLocalVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}
            loadLocalVideo(uri)
        }
    }

    private val pickExternalSubLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            externalSubOriginalUri = uri
            externalSubDelayMs = 0L
            attachExternalSubtitle(uri, 0L)
        }
    }

    private val pickChatImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) uploadAndSendChatImage(uri)
    }

    private val pickChatVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) uploadAndSendChatVideo(uri)
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startVoiceRecording()
        else Toast.makeText(this, "Microphone permission is required for voice messages", Toast.LENGTH_SHORT).show()
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.cinesync.pro.UpdateChecker.check(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setupEdgeToEdgeInsets()

        myDisplayName = prefs.getString("display_name", "CineFan") ?: "CineFan"
        binding.etDisplayName.setText(myDisplayName)

        setupChatRecycler()
        setupExoPlayer()
        setupYouTubePlayer()
        setupVlcGestures()
        setupClickListeners()
        setupBackNavigation()

        // Purge any legacy v3.2/v3.3 disk session keys so a fresh launch never reopens old rooms
        clearLegacySessionPrefs()

        mainHandler.post(vlcProgressUpdater)
        val openedViaDeepLink = handleDeepLink(intent)
        if (!openedViaDeepLink && savedInstanceState != null) {
            restoreRoomFromInstanceState(savedInstanceState)
        }
    }

    private fun setupEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, windowInsets ->
            val sysBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomInset = maxOf(sysBars.bottom, ime.bottom)

            binding.lobbyContainer.setPadding(
                sysBars.left, sysBars.top, sysBars.right, bottomInset
            )

            if (isFullscreen) {
                binding.roomContainer.setPadding(0, 0, 0, 0)
            } else {
                binding.roomContainer.setPadding(
                    sysBars.left, sysBars.top, sysBars.right, bottomInset
                )
            }
            windowInsets
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isFullscreen && vlcScreenLocked -> showUnlockHint()
                    isFullscreen -> setFullscreenMode(false)
                    currentRoomCode.isNotEmpty() -> moveTaskToBack(true)
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (data.scheme == "cinesync" && data.host == "room") {
            val code = data.pathSegments.firstOrNull()?.uppercase()?.trim()
            val key = data.getQueryParameter("key")?.trim().orEmpty()
            if (!code.isNullOrEmpty()) {
                if (code == currentRoomCode && binding.roomContainer.visibility == View.VISIBLE) {
                    return true
                }
                binding.etRoomCode.setText(code)
                if (key.length >= 4) {
                    binding.etJoinPassword.setText(key)
                    enterRoom(code, key, host = false)
                } else {
                    Toast.makeText(this, "Enter the Room Password to decrypt Room $code", Toast.LENGTH_LONG).show()
                }
                return true
            }
        }
        return false
    }

    override fun onResume() {
        super.onResume()
        if (currentRoomCode.isNotEmpty()) {
            syncClient?.ensureAlive()
            if (!isHost) {
                latestRemoteState?.let { applyRemoteState(it, forceSeek = false) }
            }
            if (isFullscreen) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (currentRoomCode.isNotBlank() && currentRoomPassword.isNotBlank()) {
            val posMs = when (activeSourceType) {
                SourceType.YOUTUBE -> (ytCurrentSecond * 1000f).toLong()
                SourceType.DRIVE, SourceType.DIRECT, SourceType.LOCAL -> exoPlayer?.currentPosition ?: 0L
                SourceType.NONE -> 0L
            }
            val playing = when (activeSourceType) {
                SourceType.YOUTUBE -> ytIsPlaying
                else -> exoPlayer?.playWhenReady == true
            }
            outState.putBoolean("ss_in_room", true)
            outState.putString("ss_room_code", currentRoomCode)
            outState.putString("ss_room_password", currentRoomPassword)
            outState.putBoolean("ss_is_host", isHost)
            outState.putString("ss_source_type", activeSourceType.name)
            outState.putString("ss_media_raw", activeRawInput)
            outState.putLong("ss_pos_ms", posMs)
            outState.putBoolean("ss_was_playing", playing)
        }
        super.onSaveInstanceState(outState)
    }

    private fun setupChatRecycler() {
        chatAdapter = ChatAdapter(
            onPlayVoiceClick = { msg, pos -> toggleVoiceMessagePlayback(msg, pos) },
            onImageClick = { msg -> openChatImageDialog(msg) },
            onVideoClick = { msg -> openChatVideoDialog(msg) },
            onBookmarkClick = { posMs, fmt -> handleBookmarkJump(posMs, fmt) },
            onPollVoteClick = { msg, optIdx -> sendPollVote(msg.msgId, optIdx) },
            onMessageLongClick = { msg -> showMessageActionPicker(msg) },
            onReactionChipClick = { msg, emoji -> sendMessageReaction(msg.msgId, emoji) },
            myUserIdProvider = { myUserId }
        )
        binding.rvChat.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.rvChat.adapter = chatAdapter
    }

    /**
     * Pro butter-smooth ExoPlayer setup:
     * - 120s deep forward buffer + 15s RAM back-buffer (eliminates repeated Drive rebuffering)
     * - Warm OkHttp connection pool for fast Range requests
     * - Async MediaCodec hardware queueing + Jellyfin FFmpeg Dolby/DTS audio decoder
     * - Constant-bitrate seeking + CLOSEST_SYNC for frame-accurate subtitle & video sync
     */
    private fun setupExoPlayer() {
        val okHttp = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectionPool(ConnectionPool(4, 3, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .cookieJar(DriveStreamHelper.cookieJar)
            .addInterceptor(DriveStreamHelper.interceptor)
            .build()

        bgExecutor.execute { try { File(cacheDir, "cinesync_media_cache").deleteRecursively() } catch (_: Exception) {} }
        val httpFactory = OkHttpDataSource.Factory(okHttp)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)

        val baseLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                20_000,   // minBufferMs: smooth 20s cushion
                50_000,   // maxBufferMs: cool-run 50s cap
                650,      // ultra-fast <1s initial start
                1_800     // fast smooth recovery if network dips
            )
            .setBackBuffer(10_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val loadControl = PauseAwareLoadControl.create(baseLoadControl)

        val renderersFactory = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            .forceEnableMediaCodecAsynchronousQueueing()

        exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory).setLoadErrorHandlingPolicy(androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(6)))
            .setLoadControl(loadControl)
            .build().apply {
                setSeekParameters(SeekParameters.CLOSEST_SYNC)
                addListener(object : Player.Listener {
                    override fun onTracksChanged(tracks: Tracks) {
                        updateTrackBadges()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updateVlcPlayPauseIcon()
                        if (isHost && !suppressSyncBroadcast && !barrierHoldActive && activeSourceType != SourceType.YOUTUBE) {
                            broadcastCurrentState(bumpEpoch = false)
                            if (!isPlaying && activeSourceType != SourceType.NONE) {
                                updateSyncPill("⏸ PAUSED • DATA SAVER ON", "#94A3B8")
                            }
                        }
                    }

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int
                    ) {
                        if (isHost && !suppressSyncBroadcast &&
                            reason == Player.DISCONTINUITY_REASON_SEEK &&
                            activeSourceType != SourceType.YOUTUBE
                        ) {
                            broadcastCurrentState(bumpEpoch = true)
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (!isHost && activeSourceType != SourceType.NONE && activeSourceType != SourceType.YOUTUBE) {
                            if (playbackState == Player.STATE_BUFFERING) {
                                latestSyncStatusLabel = "Buffering"
                                sendGuestBufferStatus(true)
                            } else if (playbackState == Player.STATE_READY) {
                                latestSyncStatusLabel = "Synced"
                                sendGuestBufferStatus(false)
                                latestRemoteState?.let { applyRemoteState(it, forceSeek = false) }
                            }
                        }
                        if (isHost && playbackState == Player.STATE_ENDED && !curtainActive) {
                            playNextInQueueIfAvailable()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val hint = if (activeSourceType == SourceType.DRIVE) {
                            DriveStreamHelper.lastErrorHint ?: "Drive stream failed (${error.errorCodeName}). Ensure link is 'Anyone with link' or add a free Drive API key in Settings."
                        } else {
                            "Playback error: ${error.errorCodeName}"
                        }
                        addSystemMessage(hint)
                        Toast.makeText(this@MainActivity, hint, Toast.LENGTH_LONG).show()
                    }
                })
            }

        binding.exoPlayerView.player = exoPlayer

        binding.exoPlayerView.subtitleView?.apply {
            setStyle(
                CaptionStyleCompat(
                    Color.WHITE,
                    Color.parseColor("#88000000"),
                    Color.TRANSPARENT,
                    CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                    Color.BLACK,
                    null
                )
            )
            setFractionalTextSize(0.056f)
        }
    }

    private fun setupYouTubePlayer() {
        lifecycle.addObserver(binding.youtubePlayerView)
        binding.youtubePlayerView.enableAutomaticInitialization = false

        val options = IFramePlayerOptions.Builder(this)
            .controls(1)
            .rel(0)
            .ivLoadPolicy(3)
            .fullscreen(0)
            .build()

        binding.youtubePlayerView.initialize(object : AbstractYouTubePlayerListener() {
            override fun onReady(player: YouTubePlayer) {
                youtubePlayer = player
                youtubeReady = true
                val pending = pendingYouTubeId
                if (pending != null) {
                    player.loadVideo(pending, pendingYouTubeStartSec)
                    pendingYouTubeId = null
                }
            }

            override fun onCurrentSecond(player: YouTubePlayer, second: Float) {
                ytCurrentSecond = second
            }

            override fun onStateChange(
                player: YouTubePlayer,
                state: PlayerConstants.PlayerState
            ) {
                when (state) {
                    PlayerConstants.PlayerState.PLAYING -> {
                        ytIsPlaying = true
                        if (isHost && !suppressSyncBroadcast && activeSourceType == SourceType.YOUTUBE) {
                            broadcastCurrentState(bumpEpoch = false)
                        } else if (!isHost && !suppressSyncBroadcast && activeSourceType == SourceType.YOUTUBE) {
                            // Enforce Host-Only Playback on YouTube
                            val hostPlaying = latestRemoteState?.isPlaying ?: false
                            if (!hostPlaying) {
                                player.pause()
                                Toast.makeText(this@MainActivity, "Only Host can play/pause", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    PlayerConstants.PlayerState.PAUSED -> {
                        ytIsPlaying = false
                        if (isHost && !suppressSyncBroadcast && activeSourceType == SourceType.YOUTUBE) {
                            broadcastCurrentState(bumpEpoch = false)
                        } else if (!isHost && !suppressSyncBroadcast && activeSourceType == SourceType.YOUTUBE) {
                            val hostPlaying = latestRemoteState?.isPlaying ?: false
                            if (hostPlaying) {
                                player.play()
                                Toast.makeText(this@MainActivity, "Only Host can play/pause", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    else -> {}
                }
            }
        }, true, options)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupVlcGestures() {
        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (vlcScreenLocked) {
                        showUnlockHint()
                    } else if (vlcControlsVisible) {
                        hideVlcControls()
                    } else {
                        showVlcControls()
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (vlcScreenLocked) {
                        showUnlockHint()
                        return true
                    }
                    // Host-only seeking (Guests can still watch, adjust brightness/volume/tracks)
                    if (!isHost && activeSourceType != SourceType.LOCAL) {
                        showGestureFeedback("HOST ONLY", "Playback Locked")
                        return true
                    }
                    val width = binding.vlcGestureSurface.width.coerceAtLeast(1)
                    if (e.x < width / 2f) {
                        seekExoRelative(-10_000L)
                        showGestureFeedback("REWIND", "-10s")
                    } else {
                        seekExoRelative(10_000L)
                        showGestureFeedback("FORWARD", "+10s")
                    }
                    return true
                }
            }
        )

        binding.vlcGestureSurface.setOnTouchListener { v, event ->
            gestureDetector.onTouchEvent(event)
            if (vlcScreenLocked) return@setOnTouchListener true

            val width = v.width.coerceAtLeast(1)
            val height = v.height.coerceAtLeast(1)
            val threshold = 28f

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStartX = event.x
                    touchStartY = event.y
                    gestureMode = GestureMode.NONE
                    pendingSeekTargetMs = -1L

                    val lp = window.attributes
                    initialBrightness = if (lp.screenBrightness in 0f..1f) lp.screenBrightness else 0.5f
                    maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    initialVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    initialSeekPosMs = exoPlayer?.currentPosition ?: 0L
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - touchStartX
                    val dy = touchStartY - event.y

                    if (gestureMode == GestureMode.NONE) {
                        if (abs(dx) > threshold && abs(dx) > abs(dy) * 1.3f) {
                            if (isHost || activeSourceType == SourceType.LOCAL) {
                                gestureMode = GestureMode.SEEK
                            } else {
                                showGestureFeedback("HOST ONLY", "Seek Locked")
                            }
                        } else if (abs(dy) > threshold && abs(dy) > abs(dx) * 1.3f) {
                            gestureMode = if (touchStartX < width / 2f) {
                                GestureMode.BRIGHTNESS
                            } else {
                                GestureMode.VOLUME
                            }
                        }
                    }

                    when (gestureMode) {
                        GestureMode.BRIGHTNESS -> {
                            val delta = dy / (height * 0.75f)
                            val newBright = (initialBrightness + delta).coerceIn(0.03f, 1.0f)
                            val lp = window.attributes
                            lp.screenBrightness = newBright
                            window.attributes = lp
                            showGestureFeedback("BRIGHTNESS", "${(newBright * 100).toInt()}%", autoHide = false)
                        }
                        GestureMode.VOLUME -> {
                            val deltaSteps = (dy / (height * 0.75f)) * maxVolume
                            val newVol = (initialVolume + deltaSteps).toInt().coerceIn(0, maxVolume)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
                            val pct = ((newVol.toFloat() / maxVolume) * 100).toInt()
                            showGestureFeedback("VOLUME", "$pct%", autoHide = false)
                        }
                        GestureMode.SEEK -> {
                            val duration = exoPlayer?.duration?.takeIf { it > 0 } ?: return@setOnTouchListener true
                            val deltaMs = ((dx / width) * 90_000f).toLong()
                            pendingSeekTargetMs = (initialSeekPosMs + deltaMs).coerceIn(0L, duration)
                            val sign = if (deltaMs >= 0) "+" else "-"
                            showGestureFeedback(
                                "SEEK ${sign}${abs(deltaMs) / 1000}s",
                                formatTime(pendingSeekTargetMs),
                                autoHide = false
                            )
                        }
                        GestureMode.NONE -> {}
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (gestureMode == GestureMode.SEEK && pendingSeekTargetMs >= 0L) {
                        exoPlayer?.seekTo(pendingSeekTargetMs)
                        if (isHost) broadcastCurrentState(bumpEpoch = true)
                    }
                    if (gestureMode != GestureMode.NONE) {
                        mainHandler.removeCallbacks(hideGestureHudRunnable)
                        mainHandler.postDelayed(hideGestureHudRunnable, 700L)
                    }
                    gestureMode = GestureMode.NONE
                    pendingSeekTargetMs = -1L
                }
            }
            true
        }
    }

    private fun copyTextToClipboard(label: String, value: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, "Copied $label", Toast.LENGTH_SHORT).show()
    }

    private fun showRoomAccessDialog() {
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        fun cardBg(fill: String, stroke: String, r: Int = 14) = GradientDrawable().apply {
            setColor(Color.parseColor(fill))
            setStroke(dp(1), Color.parseColor(stroke))
            cornerRadius = dp(r).toFloat()
        }

        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#0F172A", "#334155", 20)
            setPadding(dp(20), dp(20), dp(20), dp(18))
        }

        val title = TextView(this).apply {
            text = "🔒 Encrypted Cinema Room"
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }
        val subtitle = TextView(this).apply {
            text = "AES-256-GCM active • Tap any button below to copy or share"
            setTextColor(Color.parseColor("#71717A"))
            textSize = 12f
            setPadding(0, dp(4), 0, dp(14))
        }
        root.addView(title)
        root.addView(subtitle)

        fun buildCopyRow(label: String, value: String): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardBg("#1E293B", "#334155", 12)
                setPadding(dp(14), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }

                val col = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(this@MainActivity).apply {
                        text = label.uppercase()
                        setTextColor(Color.parseColor("#71717A"))
                        textSize = 10f
                        setTypeface(null, Typeface.BOLD)
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = value
                        setTextColor(Color.WHITE)
                        textSize = 16f
                        typeface = Typeface.MONOSPACE
                        setTextIsSelectable(true)
                    })
                }
                val copyBtn = TextView(this@MainActivity).apply {
                    text = "Copy"
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    background = cardBg("#2563EB", "#3B82F6", 10)
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    setOnClickListener { copyTextToClipboard(label, value) }
                }
                addView(col)
                addView(copyBtn)
            }
        }

        root.addView(buildCopyRow("Room Code", currentRoomCode))
        root.addView(buildCopyRow("Room Password", currentRoomPassword))

        val encodedKey = Uri.encode(currentRoomPassword)
        val fullInvite = "Join my CineSync Pro Watch Party!\nRoom Code: $currentRoomCode\nPassword: $currentRoomPassword\nDirect Link: cinesync://room/$currentRoomCode?key=$encodedKey"

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }

            addView(TextView(this@MainActivity).apply {
                text = "Copy Both"
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                background = cardBg("#1E293B", "#475569", 12)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
                setOnClickListener {
                    copyTextToClipboard("Room Code & Password", "Room Code: $currentRoomCode\nPassword: $currentRoomPassword")
                }
            })

            addView(TextView(this@MainActivity).apply {
                text = "Share Invite"
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                background = cardBg("#EA580C", "#F97316", 12)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    dialog.dismiss()
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, fullInvite)
                    }
                    startActivity(Intent.createChooser(intent, "Invite Friends"))
                }
            })
        }
        root.addView(btnRow)

        val closeBtn = TextView(this).apply {
            text = "Close"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setPadding(dp(10), dp(12), dp(10), dp(4))
            setOnClickListener { dialog.dismiss() }
        }
        root.addView(closeBtn)

        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.90).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    private fun applyHostPermissionUI() {
        val guestSynced = !isHost && activeSourceType == SourceType.LOCAL && (guestUsingLocalCopy || activeLocalUri == null)
        val canControlPlayback = isHost || (activeSourceType == SourceType.LOCAL && !guestSynced)
        binding.vlcHostTransportBar.visibility = if (canControlPlayback) View.VISIBLE else View.GONE
        binding.tvGuestPlaybackNotice.visibility = if (canControlPlayback) View.GONE else View.VISIBLE
        binding.vlcSeekBar.isEnabled = canControlPlayback
        binding.mediaUrlBar.visibility = if (isHost) View.VISIBLE else View.GONE
        binding.btnQueue.visibility = if (isHost) View.VISIBLE else View.GONE

        if (!isHost && activeSourceType == SourceType.NONE) {
            binding.tvStageStatusTitle.text = "WAITING FOR HOST"
            binding.tvStageStatusHint.text = "As soon as the Host plays a movie,\nit will stream & sync automatically here."
        } else if (!isHost && activeSourceType == SourceType.LOCAL && guestLocalWaitingRaw != null) {
            // Keep tunnel/connecting status visible
        } else {
            binding.tvStageStatusTitle.text = "naanam ondo ninak"
            binding.tvStageStatusHint.text = "Paste a YouTube or Google Drive movie link below,\nor pick a local video file to watch."
        }
    }

    private fun showVlcControls() {
        if (activeSourceType == SourceType.YOUTUBE || activeSourceType == SourceType.NONE) return
        vlcControlsVisible = true
        binding.vlcControlsOverlay.visibility = View.VISIBLE
        binding.btnVlcBack.visibility = if (isFullscreen) View.VISIBLE else View.GONE
        binding.vlcFullscreenEmojiBar.visibility = if (isFullscreen) View.VISIBLE else View.GONE
        applyHostPermissionUI()
        updateVlcPlayPauseIcon()
        updateVlcProgressUI()
        scheduleVlcAutoHide()
    }

    private fun hideVlcControls() {
        vlcControlsVisible = false
        binding.vlcControlsOverlay.visibility = View.GONE
        mainHandler.removeCallbacks(hideVlcHudRunnable)
    }

    private fun scheduleVlcAutoHide() {
        mainHandler.removeCallbacks(hideVlcHudRunnable)
        mainHandler.postDelayed(hideVlcHudRunnable, 3800L)
    }

    private fun showUnlockHint() {
        binding.btnVlcUnlock.visibility = View.VISIBLE
        mainHandler.removeCallbacks(hideUnlockPillRunnable)
        mainHandler.postDelayed(hideUnlockPillRunnable, 2500L)
    }

    private fun showGestureFeedback(title: String, value: String, autoHide: Boolean = true) {
        binding.tvGestureTitle.text = title
        binding.tvGestureValue.text = value
        binding.vlcGestureHud.visibility = View.VISIBLE
        mainHandler.removeCallbacks(hideGestureHudRunnable)
        if (autoHide) {
            mainHandler.postDelayed(hideGestureHudRunnable, 900L)
        }
    }

    private fun seekExoRelative(deltaMs: Long) {
        if (!isHost && activeSourceType != SourceType.LOCAL) return
        val player = exoPlayer ?: return
        val dur = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = (player.currentPosition + deltaMs).coerceIn(0L, dur)
        player.seekTo(target)
        if (isHost) broadcastCurrentState(bumpEpoch = true)
        updateVlcProgressUI()
    }

    private fun updateVlcPlayPauseIcon() {
        val playing = exoPlayer?.isPlaying == true
        binding.btnVlcPlayPause.text = if (playing) "⏸" else "▶"
    }

    private fun updateVlcProgressUI() {
        val player = exoPlayer ?: return
        if (activeSourceType == SourceType.YOUTUBE || activeSourceType == SourceType.NONE) return
        val dur = player.duration.takeIf { it > 0 } ?: return
        val pos = player.currentPosition.coerceIn(0L, dur)
        val buf = player.bufferedPosition.coerceIn(0L, dur)

        if (!isUserSeeking) {
            binding.vlcSeekBar.progress = ((pos * 1000L) / dur).toInt()
            binding.vlcSeekBar.secondaryProgress = ((buf * 1000L) / dur).toInt()
            binding.tvVlcCurrentTime.text = formatTime(pos)
        }
        binding.tvVlcDuration.text = formatTime(dur)
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun setupClickListeners() {
        binding.btnLobbySettings.setOnClickListener { showSettingsDialog() }

        binding.btnCreateRoom.setOnClickListener {
            saveDisplayName()
            val customPass = binding.etCreatePassword.text.toString().trim()
            val password = if (customPass.isEmpty()) {
                generateRoomPassword()
            } else if (customPass.length < 4) {
                Toast.makeText(this, "Password must be at least 4 characters (or leave blank)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            } else {
                customPass
            }
            enterRoom(generateRoomCode(), password, host = true)
        }

        binding.btnJoinRoom.setOnClickListener {
            saveDisplayName()
            val code = binding.etRoomCode.text.toString().trim().uppercase()
            val pass = binding.etJoinPassword.text.toString().trim()
            if (code.length < 4) {
                Toast.makeText(this, "Enter a valid room code", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (pass.length < 4) {
                Toast.makeText(this, "Enter the Room Password (AES-256 key)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startVerifiedPortalJoin(code, pass)
        }

        binding.btnLeaveRoom.setOnClickListener { leaveRoom() }

        binding.tvRoomTitle.setOnClickListener { showRoomAccessDialog() }
        binding.btnShareInvite.setOnClickListener { showRoomAccessDialog() }
        binding.btnRoster.setOnClickListener { showSyncRadarDialog() }
        binding.btnQueue.setOnClickListener { showUpNextQueueDialog() }
        binding.btnPip.setOnClickListener { enterCinemaPip() }
        binding.btnBookmark.setOnClickListener { showCreateBookmarkDialog() }
        binding.btnCreatePoll.setOnClickListener { showCreatePollDialog() }
        binding.btnCancelReply.setOnClickListener { clearPendingReply() }
        setupChatSwipeToReply()
        setupExtraFullscreenReactions()
        applyPremiumChatTheme()
        applyUltraBlackRoomChat()
        installImmersiveFullscreenGuard()
        setupTypingIndicator()
        setupPremiumLobby()
        setupSocialSuite()

        binding.btnLoadMedia.setOnClickListener {
            if (!isHost) {
                Toast.makeText(this, "Only the Host can load movies for the room", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val raw = binding.etMediaUrl.text.toString().trim()
            val apiKey = prefs.getString("drive_api_key", "") ?: ""
            val resolved = MediaResolver.resolve(raw, apiKey)
            if (resolved == null) {
                Toast.makeText(
                    this,
                    "Paste a valid YouTube, Google Drive, or MP4/MKV/M3U8 link",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            loadMedia(resolved, startPosMs = 0L, autoPlay = true, shouldBroadcast = true)
        }

        binding.btnPickLocalVideo.setOnClickListener {
            pickLocalVideoLauncher.launch(arrayOf("video/*", "application/octet-stream"))
        }

        // Independent Audio & Subtitle pickers — freely usable by BOTH Host and Guests
        val openAudio = View.OnClickListener {
            scheduleVlcAutoHide()
            if (activeSourceType == SourceType.YOUTUBE) {
                Toast.makeText(this, "Use YouTube's gear icon for YouTube audio tracks", Toast.LENGTH_SHORT).show()
                return@OnClickListener
            }
            exoPlayer?.let { TrackManager.showAudioTrackSheet(this, it) }
        }

        val openSubs = View.OnClickListener {
            scheduleVlcAutoHide()
            if (activeSourceType == SourceType.YOUTUBE) {
                Toast.makeText(this, "Use YouTube's CC icon for YouTube captions", Toast.LENGTH_SHORT).show()
                return@OnClickListener
            }
            exoPlayer?.let { player ->
                TrackManager.showSubtitleTrackSheet(
                    context = this,
                    player = player,
                    hasExternalSub = externalSubOriginalUri != null,
                    currentSubDelayMs = externalSubDelayMs,
                    onSubSizeSelected = { fraction ->
                        binding.exoPlayerView.subtitleView?.setFractionalTextSize(fraction)
                    },
                    onSubDelayAdjusted = { newDelayMs ->
                        externalSubDelayMs = newDelayMs
                        externalSubOriginalUri?.let { uri ->
                            attachExternalSubtitle(uri, newDelayMs)
                        }
                    },
                    onLoadExternalSubtitle = {
                        pickExternalSubLauncher.launch(
                            arrayOf("text/*", "application/x-subrip", "application/octet-stream")
                        )
                    }
                )
            }
        }

        val syncAction = View.OnClickListener {
            scheduleVlcAutoHide()
            if (isHost) {
                broadcastCurrentState(bumpEpoch = true)
                addSystemMessage("Synced everyone to your exact frame.")
                Toast.makeText(this, "Synced room to your timestamp", Toast.LENGTH_SHORT).show()
            } else {
                val state = latestRemoteState
                if (state != null) {
                    applyRemoteState(state, forceSeek = true)
                    addSystemMessage("Force-synced to Host.")
                } else {
                    Toast.makeText(this, "Waiting for Host playback state...", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val cycleAspect = View.OnClickListener {
            scheduleVlcAutoHide()
            aspectIndex = (aspectIndex + 1) % aspectModes.size
            val (mode, label) = aspectModes[aspectIndex]
            binding.exoPlayerView.resizeMode = mode
            binding.btnAspect.text = label
            binding.btnVlcAspect.text = label
            showGestureFeedback("ASPECT RATIO", label)
        }

        binding.btnAudioTracks.setOnClickListener(openAudio)
        binding.btnVlcAudio.setOnClickListener(openAudio)
        binding.btnSubtitleTracks.setOnClickListener(openSubs)
        binding.btnVlcSubs.setOnClickListener(openSubs)
        binding.btnSyncNow.setOnClickListener(syncAction)
        binding.btnVlcSync.setOnClickListener(syncAction)
        binding.btnAspect.setOnClickListener(cycleAspect)
        binding.btnVlcAspect.setOnClickListener(cycleAspect)

        // Strict Host-only VLC Transport Controls
        binding.btnVlcPlayPause.setOnClickListener {
            if (!isHost && activeSourceType != SourceType.LOCAL) {
                Toast.makeText(this, "Only Host can pause or resume", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val player = exoPlayer ?: return@setOnClickListener
            if (player.isPlaying) player.pause() else player.play()
            updateVlcPlayPauseIcon()
            scheduleVlcAutoHide()
        }

        binding.btnVlcRew10.setOnClickListener {
            seekExoRelative(-10_000L)
            scheduleVlcAutoHide()
        }

        binding.btnVlcFwd10.setOnClickListener {
            seekExoRelative(10_000L)
            scheduleVlcAutoHide()
        }

        binding.btnVlcBack.setOnClickListener { setFullscreenMode(false) }
        binding.btnYtExitFullscreen.setOnClickListener { setFullscreenMode(false) }
        binding.btnFullscreen.setOnClickListener { setFullscreenMode(true) }
        binding.btnVlcFullscreen.setOnClickListener { setFullscreenMode(!isFullscreen) }

        binding.btnVlcLock.setOnClickListener {
            vlcScreenLocked = true
            hideVlcControls()
            showUnlockHint()
        }

        binding.btnVlcUnlock.setOnClickListener {
            vlcScreenLocked = false
            binding.btnVlcUnlock.visibility = View.GONE
            showVlcControls()
        }

        binding.btnVlcToggleTicker.setOnClickListener {
            fullscreenTickerEnabled = !fullscreenTickerEnabled
            binding.btnVlcToggleTicker.text = if (fullscreenTickerEnabled) "Chat: ON" else "Chat: OFF"
            binding.btnVlcToggleTicker.setTextColor(
                Color.parseColor(if (fullscreenTickerEnabled) "#22C55E" else "#94A3B8")
            )
            if (!fullscreenTickerEnabled) binding.marqueeOverlay.removeAllViews()
            scheduleVlcAutoHide()
        }

        binding.vlcSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && (isHost || activeSourceType == SourceType.LOCAL)) {
                    val dur = exoPlayer?.duration?.takeIf { it > 0 } ?: return
                    binding.tvVlcCurrentTime.text = formatTime((dur * progress) / 1000L)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                if (!isHost && activeSourceType != SourceType.LOCAL) return
                isUserSeeking = true
                mainHandler.removeCallbacks(hideVlcHudRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!isHost && activeSourceType != SourceType.LOCAL) return
                isUserSeeking = false
                val dur = exoPlayer?.duration?.takeIf { it > 0 } ?: return
                val target = (dur * (seekBar?.progress ?: 0)) / 1000L
                exoPlayer?.seekTo(target)
                if (isHost) broadcastCurrentState(bumpEpoch = true)
                scheduleVlcAutoHide()
            }
        })

        // Portrait + Fullscreen VLC + Fullscreen YouTube Emojis
        fun bindEmoji(view: View, emoji: String) {
            view.setOnClickListener {
                sendReaction(emoji)
                if (vlcControlsVisible) scheduleVlcAutoHide()
            }
        }
        bindEmoji(binding.reactFire, "🔥")
        bindEmoji(binding.reactLaugh, "😂")
        bindEmoji(binding.reactShock, "😱")
        bindEmoji(binding.reactHeart, "❤️")
        bindEmoji(binding.reactClap, "👏")

        bindEmoji(binding.fsReactFire, "🔥")
        bindEmoji(binding.fsReactLaugh, "😂")
        bindEmoji(binding.fsReactShock, "😱")
        bindEmoji(binding.fsReactHeart, "❤️")
        bindEmoji(binding.fsReactClap, "👏")

        bindEmoji(binding.ytReactFire, "🔥")
        bindEmoji(binding.ytReactLaugh, "😂")
        bindEmoji(binding.ytReactShock, "😱")
        bindEmoji(binding.ytReactHeart, "❤️")
        bindEmoji(binding.ytReactClap, "👏")

        // Rich Chat: Text + Photo/Video Attach + Voice Message Mic
        binding.btnSendChat.setOnClickListener { sendChatMessage() }
        binding.etChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendChatMessage()
                true
            } else false
        }

        binding.btnAttachMedia.setOnClickListener {
            val choices = arrayOf("📷 Send Photo", "🎬 Send Video Clip (max 25 MB)")
            AlertDialog.Builder(this)
                .setTitle("Share in Room Chat")
                .setItems(choices) { _, which ->
                    if (which == 0) pickChatImageLauncher.launch(arrayOf("image/*"))
                    else pickChatVideoLauncher.launch(arrayOf("video/*"))
                }
                .show()
        }

        binding.btnVoiceMic.setOnClickListener {
            if (isRecordingVoice) {
                stopAndSendVoiceRecording()
            } else {
                val hasMic = ContextCompat.checkSelfPermission(
                    this, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (hasMic) startVoiceRecording()
                else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        binding.btnCancelVoice.setOnClickListener { cancelVoiceRecording() }
        binding.btnSendVoiceNow.setOnClickListener { stopAndSendVoiceRecording() }
    }

    // ===================== VOICE RECORDING & PLAYBACK =====================

    private fun startVoiceRecording() {
        try {
            val out = File(cacheDir, "voice_${System.currentTimeMillis()}.m4a")
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(32000)
                setOutputFile(out.absolutePath)
                prepare()
                start()
            }
            mediaRecorder = rec
            voiceOutputFile = out
            isRecordingVoice = true
            voiceRecordStartMs = System.currentTimeMillis()
            binding.voiceRecordingBar.visibility = View.VISIBLE
            binding.btnVoiceMic.text = "⏹"
            mainHandler.post(voiceTimerUpdater)
        } catch (e: Exception) {
            Toast.makeText(this, "Mic error: ${e.message}", Toast.LENGTH_SHORT).show()
            cancelVoiceRecording()
        }
    }

    private fun cancelVoiceRecording() {
        isRecordingVoice = false
        mainHandler.removeCallbacks(voiceTimerUpdater)
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {}
        try {
            mediaRecorder?.release()
        } catch (_: Exception) {}
        mediaRecorder = null
        voiceOutputFile?.delete()
        voiceOutputFile = null
        binding.voiceRecordingBar.visibility = View.GONE
        binding.btnVoiceMic.text = "🎤"
    }

    private fun stopAndSendVoiceRecording() {
        if (!isRecordingVoice) return
        isRecordingVoice = false
        mainHandler.removeCallbacks(voiceTimerUpdater)
        val durationSec = ((System.currentTimeMillis() - voiceRecordStartMs) / 1000L).toInt().coerceAtLeast(1)
        val file = voiceOutputFile
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {}
        try {
            mediaRecorder?.release()
        } catch (_: Exception) {}
        mediaRecorder = null
        binding.voiceRecordingBar.visibility = View.GONE
        binding.btnVoiceMic.text = "🎤"

        if (file == null || !file.exists() || file.length() < 400L) {
            Toast.makeText(this, "Voice recording too short", Toast.LENGTH_SHORT).show()
            return
        }

        val durLabel = String.format(Locale.US, "%d:%02d", durationSec / 60, durationSec % 60)
        showUploadStatus("Sending voice message ($durLabel)...")
        bgExecutor.execute {
            val url = ChatMediaUploader.encodeVoiceInlineOrUpload(file)
            runOnUiThread {
                hideUploadStatus()
                if (url == null) {
                    Toast.makeText(this, "Failed to send voice note", Toast.LENGTH_SHORT).show()
                } else {
                    val msg = ChatMessage(
                        senderId = myUserId,
                        senderName = myDisplayName,
                        isHost = isHost,
                        text = "Voice message ($durLabel)",
                        timestampMs = System.currentTimeMillis(),
                        mediaType = "VOICE",
                        mediaUrl = url,
                        mediaMeta = durLabel
                    )
                    syncClient?.publishChat(msg.toJson())
                }
            }
        }
    }

    private fun toggleVoiceMessagePlayback(msg: ChatMessage, position: Int) {
        if (chatAdapter.playingVoiceIndex == position) {
            stopVoicePlayer()
            return
        }
        stopVoicePlayer()
        chatAdapter.playingVoiceIndex = position

        // Temporarily lower movie audio so the voice note is crystal clear
        exoPlayer?.volume = 0.15f

        bgExecutor.execute {
            try {
                val mediaUri: Uri = if (msg.mediaUrl.startsWith("b64://")) {
                    val raw = Base64.decode(msg.mediaUrl.substringAfter(";"), Base64.DEFAULT)
                    val tmp = File(cacheDir, "play_voice_${System.currentTimeMillis()}.m4a")
                    tmp.writeBytes(raw)
                    Uri.fromFile(tmp)
                } else {
                    Uri.parse(msg.mediaUrl)
                }

                runOnUiThread {
                    val okHttp = OkHttpClient.Builder()
                        .followRedirects(true)
                        .followSslRedirects(true)
                        .addInterceptor { chain ->
                            chain.proceed(
                                chain.request().newBuilder()
                                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Chrome/131.0")
                                    .build()
                            )
                        }
                        .build()
                    val dsFactory = DefaultDataSource.Factory(this, OkHttpDataSource.Factory(okHttp))
                    val renderers = DefaultRenderersFactory(this)
                        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

                    val vp = ExoPlayer.Builder(this, renderers)
                        .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
                        .build()

                    vp.addListener(object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_ENDED) {
                                stopVoicePlayer()
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            stopVoicePlayer()
                            Toast.makeText(
                                this@MainActivity,
                                "Voice error: ${error.errorCodeName}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    })
                    voicePlayer = vp
                    vp.setMediaItem(MediaItem.fromUri(mediaUri))
                    vp.prepare()
                    vp.playWhenReady = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    stopVoicePlayer()
                    Toast.makeText(this, "Voice playback failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun stopVoicePlayer() {
        try {
            voicePlayer?.stop()
        } catch (_: Exception) {}
        try {
            voicePlayer?.release()
        } catch (_: Exception) {}
        voicePlayer = null
        exoPlayer?.volume = 1.0f
        chatAdapter.playingVoiceIndex = -1
    }

    // ===================== CHAT PHOTO & VIDEO SHARING =====================

    private fun uploadAndSendChatImage(uri: Uri) {
        showUploadStatus("Compressing & sending photo...")
        bgExecutor.execute {
            val url = ChatMediaUploader.encodeImageInline(this, uri)

            runOnUiThread {
                hideUploadStatus()
                if (url == null) {
                    Toast.makeText(this, "Photo upload failed", Toast.LENGTH_SHORT).show()
                } else {
                    val msg = ChatMessage(
                        senderId = myUserId,
                        senderName = myDisplayName,
                        isHost = isHost,
                        text = "",
                        timestampMs = System.currentTimeMillis(),
                        mediaType = "IMAGE",
                        mediaUrl = url,
                        mediaMeta = "Photo"
                    )
                    syncClient?.publishChat(msg.toJson())
                }
            }
        }
    }

    private fun uploadAndSendChatVideo(uri: Uri) {
        val crypto = roomCrypto ?: return
        showUploadStatus("🔒 Encrypting & uploading video clip (max 25 MB)...")
        bgExecutor.execute {
            val maxBytes = 25L * 1024L * 1024L
            val vid = ChatMediaUploader.copyUriToCache(this, uri, "mp4", maxBytes)
            if (vid == null) {
                runOnUiThread {
                    hideUploadStatus()
                    Toast.makeText(this, "Video must be 25 MB or smaller for room chat", Toast.LENGTH_LONG).show()
                }
                return@execute
            }
            val mbLabel = String.format(Locale.US, "%.1f MB • 🔒", vid.length() / (1024f * 1024f))
            val encFile = File(cacheDir, "enc_vid_${System.currentTimeMillis()}.bin")
            val encryptedOk = crypto.encryptFile(vid, encFile)
            vid.delete()

            val url = if (encryptedOk) {
                ChatMediaUploader.uploadVideoOrLargeFile(encFile, "application/octet-stream")
            } else null
            encFile.delete()

            runOnUiThread {
                hideUploadStatus()
                if (url == null) {
                    Toast.makeText(this, "Encrypted video upload failed. Check internet connection.", Toast.LENGTH_SHORT).show()
                } else {
                    val msg = ChatMessage(
                        senderId = myUserId,
                        senderName = myDisplayName,
                        isHost = isHost,
                        text = "",
                        timestampMs = System.currentTimeMillis(),
                        mediaType = "VIDEO",
                        mediaUrl = "encv://$url",
                        mediaMeta = mbLabel
                    )
                    syncClient?.publishChat(msg.toJson())
                }
            }
        }
    }

    private fun openChatImageDialog(msg: ChatMessage) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val iv = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { dialog.dismiss() }
        }
        dialog.setContentView(iv)
        dialog.show()

        bgExecutor.execute {
            val bmp = try {
                if (msg.mediaUrl.startsWith("b64://")) {
                    val b = Base64.decode(msg.mediaUrl.substringAfter(";"), Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(b, 0, b.size)
                } else {
                    val client = OkHttpClient()
                    client.newCall(Request.Builder().url(msg.mediaUrl).header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Chrome/131.0").build()).execute().use { r ->
                        r.body?.bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    }
                }
            } catch (_: Exception) {
                null
            }
            runOnUiThread { if (bmp != null) iv.setImageBitmap(bmp) }
        }
    }

    private fun openChatVideoDialog(msg: ChatMessage) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val container = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val popupHttp = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Chrome/131.0")
                        .build()
                )
            }
            .build()
        val popupDs = DefaultDataSource.Factory(this, OkHttpDataSource.Factory(popupHttp))
        val popupPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(popupDs))
            .build()
        val pv = PlayerView(this).apply {
            player = popupPlayer
            useController = true
        }
        val closeBtn = TextView(this).apply {
            text = "✕ Close"
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_status_pill)
            setPadding(30, 14, 30, 14)
            setOnClickListener { dialog.dismiss() }
        }
        container.addView(
            pv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        container.addView(
            closeBtn,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { setMargins(24, 36, 24, 24) }
        )
        val statusLabel = TextView(this).apply {
            text = "🔓 Decrypting video..."
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundResource(R.drawable.bg_status_pill)
            setPadding(36, 18, 36, 18)
            visibility = View.GONE
        }
        container.addView(
            statusLabel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        var tempDecFile: File? = null
        dialog.setContentView(container)
        dialog.setOnDismissListener {
            popupPlayer.release()
            tempDecFile?.delete()
        }
        dialog.show()

        if (msg.mediaUrl.startsWith("encv://")) {
            val remoteUrl = msg.mediaUrl.removePrefix("encv://")
            val crypto = roomCrypto
            if (crypto == null) {
                dialog.dismiss()
                return
            }
            statusLabel.visibility = View.VISIBLE
            bgExecutor.execute {
                val encTmp = File(cacheDir, "dl_enc_${System.currentTimeMillis()}.bin")
                val decTmp = File(cacheDir, "dec_vid_${System.currentTimeMillis()}.mp4")
                val ok = try {
                    val req = Request.Builder().url(remoteUrl).build()
                    popupHttp.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) false
                        else {
                            val bodyStream = resp.body?.byteStream() ?: return@use false
                            FileOutputStream(encTmp).use { out -> bodyStream.copyTo(out) }
                            crypto.decryptFile(encTmp, decTmp)
                        }
                    }
                } catch (_: Exception) {
                    false
                } finally {
                    encTmp.delete()
                }
                runOnUiThread {
                    if (!dialog.isShowing) {
                        decTmp.delete()
                        return@runOnUiThread
                    }
                    statusLabel.visibility = View.GONE
                    if (ok && decTmp.exists()) {
                        tempDecFile = decTmp
                        popupPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(decTmp)))
                        popupPlayer.prepare()
                        popupPlayer.playWhenReady = true
                    } else {
                        decTmp.delete()
                        Toast.makeText(this, "Failed to decrypt video clip", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    }
                }
            }
        } else {
            popupPlayer.setMediaItem(MediaItem.fromUri(msg.mediaUrl))
            popupPlayer.prepare()
            popupPlayer.playWhenReady = true
        }
    }

    private fun showUploadStatus(label: String) {
        binding.tvUploadProgress.text = label
        binding.tvUploadProgress.visibility = View.VISIBLE
    }

    private fun hideUploadStatus() {
        binding.tvUploadProgress.visibility = View.GONE
    }

    // ===================== ROOM & SYNC ENGINE =====================

    private fun enterRoom(code: String, password: String, host: Boolean) {
        SocialNetworkManager.setCinemaStatus("Watching")
        applyCrispVideoWindowMode(true)
        startVaultCheckpoints()
        scheduleRoomAvatarSync()
        applyPremiumRoomChrome(AvengersTheme.forAvatar(SocialStore.getProfile(this).avatarEmoji))
        applyCleanFullscreenOverlay()
        currentRoomCode = code
        currentRoomPassword = password
        val crypto = RoomCrypto(code, password)
        roomCrypto = crypto
        isHost = host
        hostSeekEpoch = 0
        lastAppliedSeekEpoch = -1
        lastDecryptWarningMs = 0L
        chatAdapter.clear()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        RoomKeepAliveService.start(this, code, host)

        if (!pendingPortalJoin) {
            binding.lobbyContainer.visibility = View.GONE
            binding.roomContainer.visibility = View.VISIBLE
        }
        binding.tvRoomTitle.text = "🔒 $code • ${if (host) "HOST" else "GUEST"}"
        updateSyncPill("Connecting AES-256 E2EE Sync...", "#F59E0B")
        applyHostPermissionUI()
        ViewCompat.requestApplyInsets(binding.rootContainer)

        syncClient?.stop()
        syncClient = MqttSyncClient(
            crypto = crypto,
            onConnected = {
                runOnUiThread {
                    updateSyncPill("🔒 AES-256 E2EE • CONNECTED", "#22C55E")
                    scheduleVerifiedPortalReveal()
                    addSystemMessage("🔒 Room $code Encrypted • Tap header to copy Code & Password")
                    val joinNotice = ChatMessage(
                        senderId = myUserId,
                        senderName = myDisplayName,
                        isHost = isHost,
                        text = "✨ $myDisplayName joined • Nanniyunde!",
                        timestampMs = System.currentTimeMillis(),
                        isSystem = true
                    )
                    syncClient?.publishChat(joinNotice.toJson())
                }
            },
            onDisconnected = { reason ->
                runOnUiThread { updateSyncPill("Reconnecting ($reason)...", "#F59E0B") }
            },
            onDecryptFailed = {
                if (pendingPortalJoin) {
                    lastDecryptWarningMs = System.currentTimeMillis()
                    runOnUiThread { abortPortalJoin("🔒 Wrong Room Password — portal cannot open!") }
                }
                val now = System.currentTimeMillis()
                if (now - lastDecryptWarningMs > 5000L) {
                    lastDecryptWarningMs = now
                    runOnUiThread {
                        updateSyncPill("🔒 WRONG ROOM PASSWORD", "#EF4444")
                        addSystemMessage("🔒 Decryption failed! Exit and re-join with the exact Room Password from the Host.")
                        Toast.makeText(this, "Wrong Room Password — cannot decrypt room!", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onStateReceived = { json ->
                val state = RoomState.fromJson(json) ?: return@MqttSyncClient
                if (state.hostId == myUserId) return@MqttSyncClient
                latestRemoteState = state
                runOnUiThread { applyRemoteState(state, forceSeek = false) }
            },
            onChatReceived = { json ->
                val msg = ChatMessage.fromJson(json) ?: return@MqttSyncClient
                runOnUiThread {
                    if (typingUsers.remove(msg.senderId) != null) updateTypingIndicatorUI()
                    val nearBottom = !binding.rvChat.canScrollVertically(1) || msg.senderId == myUserId || chatAdapter.itemCount < 3
                    chatAdapter.addMessage(msg)
                    if (nearBottom) {
                        binding.rvChat.post { if (chatAdapter.itemCount > 0) binding.rvChat.smoothScrollToPosition(chatAdapter.itemCount - 1) }
                        binding.btnJumpLatestChat.visibility = View.GONE
                    } else {
                        binding.btnJumpLatestChat.visibility = View.VISIBLE
                    }
                    if (msg.isSystem) {
                        if (msg.text.contains("Nanniyunde", ignoreCase = true)) {
                            binding.chatEffectsOverlay.trigger(ChatEffectsOverlay.EffectType.WELCOME)
                        }
                    } else {
                        ChatEffectsOverlay.detectEffect(msg.text)?.let { fx ->
                            binding.chatEffectsOverlay.trigger(fx)
                        }
                    }
                    if (isFullscreen && fullscreenTickerEnabled && !msg.isSystem) {
                        spawnFullscreenMarqueeMessage(msg)
                    }
                }
            },
            onReactionReceived = { emoji ->
                runOnUiThread { spawnFloatingReaction(emoji) }
            },
            onCtrlReceived = { json -> handleCtrlMessage(json) }
        ).also { it.start() }

        mainHandler.removeCallbacks(hostHeartbeat)
        mainHandler.removeCallbacks(timeSyncTask)
        hasClockOffset = false
        hostClockOffsetMs = 0L
        bestClockRttMs = Long.MAX_VALUE
        bufferingGuests.clear()
        roomMembers.clear()
        upNextQueue.clear()
        updateQueueBadge()
        mainHandler.removeCallbacks(presenceTask)
        mainHandler.postDelayed(presenceTask, 900L)
        if (isHost) {
            mainHandler.postDelayed(hostHeartbeat, 1500L)
            prewarmHostLocalTunnel()
        } else {
            mainHandler.postDelayed({ sendTimeSyncPing() }, 350L)
            mainHandler.postDelayed({ sendTimeSyncPing() }, 1100L)
            mainHandler.postDelayed(timeSyncTask, 2100L)
        }
    }

    private fun leaveRoom() {
        RoomKeepAliveService.stop(this)
        currentRoomCode = ""
        currentRoomPassword = ""
        roomCrypto = null
        clearTempMediaCache()
        setFullscreenMode(false)
        cancelVoiceRecording()
        stopVoicePlayer()
        mainHandler.removeCallbacks(hostHeartbeat)
        mainHandler.removeCallbacks(timeSyncTask)
        mainHandler.removeCallbacks(guestLocalRetryTask)
        saveCurrentResumeProgress()
        sendLeavePresence()
        stopVaultCheckpointsAndSave()
        applyCrispVideoWindowMode(false)
        SocialNetworkManager.setCinemaStatus("Online")
        refreshContinueScreeningCard()
        broadcastTypingState(false)
        typingUsers.clear()
        mainHandler.removeCallbacks(stopTypingBroadcastTask)
        mainHandler.removeCallbacks(typingAnimTask)
        binding.tvTypingIndicator.visibility = View.GONE
        mainHandler.removeCallbacks(presenceTask)
        mainHandler.removeCallbacks(curtainTickTask)
        mainHandler.removeCallbacks(barrierReleaseTask)
        curtainActive = false
        binding.curtainOverlay.visibility = View.GONE
        clearPendingReply()
        roomMembers.clear()
        upNextQueue.clear()
        updateQueueBadge()
        barrierHoldActive = false
        bufferingGuests.clear()
        cloudflareTunnel?.stop()
        localMediaServer?.stop()
        probingLocalMediaRaw = null
        guestLocalWaitingRaw = null
        guestUsingLocalCopy = false
        syncClient?.stop()
        syncClient = null
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        youtubePlayer?.pause()
        activeSourceType = SourceType.NONE
        activeRawInput = ""
        activePlayableUrlOrId = ""
        externalSubOriginalUri = null
        externalSubDelayMs = 0L
        latestRemoteState = null
        vlcScreenLocked = false
        hideVlcControls()

        binding.exoPlayerView.visibility = View.GONE
        binding.vlcGestureSurface.visibility = View.GONE
        binding.youtubePlayerView.visibility = View.GONE
        binding.emptyStageOverlay.visibility = View.VISIBLE
        binding.roomContainer.visibility = View.GONE
        binding.lobbyContainer.visibility = View.VISIBLE
    }

    private fun loadMedia(
        media: ResolvedMedia,
        startPosMs: Long,
        autoPlay: Boolean,
        shouldBroadcast: Boolean
    ) {
        if (isHost && shouldBroadcast && !bypassHostLoadHooks) {
            handleHostLoadOnlineMedia(media, startPosMs)
            return
        }
        activeSourceType = media.sourceType
        activeRawInput = media.rawInput
        activePlayableUrlOrId = media.playableUrlOrId
        activeLocalUri = null
        externalSubOriginalUri = null
        externalSubDelayMs = 0L
        binding.emptyStageOverlay.visibility = View.GONE
        binding.tvVlcTitle.text = media.displayTitle
        applyHostPermissionUI()

        if (media.sourceType == SourceType.YOUTUBE) {
            exoPlayer?.pause()
            hideVlcControls()
            binding.exoPlayerView.visibility = View.GONE
            binding.vlcGestureSurface.visibility = View.GONE
            binding.youtubePlayerView.visibility = View.VISIBLE
            binding.btnAudioTracks.text = "Audio (YT)"
            binding.btnSubtitleTracks.text = "Subs (YT)"

            val startSec = (startPosMs / 1000f).coerceAtLeast(0f)
            if (youtubeReady && youtubePlayer != null) {
                if (autoPlay) youtubePlayer?.loadVideo(media.playableUrlOrId, startSec)
                else youtubePlayer?.cueVideo(media.playableUrlOrId, startSec)
            } else {
                pendingYouTubeId = media.playableUrlOrId
                pendingYouTubeStartSec = startSec
            }
        } else {
            youtubePlayer?.pause()
            binding.youtubePlayerView.visibility = View.GONE
            binding.ytFullscreenBar.visibility = View.GONE
            binding.exoPlayerView.visibility = View.VISIBLE
            binding.vlcGestureSurface.visibility = View.VISIBLE

            val item = MediaItem.fromUri(media.playableUrlOrId)
            exoPlayer?.apply {
                setMediaItem(item, startPosMs)
                prepare()
                playWhenReady = autoPlay
            }
            if (!isFullscreen) showVlcControls() else hideVlcControls()
        }

        addSystemMessage("Loaded: ${media.displayTitle}")

        if (shouldBroadcast && isHost) {
            broadcastCurrentState(bumpEpoch = true)
        }
    }

    private fun prewarmHostLocalTunnel() {
        if (!isHost) return
        bgExecutor.execute {
            val server = localMediaServer ?: LocalMediaServer(applicationContext).also { localMediaServer = it }
            val port = server.ensureListening()
            val tunnel = cloudflareTunnel ?: CloudflareTunnelManager(applicationContext).also { cloudflareTunnel = it }
            val res = tunnel.startBlocking(port)
            res.onSuccess { publicBase ->
                server.setTunnelBaseUrl(publicBase)
                runOnUiThread {
                    if (isHost && activeSourceType == SourceType.LOCAL) {
                        activePlayableUrlOrId = server.getAllStreamUrlsString()
                        broadcastCurrentState(bumpEpoch = false)
                        updateSyncPill("🌍 GLOBAL STREAM LIVE", "#22C55E")
                    }
                }
            }
        }
    }

    private fun loadLocalVideo(uri: Uri) {
        externalSubOriginalUri = null
        externalSubDelayMs = 0L
        youtubePlayer?.pause()
        binding.emptyStageOverlay.visibility = View.GONE
        binding.youtubePlayerView.visibility = View.GONE
        binding.exoPlayerView.visibility = View.VISIBLE
        binding.vlcGestureSurface.visibility = View.VISIBLE

        if (isHost) {
            guestLocalWaitingRaw = null
            guestUsingLocalCopy = false
            probingLocalMediaRaw = null
            val server = localMediaServer ?: LocalMediaServer(applicationContext).also { localMediaServer = it }
            val session = server.setActiveMedia(uri)
            val tunnel = cloudflareTunnel ?: CloudflareTunnelManager(applicationContext).also { cloudflareTunnel = it }
            val prewarmedBase = tunnel.getPublicBaseUrl()
            if (prewarmedBase != null) server.setTunnelBaseUrl(prewarmedBase)

            activeSourceType = SourceType.LOCAL
            activeLocalUri = uri
            activeRawInput = LocalMediaServer.buildLocalMediaRaw(session.token, session.displayName)
            activePlayableUrlOrId = server.getAllStreamUrlsString()
            binding.tvVlcTitle.text = session.displayName
            applyHostPermissionUI()

            val resumeKey = CinemaExtrasManager.buildResumeKey(SourceType.LOCAL, activeRawInput, session.displayName)
            val savedMs = CinemaExtrasManager.getResumePosition(this, resumeKey)
            val startLocalWithPos: (Long) -> Unit = { startMs ->
                curtainActive = true
                exoPlayer?.apply { setMediaItem(MediaItem.fromUri(uri), startMs); prepare(); playWhenReady = false }
                showVlcControls()
                broadcastCurrentState(bumpEpoch = true)
                launchSyncedCurtainAsHost(session.displayName, startMs)
            }
            if (savedMs > 15_000L) {
                showResumePromptDialog(session.displayName, savedMs, { startLocalWithPos(savedMs) }, {
                    CinemaExtrasManager.clearResumePosition(this, resumeKey)
                    startLocalWithPos(0L)
                })
            } else {
                startLocalWithPos(0L)
            }

            if (prewarmedBase != null) {
                updateSyncPill("🌍 INSTANT GLOBAL STREAM", "#22C55E")
                addSystemMessage("🎬 Playing '${session.displayName}' • Instant global stream active.")
            } else {
                updateSyncPill("CONNECTING GLOBAL TUNNEL...", "#F59E0B")
                addSystemMessage("🎬 Loaded '${session.displayName}' • Connecting global stream...")
                val expectedRaw = activeRawInput
                bgExecutor.execute {
                    val res = tunnel.startBlocking(session.port)
                    runOnUiThread {
                        if (activeRawInput != expectedRaw || !isHost) return@runOnUiThread
                        res.onSuccess { publicBase ->
                            server.setTunnelBaseUrl(publicBase)
                            activePlayableUrlOrId = server.getAllStreamUrlsString()
                            broadcastCurrentState(bumpEpoch = false)
                            updateSyncPill("🌍 GLOBAL STREAM LIVE", "#22C55E")
                            addSystemMessage("🌍 Global stream live — room members synced to your frame.")
                        }.onFailure { err ->
                            updateSyncPill("LAN STREAM ONLY", "#F59E0B")
                            addSystemMessage("⚠️ Global tunnel failed (${err.message}). Same Wi-Fi/Hotspot still active.")
                        }
                    }
                }
            }
            return
        }

        val hostRaw = guestLocalWaitingRaw
            ?: if (activeSourceType == SourceType.LOCAL && activeRawInput.startsWith("local://")) activeRawInput else null
        activeSourceType = SourceType.LOCAL
        activeLocalUri = uri
        if (hostRaw != null) {
            activeRawInput = hostRaw
            activePlayableUrlOrId = uri.toString()
            guestLocalWaitingRaw = null; probingLocalMediaRaw = null; guestUsingLocalCopy = true
            binding.tvVlcTitle.text = LocalMediaServer.parseLocalTitle(hostRaw)
            applyHostPermissionUI()
            val st = latestPendingLocalState
            val pos = if (st != null) computeTargetPositionMs(st) else 0L
            exoPlayer?.apply { setMediaItem(MediaItem.fromUri(uri), pos); prepare(); playWhenReady = st?.isPlaying ?: true }
            showVlcControls()
            updateSyncPill("LOCAL COPY FRAME-LOCKED", "#22C55E")
        } else {
            guestUsingLocalCopy = false
            activeRawInput = uri.toString(); activePlayableUrlOrId = uri.toString()
            binding.tvVlcTitle.text = "Local Movie"
            applyHostPermissionUI()
            exoPlayer?.apply { setMediaItem(MediaItem.fromUri(uri), 0L); prepare(); playWhenReady = true }
            showVlcControls()
        }
    }

    private fun attachExternalSubtitle(originalSubUri: Uri, offsetMs: Long) {
        val player = exoPlayer ?: return
        val currentUrl = if (activeSourceType == SourceType.LOCAL && activeLocalUri != null) {
            activeLocalUri?.toString()
        } else {
            activePlayableUrlOrId
        } ?: return

        bgExecutor.execute {
            val shiftedUri = SubtitleSyncHelper.createShiftedCopy(this, originalSubUri, offsetMs) ?: originalSubUri
            val path = shiftedUri.toString().lowercase()
            val mime = when {
                path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
                path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }

            val subConfig = MediaItem.SubtitleConfiguration.Builder(shiftedUri)
                .setMimeType(mime)
                .setLanguage("ext")
                .setLabel(if (offsetMs == 0L) "External Subtitle" else "External (${offsetMs / 1000f}s)")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()

            runOnUiThread {
                val savedPos = player.currentPosition
                val wasPlaying = player.playWhenReady

                val newItem = MediaItem.Builder()
                    .setUri(currentUrl)
                    .setSubtitleConfigurations(listOf(subConfig))
                    .build()

                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .build()

                player.setMediaItem(newItem, savedPos)
                player.prepare()
                player.playWhenReady = wasPlaying
            }
        }
    }

    private fun broadcastCurrentState(bumpEpoch: Boolean) {
        if (!isHost) return
        if (barrierHoldActive && !bumpEpoch) return
        if (bumpEpoch) {
            hostSeekEpoch++
            lastHostJumpAtMs = System.currentTimeMillis()
            bufferingGuests.clear()
        }
        if (activeSourceType != SourceType.LOCAL) {
            localMediaServer?.clearActiveMedia()
        }
        val posMs = when (activeSourceType) {
            SourceType.YOUTUBE -> (ytCurrentSecond * 1000f).toLong()
            SourceType.DRIVE, SourceType.DIRECT, SourceType.LOCAL -> exoPlayer?.currentPosition ?: 0L
            else -> return
        }
        val playing = when (activeSourceType) {
            SourceType.YOUTUBE -> ytIsPlaying
            else -> (exoPlayer?.playWhenReady == true) && !barrierHoldActive && !curtainActive
        }
        val effectivePlayable = if (activeSourceType == SourceType.LOCAL) {
            localMediaServer?.getAllStreamUrlsString()?.also { activePlayableUrlOrId = it } ?: activePlayableUrlOrId
        } else activePlayableUrlOrId
        val state = RoomState(
            sourceType = activeSourceType,
            mediaRaw = activeRawInput,
            playableUrlOrId = effectivePlayable,
            isPlaying = playing,
            positionMs = posMs,
            updatedAtMs = System.currentTimeMillis(),
            hostId = myUserId,
            hostName = myDisplayName,
            seekEpoch = hostSeekEpoch
        )
        syncClient?.publishState(state.toJson())
    }

    /**
     * Buffer-aware butter-smooth guest sync:
     * - Always mirrors Host's movie & play/pause state
     * - Uses pitch-preserved micro-speed glide (0.96x–1.04x) for drift under 3s so it NEVER forces rebuffering
     * - Only hard-seeks on explicit Host jumps (seekEpoch change), >3s drift, or manual Sync Now
     */
    private fun sendTimeSyncPing() {
        val j = JSONObject().apply {
            put("t", "T_REQ")
            put("id", myUserId)
            put("c1", System.currentTimeMillis())
        }.toString()
        syncClient?.publishCtrl(j)
    }

    private fun sendGuestBufferStatus(isBuffering: Boolean) {
        if (isHost) return
        val j = JSONObject().apply {
            put("t", "G_BUF")
            put("id", myUserId)
            put("name", myDisplayName)
            put("buf", isBuffering)
            put("epoch", lastAppliedSeekEpoch)
        }.toString()
        syncClient?.publishCtrl(j)
    }

    private fun releaseHostBufferBarrier() {
        if (!barrierHoldActive) return
        barrierHoldActive = false
        bufferingGuests.clear()
        exoPlayer?.playWhenReady = true
        broadcastCurrentState(bumpEpoch = false)
        updateSyncPill("🎬 EVERYONE FRAME-LOCKED", "#22C55E")
    }

    private fun handleCtrlMessage(json: String) {
        try {
            val o = JSONObject(json)
            when (o.optString("t")) {
                "T_REQ" -> if (isHost) {
                    val reply = JSONObject().apply {
                        put("t", "T_RES")
                        put("to", o.optString("id"))
                        put("c1", o.optLong("c1"))
                        put("h", System.currentTimeMillis())
                    }.toString()
                    syncClient?.publishCtrl(reply)
                }
                "T_RES" -> if (!isHost && o.optString("to") == myUserId) {
                    val c1 = o.optLong("c1")
                    val h = o.optLong("h")
                    val c2 = System.currentTimeMillis()
                    val rtt = (c2 - c1).coerceIn(0L, 4000L)
                    val sample = h - (c1 + rtt / 2L)
                    if (!hasClockOffset || rtt <= bestClockRttMs + 25L) {
                        bestClockRttMs = minOf(bestClockRttMs, rtt)
                        hostClockOffsetMs = if (!hasClockOffset) sample else ((hostClockOffsetMs + sample) / 2L)
                    } else {
                        hostClockOffsetMs = (hostClockOffsetMs * 4L + sample) / 5L
                    }
                    hasClockOffset = true
                }
                "G_BUF" -> if (isHost && activeSourceType != SourceType.YOUTUBE && activeSourceType != SourceType.NONE) {
                    val gid = o.optString("id")
                    val gname = o.optString("name", "Guest")
                    val buf = o.optBoolean("buf", false)
                    val epoch = o.optInt("epoch", -1)
                    runOnUiThread {
                        if (buf) {
                            val nowMs = System.currentTimeMillis()
                            val nearJump = nowMs - lastHostJumpAtMs < 10_000L
                            val cooldownReady = nowMs - lastBarrierTriggeredAtMs > 20_000L
                            if ((nearJump || cooldownReady) && epoch == hostSeekEpoch && (exoPlayer?.isPlaying == true || barrierHoldActive)) {
                                bufferingGuests[gid] = nowMs
                                if (!barrierHoldActive) {
                                    barrierHoldActive = true
                                    lastBarrierTriggeredAtMs = nowMs
                                    suppressSyncBroadcast = true
                                    exoPlayer?.playWhenReady = false
                                    mainHandler.postDelayed({ suppressSyncBroadcast = false }, 250L)
                                    updateSyncPill("SYNCING $gname'S BUFFER...", "#F59E0B")
                                    mainHandler.removeCallbacks(barrierReleaseTask)
                                    mainHandler.postDelayed(barrierReleaseTask, 5000L)
                                }
                            }
                        } else {
                            bufferingGuests.remove(gid)
                            if (barrierHoldActive && bufferingGuests.isEmpty()) {
                                mainHandler.removeCallbacks(barrierReleaseTask)
                                releaseHostBufferBarrier()
                            }
                        }
                    }
                }
                "CURTAIN" -> if (!isHost) {
                    val title = o.optString("title", "Cinema Movie")
                    val goHost = o.optLong("go", 0L)
                    val localGo = goHost - (if (hasClockOffset) hostClockOffsetMs else 0L)
                    if (localGo > System.currentTimeMillis() + 300L) {
                        runOnUiThread { startCurtainOverlay(title, localGo) }
                    }
                }
                "PRES" -> {
                    val uid = o.optString("id")
                    if (uid.isNotBlank()) {
                        roomMembers[uid] = MemberPresence(
                            userId = uid,
                            name = o.optString("name", "Guest"),
                            isHost = o.optBoolean("host", false),
                            status = o.optString("st", "Synced"),
                            driftMs = o.optLong("drift", 0L),
                            lastSeenMs = System.currentTimeMillis()
                        )
                        runOnUiThread { refreshRosterBadge() }
                    }
                }
                "LEAVE" -> {
                    val uid = o.optString("id")
                    if (uid.isNotBlank()) {
                        roomMembers.remove(uid)
                        typingUsers.remove(uid)
                        runOnUiThread {
                            refreshRosterBadge()
                            updateTypingIndicatorUI()
                        }
                    }
                }
                "VOTE" -> {
                    val pid = o.optString("pid")
                    val uid = o.optString("uid")
                    val opt = o.optInt("opt", -1)
                    if (pid.isNotBlank() && uid.isNotBlank() && opt >= 0) {
                        runOnUiThread { chatAdapter.recordPollVote(pid, uid, opt) }
                    }
                }
                "MSG_REACT" -> {
                    val mid = o.optString("mid")
                    val emoji = o.optString("emoji")
                    val uid = o.optString("uid")
                    if (mid.isNotBlank() && emoji.isNotBlank() && uid.isNotBlank()) {
                        runOnUiThread { chatAdapter.toggleReaction(mid, emoji, uid) }
                    }
                }
                "AVATAR" -> {
                    val uid = o.optString("id")
                    val av = o.optString("av")
                    val img = o.optString("img")
                    if (uid.isNotBlank() && uid != myUserId) {
                        runOnUiThread { chatAdapter.updatePeerAvatar(uid, av, img) }
                    }
                }
                "TYPING" -> {
                    val uid = o.optString("id")
                    if (uid.isNotBlank() && uid != myUserId) {
                        val on = o.optBoolean("on", false)
                        if (on) {
                            val name = o.optString("name", "Someone").ifBlank { "Someone" }
                            typingUsers[uid] = name to (System.currentTimeMillis() + 4500L)
                        } else {
                            typingUsers.remove(uid)
                        }
                        runOnUiThread {
                            if (updateTypingIndicatorUI()) {
                                mainHandler.removeCallbacks(typingAnimTask)
                                mainHandler.postDelayed(typingAnimTask, 420L)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}
    }

    private fun computeTargetPositionMs(state: RoomState): Long {
        val estHostNow = System.currentTimeMillis() + (if (hasClockOffset) hostClockOffsetMs else 0L)
        val lagMs = if (state.isPlaying) (estHostNow - state.updatedAtMs).coerceIn(0L, 12_000L) else 0L
        return (state.positionMs + lagMs).coerceAtLeast(0L)
    }

    private fun applyRemoteState(state: RoomState, forceSeek: Boolean) {
        if (state.sourceType == SourceType.NONE || state.mediaRaw.isBlank()) return
        suppressSyncBroadcast = true
        try {
            val targetPosMs = computeTargetPositionMs(state)

            // Handle Host Local File (LAN direct or Global Cloudflare 4G/5G Tunnel)
            if (state.sourceType == SourceType.LOCAL) {
                latestPendingLocalState = state
                val urlsUpdated = guestLocalWaitingRaw == state.mediaRaw &&
                    state.playableUrlOrId.isNotBlank() &&
                    state.playableUrlOrId != guestLastLocalUrls
                if (guestLocalWaitingRaw == state.mediaRaw && (forceSeek || urlsUpdated)) {
                    guestLocalWaitingRaw = null
                    activeRawInput = ""
                } else if (guestLocalWaitingRaw == state.mediaRaw) {
                    return
                }

                if (state.mediaRaw != activeRawInput || state.sourceType != activeSourceType) {
                    if (probingLocalMediaRaw == state.mediaRaw) return
                    probingLocalMediaRaw = state.mediaRaw
                    guestUsingLocalCopy = false
                    val movieTitle = LocalMediaServer.parseLocalTitle(state.mediaRaw)
                    val hasHttps = state.playableUrlOrId.contains("https://")
                    binding.emptyStageOverlay.visibility = View.VISIBLE
                    binding.tvStageStatusTitle.text = if (hasHttps) "CONNECTING TO GLOBAL STREAM" else "CONNECTING TO HOST"
                    binding.tvStageStatusHint.text = "Locking onto $movieTitle..."
                    updateSyncPill(if (hasHttps) "CONNECTING GLOBAL TUNNEL..." else "PROBING STREAM...", "#F59E0B")

                    bgExecutor.execute {
                        val bestUrl = LocalMediaServer.findBestStreamUrl(state.playableUrlOrId)
                        runOnUiThread {
                            if (probingLocalMediaRaw != state.mediaRaw) return@runOnUiThread
                            probingLocalMediaRaw = null
                            val latest = latestPendingLocalState ?: state
                            val seekPos = computeTargetPositionMs(latest)

                            if (bestUrl != null) {
                                guestLocalWaitingRaw = null
                                guestLastLocalUrls = ""
                                guestUsingLocalCopy = false
                                lastAppliedSeekEpoch = latest.seekEpoch
                                activeSourceType = SourceType.LOCAL
                                activeRawInput = latest.mediaRaw
                                activePlayableUrlOrId = bestUrl
                                activeLocalUri = null
                                externalSubOriginalUri = null
                                externalSubDelayMs = 0L

                                youtubePlayer?.pause()
                                binding.emptyStageOverlay.visibility = View.GONE
                                binding.youtubePlayerView.visibility = View.GONE
                                binding.exoPlayerView.visibility = View.VISIBLE
                                binding.vlcGestureSurface.visibility = View.VISIBLE
                                binding.tvVlcTitle.text = movieTitle
                                applyHostPermissionUI()

                                exoPlayer?.apply {
                                    setMediaItem(MediaItem.fromUri(bestUrl), seekPos)
                                    prepare()
                                    playWhenReady = latest.isPlaying
                                }
                                showVlcControls()
                                mainHandler.removeCallbacks(guestLocalRetryTask)
                                val mode = if (bestUrl.startsWith("https://")) "GLOBAL TUNNEL" else "DIRECT LAN"
                                updateSyncPill("STREAMING ($mode)", "#22C55E")
                                addSystemMessage("🎬 Connected to ${latest.hostName}'s movie ($mode): $movieTitle")
                            } else {
                                activeSourceType = SourceType.LOCAL
                                activeRawInput = latest.mediaRaw
                                activePlayableUrlOrId = ""
                                activeLocalUri = null
                                guestLocalWaitingRaw = latest.mediaRaw
                                guestLastLocalUrls = latest.playableUrlOrId
                                exoPlayer?.pause()
                                binding.emptyStageOverlay.visibility = View.VISIBLE
                                binding.tvStageStatusTitle.text = "STARTING HOST STREAM..."
                                binding.tvStageStatusHint.text = "Movie: $movieTitle\n\nWaiting for Host's Global 4G/5G Tunnel to finish booting (auto-connects in ~5s)."
                                applyHostPermissionUI()
                                updateSyncPill("WAITING FOR HOST TUNNEL...", "#F59E0B")
                                mainHandler.removeCallbacks(guestLocalRetryTask)
                                mainHandler.postDelayed(guestLocalRetryTask, 4000L)
                            }
                        }
                    }
                    return
                }
            }

            // Auto-load YouTube / Drive / Direct movies
            if (state.mediaRaw != activeRawInput || state.sourceType != activeSourceType) {
                probingLocalMediaRaw = null
                guestLocalWaitingRaw = null
                guestLastLocalUrls = ""
                guestUsingLocalCopy = false
                latestPendingLocalState = null
                lastAppliedSeekEpoch = state.seekEpoch
                val apiKey = prefs.getString("drive_api_key", "") ?: ""
                val resolved = if (state.sourceType == SourceType.DRIVE && apiKey.isBlank() && state.playableUrlOrId.startsWith("https://")) {
                    ResolvedMedia(
                        sourceType = SourceType.DRIVE,
                        rawInput = state.mediaRaw,
                        playableUrlOrId = state.playableUrlOrId,
                        displayTitle = "Google Drive Movie"
                    )
                } else {
                    MediaResolver.resolve(state.mediaRaw, apiKey) ?: ResolvedMedia(
                        sourceType = state.sourceType,
                        rawInput = state.mediaRaw,
                        playableUrlOrId = state.playableUrlOrId,
                        displayTitle = "Host Movie"
                    )
                }
                loadMedia(resolved, startPosMs = targetPosMs, autoPlay = state.isPlaying, shouldBroadcast = false)
                updateSyncPill("WATCHING WITH ${state.hostName.uppercase()}", "#22C55E")
                return
            }

            val hostJumped = state.seekEpoch != lastAppliedSeekEpoch
            if (hostJumped) lastAppliedSeekEpoch = state.seekEpoch

            if (state.sourceType == SourceType.YOUTUBE) {
                val driftMs = targetPosMs - (ytCurrentSecond * 1000f).toLong()
                if (forceSeek || hostJumped || abs(driftMs) > 2000L) {
                    youtubePlayer?.seekTo(targetPosMs / 1000f)
                }
                if (state.isPlaying && !ytIsPlaying) youtubePlayer?.play()
                else if (!state.isPlaying && ytIsPlaying) youtubePlayer?.pause()
                updateSyncPill("SYNCED (YT • ${abs(driftMs)}ms)", "#22C55E")
            } else {
                val player = exoPlayer ?: return
                val desiredPlay = state.isPlaying && !curtainActive
                if (player.playWhenReady != desiredPlay) {
                    player.playWhenReady = desiredPlay
                }
                if (player.playbackState == Player.STATE_BUFFERING && !forceSeek && !hostJumped) {
                    updateSyncPill("FILLING BUTTER BUFFER...", "#F59E0B")
                    return
                }

                val driftMs = targetPosMs - player.currentPosition
                val absDrift = abs(driftMs)
                latestGuestDriftMs = absDrift
                latestSyncStatusLabel = when {
                    !state.isPlaying -> "Paused"
                    absDrift > 1500L -> "Catching up"
                    else -> "Locked"
                }
                val now = System.currentTimeMillis()
                // Never skip continuous scenes: only hard-seek on Host scrub, Sync Now, or extreme >18s desync
                val canHardSeek = forceSeek || hostJumped || (absDrift > 18_000L && (now - lastGuestHardSeekAtMs > 12_000L))

                when {
                    !state.isPlaying -> {
                        if (player.playbackParameters.speed != 1.0f) {
                            player.playbackParameters = PlaybackParameters(1.0f)
                        }
                        if (forceSeek || hostJumped || absDrift > 1500L) {
                            player.seekTo(targetPosMs)
                        }
                        updateSyncPill("⏸ PAUSED • DATA SAVER ON", "#94A3B8")
                    }
                    canHardSeek -> {
                        lastGuestHardSeekAtMs = now
                        player.playbackParameters = PlaybackParameters(1.0f)
                        player.seekTo(targetPosMs)
                        updateSyncPill("🔒 FRAME-LOCKED TO HOST", "#22D3EE")
                    }
                    absDrift in 80L..18_000L -> {
                        val delta = when {
                            absDrift > 3500L -> 0.09f
                            absDrift > 1200L -> 0.06f
                            absDrift > 350L -> 0.035f
                            else -> 0.015f
                        }
                        val speed = if (driftMs > 0) 1.0f + delta else 1.0f - delta
                        if (player.playbackParameters.speed != speed) {
                            player.playbackParameters = PlaybackParameters(speed)
                        }
                        val label = if (absDrift > 2000L) "⚡ SMOOTH CATCH-UP" else "🔒 EXACT SYNC (${absDrift}ms)"
                        updateSyncPill(label, "#22C55E")
                    }
                    else -> {
                        if (player.playbackParameters.speed != 1.0f) {
                            player.playbackParameters = PlaybackParameters(1.0f)
                        }
                        updateSyncPill("🔒 FRAME LOCKED (${absDrift}ms)", "#22C55E")
                    }
                }
            }
        } finally {
            mainHandler.postDelayed({ suppressSyncBroadcast = false }, 300L)
        }
    }

    private fun updateTrackBadges() {
        val audioCount = TrackManager.countTracks(exoPlayer, C.TRACK_TYPE_AUDIO)
        val subCount = TrackManager.countTracks(exoPlayer, C.TRACK_TYPE_TEXT)
        binding.btnAudioTracks.text = if (audioCount > 0) "Audio ($audioCount)" else "Audio Tracks"
        binding.btnSubtitleTracks.text = if (subCount > 0) "Subs ($subCount)" else "Subtitles"
        binding.btnVlcAudio.text = if (audioCount > 0) "Audio ($audioCount)" else "Audio"
        binding.btnVlcSubs.text = if (subCount > 0) "Subs ($subCount)" else "Subs"
    }

    private fun setFullscreenMode(enable: Boolean) {
        isFullscreen = enable
        updateTypingIndicatorUI()
        vlcScreenLocked = false
        binding.btnVlcUnlock.visibility = View.GONE
        val controller = WindowCompat.getInsetsController(window, window.decorView)

        if (enable) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            binding.topHeaderBar.visibility = View.GONE
            binding.lowerPanel.visibility = View.GONE
            hideVlcControls()
            binding.ytFullscreenBar.visibility =
                if (activeSourceType == SourceType.YOUTUBE) View.VISIBLE else View.GONE

            binding.playerStage.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            binding.topHeaderBar.visibility = View.VISIBLE
            binding.lowerPanel.visibility = View.VISIBLE
            binding.ytFullscreenBar.visibility = View.GONE
            binding.marqueeOverlay.removeAllViews()
            hideVlcControls()

            val heightPx = (230 * resources.displayMetrics.density).toInt()
            binding.playerStage.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            )
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    private fun sendChatMessage() {
        val text = binding.etChatInput.text.toString().trim()
        if (text.isEmpty()) return
        binding.etChatInput.setText("")
        val reply = pendingReplyMsg
        val replyPreview = reply?.let {
            when (it.mediaType) {
                "VOICE" -> "🎤 Voice message"
                "IMAGE" -> "📷 Photo"
                "VIDEO" -> "🎬 Video"
                "BOOKMARK" -> "📌 ${it.text}"
                "POLL" -> "📊 ${it.text}"
                else -> it.text
            }.take(70)
        } ?: ""
        val msg = ChatMessage(
            senderId = myUserId,
            senderName = myDisplayName,
            isHost = isHost,
            text = text,
            timestampMs = System.currentTimeMillis(),
            replyToName = reply?.senderName ?: "",
            replyToText = replyPreview
        )
        broadcastTypingState(false)
        clearPendingReply()
        syncClient?.publishChat(msg.toJson())
    }

    private fun spawnFullscreenMarqueeMessage(msg: ChatMessage) {
        val container = binding.marqueeOverlay
        val containerWidth = container.width.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels

        val previewText = when (msg.mediaType) {
            "VOICE" -> "🎤 Sent a voice message (${msg.mediaMeta})"
            "IMAGE" -> "📷 Sent a photo"
            "VIDEO" -> "🎬 Sent a video (${msg.mediaMeta})"
            else -> msg.text
        }

        val colorHex = tickerPalette[abs(msg.senderName.hashCode()) % tickerPalette.size]
        val styled = SpannableStringBuilder().apply {
            val prefix = "${msg.senderName}: "
            append(prefix)
            setSpan(
                ForegroundColorSpan(Color.parseColor(colorHex)),
                0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            setSpan(
                StyleSpan(Typeface.BOLD),
                0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            append(previewText)
        }

        val density = resources.displayMetrics.density
        val padH = (14 * density).toInt()
        val padV = (6 * density).toInt()
        val lane = tickerLaneCounter++ % 3
        val laneBottomMargin = ((8 + lane * 34) * density).toInt()

        val pill = TextView(this).apply {
            text = styled
            textSize = 13f
            setTextColor(Color.WHITE)
            maxLines = 1
            isSingleLine = true
            setBackgroundResource(R.drawable.bg_marquee_pill)
            setPadding(padH, padV, padH, padV)
            elevation = 6f
        }

        pill.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val pillWidth = pill.measuredWidth.coerceAtLeast(160)

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        ).apply {
            bottomMargin = laneBottomMargin
        }

        container.addView(pill, params)
        pill.translationX = containerWidth.toFloat() + 24f

        val totalDistance = containerWidth + pillWidth + 80
        val durationMs = ((totalDistance / (155f * density)) * 1000f).toLong().coerceIn(5500L, 12000L)

        pill.animate()
            .translationX(-pillWidth.toFloat() - 48f)
            .setDuration(durationMs)
            .setInterpolator(LinearInterpolator())
            .withEndAction { container.removeView(pill) }
            .start()
    }

    private fun sendReaction(emoji: String) {
        syncClient?.publishReaction(emoji)
    }

    private fun spawnFloatingReaction(emoji: String) {
        val tv = TextView(this).apply {
            text = emoji
            textSize = if (isFullscreen) 34f else 28f
            alpha = 1f
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            marginEnd = (24..180).random()
            bottomMargin = 24
        }
        binding.reactionOverlay.addView(tv, params)
        tv.animate()
            .translationY(if (isFullscreen) -460f else -320f)
            .alpha(0f)
            .scaleX(1.45f)
            .scaleY(1.45f)
            .setDuration(1500L)
            .withEndAction { binding.reactionOverlay.removeView(tv) }
            .start()
    }

    private fun addSystemMessage(text: String) {
        chatAdapter.addMessage(
            ChatMessage(
                senderId = "sys",
                senderName = "SYSTEM",
                isHost = false,
                text = text,
                timestampMs = System.currentTimeMillis(),
                isSystem = true
            )
        )
        binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1)
    }

    private fun updateSyncPill(text: String, hexColor: String) {
        binding.tvSyncStatus.text = text
        binding.tvSyncStatus.setTextColor(Color.parseColor(hexColor))
    }

    private fun showSettingsDialog() {
        val input = EditText(this).apply {
            hint = "Optional Google Drive API v3 Key"
            setText(prefs.getString("drive_api_key", ""))
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("Google Drive Streaming Settings")
            .setMessage(
                "Public Google Drive links work automatically (even >100MB). " +
                    "If a busy file hits Drive's anonymous quota, paste a free Google Cloud Drive API Key here for direct alt=media streaming."
            )
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("drive_api_key", input.text.toString().trim()).apply()
                Toast.makeText(this, "Saved!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveDisplayName() {
        val entered = binding.etDisplayName.text.toString().trim()
        myDisplayName = entered.ifEmpty { "CineFan" }
        prefs.edit().putString("display_name", myDisplayName).apply()
    }

    private fun generateRoomCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..6).map { chars.random() }.joinToString("")
    }

    private fun generateRoomPassword(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..8).map { chars.random() }.joinToString("")
    }

    private fun clearTempMediaCache() {
        bgExecutor.execute {
            try {
                cacheDir.listFiles()?.forEach { f ->
                    val n = f.name
                    if (n.startsWith("voice_") || n.startsWith("play_voice_") ||
                        n.startsWith("chat_media_") || n.startsWith("enc_vid_") ||
                        n.startsWith("dl_enc_") || n.startsWith("dec_vid_") ||
                        n.startsWith("cinesync_sub_")
                    ) {
                        f.delete()
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun clearLegacySessionPrefs() {
        if (prefs.contains("session_in_room")) {
            prefs.edit()
                .remove("session_in_room")
                .remove("session_room_code")
                .remove("session_room_password")
                .remove("session_is_host")
                .remove("session_source_type")
                .remove("session_media_raw")
                .remove("session_pos_ms")
                .remove("session_was_playing")
                .remove("session_saved_at")
                .apply()
        }
    }

    /**
     * Restores the active room ONLY when Android recreated the Activity while the app
     * was still kept in Recents/background (savedInstanceState != null).
     * If the user swiped/cleared the app from Recents, savedInstanceState is null so the
     * app always opens fresh on the Homepage.
     */
    private fun restoreRoomFromInstanceState(state: Bundle) {
        if (!state.getBoolean("ss_in_room", false)) return
        val code = state.getString("ss_room_code", "").trim()
        val pass = state.getString("ss_room_password", "").trim()
        if (code.length < 4 || pass.length < 4) return

        val wasHost = state.getBoolean("ss_is_host", false)
        val rawMedia = state.getString("ss_media_raw", "")
        val savedSource = state.getString("ss_source_type", "NONE")
        val savedPosMs = state.getLong("ss_pos_ms", 0L)
        val wasPlaying = state.getBoolean("ss_was_playing", false)

        enterRoom(code, pass, host = wasHost)

        if (rawMedia.isNotBlank() && savedSource != "NONE") {
            if (savedSource == SourceType.LOCAL.name) {
                try {
                    loadLocalVideo(Uri.parse(rawMedia))
                    if (savedPosMs > 0L) exoPlayer?.seekTo(savedPosMs)
                    exoPlayer?.playWhenReady = wasPlaying
                } catch (_: Exception) {}
            } else {
                val apiKey = prefs.getString("drive_api_key", "") ?: ""
                val resolved = MediaResolver.resolve(rawMedia, apiKey)
                if (resolved != null) {
                    binding.etMediaUrl.setText(rawMedia)
                    loadMedia(
                        media = resolved,
                        startPosMs = savedPosMs,
                        autoPlay = wasPlaying,
                        shouldBroadcast = false
                    )
                }
            }
        }
    }

    // ===================== v5.0 CINEMA: CURTAIN, PIP, RESUME, QUEUE & RADAR =====================

    private fun handleHostLoadOnlineMedia(media: ResolvedMedia, startPosMs: Long) {
        val key = CinemaExtrasManager.buildResumeKey(media.sourceType, media.rawInput, media.displayTitle)
        val savedMs = if (startPosMs == 0L) CinemaExtrasManager.getResumePosition(this, key) else 0L
        val launch: (Long) -> Unit = { pos ->
            curtainActive = true
            bypassHostLoadHooks = true
            try {
                loadMedia(media, startPosMs = pos, autoPlay = false, shouldBroadcast = true)
            } finally {
                bypassHostLoadHooks = false
            }
            exoPlayer?.playWhenReady = false
            launchSyncedCurtainAsHost(media.displayTitle, pos)
        }
        if (savedMs > 15_000L) {
            showResumePromptDialog(media.displayTitle, savedMs, { launch(savedMs) }, {
                CinemaExtrasManager.clearResumePosition(this, key)
                launch(0L)
            })
        } else {
            launch(startPosMs)
        }
    }

    private fun launchSyncedCurtainAsHost(title: String, posMs: Long) {
        val goAtHost = System.currentTimeMillis() + 3200L
        val ctrl = JSONObject().apply {
            put("t", "CURTAIN")
            put("title", title)
            put("go", goAtHost)
            put("pos", posMs)
            put("epoch", hostSeekEpoch)
        }.toString()
        syncClient?.publishCtrl(ctrl)
        startCurtainOverlay(title, goAtHost)
    }

    private fun startCurtainOverlay(title: String, localGoAtMs: Long) {
        curtainActive = true
        curtainGoAtLocalMs = localGoAtMs
        curtainLastNum = -1
        exoPlayer?.playWhenReady = false
        binding.tvCurtainMovieTitle.text = title
        binding.tvCurtainHint.text = "Opening Bifrost frame-lock across all screens..."
        binding.curtainOverlay.alpha = 1f
        binding.curtainOverlay.visibility = View.VISIBLE
        mainHandler.removeCallbacks(curtainTickTask)
        mainHandler.post(curtainTickTask)
    }

    private fun finishCurtainAndPlay() {
        mainHandler.removeCallbacks(curtainTickTask)
        curtainActive = false
        binding.tvCurtainNumber.text = "🎬"
        binding.tvCurtainHint.text = "LIGHTS OUT"
        binding.curtainOverlay.animate().alpha(0f).setDuration(260L).withEndAction {
            binding.curtainOverlay.visibility = View.GONE
            binding.curtainOverlay.alpha = 1f
        }.start()

        if (activeSourceType == SourceType.YOUTUBE) {
            youtubePlayer?.play()
        } else {
            exoPlayer?.playWhenReady = true
        }
        if (isHost) {
            broadcastCurrentState(bumpEpoch = false)
            updateSyncPill("⚡ AVENGERS ASSEMBLED • SYNCED", "#22C55E")
        }
    }

    private fun enterCinemaPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "PiP requires Android 8.0+", Toast.LENGTH_SHORT).show()
            return
        }
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "PiP is not supported on this device", Toast.LENGTH_SHORT).show()
            return
        }
        if (currentRoomCode.isBlank() || activeSourceType == SourceType.NONE) {
            Toast.makeText(this, "Play a movie first to enter Picture-in-Picture", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setSeamlessResizeEnabled(true)
            }
            enterPictureInPictureMode(builder.build())
        } catch (e: Exception) {
            Toast.makeText(this, "PiP unavailable: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (currentRoomCode.isNotBlank() && activeSourceType != SourceType.NONE && !isInPictureInPictureMode) {
            enterCinemaPip()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.topHeaderBar.visibility = View.GONE
            binding.lowerPanel.visibility = View.GONE
            binding.ytFullscreenBar.visibility = View.GONE
            binding.curtainOverlay.visibility = View.GONE
            binding.marqueeOverlay.visibility = View.GONE
            binding.reactionOverlay.visibility = View.GONE
            hideVlcControls()
            binding.playerStage.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        } else {
            binding.marqueeOverlay.visibility = View.VISIBLE
            binding.reactionOverlay.visibility = View.VISIBLE
            setFullscreenMode(isFullscreen)
        }
    }

    private fun maybeAutoSaveResumeProgress() {
        val now = System.currentTimeMillis()
        if (now - lastResumeSavedAtMs > 10_000L) {
            lastResumeSavedAtMs = now
            saveCurrentResumeProgress()
        }
    }

    private fun saveCurrentResumeProgress() {
        if (!isHost || activeSourceType == SourceType.NONE) return
        val title = binding.tvVlcTitle.text?.toString().orEmpty()
        val key = CinemaExtrasManager.buildResumeKey(activeSourceType, activeRawInput, title)
        val pos = if (activeSourceType == SourceType.YOUTUBE) (ytCurrentSecond * 1000f).toLong() else (exoPlayer?.currentPosition ?: 0L)
        val dur = if (activeSourceType == SourceType.YOUTUBE) 0L else (exoPlayer?.duration ?: 0L)
        CinemaExtrasManager.saveResumePosition(this, key, pos, dur)
    }

    private fun showResumePromptDialog(title: String, savedMs: Long, onResume: () -> Unit, onStartOver: () -> Unit) {
        val fmt = CinemaExtrasManager.formatTimeMs(savedMs)
        AlertDialog.Builder(this)
            .setTitle("⏯ Resume Movie?")
            .setMessage("'$title' was previously watched up to $fmt.\n\nResume the whole room from $fmt or start from the beginning?")
            .setCancelable(false)
            .setPositiveButton("Resume $fmt") { _, _ -> onResume() }
            .setNegativeButton("Start Over") { _, _ -> onStartOver() }
            .show()
    }

    private fun updateQueueBadge() {
        binding.btnQueue.text = if (upNextQueue.isEmpty()) "Queue" else "Queue (${upNextQueue.size})"
    }

    private fun playNextInQueueIfAvailable() {
        if (!isHost || upNextQueue.isEmpty()) return
        val next = upNextQueue.removeAt(0)
        updateQueueBadge()
        val apiKey = prefs.getString("drive_api_key", "") ?: ""
        val resolved = MediaResolver.resolve(next.rawUrl, apiKey) ?: return
        addSystemMessage("⏭ Auto-playing Up Next: ${resolved.displayTitle}")
        loadMedia(resolved, startPosMs = 0L, autoPlay = true, shouldBroadcast = true)
    }

    private fun showUpNextQueueDialog() {
        if (!isHost) { Toast.makeText(this, "Only Host can manage the Up Next Queue", Toast.LENGTH_SHORT).show(); return }
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        fun bg(c: String, st: String, r: Int = 12) = GradientDrawable().apply {
            setColor(Color.parseColor(c)); setStroke(dp(1), Color.parseColor(st)); cornerRadius = dp(r).toFloat()
        }
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = bg("#0F172A", "#334155", 18); setPadding(dp(18), dp(18), dp(18), dp(14))
        }
        root.addView(TextView(this).apply {
            text = "🎬 Up Next Movie Queue"; setTextColor(Color.WHITE); textSize = 17f; setTypeface(null, Typeface.BOLD)
        })
        val input = EditText(this).apply {
            hint = "Paste Google Drive or YouTube link..."
            setHintTextColor(Color.parseColor("#64748B")); setTextColor(Color.WHITE); textSize = 13.5f
            background = bg("#1E293B", "#475569", 10); setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        root.addView(input)

        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        fun rebuildList() {
            listBox.removeAllViews()
            if (upNextQueue.isEmpty()) {
                listBox.addView(TextView(this).apply {
                    text = "Queue is empty. Add links above to auto-play back-to-back."
                    setTextColor(Color.parseColor("#94A3B8")); textSize = 12f; setPadding(0, dp(6), 0, dp(6))
                })
            } else {
                upNextQueue.forEachIndexed { idx, item ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        background = bg("#1E293B", "#334155", 10); setPadding(dp(10), dp(8), dp(8), dp(8))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
                    }
                    row.addView(TextView(this).apply {
                        text = "${idx + 1}. ${item.title} (${item.sourceLabel})"
                        setTextColor(Color.WHITE); textSize = 12.5f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(TextView(this).apply {
                        text = "▶"; setTextColor(Color.parseColor("#22C55E")); textSize = 14f; setPadding(dp(10), dp(4), dp(10), dp(4))
                        setOnClickListener {
                            dialog.dismiss()
                            upNextQueue.removeAt(idx); updateQueueBadge()
                            val apiKey = prefs.getString("drive_api_key", "") ?: ""
                            MediaResolver.resolve(item.rawUrl, apiKey)?.let { loadMedia(it, 0L, true, true) }
                        }
                    })
                    row.addView(TextView(this).apply {
                        text = "✕"; setTextColor(Color.parseColor("#10B981")); textSize = 14f; setPadding(dp(8), dp(4), dp(8), dp(4))
                        setOnClickListener { upNextQueue.removeAt(idx); updateQueueBadge(); rebuildList() }
                    })
                    listBox.addView(row)
                }
            }
        }
        root.addView(TextView(this).apply {
            text = "+ Add to Queue"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 13f; setTypeface(null, Typeface.BOLD)
            background = bg("#2563EB", "#3B82F6", 10); setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            setOnClickListener {
                val raw = input.text.toString().trim()
                val apiKey = prefs.getString("drive_api_key", "") ?: ""
                val res = MediaResolver.resolve(raw, apiKey)
                if (res == null) {
                    Toast.makeText(this@MainActivity, "Paste a valid Drive, YouTube, or direct video link", Toast.LENGTH_SHORT).show()
                } else {
                    upNextQueue.add(UpNextItem(raw, res.displayTitle, res.sourceType.name))
                    input.setText(""); updateQueueBadge(); rebuildList()
                }
            }
        })
        rebuildList()
        root.addView(listBox)
        root.addView(TextView(this).apply {
            text = "Close"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#94A3B8")); textSize = 13f; setPadding(dp(10), dp(12), dp(10), dp(4))
            setOnClickListener { dialog.dismiss() }
        })
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.90).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    private fun broadcastMyPresence() {
        val status = when {
            isHost -> if (exoPlayer?.playWhenReady == true || ytIsPlaying) "Hosting" else "Paused"
            else -> latestSyncStatusLabel
        }
        val now = System.currentTimeMillis()
        roomMembers[myUserId] = MemberPresence(myUserId, myDisplayName, isHost, status, if (isHost) 0L else latestGuestDriftMs, now)
        roomMembers.entries.removeIf { now - it.value.lastSeenMs > 16_000L && it.key != myUserId }
        refreshRosterBadge()
        val j = JSONObject().apply {
            put("t", "PRES"); put("id", myUserId); put("name", myDisplayName)
            put("host", isHost); put("st", status); put("drift", if (isHost) 0L else latestGuestDriftMs)
        }.toString()
        syncClient?.publishCtrl(j)
    }

    private fun sendLeavePresence() {
        syncClient?.publishCtrl(JSONObject().apply { put("t", "LEAVE"); put("id", myUserId) }.toString())
    }

    private fun refreshRosterBadge() {
        if (roomMembers.size > lastAvatarMemberCount) {
            lastAvatarMemberCount = roomMembers.size
            mainHandler.postDelayed({ broadcastRoomAvatar() }, 600L)
        }
        binding.btnRoster.text = "👥 ${roomMembers.size.coerceAtLeast(1)}"
    }

    private fun showSyncRadarDialog() {
        broadcastMyPresence()
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        fun bg(c: String, st: String, r: Int = 12) = GradientDrawable().apply {
            setColor(Color.parseColor(c)); setStroke(dp(1), Color.parseColor(st)); cornerRadius = dp(r).toFloat()
        }
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = bg("#0F172A", "#334155", 18); setPadding(dp(18), dp(18), dp(18), dp(14))
        }
        root.addView(TextView(this).apply {
            text = "📡 Live Room Sync Radar (${roomMembers.size.coerceAtLeast(1)})"
            setTextColor(Color.WHITE); textSize = 16.5f; setTypeface(null, Typeface.BOLD); setPadding(0, 0, 0, dp(10))
        })
        val sorted = roomMembers.values.sortedWith(compareByDescending<MemberPresence> { it.isHost }.thenBy { it.name })
        for (m in sorted) {
            val (badge, colorHex) = when {
                m.isHost -> "🎬 ${m.status}" to "#38BDF8"
                m.status == "Buffering" -> "⏳ Buffering" to "#F59E0B"
                m.status == "Paused" -> "⏸ Paused" to "#94A3B8"
                m.status == "Catching up" -> "⚡ Catching up" to "#22D3EE"
                else -> "🔒 ${m.driftMs}ms" to "#22C55E"
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = bg("#1E293B", "#334155", 10); setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
            }
            val who = if (m.userId == myUserId) "${m.name} (You)" else m.name
            row.addView(TextView(this).apply {
                text = if (m.isHost) "👑 $who" else "● $who"
                setTextColor(Color.WHITE); textSize = 13.5f; setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = badge; setTextColor(Color.parseColor(colorHex)); textSize = 12f; setTypeface(null, Typeface.BOLD)
            })
            root.addView(row)
        }
        root.addView(TextView(this).apply {
            text = "Close"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#94A3B8")); textSize = 13f; setPadding(dp(10), dp(10), dp(10), dp(4))
            setOnClickListener { dialog.dismiss() }
        })
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.88).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    // ===================== v5.0 CINEMA: BOOKMARKS, POLLS, SWIPE-REPLY & REACTIONS =====================

    private fun showCreateBookmarkDialog() {
        if (activeSourceType == SourceType.NONE) {
            Toast.makeText(this, "Play a movie first to drop a scene bookmark", Toast.LENGTH_SHORT).show()
            return
        }
        val posMs = if (activeSourceType == SourceType.YOUTUBE) (ytCurrentSecond * 1000f).toLong() else (exoPlayer?.currentPosition ?: 0L)
        val fmt = CinemaExtrasManager.formatTimeMs(posMs)
        val input = EditText(this).apply {
            hint = "Optional label (e.g. Epic entry, Plot twist)"
            setPadding(40, 24, 40, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("📌 Bookmark Scene at $fmt")
            .setView(input)
            .setPositiveButton("Post Bookmark") { _, _ ->
                val label = input.text.toString().trim().ifBlank { "Favorite Scene" }
                val msg = ChatMessage(
                    senderId = myUserId, senderName = myDisplayName, isHost = isHost,
                    text = label, timestampMs = System.currentTimeMillis(),
                    mediaType = "BOOKMARK", mediaMeta = "$posMs|$fmt"
                )
                syncClient?.publishChat(msg.toJson())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun handleBookmarkJump(posMs: Long, formatted: String) {
        if (!isHost) {
            Toast.makeText(this, "Only the Host can jump the room to $formatted", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeSourceType == SourceType.YOUTUBE) {
            youtubePlayer?.seekTo(posMs / 1000f)
        } else {
            exoPlayer?.seekTo(posMs)
        }
        broadcastCurrentState(bumpEpoch = true)
        Toast.makeText(this, "📌 Jumped room to $formatted", Toast.LENGTH_SHORT).show()
    }

    private fun showCreatePollDialog() {
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        fun bg(c: String, st: String, r: Int = 10) = GradientDrawable().apply {
            setColor(Color.parseColor(c)); setStroke(dp(1), Color.parseColor(st)); cornerRadius = dp(r).toFloat()
        }
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = bg("#0F172A", "#334155", 18); setPadding(dp(18), dp(18), dp(18), dp(14))
        }
        root.addView(TextView(this).apply {
            text = "📊 Create Live Room Poll"; setTextColor(Color.WHITE); textSize = 17f; setTypeface(null, Typeface.BOLD)
        })
        fun makeField(hintStr: String): EditText = EditText(this).apply {
            hint = hintStr; setHintTextColor(Color.parseColor("#64748B")); setTextColor(Color.WHITE); textSize = 13.5f
            background = bg("#1E293B", "#475569", 10); setPadding(dp(12), dp(9), dp(12), dp(9))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        val etQ = makeField("Question (e.g. Which movie next?)")
        val et1 = makeField("Option 1")
        val et2 = makeField("Option 2")
        val et3 = makeField("Option 3 (optional)")
        val et4 = makeField("Option 4 (optional)")
        listOf(etQ, et1, et2, et3, et4).forEach { root.addView(it) }

        root.addView(TextView(this).apply {
            text = "Launch Live Poll"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 13.5f; setTypeface(null, Typeface.BOLD)
            background = bg("#2563EB", "#3B82F6", 10); setPadding(dp(12), dp(11), dp(12), dp(11))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
            setOnClickListener {
                val q = etQ.text.toString().trim()
                val opts = listOf(et1, et2, et3, et4).map { it.text.toString().trim() }.filter { it.isNotEmpty() }
                if (q.isEmpty() || opts.size < 2) {
                    Toast.makeText(this@MainActivity, "Enter a question and at least 2 options", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val arr = JSONArray()
                opts.forEach { arr.put(it) }
                val msg = ChatMessage(
                    senderId = myUserId, senderName = myDisplayName, isHost = isHost,
                    text = q, timestampMs = System.currentTimeMillis(),
                    mediaType = "POLL", mediaMeta = arr.toString()
                )
                syncClient?.publishChat(msg.toJson())
                dialog.dismiss()
            }
        })
        root.addView(TextView(this).apply {
            text = "Cancel"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#94A3B8")); textSize = 13f; setPadding(dp(10), dp(10), dp(10), dp(2))
            setOnClickListener { dialog.dismiss() }
        })
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.90).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    private fun sendPollVote(pollMsgId: String, optionIndex: Int) {
        chatAdapter.recordPollVote(pollMsgId, myUserId, optionIndex)
        val j = JSONObject().apply {
            put("t", "VOTE"); put("pid", pollMsgId); put("uid", myUserId); put("opt", optionIndex)
        }.toString()
        syncClient?.publishCtrl(j)
    }

    private fun setupChatSwipeToReply() {
        val cb = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
            override fun getSwipeDirs(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                val m = chatAdapter.getItemAt(vh.bindingAdapterPosition)
                return if (m == null || m.isSystem) 0 else ItemTouchHelper.RIGHT
            }
            override fun getSwipeThreshold(vh: RecyclerView.ViewHolder) = 0.25f
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {
                val pos = vh.bindingAdapterPosition
                val m = chatAdapter.getItemAt(pos)
                chatAdapter.notifyItemChanged(pos)
                if (m != null && !m.isSystem) startReplyingTo(m)
            }
        }
        ItemTouchHelper(cb).attachToRecyclerView(binding.rvChat)
    }

    private fun startReplyingTo(msg: ChatMessage) {
        pendingReplyMsg = msg
        binding.tvReplyPreviewAuthor.text = "Replying to ${msg.senderName}"
        binding.tvReplyPreviewText.text = when (msg.mediaType) {
            "VOICE" -> "🎤 Voice message"
            "IMAGE" -> "📷 Photo"
            "VIDEO" -> "🎬 Video"
            "BOOKMARK" -> "📌 ${msg.text}"
            "POLL" -> "📊 ${msg.text}"
            else -> msg.text
        }
        binding.replyPreviewBar.visibility = View.VISIBLE
        binding.etChatInput.requestFocus()
    }

    private fun clearPendingReply() {
        pendingReplyMsg = null
        binding.replyPreviewBar.visibility = View.GONE
    }

    private fun showMessageActionPicker(msg: ChatMessage) {
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A")); setStroke(dp(1), Color.parseColor("#334155")); cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        }
        for (e in listOf("🔥", "❤️", "😂", "😱", "👏", "👍")) {
            row.addView(TextView(this).apply {
                text = e; textSize = 24f; setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { sendMessageReaction(msg.msgId, e); dialog.dismiss() }
            })
        }
        root.addView(row)
        root.addView(TextView(this).apply {
            text = "↩ Reply to ${msg.senderName}"; gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#38BDF8")); textSize = 13f; setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(10), dp(10), dp(4))
            setOnClickListener { dialog.dismiss(); startReplyingTo(msg) }
        })
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    private fun sendMessageReaction(msgId: String, emoji: String) {
        chatAdapter.toggleReaction(msgId, emoji, myUserId)
        val j = JSONObject().apply {
            put("t", "MSG_REACT"); put("mid", msgId); put("emoji", emoji); put("uid", myUserId)
        }.toString()
        syncClient?.publishCtrl(j)
    }

    private fun setupExtraFullscreenReactions() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        fun makeEmojiView(emoji: String, textSp: Float, padH: Int, padV: Int): TextView = TextView(this).apply {
            text = emoji
            textSize = textSp
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            setPadding(padH, padV, padH, padV)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { v ->
                v.animate().scaleX(1.35f).scaleY(1.35f).setDuration(90L).withEndAction {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
                }.start()
                syncClient?.publishReaction(emoji)
            }
        }

        fun styleCompactBar(bar: ViewGroup, existing: List<TextView>, textSp: Float, padH: Int, padV: Int, centerPill: Boolean) {
            val parent = existing.lastOrNull()?.parent as? LinearLayout ?: return
            if (centerPill) {
                bar.setBackgroundResource(R.drawable.bg_fs_emoji_pill)
                bar.isClickable = true
                bar.setPadding(dp(10), dp(4), dp(10), dp(4))
                bar.layoutParams = (bar.layoutParams ?: LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )).apply {
                    width = ViewGroup.LayoutParams.WRAP_CONTENT
                    when (this) {
                        is LinearLayout.LayoutParams -> {
                            gravity = Gravity.END
                            marginEnd = dp(8)
                            bottomMargin = dp(18)
                        }
                        is FrameLayout.LayoutParams -> {
                            gravity = Gravity.END or Gravity.BOTTOM
                            marginEnd = dp(8)
                            bottomMargin = dp(18)
                        }
                    }
                }
                if (parent !== bar) {
                    parent.layoutParams = parent.layoutParams?.apply { width = ViewGroup.LayoutParams.WRAP_CONTENT }
                }
            }
            parent.gravity = Gravity.CENTER_VERTICAL

            existing.forEach { tv ->
                tv.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                tv.gravity = Gravity.CENTER
                tv.setPadding(padH, padV, padH, padV)
                tv.textSize = textSp
                tv.includeFontPadding = false
                tv.maxLines = 1
            }

            // Compact centered order: 🔥 😂 😱 📈 😭 🥹 ❤️ 👏 💀
            var midIdx = parent.indexOfChild(existing[2]) + 1
            for (emoji in listOf("📈", "😭", "🥹")) {
                parent.addView(makeEmojiView(emoji, textSp, padH, padV), midIdx++)
            }
            val endIdx = parent.indexOfChild(existing.last()) + 1
            parent.addView(makeEmojiView("💀", textSp, padH, padV), endIdx)
        }

        styleCompactBar(
            binding.vlcFullscreenEmojiBar,
            listOf(binding.fsReactFire, binding.fsReactLaugh, binding.fsReactShock, binding.fsReactHeart, binding.fsReactClap),
            textSp = 21f, padH = dp(9), padV = dp(8), centerPill = true
        )
        styleCompactBar(
            binding.ytFullscreenBar,
            listOf(binding.ytReactFire, binding.ytReactLaugh, binding.ytReactShock, binding.ytReactHeart, binding.ytReactClap),
            textSp = 19f, padH = dp(8), padV = dp(6), centerPill = false
        )
    }

    private fun applyPremiumChatTheme() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        // Floating frosted-glass composer dock
        binding.chatComposerBar.setBackgroundResource(R.drawable.bg_composer_dock)
        binding.chatComposerBar.setPadding(dp(7), dp(5), dp(7), dp(5))
        (binding.chatComposerBar.layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
            setMargins(dp(10), dp(4), dp(10), dp(8))
            binding.chatComposerBar.layoutParams = this
        }

        binding.etChatInput.setBackgroundColor(Color.TRANSPARENT)
        binding.etChatInput.hint = "Whisper across the timeline..."
        binding.etChatInput.setHintTextColor(Color.parseColor("#64748B"))
        binding.etChatInput.setPadding(dp(8), dp(6), dp(8), dp(6))

        binding.btnAttachMedia.setBackgroundResource(R.drawable.bg_composer_btn_circle)
        binding.btnAttachMedia.layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))

        binding.btnVoiceMic.setBackgroundResource(R.drawable.bg_composer_btn_circle)
        binding.btnVoiceMic.layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginStart = dp(6) }

        binding.btnSendChat.setBackgroundResource(R.drawable.bg_send_btn_pro)
        binding.btnSendChat.text = "➤"
        binding.btnSendChat.textSize = 15f
        binding.btnSendChat.minWidth = 0
        binding.btnSendChat.minimumWidth = 0
        binding.btnSendChat.setPadding(0, 0, 0, 0)
        binding.btnSendChat.layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(6) }

        // Hide unread jump pill automatically when user reaches bottom
        binding.btnJumpLatestChat.setOnClickListener {
            if (chatAdapter.itemCount > 0) {
                binding.rvChat.smoothScrollToPosition(chatAdapter.itemCount - 1)
            }
            binding.btnJumpLatestChat.visibility = View.GONE
        }
        binding.rvChat.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (!rv.canScrollVertically(1) && binding.btnJumpLatestChat.visibility == View.VISIBLE) {
                    binding.btnJumpLatestChat.visibility = View.GONE
                }
            }
        })
    }

    private fun setupTypingIndicator() {
        binding.etChatInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val hasText = !s.isNullOrBlank()
                mainHandler.removeCallbacks(stopTypingBroadcastTask)
                if (hasText) {
                    broadcastTypingState(true)
                    mainHandler.postDelayed(stopTypingBroadcastTask, 3000L)
                } else {
                    broadcastTypingState(false)
                }
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
    }

    private fun broadcastTypingState(typing: Boolean) {
        if (currentRoomCode.isBlank() || syncClient == null) {
            isCurrentlyTyping = false
            return
        }
        val now = System.currentTimeMillis()
        if (typing) {
            if (isCurrentlyTyping && now - lastTypingSentMs < 2200L) return
            isCurrentlyTyping = true
            lastTypingSentMs = now
        } else {
            if (!isCurrentlyTyping) return
            isCurrentlyTyping = false
        }
        val j = JSONObject().apply {
            put("t", "TYPING")
            put("id", myUserId)
            put("name", myDisplayName)
            put("on", typing)
        }.toString()
        syncClient?.publishCtrl(j)
    }

    private fun updateTypingIndicatorUI(): Boolean {
        val now = System.currentTimeMillis()
        typingUsers.entries.removeIf { it.value.second <= now }
        val names = typingUsers.values.map { it.first }.distinct()
        val d = resources.displayMetrics.density

        if (names.isEmpty() || isFullscreen) {
            mainHandler.removeCallbacks(typingAnimTask)
            if (binding.tvTypingIndicator.visibility == View.VISIBLE) {
                binding.tvTypingIndicator.animate().alpha(0f).setDuration(140L).withEndAction {
                    binding.tvTypingIndicator.visibility = View.GONE
                    binding.tvTypingIndicator.alpha = 1f
                }.start()
            }
            binding.rvChat.setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
            binding.btnJumpLatestChat.translationY = 0f
            return false
        }

        val dots = when (typingDotStep % 3) {
            0 -> "."
            1 -> ".."
            else -> "..."
        }
        val label = when (names.size) {
            1 -> "●  ${names[0]} is typing$dots"
            2 -> "●  ${names[0]} & ${names[1]} are typing$dots"
            else -> "●  ${names[0]} +${names.size - 1} are typing$dots"
        }
        binding.tvTypingIndicator.text = label
        if (binding.tvTypingIndicator.visibility != View.VISIBLE) {
            binding.tvTypingIndicator.alpha = 0f
            binding.tvTypingIndicator.translationY = 8f * d
            binding.tvTypingIndicator.visibility = View.VISIBLE
            binding.tvTypingIndicator.animate().alpha(1f).translationY(0f).setDuration(160L).start()
        }
        binding.rvChat.setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (40 * d).toInt())
        binding.btnJumpLatestChat.translationY = -(34f * d)
        return true
    }

    private fun setupPremiumLobby() {
        fun updateAvatar(raw: CharSequence?) {
            val ch = raw?.toString()?.trim()?.firstOrNull()?.uppercaseChar()?.toString() ?: "C"
            // Avatar managed by AvengersTheme
        }
        updateAvatar(binding.etDisplayName.text)
        binding.etDisplayName.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { updateAvatar(s) }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        fun selectMode(hostTab: Boolean) {
            if (hostTab) {
                binding.tabLobbyHost.setBackgroundResource(R.drawable.bg_lobby_tab_active)
                binding.tabLobbyHost.setTextColor(Color.WHITE)
                binding.tabLobbyJoin.background = null
                binding.tabLobbyJoin.setTextColor(Color.parseColor("#94A3B8"))
                binding.cardJoinRoom.visibility = View.GONE
                binding.cardHostRoom.alpha = 0f
                binding.cardHostRoom.visibility = View.VISIBLE
                binding.cardHostRoom.animate().alpha(1f).setDuration(180L).start()
            } else {
                binding.tabLobbyJoin.setBackgroundResource(R.drawable.bg_lobby_tab_active)
                binding.tabLobbyJoin.setTextColor(Color.WHITE)
                binding.tabLobbyHost.background = null
                binding.tabLobbyHost.setTextColor(Color.parseColor("#94A3B8"))
                binding.cardHostRoom.visibility = View.GONE
                binding.cardJoinRoom.alpha = 0f
                binding.cardJoinRoom.visibility = View.VISIBLE
                binding.cardJoinRoom.animate().alpha(1f).setDuration(180L).start()
            }
        }
        binding.tabLobbyHost.setOnClickListener { selectMode(true) }
        binding.tabLobbyJoin.setOnClickListener { selectMode(false) }
        binding.btnPasteRoomCode.setOnClickListener {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
            if (clip.isEmpty()) {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val codeMatch = Regex("""(?i)(?:code[:\s]+)?([A-Z0-9]{6})""").find(clip)
            val passMatch = Regex("""(?i)pass(?:word)?[:\s]+(\S+)""").find(clip)
            val code = (codeMatch?.groupValues?.getOrNull(1) ?: clip.take(6)).uppercase()
            binding.etRoomCode.setText(code)
            passMatch?.groupValues?.getOrNull(1)?.let { binding.etJoinPassword.setText(it) }
            Toast.makeText(this, "Pasted Room $code", Toast.LENGTH_SHORT).show()
        }

        // Smooth hero entrance
        binding.lobbyHeroBlock.alpha = 0f
        binding.lobbyHeroBlock.translationY = 18f
        binding.lobbyHeroBlock.animate().alpha(1f).translationY(0f).setDuration(320L).start()
    }

    override fun onStart() {
        super.onStart()
        SocialNetworkManager.onActivityForeground(this)
        refreshSocialTabs()
    }

    override fun onStop() {
        super.onStop()
        SocialNetworkManager.onActivityBackground()
    }

    // ===================== v6.0 SOCIAL: AVENGERS COMMAND, LIVE THEME & E2EE COMMS =====================

    private var activeLobbyTabIndex: Int = 0

    private fun applyAvengerVisualTheme(hero: AvengerHero) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        binding.avengersHudBg.setThemeColors(hero.primaryColor, hero.secondaryColor)
        val myPhotoB64 = SocialStore.getProfile(this).avatarPhotoB64
        AvatarPhotoHelper.bindAvatarView(binding.tvLobbyAvatar, hero.keyEmoji, myPhotoB64, hero.primaryColor)
        binding.tvLobbyHeroRole.text = "${hero.heroName.uppercase()}  •  ${hero.realm}"
        binding.tvLobbyHeroRole.setTextColor(hero.secondaryColor)
        binding.tvHeroTagline.text = "${hero.quote}  —  ${hero.heroName}"

        AvatarPhotoHelper.bindAvatarView(binding.tvProfileAvatarBig, hero.keyEmoji, myPhotoB64, hero.primaryColor)
        binding.tvDossierEarthTag.text = "${hero.realm}  •  CLEARANCE 10"
        binding.tvDossierEarthTag.setTextColor(hero.secondaryColor)
        binding.tvDossierHeroTitle.text = hero.codename
        binding.tvDossierQuote.text = hero.quote

        binding.cardDossierPass.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.argb(242, 22, 16, 20),
                Color.argb(246, 10, 10, 14)
            )
        ).apply {
            setStroke(dp(1), Color.argb(175, Color.red(hero.primaryColor), Color.green(hero.primaryColor), Color.blue(hero.primaryColor)))
            cornerRadius = dp(22).toFloat()
        }

        // Update active bottom dock tint dynamically to match selected Avenger
        val activeTint = android.content.res.ColorStateList.valueOf(hero.primaryColor)
        val idleTint = android.content.res.ColorStateList.valueOf(Color.parseColor("#71717A"))
        val activeBg = GradientDrawable().apply {
            setColor(Color.argb(56, Color.red(hero.primaryColor), Color.green(hero.primaryColor), Color.blue(hero.primaryColor)))
            setStroke(dp(1), Color.argb(145, Color.red(hero.primaryColor), Color.green(hero.primaryColor), Color.blue(hero.primaryColor)))
            cornerRadius = dp(16).toFloat()
        }
        binding.navTabTheatre.background = if (activeLobbyTabIndex == 0) activeBg else null
        binding.navTabTheatre.setTextColor(Color.parseColor(if (activeLobbyTabIndex == 0) "#FAFAFA" else "#71717A"))
        binding.navTabTheatre.compoundDrawableTintList = if (activeLobbyTabIndex == 0) activeTint else idleTint

        binding.navTabFriends.background = if (activeLobbyTabIndex == 1) activeBg else null
        binding.tvNavFriendsLabel.setTextColor(Color.parseColor(if (activeLobbyTabIndex == 1) "#FAFAFA" else "#71717A"))
        binding.tvNavFriendsLabel.compoundDrawableTintList = if (activeLobbyTabIndex == 1) activeTint else idleTint

        binding.navTabProfile.background = if (activeLobbyTabIndex == 2) activeBg else null
        binding.navTabProfile.setTextColor(Color.parseColor(if (activeLobbyTabIndex == 2) "#FAFAFA" else "#71717A"))
        binding.navTabProfile.compoundDrawableTintList = if (activeLobbyTabIndex == 2) activeTint else idleTint
        applyPremiumRoomChrome(hero)
        applyCleanFullscreenOverlay()
        refreshContinueScreeningCard(hero)
    }

    private fun setupSocialSuite() {
        val me = SocialStore.getProfile(this)
        val initialHero = AvengersTheme.forAvatar(me.avatarEmoji)
        selectedProfileAvatar = initialHero.keyEmoji
        if (binding.etDisplayName.text.isNullOrBlank()) {
            binding.etDisplayName.setText(me.displayName)
        }

        fun switchLobbyTab(tab: Int) {
            activeLobbyTabIndex = tab
            binding.lobbyTabTheatre.visibility = if (tab == 0) View.VISIBLE else View.GONE
            binding.lobbyTabFriends.visibility = if (tab == 1) View.VISIBLE else View.GONE
            binding.lobbyTabProfile.visibility = if (tab == 2) View.VISIBLE else View.GONE
            applyAvengerVisualTheme(AvengersTheme.forAvatar(selectedProfileAvatar))
            if (tab == 1 || tab == 2) refreshSocialTabs()
        }
        binding.navTabTheatre.setOnClickListener { switchLobbyTab(0) }
        binding.navTabFriends.setOnClickListener { switchLobbyTab(1) }
        binding.navTabProfile.setOnClickListener { switchLobbyTab(2) }
        binding.tvLobbyAvatar.setOnClickListener { switchLobbyTab(2) }
        binding.tvProfileAvatarBig.setOnClickListener { openAvatarPhotoOptions() }
        binding.btnPickAvatarPhoto.setOnClickListener { openAvatarPhotoOptions() }

        binding.btnPasteFriendInput.setOnClickListener {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
            if (clip.isEmpty()) Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            else binding.etAddFriendInput.setText(clip)
        }
        binding.btnSendFriendReq.setOnClickListener {
            val raw = binding.etAddFriendInput.text.toString().trim()
            if (raw.isEmpty()) {
                Toast.makeText(this, "Enter an Agent ID (CS-XXXXXX) or paste a S.H.I.E.L.D. Pass", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.btnSendFriendReq.text = "Transmitting Summons..."
            binding.btnSendFriendReq.isEnabled = false
            SocialNetworkManager.sendFriendRequest(raw) { ok, msg ->
                binding.btnSendFriendReq.text = "⚡  SEND AVENGERS SUMMONS"
                binding.btnSendFriendReq.isEnabled = true
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                if (ok) binding.etAddFriendInput.setText("")
            }
        }

        val sharePassAction = View.OnClickListener {
            val card = SocialStore.buildShareCard(this)
            val share = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_TEXT, card)
            }
            startActivity(android.content.Intent.createChooser(share, "Share S.H.I.E.L.D. Pass"))
        }
        binding.btnShareFriendCard.setOnClickListener(sharePassAction)
        binding.btnQuickShareEmpty.setOnClickListener(sharePassAction)

        binding.btnRoomDmDrawer.setOnClickListener {
            roomMiniDmDialog?.dismiss()
            roomMiniDmDialog = RoomMiniDmDialog(this).also { it.show() }
        }

        binding.btnContinueScreening.setOnClickListener { resumeFromScreeningVault() }
        binding.btnDismissVault.setOnClickListener {
            ScreeningVault.clear(this)
            refreshContinueScreeningCard()
        }

        binding.btnCopyFriendId.setOnClickListener {
            val id = SocialStore.getProfile(this).friendId
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Avenger Agent ID", id))
            Toast.makeText(this, "Copied Agent ID: $id", Toast.LENGTH_SHORT).show()
        }
        binding.btnSaveProfile.setOnClickListener {
            val updated = SocialStore.updateProfile(
                this,
                binding.etProfileName.text.toString(),
                binding.etProfileBio.text.toString(),
                selectedProfileAvatar
            )
            myDisplayName = updated.displayName
            binding.etDisplayName.setText(updated.displayName)
            applyAvengerVisualTheme(AvengersTheme.forAvatar(updated.avatarEmoji))
            SocialNetworkManager.notifyProfileUpdated()
            Toast.makeText(this, "Avenger Dossier locked & synced!", Toast.LENGTH_SHORT).show()
        }

        binding.btnShareInvite.setOnClickListener { showCinemaInviteSheet() }

        val listener = object : SocialNetworkManager.Listener {
            override fun onSocialUpdated() { refreshSocialTabs() }
            override fun onRoomInvite(invite: RoomInvitePayload) { showIncomingRoomInviteDialog(invite) }
        }
        socialListener = listener
        SocialNetworkManager.addListener(listener)
        applyAvengerVisualTheme(initialHero)
        refreshSocialTabs()
    }

    private fun refreshSocialTabs() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun cardBg(c: String, st: String, r: Int = 16) = GradientDrawable().apply {
            setColor(Color.parseColor(c)); setStroke(dp(1), Color.parseColor(st)); cornerRadius = dp(r).toFloat()
        }

        val me = SocialStore.getProfile(this)
        val activeHero = AvengersTheme.forAvatar(selectedProfileAvatar)
        applyAvengerVisualTheme(activeHero)
        binding.tvProfileFriendId.text = me.friendId
        if (!binding.etProfileName.hasFocus()) binding.etProfileName.setText(me.displayName)
        if (!binding.etProfileBio.hasFocus()) binding.etProfileBio.setText(me.bio)

        // Interactive 8-Avenger Character Cards (tap to live-retheme entire app!)
        binding.llAvatarPicker.removeAllViews()
        for (hero in AvengersTheme.HEROES) {
            val picked = hero.keyEmoji == selectedProfileAvatar
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(if (picked) Color.argb(65, Color.red(hero.primaryColor), Color.green(hero.primaryColor), Color.blue(hero.primaryColor)) else Color.parseColor("#111117"))
                    setStroke(dp(if (picked) 2 else 1), if (picked) hero.primaryColor else Color.parseColor("#24FFFFFF"))
                    cornerRadius = dp(16).toFloat()
                }
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(dp(86), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) }
                setOnClickListener {
                    selectedProfileAvatar = hero.keyEmoji
                    SocialStore.updateProfile(this@MainActivity, binding.etProfileName.text.toString().ifBlank { me.displayName }, binding.etProfileBio.text.toString(), hero.keyEmoji)
                    SocialNetworkManager.notifyProfileUpdated()
                    applyAvengerVisualTheme(hero)
                    refreshSocialTabs()
                }
            }
            tile.addView(TextView(this).apply {
                textSize = 22f; gravity = Gravity.CENTER; includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                if (hero.keyEmoji == "👑" && me.avatarPhotoB64.isNotBlank()) {
                    AvatarPhotoHelper.bindAvatarView(this, hero.keyEmoji, me.avatarPhotoB64, hero.primaryColor)
                } else {
                    text = hero.keyEmoji
                }
            })
            tile.addView(TextView(this).apply {
                text = when (hero.heroName) { "Doctor Doom" -> "Doom"; "Captain America" -> "Cap"; "Spider-Man" -> "Spidey"; "Doctor Strange" -> "Strange"; "Black Panther" -> "Panther"; else -> hero.heroName }
                setTextColor(if (picked) Color.WHITE else Color.parseColor("#A1A1AA"))
                textSize = 10.5f; setTypeface(null, Typeface.BOLD); maxLines = 1
                setPadding(0, dp(3), 0, 0)
            })
            binding.llAvatarPicker.addView(tile)
        }

        // Connection & live telemetry stats
        binding.tvSocialConnStatus.text = if (SocialNetworkManager.isConnected) "J.A.R.V.I.S. LIVE" else "Linking..."
        binding.tvSocialConnStatus.setTextColor(Color.parseColor(if (SocialNetworkManager.isConnected) "#34D399" else "#FBBF24"))

        val reqs = SocialStore.getRequests(this)
        val friends = SocialStore.getFriends(this).sortedWith(
            compareByDescending<FriendRecord> { SocialNetworkManager.isFriendOnline(it.friendId) }
                .thenByDescending { it.unreadCount }
                .thenByDescending { it.lastMsgTimeMs }
        )
        val onlineCount = friends.count { SocialNetworkManager.isFriendOnline(it.friendId) }
        val attn = SocialStore.totalAttentionCount(this)

        binding.tvHqOnlineCount.text = "$onlineCount ONLINE"
        binding.tvSquadOnlineStat.text = onlineCount.toString()
        binding.tvSquadTotalStat.text = friends.size.toString()
        binding.tvSquadAlertStat.text = attn.toString()

        binding.tvNavFriendsBadge.visibility = if (attn > 0) View.VISIBLE else View.GONE
        binding.tvNavFriendsBadge.text = if (attn > 9) "9+" else attn.toString()
        binding.tvRoomDmBadge.visibility = if (attn > 0) View.VISIBLE else View.GONE
        binding.tvRoomDmBadge.text = if (attn > 9) "9+" else attn.toString()

        // Incoming Summons
        binding.llRequestsHeader.visibility = if (reqs.isEmpty()) View.GONE else View.VISIBLE
        binding.llFriendRequestsList.removeAllViews()
        for (r in reqs) {
            val h = AvengersTheme.forAvatar(r.fromAvatar)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = cardBg("#181212", "#88F59E0B", 16)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
            }
            row.addView(TextView(this).apply {
                textSize = 20f; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                AvatarPhotoHelper.bindAvatarView(this, h.keyEmoji, r.fromAvatarPhotoB64, h.primaryColor)
            })
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
            }
            info.addView(TextView(this).apply { text = r.fromName; setTextColor(Color.WHITE); textSize = 14f; setTypeface(null, Typeface.BOLD) })
            info.addView(TextView(this).apply { text = "${h.heroName} • ${r.fromId}"; setTextColor(Color.parseColor("#FBBF24")); textSize = 11f })
            row.addView(info)
            row.addView(TextView(this).apply {
                text = "Recruit"; setTextColor(Color.WHITE); textSize = 12f; setTypeface(null, Typeface.BOLD)
                background = getDrawable(R.drawable.bg_lobby_cta_host)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener {
                    SocialNetworkManager.acceptFriendRequest(r)
                    Toast.makeText(this@MainActivity, "${r.fromName} joined your Avengers Squad!", Toast.LENGTH_SHORT).show()
                }
            })
            row.addView(TextView(this).apply {
                text = "✕"; setTextColor(Color.parseColor("#A1A1AA")); textSize = 14f; setPadding(dp(10), dp(6), dp(4), dp(6))
                setOnClickListener { SocialNetworkManager.declineFriendRequest(r) }
            })
            binding.llFriendRequestsList.addView(row)
        }

        // Assembled Squad List
        binding.tvFriendsEmpty.visibility = if (friends.isEmpty()) View.VISIBLE else View.GONE
        binding.llFriendsList.removeAllViews()
        for (f in friends) {
            val hero = AvengersTheme.forAvatar(f.avatarEmoji)
            val pres = SocialNetworkManager.getPresence(f.friendId)
            val statusStr = when {
                pres.isOnline && pres.statusText.equals("Watching", ignoreCase = true) -> "🎬 In Screening Bay"
                pres.isOnline -> "⚡ Ready for Battle"
                else -> "○ Off-Grid"
            }
            val statusCol = when {
                pres.isOnline && pres.statusText.equals("Watching", ignoreCase = true) -> "#FBBF24"
                pres.isOnline -> "#34D399"
                else -> "#71717A"
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E6111117"))
                    setStroke(dp(1), if (pres.isOnline) Color.argb(120, Color.red(hero.primaryColor), Color.green(hero.primaryColor), Color.blue(hero.primaryColor)) else Color.parseColor("#22FFFFFF"))
                    cornerRadius = dp(16).toFloat()
                }
                setPadding(dp(12), dp(11), dp(12), dp(11))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
                setOnClickListener {
                    val i = android.content.Intent(this@MainActivity, PrivateChatActivity::class.java)
                    i.putExtra(PrivateChatActivity.EXTRA_FRIEND_ID, f.friendId)
                    startActivity(i)
                }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Remove ${f.displayName} from Squad?")
                        .setMessage("Deletes local encrypted comms history with ${f.displayName} on this device.")
                        .setPositiveButton("Remove") { _, _ -> SocialStore.removeFriend(this@MainActivity, f.friendId); refreshSocialTabs() }
                        .setNegativeButton("Cancel", null).show()
                    true
                }
            }
            row.addView(TextView(this).apply {
                textSize = 22f; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                AvatarPhotoHelper.bindAvatarView(this, hero.keyEmoji, f.avatarPhotoB64, hero.primaryColor)
            })
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(11) }
            }
            val topLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            topLine.addView(TextView(this).apply { text = f.displayName; setTextColor(Color.WHITE); textSize = 14.5f; setTypeface(null, Typeface.BOLD) })
            topLine.addView(TextView(this).apply { text = "  •  ${hero.heroName}"; setTextColor(hero.secondaryColor); textSize = 11f; setTypeface(null, Typeface.BOLD) })
            col.addView(topLine)
            col.addView(TextView(this).apply {
                text = "$statusStr  —  ${f.lastMsgPreview.ifBlank { f.bio.ifBlank { "Tap for encrypted comms" } }}"
                setTextColor(Color.parseColor(if (pres.isOnline) statusCol else "#A1A1AA"))
                textSize = 11.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(col)
            if (f.unreadCount > 0) {
                row.addView(TextView(this).apply {
                    text = f.unreadCount.toString(); setTextColor(Color.WHITE); textSize = 11f; setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER; background = getDrawable(R.drawable.bg_badge_ember); setPadding(dp(7), dp(2), dp(7), dp(2))
                })
            }
            binding.llFriendsList.addView(row)
        }
    }

    private fun showCinemaInviteSheet() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun bg(c: String, st: String, r: Int = 14) = GradientDrawable().apply {
            setColor(Color.parseColor(c)); setStroke(dp(1), Color.parseColor(st)); cornerRadius = dp(r).toFloat()
        }

        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg("#0D0D12", "#66EF4444", 20)
            setPadding(dp(18), dp(18), dp(18), dp(14))
        }
        root.addView(TextView(this).apply {
            text = "⚡ SUMMON AVENGERS • BAY $currentRoomCode"
            setTextColor(Color.WHITE); textSize = 15.5f; setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Transmit an E2EE 1-tap portal pass to active squad members:"
            setTextColor(Color.parseColor("#A1A1AA")); textSize = 12f; setPadding(0, dp(4), 0, dp(10))
        })

        val friends = SocialStore.getFriends(this).sortedByDescending { SocialNetworkManager.isFriendOnline(it.friendId) }
        val onlineFriends = friends.filter { SocialNetworkManager.isFriendOnline(it.friendId) }
        val movieTitle = binding.tvVlcTitle.text?.toString().orEmpty()

        if (onlineFriends.isEmpty()) {
            root.addView(TextView(this).apply {
                text = if (friends.isEmpty()) "No Avengers recruited yet. Add friends in the Squad tab for 1-tap summons!"
                       else "No Avengers are currently online in CineSync."
                setTextColor(Color.parseColor("#71717A")); textSize = 12.5f
                background = bg("#14141A", "#22FFFFFF", 12); setPadding(dp(12), dp(12), dp(12), dp(12))
            })
        } else {
            for (f in onlineFriends) {
                val hero = AvengersTheme.forAvatar(f.avatarEmoji)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = bg("#15151C", "#4434D399", 12); setPadding(dp(10), dp(9), dp(10), dp(9))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
                }
                row.addView(TextView(this).apply { text = "${hero.keyEmoji}  ${f.displayName}"; setTextColor(Color.WHITE); textSize = 13.5f; setTypeface(null, Typeface.BOLD); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                val btn = TextView(this).apply {
                    text = "Summon"; setTextColor(Color.WHITE); textSize = 12f; setTypeface(null, Typeface.BOLD)
                    background = getDrawable(R.drawable.bg_lobby_cta_host); setPadding(dp(12), dp(7), dp(12), dp(7))
                }
                btn.setOnClickListener {
                    if (SocialNetworkManager.sendRoomInvite(f, currentRoomCode, currentRoomPassword, movieTitle)) {
                        btn.text = "Summoned ✓"; btn.background = bg("#133022", "#34D399", 10); btn.isEnabled = false
                    } else Toast.makeText(this@MainActivity, "Transmission failed", Toast.LENGTH_SHORT).show()
                }
                row.addView(btn); root.addView(row)
            }
        }

        val shareText = buildString {
            append("⚡ AVENGERS ASSEMBLE — CineSync Screening Bay!\n")
            append("Code: $currentRoomCode\n")
            if (currentRoomPassword.isNotBlank()) append("Password: $currentRoomPassword\n")
            append("Portal: cinesync://room?code=$currentRoomCode&pass=$currentRoomPassword")
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        btnRow.addView(TextView(this).apply {
            text = "Copy Coordinates"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 12f; setTypeface(null, Typeface.BOLD)
            background = bg("#1A1A22", "#30FFFFFF", 12); setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
            setOnClickListener {
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Avengers Portal Pass", shareText))
                Toast.makeText(this@MainActivity, "Copied Quantum Coordinates!", Toast.LENGTH_SHORT).show()
            }
        })
        btnRow.addView(TextView(this).apply {
            text = "Share Portal ↗"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#09090B")); textSize = 12f; setTypeface(null, Typeface.BOLD)
            background = getDrawable(R.drawable.bg_lobby_cta_join); setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) }
            setOnClickListener {
                dialog.dismiss()
                val sh = android.content.Intent(android.content.Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, shareText) }
                startActivity(android.content.Intent.createChooser(sh, "Share Avengers Portal"))
            }
        })
        root.addView(btnRow)
        root.addView(TextView(this).apply {
            text = "Close"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#71717A")); textSize = 13f; setPadding(dp(8), dp(12), dp(8), dp(2))
            setOnClickListener { dialog.dismiss() }
        })
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.90).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    private fun showIncomingRoomInviteDialog(inv: RoomInvitePayload) {
        if (isFinishing || isDestroyed) return
        if (currentRoomCode.equals(inv.roomCode, ignoreCase = true)) return
        val hero = AvengersTheme.forAvatar(inv.fromAvatar)
        val movieLine = if (inv.movieTitle.isNotBlank()) "\nNow Screening: ${inv.movieTitle}" else ""
        AlertDialog.Builder(this)
            .setTitle("⚡ AVENGERS SUMMONS • ${inv.fromName}")
            .setMessage("${hero.keyEmoji} ${inv.fromName} (${hero.heroName}) opened Screening Bay ${inv.roomCode}.$movieLine\n\nTap Assemble Now to jump through the portal!")
            .setPositiveButton("⚡ Assemble Now") { _, _ ->
                myDisplayName = SocialStore.getProfile(this).displayName
                enterRoom(inv.roomCode, inv.roomPassword, host = false)
            }
            .setNegativeButton("Stand Down", null)
            .show()
    }

    private fun scheduleRoomAvatarSync() {
        lastAvatarMemberCount = 0
        mainHandler.postDelayed({ broadcastRoomAvatar() }, 1800L)
        mainHandler.postDelayed({ broadcastRoomAvatar() }, 4500L)
    }

    private fun broadcastRoomAvatar() {
        if (currentRoomCode.isBlank() || syncClient == null) return
        val me = SocialStore.getProfile(this)
        val j = JSONObject().apply {
            put("t", "AVATAR")
            put("id", myUserId)
            put("av", me.avatarEmoji)
            put("img", me.avatarPhotoB64)
        }.toString()
        syncClient?.publishCtrl(j)
    }

    private fun applyUltraBlackRoomChat() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.BLACK
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.BLACK

        binding.roomContainer.setBackgroundColor(Color.BLACK)
        binding.rvChat.setBackgroundColor(Color.BLACK)

        var cur: android.view.ViewParent? = binding.rvChat.parent
        while (cur is ViewGroup) {
            cur.setBackgroundColor(Color.BLACK)
            if (cur === binding.roomContainer) break
            cur = cur.parent
        }
        val etParent = binding.etChatInput.parent as? ViewGroup
        if (etParent != null && etParent !== binding.roomContainer) {
            etParent.background = GradientDrawable().apply {
                setColor(Color.BLACK)
                setStroke(dp(1), Color.parseColor("#26FFFFFF"))
                cornerRadius = dp(26).toFloat()
            }
            val dockParent = etParent.parent as? ViewGroup
            if (dockParent != null && dockParent !== binding.roomContainer) {
                dockParent.setBackgroundColor(Color.BLACK)
            }
        }
        binding.btnSendChat.backgroundTintList = null
        binding.btnSendChat.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.BLACK)
            setStroke((1.2f * d).toInt().coerceAtLeast(1), Color.parseColor("#4DFFFFFF"))
        }
    }

    private fun applyPremiumRoomChrome(hero: AvengerHero) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val p = hero.primaryColor
        val s = hero.secondaryColor
        val pDark = Color.rgb((Color.red(p) * 0.58f).toInt(), (Color.green(p) * 0.58f).toInt(), (Color.blue(p) * 0.58f).toInt())
        fun metalBtn(radiusDp: Int = 999) = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(pDark, p)).apply {
            setStroke((1.1f * d).toInt().coerceAtLeast(1), Color.argb(170, Color.red(s), Color.green(s), Color.blue(s)))
            cornerRadius = dp(radiusDp).toFloat()
        }
        fun obsidianPill(strokeHex: String = "#26FFFFFF", fillHex: String = "#09090D", radiusDp: Int = 999) = GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
        fun blackOutAncestors(v: View) {
            if (isInsideVideoOverlay(v)) return
            var cur: android.view.ViewParent? = v.parent
            while (cur is ViewGroup) {
                val rName = try { resources.getResourceEntryName(cur.id).lowercase() } catch (_: Exception) { "" }
                if (rName.contains("overlay") || rName.contains("control") || rName.contains("vlc") ||
                    rName.contains("player") || rName.contains("video") || rName.contains("scrim") ||
                    rName.contains("gesture") || rName.contains("hud")) {
                    break
                }
                cur.setBackgroundColor(Color.BLACK)
                if (cur === binding.roomContainer) break
                cur = cur.parent
            }
        }
        val hdrBar = binding.btnLeaveRoom.parent as? ViewGroup
        if (hdrBar != null && hdrBar !== binding.roomContainer) {
            val base = GradientDrawable().apply { setColor(Color.BLACK) }
            val line = GradientDrawable().apply { setColor(Color.argb(115, Color.red(p), Color.green(p), Color.blue(p))) }
            val ld = android.graphics.drawable.LayerDrawable(arrayOf(line, base)).apply { setLayerInset(1, 0, 0, 0, dp(1)) }
            hdrBar.background = ld
        }
        binding.btnLeaveRoom.backgroundTintList = null
        binding.btnLeaveRoom.background = obsidianPill("#2BFFFFFF", "#0A0A0F")
        (binding.btnLeaveRoom as? android.widget.TextView)?.setTextColor(Color.parseColor("#E4E4E7"))
        binding.btnShareInvite.backgroundTintList = null
        binding.btnShareInvite.background = metalBtn(999)
        (binding.btnShareInvite as? android.widget.TextView)?.setTextColor(Color.WHITE)
        binding.btnRoster.backgroundTintList = null
        binding.btnRoster.background = obsidianPill("#44FBBF24", "#0C0A07")
        (binding.btnRoster as? android.widget.TextView)?.setTextColor(s)
        (binding.tvStageStatusTitle as? android.widget.TextView)?.setTextColor(s)
        blackOutAncestors(binding.btnAudioTracks)
        binding.btnAudioTracks.backgroundTintList = null
        binding.btnAudioTracks.background = obsidianPill("#24FFFFFF", "#09090D")
        (binding.btnAudioTracks as? android.widget.TextView)?.setTextColor(Color.parseColor("#E4E4E7"))
        blackOutAncestors(binding.btnSubtitleTracks)
        binding.btnSubtitleTracks.backgroundTintList = null
        binding.btnSubtitleTracks.background = obsidianPill("#24FFFFFF", "#09090D")
        (binding.btnSubtitleTracks as? android.widget.TextView)?.setTextColor(Color.parseColor("#E4E4E7"))
        blackOutAncestors(binding.btnSyncNow)
        binding.btnSyncNow.backgroundTintList = null
        binding.btnSyncNow.background = GradientDrawable().apply { setColor(Color.parseColor("#0B0A0D")); setStroke(dp(1), Color.argb(110, Color.red(s), Color.green(s), Color.blue(s))); cornerRadius = dp(999).toFloat() }
        (binding.btnSyncNow as? android.widget.TextView)?.setTextColor(s)
        blackOutAncestors(binding.btnVlcAspect)
        binding.btnVlcAspect.backgroundTintList = null
        binding.btnVlcAspect.background = obsidianPill("#24FFFFFF", "#09090D")
        (binding.btnVlcAspect as? android.widget.TextView)?.setTextColor(Color.parseColor("#E4E4E7"))
        blackOutAncestors(binding.btnFullscreen)
        binding.btnFullscreen.backgroundTintList = null
        binding.btnFullscreen.background = GradientDrawable().apply { setColor(Color.parseColor("#0B0A0D")); setStroke(dp(1), Color.argb(110, Color.red(s), Color.green(s), Color.blue(s))); cornerRadius = dp(999).toFloat() }
        (binding.btnFullscreen as? android.widget.TextView)?.setTextColor(s)
        blackOutAncestors(binding.btnPickLocalVideo)
        binding.btnPickLocalVideo.backgroundTintList = null
        binding.btnPickLocalVideo.background = obsidianPill("#24FFFFFF", "#09090D")
        (binding.btnPickLocalVideo as? android.widget.TextView)?.setTextColor(Color.parseColor("#E4E4E7"))
        blackOutAncestors(binding.btnQueue)
        binding.btnQueue.backgroundTintList = null
        binding.btnQueue.background = obsidianPill("#24FFFFFF", "#09090D")
        (binding.btnQueue as? android.widget.TextView)?.setTextColor(Color.parseColor("#E4E4E7"))
        blackOutAncestors(binding.btnPip)
        binding.btnPip.backgroundTintList = null
        binding.btnPip.background = obsidianPill("#24FFFFFF", "#09090D")
        (binding.btnPip as? android.widget.TextView)?.setTextColor(Color.parseColor("#E4E4E7"))
        blackOutAncestors(binding.etMediaUrl)
        binding.etMediaUrl.background = obsidianPill("#26FFFFFF", "#07070A", 14)
        binding.etMediaUrl.setTextColor(Color.WHITE)
        binding.etMediaUrl.setHintTextColor(Color.parseColor("#52525B"))
        binding.btnLoadMedia.backgroundTintList = null
        binding.btnLoadMedia.background = metalBtn(14)
        (binding.btnLoadMedia as? android.widget.TextView)?.setTextColor(Color.WHITE)
        val cDock = binding.etChatInput.parent as? ViewGroup
        if (cDock != null && cDock !== binding.roomContainer) {
            cDock.background = GradientDrawable().apply {
                setColor(Color.BLACK)
                setStroke((1.15f * d).toInt().coerceAtLeast(1), Color.argb(145, Color.red(p), Color.green(p), Color.blue(p)))
                cornerRadius = dp(26).toFloat()
            }
        }
        binding.btnSendChat.backgroundTintList = null
        binding.btnSendChat.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(p, s)).apply { shape = GradientDrawable.OVAL }
    }

    private fun startVaultCheckpoints() {
        lastVaultSavedPosMs = -1L
        mainHandler.removeCallbacks(vaultCheckpointRunnable)
        mainHandler.postDelayed(vaultCheckpointRunnable, 15_000L)
    }

    private fun stopVaultCheckpointsAndSave() {
        saveCurrentScreeningProgress(force = true)
        mainHandler.removeCallbacks(vaultCheckpointRunnable)
        mainHandler.removeCallbacks(pendingResumeWatcher)
        pendingResumePosMs = 0L
    }

    private fun saveCurrentScreeningProgress(force: Boolean) {
        if (currentRoomCode.isBlank()) return
        val p = exoPlayer ?: return
        val pos = p.currentPosition
        val dur = p.duration.coerceAtLeast(0L)
        if (!force && kotlin.math.abs(pos - lastVaultSavedPosMs) < 4_500L) return
        val pastedUrl = binding.etMediaUrl.text?.toString().orEmpty().trim()
        val mediaUri = p.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty()
        val isHttpUrl = pastedUrl.startsWith("http://", true) || pastedUrl.startsWith("https://", true)
        val isLocal = !isHttpUrl && (mediaUri.startsWith("content://", true) || mediaUri.startsWith("file://", true) || mediaUri.contains("127.0.0.1") || mediaUri.contains("localhost"))
        val rawTitle = binding.tvVlcTitle.text?.toString().orEmpty().trim()
        val cleanTitle = if (rawTitle.equals("naanam ondo ninak", true)) "" else rawTitle
        if (!isHttpUrl && !isLocal && cleanTitle.isBlank()) return
        lastVaultSavedPosMs = pos
        ScreeningVault.save(
            ctx = this,
            title = cleanTitle.ifBlank { if (isLocal) "Local Movie File" else "Web Stream" },
            sourceUrl = if (isHttpUrl) pastedUrl else "",
            isLocalFile = isLocal,
            positionMs = pos,
            durationMs = dur,
            roomCode = currentRoomCode,
            roomPassword = currentRoomPassword
        )
    }

    private fun refreshContinueScreeningCard(heroOverride: AvengerHero? = null) {
        val saved = ScreeningVault.load(this)
        if (saved == null) {
            binding.cardContinueScreening.visibility = View.GONE
            return
        }
        val hero = heroOverride ?: AvengersTheme.forAvatar(SocialStore.getProfile(this).avatarEmoji)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val pCol = hero.primaryColor
        val sCol = hero.secondaryColor
        val pDark = Color.rgb((Color.red(pCol) * 0.56f).toInt(), (Color.green(pCol) * 0.56f).toInt(), (Color.blue(pCol) * 0.56f).toInt())

        binding.cardContinueScreening.visibility = View.VISIBLE
        binding.cardContinueScreening.background = GradientDrawable().apply {
            setColor(Color.parseColor("#EB060609"))
            setStroke((1.15f * d).toInt().coerceAtLeast(1), Color.argb(150, Color.red(pCol), Color.green(pCol), Color.blue(pCol)))
            cornerRadius = dp(20).toFloat()
        }
        binding.tvVaultBadge.setTextColor(sCol)
        binding.tvVaultTitle.text = saved.title
        val timeText = if (saved.durationMs > 0L) {
            "${ScreeningVault.formatTime(saved.positionMs)} / ${ScreeningVault.formatTime(saved.durationMs)}"
        } else {
            ScreeningVault.formatTime(saved.positionMs)
        }
        val srcTag = if (saved.isLocalFile) "LOCAL FILE" else if (saved.sourceUrl.contains("youtu", true)) "YOUTUBE" else if (saved.sourceUrl.contains("drive.google", true)) "GOOGLE DRIVE" else "STREAM"
        binding.tvVaultMeta.text = "$timeText  •  $srcTag"
        binding.pbVaultProgress.progress = saved.progressPercent()
        binding.pbVaultProgress.progressTintList = android.content.res.ColorStateList.valueOf(pCol)
        binding.btnContinueScreening.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(pDark, pCol)).apply {
            setStroke(dp(1), Color.argb(160, Color.red(sCol), Color.green(sCol), Color.blue(sCol)))
            cornerRadius = dp(13).toFloat()
        }
        binding.btnContinueScreening.text = if (saved.isLocalFile) {
            "▶  OPEN BAY & PICK FILE (${ScreeningVault.formatTime(saved.positionMs)})  ›"
        } else {
            "▶  RESUME AT ${ScreeningVault.formatTime(saved.positionMs)}  ›"
        }
    }

    private fun resumeFromScreeningVault() {
        val saved = ScreeningVault.load(this) ?: return
        val nameInput = binding.etDisplayName.text?.toString().orEmpty().trim()
        if (nameInput.isNotBlank()) myDisplayName = nameInput
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val code = saved.roomCode.ifBlank { (1..6).map { chars.random() }.joinToString("") }

        pendingResumePosMs = saved.positionMs
        pendingResumeDeadlineMs = System.currentTimeMillis() + 60_000L

        enterRoom(code, saved.roomPassword, host = true)

        if (!saved.isLocalFile && saved.sourceUrl.isNotBlank()) {
            binding.etMediaUrl.setText(saved.sourceUrl)
            mainHandler.postDelayed({ binding.btnLoadMedia.performClick() }, 900L)
        } else {
            Toast.makeText(this, "Pick '${saved.title}' — auto-jumping to ${ScreeningVault.formatTime(saved.positionMs)}", Toast.LENGTH_LONG).show()
        }
        mainHandler.removeCallbacks(pendingResumeWatcher)
        mainHandler.postDelayed(pendingResumeWatcher, 1200L)
    }

    private fun containsPlayerView(v: View): Boolean {
        if (v.javaClass.simpleName.contains("PlayerView", ignoreCase = true)) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (containsPlayerView(v.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun findVideoOverlayRoot(): ViewGroup? {
        var cur: View = binding.tvVlcTitle
        while (true) {
            val p = cur.parent as? ViewGroup ?: return cur as? ViewGroup
            if (p === binding.roomContainer || p.javaClass.simpleName.contains("PlayerView", ignoreCase = true)) {
                return cur as? ViewGroup
            }
            for (i in 0 until p.childCount) {
                val sib = p.getChildAt(i)
                if (sib !== cur && containsPlayerView(sib)) {
                    return cur as? ViewGroup
                }
            }
            cur = p
        }
    }

    private fun isInsideVideoOverlay(v: View): Boolean {
        val root = findVideoOverlayRoot() ?: return false
        var cur: android.view.ViewParent? = v.parent
        while (cur is View) {
            if (cur === root) return true
            cur = cur.parent
        }
        return v === root
    }

    private fun applyCleanFullscreenOverlay() {
        val overlay = findVideoOverlayRoot() ?: return
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        fun containsTarget(root: View, target: View): Boolean {
            if (root === target) return true
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    if (containsTarget(root.getChildAt(i), target)) return true
                }
            }
            return false
        }

        fun containsSeek(v: View): Boolean {
            if (v is android.widget.SeekBar || v.javaClass.simpleName.contains("TimeBar", ignoreCase = true)) return true
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    if (containsSeek(v.getChildAt(i))) return true
                }
            }
            return false
        }

        fun isEmojiPill(vg: ViewGroup): Boolean {
            if (vg.childCount < 5) return false
            var emojis = 0
            for (i in 0 until vg.childCount) {
                val tv = vg.getChildAt(i) as? android.widget.TextView ?: continue
                if (tv.text.isNotEmpty() && tv.text.length <= 4) emojis++
            }
            return emojis >= 4
        }

        fun clearContainers(vg: ViewGroup) {
            for (i in 0 until vg.childCount) {
                val c = vg.getChildAt(i)
                if (c is ViewGroup) {
                    if (isEmojiPill(c)) {
                        c.background = GradientDrawable().apply {
                            setColor(Color.argb(130, 0, 0, 0))
                            setStroke(dp(1), Color.argb(55, 255, 255, 255))
                            cornerRadius = dp(999).toFloat()
                        }
                    } else if (c.layoutParams?.width == ViewGroup.LayoutParams.WRAP_CONTENT &&
                        !containsTarget(c, binding.tvVlcTitle) && !containsSeek(c)) {
                        // Keep compact button pills untouched
                    } else {
                        c.background = null
                        clearContainers(c)
                    }
                } else if (c !is android.widget.TextView &&
                    c !is android.widget.ImageView &&
                    c !is android.widget.SeekBar &&
                    !c.javaClass.simpleName.contains("TimeBar", ignoreCase = true)) {
                    c.background = null
                }
            }
        }

        overlay.background = null
        clearContainers(overlay)

        // Subtle transparent-to-translucent fades ONLY on top & bottom edges (zero solid black block)
        for (i in 0 until overlay.childCount) {
            val child = overlay.getChildAt(i)
            when {
                containsTarget(child, binding.tvVlcTitle) -> {
                    child.background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.argb(115, 0, 0, 0), Color.TRANSPARENT)
                    )
                }
                containsSeek(child) -> {
                    child.background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.TRANSPARENT, Color.argb(35, 0, 0, 0), Color.argb(120, 0, 0, 0))
                    )
                }
            }
        }
    }

    private val rehideSystemBarsRunnable = Runnable {
        if (isRoomFullscreen()) enforceImmersiveFullscreen()
    }

    private fun isRoomFullscreen(): Boolean {
        return isFullscreen
    }

    private fun enforceImmersiveFullscreen() {
        if (!isRoomFullscreen()) return
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val ctrl = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            ctrl.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                    or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
        }
    }

    private fun installImmersiveFullscreenGuard() {
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
            if (isRoomFullscreen()) {
                val barsVisible = insets.isVisible(
                    androidx.core.view.WindowInsetsCompat.Type.statusBars() or
                    androidx.core.view.WindowInsetsCompat.Type.navigationBars()
                )
                if (barsVisible) {
                    mainHandler.removeCallbacks(rehideSystemBarsRunnable)
                    mainHandler.postDelayed(rehideSystemBarsRunnable, 2500L)
                }
            }
            androidx.core.view.ViewCompat.onApplyWindowInsets(v, insets)
        }
    }

    private fun onFullscreenScreenTouched() {
        if (!isRoomFullscreen()) return
        mainHandler.removeCallbacks(rehideSystemBarsRunnable)
        mainHandler.postDelayed(rehideSystemBarsRunnable, 120L)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus && currentRoomCode.isNotBlank()) applyCrispVideoWindowMode(true)
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isRoomFullscreen()) enforceImmersiveFullscreen()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        onFullscreenScreenTouched()
    }

    private fun applyCrispVideoWindowMode(active: Boolean) {
        @Suppress("DEPRECATION")
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        val lp = window.attributes
        lp.rotationAnimation = android.view.WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            lp.blurBehindRadius = 0
            try { window.setBackgroundBlurRadius(0) } catch (_: Exception) {}
            window.decorView.setRenderEffect(null)
            binding.roomContainer.setRenderEffect(null)
        }
        window.attributes = lp
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            window.colorMode = if (active) {
                android.content.pm.ActivityInfo.COLOR_MODE_HDR
            } else {
                android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
            }
        }
    }

    private var pendingPortalJoin = false
    private var savedJoinBtnLabel: CharSequence? = null
    private val portalRevealRunnable = Runnable {
        if (pendingPortalJoin) triggerVerifiedPortalReveal()
    }
    private val portalTimeoutRunnable = Runnable {
        if (pendingPortalJoin) {
            abortPortalJoin("Connection timed out — check internet and retry")
        }
    }

    private fun restoreJoinButton() {
        binding.btnJoinRoom.isEnabled = true
        val tv = binding.btnJoinRoom as? android.widget.TextView
        if (tv != null && savedJoinBtnLabel != null) {
            tv.text = savedJoinBtnLabel
        }
    }

    private fun startVerifiedPortalJoin(code: String, pass: String) {
        if (pendingPortalJoin) return
        // Dismiss keyboard so the Sling-Ring portal opens cleanly across the full screen
        currentFocus?.let { focused ->
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.hideSoftInputFromWindow(focused.windowToken, 0)
            focused.clearFocus()
        }
        val tv = binding.btnJoinRoom as? android.widget.TextView
        if (tv != null) {
            if (savedJoinBtnLabel == null) savedJoinBtnLabel = tv.text
            tv.text = "VERIFYING PORTAL..."
        }
        binding.btnJoinRoom.isEnabled = false
        pendingPortalJoin = true
        mainHandler.removeCallbacks(portalRevealRunnable)
        mainHandler.removeCallbacks(portalTimeoutRunnable)
        mainHandler.postDelayed(portalTimeoutRunnable, 6500L)
        enterRoom(code, pass, host = false)
    }

    private fun scheduleVerifiedPortalReveal() {
        if (!pendingPortalJoin) return
        mainHandler.removeCallbacks(portalTimeoutRunnable)
        mainHandler.removeCallbacks(portalRevealRunnable)
        // Brief window so any retained host packet with a wrong password triggers onDecryptFailed first
        mainHandler.postDelayed(portalRevealRunnable, 950L)
    }

    private fun triggerVerifiedPortalReveal() {
        if (!pendingPortalJoin) return
        pendingPortalJoin = false
        mainHandler.removeCallbacks(portalRevealRunnable)
        mainHandler.removeCallbacks(portalTimeoutRunnable)
        restoreJoinButton()

        val hostRoot = findViewById<ViewGroup>(android.R.id.content)
        if (hostRoot == null) {
            binding.lobbyContainer.visibility = View.GONE
            binding.roomContainer.visibility = View.VISIBLE
            ViewCompat.requestApplyInsets(binding.rootContainer)
            return
        }
        SlingRingPortalView.play(
            hostRoot = hostRoot,
            onPortalOpen = {
                if (currentRoomCode.isNotBlank()) {
                    binding.lobbyContainer.visibility = View.GONE
                    binding.roomContainer.visibility = View.VISIBLE
                    ViewCompat.requestApplyInsets(binding.rootContainer)
                }
            }
        )
    }

    private fun abortPortalJoin(reason: String) {
        if (!pendingPortalJoin) return
        pendingPortalJoin = false
        mainHandler.removeCallbacks(portalRevealRunnable)
        mainHandler.removeCallbacks(portalTimeoutRunnable)
        restoreJoinButton()
        leaveRoom()
        Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(portalRevealRunnable)
        mainHandler.removeCallbacks(portalTimeoutRunnable)
        mainHandler.removeCallbacks(rehideSystemBarsRunnable)
        stopVaultCheckpointsAndSave()
        roomMiniDmDialog?.dismiss()
        socialListener?.let { SocialNetworkManager.removeListener(it) }
        if (isFinishing) {
            RoomKeepAliveService.stop(this)
            clearTempMediaCache()
        }
        super.onDestroy()
        cancelVoiceRecording()
        stopVoicePlayer()
        mainHandler.removeCallbacksAndMessages(null)
        cloudflareTunnel?.stop()
        localMediaServer?.stop()
        syncClient?.stop()
        exoPlayer?.release()
        exoPlayer = null
    }
}
