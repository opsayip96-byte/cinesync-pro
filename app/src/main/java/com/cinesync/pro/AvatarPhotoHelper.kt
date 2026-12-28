package com.cinesync.pro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.LruCache
import android.widget.TextView
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import java.io.ByteArrayOutputStream
import kotlin.math.min

object AvatarPhotoHelper {

    private val cache = object : LruCache<String, Bitmap>(32) {}

    fun encodeUriToB64(ctx: Context, uri: Uri): String? {
        return try {
            val rawBmp: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val src = ImageDecoder.createSource(ctx.contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    val minSide = min(w, h).coerceAtLeast(1)
                    if (minSide > 320) {
                        val scale = 320f / minSide
                        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    }
                }
            } else {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                var sample = 1
                val minSide = min(opts.outWidth, opts.outHeight)
                while (minSide / (sample * 2) >= 240) sample *= 2
                val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decOpts) }
                    ?: return null
            }

            val size = min(rawBmp.width, rawBmp.height)
            val x = (rawBmp.width - size) / 2
            val y = (rawBmp.height - size) / 2
            val squared = Bitmap.createBitmap(rawBmp, x, y, size, size)
            if (squared !== rawBmp) rawBmp.recycle()

            val scaled = if (size != 160) Bitmap.createScaledBitmap(squared, 160, 160, true) else squared
            if (scaled !== squared) squared.recycle()

            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 74, out)
            scaled.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    fun decodeB64(b64: String?): Bitmap? {
        if (b64.isNullOrBlank()) return null
        val key = SocialCrypto.sha256Hex(b64).take(16)
        cache.get(key)?.let { return it }
        return try {
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp != null) cache.put(key, bmp)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    fun bindAvatarView(tv: TextView, fallbackEmoji: String, photoB64: String?, borderColor: Int) {
        val bmp = decodeB64(photoB64)
        if (bmp != null) {
            val d = tv.resources.displayMetrics.density
            val inset = (2.2f * d).toInt().coerceAtLeast(2)
            val ring = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#111116"))
                setStroke(inset, borderColor)
            }
            val rounded = RoundedBitmapDrawableFactory.create(tv.resources, bmp).apply {
                isCircular = true
                setAntiAlias(true)
            }
            val layered = LayerDrawable(arrayOf(ring, rounded)).apply {
                setLayerInset(1, inset, inset, inset, inset)
            }
            tv.background = layered
            tv.text = ""
        } else {
            tv.setBackgroundResource(R.drawable.bg_avatar_medallion)
            tv.text = fallbackEmoji
        }
    }
}
