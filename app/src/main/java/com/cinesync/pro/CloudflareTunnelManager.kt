package com.cinesync.pro

import android.content.Context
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class CloudflareTunnelManager(private val context: Context) {

    @Volatile private var process: Process? = null
    @Volatile private var activePublicBaseUrl: String? = null
    private val starting = AtomicBoolean(false)

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun getPublicBaseUrl(): String? = if (process?.isAlive == true) activePublicBaseUrl else null

    fun startBlocking(localPort: Int, onLog: (String) -> Unit = {}): Result<String> {
        stop()
        if (!starting.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("Tunnel already starting"))
        }
        try {
            val bin = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")
            if (!bin.exists()) {
                return Result.failure(IllegalStateException("Cloudflare binary not found in APK"))
            }

            // 1. Provision Quick Tunnel using Android's native DNS via OkHttp
            val req = Request.Builder()
                .url("https://api.trycloudflare.com/tunnel")
                .header("User-Agent", "cloudflared/2026.1.0")
                .header("Accept", "application/json")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()

            val respJson = http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Cloudflare API HTTP ${resp.code}")
                JSONObject(body)
            }
            val resultObj = respJson.optJSONObject("result")
                ?: error("Invalid tunnel API response")
            val tunnelId = resultObj.getString("id")
            val hostname = resultObj.getString("hostname")
            val accountTag = resultObj.getString("account_tag")
            val secret = resultObj.getString("secret")

            // 2. Write credentials + ingress config into app cacheDir
            val workDir = File(context.cacheDir, "cftunnel").apply { mkdirs() }
            val credsFile = File(workDir, "$tunnelId.json")
            val credsJson = JSONObject().apply {
                put("AccountTag", accountTag)
                put("TunnelID", tunnelId)
                put("TunnelSecret", secret)
            }.toString()
            credsFile.writeText(credsJson)

            val configFile = File(workDir, "config.yml")
            configFile.writeText(
                "tunnel: $tunnelId\n" +
                "credentials-file: ${credsFile.absolutePath}\n" +
                "ingress:\n" +
                "  - hostname: $hostname\n" +
                "    service: http://127.0.0.1:$localPort\n" +
                "  - service: http_status:404\n"
            )

            // 3. Resolve Cloudflare edge IPs natively on Android (bypasses Go DNS)
            val edgeIps = resolveEdgeIpv4()
            val cmd = mutableListOf(
                bin.absolutePath, "tunnel",
                "--config", configFile.absolutePath,
                "--protocol", "http2",
                "--edge-ip-version", "4",
                "--ha-connections", "2",
                "--no-autoupdate"
            )
            for (ip in edgeIps.take(4)) {
                cmd.add("--edge")
                cmd.add(ip)
            }
            cmd.add("run")
            cmd.add(tunnelId)

            val proc = ProcessBuilder(cmd)
                .directory(workDir)
                .redirectErrorStream(true)
                .start()
            process = proc

            val readyLatch = CountDownLatch(1)
            val lastErr = AtomicReference("Tunnel exited before registering")

            Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        var line: String?
                        while (br.readLine().also { line = it } != null) {
                            val l = line ?: continue
                            onLog(l)
                            if (l.contains("Registered tunnel connection", ignoreCase = true)) {
                                readyLatch.countDown()
                            } else if (l.contains("ERR", ignoreCase = true)) {
                                lastErr.set(l.take(140))
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    readyLatch.countDown()
                }
            }, "CineSync-CFLog").apply {
                isDaemon = true
                start()
            }

            val connected = readyLatch.await(16, TimeUnit.SECONDS)
            if (connected && proc.isAlive) {
                val baseUrl = "https://$hostname"
                activePublicBaseUrl = baseUrl
                return Result.success(baseUrl)
            }
            stop()
            return Result.failure(IllegalStateException(lastErr.get()))
        } catch (e: Exception) {
            stop()
            return Result.failure(e)
        } finally {
            starting.set(false)
        }
    }

    private fun resolveEdgeIpv4(): List<String> {
        val out = LinkedHashSet<String>()
        for (host in listOf("region1.v2.argotunnel.com", "region2.v2.argotunnel.com")) {
            try {
                InetAddress.getAllByName(host)
                    .filterIsInstance<Inet4Address>()
                    .forEach { it.hostAddress?.let { ip -> out.add("$ip:7844") } }
            } catch (_: Exception) {
            }
        }
        if (out.isEmpty()) {
            out.addAll(listOf("198.41.192.77:7844", "198.41.192.107:7844", "198.41.200.43:7844", "198.41.200.63:7844"))
        }
        return out.toList()
    }

    @Synchronized
    fun stop() {
        activePublicBaseUrl = null
        val p = process
        process = null
        if (p != null) {
            try { p.destroy() } catch (_: Exception) {}
            try {
                if (!p.waitFor(500, TimeUnit.MILLISECONDS)) p.destroyForcibly()
            } catch (_: Exception) {}
        }
    }
}
