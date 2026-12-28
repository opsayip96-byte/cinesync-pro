package com.cinesync.pro

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object SocialNetworkManager {

    interface Listener {
        fun onSocialUpdated() {}
        fun onDirectMessage(msg: DirectMessage) {}
        fun onPeerTyping(peerId: String, isTyping: Boolean) {}
        fun onRoomInvite(invite: RoomInvitePayload) {}
    }

    private const val HOST = "broker.emqx.io"
    private const val PORT = 8883
    private const val PREFIX = "cinesyncpro/social/v1"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val presenceMap = ConcurrentHashMap<String, PeerPresence>()
    private val friendHashToId = ConcurrentHashMap<String, String>()
    private val pairHashToId = ConcurrentHashMap<String, String>()
    private val pendingLookups = ConcurrentHashMap<String, (Boolean, String) -> Unit>()

    @Volatile private var appCtx: Context? = null
    @Volatile var isConnected: Boolean = false
        private set
    @Volatile var activeChatPeerId: String? = null
    @Volatile private var currentCinemaStatus: String = "Online"

    private val foregroundCount = AtomicInteger(0)
    private val running = AtomicBoolean(false)
    private val packetIdGen = AtomicInteger(1)

    private var socket: SSLSocket? = null
    private var outStream: DataOutputStream? = null
    private val writeLock = Any()

    private var ioExec = Executors.newSingleThreadExecutor()
    private var writeExec = Executors.newSingleThreadExecutor()
    private var sched: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private var pingTask: ScheduledFuture<*>? = null

    private val disconnectRunnable = Runnable {
        if (foregroundCount.get() <= 0) stopEngine()
    }

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    fun getPresence(friendId: String): PeerPresence =
        presenceMap[friendId.uppercase()] ?: PeerPresence(friendId.uppercase(), false, "Offline", 0L)

    fun isFriendOnline(friendId: String): Boolean = getPresence(friendId).isOnline

    fun onActivityForeground(ctx: Context) {
        appCtx = ctx.applicationContext
        mainHandler.removeCallbacks(disconnectRunnable)
        foregroundCount.incrementAndGet()
        if (!running.get()) startEngine()
    }

    fun onActivityBackground() {
        val left = foregroundCount.decrementAndGet().coerceAtLeast(0)
        foregroundCount.set(left)
        if (left == 0) {
            mainHandler.removeCallbacks(disconnectRunnable)
            mainHandler.postDelayed(disconnectRunnable, 4000L)
        }
    }

    fun setCinemaStatus(status: String) {
        currentCinemaStatus = status
        if (isConnected) publishPresence(true, status)
    }

    fun notifyProfileUpdated() {
        if (isConnected) {
            publishMyProfile()
            publishPresence(true, currentCinemaStatus)
        }
        notifyUiUpdated()
    }

    private fun startEngine() {
        if (!running.compareAndSet(false, true)) return
        if (ioExec.isShutdown) ioExec = Executors.newSingleThreadExecutor()
        if (writeExec.isShutdown) writeExec = Executors.newSingleThreadExecutor()
        if (sched.isShutdown) sched = Executors.newSingleThreadScheduledExecutor()
        ioExec.execute { connectionLoop() }
    }

    private fun stopEngine() {
        if (!running.compareAndSet(true, false)) return
        val wasConn = isConnected
        isConnected = false
        pingTask?.cancel(true)
        if (wasConn) {
            try {
                val ctx = appCtx
                if (ctx != null) {
                    val me = SocialStore.getProfile(ctx)
                    val presTopic = "$PREFIX/pres/${SocialCrypto.idHash(me.friendId)}"
                    val offJson = JSONObject().apply {
                        put("id", me.friendId); put("on", false); put("st", "Offline"); put("ts", 0L)
                    }.toString()
                    sendPublishNow(presTopic, offJson, retain = true)
                    sendRawNow(byteArrayOf(0xE0.toByte(), 0x00))
                }
            } catch (_: Exception) {}
        }
        closeQuietly()
        notifyUiUpdated()
    }

    private fun connectionLoop() {
        while (running.get()) {
            try {
                val ctx = appCtx ?: break
                val me = SocialStore.getProfile(ctx)
                val myHash = SocialCrypto.idHash(me.friendId)
                val presTopic = "$PREFIX/pres/$myHash"
                val willMsg = JSONObject().apply {
                    put("id", me.friendId); put("on", false); put("st", "Offline"); put("ts", 0L)
                }.toString()

                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val sock = factory.createSocket(HOST, PORT) as SSLSocket
                sock.soTimeout = 70_000
                sock.tcpNoDelay = true
                sock.startHandshake()

                val inp = DataInputStream(sock.inputStream)
                val out = DataOutputStream(sock.outputStream)
                synchronized(writeLock) {
                    socket = sock
                    outStream = out
                }

                sendConnectWithWill(out, "csps_${UUID.randomUUID().toString().take(10)}", presTopic, willMsg)
                val b1 = inp.readUnsignedByte()
                val rem = readRemainingLength(inp)
                val connack = ByteArray(rem)
                inp.readFully(connack)
                if (b1 != 0x20 || connack.size < 2 || connack[1].toInt() != 0) {
                    throw IllegalStateException("Social MQTT CONNACK rejected")
                }

                isConnected = true
                notifyUiUpdated()

                // Subscribe to own encrypted inbox + all friends
                subscribeAsync("$PREFIX/in/$myHash/+")
                resubscribeAllFriends()
                publishMyProfile()
                publishPresence(true, currentCinemaStatus)

                pingTask?.cancel(true)
                pingTask = sched.scheduleAtFixedRate({
                    if (isConnected) {
                        sendPacketAsync(byteArrayOf(0xC0.toByte(), 0x00))
                    }
                }, 25L, 25L, TimeUnit.SECONDS)

                // Read loop
                while (running.get()) {
                    val hdr = inp.readUnsignedByte()
                    val len = readRemainingLength(inp)
                    if (len < 0 || len > 512 * 1024) break
                    val body = ByteArray(len)
                    if (len > 0) inp.readFully(body)

                    if ((hdr and 0xF0) == 0x30 && body.size >= 2) {
                        val tLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
                        if (2 + tLen <= body.size) {
                            val topic = String(body, 2, tLen, StandardCharsets.UTF_8)
                            val qos = (hdr shr 1) and 0x03
                            val pOff = 2 + tLen + if (qos > 0) 2 else 0
                            if (pOff <= body.size) {
                                val payload = String(body, pOff, body.size - pOff, StandardCharsets.UTF_8)
                                handleIncoming(topic, payload)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                isConnected = false
                pingTask?.cancel(true)
                closeQuietly()
                notifyUiUpdated()
            }
            if (running.get()) {
                try { Thread.sleep(3000L) } catch (_: InterruptedException) { break }
            }
        }
    }

    private fun resubscribeAllFriends() {
        val ctx = appCtx ?: return
        val me = SocialStore.getProfile(ctx)
        friendHashToId.clear()
        pairHashToId.clear()
        for (f in SocialStore.getFriends(ctx)) {
            subscribeFriendTopics(me.friendId, f.friendId)
        }
    }

    private fun subscribeFriendTopics(myId: String, friendId: String) {
        val fHash = SocialCrypto.idHash(friendId)
        val pHash = SocialCrypto.pairTopicHash(myId, friendId)
        friendHashToId[fHash] = friendId.uppercase()
        pairHashToId[pHash] = friendId.uppercase()
        subscribeAsync("$PREFIX/pres/$fHash")
        subscribeAsync("$PREFIX/prof/$fHash")
        subscribeAsync("$PREFIX/dm/$pHash/live")
        subscribeAsync("$PREFIX/dm/$pHash/box/$fHash")
    }

    private fun publishMyProfile() {
        val ctx = appCtx ?: return
        val me = SocialStore.getProfile(ctx)
        val topic = "$PREFIX/prof/${SocialCrypto.idHash(me.friendId)}"
        val json = JSONObject().apply {
            put("id", me.friendId)
            put("name", me.displayName)
            put("bio", me.bio)
            put("av", me.avatarEmoji)
            put("pub", me.publicKeyB64)
            put("img", me.avatarPhotoB64)
            put("ts", System.currentTimeMillis())
        }.toString()
        publishAsync(topic, json, retain = true)
    }

    private fun publishPresence(online: Boolean, status: String) {
        val ctx = appCtx ?: return
        val me = SocialStore.getProfile(ctx)
        val topic = "$PREFIX/pres/${SocialCrypto.idHash(me.friendId)}"
        val json = JSONObject().apply {
            put("id", me.friendId)
            put("on", online)
            put("st", status)
            put("ts", System.currentTimeMillis())
        }.toString()
        publishAsync(topic, json, retain = true)
    }

    fun sendFriendRequest(rawInput: String, onResult: (Boolean, String) -> Unit) {
        val ctx = appCtx ?: return onResult(false, "Network not ready")
        val me = SocialStore.getProfile(ctx)
        val parsed = SocialStore.parseFriendInput(rawInput)
            ?: return onResult(false, "Invalid Friend ID (use CS-XXXXXX or Friend Card)")
        if (parsed.friendId.equals(me.friendId, ignoreCase = true)) {
            return onResult(false, "That is your own Friend ID!")
        }
        if (SocialStore.getFriend(ctx, parsed.friendId) != null) {
            return onResult(false, "${parsed.friendId} is already in your friends list")
        }
        if (!isConnected) {
            return onResult(false, "Connecting to encrypted network... try again in 2s")
        }

        if (!parsed.publicKeyB64.isNullOrBlank()) {
            val ok = publishEncryptedInbox(
                peerId = parsed.friendId,
                peerPubB64 = parsed.publicKeyB64,
                slotName = "req_${SocialCrypto.idHash(me.friendId)}",
                innerJson = JSONObject().apply {
                    put("type", "REQ")
                    put("id", me.friendId); put("name", me.displayName)
                    put("bio", me.bio); put("av", me.avatarEmoji)
                    put("pub", me.publicKeyB64); put("img", me.avatarPhotoB64); put("ts", System.currentTimeMillis())
                }.toString(),
                retain = true
            )
            onResult(ok, if (ok) "Encrypted friend request sent to ${parsed.displayName ?: parsed.friendId}!" else "Encryption failed")
            return
        }

        // Lookup peer's public key from their retained profile slot
        val peerHash = SocialCrypto.idHash(parsed.friendId)
        pendingLookups[peerHash] = onResult
        subscribeAsync("$PREFIX/prof/$peerHash")
        mainHandler.postDelayed({
            val cb = pendingLookups.remove(peerHash)
            if (cb != null) {
                cb(false, "User ${parsed.friendId} not found online yet. Ask them to open CineSync Pro once or share their Friend Card!")
            }
        }, 5000L)
    }

    fun acceptFriendRequest(req: FriendRequestRecord) {
        val ctx = appCtx ?: return
        val me = SocialStore.getProfile(ctx)
        SocialStore.removeRequest(ctx, req.fromId)
        SocialStore.upsertFriend(
            ctx,
            FriendRecord(
                friendId = req.fromId,
                displayName = req.fromName,
                bio = req.fromBio,
                avatarEmoji = req.fromAvatar,
                publicKeyB64 = req.fromPublicKeyB64,
                avatarPhotoB64 = req.fromAvatarPhotoB64
            )
        )
        subscribeFriendTopics(me.friendId, req.fromId)

        // Notify requester with E2EE ACCEPT so both sides link automatically
        publishEncryptedInbox(
            peerId = req.fromId,
            peerPubB64 = req.fromPublicKeyB64,
            slotName = "acc_${SocialCrypto.idHash(me.friendId)}",
            innerJson = JSONObject().apply {
                put("type", "ACCEPT")
                put("id", me.friendId); put("name", me.displayName)
                put("bio", me.bio); put("av", me.avatarEmoji)
                put("pub", me.publicKeyB64); put("img", me.avatarPhotoB64); put("ts", System.currentTimeMillis())
            }.toString(),
            retain = true
        )
        // Clear incoming retained request slot
        publishAsync("$PREFIX/in/${SocialCrypto.idHash(me.friendId)}/req_${SocialCrypto.idHash(req.fromId)}", "", retain = true)
        notifyUiUpdated()
    }

    fun declineFriendRequest(req: FriendRequestRecord) {
        val ctx = appCtx ?: return
        val me = SocialStore.getProfile(ctx)
        SocialStore.removeRequest(ctx, req.fromId)
        publishAsync("$PREFIX/in/${SocialCrypto.idHash(me.friendId)}/req_${SocialCrypto.idHash(req.fromId)}", "", retain = true)
        notifyUiUpdated()
    }

    fun sendDirectMessage(peerId: String, text: String): DirectMessage? {
        val ctx = appCtx ?: return null
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val me = SocialStore.getProfile(ctx)
        val friend = SocialStore.getFriend(ctx, peerId) ?: return null
        val key = SocialCrypto.derivePairKey(me.privateKeyB64, friend.publicKeyB64, me.friendId, friend.friendId) ?: return null

        val msg = DirectMessage(
            peerId = friend.friendId,
            senderId = me.friendId,
            text = clean,
            timestampMs = System.currentTimeMillis()
        )
        SocialStore.appendMessage(ctx, friend.friendId, msg, incrementUnread = false)

        val pHash = SocialCrypto.pairTopicHash(me.friendId, friend.friendId)
        val livePayload = JSONObject().apply {
            put("type", "DM")
            put("id", msg.msgId); put("from", msg.senderId); put("txt", msg.text); put("ts", msg.timestampMs)
        }.toString()
        publishAsync("$PREFIX/dm/$pHash/live", SocialCrypto.encrypt(key, livePayload), retain = false)

        // Also update retained rolling catch-up box (last 15 sent messages, E2EE) for offline delivery
        val mySent = SocialStore.getMessages(ctx, friend.friendId)
            .filter { it.senderId == me.friendId }
            .takeLast(15)
        val boxArr = JSONArray()
        mySent.forEach { m ->
            boxArr.put(JSONObject().apply {
                put("id", m.msgId); put("from", m.senderId); put("txt", m.text); put("ts", m.timestampMs)
            })
        }
        publishAsync("$PREFIX/dm/$pHash/box/${SocialCrypto.idHash(me.friendId)}", SocialCrypto.encrypt(key, boxArr.toString()), retain = true)

        notifyUiUpdated()
        return msg
    }

    fun sendDmTyping(peerId: String, isTyping: Boolean) {
        val ctx = appCtx ?: return
        if (!isConnected) return
        val me = SocialStore.getProfile(ctx)
        val friend = SocialStore.getFriend(ctx, peerId) ?: return
        val key = SocialCrypto.derivePairKey(me.privateKeyB64, friend.publicKeyB64, me.friendId, friend.friendId) ?: return
        val pHash = SocialCrypto.pairTopicHash(me.friendId, friend.friendId)
        val j = JSONObject().apply {
            put("type", "TYPING"); put("from", me.friendId); put("on", isTyping)
        }.toString()
        publishAsync("$PREFIX/dm/$pHash/live", SocialCrypto.encrypt(key, j), retain = false)
    }

    fun sendRoomInvite(friend: FriendRecord, roomCode: String, roomPassword: String, movieTitle: String): Boolean {
        val ctx = appCtx ?: return false
        val me = SocialStore.getProfile(ctx)
        val inner = JSONObject().apply {
            put("type", "INVITE")
            put("iid", UUID.randomUUID().toString().take(10))
            put("fromId", me.friendId)
            put("fromName", me.displayName)
            put("fromAv", me.avatarEmoji)
            put("fromImg", me.avatarPhotoB64)
            put("code", roomCode)
            put("pass", roomPassword)
            put("movie", movieTitle.take(60))
            put("ts", System.currentTimeMillis())
        }.toString()
        return publishEncryptedInbox(
            peerId = friend.friendId,
            peerPubB64 = friend.publicKeyB64,
            slotName = "inv_${SocialCrypto.idHash(me.friendId)}",
            innerJson = inner,
            retain = false
        )
    }

    private fun publishEncryptedInbox(
        peerId: String,
        peerPubB64: String,
        slotName: String,
        innerJson: String,
        retain: Boolean
    ): Boolean {
        val ctx = appCtx ?: return false
        val me = SocialStore.getProfile(ctx)
        val key = SocialCrypto.derivePairKey(me.privateKeyB64, peerPubB64, me.friendId, peerId) ?: return false
        val env = JSONObject().apply {
            put("sid", me.friendId)
            put("spub", me.publicKeyB64)
            put("ct", SocialCrypto.encrypt(key, innerJson))
        }.toString()
        publishAsync("$PREFIX/in/${SocialCrypto.idHash(peerId)}/$slotName", env, retain = retain)
        return true
    }

    private fun handleIncoming(topic: String, payload: String) {
        val ctx = appCtx ?: return
        if (payload.isBlank()) return
        val me = SocialStore.getProfile(ctx)
        val parts = topic.removePrefix("$PREFIX/").split("/")
        if (parts.size < 2) return

        when (parts[0]) {
            "prof" -> {
                val hash = parts[1]
                try {
                    val o = JSONObject(payload)
                    val id = o.optString("id").uppercase()
                    val pub = o.optString("pub")
                    if (id.isBlank() || pub.isBlank()) return
                    val lookupCb = pendingLookups.remove(hash)
                    if (lookupCb != null) {
                        val ok = publishEncryptedInbox(
                            peerId = id,
                            peerPubB64 = pub,
                            slotName = "req_${SocialCrypto.idHash(me.friendId)}",
                            innerJson = JSONObject().apply {
                                put("type", "REQ")
                                put("id", me.friendId); put("name", me.displayName)
                                put("bio", me.bio); put("av", me.avatarEmoji)
                                put("pub", me.publicKeyB64); put("img", me.avatarPhotoB64); put("ts", System.currentTimeMillis())
                            }.toString(),
                            retain = true
                        )
                        val name = o.optString("name", id)
                        mainHandler.post {
                            lookupCb(ok, if (ok) "Encrypted friend request sent to $name!" else "Failed to send request")
                        }
                    }
                    val existing = SocialStore.getFriend(ctx, id)
                    if (existing != null) {
                        SocialStore.upsertFriend(
                            ctx,
                            existing.copy(
                                displayName = o.optString("name", existing.displayName),
                                bio = o.optString("bio", existing.bio),
                                avatarEmoji = o.optString("av", existing.avatarEmoji),
                                publicKeyB64 = pub,
                                avatarPhotoB64 = if (o.has("img")) o.optString("img", "") else existing.avatarPhotoB64
                            )
                        )
                        notifyUiUpdated()
                    }
                } catch (_: Exception) {}
            }

            "pres" -> {
                val hash = parts[1]
                try {
                    val o = JSONObject(payload)
                    val fid = (o.optString("id").ifBlank { friendHashToId[hash].orEmpty() }).uppercase()
                    if (fid.isBlank()) return
                    val on = o.optBoolean("on", false)
                    val st = if (on) o.optString("st", "Online") else "Offline"
                    presenceMap[fid] = PeerPresence(fid, on, st, System.currentTimeMillis())
                    notifyUiUpdated()
                } catch (_: Exception) {}
            }

            "in" -> {
                if (parts.size < 3) return
                val slot = parts[2]
                try {
                    val env = JSONObject(payload)
                    val sid = env.optString("sid").uppercase()
                    val spub = env.optString("spub")
                    val ct = env.optString("ct")
                    if (sid.isBlank() || sid == me.friendId || spub.isBlank() || ct.isBlank()) return
                    val key = SocialCrypto.derivePairKey(me.privateKeyB64, spub, me.friendId, sid) ?: return
                    val plain = SocialCrypto.decrypt(key, ct) ?: return
                    val o = JSONObject(plain)
                    when (o.optString("type")) {
                        "REQ" -> {
                            val req = FriendRequestRecord(
                                fromId = sid,
                                fromName = o.optString("name", sid),
                                fromBio = o.optString("bio", ""),
                                fromAvatar = o.optString("av", "🎬"),
                                fromPublicKeyB64 = spub,
                                timestampMs = o.optLong("ts", System.currentTimeMillis()),
                                fromAvatarPhotoB64 = o.optString("img", "")
                            )
                            if (SocialStore.getFriend(ctx, sid) != null) {
                                publishAsync("$PREFIX/in/${SocialCrypto.idHash(me.friendId)}/$slot", "", retain = true)
                            } else {
                                SocialStore.upsertRequest(ctx, req)
                                notifyUiUpdated()
                            }
                        }
                        "ACCEPT" -> {
                            SocialStore.removeRequest(ctx, sid)
                            SocialStore.upsertFriend(
                                ctx,
                                FriendRecord(
                                    friendId = sid,
                                    displayName = o.optString("name", sid),
                                    bio = o.optString("bio", ""),
                                    avatarEmoji = o.optString("av", "🎬"),
                                    publicKeyB64 = spub,
                                    avatarPhotoB64 = o.optString("img", "")
                                )
                            )
                            subscribeFriendTopics(me.friendId, sid)
                            publishAsync("$PREFIX/in/${SocialCrypto.idHash(me.friendId)}/$slot", "", retain = true)
                            notifyUiUpdated()
                        }
                        "INVITE" -> {
                            val iid = o.optString("iid")
                            val code = o.optString("code")
                            if (iid.isBlank() || code.isBlank() || SocialStore.isInviteSeen(ctx, iid)) return
                            SocialStore.markInviteSeen(ctx, iid)
                            val inv = RoomInvitePayload(
                                inviteId = iid,
                                fromId = sid,
                                fromName = o.optString("fromName", sid),
                                fromAvatar = o.optString("fromAv", "🎬"),
                                roomCode = code,
                                roomPassword = o.optString("pass", ""),
                                movieTitle = o.optString("movie", ""),
                                timestampMs = o.optLong("ts", System.currentTimeMillis()),
                                fromAvatarPhotoB64 = o.optString("fromImg", "")
                            )
                            mainHandler.post { listeners.forEach { it.onRoomInvite(inv) } }
                        }
                    }
                } catch (_: Exception) {}
            }

            "dm" -> {
                if (parts.size < 3) return
                val pHash = parts[1]
                val fid = pairHashToId[pHash] ?: return
                val friend = SocialStore.getFriend(ctx, fid) ?: return
                val key = SocialCrypto.derivePairKey(me.privateKeyB64, friend.publicKeyB64, me.friendId, friend.friendId) ?: return
                val plain = SocialCrypto.decrypt(key, payload) ?: return

                if (parts[2] == "live") {
                    try {
                        val o = JSONObject(plain)
                        when (o.optString("type")) {
                            "DM" -> {
                                val from = o.optString("from").uppercase()
                                if (from == me.friendId) return
                                val msg = DirectMessage(
                                    msgId = o.optString("id"),
                                    peerId = friend.friendId,
                                    senderId = from,
                                    text = o.optString("txt"),
                                    timestampMs = o.optLong("ts", System.currentTimeMillis())
                                )
                                val isViewing = activeChatPeerId.equals(friend.friendId, ignoreCase = true)
                                if (SocialStore.appendMessage(ctx, friend.friendId, msg, incrementUnread = !isViewing)) {
                                    mainHandler.post {
                                        listeners.forEach { it.onDirectMessage(msg); it.onSocialUpdated() }
                                    }
                                }
                            }
                            "TYPING" -> {
                                val from = o.optString("from").uppercase()
                                if (from != me.friendId) {
                                    val on = o.optBoolean("on", false)
                                    mainHandler.post { listeners.forEach { it.onPeerTyping(friend.friendId, on) } }
                                }
                            }
                        }
                    } catch (_: Exception) {}
                } else if (parts[2] == "box" && parts.size >= 4) {
                    if (parts[3] == SocialCrypto.idHash(me.friendId)) return
                    try {
                        val arr = JSONArray(plain)
                        var addedAny = false
                        val isViewing = activeChatPeerId.equals(friend.friendId, ignoreCase = true)
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val from = o.optString("from").uppercase()
                            if (from == me.friendId) continue
                            val msg = DirectMessage(
                                msgId = o.optString("id"),
                                peerId = friend.friendId,
                                senderId = from,
                                text = o.optString("txt"),
                                timestampMs = o.optLong("ts", System.currentTimeMillis())
                            )
                            if (SocialStore.appendMessage(ctx, friend.friendId, msg, incrementUnread = !isViewing)) {
                                addedAny = true
                                mainHandler.post { listeners.forEach { it.onDirectMessage(msg) } }
                            }
                        }
                        if (addedAny) notifyUiUpdated()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun notifyUiUpdated() {
        mainHandler.post { listeners.forEach { it.onSocialUpdated() } }
    }

    // ===================== MINIMAL MQTT 3.1.1 FRAMING =====================

    private fun sendConnectWithWill(out: DataOutputStream, clientId: String, willTopic: String, willMsg: String) {
        val body = ByteArrayOutputStream()
        writeUtf8(body, "MQTT")
        body.write(0x04) // MQTT 3.1.1
        body.write(0x26) // CleanSession(0x02) | WillFlag(0x04) | WillRetain(0x20)
        body.write(0x00); body.write(60) // KeepAlive 60s
        writeUtf8(body, clientId)
        writeUtf8(body, willTopic)
        writeUtf8(body, willMsg)
        val pkt = framePacket(0x10, body.toByteArray())
        synchronized(writeLock) { out.write(pkt); out.flush() }
    }

    private fun subscribeAsync(topic: String) {
        val body = ByteArrayOutputStream()
        val pid = packetIdGen.getAndIncrement() and 0xFFFF
        body.write((pid shr 8) and 0xFF); body.write(pid and 0xFF)
        writeUtf8(body, topic)
        body.write(0x00) // QoS 0
        sendPacketAsync(framePacket(0x82, body.toByteArray()))
    }

    private fun publishAsync(topic: String, payload: String, retain: Boolean) {
        val body = ByteArrayOutputStream()
        writeUtf8(body, topic)
        body.write(payload.toByteArray(StandardCharsets.UTF_8))
        sendPacketAsync(framePacket(if (retain) 0x31 else 0x30, body.toByteArray()))
    }

    private fun sendPublishNow(topic: String, payload: String, retain: Boolean) {
        val body = ByteArrayOutputStream()
        writeUtf8(body, topic)
        body.write(payload.toByteArray(StandardCharsets.UTF_8))
        sendRawNow(framePacket(if (retain) 0x31 else 0x30, body.toByteArray()))
    }

    private fun sendPacketAsync(pkt: ByteArray) {
        if (!isConnected) return
        writeExec.execute { sendRawNow(pkt) }
    }

    private fun sendRawNow(pkt: ByteArray) {
        try {
            synchronized(writeLock) {
                outStream?.write(pkt)
                outStream?.flush()
            }
        } catch (_: Exception) {}
    }

    private fun framePacket(headerByte: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 5)
        out.write(headerByte)
        var x = payload.size
        do {
            var digit = x % 128
            x /= 128
            if (x > 0) digit = digit or 0x80
            out.write(digit)
        } while (x > 0)
        out.write(payload)
        return out.toByteArray()
    }

    private fun writeUtf8(out: ByteArrayOutputStream, s: String) {
        val b = s.toByteArray(StandardCharsets.UTF_8)
        out.write((b.size shr 8) and 0xFF)
        out.write(b.size and 0xFF)
        out.write(b)
    }

    private fun readRemainingLength(inp: DataInputStream): Int {
        var mult = 1
        var value = 0
        var count = 0
        do {
            val encoded = inp.readUnsignedByte()
            value += (encoded and 127) * mult
            mult *= 128
            if (++count > 4) return -1
        } while ((encoded and 128) != 0)
        return value
    }

    private fun closeQuietly() {
        synchronized(writeLock) {
            try { socket?.close() } catch (_: Exception) {}
            socket = null
            outStream = null
        }
    }
}
