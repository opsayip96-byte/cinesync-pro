package com.cinesync.pro

import android.graphics.Color

data class AvengerHero(
    val keyEmoji: String,
    val heroName: String,
    val codename: String,
    val realm: String,
    val quote: String,
    val primaryHex: String,
    val secondaryHex: String
) {
    val primaryColor: Int get() = Color.parseColor(primaryHex)
    val secondaryColor: Int get() = Color.parseColor(secondaryHex)
}

object AvengersTheme {
    val HEROES = listOf(
        AvengerHero("🦾", "Iron Man", "TONY STARK • MARK LXXXV", "EARTH-616", "\"I am Iron Man.\"", "#EF4444", "#F59E0B"),
        AvengerHero("⚡", "Thor", "ODINSON • GOD OF THUNDER", "NEW ASGARD", "\"Bring me Thanos!\"", "#F59E0B", "#E4E4E7"),
        AvengerHero("👑", "Joshua", "JOSHUA • FOUNDER EDITION", "PRIME TIMELINE", "\"Built different. Rule the timeline.\"", "#10B981", "#FBBF24"),
        AvengerHero("🎭", "Doctor Doom", "VICTOR VON DOOM • DOOMSDAY", "EARTH-828", "\"Doom stands supreme.\"", "#059669", "#D4D4D8"),
        AvengerHero("🛡️", "Captain America", "STEVE ROGERS • FIRST AVENGER", "EARTH-616", "\"Avengers... assemble.\"", "#DC2626", "#E4E4E7"),
        AvengerHero("🕸️", "Spider-Man", "PETER PARKER • IRON SPIDER", "EARTH-616", "\"With great power comes great responsibility.\"", "#E11D48", "#FBBF24"),
        AvengerHero("🌀", "Doctor Strange", "SORCERER SUPREME", "SANCTUM", "\"We're in the endgame now.\"", "#F97316", "#FDE047"),
        AvengerHero("🐾", "Black Panther", "KING OF WAKANDA • VIBRANIUM", "EARTH-616", "\"Wakanda Forever.\"", "#A855F7", "#E9D5FF")
    )

    val AVATAR_KEYS: List<String> = HEROES.map { it.keyEmoji }

    fun forAvatar(avatarEmoji: String?): AvengerHero =
        HEROES.firstOrNull { it.keyEmoji == avatarEmoji } ?: HEROES.first()
}
