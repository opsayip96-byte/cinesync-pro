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

        adapter = DmAdapter(myId, myHero.primaryColor, peerHero.primaryColor)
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
        private val myId: String,
        private val myAccent: Int,
        private val peerAccent: Int
    ) : RecyclerView.Adapter<DmAdapter.VH>() {
        private val list = mutableListOf<DirectMessage>()
        private val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())

        fun setItems(items: List<DirectMessage>) {
            list.clear(); list.addAll(items); notifyDataSetChanged()
        }

        fun append(m: DirectMessage) {
            if (list.any { it.msgId == m.msgId }) return
            list.add(m); notifyItemInserted(list.size - 1)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val d = parent.resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(0, dp(3), 0, dp(3))
            }
            val bubble = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(13), dp(9), dp(13), dp(7))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val tvBody = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#FAFAFA"))
                textSize = 14.5f
                maxWidth = (parent.resources.displayMetrics.widthPixels * 0.78).toInt()
            }
            val tvTime = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#88A1A1AA"))
                textSize = 9.5f
                gravity = Gravity.END
                setPadding(0, dp(3), 0, 0)
            }
            bubble.addView(tvBody)
            bubble.addView(tvTime)
            row.addView(bubble)
            return VH(row, bubble, tvBody, tvTime)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val m = list[pos]
            val mine = m.senderId.equals(myId, ignoreCase = true)
            val d = h.itemView.resources.displayMetrics.density
            val r = 18f * d
            val tail = 4f * d
            h.row.gravity = if (mine) Gravity.END else Gravity.START
            h.bubble.background = GradientDrawable().apply {
                if (mine) {
                    setColor(Color.argb(235, 16 + Color.red(myAccent) / 14, 12 + Color.green(myAccent) / 14, 14 + Color.blue(myAccent) / 14))
                    setStroke((1.15f * d).toInt().coerceAtLeast(1), Color.argb(175, Color.red(myAccent), Color.green(myAccent), Color.blue(myAccent)))
                    cornerRadii = floatArrayOf(r, r, r, r, tail, tail, r, r)
                } else {
                    setColor(Color.parseColor("#EB0B0B10"))
                    setStroke((1f * d).toInt().coerceAtLeast(1), Color.argb(95, Color.red(peerAccent), Color.green(peerAccent), Color.blue(peerAccent)))
                    cornerRadii = floatArrayOf(r, r, r, r, r, r, tail, tail)
                }
            }
            h.tvBody.text = m.text
            h.tvTime.text = fmt.format(Date(m.timestampMs))
        }

        override fun getItemCount(): Int = list.size

        class VH(val row: LinearLayout, val bubble: LinearLayout, val tvBody: TextView, val tvTime: TextView) : RecyclerView.ViewHolder(row)
    }
}
