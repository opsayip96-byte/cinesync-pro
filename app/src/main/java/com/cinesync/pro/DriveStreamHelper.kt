package com.cinesync.pro

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

object DriveStreamHelper {

    private const val CHROME_UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    @Volatile
    var lastErrorHint: String? = null

    private data class CachedUrl(val url: String, val savedAtMs: Long)
    private val resolvedCache = ConcurrentHashMap<String, CachedUrl>()
    private const val CACHE_TTL_MS = 20 * 60 * 1000L

    val cookieJar: CookieJar = object : CookieJar {
        private val store = ArrayList<Cookie>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val now = System.currentTimeMillis()
            synchronized(store) {
                for (c in cookies) {
                    store.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                    if (c.expiresAt > now) {
                        store.add(c)
                    }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            synchronized(store) {
                store.removeAll { it.expiresAt <= now }
                return store.filter { it.matches(url) }
            }
        }
    }

    val interceptor: Interceptor = Interceptor { chain ->
        val origReq = chain.request()
        val origHost = origReq.url.host.lowercase()
        val isDrive = origHost.contains("drive.google.com") ||
            origHost.contains("drive.usercontent.google.com") ||
            origHost.contains("docs.google.com")
        val isDriveApi = origHost.contains("googleapis.com") &&
            origReq.url.encodedPath.contains("/drive/")

        val fileId = if (isDrive) origReq.url.queryParameter("id") else null
        var targetUrl = origReq.url

        if (fileId != null && origReq.url.queryParameter("uuid") == null) {
            val cached = resolvedCache[fileId]
            if (cached != null && System.currentTimeMillis() - cached.savedAtMs < CACHE_TTL_MS) {
                cached.url.toHttpUrlOrNull()?.let { targetUrl = it }
            }
        }

        if (isDrive || isDriveApi) {
            lastErrorHint = null
        }

        val reqBuilder = origReq.newBuilder()
            .url(targetUrl)
            .header("User-Agent", CHROME_UA)
        if (origReq.header("Accept") == null) {
            reqBuilder.header("Accept", "*/*")
        }

        val firstReq = reqBuilder.build()
        val response = chain.proceed(firstReq)

        if (isDriveApi && !response.isSuccessful) {
            val snippet = try {
                response.peekBody(4096).string().lowercase()
            } catch (_: Exception) {
                ""
            }
            lastErrorHint = when {
                snippet.contains("api key not valid") || snippet.contains("keyinvalid") ->
                    "Invalid Google Drive API key in Settings. Clear it or paste a valid key."
                snippet.contains("quota") ->
                    "Google Drive API quota reached for this movie. Make a copy in Drive and share the copy."
                snippet.contains("notfound") || response.code == 404 ->
                    "Google Drive file not found or Restricted. Set sharing to 'Anyone with the link'."
                else ->
                    "Google Drive API error (HTTP ${response.code}). Check sharing or clear the API key in Settings."
            }
            return@Interceptor response
        }

        if (!isDrive) {
            return@Interceptor response
        }

        val finalHost = response.request.url.host.lowercase()
        val contentType = response.header("Content-Type")?.lowercase() ?: ""

        if (finalHost.contains("accounts.google.com")) {
            response.close()
            if (fileId != null) resolvedCache.remove(fileId)
            val msg = "This Google Drive movie is Restricted. Open Drive -> Manage access -> change to 'Anyone with the link'."
            lastErrorHint = msg
            throw IOException(msg)
        }

        if (!contentType.contains("text/html")) {
            lastErrorHint = null
            return@Interceptor response
        }

        val html = try {
            response.body?.string() ?: ""
        } catch (_: Exception) {
            ""
        }
        response.close()

        val confirmedUrl = extractConfirmedUrl(html, response.request.url)
        if (confirmedUrl != null && confirmedUrl != firstReq.url.toString()) {
            val parsed = confirmedUrl.toHttpUrlOrNull()
            if (parsed != null) {
                if (fileId != null) {
                    resolvedCache[fileId] = CachedUrl(confirmedUrl, System.currentTimeMillis())
                }
                val retryReq = firstReq.newBuilder().url(parsed).build()
                val retryResp = chain.proceed(retryReq)
                val retryCt = retryResp.header("Content-Type")?.lowercase() ?: ""
                if (!retryCt.contains("text/html") &&
                    !retryResp.request.url.host.lowercase().contains("accounts.google.com")
                ) {
                    lastErrorHint = null
                    return@Interceptor retryResp
                }
                val retryHtml = try {
                    retryResp.body?.string() ?: ""
                } catch (_: Exception) {
                    ""
                }
                retryResp.close()
                if (fileId != null) resolvedCache.remove(fileId)
                val msg = diagnoseDriveHtml(retryHtml, retryResp.request.url.host)
                lastErrorHint = msg
                throw IOException(msg)
            }
        }

        if (fileId != null) resolvedCache.remove(fileId)
        val msg = diagnoseDriveHtml(html, finalHost)
        lastErrorHint = msg
        throw IOException(msg)
    }

    private fun extractConfirmedUrl(html: String, baseUrl: HttpUrl): String? {
        val formMatcher = Pattern.compile(
            """<form[^>]*action=["']([^"']+)["'][^>]*>([\s\S]*?)</form>""",
            Pattern.CASE_INSENSITIVE
        ).matcher(html)

        while (formMatcher.find()) {
            val rawAction = (formMatcher.group(1) ?: continue).replace("&amp;", "&")
            val formBody = formMatcher.group(2) ?: ""
            if (!rawAction.contains("download", ignoreCase = true) && !rawAction.contains("uc", ignoreCase = true)) {
                continue
            }
            val actionUrl = baseUrl.resolve(rawAction) ?: rawAction.toHttpUrlOrNull() ?: continue
            val builder = actionUrl.newBuilder()

            val inputMatcher = Pattern.compile("""<input[^>]+>""", Pattern.CASE_INSENSITIVE).matcher(formBody)
            var hasParam = false
            while (inputMatcher.find()) {
                val tag = inputMatcher.group(0) ?: continue
                if (!tag.contains("hidden", ignoreCase = true)) continue
                val name = extractAttr(tag, "name") ?: continue
                val value = extractAttr(tag, "value") ?: ""
                builder.setQueryParameter(name, value)
                hasParam = true
            }
            if (hasParam) {
                return builder.build().toString()
            }
        }

        val linkMatcher = Pattern.compile(
            """href=["']([^"']*(?:export=download|confirm=)[^"']*)["']""",
            Pattern.CASE_INSENSITIVE
        ).matcher(html)
        if (linkMatcher.find()) {
            val rawHref = (linkMatcher.group(1) ?: return null).replace("&amp;", "&")
            return (baseUrl.resolve(rawHref) ?: rawHref.toHttpUrlOrNull())?.toString()
        }

        return null
    }

    private fun extractAttr(tag: String, attr: String): String? {
        val m = Pattern.compile(
            """\b$attr\s*=\s*["']([^"']*)["']""",
            Pattern.CASE_INSENSITIVE
        ).matcher(tag)
        return if (m.find()) m.group(1)?.replace("&amp;", "&") else null
    }

    private fun diagnoseDriveHtml(html: String, host: String): String {
        val lower = html.lowercase()
        return when {
            host.lowercase().contains("accounts.google.com") ||
                lower.contains("servicelogin") ||
                lower.contains("request access") ||
                lower.contains("you need access") ->
                "This Google Drive movie is Restricted. Open Drive -> Manage access -> change to 'Anyone with the link'."
            lower.contains("too many users") ||
                lower.contains("quota") ||
                lower.contains("download quota exceeded") ->
                "Google Drive 24-hour quota exceeded for this movie. Open Drive -> Make a copy -> share the copy, or add a Drive API key in Settings."
            lower.contains("unusual traffic") || lower.contains("captcha") ->
                "Google temporarily rate-limited your network IP. Toggle Airplane Mode ON/OFF for 10s or add a Drive API key."
            else ->
                "Google Drive returned a webpage instead of video. Make sure the link is a public video ('Anyone with the link')."
        }
    }
}
