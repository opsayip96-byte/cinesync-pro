package com.cinesync.pro

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PrivateChatActivity : AppCompatActivity(), SocialNetworkManager.Listener {

    companion object {
        const val EXTRA_FRIEND_ID = "extra_friend_id"
    }

    private lateinit var peerId: String
    private lateinit var myId: String
    private lateinit var rv: RecyclerView
    private lateinit var etInput: EditText
    private lateinit var tvName: TextView
    private lateinit var tvHeroTag: TextView
    private lateinit var tvAvatar: TextView
    private lateinit var tvStatus: TextView
    private lateinit var viewAccentLine: View
    private lateinit var composerDock: LinearLayout
    private lateinit var btnSend: TextView
    private lateinit var adapter: DmAdapter

    private val handler = Handler(Looper.getMainLooper())
    private var peerIsTyping = false
    private var lastTypingSent = 0L
    private var sentTypingOn = false
    private val clearPeerTyping = Runnable { peerIsTyping = false; refreshHeader() }
    private val stopMyTyping = Runnable {
        if (sentTypingOn) {
            sentTypingOn = false
            SocialNetworkManager.sendDmTyping(peerId, false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_private_chat)

        // Edge-to-edge pitch-black system bars + exact clearance above 3-button nav bar & keyboard
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.BLACK
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.BLACK
        val ctrl = WindowCompat.getInsetsController(window, window.decorView)
        ctrl.isAppearanceLightStatusBars = false
        ctrl.isAppearanceLightNavigationBars = false

        val rootView = findViewById<View>(R.id.dmRootContainer)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(sys.left, sys.top, sys.right, maxOf(sys.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        peerId = intent.getStringExtra(EXTRA_FRIEND_ID).orEmpty().uppercase()
        val peerInit = SocialStore.getFriend(this, peerId)
        if (peerId.isBlank() || peerInit == null) {
            finish()
            return
        }
        val me = SocialStore.getProfile(this)
        myId = me.friendId
        val myHero = AvengersTheme.forAvatar(me.avatarEmoji)
        val peerHero = AvengersTheme.forAvatar(peerInit.avatarEmoji)

        tvName = findViewById(R.id.tvDmPeerName)
        tvHeroTag = findViewById(R.id.tvDmPeerHeroTag)
        tvAvatar = findViewById(R.id.tvDmAvatar)
        tvStatus = findViewById(R.id.tvDmPeerStatus)
        viewAccentLine = findViewById(R.id.viewDmAccentLine)
        composerDock = findViewById(R.id.llDmComposerDock)
        btnSend = findViewById(R.id.btnDmSend)
        rv = findViewById(R.id.rvPrivateChat)
        etInput = findViewById(R.id.etDmInput)

        applyPitchBlackAvengersChrome(myHero)

        findViewById<View>(R.id.btnDmBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnDmVerifyE2ee).setOnClickListener { showSafetyDialog() }
        val openPeerProfile = View.OnClickListener { showPeerProfileDialog() }
        tvAvatar.setOnClickListener(openPeerProfile)
        tvName.setOnClickListener(openPeerProfile)
        tvHeroTag.setOnClickListener(openPeerProfile)
        tvStatus.setOnClickListener(openPeerProfile)
        (tvName.parent as? ViewGroup)?.let { p ->
            if (p.id != R.id.dmRootContainer) p.setOnClickListener(openPeerProfile)
        }

        adapter = DmAdapter(this, myId, peerInit)
        val lm = LinearLayoutManager(this).apply { stackFromEnd = true }
        rv.layoutManager = lm
        rv.adapter = adapter
        rv.addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, oldBottom ->
            if (bottom < oldBottom && adapter.itemCount > 0) {
                rv.post { rv.scrollToPosition(adapter.itemCount - 1) }
            }
        }

        btnSend.setOnClickListener { sendCurrentMessage() }
        etInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                handler.removeCallbacks(stopMyTyping)
                if (!s.isNullOrBlank()) {
                    val now = System.currentTimeMillis()
                    if (!sentTypingOn || now - lastTypingSent > 2200L) {
                        sentTypingOn = true
                        lastTypingSent = now
                        SocialNetworkManager.sendDmTyping(peerId, true)
                    }
                    handler.postDelayed(stopMyTyping, 2800L)
                } else {
                    stopMyTyping.run()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        reloadMessages()
        refreshHeader()
    }

    private fun applyPitchBlackAvengersChrome(hero: AvengerHero) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val p = hero.primaryColor
        val s = hero.secondaryColor

        viewAccentLine.setBackgroundColor(Color.argb(115, Color.red(p), Color.green(p), Color.blue(p)))
        composerDock.background = GradientDrawable().apply {
            setColor(Color.parseColor("#09090C"))
            setStroke((1.2f * d).toInt().coerceAtLeast(1), Color.argb(135, Color.red(p), Color.green(p), Color.blue(p)))
            cornerRadius = dp(26).toFloat()
        }
        btnSend.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(p, s)
        ).apply {
            shape = GradientDrawable.OVAL
        }
    }

    override fun onStart() {
        super.onStart()
        SocialNetworkManager.activeChatPeerId = peerId
        SocialStore.clearUnread(this, peerId)
        SocialNetworkManager.addListener(this)
        SocialNetworkManager.onActivityForeground(this)
        refreshHeader()
    }

    override fun onStop() {
        super.onStop()
        stopMyTyping.run()
        if (SocialNetworkManager.activeChatPeerId == peerId) {
            SocialNetworkManager.activeChatPeerId = null
        }
        SocialNetworkManager.removeListener(this)
        SocialNetworkManager.onActivityBackground()
    }

    private fun sendCurrentMessage() {
        val text = etInput.text.toString().trim()
        if (text.isEmpty()) return
        stopMyTyping.run()
        val sent = SocialNetworkManager.sendDirectMessage(peerId, text)
        if (sent != null) {
            etInput.setText("")
            adapter.append(sent)
            rv.post { if (adapter.itemCount > 0) rv.smoothScrollToPosition(adapter.itemCount - 1) }
        } else {
            Toast.makeText(this, "Unable to encrypt message", Toast.LENGTH_SHORT).show()
        }
    }

    private fun reloadMessages() {
        adapter.setItems(SocialStore.getMessages(this, peerId))
        if (adapter.itemCount > 0) rv.scrollToPosition(adapter.itemCount - 1)
    }

    private fun refreshHeader() {
        val f = SocialStore.getFriend(this, peerId) ?: return
        val hero = AvengersTheme.forAvatar(f.avatarEmoji)
        tvName.text = f.displayName
        tvHeroTag.text = hero.heroName.uppercase()
        tvHeroTag.setTextColor(hero.secondaryColor)
        AvatarPhotoHelper.bindAvatarView(tvAvatar, hero.keyEmoji, f.avatarPhotoB64, hero.primaryColor)
        if (::adapter.isInitialized) adapter.updatePeer(f)

        if (peerIsTyping) {
            tvStatus.text = "● transmitting comms..."
            tvStatus.setTextColor(hero.secondaryColor)
            return
        }
        val pres = SocialNetworkManager.getPresence(peerId)
        when {
            pres.isOnline && pres.statusText.equals("Watching", ignoreCase = true) -> {
                tvStatus.text = "🎬 In Screening Bay"
                tvStatus.setTextColor(Color.parseColor("#FBBF24"))
            }
            pres.isOnline -> {
                tvStatus.text = "⚡ Ready for Battle"
                tvStatus.setTextColor(Color.parseColor("#34D399"))
            }
            else -> {
                tvStatus.text = "○ Off-Grid • Comms deliver when online"
                tvStatus.setTextColor(Color.parseColor("#71717A"))
            }
        }
    }

    private fun showPeerProfileDialog() {
        val peer = SocialStore.getFriend(this, peerId) ?: return
        val hero = AvengersTheme.forAvatar(peer.avatarEmoji)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val pCol = hero.primaryColor
        val sCol = hero.secondaryColor
        val pDark = Color.rgb(
            (Color.red(pCol) * 0.48f).toInt(),
            (Color.green(pCol) * 0.48f).toInt(),
            (Color.blue(pCol) * 0.48f).toInt()
        )

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                setStroke((1.25f * d).toInt().coerceAtLeast(1), Color.argb(185, Color.red(pCol), Color.green(pCol), Color.blue(pCol)))
                cornerRadius = dp(24).toFloat()
            }
        }

        var dlg: AlertDialog? = null

        // Top bar: Dossier tag + Close
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val tvHeader = TextView(this).apply {
            text = "LOKI VARIANT DOSSIER"
            setTextColor(sCol)
            textSize = 10f
            letterSpacing = 0.16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnX = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 15f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            setOnClickListener { dlg?.dismiss() }
        }
        topRow.addView(tvHeader)
        topRow.addView(btnX)
        card.addView(topRow)

        // Large circular avatar (tap to zoom if custom photo is set)
        val tvBigAvatar = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 38f
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply { topMargin = dp(10) }
        }
        AvatarPhotoHelper.bindAvatarView(tvBigAvatar, peer.avatarEmoji, peer.avatarPhotoB64, pCol)
        tvBigAvatar.setOnClickListener {
            val bmp = AvatarPhotoHelper.decodeB64(peer.avatarPhotoB64) ?: return@setOnClickListener
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    setStroke(dp(1), Color.argb(170, Color.red(pCol), Color.green(pCol), Color.blue(pCol)))
                    cornerRadius = dp(20).toFloat()
                }
            }
            val iv = android.widget.ImageView(this).apply {
                setImageBitmap(bmp)
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(260), dp(260))
            }
            box.addView(iv)
            val preview = AlertDialog.Builder(this).setView(box).create()
            preview.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            preview.show()
        }
        card.addView(tvBigAvatar)

        // Name
        card.addView(TextView(this).apply {
            text = peer.displayName
            setTextColor(Color.WHITE)
            textSize = 21f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        })

        // Hero + Realm badge
        card.addView(TextView(this).apply {
            text = "${hero.heroName.uppercase(Locale.US)}  •  ${hero.realm.uppercase(Locale.US)}"
            setTextColor(sCol)
            textSize = 10f
            letterSpacing = 0.10f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0A0A0F"))
                setStroke(dp(1), Color.argb(110, Color.red(pCol), Color.green(pCol), Color.blue(pCol)))
                cornerRadius = dp(999).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(7)
            }
        })

        // Live presence status
        val liveStatus = tvStatus.text?.toString().orEmpty().trim().ifBlank { "Encrypted Comms" }
        card.addView(TextView(this).apply {
            text = liveStatus
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 12f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        })

        // Bio / Quote panel
        val bioBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#07070A"))
                setStroke(dp(1), Color.parseColor("#1FFFFFFF"))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            }
        }
        bioBox.addView(TextView(this).apply {
            text = if (peer.bio.isNotBlank()) "BIO" else "TIMELINE MOTTO"
            setTextColor(Color.parseColor("#71717A"))
            textSize = 9.5f
            letterSpacing = 0.14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        bioBox.addView(TextView(this).apply {
            text = peer.bio.ifBlank { hero.quote }
            setTextColor(Color.parseColor("#E4E4E7"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        })
        card.addView(bioBox)

        // Details panel (Friend ID + Copy, Connected date, E2EE)
        val infoBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#07070A"))
                setStroke(dp(1), Color.parseColor("#1FFFFFFF"))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }

        val idRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        idRow.addView(TextView(this).apply {
            text = "ID: ${peer.friendId}"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        idRow.addView(TextView(this).apply {
            text = "Copy ID"
            setTextColor(sCol)
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F0F14"))
                setStroke(dp(1), Color.argb(120, Color.red(sCol), Color.green(sCol), Color.blue(sCol)))
                cornerRadius = dp(999).toFloat()
            }
            setOnClickListener {
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Friend ID", peer.friendId))
                Toast.makeText(this@PrivateChatActivity, "Copied ${peer.friendId}", Toast.LENGTH_SHORT).show()
            }
        })
        infoBox.addView(idRow)

        val addedStr = SimpleDateFormat("MMM dd, yyyy", Locale.US).format(Date(peer.addedAtMs))
        infoBox.addView(TextView(this).apply {
            text = "Connected since $addedStr  •  AES-256 E2EE"
            setTextColor(Color.parseColor("#71717A"))
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        })
        card.addView(infoBox)

        // Bottom actions: Safety Key + Close
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            }
        }
        val btnVerify = TextView(this).apply {
            text = "Safety Key"
            setTextColor(Color.parseColor("#E4E4E7"))
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#09090D"))
                setStroke(dp(1), Color.parseColor("#2BFFFFFF"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                dlg?.dismiss()
                showSafetyDialog()
            }
        }
        val btnClose = TextView(this).apply {
            text = "Close"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(pDark, pCol)).apply {
                setStroke(dp(1), Color.argb(165, Color.red(sCol), Color.green(sCol), Color.blue(sCol)))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
            setOnClickListener { dlg?.dismiss() }
        }
        btnRow.addView(btnVerify)
        btnRow.addView(btnClose)
        card.addView(btnRow)

        val scroll = android.widget.ScrollView(this).apply { addView(card) }
        dlg = AlertDialog.Builder(this).setView(scroll).create()
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            @Suppress("DEPRECATION")
            clearFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                attributes = attributes.apply { blurBehindRadius = 0 }
            }
        }
        dlg.show()
    }

    private fun showSafetyDialog() {
        val me = SocialStore.getProfile(this)
        val f = SocialStore.getFriend(this, peerId) ?: return
        val key = SocialCrypto.derivePairKey(me.privateKeyB64, f.publicKeyB64, me.friendId, f.friendId)
        val fp = SocialCrypto.safetyFingerprint(key)
        AlertDialog.Builder(this)
            .setTitle("🔒 J.A.R.V.I.S. End-to-End Encrypted")
            .setMessage("Messages with ${f.displayName} are encrypted on-device with ECDH P-256 + AES-256-GCM.\n\nShared Safety Fingerprint:\n$fp\n\nBoth devices display the exact same code.")
            .setPositiveButton("Verified", null)
            .show()
    }

    override fun onSocialUpdated() { refreshHeader() }

    override fun onDirectMessage(msg: DirectMessage) {
        if (msg.peerId.equals(peerId, ignoreCase = true)) {
            peerIsTyping = false
            SocialStore.clearUnread(this, peerId)
            adapter.append(msg)
            rv.post { if (adapter.itemCount > 0) rv.smoothScrollToPosition(adapter.itemCount - 1) }
            refreshHeader()
        }
    }

    override fun onPeerTyping(peerId: String, isTyping: Boolean) {
        if (peerId.equals(this.peerId, ignoreCase = true)) {
            peerIsTyping = isTyping
            handler.removeCallbacks(clearPeerTyping)
            if (isTyping) handler.postDelayed(clearPeerTyping, 4000L)
            refreshHeader()
        }
    }

    private class DmAdapter(
        private val ctx: android.content.Context,
        private val myId: String,
        initialPeer: FriendRecord
    ) : RecyclerView.Adapter<DmAdapter.VH>() {
        private val list = mutableListOf<DirectMessage>()
        private val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        private var peerHero = AvengersTheme.forAvatar(initialPeer.avatarEmoji)
        private var peerPhotoB64 = initialPeer.avatarPhotoB64

        fun updatePeer(f: FriendRecord) {
            val h = AvengersTheme.forAvatar(f.avatarEmoji)
            if (h != peerHero || f.avatarPhotoB64 != peerPhotoB64) {
                peerHero = h
                peerPhotoB64 = f.avatarPhotoB64
                notifyDataSetChanged()
            }
        }

        fun setItems(items: List<DirectMessage>) { list.clear(); list.addAll(items); notifyDataSetChanged() }
        fun append(m: DirectMessage) { if (list.none { it.msgId == m.msgId }) { list.add(m); notifyItemInserted(list.size - 1) } }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val d = parent.resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(0, dp(3), 0, dp(3))
            }
            val avLeft = TextView(parent.context).apply {
                textSize = 14f; gravity = Gravity.CENTER; includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(7); bottomMargin = dp(2) }
            }
            val bubble = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(13), dp(9), dp(13), dp(7))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val tvBody = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#FAFAFA"))
                textSize = 14.5f
                maxWidth = (parent.resources.displayMetrics.widthPixels * 0.70).toInt()
            }
            val tvTime = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#88A1A1AA"))
                textSize = 9.5f; gravity = Gravity.END; setPadding(0, dp(3), 0, 0)
            }
            val avRight = TextView(parent.context).apply {
                textSize = 14f; gravity = Gravity.CENTER; includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginStart = dp(7); bottomMargin = dp(2) }
            }
            bubble.addView(tvBody); bubble.addView(tvTime)
            row.addView(avLeft); row.addView(bubble); row.addView(avRight)
            return VH(row, avLeft, avRight, bubble, tvBody, tvTime)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val m = list[pos]
            val prev = if (pos > 0) list[pos - 1] else null
            val grouped = prev != null && prev.senderId.equals(m.senderId, ignoreCase = true) &&
                (m.timestampMs - prev.timestampMs) in 0L..120_000L
            val mine = m.senderId.equals(myId, ignoreCase = true)
            val me = SocialStore.getProfile(ctx)
            val myHero = AvengersTheme.forAvatar(me.avatarEmoji)
            val myAccent = myHero.primaryColor
            val peerAccent = peerHero.primaryColor
            val d = h.itemView.resources.displayMetrics.density
            val r = 18f * d; val tail = 4f * d

            h.row.gravity = (if (mine) Gravity.END else Gravity.START) or Gravity.BOTTOM
            if (mine) {
                h.avLeft.visibility = View.GONE
                h.avRight.visibility = if (grouped) View.INVISIBLE else View.VISIBLE
                if (!grouped) {
                    AvatarPhotoHelper.bindAvatarView(h.avRight, myHero.keyEmoji, me.avatarPhotoB64, myAccent)
                }
                h.bubble.background = GradientDrawable().apply {
                    setColor(Color.argb(235, 16 + Color.red(myAccent) / 14, 12 + Color.green(myAccent) / 14, 14 + Color.blue(myAccent) / 14))
                    setStroke((1.15f * d).toInt().coerceAtLeast(1), Color.argb(175, Color.red(myAccent), Color.green(myAccent), Color.blue(myAccent)))
                    cornerRadii = floatArrayOf(r, r, r, r, tail, tail, r, r)
                }
            } else {
                h.avRight.visibility = View.GONE
                h.avLeft.visibility = if (grouped) View.INVISIBLE else View.VISIBLE
                if (!grouped) {
                    AvatarPhotoHelper.bindAvatarView(h.avLeft, peerHero.keyEmoji, peerPhotoB64, peerAccent)
                }
                h.bubble.background = GradientDrawable().apply {
                    setColor(Color.parseColor("#EB0B0B10"))
                    setStroke((1f * d).toInt().coerceAtLeast(1), Color.argb(95, Color.red(peerAccent), Color.green(peerAccent), Color.blue(peerAccent)))
                    cornerRadii = floatArrayOf(r, r, r, r, r, r, tail, tail)
                }
            }
            h.tvBody.text = m.text
            h.tvTime.text = fmt.format(Date(m.timestampMs))
        }

        override fun getItemCount(): Int = list.size

        class VH(val row: LinearLayout, val avLeft: TextView, val avRight: TextView, val bubble: LinearLayout, val tvBody: TextView, val tvTime: TextView) : RecyclerView.ViewHolder(row)
    }
}
