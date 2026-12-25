package com.cinesync.pro

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatAdapter : RecyclerView.Adapter<ChatAdapter.ChatVH>() {

    private val items = mutableListOf<ChatMessage>()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val namePalette = listOf(
        "#FF9E2C", "#A78BFA", "#F472B6", "#38BDF8", "#34D399", "#FB7185"
    )

    fun addMessage(msg: ChatMessage) {
        items.add(msg)
        if (items.size > 200) {
            items.removeAt(0)
            notifyItemRemoved(0)
        }
        notifyItemInserted(items.size - 1)
    }

    fun clear() {
        items.clear()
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
        holder.tvBody.text = m.text

        if (m.isSystem) {
            holder.tvSender.setTextColor(Color.parseColor("#22D3EE"))
            holder.tvBody.setTextColor(Color.parseColor("#94A3B8"))
        } else {
            val colorIdx = Math.abs(m.senderName.hashCode()) % namePalette.size
            holder.tvSender.setTextColor(Color.parseColor(namePalette[colorIdx]))
            holder.tvBody.setTextColor(Color.parseColor("#F8FAFC"))
        }
    }

    override fun getItemCount(): Int = items.size

    class ChatVH(view: View) : RecyclerView.ViewHolder(view) {
        val tvSender: TextView = view.findViewById(R.id.tvSenderName)
        val tvHostBadge: TextView = view.findViewById(R.id.tvHostBadge)
        val tvTime: TextView = view.findViewById(R.id.tvTimestamp)
        val tvBody: TextView = view.findViewById(R.id.tvMessageBody)
    }
}
