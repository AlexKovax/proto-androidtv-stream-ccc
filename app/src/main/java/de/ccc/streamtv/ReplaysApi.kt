package de.ccc.streamtv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

object ReplaysApi {
    const val DEFAULT_CONFERENCE_ACRONYM = "40c3"
    private const val BASE_URL = "https://api.media.ccc.de/public"

    private val DAY_TAG_REGEX = Regex("^Day\\s*\\d+$", RegexOption.IGNORE_CASE)
    private val YEAR_TAG_REGEX = Regex("^\\d{4}$")
    private val CODE_TAG_REGEX = Regex("^[A-Z0-9]{5,8}$")

    private val KNOWN_ROOMS = setOf(
        "access",
        "distribute",
        "fork",
        "inspect",
        "modify",
        "sendezentrum bühne",
        "c3lounge",
        "saal 1",
        "saal 2",
        "saal g",
        "saal z",
        "one",
        "zero",
        "ground",
        "fuse",
    )

    suspend fun fetchConferenceReplays(acronym: String = DEFAULT_CONFERENCE_ACRONYM): ReplayCatalog =
        withContext(Dispatchers.IO) {
            val cleanAcronym = acronym.trim().lowercase(Locale.US).ifBlank { DEFAULT_CONFERENCE_ACRONYM }
            val raw = httpGet("$BASE_URL/conferences/$cleanAcronym")
            parseConferenceCatalog(raw, cleanAcronym)
        }

    suspend fun fetchEventRecordings(eventApiUrl: String): List<ReplayRecording> =
        withContext(Dispatchers.IO) {
            val raw = httpGet(eventApiUrl)
            parseRecordings(JSONObject(raw))
        }

    private fun httpGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            useCaches = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "CCCLiveTV/1.0 (AndroidTV)")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseConferenceCatalog(jsonText: String, fallbackAcronym: String): ReplayCatalog {
        val root = JSONObject(jsonText)
        val acronym = root.optString("acronym", fallbackAcronym).ifBlank { fallbackAcronym }
        val title = root.optString("title", acronym.uppercase(Locale.US))
        val eventsArray = root.optJSONArray("events") ?: JSONArray()

        val langPrefix = "${acronym.lowercase(Locale.US)}-"
        val events = ArrayList<ReplayEvent>(eventsArray.length())

        for (i in 0 until eventsArray.length()) {
            val obj = eventsArray.getJSONObject(i)
            val guid = obj.optString("guid", "").trim()
            val evTitle = obj.optString("title", "").trim()
            if (guid.isBlank() || evTitle.isBlank()) continue

            val origLang = obj.optString("original_language", "").trim().lowercase(Locale.US)
            val personsArr = obj.optJSONArray("persons") ?: JSONArray()
            val personsList = mutableListOf<String>()
            for (p in 0 until personsArr.length()) {
                val name = personsArr.optString(p, "").trim()
                if (name.isNotEmpty()) personsList.add(name)
            }

            val tagsArr = obj.optJSONArray("tags") ?: JSONArray()
            var dayTag = ""
            var roomTag = ""
            var trackTag = ""
            val langs = linkedSetOf<String>()
            if (origLang.isNotBlank()) langs.add(normalizeLangCode(origLang))

            for (t in 0 until tagsArr.length()) {
                val tag = tagsArr.optString(t, "").trim()
                if (tag.isEmpty()) continue
                val lower = tag.lowercase(Locale.US)
                when {
                    lower == acronym.lowercase(Locale.US) -> Unit
                    YEAR_TAG_REGEX.matches(tag) -> Unit
                    lower.startsWith(langPrefix) -> {
                        val langPart = lower.removePrefix(langPrefix)
                        if (langPart.length in 2..3) {
                            langs.add(normalizeLangCode(langPart))
                        }
                    }
                    DAY_TAG_REGEX.matches(tag) -> {
                        dayTag = tag.replaceFirstChar { it.uppercase() }
                    }
                    lower in KNOWN_ROOMS -> {
                        if (roomTag.isBlank()) roomTag = tag
                    }
                    CODE_TAG_REGEX.matches(tag) -> Unit
                    else -> {
                        if (trackTag.isBlank()) trackTag = tag
                    }
                }
            }

            val dateIso = obj.optString("date", "").trim()
            val releaseIso = obj.optString("release_date", "").trim()
            val dateEpoch = parseIsoEpochSec(dateIso)
            val releaseEpoch = parseIsoEpochSec(releaseIso).takeIf { it > 0L } ?: dateEpoch

            val lengthSec = obj.optInt("length", 0).takeIf { it > 0 } ?: obj.optInt("duration", 0)
            val eventUrl = obj.optString("url", "").trim()
                .ifBlank { "$BASE_URL/events/$guid" }

            events.add(
                ReplayEvent(
                    guid = guid,
                    title = evTitle,
                    subtitle = obj.optString("subtitle", "").takeUnless { it == "null" }?.trim().orEmpty(),
                    slug = obj.optString("slug", "").trim(),
                    description = obj.optString("description", "").takeUnless { it == "null" }?.trim().orEmpty(),
                    originalLanguage = origLang,
                    availableLanguages = langs.toList(),
                    persons = personsList.joinToString(", "),
                    viewCount = obj.optInt("view_count", 0),
                    promoted = obj.optBoolean("promoted", false),
                    dateIso = dateIso,
                    dateEpochSec = dateEpoch,
                    releaseEpochSec = releaseEpoch,
                    lengthSec = lengthSec,
                    thumbUrl = obj.optString("thumb_url", "").takeUnless { it == "null" }?.trim().orEmpty(),
                    posterUrl = obj.optString("poster_url", "").takeUnless { it == "null" }?.trim().orEmpty(),
                    eventApiUrl = eventUrl,
                    dayTag = dayTag,
                    roomTag = roomTag,
                    trackTag = trackTag,
                )
            )
        }

        return ReplayCatalog(
            acronym = acronym,
            title = title,
            events = events,
        )
    }

    internal fun parseRecordings(eventObj: JSONObject): List<ReplayRecording> {
        val arr = eventObj.optJSONArray("recordings") ?: JSONArray()
        val list = mutableListOf<ReplayRecording>()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val url = r.optString("recording_url", "").trim()
            if (url.isBlank()) continue
            list.add(
                ReplayRecording(
                    url = url,
                    mimeType = r.optString("mime_type", "").trim(),
                    language = r.optString("language", "").trim(),
                    highQuality = r.optBoolean("high_quality", false),
                    width = r.optInt("width", 0),
                    height = r.optInt("height", 0),
                    folder = r.optString("folder", "").trim(),
                    sizeMb = r.optInt("size", 0),
                    lengthSec = r.optInt("length", 0),
                )
            )
        }
        return list
    }

    fun buildMediaBundle(recordings: List<ReplayRecording>): ReplayMediaBundle {
        val videoRecs = recordings.filter { it.isVideo && !it.isSlides }
            .ifEmpty { recordings.filter { it.isVideo } }

        val hdCandidates = videoRecs.filter { it.highQuality || it.height >= 720 }
        val sdCandidates = videoRecs.filter { !it.highQuality && it.height in 1..719 }

        fun pickBest(candidates: List<ReplayRecording>): ReplayRecording? {
            if (candidates.isEmpty()) return null
            return candidates.sortedWith(
                compareByDescending<ReplayRecording> { it.isMp4 }
                    .thenByDescending { it.languageList.size }
                    .thenByDescending { it.height }
                    .thenByDescending { it.width }
            ).firstOrNull()
        }

        val bestHd = pickBest(hdCandidates)
        val bestSd = pickBest(sdCandidates)

        val singleHd = linkedMapOf<String, ReplayRecording>()
        hdCandidates
            .filter { it.languageList.size == 1 }
            .sortedByDescending { it.isMp4 }
            .forEach { rec ->
                val lang = normalizeLangCode(rec.languageList.first())
                if (lang.isNotBlank() && lang !in singleHd) {
                    singleHd[lang] = rec
                }
            }

        val singleSd = linkedMapOf<String, ReplayRecording>()
        sdCandidates
            .filter { it.languageList.size == 1 }
            .sortedByDescending { it.isMp4 }
            .forEach { rec ->
                val lang = normalizeLangCode(rec.languageList.first())
                if (lang.isNotBlank() && lang !in singleSd) {
                    singleSd[lang] = rec
                }
            }

        // If neither HD nor SD matched the strict buckets, fall back to any video
        val finalHd = bestHd ?: if (bestSd == null) pickBest(videoRecs) else null

        return ReplayMediaBundle(
            hdRecording = finalHd,
            sdRecording = bestSd,
            singleLangHd = singleHd,
            singleLangSd = singleSd,
        )
    }

    private fun parseIsoEpochSec(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        // Strip fractional seconds like .000 before timezone
        val withoutMillis = iso.replace(Regex("\\.\\d+(?=[Z+-])"), "")
        val normalized = when {
            withoutMillis.endsWith("Z") -> withoutMillis.dropLast(1) + "+0000"
            withoutMillis.length >= 6 &&
                (withoutMillis[withoutMillis.length - 6] == '+' || withoutMillis[withoutMillis.length - 6] == '-') &&
                withoutMillis[withoutMillis.length - 3] == ':' ->
                withoutMillis.substring(0, withoutMillis.length - 3) + withoutMillis.substring(withoutMillis.length - 2)
            else -> withoutMillis
        }
        val formats = arrayOf("yyyy-MM-dd'T'HH:mm:ssZ", "yyyy-MM-dd")
        for (pattern in formats) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                val parsed = sdf.parse(normalized)
                if (parsed != null) return parsed.time / 1000L
            } catch (_: Exception) {
                // Try next pattern
            }
        }
        return 0L
    }
}
