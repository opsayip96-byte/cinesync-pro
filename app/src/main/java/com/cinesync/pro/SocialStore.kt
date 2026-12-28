package com.cinesync.pro

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

object SocialStore {
    private const val PREF_NAME = "cinesync_social_vault"
    private const val ID_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val rng = SecureRandom()

    val AVATAR_CHOICES = AvengersTheme.AVATAR_KEYS

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getProfile(ctx: Context): UserProfile {
        val p = prefs(ctx)
        var id = p.getString("friend_id", null)
        var pub = p.getString("pub_key", null)
        var priv = p.getString("priv_key", null)
        if (id.isNullOrBlank() || pub.isNullOrBlank() || priv.isNullOrBlank()) {
            val sb = StringBuilder("CS-")
            repeat(6) { sb.append(ID_CHARS[rng.nextInt(ID_CHARS.length)]) }
            id = sb.toString()
            val kp = SocialCrypto.generateKeyPair()
            pub = kp.first
            priv = kp.second
            val existingName = ctx.applicationContext
                .getSharedPreferences("cinesync_prefs", Context.MODE_PRIVATE)
                .getString("display_name", "")?.trim().orEmpty().ifBlank { "CineFan" }
            p.edit()
                .putString("friend_id", id)
                .putString("pub_key", pub)
                .putString("priv_key", priv)
                .putString("display_name", existingName)
                .putString("bio", "Avengers, assemble for movie night.")
                .putString("avatar", "🎬")
                .apply()
        }
        return UserProfile(
            friendId = id!!,
            displayName = p.getString("display_name", "CineFan").orEmpty().ifBlank { "CineFan" },
            bio = p.getString("bio", "Avengers, assemble for movie night.").orEmpty(),
            avatarEmoji = p.getString("avatar", "🎬").orEmpty().ifBlank { "🎬" },
            publicKeyB64 = pub!!,
            privateKeyB64 = priv!!,
            avatarPhotoB64 = p.getString("avatar_photo", "").orEmpty()
        )
    }

    @Synchronized
    fun updateProfile(ctx: Context, displayName: String, bio: String, avatarEmoji: String): UserProfile {
        val cleanName = displayName.trim().ifBlank { "CineFan" }.take(24)
        val cleanBio = bio.trim().take(70)
        val cleanAv = avatarEmoji.trim().ifBlank { "🎬" }
        prefs(ctx).edit()
            .putString("display_name", cleanName)
            .putString("bio", cleanBio)
            .putString("avatar", cleanAv)
            .apply()
        ctx.applicationContext
            .getSharedPreferences("cinesync_prefs", Context.MODE_PRIVATE)
            .edit().putString("display_name", cleanName).apply()
        return getProfile(ctx)
    }

    @Synchronized
    fun updateProfilePhoto(ctx: Context, photoB64: String): UserProfile {
        prefs(ctx).edit().putString("avatar_photo", photoB64).apply()
        return getProfile(ctx)
    }

    fun buildShareCard(ctx: Context): String {
        val me = getProfile(ctx)
        val json = JSONObject().apply {
            put("id", me.friendId)
            put("name", me.displayName)
            put("bio", me.bio)
            put("av", me.avatarEmoji)
            put("pub", me.publicKeyB64)
        }.toString()
        val b64 = Base64.encodeToString(json.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        return "Join my Avengers Squad on CineSync Pro!\nAgent ID: ${me.friendId}\nCINESYNC-CARD:$b64"
    }

    fun parseFriendInput(raw: String): ParsedFriendInput? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val cardMatch = Regex("""CINESYNC-CARD:([A-Za-z0-9+/=_-]+)""").find(trimmed)
        if (cardMatch != null) {
            try {
                val decoded = String(Base64.decode(cardMatch.groupValues[1], Base64.NO_WRAP), StandardCharsets.UTF_8)
                val o = JSONObject(decoded)
                val id = o.optString("id").uppercase().trim()
                val pub = o.optString("pub").trim()
                if (id.startsWith("CS-") && id.length == 9 && pub.isNotBlank()) {
                    return ParsedFriendInput(
                        friendId = id,
                        displayName = o.optString("name", id),
                        bio = o.optString("bio", ""),
                        avatarEmoji = o.optString("av", "🎬"),
                        publicKeyB64 = pub
                    )
                }
            } catch (_: Exception) {}
        }
        val idMatch = Regex("""(?i)\b(CS-[A-Z0-9]{6})\b""").find(trimmed)
        if (idMatch != null) {
            return ParsedFriendInput(friendId = idMatch.groupValues[1].uppercase())
        }
        val shortMatch = Regex("""(?i)^([A-Z0-9]{6})$""").find(trimmed)
        if (shortMatch != null) {
            return ParsedFriendInput(friendId = "CS-${shortMatch.groupValues[1].uppercase()}")
        }
        return null
    }

    @Synchronized
    fun getFriends(ctx: Context): List<FriendRecord> {
        val raw = prefs(ctx).getString("friends_json", "[]") ?: "[]"
        val out = mutableListOf<FriendRecord>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                FriendRecord.fromJson(arr.getJSONObject(i))?.let { out.add(it) }
            }
        } catch (_: Exception) {}
        return out
    }

    @Synchronized
    fun getFriend(ctx: Context, friendId: String): FriendRecord? =
        getFriends(ctx).firstOrNull { it.friendId.equals(friendId, ignoreCase = true) }

    @Synchronized
    private fun saveFriends(ctx: Context, list: List<FriendRecord>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString("friends_json", arr.toString()).apply()
    }

    @Synchronized
    fun upsertFriend(ctx: Context, friend: FriendRecord) {
        val list = getFriends(ctx).toMutableList()
        val idx = list.indexOfFirst { it.friendId.equals(friend.friendId, ignoreCase = true) }
        if (idx >= 0) {
            val prev = list[idx]
            list[idx] = friend.copy(
                unreadCount = prev.unreadCount,
                lastMsgPreview = prev.lastMsgPreview.ifBlank { friend.lastMsgPreview },
                lastMsgTimeMs = maxOf(prev.lastMsgTimeMs, friend.lastMsgTimeMs)
            )
        } else {
            list.add(friend)
        }
        saveFriends(ctx, list)
    }

    @Synchronized
    fun removeFriend(ctx: Context, friendId: String) {
        val list = getFriends(ctx).filterNot { it.friendId.equals(friendId, ignoreCase = true) }
        saveFriends(ctx, list)
        prefs(ctx).edit().remove("dm_${friendId.uppercase()}").apply()
    }

    @Synchronized
    fun clearUnread(ctx: Context, friendId: String) {
        val list = getFriends(ctx).map {
            if (it.friendId.equals(friendId, ignoreCase = true)) it.copy(unreadCount = 0) else it
        }
        saveFriends(ctx, list)
    }

    @Synchronized
    fun getRequests(ctx: Context): List<FriendRequestRecord> {
        val raw = prefs(ctx).getString("requests_json", "[]") ?: "[]"
        val out = mutableListOf<FriendRequestRecord>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                FriendRequestRecord.fromJson(arr.getJSONObject(i))?.let { out.add(it) }
            }
        } catch (_: Exception) {}
        return out
    }

    @Synchronized
    private fun saveRequests(ctx: Context, list: List<FriendRequestRecord>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString("requests_json", arr.toString()).apply()
    }

    @Synchronized
    fun upsertRequest(ctx: Context, req: FriendRequestRecord) {
        if (getFriend(ctx, req.fromId) != null) return
        val list = getRequests(ctx).filterNot { it.fromId.equals(req.fromId, ignoreCase = true) }.toMutableList()
        list.add(0, req)
        saveRequests(ctx, list)
    }

    @Synchronized
    fun removeRequest(ctx: Context, fromId: String) {
        val list = getRequests(ctx).filterNot { it.fromId.equals(fromId, ignoreCase = true) }
        saveRequests(ctx, list)
    }

    @Synchronized
    fun getMessages(ctx: Context, peerId: String): List<DirectMessage> {
        val raw = prefs(ctx).getString("dm_${peerId.uppercase()}", "[]") ?: "[]"
        val out = mutableListOf<DirectMessage>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                DirectMessage.fromJson(arr.getJSONObject(i), peerId)?.let { out.add(it) }
            }
        } catch (_: Exception) {}
        return out.sortedBy { it.timestampMs }
    }

    @Synchronized
    fun appendMessage(ctx: Context, peerId: String, msg: DirectMessage, incrementUnread: Boolean): Boolean {
        val list = getMessages(ctx, peerId).toMutableList()
        if (list.any { it.msgId == msg.msgId }) return false
        list.add(msg)
        list.sortBy { it.timestampMs }
        while (list.size > 300) list.removeAt(0)

        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString("dm_${peerId.uppercase()}", arr.toString()).apply()

        val friends = getFriends(ctx).map { f ->
            if (f.friendId.equals(peerId, ignoreCase = true)) {
                f.copy(
                    unreadCount = if (incrementUnread) f.unreadCount + 1 else f.unreadCount,
                    lastMsgPreview = msg.text.take(60),
                    lastMsgTimeMs = maxOf(f.lastMsgTimeMs, msg.timestampMs)
                )
            } else f
        }
        saveFriends(ctx, friends)
        return true
    }

    @Synchronized
    fun totalAttentionCount(ctx: Context): Int =
        getRequests(ctx).size + getFriends(ctx).sumOf { it.unreadCount }

    @Synchronized
    fun isInviteSeen(ctx: Context, inviteId: String): Boolean {
        val set = prefs(ctx).getStringSet("seen_invites", emptySet()) ?: emptySet()
        return set.contains(inviteId)
    }

    @Synchronized
    fun markInviteSeen(ctx: Context, inviteId: String) {
        val set = (prefs(ctx).getStringSet("seen_invites", emptySet()) ?: emptySet()).toMutableSet()
        if (set.size > 50) set.clear()
        set.add(inviteId)
        prefs(ctx).edit().putStringSet("seen_invites", set).apply()
    }
}
