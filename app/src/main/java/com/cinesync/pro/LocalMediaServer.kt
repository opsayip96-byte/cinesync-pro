package com.cinesync.pro

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LocalMediaServer(private val context: Context) {

    data class StreamSession(
        val token: String,
        val port: Int,
        val displayName: String,
        val lanUrls: List<String>
    )

    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private var workerPool: ExecutorService? = null
    @Volatile private var activeUri: Uri? = null
    @Volatile private var activeToken: String = ""
    @Volatile private var activeMime: String = "video/mp4"
    @Volatile private var activeFileSize: Long = -1L
    @Volatile private var tunnelBaseUrl: String? = null

    fun setTunnelBaseUrl(baseUrl: String?) {
        tunnelBaseUrl = baseUrl?.trimEnd('/')
    }

    @Synchronized
    fun ensureListening(): Int {
        serverSocket?.takeIf { running && !it.isClosed }?.let { return it.localPort }
        val ss = ServerSocket(0).apply { reuseAddress = true }
        serverSocket = ss
        running = true
        workerPool = Executors.newCachedThreadPool()
        Thread({
            while (running) {
                try {
                    val client = ss.accept()
                    workerPool?.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }, "CineSync-LocalServer").apply {
            isDaemon = true
            start()
        }
        return ss.localPort
    }

    @Synchronized
    fun setActiveMedia(uri: Uri): StreamSession {
        val port = ensureListening()
        val displayName = queryDisplayName(uri)
        activeUri = uri
        activeToken = UUID.randomUUID().toString().replace("-", "").take(16)
        activeMime = resolveMimeType(uri, displayName)
        activeFileSize = queryFileSize(uri)
        return StreamSession(activeToken, port, displayName, buildLanUrls(port, activeToken))
    }

    @Synchronized
    fun start(uri: Uri): StreamSession = setActiveMedia(uri)

    @Synchronized
    fun clearActiveMedia() {
        activeUri = null
        activeToken = ""
    }

    fun getAllStreamUrlsString(): String {
        val port = serverSocket?.localPort ?: return ""
        val token = activeToken
        if (!running || token.isBlank()) return ""
        val all = mutableListOf<String>()
        all.addAll(buildLanUrls(port, token))
        tunnelBaseUrl?.takeIf { it.startsWith("https://") }?.let {
            all.add("$it/stream/$token")
        }
        return all.distinct().joinToString("|")
    }

    @Synchronized
    fun stop() {
        running = false
        tunnelBaseUrl = null
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        try { workerPool?.shutdownNow() } catch (_: Exception) {}
        workerPool = null
        activeUri = null
        activeToken = ""
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 20_000
                s.tcpNoDelay = true
                try { s.sendBufferSize = 128 * 1024 } catch (_: Exception) {}
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val reqLine = reader.readLine() ?: return
                val parts = reqLine.trim().split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val path = parts[1].substringBefore('?')

                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0 && line.substring(0, idx).trim().equals("range", true)) {
                        rangeHeader = line.substring(idx + 1).trim()
                    }
                }

                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val uri = activeUri
                if (uri == null || path != "/stream/$activeToken") {
                    writeSimple(out, "403 Forbidden", "Forbidden"); return
                }
                if (method != "GET" && method != "HEAD") {
                    writeSimple(out, "405 Method Not Allowed", "Method Not Allowed"); return
                }

                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val ch = fis.channel
                        val total = when {
                            pfd.statSize > 0L -> pfd.statSize
                            activeFileSize > 0L -> activeFileSize
                            else -> try { ch.size() } catch (_: Exception) { -1L }
                        }
                        if (total <= 0L) { writeSimple(out, "500 Error", "Unreadable"); return }

                        var start = 0L
                        var end = total - 1L
                        var partial = false
                        if (!rangeHeader.isNullOrBlank() && rangeHeader.lowercase(Locale.US).startsWith("bytes=")) {
                            val spec = rangeHeader.substringAfter("=").substringBefore(",").trim()
                            val dash = spec.indexOf('-')
                            if (dash >= 0) {
                                val sStr = spec.substring(0, dash).trim()
                                val eStr = spec.substring(dash + 1).trim()
                                if (sStr.isEmpty() && eStr.isNotEmpty()) {
                                    start = (total - (eStr.toLongOrNull() ?: 0L)).coerceAtLeast(0L)
                                    partial = true
                                } else {
                                    sStr.toLongOrNull()?.let {
                                        start = it
                                        end = eStr.toLongOrNull()?.coerceAtMost(total - 1L) ?: (total - 1L)
                                        partial = true
                                    }
                                }
                            }
                        }
                        if (start < 0L || start >= total || end < start) {
                            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                            out.flush(); return
                        }

                        val len = (end - start) + 1L
                        val status = if (partial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
                        val hdr = buildString {
                            append("$status\r\nContent-Type: $activeMime\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\n")
                            if (partial) append("Content-Range: bytes $start-$end/$total\r\n")
                            append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
                        }
                        out.write(hdr.toByteArray(Charsets.US_ASCII))
                        out.flush()
                        if (method == "HEAD") return

                        ch.position(start)
                        val buf = ByteArray(64 * 1024)
                        val bb = ByteBuffer.wrap(buf)
                        var rem = len
                        while (rem > 0L && running) {
                            bb.clear()
                            bb.limit(minOf(buf.size.toLong(), rem).toInt())
                            val n = ch.read(bb)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            rem -= n
                        }
                        out.flush()
                    }
                } ?: writeSimple(out, "404 Not Found", "Unavailable")
            } catch (_: Exception) {
            }
        }
    }

    private fun writeSimple(out: OutputStream, status: String, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 $status\r\nContent-Type: text/plain\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.write(b); out.flush()
    }

    private fun queryDisplayName(uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Local Movie"
    }

    private fun queryFileSize(uri: Uri): Long {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
            }
        } catch (_: Exception) {}
        return -1L
    }

    private fun resolveMimeType(uri: Uri, name: String): String {
        val cr = try { context.contentResolver.getType(uri) } catch (_: Exception) { null }
        if (!cr.isNullOrBlank() && cr != "application/octet-stream") return cr
        val l = name.lowercase(Locale.US)
        return when {
            l.endsWith(".mkv") -> "video/x-matroska"
            l.endsWith(".webm") -> "video/webm"
            l.endsWith(".mov") -> "video/quicktime"
            l.endsWith(".ts") || l.endsWith(".m2ts") -> "video/mp2t"
            else -> "video/mp4"
        }
    }

    private fun buildLanUrls(port: Int, token: String): List<String> {
        val scored = mutableListOf<Pair<Int, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in ifaces.toList()) {
                if (!iface.isUp || iface.isLoopback) continue
                val n = iface.name.lowercase(Locale.US)
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("wwan") ||
                    n.startsWith("pdp") || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("dummy")) continue
                val prio = when {
                    n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") -> 0
                    n.startsWith("wlan") -> 1
                    else -> 2
                }
                for (a in iface.inetAddresses.toList()) {
                    if (a is Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress) {
                        val ip = a.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            scored.add(prio to "http://$ip:$port/stream/$token")
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return scored.sortedBy { it.first }.map { it.second }.distinct()
    }

    companion object {
        fun buildLocalMediaRaw(token: String, displayName: String) = "local://$token/${Uri.encode(displayName)}"

        fun parseLocalTitle(mediaRaw: String): String {
            if (!mediaRaw.startsWith("local://")) return "Host Local Movie"
            val enc = mediaRaw.removePrefix("local://").substringAfter('/', "")
            return if (enc.isNotBlank()) Uri.decode(enc) else "Host Local Movie"
        }

        private fun probeOnce(url: String, timeoutMs: Int): Boolean {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Range", "bytes=0-0")
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = true
                    useCaches = false
                }
                val code = conn.responseCode
                code == 206 || code == 200
            } catch (_: Exception) {
                false
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }

        /** Parallel LAN + Cloudflare Tunnel race: picks LAN instantly on same Wi-Fi, or pre-warmed HTTPS tunnel in ~250ms globally */
        fun findBestStreamUrl(urlsPipeSeparated: String): String? {
            val urls = urlsPipeSeparated.split("|").map { it.trim() }.filter { it.startsWith("http") }
            if (urls.isEmpty()) return null
            val lanUrls = urls.filter { it.startsWith("http://") }
            val tunnelUrls = urls.filter { it.startsWith("https://") }

            val lanWinner = AtomicReference<String?>(null)
            val tunnelWinner = AtomicReference<String?>(null)
            val lanDone = CountDownLatch(lanUrls.size)
            val anyWinner = CountDownLatch(1)
            val totalTasks = lanUrls.size + tunnelUrls.size
            val allDone = CountDownLatch(totalTasks)
            val pool = Executors.newFixedThreadPool(totalTasks.coerceAtMost(4))

            for (u in lanUrls) {
                pool.execute {
                    try {
                        if (probeOnce(u, 750)) {
                            lanWinner.compareAndSet(null, u)
                            anyWinner.countDown()
                        }
                    } finally {
                        lanDone.countDown()
                        allDone.countDown()
                    }
                }
            }
            for (u in tunnelUrls) {
                pool.execute {
                    try {
                        repeat(3) { attempt ->
                            if (lanWinner.get() != null) return@execute
                            if (probeOnce(u, 2200)) {
                                tunnelWinner.compareAndSet(null, u)
                                anyWinner.countDown()
                                return@execute
                            }
                            if (attempt < 2 && lanWinner.get() == null) {
                                try { Thread.sleep(900L) } catch (_: Exception) { return@execute }
                            }
                        }
                    } finally {
                        allDone.countDown()
                    }
                }
            }

            try {
                val deadline = System.currentTimeMillis() + 6500L
                while (System.currentTimeMillis() < deadline) {
                    if (lanWinner.get() != null) return lanWinner.get()
                    if (tunnelWinner.get() != null) {
                        if (lanUrls.isNotEmpty()) lanDone.await(220, TimeUnit.MILLISECONDS)
                        return lanWinner.get() ?: tunnelWinner.get()
                    }
                    if (allDone.count == 0L) break
                    anyWinner.await(120, TimeUnit.MILLISECONDS)
                }
                return lanWinner.get() ?: tunnelWinner.get()
            } catch (_: Exception) {
                return lanWinner.get() ?: tunnelWinner.get()
            } finally {
                pool.shutdownNow()
            }
        }
    }
}
