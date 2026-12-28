package com.cinesync.pro

import org.json.JSONObject
import java.util.UUID

data class UserProfile(
    val friendId: String,
    val displayName: String,
    val bio: String,
    val avatarEmoji: String,
    val publicKeyB64: String,
    val privateKeyB64: String,
    val avatarPhotoB64: String = ""
)

data class FriendRecord(
    val friendId: String,
    val displayName: String,
    val bio: String,
    val avatarEmoji: String,
    val publicKeyB64: String,
    val addedAtMs: Long = System.currentTimeMillis(),
    val unreadCount: Int = 0,
    val lastMsgPreview: String = "",
    val lastMsgTimeMs: Long = 0L,
    val avatarPhotoB64: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", friendId)
        put("name", displayName)
        put("bio", bio)
        put("av", avatarEmoji)
        put("pub", publicKeyB64)
        put("added", addedAtMs)
        put("unread", unreadCount)
        put("prev", lastMsgPreview)
        put("ltime", lastMsgTimeMs)
        put("img", avatarPhotoB64)
    }

    companion object {
        fun fromJson(o: JSONObject): FriendRecord? {
            val id = o.optString("id")
            val pub = o.optString("pub")
            if (id.isBlank() || pub.isBlank()) return null
            return FriendRecord(
                friendId = id,
                displayName = o.optString("name", id),
                bio = o.optString("bio", ""),
                avatarEmoji = o.optString("av", "🎬"),
                publicKeyB64 = pub,
                addedAtMs = o.optLong("added", System.currentTimeMillis()),
                unreadCount = o.optInt("unread", 0),
                lastMsgPreview = o.optString("prev", ""),
                lastMsgTimeMs = o.optLong("ltime", 0L),
                avatarPhotoB64 = o.optString("img", "")
            )
        }
    }
}

data class FriendRequestRecord(
    val fromId: String,
    val fromName: String,
    val fromBio: String,
    val fromAvatar: String,
    val fromPublicKeyB64: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val fromAvatarPhotoB64: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", fromId)
        put("name", fromName)
        put("bio", fromBio)
        put("av", fromAvatar)
        put("pub", fromPublicKeyB64)
        put("img", fromAvatarPhotoB64)
        put("ts", timestampMs)
    }

    companion object {
        fun fromJson(o: JSONObject): FriendRequestRecord? {
            val id = o.optString("id")
            val pub = o.optString("pub")
            if (id.isBlank() || pub.isBlank()) return null
            return FriendRequestRecord(
                fromId = id,
                fromName = o.optString("name", id),
                fromBio = o.optString("bio", ""),
                fromAvatar = o.optString("av", "🎬"),
                fromPublicKeyB64 = pub,
                timestampMs = o.optLong("ts", System.currentTimeMillis()),
                fromAvatarPhotoB64 = o.optString("img", "")
            )
        }
    }
}

data class DirectMessage(
    val msgId: String = UUID.randomUUID().toString().take(12),
    val peerId: String,
    val senderId: String,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", msgId)
        put("peer", peerId)
        put("from", senderId)
        put("txt", text)
        put("ts", timestampMs)
    }

    companion object {
        fun fromJson(o: JSONObject, peerFallback: String = ""): DirectMessage? {
            val id = o.optString("id")
            val from = o.optString("from")
            val txt = o.optString("txt")
            if (id.isBlank() || from.isBlank()) return null
            return DirectMessage(
                msgId = id,
                peerId = o.optString("peer", peerFallback).ifBlank { peerFallback },
                senderId = from,
                text = txt,
                timestampMs = o.optLong("ts", System.currentTimeMillis())
            )
        }
    }
}

data class PeerPresence(
    val friendId: String,
    val isOnline: Boolean,
    val statusText: String = "Offline",
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class RoomInvitePayload(
    val inviteId: String,
    val fromId: String,
    val fromName: String,
    val fromAvatar: String,
    val roomCode: String,
    val roomPassword: String,
    val movieTitle: String,
    val timestampMs: Long,
    val fromAvatarPhotoB64: String = ""
)

data class ParsedFriendInput(
    val friendId: String,
    val displayName: String? = null,
    val bio: String? = null,
    val avatarEmoji: String? = null,
    val publicKeyB64: String? = null
)
