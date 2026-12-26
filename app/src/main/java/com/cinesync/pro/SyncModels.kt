package com.cinesync.pro

import org.json.JSONObject
import java.util.UUID

enum class SourceType {
    NONE, YOUTUBE, DRIVE, DIRECT, LOCAL
}

data class ResolvedMedia(
    val sourceType: SourceType,
    val rawInput: String,
    val playableUrlOrId: String,
    val displayTitle: String
)

data class RoomState(
    val sourceType: SourceType,
    val mediaRaw: String,
    val playableUrlOrId: String,
    val isPlaying: Boolean,
    val positionMs: Long,
    val updatedAtMs: Long,
    val hostId: String,
    val hostName: String,
    val seekEpoch: Int = 0
) {
    fun toJson(): String = JSONObject().apply {
        put("sourceType", sourceType.name)
        put("mediaRaw", mediaRaw)
        put("playable", playableUrlOrId)
        put("isPlaying", isPlaying)
        put("pos", positionMs)
        put("ts", updatedAtMs)
        put("hostId", hostId)
        put("hostName", hostName)
        put("epoch", seekEpoch)
    }.toString()

    companion object {
        fun fromJson(json: String): RoomState? = try {
            val o = JSONObject(json)
            RoomState(
                sourceType = SourceType.valueOf(o.optString("sourceType", "NONE")),
                mediaRaw = o.optString("mediaRaw", ""),
                playableUrlOrId = o.optString("playable", ""),
                isPlaying = o.optBoolean("isPlaying", false),
                positionMs = o.optLong("pos", 0L),
                updatedAtMs = o.optLong("ts", System.currentTimeMillis()),
                hostId = o.optString("hostId", ""),
                hostName = o.optString("hostName", "Host"),
                seekEpoch = o.optInt("epoch", 0)
            )
        } catch (_: Exception) {
            null
        }
    }
}

data class ChatMessage(
    val senderId: String,
    val senderName: String,
    val isHost: Boolean,
    val text: String,
    val timestampMs: Long,
    val isSystem: Boolean = false,
    val mediaType: String = "TEXT", // TEXT, VOICE, IMAGE, VIDEO, BOOKMARK, POLL
    val mediaUrl: String = "",
    val mediaMeta: String = "",
    val msgId: String = UUID.randomUUID().toString().replace("-", "").take(10),
    val replyToName: String = "",
    val replyToText: String = ""
) {
    fun toJson(): String = JSONObject().apply {
        put("sid", senderId)
        put("name", senderName)
        put("host", isHost)
        put("text", text)
        put("ts", timestampMs)
        put("sys", isSystem)
        put("mid", msgId)
        if (mediaType != "TEXT") put("mt", mediaType)
        if (mediaUrl.isNotEmpty()) put("mu", mediaUrl)
        if (mediaMeta.isNotEmpty()) put("mm", mediaMeta)
        if (replyToName.isNotEmpty()) put("rn", replyToName)
        if (replyToText.isNotEmpty()) put("rt", replyToText)
    }.toString()

    companion object {
        fun fromJson(json: String): ChatMessage? = try {
            val o = JSONObject(json)
            val sid = o.optString("sid", "")
            val ts = o.optLong("ts", System.currentTimeMillis())
            val mid = o.optString("mid", "").ifBlank { "${sid}_$ts" }
            ChatMessage(
                senderId = sid,
                senderName = o.optString("name", "Guest"),
                isHost = o.optBoolean("host", false),
                text = o.optString("text", ""),
                timestampMs = ts,
                isSystem = o.optBoolean("sys", false),
                mediaType = o.optString("mt", "TEXT"),
                mediaUrl = o.optString("mu", ""),
                mediaMeta = o.optString("mm", ""),
                msgId = mid,
                replyToName = o.optString("rn", ""),
                replyToText = o.optString("rt", "")
            )
        } catch (_: Exception) {
            null
        }
    }
}
