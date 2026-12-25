package com.cinesync.pro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class ChatAdapter(
    private val onPlayVoiceClick: (ChatMessage, Int) -> Unit,
    private val onImageClick: (ChatMessage) -> Unit,
    private val onVideoClick: (ChatMessage) -> Unit
) : RecyclerView.Adapter<ChatAdapter.ChatVH>() {

    private val items = mutableListOf<ChatMessage>()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val namePalette = listOf(
        "#FF9E2C", "#A78BFA", "#F472B6", "#38BDF8", "#34D399", "#FB7185"
    )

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
            if (prev >= 0 && prev < items.size) notifyItemChanged(prev)
            if (value >= 0 && value < items.size) notifyItemChanged(value)
        }

    fun addMessage(msg: ChatMessage) {
        items.add(msg)
        if (items.size > 200) {
            items.removeAt(0)
            if (playingVoiceIndex > 0) playingVoiceIndex--
            else if (playingVoiceIndex == 0) playingVoiceIndex = -1
            notifyItemRemoved(0)
        }
        notifyItemInserted(items.size - 1)
    }

    fun clear() {
        items.clear()
        playingVoiceIndex = -1
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChatVH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_chat_message, parent, false)
        return ChatVH(v)
    }

    override fun onBindViewHolder(holder: ChatVH, position: Int) {
        val m = items[position]
        holder.tvSender.text = if (m.isSystem) "SYSTEM" else m.senderName
        holder.tvHostBadge.visibility = if (m.isHost && !m.isSystem) View.VISIBLE else View.GONE
        holder.tvTime.text = timeFmt.format(Date(m.timestampMs))

        if (m.isSystem) {
            holder.tvSender.setTextColor(Color.parseColor("#22D3EE"))
            holder.tvBody.setTextColor(Color.parseColor("#94A3B8"))
        } else {
            val colorIdx = abs(m.senderName.hashCode()) % namePalette.size
            holder.tvSender.setTextColor(Color.parseColor(namePalette[colorIdx]))
            holder.tvBody.setTextColor(Color.parseColor("#F8FAFC"))
        }

        // Reset media containers
        holder.tvBody.visibility = View.GONE
        holder.voiceBox.visibility = View.GONE
        holder.ivImage.visibility = View.GONE
        holder.videoBox.visibility = View.GONE

        when (m.mediaType) {
            "VOICE" -> {
                holder.voiceBox.visibility = View.VISIBLE
                val isPlayingThis = position == playingVoiceIndex
                holder.btnPlayVoice.text = if (isPlayingThis) "⏸" else "▶"
                val dur = m.mediaMeta.ifBlank { "Voice note" }
                holder.tvVoiceDuration.text = if (isPlayingThis) "$dur • Playing..." else "$dur • Tap to play"
                holder.voiceBox.setOnClickListener { onPlayVoiceClick(m, holder.bindingAdapterPosition) }
            }
            "IMAGE" -> {
                if (m.text.isNotBlank()) {
                    holder.tvBody.visibility = View.VISIBLE
                    holder.tvBody.text = m.text
                }
                holder.ivImage.visibility = View.VISIBLE
                holder.ivImage.setImageDrawable(null)
                loadChatBitmap(m.mediaUrl, holder.ivImage)
                holder.ivImage.setOnClickListener { onImageClick(m) }
            }
            "VIDEO" -> {
                if (m.text.isNotBlank()) {
                    holder.tvBody.visibility = View.VISIBLE
                    holder.tvBody.text = m.text
                }
                holder.videoBox.visibility = View.VISIBLE
                holder.tvVideoMeta.text = if (m.mediaMeta.isNotBlank())
                    "${m.mediaMeta} • Tap to play"
                else
                    "Tap to watch in popup player"
                holder.videoBox.setOnClickListener { onVideoClick(m) }
            }
            else -> {
                holder.tvBody.visibility = View.VISIBLE
                holder.tvBody.text = m.text
            }
        }
    }

    private fun loadChatBitmap(source: String, target: ImageView) {
        if (source.isBlank()) return
        target.tag = source
        bitmapCache.get(source)?.let {
            target.setImageBitmap(it)
            return
        }
        imgExecutor.execute {
            val bmp = try {
                if (source.startsWith("b64://")) {
                    val b64 = source.substringAfter(";")
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else {
                    val req = Request.Builder().url(source).header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Chrome/131.0").build()
                    imgHttp.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) null
                        else resp.body?.bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    }
                }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                bitmapCache.put(source, bmp)
                mainHandler.post {
                    if (target.tag == source) {
                        target.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class ChatVH(view: View) : RecyclerView.ViewHolder(view) {
        val tvSender: TextView = view.findViewById(R.id.tvSenderName)
        val tvHostBadge: TextView = view.findViewById(R.id.tvHostBadge)
        val tvTime: TextView = view.findViewById(R.id.tvTimestamp)
        val tvBody: TextView = view.findViewById(R.id.tvMessageBody)
        val voiceBox: LinearLayout = view.findViewById(R.id.voiceBubbleContainer)
        val btnPlayVoice: TextView = view.findViewById(R.id.btnPlayVoice)
        val tvVoiceDuration: TextView = view.findViewById(R.id.tvVoiceDuration)
        val ivImage: ImageView = view.findViewById(R.id.ivChatImage)
        val videoBox: LinearLayout = view.findViewById(R.id.videoBubbleContainer)
        val tvVideoMeta: TextView = view.findViewById(R.id.tvVideoMeta)
    }
}
