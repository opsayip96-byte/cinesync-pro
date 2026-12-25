package com.cinesync.pro

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.Locale

/**
 * Shifts timestamps inside external .SRT and .VTT subtitle files by any millisecond offset
 * so out-of-sync external subtitles align cleanly with the movie.
 */
object SubtitleSyncHelper {

    private val srtTimeRegex = Regex("""(\d{2}):(\d{2}):(\d{2})[,.](\d{3})""")

    fun createShiftedCopy(
        context: Context,
        sourceUri: Uri,
        offsetMs: Long
    ): Uri? {
        return try {
            val rawText = context.contentResolver.openInputStream(sourceUri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() } ?: return sourceUri

            val isVtt = rawText.trimStart().startsWith("WEBVTT", ignoreCase = true)
            val shifted = if (offsetMs == 0L) {
                rawText
            } else {
                srtTimeRegex.replace(rawText) { m ->
                    val h = m.groupValues[1].toLong()
                    val min = m.groupValues[2].toLong()
                    val sec = m.groupValues[3].toLong()
                    val ms = m.groupValues[4].toLong()
                    val total = (h * 3_600_000L + min * 60_000L + sec * 1_000L + ms + offsetMs)
                        .coerceAtLeast(0L)

                    val nh = total / 3_600_000L
                    val nmin = (total % 3_600_000L) / 60_000L
                    val nsec = (total % 60_000L) / 1_000L
                    val nms = total % 1_000L
                    val sep = if (isVtt) "." else ","
                    String.format(Locale.US, "%02d:%02d:%02d%s%03d", nh, nmin, nsec, sep, nms)
                }
            }

            val ext = if (isVtt) "vtt" else "srt"
            val outFile = File(context.cacheDir, "cinesync_sub_${System.currentTimeMillis()}.$ext")
            outFile.writeText(shifted, Charsets.UTF_8)
            Uri.fromFile(outFile)
        } catch (_: Exception) {
            sourceUri
        }
    }
}
