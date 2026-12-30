package com.cinesync.pro

import android.content.Context
import java.util.Locale

data class LastScreening(
    val title: String,
    val sourceUrl: String,
    val isLocalFile: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val roomCode: String,
    val roomPassword: String,
    val savedAtMs: Long
) {
    fun progressPercent(): Int {
        if (durationMs <= 0L) return 0
        return ((positionMs * 100L) / durationMs).toInt().coerceIn(0, 100)
    }
}

object ScreeningVault {
    private const val PREFS = "cinesync_screening_vault"

    fun save(
        ctx: Context,
        title: String,
        sourceUrl: String,
        isLocalFile: Boolean,
        positionMs: Long,
        durationMs: Long,
        roomCode: String,
        roomPassword: String
    ) {
        val cleanTitle = title.trim()
        val cleanUrl = sourceUrl.trim()
        if (cleanTitle.isEmpty() && cleanUrl.isEmpty()) return

        // Auto-clear if user finished the final 15 seconds of the video
        if (durationMs > 30_000L && positionMs >= durationMs - 15_000L) {
            clear(ctx)
            return
        }
        // Ignore accidental taps under 5 seconds
        if (positionMs < 5_000L) return

        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("title", cleanTitle.ifEmpty { "Last Screening" })
            .putString("url", cleanUrl)
            .putBoolean("local", isLocalFile)
            .putLong("pos", positionMs)
            .putLong("dur", durationMs.coerceAtLeast(0L))
            .putString("code", roomCode.trim().uppercase())
            .putString("pass", roomPassword)
            .putLong("ts", System.currentTimeMillis())
            .apply()
    }

    fun load(ctx: Context): LastScreening? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pos = p.getLong("pos", 0L)
        val title = p.getString("title", "").orEmpty()
        val url = p.getString("url", "").orEmpty()
        if (pos < 5_000L || (title.isBlank() && url.isBlank())) return null
        return LastScreening(
            title = title.ifBlank { "Last Screening" },
            sourceUrl = url,
            isLocalFile = p.getBoolean("local", false),
            positionMs = pos,
            durationMs = p.getLong("dur", 0L),
            roomCode = p.getString("code", "").orEmpty(),
            roomPassword = p.getString("pass", "").orEmpty(),
            savedAtMs = p.getLong("ts", 0L)
        )
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }
}
