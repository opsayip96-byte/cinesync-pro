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
                return Result.failure(IllegalStateException("libcloudflared.so missing from APK"))
            }

            // 1. Provision Quick Tunnel using Android native DNS via OkHttp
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
            val resultObj = respJson.optJSONObject("result")
                ?: error("Invalid tunnel API response")
            val tunnelId = resultObj.getString("id")
            val hostname = resultObj.getString("hostname")
            val accountTag = resultObj.getString("account_tag")
            val secret = resultObj.getString("secret")

            // 2. Write credentials, catch-all ingress config, and Android CA bundle
            val workDir = File(context.cacheDir, "cftunnel").apply { mkdirs() }
            val caBundle = ensureCaBundle(workDir)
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
                "  - service: http://127.0.0.1:$localPort\n"
            )

            // 3. Resolve Cloudflare edge IPs natively on Android + launch with SSL_CERT_FILE & loopback metrics
            val edgeIps = resolveEdgeIpv4()
            val cmd = mutableListOf(
                bin.absolutePath, "tunnel",
                "--config", configFile.absolutePath,
                "--metrics", "127.0.0.1:0",
                "--protocol", "http2",
                "--edge-ip-version", "4",
                "--ha-connections", "1",
                "--no-autoupdate"
            )
            for (ip in edgeIps.take(4)) {
                cmd.add("--edge")
                cmd.add(ip)
            }
            cmd.add("run")
            cmd.add(tunnelId)

            val pb = ProcessBuilder(cmd)
                .directory(workDir)
                .redirectErrorStream(true)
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
                            if (l.contains("Registered tunnel connection", ignoreCase = true) ||
                                (l.contains("registered", ignoreCase = true) && l.contains("connIndex", ignoreCase = true))
                            ) {
                                registered.set(true)
                                readyLatch.countDown()
                            } else if (l.contains("ERR", ignoreCase = true) ||
                                l.contains("failed", ignoreCase = true) ||
                                l.contains("error", ignoreCase = true)
                            ) {
                                lastErr.set(l.take(180))
                            }
                        }
                    }
                } catch (e: Exception) {
                    lastErr.set(e.message ?: "Log reader error")
                } finally {
                    readyLatch.countDown()
                }
            }, "CineSync-CFLog").apply {
                isDaemon = true
                start()
            }

            readyLatch.await(22, TimeUnit.SECONDS)
            if (registered.get() && proc.isAlive) {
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
