package com.cinesync.pro

import android.content.Context
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetAddress
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class CloudflareTunnelManager(private val context: Context) {

    @Volatile private var process: Process? = null
    @Volatile private var activePublicBaseUrl: String? = null
    @Volatile private var activeLocalPort: Int = -1
    private val lock = Any()
    @Volatile private var inflightLatch: CountDownLatch? = null
    @Volatile private var inflightResult: Result<String>? = null

    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    fun getPublicBaseUrl(): String? = if (process?.isAlive == true) activePublicBaseUrl else null

    fun startBlocking(localPort: Int, onLog: (String) -> Unit = {}): Result<String> {
        var waitLatch: CountDownLatch? = null
        synchronized(lock) {
            if (process?.isAlive == true && activeLocalPort == localPort && activePublicBaseUrl != null) {
                return Result.success(activePublicBaseUrl!!)
            }
            if (inflightLatch != null && activeLocalPort == localPort) {
                waitLatch = inflightLatch
            } else {
                stopLocked()
                activeLocalPort = localPort
                inflightResult = null
                inflightLatch = CountDownLatch(1)
            }
        }

        waitLatch?.let { latch ->
            latch.await(24, TimeUnit.SECONDS)
            return inflightResult ?: getPublicBaseUrl()?.let { Result.success(it) }
                ?: Result.failure(IllegalStateException("Tunnel startup timed out"))
        }

        val myLatch = inflightLatch
        val res = launchInternal(localPort, onLog)
        synchronized(lock) {
            inflightResult = res
            myLatch?.countDown()
            if (inflightLatch === myLatch) inflightLatch = null
        }
        return res
    }

    private fun launchInternal(localPort: Int, onLog: (String) -> Unit): Result<String> {
        try {
            val bin = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")
            if (!bin.exists()) return Result.failure(IllegalStateException("libcloudflared.so missing from APK"))

            val req = Request.Builder()
                .url("https://api.trycloudflare.com/tunnel")
                .header("User-Agent", "cloudflared/2026.10.0")
                .header("Accept", "application/json")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()

            val respJson = http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Cloudflare API HTTP ${resp.code}")
                JSONObject(body)
            }
            val r = respJson.optJSONObject("result") ?: error("Invalid tunnel API response")
            val tunnelId = r.getString("id")
            val hostname = r.getString("hostname")

            val workDir = File(context.cacheDir, "cftunnel").apply { mkdirs() }
            val caBundle = ensureCaBundle(workDir)
            val credsFile = File(workDir, "$tunnelId.json")
            credsFile.writeText(
                JSONObject().apply {
                    put("AccountTag", r.getString("account_tag"))
                    put("TunnelID", tunnelId)
                    put("TunnelSecret", r.getString("secret"))
                }.toString()
            )
            val configFile = File(workDir, "config.yml")
            configFile.writeText(
                "tunnel: $tunnelId\ncredentials-file: ${credsFile.absolutePath}\ningress:\n  - service: http://127.0.0.1:$localPort\n"
            )

            val cmd = mutableListOf(
                bin.absolutePath, "tunnel",
                "--config", configFile.absolutePath,
                "--metrics", "127.0.0.1:0",
                "--protocol", "http2",
                "--edge-ip-version", "4",
                "--ha-connections", "1",
                "--no-autoupdate"
            )
            for (ip in resolveEdgeIpv4().take(4)) { cmd.add("--edge"); cmd.add(ip) }
            cmd.add("run"); cmd.add(tunnelId)

            val pb = ProcessBuilder(cmd).directory(workDir).redirectErrorStream(true)
            pb.environment().apply {
                put("SSL_CERT_FILE", caBundle.absolutePath)
                put("HOME", workDir.absolutePath)
                put("TMPDIR", workDir.absolutePath)
            }

            val proc = pb.start()
            process = proc

            val readyLatch = CountDownLatch(1)
            val lastErr = AtomicReference("Tunnel exited before registering")
            val registered = AtomicBoolean(false)

            Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        var line: String?
                        while (br.readLine().also { line = it } != null) {
                            val l = line ?: continue
                            onLog(l)
                            if (l.contains("Registered tunnel connection", true) ||
                                (l.contains("registered", true) && l.contains("connIndex", true))
                            ) {
                                registered.set(true); readyLatch.countDown()
                            } else if (l.contains("ERR", true) || l.contains("failed", true)) {
                                lastErr.set(l.take(160))
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    readyLatch.countDown()
                }
            }, "CineSync-CFLog").apply { isDaemon = true; start() }

            readyLatch.await(20, TimeUnit.SECONDS)
            if (registered.get() && proc.isAlive) {
                val baseUrl = "https://$hostname"
                activePublicBaseUrl = baseUrl
                // Warm local DNS resolver silently in background
                try { InetAddress.getAllByName(hostname) } catch (_: Exception) {}
                return Result.success(baseUrl)
            }
            stop()
            return Result.failure(IllegalStateException(lastErr.get()))
        } catch (e: Exception) {
            stop()
            return Result.failure(e)
        }
    }

    private fun ensureCaBundle(workDir: File): File {
        val pem = File(workDir, "cacerts.pem")
        if (pem.exists() && pem.length() > 4096L) return pem
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        val x509 = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val sb = StringBuilder()
        for (cert in x509.acceptedIssuers) {
            sb.append("-----BEGIN CERTIFICATE-----\n")
            val b64 = Base64.encodeToString(cert.encoded, Base64.DEFAULT)
            sb.append(b64)
            if (!b64.endsWith("\n")) sb.append("\n")
            sb.append("-----END CERTIFICATE-----\n")
        }
        pem.writeText(sb.toString())
        return pem
    }

    private fun resolveEdgeIpv4(): List<String> {
        val out = LinkedHashSet<String>()
        for (host in listOf("region1.v2.argotunnel.com", "region2.v2.argotunnel.com")) {
            try {
                InetAddress.getAllByName(host)
                    .filterIsInstance<Inet4Address>()
                    .forEach { it.hostAddress?.let { ip -> out.add("$ip:7844") } }
            } catch (_: Exception) {}
        }
        if (out.isEmpty()) {
            out.addAll(listOf("198.41.192.77:7844", "198.41.192.107:7844", "198.41.200.43:7844", "198.41.200.63:7844"))
        }
        return out.toList()
    }

    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        activePublicBaseUrl = null
        activeLocalPort = -1
        val p = process
        process = null
        if (p != null) {
            try { p.destroy() } catch (_: Exception) {}
            try { if (!p.waitFor(400, TimeUnit.MILLISECONDS)) p.destroyForcibly() } catch (_: Exception) {}
        }
    }
}
