package com.cinesync.pro

import android.content.Context
import java.util.Locale

data class UpNextItem(
    val rawUrl: String,
    val title: String,
    val sourceLabel: String
)

data class MemberPresence(
    val userId: String,
    val name: String,
    val isHost: Boolean,
    val status: String,
    val driftMs: Long,
    val lastSeenMs: Long
)

object CinemaExtrasManager {
    private const val PREF_NAME = "cinesync_resume_v1"

    fun formatTimeMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun buildResumeKey(sourceType: SourceType, rawInput: String, title: String): String {
        return when (sourceType) {
            SourceType.LOCAL -> "local:${title.trim().lowercase(Locale.US)}"
            SourceType.NONE -> ""
            else -> "${sourceType.name}:${rawInput.trim()}"
        }
    }

    fun saveResumePosition(context: Context, key: String, posMs: Long, durationMs: Long) {
        if (key.isBlank()) return
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val nearEnd = durationMs > 60_000L && (durationMs - posMs) < 30_000L
        if (posMs < 15_000L || nearEnd) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putLong(key, posMs).apply()
        }
    }

    fun getResumePosition(context: Context, key: String): Long {
        if (key.isBlank()) return 0L
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getLong(key, 0L)
    }

    fun clearResumePosition(context: Context, key: String) {
        if (key.isBlank()) return
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().remove(key).apply()
    }
}
