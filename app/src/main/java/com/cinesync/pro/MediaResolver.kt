package com.cinesync.pro

import java.util.regex.Pattern

object MediaResolver {

    private val ytPatterns = listOf(
        Pattern.compile("""(?:v=|/v/|/embed/|youtu\.be/|/shorts/|/live/)([a-zA-Z0-9_-]{11})""")
    )

    private val drivePatterns = listOf(
        Pattern.compile("""drive\.google\.com/file/d/([a-zA-Z0-9_-]{20,})"""),
        Pattern.compile("""drive\.google\.com/open\?id=([a-zA-Z0-9_-]{20,})"""),
        Pattern.compile("""drive\.google\.com/uc\?.*?id=([a-zA-Z0-9_-]{20,})"""),
        Pattern.compile("""drive\.usercontent\.google\.com/download\?.*?id=([a-zA-Z0-9_-]{20,})""")
    )

    fun resolve(inputRaw: String, driveApiKey: String = ""): ResolvedMedia? {
        val input = inputRaw.trim()
        if (input.isEmpty()) return null

        if (input.contains("youtube.com", ignoreCase = true) ||
            input.contains("youtu.be", ignoreCase = true)
        ) {
            for (p in ytPatterns) {
                val m = p.matcher(input)
                if (m.find()) {
                    val id = m.group(1) ?: continue
                    return ResolvedMedia(
                        sourceType = SourceType.YOUTUBE,
                        rawInput = input,
                        playableUrlOrId = id,
                        displayTitle = "YouTube • $id"
                    )
                }
            }
        }

        if (input.contains("drive.google.com", ignoreCase = true) ||
            input.contains("drive.usercontent.google.com", ignoreCase = true)
        ) {
            for (p in drivePatterns) {
                val m = p.matcher(input)
                if (m.find()) {
                    val fileId = m.group(1) ?: continue
                    val streamUrl = buildDriveStreamUrl(fileId, driveApiKey)
                    return ResolvedMedia(
                        sourceType = SourceType.DRIVE,
                        rawInput = input,
                        playableUrlOrId = streamUrl,
                        displayTitle = "Google Drive Movie"
                    )
                }
            }
        }

        if (input.startsWith("http://", ignoreCase = true) ||
            input.startsWith("https://", ignoreCase = true)
        ) {
            return ResolvedMedia(
                sourceType = SourceType.DIRECT,
                rawInput = input,
                playableUrlOrId = input,
                displayTitle = "Direct Stream"
            )
        }

        if (input.matches(Regex("""^[a-zA-Z0-9_-]{11}$"""))) {
            return ResolvedMedia(
                sourceType = SourceType.YOUTUBE,
                rawInput = input,
                playableUrlOrId = input,
                displayTitle = "YouTube • $input"
            )
        }

        if (input.matches(Regex("""^[a-zA-Z0-9_-]{25,50}$"""))) {
            val streamUrl = buildDriveStreamUrl(input, driveApiKey)
            return ResolvedMedia(
                sourceType = SourceType.DRIVE,
                rawInput = input,
                playableUrlOrId = streamUrl,
                displayTitle = "Google Drive Movie"
            )
        }

        return null
    }

    fun buildDriveStreamUrl(fileId: String, driveApiKey: String): String {
        val cleanKey = driveApiKey.trim()
        return if (cleanKey.isNotEmpty()) {
            "https://www.googleapis.com/drive/v3/files/$fileId?alt=media&key=$cleanKey"
        } else {
            "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"
        }
    }
}
