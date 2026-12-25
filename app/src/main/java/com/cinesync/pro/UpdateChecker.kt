package com.cinesync.pro

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object UpdateChecker {

    private const val RELEASES_API_URL =
        "https://api.github.com/repos/opsayip96-byte/cinesync-pro/releases/latest"
    private const val RELEASES_PAGE_URL =
        "https://github.com/opsayip96-byte/cinesync-pro/releases/latest"

    private var checkedThisSession = false

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun check(activity: Activity) {
        if (checkedThisSession) return
        checkedThisSession = true

        val currentVersion = getInstalledVersion(activity) ?: return

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val request = Request.Builder()
                    .url(RELEASES_API_URL)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "CineSyncPro-Android")
                    .build()

                val bodyText = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@launch
                    response.body?.string() ?: return@launch
                }

                val json = JSONObject(bodyText)
                val latestTag = json.optString("tag_name", "").trim()
                if (latestTag.isEmpty() || !isNewerVersion(latestTag, currentVersion)) {
                    return@launch
                }

                var downloadUrl = json.optString("html_url", RELEASES_PAGE_URL)
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val url = asset.optString("browser_download_url", "")
                        if (url.endsWith(".apk", ignoreCase = true)) {
                            downloadUrl = url
                            break
                        }
                    }
                }

                val notes = json.optString("body", "")
                    .replace("#", "")
                    .trim()
                    .take(500)

                withContext(Dispatchers.Main) {
                    if (activity.isFinishing || activity.isDestroyed) return@withContext
                    val message = buildString {
                        append("Version $latestTag is available (installed: $currentVersion).")
                        if (notes.isNotEmpty()) {
                            append("\n\nWhat's new:\n$notes")
                        }
                    }
                    AlertDialog.Builder(activity)
                        .setTitle("Update Available")
                        .setMessage(message)
                        .setPositiveButton("Update Now") { _, _ ->
                            try {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl))
                                activity.startActivity(intent)
                            } catch (_: Exception) {
                            }
                        }
                        .setNegativeButton("Later", null)
                        .show()
                }
            } catch (_: Exception) {
                // Fail silently if offline or GitHub API is unreachable
            }
        }
    }

    private fun getInstalledVersion(activity: Activity): String? {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.packageManager.getPackageInfo(
                    activity.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                activity.packageManager.getPackageInfo(activity.packageName, 0)
            }
            info.versionName
        } catch (_: Exception) {
            null
        }
    }

    private fun isNewerVersion(latest: String, current: String): Boolean {
        val latestParts = parseVersion(latest)
        val currentParts = parseVersion(current)
        val maxLen = maxOf(latestParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    private fun parseVersion(raw: String): List<Int> {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore("-")
            .split(".")
            .map { it.toIntOrNull() ?: 0 }
    }
}
