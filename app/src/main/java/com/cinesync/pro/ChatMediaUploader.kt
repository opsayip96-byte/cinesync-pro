package com.cinesync.pro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Unblockable Chat Media Delivery:
 * - Voice Notes & Photos: Encoded directly inline (b64://) over the already-connected
 *   TLS MQTT room channel so Indian/mobile ISPs can NEVER block downloads.
 * - Video Clips: Uploaded to verified temporary HTTPS hosts with live reachability check.
 */
object ChatMediaUploader {

    private const val UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * Compresses any gallery photo into a crisp JPEG <= 95 KB so it travels
     * instantaneously inline over MQTT with zero third-party hosting dependencies.
     */
    fun encodeImageInline(context: Context, uri: Uri): String? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var maxDim = 820
            var sample = 1
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            // Scale precisely down if still larger than maxDim
            if (bmp.width > maxDim || bmp.height > maxDim) {
                val ratio = minOf(maxDim.toFloat() / bmp.width, maxDim.toFloat() / bmp.height)
                val scaled = Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * ratio).toInt().coerceAtLeast(1),
                    (bmp.height * ratio).toInt().coerceAtLeast(1),
                    true
                )
                if (scaled != bmp) bmp.recycle()
                bmp = scaled
            }

            // Step JPEG quality down until <= 95 KB (fits easily in MQTT packet)
            val baos = ByteArrayOutputStream()
            var quality = 74
            while (quality >= 28) {
                baos.reset()
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                if (baos.size() <= 95_000) break
                quality -= 10
            }

            // Extra dimension pass for ultra-busy screenshots if still > 95 KB
            if (baos.size() > 95_000) {
                val scaled = Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * 0.65f).toInt().coerceAtLeast(1),
                    (bmp.height * 0.65f).toInt().coerceAtLeast(1),
                    true
                )
                if (scaled != bmp) bmp.recycle()
                bmp = scaled
                baos.reset()
                bmp.compress(Bitmap.CompressFormat.JPEG, 55, baos)
            }

            bmp.recycle()
            val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            "b64://image/jpeg;$b64"
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Encodes recorded voice message directly inline (up to ~180 KB raw = ~45 seconds at 32 kbps)
     * so voice playback works 100% offline-from-CDN with zero ISP blocking.
     */
    fun encodeVoiceInlineOrUpload(file: File): String? {
        if (file.length() <= 180_000L) {
            return try {
                val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                "b64://audio/mp4;$b64"
            } catch (_: Exception) {
                null
            }
        }
        return uploadVideoOrLargeFile(file, "audio/mp4")
    }

    fun copyUriToCache(context: Context, uri: Uri, ext: String, maxBytes: Long): File? {
        return try {
            val out = File(context.cacheDir, "chat_media_${System.currentTimeMillis()}.$ext")
            var total = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(out).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        total += read
                        if (total > maxBytes) {
                            output.close()
                            out.delete()
                            return null
                        }
                        output.write(buf, 0, read)
                    }
                }
            } ?: return null
            out
        } catch (_: Exception) {
            null
        }
    }

    fun uploadVideoOrLargeFile(file: File, mimeType: String): String? {
        val candidates = listOf(
            { uploadToTmpFiles(file, mimeType) },
            { uploadTo0x0(file, mimeType) },
            { uploadToLitterbox(file, mimeType) }
        )
        for (uploader in candidates) {
            val url = uploader() ?: continue
            if (isUrlDownloadable(url)) return url
        }
        return null
    }

    private fun isUrlDownloadable(url: String): Boolean {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Range", "bytes=0-31")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val ct = resp.header("Content-Type")?.lowercase() ?: ""
                resp.isSuccessful && !ct.contains("text/html")
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun uploadToTmpFiles(file: File, mimeType: String): String? {
        return try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    file.name,
                    file.asRequestBody(mimeType.toMediaTypeOrNull())
                )
                .build()

            val req = Request.Builder()
                .url("https://tmpfiles.org/api/v1/upload")
                .header("User-Agent", UA)
                .post(body)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string() ?: return null
                val pageUrl = JSONObject(raw).optJSONObject("data")?.optString("url") ?: return null
                if (pageUrl.contains("tmpfiles.org/")) {
                    pageUrl.replace("http://", "https://")
                        .replace("tmpfiles.org/", "tmpfiles.org/dl/")
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun uploadTo0x0(file: File, mimeType: String): String? {
        return try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    file.name,
                    file.asRequestBody(mimeType.toMediaTypeOrNull())
                )
                .build()

            val req = Request.Builder()
                .url("https://0x0.st")
                .header("User-Agent", "CineSyncPro/3.1")
                .post(body)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val url = resp.body?.string()?.trim() ?: return null
                if (url.startsWith("https://")) url else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun uploadToLitterbox(file: File, mimeType: String): String? {
        return try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("reqtype", "fileupload")
                .addFormDataPart("time", "24h")
                .addFormDataPart(
                    "fileToUpload",
                    file.name,
                    file.asRequestBody(mimeType.toMediaTypeOrNull())
                )
                .build()

            val req = Request.Builder()
                .url("https://litterbox.catbox.moe/resources/internals/api.php")
                .header("User-Agent", UA)
                .post(body)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val url = resp.body?.string()?.trim() ?: return null
                if (url.startsWith("https://")) url else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
