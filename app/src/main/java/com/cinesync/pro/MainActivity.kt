@file:OptIn(UnstableApi::class)

package com.cinesync.pro

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import com.cinesync.pro.databinding.ActivityMainBinding
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val prefs by lazy { getSharedPreferences("cinesync_pro_prefs", MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())

    // Identity & Room
    private val myUserId = UUID.randomUUID().toString().take(8)
    private var myDisplayName = "Viewer"
    private var currentRoomCode = ""
    private var isHost = false
    private var isFullscreen = false

    // Media Engines
    private var exoPlayer: ExoPlayer? = null
    private var youtubePlayer: YouTubePlayer? = null
    private var youtubeReady = false
    private var pendingYouTubeId: String? = null
    private var pendingYouTubeStartSec: Float = 0f
    private var ytCurrentSecond: Float = 0f
    private var ytIsPlaying: Boolean = false

    // Active Media State
    private var activeSourceType = SourceType.NONE
    private var activeRawInput = ""
    private var activePlayableUrlOrId = ""
    private var activeLocalUri: Uri? = null
    private var latestRemoteState: RoomState? = null
    private var suppressSyncBroadcast = false

    // Aspect ratio cycle
    private val aspectModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill"
    )
    private var aspectIndex = 0

    // Networking & Chat
    private var syncClient: MqttSyncClient? = null
    private val chatAdapter = ChatAdapter()

    // Host heartbeat every 3 seconds
    private val hostHeartbeat = object : Runnable {
        override fun run() {
            if (isHost && activeSourceType != SourceType.NONE && activeSourceType != SourceType.LOCAL) {
                broadcastCurrentState()
            }
            mainHandler.postDelayed(this, 3000L)
        }
    }

    // SAF Pickers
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
            attachExternalSubtitle(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        myDisplayName = prefs.getString("display_name", "CineFan") ?: "CineFan"
        binding.etDisplayName.setText(myDisplayName)

        setupChatRecycler()
        setupExoPlayer()
        setupYouTubePlayer()
        setupClickListeners()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreen) {
                    setFullscreenMode(false)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        handleDeepLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "cinesync" && data.host == "room") {
            val code = data.pathSegments.firstOrNull()?.uppercase()?.trim()
            if (!code.isNullOrEmpty()) {
                binding.etRoomCode.setText(code)
                enterRoom(code, host = false)
            }
        }
    }

    private fun setupChatRecycler() {
        binding.rvChat.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.rvChat.adapter = chatAdapter
    }

    private fun setupExoPlayer() {
        val okHttp = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) CineSyncPro/1.0")
                    .build()
                chain.proceed(req)
            }
            .build()

        val httpFactory = OkHttpDataSource.Factory(okHttp)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        // Enables Jellyfin FFmpeg software decoder for Dolby AC3/EAC3/DTS/TrueHD/Opus/FLAC
        val renderersFactory = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build().apply {
                addListener(object : Player.Listener {
                    override fun onTracksChanged(tracks: Tracks) {
                        updateTrackBadges()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isHost && !suppressSyncBroadcast && activeSourceType != SourceType.YOUTUBE) {
                            broadcastCurrentState()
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
                            broadcastCurrentState()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val hint = if (activeSourceType == SourceType.DRIVE) {
                            "Drive stream failed (${error.errorCodeName}). Ensure link is 'Anyone with link' or add a free Drive API key in Settings."
                        } else {
                            "Playback error: ${error.errorCodeName}"
                        }
                        addSystemMessage(hint)
                        Toast.makeText(this@MainActivity, hint, Toast.LENGTH_LONG).show()
                    }
                })
            }

        binding.exoPlayerView.player = exoPlayer
        binding.exoPlayerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                binding.fullscreenHud.visibility =
                    if (isFullscreen && visibility == View.VISIBLE) View.VISIBLE else View.GONE
            }
        )

        // Premium crisp cinema subtitle styling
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
            setFractionalTextSize(0.058f)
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
                            broadcastCurrentState()
                        }
                    }
                    PlayerConstants.PlayerState.PAUSED -> {
                        ytIsPlaying = false
                        if (isHost && !suppressSyncBroadcast && activeSourceType == SourceType.YOUTUBE) {
                            broadcastCurrentState()
                        }
                    }
                    else -> {}
                }
            }
        }, true, options)
    }

    private fun setupClickListeners() {
        binding.btnLobbySettings.setOnClickListener { showSettingsDialog() }

        binding.btnCreateRoom.setOnClickListener {
            saveDisplayName()
            val code = generateRoomCode()
            enterRoom(code, host = true)
        }

        binding.btnJoinRoom.setOnClickListener {
            saveDisplayName()
            val code = binding.etRoomCode.text.toString().trim().uppercase()
            if (code.length < 4) {
                Toast.makeText(this, "Enter a valid room code", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            enterRoom(code, host = false)
        }

        binding.btnLeaveRoom.setOnClickListener { leaveRoom() }

        binding.btnShareInvite.setOnClickListener {
            val invite = "Join my CineSync Pro Watch Party!\nRoom Code: $currentRoomCode\nDirect Link: cinesync://room/$currentRoomCode"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, invite)
            }
            startActivity(Intent.createChooser(intent, "Invite Friends"))
        }

        binding.btnLoadMedia.setOnClickListener {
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

        val openAudio = View.OnClickListener {
            if (activeSourceType == SourceType.YOUTUBE) {
                Toast.makeText(
                    this,
                    "Use YouTube's gear icon for YouTube audio tracks",
                    Toast.LENGTH_SHORT
                ).show()
                return@OnClickListener
            }
            exoPlayer?.let { TrackManager.showAudioTrackSheet(this, it) }
        }

        val openSubs = View.OnClickListener {
            if (activeSourceType == SourceType.YOUTUBE) {
                Toast.makeText(
                    this,
                    "Use YouTube's CC icon for YouTube captions",
                    Toast.LENGTH_SHORT
                ).show()
                return@OnClickListener
            }
            exoPlayer?.let { player ->
                TrackManager.showSubtitleTrackSheet(this, player) {
                    pickExternalSubLauncher.launch(
                        arrayOf("text/*", "application/x-subrip", "application/octet-stream")
                    )
                }
            }
        }

        binding.btnAudioTracks.setOnClickListener(openAudio)
        binding.btnFsAudio.setOnClickListener(openAudio)
        binding.btnSubtitleTracks.setOnClickListener(openSubs)
        binding.btnFsSubs.setOnClickListener(openSubs)

        binding.btnSyncNow.setOnClickListener {
            if (isHost) {
                broadcastCurrentState()
                addSystemMessage("Broadcasted exact timestamp to room.")
            } else {
                val state = latestRemoteState
                if (state != null) {
                    applyRemoteState(state, forceSeek = true)
                    addSystemMessage("Force-synced to host.")
                } else {
                    Toast.makeText(this, "Waiting for host playback state...", Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnAspect.setOnClickListener {
            aspectIndex = (aspectIndex + 1) % aspectModes.size
            val (mode, label) = aspectModes[aspectIndex]
            binding.exoPlayerView.resizeMode = mode
            binding.btnAspect.text = label
        }

        binding.btnFullscreen.setOnClickListener { setFullscreenMode(true) }
        binding.btnExitFullscreen.setOnClickListener { setFullscreenMode(false) }

        // Chat
        binding.btnSendChat.setOnClickListener { sendChatMessage() }
        binding.etChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendChatMessage()
                true
            } else false
        }

        // Reactions
        binding.reactFire.setOnClickListener { sendReaction("🔥") }
        binding.reactLaugh.setOnClickListener { sendReaction("😂") }
        binding.reactShock.setOnClickListener { sendReaction("😱") }
        binding.reactHeart.setOnClickListener { sendReaction("❤️") }
        binding.reactClap.setOnClickListener { sendReaction("👏") }
    }

    private fun enterRoom(code: String, host: Boolean) {
        currentRoomCode = code
        isHost = host
        chatAdapter.clear()

        binding.lobbyContainer.visibility = View.GONE
        binding.roomContainer.visibility = View.VISIBLE
        binding.tvRoomTitle.text = "ROOM • $code  (${if (host) "HOST" else "GUEST"})"
        updateSyncPill("Connecting to Global Sync...", "#F59E0B")

        syncClient?.stop()
        syncClient = MqttSyncClient(
            roomCode = code,
            onConnected = {
                runOnUiThread {
                    updateSyncPill("LIVE GLOBAL SYNC • CONNECTED", "#22C55E")
                    addSystemMessage("Connected to Room $code as ${if (isHost) "Host" else "Guest"}.")
                    val joinNotice = ChatMessage(
                        senderId = myUserId,
                        senderName = myDisplayName,
                        isHost = isHost,
                        text = "$myDisplayName joined the cinema room.",
                        timestampMs = System.currentTimeMillis(),
                        isSystem = true
                    )
                    syncClient?.publishChat(joinNotice.toJson())
                }
            },
            onDisconnected = { reason ->
                runOnUiThread {
                    updateSyncPill("Reconnecting ($reason)...", "#F59E0B")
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
                    chatAdapter.addMessage(msg)
                    binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1)
                }
            },
            onReactionReceived = { emoji ->
                runOnUiThread { spawnFloatingReaction(emoji) }
            }
        ).also { it.start() }

        mainHandler.removeCallbacks(hostHeartbeat)
        if (isHost) {
            mainHandler.postDelayed(hostHeartbeat, 3000L)
        }
    }

    private fun leaveRoom() {
        setFullscreenMode(false)
        mainHandler.removeCallbacks(hostHeartbeat)
        syncClient?.stop()
        syncClient = null
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        youtubePlayer?.pause()
        activeSourceType = SourceType.NONE
        activeRawInput = ""
        activePlayableUrlOrId = ""
        latestRemoteState = null

        binding.exoPlayerView.visibility = View.GONE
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
        activeSourceType = media.sourceType
        activeRawInput = media.rawInput
        activePlayableUrlOrId = media.playableUrlOrId
        activeLocalUri = null
        binding.emptyStageOverlay.visibility = View.GONE

        if (media.sourceType == SourceType.YOUTUBE) {
            exoPlayer?.pause()
            binding.exoPlayerView.visibility = View.GONE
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
            binding.exoPlayerView.visibility = View.VISIBLE

            val item = MediaItem.fromUri(media.playableUrlOrId)
            exoPlayer?.apply {
                setMediaItem(item, startPosMs)
                prepare()
                playWhenReady = autoPlay
            }
        }

        addSystemMessage("Loaded: ${media.displayTitle}")

        if (shouldBroadcast) {
            if (!isHost) {
                isHost = true
                binding.tvRoomTitle.text = "ROOM • $currentRoomCode  (HOST)"
                mainHandler.removeCallbacks(hostHeartbeat)
                mainHandler.postDelayed(hostHeartbeat, 3000L)
            }
            broadcastCurrentState()
        }
    }

    private fun loadLocalVideo(uri: Uri) {
        activeSourceType = SourceType.LOCAL
        activeLocalUri = uri
        activePlayableUrlOrId = uri.toString()
        activeRawInput = uri.toString()
        binding.emptyStageOverlay.visibility = View.GONE
        youtubePlayer?.pause()
        binding.youtubePlayerView.visibility = View.GONE
        binding.exoPlayerView.visibility = View.VISIBLE

        val item = MediaItem.fromUri(uri)
        exoPlayer?.apply {
            setMediaItem(item, 0L)
            prepare()
            playWhenReady = true
        }
        addSystemMessage("Loaded local video file (multi-audio & subtitles active).")
    }

    private fun attachExternalSubtitle(subUri: Uri) {
        val player = exoPlayer ?: return
        val currentUrl = if (activeSourceType == SourceType.LOCAL) {
            activeLocalUri?.toString()
        } else {
            activePlayableUrlOrId
        } ?: return

        val path = subUri.toString().lowercase()
        val mime = when {
            path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }

        val subConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
            .setMimeType(mime)
            .setLanguage("ext")
            .setLabel("External Subtitle")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()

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
        addSystemMessage("Attached external subtitle file.")
    }

    private fun broadcastCurrentState() {
        val posMs = when (activeSourceType) {
            SourceType.YOUTUBE -> (ytCurrentSecond * 1000f).toLong()
            SourceType.DRIVE, SourceType.DIRECT -> exoPlayer?.currentPosition ?: 0L
            else -> return
        }
        val playing = when (activeSourceType) {
            SourceType.YOUTUBE -> ytIsPlaying
            else -> exoPlayer?.isPlaying ?: false
        }
        val state = RoomState(
            sourceType = activeSourceType,
            mediaRaw = activeRawInput,
            playableUrlOrId = activePlayableUrlOrId,
            isPlaying = playing,
            positionMs = posMs,
            updatedAtMs = System.currentTimeMillis(),
            hostId = myUserId,
            hostName = myDisplayName
        )
        syncClient?.publishState(state.toJson())
    }

    private fun applyRemoteState(state: RoomState, forceSeek: Boolean) {
        if (state.sourceType == SourceType.NONE || state.mediaRaw.isBlank()) return
        suppressSyncBroadcast = true
        try {
            val now = System.currentTimeMillis()
            val networkLagMs = if (state.isPlaying) (now - state.updatedAtMs).coerceIn(0L, 15_000L) else 0L
            val targetPosMs = (state.positionMs + networkLagMs).coerceAtLeast(0L)

            // Switch media if host loaded a different video
            if (state.mediaRaw != activeRawInput || state.sourceType != activeSourceType) {
                val apiKey = prefs.getString("drive_api_key", "") ?: ""
                val resolved = MediaResolver.resolve(state.mediaRaw, apiKey) ?: ResolvedMedia(
                    sourceType = state.sourceType,
                    rawInput = state.mediaRaw,
                    playableUrlOrId = state.playableUrlOrId,
                    displayTitle = "Synced Video"
                )
                loadMedia(resolved, startPosMs = targetPosMs, autoPlay = state.isPlaying, shouldBroadcast = false)
                updateSyncPill("SYNCED TO ${state.hostName.uppercase()}", "#22C55E")
                return
            }

            if (state.sourceType == SourceType.YOUTUBE) {
                val driftMs = targetPosMs - (ytCurrentSecond * 1000f).toLong()
                if (forceSeek || abs(driftMs) > 1500L) {
                    youtubePlayer?.seekTo(targetPosMs / 1000f)
                }
                if (state.isPlaying && !ytIsPlaying) youtubePlayer?.play()
                else if (!state.isPlaying && ytIsPlaying) youtubePlayer?.pause()

                updateSyncPill("SYNCED (YT • ${abs(driftMs)}ms)", "#22C55E")
            } else {
                val player = exoPlayer ?: return
                val driftMs = targetPosMs - player.currentPosition
                when {
                    forceSeek || abs(driftMs) > 1500L -> {
                        player.playbackParameters = PlaybackParameters(1.0f)
                        player.seekTo(targetPosMs)
                        updateSyncPill("RESYNCED (${abs(driftMs)}ms)", "#22D3EE")
                    }
                    abs(driftMs) in 400L..1500L && state.isPlaying -> {
                        // Smooth speed-nudge drift correction (zero audio stutter)
                        val nudge = if (driftMs > 0) 1.05f else 0.95f
                        player.playbackParameters = PlaybackParameters(nudge)
                        updateSyncPill("SMOOTH SYNC (${driftMs}ms)", "#F59E0B")
                    }
                    else -> {
                        if (player.playbackParameters.speed != 1.0f) {
                            player.playbackParameters = PlaybackParameters(1.0f)
                        }
                        updateSyncPill("LOCKED SYNC (${abs(driftMs)}ms)", "#22C55E")
                    }
                }
                if (player.playWhenReady != state.isPlaying) {
                    player.playWhenReady = state.isPlaying
                }
            }
        } finally {
            mainHandler.postDelayed({ suppressSyncBroadcast = false }, 350L)
        }
    }

    private fun updateTrackBadges() {
        val audioCount = TrackManager.countTracks(exoPlayer, C.TRACK_TYPE_AUDIO)
        val subCount = TrackManager.countTracks(exoPlayer, C.TRACK_TYPE_TEXT)
        binding.btnAudioTracks.text = if (audioCount > 0) "Audio ($audioCount)" else "Audio Tracks"
        binding.btnSubtitleTracks.text = if (subCount > 0) "Subs ($subCount)" else "Subtitles"
        binding.btnFsAudio.text = if (audioCount > 0) "Audio ($audioCount)" else "Audio"
        binding.btnFsSubs.text = if (subCount > 0) "Subs ($subCount)" else "Subs"
    }

    private fun setFullscreenMode(enable: Boolean) {
        isFullscreen = enable
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enable) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            binding.topHeaderBar.visibility = View.GONE
            binding.lowerPanel.visibility = View.GONE
            binding.fullscreenHud.visibility = View.GONE
            binding.exoPlayerView.hideController()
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
            binding.fullscreenHud.visibility = View.GONE
            val heightPx = (230 * resources.displayMetrics.density).toInt()
            binding.playerStage.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            )
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun sendChatMessage() {
        val text = binding.etChatInput.text.toString().trim()
        if (text.isEmpty()) return
        binding.etChatInput.setText("")
        val msg = ChatMessage(
            senderId = myUserId,
            senderName = myDisplayName,
            isHost = isHost,
            text = text,
            timestampMs = System.currentTimeMillis()
        )
        syncClient?.publishChat(msg.toJson())
    }

    private fun sendReaction(emoji: String) {
        syncClient?.publishReaction(emoji)
    }

    private fun spawnFloatingReaction(emoji: String) {
        val tv = TextView(this).apply {
            text = emoji
            textSize = 28f
            alpha = 1f
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            marginEnd = (24..140).random()
            bottomMargin = 20
        }
        binding.reactionOverlay.addView(tv, params)
        tv.animate()
            .translationY(-320f)
            .alpha(0f)
            .scaleX(1.4f)
            .scaleY(1.4f)
            .setDuration(1400L)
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

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(hostHeartbeat)
        syncClient?.stop()
        exoPlayer?.release()
        exoPlayer = null
    }
}
