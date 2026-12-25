@file:OptIn(UnstableApi::class)

package com.cinesync.pro

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale

data class TrackOption(
    val title: String,
    val meta: String,
    val group: Tracks.Group?,
    val trackIndex: Int,
    val isSelected: Boolean,
    val isDisableOption: Boolean = false
)

object TrackManager {

    fun countTracks(player: ExoPlayer?, trackType: Int): Int {
        val tracks = player?.currentTracks ?: return 0
        var count = 0
        for (group in tracks.groups) {
            if (group.type == trackType) {
                for (i in 0 until group.length) {
                    if (group.isTrackSupported(i)) count++
                }
            }
        }
        return count
    }

    fun showAudioTrackSheet(context: Context, player: ExoPlayer) {
        val options = extractTracks(player, C.TRACK_TYPE_AUDIO, includeDisable = false)
        showSheet(
            context = context,
            title = "Audio Tracks (${options.size})",
            subtitle = if (options.isEmpty())
                "No selectable audio tracks found yet. Wait for video to start."
            else
                "Personal choice — switch audio language freely on your own device",
            options = options,
            showExternalSubButton = false,
            onExternalSubClick = null
        ) { selected ->
            val group = selected.group ?: return@showSheet
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setOverrideForType(
                    TrackSelectionOverride(group.mediaTrackGroup, selected.trackIndex)
                )
                .build()
            Toast.makeText(context, "Audio: ${selected.title}", Toast.LENGTH_SHORT).show()
        }
    }

    fun showSubtitleTrackSheet(
        context: Context,
        player: ExoPlayer,
        onLoadExternalSubtitle: () -> Unit
    ) {
        val options = extractTracks(player, C.TRACK_TYPE_TEXT, includeDisable = true)
        showSheet(
            context = context,
            title = "Subtitles",
            subtitle = "Personal choice — pick embedded subtitles or load your own .SRT / .VTT / .ASS",
            options = options,
            showExternalSubButton = true,
            onExternalSubClick = onLoadExternalSubtitle
        ) { selected ->
            if (selected.isDisableOption) {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                Toast.makeText(context, "Subtitles: Off", Toast.LENGTH_SHORT).show()
            } else {
                val group = selected.group ?: return@showSheet
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(
                        TrackSelectionOverride(group.mediaTrackGroup, selected.trackIndex)
                    )
                    .build()
                Toast.makeText(context, "Subtitles: ${selected.title}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun extractTracks(
        player: ExoPlayer,
        trackType: Int,
        includeDisable: Boolean
    ): List<TrackOption> {
        val list = mutableListOf<TrackOption>()
        val tracks = player.currentTracks
        var anySelected = false
        var trackCounter = 1

        for (group in tracks.groups) {
            if (group.type != trackType) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val selected = group.isTrackSelected(i)
                if (selected) anySelected = true

                val title = buildTrackTitle(format, trackType, trackCounter++)
                val meta = buildTrackMeta(format, trackType)
                list.add(
                    TrackOption(
                        title = title,
                        meta = meta,
                        group = group,
                        trackIndex = i,
                        isSelected = selected
                    )
                )
            }
        }

        if (includeDisable) {
            val disabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) || !anySelected
            list.add(
                0,
                TrackOption(
                    title = "Off (No Subtitles)",
                    meta = "Hide all captions on your device",
                    group = null,
                    trackIndex = -1,
                    isSelected = disabled,
                    isDisableOption = true
                )
            )
        }
        return list
    }

    private fun buildTrackTitle(format: Format, trackType: Int, index: Int): String {
        val langName = format.language
            ?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
            ?.let { code ->
                if (code == "ext") "External Subtitle"
                else Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
                    .replaceFirstChar { it.uppercase() }
                    .ifBlank { code.uppercase() }
            }

        val label = format.label?.takeIf { it.isNotBlank() }
        return when {
            langName != null && label != null && !label.equals(langName, ignoreCase = true) ->
                "$langName ($label)"
            label != null -> label
            langName != null -> langName
            trackType == C.TRACK_TYPE_AUDIO -> "Audio Track #$index"
            else -> "Subtitle Track #$index"
        }
    }

    private fun buildTrackMeta(format: Format, trackType: Int): String {
        val parts = mutableListOf<String>()
        val mime = format.sampleMimeType ?: ""
        val codec = when {
            mime.contains("eac3") -> "Dolby Digital Plus (EAC3)"
            mime.contains("ac3") -> "Dolby Digital (AC3)"
            mime.contains("truehd") -> "Dolby TrueHD"
            mime.contains("dts") -> "DTS"
            mime.contains("opus") -> "Opus"
            mime.contains("flac") -> "FLAC"
            mime.contains("mp4a") || mime.contains("aac") -> "AAC"
            mime.contains("mpeg") -> "MP3"
            mime.contains("subrip") -> "SRT"
            mime.contains("vtt") -> "WebVTT"
            mime.contains("ssa") || mime.contains("ass") -> "ASS / SSA"
            mime.contains("pgs") -> "PGS (Blu-ray)"
            mime.contains("tx3g") -> "MP4 Timed Text"
            mime.isNotBlank() -> mime.substringAfter("/").uppercase()
            else -> ""
        }
        if (codec.isNotEmpty()) parts.add(codec)

        if (trackType == C.TRACK_TYPE_AUDIO) {
            when (format.channelCount) {
                1 -> parts.add("Mono")
                2 -> parts.add("Stereo")
                6 -> parts.add("5.1 Surround")
                8 -> parts.add("7.1 Surround")
                in 3..16 -> parts.add("${format.channelCount}ch")
            }
            if (format.bitrate > 0) {
                parts.add("${format.bitrate / 1000} kbps")
            }
        }
        return parts.joinToString(" • ").ifEmpty { "Embedded Stream" }
    }

    private fun showSheet(
        context: Context,
        title: String,
        subtitle: String,
        options: List<TrackOption>,
        showExternalSubButton: Boolean,
        onExternalSubClick: (() -> Unit)?,
        onOptionSelected: (TrackOption) -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.sheet_track_picker, null)
        view.findViewById<TextView>(R.id.tvSheetTitle).text = title
        view.findViewById<TextView>(R.id.tvSheetSubtitle).text = subtitle

        val container = view.findViewById<LinearLayout>(R.id.trackListContainer)
        val inflater = LayoutInflater.from(context)

        for (opt in options) {
            val row = inflater.inflate(R.layout.item_track_option, container, false)
            row.findViewById<TextView>(R.id.tvTrackTitle).text = opt.title
            row.findViewById<TextView>(R.id.tvTrackMeta).text = opt.meta
            row.findViewById<TextView>(R.id.tvTrackCheck).visibility =
                if (opt.isSelected) View.VISIBLE else View.GONE

            row.setOnClickListener {
                onOptionSelected(opt)
                dialog.dismiss()
            }
            container.addView(row)
        }

        val btnExt = view.findViewById<TextView>(R.id.btnLoadExternalSub)
        if (showExternalSubButton && onExternalSubClick != null) {
            btnExt.visibility = View.VISIBLE
            btnExt.setOnClickListener {
                dialog.dismiss()
                onExternalSubClick()
            }
        }

        dialog.setContentView(view)
        dialog.show()
    }
}
