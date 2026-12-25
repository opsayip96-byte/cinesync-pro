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
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Multi-tier zero-server media relay for Chat Voice Notes, Photos, and Video clips:
 * 1) Litterbox (24h fast direct HTTPS CDN)
 * 2) tmpfiles.org fallback (direct /dl/ HTTPS link)
 * 3) Inline Base64 over TLS MQTT fallback for Voice/Photos <= 180 KB
 */
object ChatMediaUploader {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun compressImageToCache(context: Context, uri: Uri): File? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOpts)
            }
            val maxDim = 1080
            var sample = 1
            while (boundsOpts.outWidth / sample > maxDim || boundsOpts.outHeight / sample > maxDim) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            val out = File(context.cacheDir, "chat_img_${System.currentTimeMillis()}.jpg")
            FileOutputStream(out).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 76, fos)
            }
            bmp.recycle()
            out
        } catch (_: Exception) {
            null
        }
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

    fun uploadFile(file: File, mimeType: String, allowInlineFallback: Boolean): String? {
        // Tier 1: Litterbox (24h expiring direct CDN URL)
        uploadToLitterbox(file, mimeType)?.let { return it }

        // Tier 2: tmpfiles.org fallback
        uploadToTmpFiles(file, mimeType)?.let { return it }

        // Tier 3: Inline Base64 inside MQTT packet for compact voice notes / images (<= 180 KB)
        if (allowInlineFallback && file.length() <= 180_000L) {
            return try {
                val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                "b64://$mimeType;$b64"
            } catch (_: Exception) {
                null
            }
        }
        return null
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
                .header("User-Agent", "CineSyncPro/3.0")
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
                .header("User-Agent", "CineSyncPro/3.0")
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
}
