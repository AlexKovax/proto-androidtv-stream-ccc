package de.ccc.streamtv

import java.util.Locale

data class ReplayEvent(
    val guid: String,
    val title: String,
    val subtitle: String,
    val slug: String,
    val description: String,
    val originalLanguage: String,
    val availableLanguages: List<String>,
    val persons: String,
    val viewCount: Int,
    val promoted: Boolean,
    val dateIso: String,
    val dateEpochSec: Long,
    val releaseEpochSec: Long,
    val lengthSec: Int,
    val thumbUrl: String,
    val posterUrl: String,
    val eventApiUrl: String,
    val dayTag: String,
    val roomTag: String,
    val trackTag: String,
) {
    val durationFormatted: String
        get() {
            if (lengthSec <= 0) return ""
            val h = lengthSec / 3600
            val m = (lengthSec % 3600) / 60
            return if (h > 0) "${h}h${m.toString().padStart(2, '0')}" else "${m.coerceAtLeast(1)}m"
        }

    val previewImageUrl: String
        get() = thumbUrl.ifBlank { posterUrl }

    fun hasLanguage(langCode: String): Boolean {
        val target = normalizeLangCode(langCode)
        if (normalizeLangCode(originalLanguage) == target) return true
        return availableLanguages.any { normalizeLangCode(it) == target }
    }
}

data class ReplayCatalog(
    val acronym: String,
    val title: String,
    val events: List<ReplayEvent>,
)

data class ReplayRecording(
    val url: String,
    val mimeType: String,
    val language: String,
    val highQuality: Boolean,
    val width: Int,
    val height: Int,
    val folder: String,
    val sizeMb: Int,
    val lengthSec: Int,
) {
    val isVideo: Boolean
        get() = mimeType.startsWith("video/", ignoreCase = true)

    val isMp4: Boolean
        get() = mimeType.startsWith("video/mp4", ignoreCase = true)

    val isSlides: Boolean
        get() = folder.contains("slides", ignoreCase = true)

    val languageList: List<String>
        get() = language
            .split("-", ",")
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotBlank() }

    val resolutionLabel: String
        get() = when {
            height >= 1000 -> "1080p"
            height >= 700 -> "720p"
            height > 0 -> "${height}p"
            highQuality -> "HD"
            else -> "SD"
        }
}

data class ReplayMediaBundle(
    val hdRecording: ReplayRecording?,
    val sdRecording: ReplayRecording?,
    val singleLangHd: Map<String, ReplayRecording>,
    val singleLangSd: Map<String, ReplayRecording>,
) {
    val hasPlayableVideo: Boolean
        get() = hdRecording != null || sdRecording != null || singleLangHd.isNotEmpty() || singleLangSd.isNotEmpty()
}

fun normalizeLangCode(code: String?): String {
    if (code.isNullOrBlank()) return ""
    return when (code.trim().lowercase(Locale.US).substringBefore("-").substringBefore("_")) {
        "en", "eng" -> "eng"
        "de", "deu", "ger" -> "deu"
        "fr", "fra", "fre" -> "fra"
        "es", "spa" -> "spa"
        "pl", "pol" -> "pol"
        "pt", "por" -> "por"
        "it", "ita" -> "ita"
        "ja", "jpn" -> "jpn"
        "uk", "ukr" -> "ukr"
        "sr", "srb", "srp" -> "srb"
        "lv", "lav" -> "lav"
        "ru", "rus" -> "rus"
        "nl", "nld", "dut" -> "nld"
        else -> code.trim().lowercase(Locale.US)
    }
}

fun shortLangBadge(code: String?): String {
    return when (normalizeLangCode(code)) {
        "eng" -> "EN"
        "deu" -> "DE"
        "fra" -> "FR"
        "spa" -> "ES"
        "pol" -> "PL"
        "por" -> "PT"
        "ita" -> "IT"
        "jpn" -> "JA"
        "ukr" -> "UK"
        "srb" -> "SR"
        "lav" -> "LV"
        else -> code?.trim()?.uppercase(Locale.US)?.take(3).orEmpty()
    }
}

fun friendlyLangName(code: String?): String {
    return when (normalizeLangCode(code)) {
        "eng" -> "English"
        "deu" -> "Deutsch"
        "fra" -> "Français"
        "spa" -> "Español"
        "pol" -> "Polski"
        "por" -> "Português"
        "ita" -> "Italiano"
        "jpn" -> "日本語"
        "ukr" -> "Українська"
        "srb" -> "Srpski"
        "lav" -> "Latviešu"
        "rus" -> "Русский"
        "nld" -> "Nederlands"
        else -> code?.trim()?.replaceFirstChar { it.uppercase() }.orEmpty().ifBlank { "Audio" }
    }
}
