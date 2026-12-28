package com.cinesync.pro

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RoomMiniDmDialog(private val ctx: Context) : SocialNetworkManager.Listener {

    private val dialog = Dialog(ctx)
    private val handler = Handler(Looper.getMainLooper())
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private lateinit var inboxPage: LinearLayout
    private lateinit var chatPage: LinearLayout
    private lateinit var llInboxList: LinearLayout
    private lateinit var tvInboxEmpty: TextView

    private lateinit var tvChatAvatar: TextView
    private lateinit var tvChatName: TextView
    private lateinit var tvChatStatus: TextView
    private lateinit var rvMiniChat: RecyclerView
    private lateinit var etMiniInput: EditText
    private lateinit var btnMiniSend: TextView
    private lateinit var miniAdapter: MiniDmAdapter

    private var openPeerId: String? = null
    private var peerIsTyping = false
    private var sentTypingOn = false
    private var lastTypingSent = 0L

    private val clearPeerTyping = Runnable { peerIsTyping = false; refreshChatHeader() }
    private val stopMyTyping = Runnable {
        val pid = openPeerId
        if (sentTypingOn && pid != null) {
            sentTypingOn = false
            SocialNetworkManager.sendDmTyping(pid, false)
        }
    }

    fun show() {
        val me = SocialStore.getProfile(ctx)
        val myHero = AvengersTheme.forAvatar(me.avatarEmoji)
        val pColor = myHero.primaryColor
        val sColor = myHero.secondaryColor

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FA000000"))
                setStroke((1.3f * d).toInt().coerceAtLeast(1), Color.argb(170, Color.red(pColor), Color.green(pColor), Color.blue(pColor)))
                cornerRadius = dp(20).toFloat()
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        // ==================== PAGE 1: FLOATING INBOX ====================
        inboxPage = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val inboxHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }
        inboxHdr.addView(TextView(ctx).apply {
            text = "☰  STARK PRIVATE COMMS"
            setTextColor(Color.WHITE); textSize = 13.5f; setTypeface(null, Typeface.BOLD); letterSpacing = 0.06f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        inboxHdr.addView(TextView(ctx).apply {
            text = "✕"; setTextColor(Color.parseColor("#A1A1AA")); textSize = 15f; gravity = Gravity.CENTER
            background = ctx.getDrawable(R.drawable.bg_lobby_icon_btn)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            setOnClickListener { dialog.dismiss() }
        })
        inboxPage.addView(inboxHdr)
        inboxPage.addView(View(ctx).apply {
            setBackgroundColor(Color.argb(90, Color.red(pColor), Color.green(pColor), Color.blue(pColor)))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        })

        val scroll = ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) }
        }
        llInboxList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        tvInboxEmpty = TextView(ctx).apply {
            text = "No private comms yet.\nAdd Avengers in the Squad tab to message while watching!"
            setTextColor(Color.parseColor("#71717A")); textSize = 12.5f; gravity = Gravity.CENTER
            setPadding(dp(16), dp(28), dp(16), dp(28))
        }
        val scrollInner = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scrollInner.addView(llInboxList)
        scrollInner.addView(tvInboxEmpty)
        scroll.addView(scrollInner)
        inboxPage.addView(scroll)

        // ==================== PAGE 2: SMALL MINI-CHAT WINDOW ====================
        chatPage = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val chatHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(8))
        }
        chatHdr.addView(TextView(ctx).apply {
            text = "←"; setTextColor(Color.WHITE); textSize = 16f; setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            background = ctx.getDrawable(R.drawable.bg_lobby_icon_btn)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            setOnClickListener { showInboxPage() }
        })
        tvChatAvatar = TextView(ctx).apply {
            textSize = 16f; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(8) }
        }
        chatHdr.addView(tvChatAvatar)
        val chatMeta = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) }
        }
        tvChatName = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 14f; setTypeface(null, Typeface.BOLD); maxLines = 1 }
        tvChatStatus = TextView(ctx).apply { setTextColor(Color.parseColor("#34D399")); textSize = 10.5f; maxLines = 1 }
        chatMeta.addView(tvChatName); chatMeta.addView(tvChatStatus)
        chatHdr.addView(chatMeta)
        chatHdr.addView(TextView(ctx).apply {
            text = "✕"; setTextColor(Color.parseColor("#A1A1AA")); textSize = 15f; gravity = Gravity.CENTER
            background = ctx.getDrawable(R.drawable.bg_lobby_icon_btn)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            setOnClickListener { dialog.dismiss() }
        })
        chatPage.addView(chatHdr)
        chatPage.addView(View(ctx).apply {
            setBackgroundColor(Color.argb(90, Color.red(pColor), Color.green(pColor), Color.blue(pColor)))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        })

        rvMiniChat = RecyclerView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutManager = LinearLayoutManager(ctx).apply { stackFromEnd = true }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
        miniAdapter = MiniDmAdapter(ctx, me.friendId)
        rvMiniChat.adapter = miniAdapter
        chatPage.addView(rvMiniChat)

        val composer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0A0A0E"))
                setStroke(dp(1), Color.argb(135, Color.red(pColor), Color.green(pColor), Color.blue(pColor)))
                cornerRadius = dp(22).toFloat()
            }
            setPadding(dp(8), dp(4), dp(5), dp(4))
        }
        etMiniInput = EditText(ctx).apply {
            background = null; hint = "Reply without leaving room..."; setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#52525B")); textSize = 13.5f; maxLines = 3
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        btnMiniSend = TextView(ctx).apply {
            text = "➤"; setTextColor(Color.WHITE); textSize = 14f; setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(pColor, sColor)).apply { shape = GradientDrawable.OVAL }
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener { sendMiniMessage() }
        }
        composer.addView(etMiniInput); composer.addView(btnMiniSend)
        chatPage.addView(composer)

        etMiniInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val pid = openPeerId ?: return
                handler.removeCallbacks(stopMyTyping)
                if (!s.isNullOrBlank()) {
                    val now = System.currentTimeMillis()
                    if (!sentTypingOn || now - lastTypingSent > 2200L) {
                        sentTypingOn = true; lastTypingSent = now
                        SocialNetworkManager.sendDmTyping(pid, true)
                    }
                    handler.postDelayed(stopMyTyping, 2800L)
                } else stopMyTyping.run()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        root.addView(inboxPage)
        root.addView(chatPage)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val dm = ctx.resources.displayMetrics
            setLayout((dm.widthPixels * 0.92).toInt(), (dm.heightPixels * 0.56).toInt())
            attributes = attributes?.apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(18)
                dimAmount = 0.25f
            }
        }
        dialog.setOnDismissListener {
            stopMyTyping.run()
            if (openPeerId != null && SocialNetworkManager.activeChatPeerId == openPeerId) {
                SocialNetworkManager.activeChatPeerId = null
            }
            openPeerId = null
            SocialNetworkManager.removeListener(this)
        }

        SocialNetworkManager.addListener(this)
        renderInbox()
        dialog.show()
    }

    fun dismiss() {
        if (dialog.isShowing) dialog.dismiss()
    }

    private fun showInboxPage() {
        stopMyTyping.run()
        if (openPeerId != null && SocialNetworkManager.activeChatPeerId == openPeerId) {
            SocialNetworkManager.activeChatPeerId = null
        }
        openPeerId = null
        peerIsTyping = false
        chatPage.visibility = View.GONE
        inboxPage.visibility = View.VISIBLE
        renderInbox()
    }

    private fun openMiniChat(friendId: String) {
        val f = SocialStore.getFriend(ctx, friendId) ?: return
        openPeerId = f.friendId
        peerIsTyping = false
        SocialNetworkManager.activeChatPeerId = f.friendId
        SocialStore.clearUnread(ctx, f.friendId)
        inboxPage.visibility = View.GONE
        chatPage.visibility = View.VISIBLE
        refreshChatHeader()
        miniAdapter.configurePeer(f)
        miniAdapter.setItems(SocialStore.getMessages(ctx, f.friendId))
        if (miniAdapter.itemCount > 0) rvMiniChat.scrollToPosition(miniAdapter.itemCount - 1)
    }

    private fun sendMiniMessage() {
        val pid = openPeerId ?: return
        val txt = etMiniInput.text.toString().trim()
        if (txt.isEmpty()) return
        stopMyTyping.run()
        val sent = SocialNetworkManager.sendDirectMessage(pid, txt)
        if (sent != null) {
            etMiniInput.setText("")
            miniAdapter.append(sent)
            rvMiniChat.post { if (miniAdapter.itemCount > 0) rvMiniChat.smoothScrollToPosition(miniAdapter.itemCount - 1) }
        } else {
            Toast.makeText(ctx, "Unable to encrypt message", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshChatHeader() {
        val pid = openPeerId ?: return
        val f = SocialStore.getFriend(ctx, pid) ?: return
        val hero = AvengersTheme.forAvatar(f.avatarEmoji)
        tvChatName.text = f.displayName
        AvatarPhotoHelper.bindAvatarView(tvChatAvatar, hero.keyEmoji, f.avatarPhotoB64, hero.primaryColor)
        if (peerIsTyping) {
            tvChatStatus.text = "● transmitting comms..."
            tvChatStatus.setTextColor(hero.secondaryColor)
            return
        }
        val pres = SocialNetworkManager.getPresence(pid)
        tvChatStatus.text = when {
            pres.isOnline && pres.statusText.equals("Watching", ignoreCase = true) -> "🎬 In Screening Bay"
            pres.isOnline -> "⚡ Online • E2EE"
            else -> "○ Off-Grid • Delivers when online"
        }
        tvChatStatus.setTextColor(Color.parseColor(if (pres.isOnline) "#34D399" else "#71717A"))
    }

    private fun renderInbox() {
        llInboxList.removeAllViews()
        val reqs = SocialStore.getRequests(ctx)
        val friends = SocialStore.getFriends(ctx).sortedWith(
            compareByDescending<FriendRecord> { it.unreadCount }
                .thenByDescending { SocialNetworkManager.isFriendOnline(it.friendId) }
                .thenByDescending { it.lastMsgTimeMs }
        )
        tvInboxEmpty.visibility = if (reqs.isEmpty() && friends.isEmpty()) View.VISIBLE else View.GONE

        for (r in reqs) {
            val h = AvengersTheme.forAvatar(r.fromAvatar)
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#161111")); setStroke(dp(1), Color.parseColor("#77F59E0B")); cornerRadius = dp(14).toFloat()
                }
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) }
            }
            row.addView(TextView(ctx).apply {
                textSize = 17f; gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                AvatarPhotoHelper.bindAvatarView(this, h.keyEmoji, r.fromAvatarPhotoB64, h.primaryColor)
            })
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(9) }
            }
            col.addView(TextView(ctx).apply { text = r.fromName; setTextColor(Color.WHITE); textSize = 13.5f; setTypeface(null, Typeface.BOLD) })
            col.addView(TextView(ctx).apply { text = "Incoming Squad Summons"; setTextColor(Color.parseColor("#FBBF24")); textSize = 11f })
            row.addView(col)
            row.addView(TextView(ctx).apply {
                text = "Accept"; setTextColor(Color.WHITE); textSize = 11.5f; setTypeface(null, Typeface.BOLD)
                background = ctx.getDrawable(R.drawable.bg_lobby_cta_host); setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { SocialNetworkManager.acceptFriendRequest(r); renderInbox() }
            })
            llInboxList.addView(row)
        }

        for (f in friends) {
            val hero = AvengersTheme.forAvatar(f.avatarEmoji)
            val online = SocialNetworkManager.isFriendOnline(f.friendId)
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#0D0D12"))
                    setStroke(dp(1), if (f.unreadCount > 0) hero.primaryColor else Color.parseColor("#22FFFFFF"))
                    cornerRadius = dp(14).toFloat()
                }
                setPadding(dp(10), dp(9), dp(10), dp(9))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) }
                setOnClickListener { openMiniChat(f.friendId) }
            }
            row.addView(TextView(ctx).apply {
                textSize = 18f; gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
                AvatarPhotoHelper.bindAvatarView(this, hero.keyEmoji, f.avatarPhotoB64, hero.primaryColor)
            })
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
            }
            val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(TextView(ctx).apply { text = f.displayName; setTextColor(Color.WHITE); textSize = 13.5f; setTypeface(null, Typeface.BOLD) })
            if (online) {
                top.addView(TextView(ctx).apply { text = "  ●"; setTextColor(Color.parseColor("#34D399")); textSize = 10f })
            }
            col.addView(top)
            col.addView(TextView(ctx).apply {
                text = f.lastMsgPreview.ifBlank { "Tap to open mini chat window" }
                setTextColor(Color.parseColor(if (f.unreadCount > 0) "#FAFAFA" else "#71717A"))
                textSize = 11.5f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(col)
            if (f.unreadCount > 0) {
                row.addView(TextView(ctx).apply {
                    text = f.unreadCount.toString(); setTextColor(Color.WHITE); textSize = 10.5f; setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER; background = ctx.getDrawable(R.drawable.bg_badge_ember); setPadding(dp(7), dp(2), dp(7), dp(2))
                })
            } else {
                row.addView(TextView(ctx).apply { text = "›"; setTextColor(Color.parseColor("#71717A")); textSize = 18f; setPadding(dp(6), 0, dp(2), 0) })
            }
            llInboxList.addView(row)
        }
    }

    override fun onSocialUpdated() {
        if (!dialog.isShowing) return
        if (openPeerId == null) renderInbox() else {
            refreshChatHeader()
            SocialStore.getFriend(ctx, openPeerId!!)?.let { miniAdapter.configurePeer(it) }
        }
    }

    override fun onDirectMessage(msg: DirectMessage) {
        if (!dialog.isShowing) return
        if (openPeerId != null && msg.peerId.equals(openPeerId, ignoreCase = true)) {
            peerIsTyping = false
            SocialStore.clearUnread(ctx, openPeerId!!)
            miniAdapter.append(msg)
            rvMiniChat.post { if (miniAdapter.itemCount > 0) rvMiniChat.smoothScrollToPosition(miniAdapter.itemCount - 1) }
            refreshChatHeader()
        } else {
            renderInbox()
        }
    }

    override fun onPeerTyping(peerId: String, isTyping: Boolean) {
        if (openPeerId != null && peerId.equals(openPeerId, ignoreCase = true)) {
            peerIsTyping = isTyping
            handler.removeCallbacks(clearPeerTyping)
            if (isTyping) handler.postDelayed(clearPeerTyping, 4000L)
            refreshChatHeader()
        }
    }

    private class MiniDmAdapter(private val ctx: Context, private val myId: String) : RecyclerView.Adapter<MiniDmAdapter.VH>() {
        private val list = mutableListOf<DirectMessage>()
        private val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        private var peerEmoji = "🦾"
        private var peerPhoto = ""
        private var peerAccent = Color.parseColor("#EF4444")

        fun configurePeer(f: FriendRecord) {
            val h = AvengersTheme.forAvatar(f.avatarEmoji)
            peerEmoji = h.keyEmoji; peerPhoto = f.avatarPhotoB64; peerAccent = h.primaryColor
            notifyDataSetChanged()
        }

        fun setItems(items: List<DirectMessage>) { list.clear(); list.addAll(items); notifyDataSetChanged() }
        fun append(m: DirectMessage) { if (list.none { it.msgId == m.msgId }) { list.add(m); notifyItemInserted(list.size - 1) } }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val d = parent.resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(0, dp(3), 0, dp(3))
            }
            val avLeft = TextView(parent.context).apply {
                textSize = 13f; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(6) }
            }
            val bubble = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(11), dp(7), dp(11), dp(6))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val tvBody = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#FAFAFA")); textSize = 13.5f
                maxWidth = (parent.resources.displayMetrics.widthPixels * 0.60).toInt()
            }
            val tvTime = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#88A1A1AA")); textSize = 9f; gravity = Gravity.END; setPadding(0, dp(2), 0, 0)
            }
            val avRight = TextView(parent.context).apply {
                textSize = 13f; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(6) }
            }
            bubble.addView(tvBody); bubble.addView(tvTime)
            row.addView(avLeft); row.addView(bubble); row.addView(avRight)
            return VH(row, avLeft, avRight, bubble, tvBody, tvTime)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val m = list[pos]
            val mine = m.senderId.equals(myId, ignoreCase = true)
            val me = SocialStore.getProfile(ctx)
            val myHero = AvengersTheme.forAvatar(me.avatarEmoji)
            val myAccent = myHero.primaryColor
            val d = h.itemView.resources.displayMetrics.density
            val r = 16f * d; val tail = 4f * d

            h.row.gravity = (if (mine) Gravity.END else Gravity.START) or Gravity.BOTTOM
            if (mine) {
                h.avLeft.visibility = View.GONE
                h.avRight.visibility = View.VISIBLE
                AvatarPhotoHelper.bindAvatarView(h.avRight, myHero.keyEmoji, me.avatarPhotoB64, myAccent)
                h.bubble.background = GradientDrawable().apply {
                    setColor(Color.argb(235, 16 + Color.red(myAccent) / 14, 12 + Color.green(myAccent) / 14, 14 + Color.blue(myAccent) / 14))
                    setStroke((1.1f * d).toInt().coerceAtLeast(1), Color.argb(175, Color.red(myAccent), Color.green(myAccent), Color.blue(myAccent)))
                    cornerRadii = floatArrayOf(r, r, r, r, tail, tail, r, r)
                }
            } else {
                h.avRight.visibility = View.GONE
                h.avLeft.visibility = View.VISIBLE
                AvatarPhotoHelper.bindAvatarView(h.avLeft, peerEmoji, peerPhoto, peerAccent)
                h.bubble.background = GradientDrawable().apply {
                    setColor(Color.parseColor("#EB0B0B10"))
                    setStroke((1f * d).toInt().coerceAtLeast(1), Color.argb(100, Color.red(peerAccent), Color.green(peerAccent), Color.blue(peerAccent)))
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
