package com.cinesync.pro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class ChatAdapter(
    private val onPlayVoiceClick: (ChatMessage, Int) -> Unit,
    private val onImageClick: (ChatMessage) -> Unit,
    private val onVideoClick: (ChatMessage) -> Unit,
    private val onBookmarkClick: (Long, String) -> Unit = { _, _ -> },
    private val onPollVoteClick: (ChatMessage, Int) -> Unit = { _, _ -> },
    private val onMessageLongClick: (ChatMessage) -> Unit = {},
    private val onReactionChipClick: (ChatMessage, String) -> Unit = { _, _ -> },
    private val myUserIdProvider: () -> String = { "" }
) : RecyclerView.Adapter<ChatAdapter.ChatVH>() {

    private val items = mutableListOf<ChatMessage>()
    private val peerAvatars = HashMap<String, Pair<String, String>>()

    fun updatePeerAvatar(senderId: String, heroEmoji: String, photoB64: String) {
        val prev = peerAvatars[senderId]
        val next = heroEmoji to photoB64
        if (prev != next) {
            peerAvatars[senderId] = next
            notifyDataSetChanged()
        }
    }
    private val pollVotes = HashMap<String, MutableMap<String, Int>>()
    private val reactionsMap = HashMap<String, MutableMap<String, MutableSet<String>>>()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val namePalette = listOf("#38BDF8", "#A78BFA", "#F472B6", "#34D399", "#FBBF24", "#FB7185")
    private val avatarBgPalette = listOf("#1E3A5F", "#3B1D60", "#5B1A43", "#12453B", "#5A3B12", "#5C1B2A")
    private var lastAnimatedIndex = -1

    private val mainHandler = Handler(Looper.getMainLooper())
    private val imgExecutor = Executors.newFixedThreadPool(3)
    private val imgHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val bitmapCache = object : LruCache<String, Bitmap>(24) {}

    var playingVoiceIndex: Int = -1
        set(value) {
            val prev = field
            field = value
            if (prev in items.indices) notifyItemChanged(prev)
            if (value in items.indices) notifyItemChanged(value)
        }

    fun getItemAt(pos: Int): ChatMessage? = items.getOrNull(pos)

    fun addMessage(msg: ChatMessage) {
        if (items.any { it.msgId == msg.msgId && msg.msgId.isNotBlank() }) return
        items.add(msg)
        if (items.size > 200) {
            items.removeAt(0)
            if (playingVoiceIndex > 0) playingVoiceIndex--
            else if (playingVoiceIndex == 0) playingVoiceIndex = -1
            if (lastAnimatedIndex > 0) lastAnimatedIndex--
            notifyItemRemoved(0)
        }
        notifyItemInserted(items.size - 1)
    }

    fun recordPollVote(pollMsgId: String, voterId: String, optionIndex: Int) {
        val map = pollVotes.getOrPut(pollMsgId) { HashMap() }
        map[voterId] = optionIndex
        val idx = items.indexOfFirst { it.msgId == pollMsgId }
        if (idx >= 0) notifyItemChanged(idx)
    }

    fun toggleReaction(msgId: String, emoji: String, voterId: String) {
        val byEmoji = reactionsMap.getOrPut(msgId) { LinkedHashMap() }
        val users = byEmoji.getOrPut(emoji) { LinkedHashSet() }
        if (!users.add(voterId)) users.remove(voterId)
        if (users.isEmpty()) byEmoji.remove(emoji)
        val idx = items.indexOfFirst { it.msgId == msgId }
        if (idx >= 0) notifyItemChanged(idx)
    }

    fun clear() {
        items.clear()
        pollVotes.clear()
        reactionsMap.clear()
        playingVoiceIndex = -1
        lastAnimatedIndex = -1
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChatVH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_chat_message, parent, false)
        return ChatVH(v)
    }

    override fun onBindViewHolder(holder: ChatVH, position: Int) {
        val m = items[position]
        val d = holder.itemView.resources.displayMetrics.density
        val myUid = myUserIdProvider()
        val isMine = myUid.isNotBlank() && m.senderId == myUid

        if (m.isSystem && m.mediaType == "TEXT") {
            holder.llMessageRow.visibility = View.GONE
            holder.llSystemNotice.visibility = View.VISIBLE
            holder.tvSystemNotice.text = m.text
            val isWelcome = m.text.contains("Nanniyunde", ignoreCase = true)
            holder.llSystemNotice.setBackgroundResource(
                if (isWelcome) R.drawable.bg_chat_notice_welcome else R.drawable.bg_chat_notice_pill
            )
            holder.tvSystemNotice.setTextColor(Color.parseColor(if (isWelcome) "#A7F3D0" else "#94A3B8"))
            holder.itemView.setPadding(0, (3 * d).toInt(), 0, (3 * d).toInt())
        } else {
            holder.llSystemNotice.visibility = View.GONE
            holder.llMessageRow.visibility = View.VISIBLE

            val prev = if (position > 0) items[position - 1] else null
            val grouped = prev != null && !prev.isSystem && prev.senderId == m.senderId &&
                (m.timestampMs - prev.timestampMs) in 0L..120_000L
            val topPad = if (grouped) (1.5f * d).toInt() else (6 * d).toInt()
            holder.itemView.setPadding(0, topPad, 0, (2 * d).toInt())

            val paletteIdx = abs(m.senderName.hashCode()) % namePalette.size
            val accentColor = Color.parseColor(namePalette[paletteIdx])

            // Directional layout: self right-aligned with profile photo, others left-aligned with synced photo
            val wrapLp = holder.llBubbleWrapper.layoutParams as LinearLayout.LayoutParams
            if (isMine) {
                holder.tvAvatar.visibility = View.GONE
                holder.tvMyAvatar.visibility = if (grouped) View.INVISIBLE else View.VISIBLE
                if (!grouped) {
                    val me = SocialStore.getProfile(holder.itemView.context)
                    val myHero = AvengersTheme.forAvatar(me.avatarEmoji)
                    AvatarPhotoHelper.bindAvatarView(holder.tvMyAvatar, myHero.keyEmoji, me.avatarPhotoB64, myHero.primaryColor)
                }
                holder.llBubbleWrapper.gravity = Gravity.END
                wrapLp.marginStart = (32 * d).toInt()
                wrapLp.marginEnd = 0
                val meProf = SocialStore.getProfile(holder.itemView.context)
                val myAcc = AvengersTheme.forAvatar(meProf.avatarEmoji).primaryColor
                val br = 18f * d; val bt = 4f * d
                holder.llUserBubble.background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    setStroke((1.15f * d).toInt().coerceAtLeast(1), Color.argb(175, Color.red(myAcc), Color.green(myAcc), Color.blue(myAcc)))
                    cornerRadii = floatArrayOf(br, br, br, br, bt, bt, br, br)
                }
                holder.llHeaderRow.visibility = View.GONE
            } else {
                holder.tvMyAvatar.visibility = View.GONE
                holder.llBubbleWrapper.gravity = Gravity.START
                wrapLp.marginStart = 0
                wrapLp.marginEnd = (32 * d).toInt()
                holder.llUserBubble.setBackgroundResource(
                    if (m.isHost) R.drawable.bg_chat_bubble_host else R.drawable.bg_chat_bubble_other
                )
                holder.tvAvatar.visibility = if (grouped) View.INVISIBLE else View.VISIBLE
                if (!grouped) {
                    val peerAv = peerAvatars[m.senderId]
                    if (peerAv != null && (peerAv.second.isNotBlank() || peerAv.first.isNotBlank())) {
                        val h = AvengersTheme.forAvatar(peerAv.first)
                        val ringCol = if (m.isHost) Color.parseColor("#FBBF24") else h.primaryColor
                        AvatarPhotoHelper.bindAvatarView(holder.tvAvatar, h.keyEmoji, peerAv.second, ringCol)
                    } else {
                        val initial = m.senderName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                        holder.tvAvatar.text = if (m.isHost) "👑" else initial
                        holder.tvAvatar.background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.parseColor(if (m.isHost) "#3B2F0F" else avatarBgPalette[paletteIdx]))
                            setStroke((1.5f * d).toInt(), if (m.isHost) Color.parseColor("#FBBF24") else accentColor)
                        }
                    }
                }
                holder.llHeaderRow.visibility = if (grouped) View.GONE else View.VISIBLE
                holder.tvSender.text = m.senderName
                holder.tvSender.setTextColor(accentColor)
                holder.tvHostBadge.visibility = if (m.isHost) View.VISIBLE else View.GONE
            }
            holder.llBubbleWrapper.layoutParams = wrapLp

            val wideCard = m.mediaType == "POLL" || m.mediaType == "BOOKMARK" ||
                m.mediaType == "IMAGE" || m.mediaType == "VIDEO" || m.replyToName.isNotBlank()
            val bubbleLp = holder.llUserBubble.layoutParams
            bubbleLp.width = if (wideCard) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
            holder.llUserBubble.layoutParams = bubbleLp

            holder.tvTime.text = timeFmt.format(Date(m.timestampMs))
            holder.tvBody.setTextColor(Color.parseColor("#F8FAFC"))

            if (m.replyToName.isNotBlank()) {
                holder.llReplyQuote.visibility = View.VISIBLE
                holder.tvReplyAuthor.text = "↩ ${m.replyToName}"
                holder.tvReplyText.text = m.replyToText
            } else {
                holder.llReplyQuote.visibility = View.GONE
            }

            holder.tvBody.visibility = View.GONE
            holder.voiceBox.visibility = View.GONE
            holder.ivImage.visibility = View.GONE
            holder.videoBox.visibility = View.GONE
            holder.bookmarkCard.visibility = View.GONE
            holder.pollContainer.visibility = View.GONE

            when (m.mediaType) {
                "BOOKMARK" -> {
                    holder.bookmarkCard.visibility = View.VISIBLE
                    val parts = m.mediaMeta.split("|")
                    val posMs = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                    val fmt = parts.getOrNull(1) ?: CinemaExtrasManager.formatTimeMs(posMs)
                    holder.tvBookmarkTime.text = "📌 $fmt"
                    holder.tvBookmarkLabel.text = m.text.ifBlank { "Bookmarked Scene" }
                    holder.bookmarkCard.setOnClickListener { onBookmarkClick(posMs, fmt) }
                }
                "POLL" -> {
                    holder.pollContainer.visibility = View.VISIBLE
                    bindPoll(holder, m)
                }
                "VOICE" -> {
                    holder.voiceBox.visibility = View.VISIBLE
                    val isPlayingThis = position == playingVoiceIndex
                    holder.btnPlayVoice.text = if (isPlayingThis) "⏸" else "▶"
                    val dur = m.mediaMeta.ifBlank { "Voice" }
                    holder.tvVoiceDuration.text = if (isPlayingThis) "▂▅▇▃▆▅ $dur • Playing" else "▁▃▅▂▆▄ $dur • Tap"
                    holder.voiceBox.setOnClickListener { onPlayVoiceClick(m, holder.bindingAdapterPosition) }
                }
                "IMAGE" -> {
                    if (m.text.isNotBlank()) { holder.tvBody.visibility = View.VISIBLE; holder.tvBody.text = m.text }
                    holder.ivImage.visibility = View.VISIBLE
                    holder.ivImage.setImageDrawable(null)
                    loadChatBitmap(m.mediaUrl, holder.ivImage)
                    holder.ivImage.setOnClickListener { onImageClick(m) }
                }
                "VIDEO" -> {
                    if (m.text.isNotBlank()) { holder.tvBody.visibility = View.VISIBLE; holder.tvBody.text = m.text }
                    holder.videoBox.visibility = View.VISIBLE
                    holder.tvVideoMeta.text = if (m.mediaMeta.isNotBlank()) "${m.mediaMeta} • Tap to play" else "Tap to watch in popup player"
                    holder.videoBox.setOnClickListener { onVideoClick(m) }
                }
                else -> {
                    holder.tvBody.visibility = View.VISIBLE
                    holder.tvBody.text = m.text
                }
            }

            holder.llUserBubble.setOnLongClickListener { onMessageLongClick(m); true }
            bindReactionChips(holder, m)
        }

        holder.itemView.animate().cancel()
        holder.itemView.alpha = 1f
        holder.itemView.translationY = 0f
        holder.itemView.translationX = 0f
    }

    private fun bindPoll(holder: ChatVH, m: ChatMessage) {
        val ctx = holder.itemView.context
        val d = ctx.resources.displayMetrics.density
        holder.tvPollQuestion.text = "📊 ${m.text}"
        holder.llPollOptions.removeAllViews()

        val options = mutableListOf<String>()
        try {
            val arr = JSONArray(m.mediaMeta)
            for (i in 0 until arr.length()) options.add(arr.optString(i))
        } catch (_: Exception) {}

        val votes = pollVotes[m.msgId] ?: emptyMap()
        val totalVotes = votes.size
        val myUid = myUserIdProvider()
        val myChoice = votes[myUid]

        options.forEachIndexed { idx, optLabel ->
            val count = votes.values.count { it == idx }
            val pct = if (totalVotes > 0) (count * 100) / totalVotes else 0
            val isMine = myChoice == idx

            val rowFrame = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    setStroke((1 * d).toInt(), Color.parseColor(if (isMine) "#38BDF8" else "#334155"))
                    cornerRadius = 10f * d
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (36 * d).toInt()
                ).apply { bottomMargin = (6 * d).toInt() }
                setOnClickListener { onPollVoteClick(m, idx) }
            }

            val fillRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            fillRow.addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (isMine) "#5538BDF8" else "#386366F1"))
                    cornerRadius = 9f * d
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, pct.toFloat())
            })
            fillRow.addView(View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (100 - pct).toFloat())
            })
            rowFrame.addView(fillRow)

            val labelRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            labelRow.addView(TextView(ctx).apply {
                text = if (isMine) "✓ $optLabel" else optLabel
                setTextColor(Color.WHITE)
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            labelRow.addView(TextView(ctx).apply {
                text = if (totalVotes > 0) "$pct% ($count)" else "Vote"
                setTextColor(Color.parseColor(if (isMine) "#38BDF8" else "#94A3B8"))
                textSize = 11f
            })
            rowFrame.addView(labelRow)
            holder.llPollOptions.addView(rowFrame)
        }
        holder.tvPollFooter.text = if (totalVotes == 1) "1 vote • Tap any option to change" else "$totalVotes votes • Live room poll"
    }

    private fun bindReactionChips(holder: ChatVH, m: ChatMessage) {
        val byEmoji = reactionsMap[m.msgId]
        if (byEmoji.isNullOrEmpty()) {
            holder.llReactionChips.visibility = View.GONE
            return
        }
        val ctx = holder.itemView.context
        val d = ctx.resources.displayMetrics.density
        val myUid = myUserIdProvider()
        holder.llReactionChips.visibility = View.VISIBLE
        holder.llReactionChips.removeAllViews()

        for ((emoji, users) in byEmoji) {
            val mine = users.contains(myUid)
            val chip = TextView(ctx).apply {
                text = "$emoji ${users.size}"
                textSize = 11.5f
                setTextColor(Color.parseColor(if (mine) "#E0F2FE" else "#CBD5E1"))
                setBackgroundResource(if (mine) R.drawable.bg_reaction_chip_mine else R.drawable.bg_reaction_chip)
                setPadding((8 * d).toInt(), (3 * d).toInt(), (8 * d).toInt(), (3 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (5 * d).toInt() }
                setOnClickListener { onReactionChipClick(m, emoji) }
            }
            holder.llReactionChips.addView(chip)
        }
    }

    private fun loadChatBitmap(source: String, target: ImageView) {
        if (source.isBlank()) return
        target.tag = source
        bitmapCache.get(source)?.let { target.setImageBitmap(it); return }
        imgExecutor.execute {
            val bmp = try {
                if (source.startsWith("b64://")) {
                    val bytes = Base64.decode(source.substringAfter(";"), Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else {
                    val req = Request.Builder().url(source).header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Chrome/131.0").build()
                    imgHttp.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) null
                        else resp.body?.bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    }
                }
            } catch (_: Exception) { null }
            if (bmp != null) {
                bitmapCache.put(source, bmp)
                mainHandler.post { if (target.tag == source) target.setImageBitmap(bmp) }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class ChatVH(view: View) : RecyclerView.ViewHolder(view) {
        val llSystemNotice: LinearLayout = view.findViewById(R.id.llSystemNotice)
        val tvSystemNotice: TextView = view.findViewById(R.id.tvSystemNotice)
        val llMessageRow: LinearLayout = view.findViewById(R.id.llMessageRow)
        val tvAvatar: TextView = view.findViewById(R.id.tvAvatar)
        val tvMyAvatar: TextView = view.findViewById(R.id.tvMyAvatar)
        val llBubbleWrapper: LinearLayout = view.findViewById(R.id.llBubbleWrapper)
        val llUserBubble: LinearLayout = view.findViewById(R.id.llUserBubble)
        val llHeaderRow: LinearLayout = view.findViewById(R.id.llHeaderRow)
        val tvSender: TextView = view.findViewById(R.id.tvSenderName)
        val tvHostBadge: TextView = view.findViewById(R.id.tvHostBadge)
        val tvTime: TextView = view.findViewById(R.id.tvTimestamp)
        val llReplyQuote: LinearLayout = view.findViewById(R.id.llReplyQuote)
        val tvReplyAuthor: TextView = view.findViewById(R.id.tvReplyAuthor)
        val tvReplyText: TextView = view.findViewById(R.id.tvReplyText)
        val tvBody: TextView = view.findViewById(R.id.tvMessageBody)
        val bookmarkCard: LinearLayout = view.findViewById(R.id.bookmarkCard)
        val tvBookmarkTime: TextView = view.findViewById(R.id.tvBookmarkTime)
        val tvBookmarkLabel: TextView = view.findViewById(R.id.tvBookmarkLabel)
        val pollContainer: LinearLayout = view.findViewById(R.id.pollContainer)
        val tvPollQuestion: TextView = view.findViewById(R.id.tvPollQuestion)
        val llPollOptions: LinearLayout = view.findViewById(R.id.llPollOptions)
        val tvPollFooter: TextView = view.findViewById(R.id.tvPollFooter)
        val voiceBox: LinearLayout = view.findViewById(R.id.voiceBubbleContainer)
        val btnPlayVoice: TextView = view.findViewById(R.id.btnPlayVoice)
        val tvVoiceDuration: TextView = view.findViewById(R.id.tvVoiceDuration)
        val ivImage: ImageView = view.findViewById(R.id.ivChatImage)
        val videoBox: LinearLayout = view.findViewById(R.id.videoBubbleContainer)
        val tvVideoMeta: TextView = view.findViewById(R.id.tvVideoMeta)
        val llReactionChips: LinearLayout = view.findViewById(R.id.llReactionChips)

        init {
            ivImage.clipToOutline = true
        }
    }
}
