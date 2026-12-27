package de.ccc.streamtv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object CccApi {
    private const val ENDPOINT = "https://streaming.media.ccc.de/streams/v2.json"

    suspend fun fetchMainHalls(): ConferenceStreams = withContext(Dispatchers.IO) {
        val raw = httpGet(ENDPOINT)
        parseMainHalls(raw)
    }

    private fun httpGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 10_000
            instanceFollowRedirects = true
            useCaches = false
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

    internal fun parseMainHalls(jsonText: String): ConferenceStreams {
        val conferences = JSONArray(jsonText)
        if (conferences.length() == 0) {
            throw IllegalStateException("No active conference found")
        }

        var selectedConf: JSONObject = conferences.getJSONObject(0)
        for (i in 0 until conferences.length()) {
            val candidate = conferences.getJSONObject(i)
            if (candidate.optBoolean("isCurrentlyStreaming", false)) {
                selectedConf = candidate
                break
            }
        }

        val confTitle = selectedConf.optString("conference", "CCC Live")
        val confSlug = selectedConf.optString("slug", "")
        val scheduleUrl = selectedConf.optString("schedule", "")
        val groups = selectedConf.optJSONArray("groups") ?: JSONArray()

        var mainGroup: JSONObject? = null
        for (i in 0 until groups.length()) {
            val g = groups.getJSONObject(i)
            val name = g.optString("group", "")
            if (name.equals("Main Halls", ignoreCase = true) || name.contains("Main", ignoreCase = true)) {
                mainGroup = g
                break
            }
        }
        if (mainGroup == null && groups.length() > 0) {
            mainGroup = groups.getJSONObject(0)
        }

        val roomsArray = mainGroup?.optJSONArray("rooms") ?: JSONArray()
        val rooms = mutableListOf<RoomStream>()
        for (i in 0 until roomsArray.length()) {
            val r = roomsArray.getJSONObject(i)
            val slug = r.optString("slug", "room-$i")
            val scheduleName = r.optString("schedulename", slug).ifBlank { slug }
            val display = r.optString("display", slug).ifBlank { slug }
            val streamKey = r.optString("stream", "")
            val poster = r.optString("poster", "").ifBlank { r.optString("thumb", "") }
            val hlsUrl = extractHlsUrl(r, streamKey) ?: continue
            val talksObj = r.optJSONObject("talks")
            val currentTalk = parseTalk(talksObj?.optJSONObject("current"))
            val nextTalk = parseTalk(talksObj?.optJSONObject("next"))
            rooms.add(
                RoomStream(
                    slug = slug,
                    scheduleName = scheduleName,
                    display = display,
                    streamKey = streamKey,
                    hlsUrl = hlsUrl,
                    posterUrl = poster,
                    currentTalk = currentTalk,
                    nextTalk = nextTalk,
                )
            )
        }

        return ConferenceStreams(
            conferenceTitle = confTitle,
            conferenceSlug = confSlug,
            scheduleUrl = scheduleUrl,
            rooms = rooms,
        )
    }

    private fun extractHlsUrl(roomObj: JSONObject, streamKey: String): String? {
        val streams = roomObj.optJSONArray("streams") ?: JSONArray()
        var fallbackVideoHls: String? = null
        for (i in 0 until streams.length()) {
            val s = streams.getJSONObject(i)
            val type = s.optString("type", "")
            if (type != "video") continue
            val urls = s.optJSONObject("urls") ?: continue
            val hls = urls.optJSONObject("hls") ?: continue
            val url = hls.optString("url", "")
            if (url.isBlank()) continue
            val slug = s.optString("slug", "")
            val isTranslated = s.optBoolean("isTranslated", false)
            if (slug == "hd-native" || (!isTranslated && slug.contains("hd"))) {
                return url
            }
            if (fallbackVideoHls == null) {
                fallbackVideoHls = url
            }
        }
        if (fallbackVideoHls != null) return fallbackVideoHls
        return if (streamKey.isNotBlank()) "https://cdn.c3voc.de/hls/$streamKey/native_hd.m3u8" else null
    }

    private fun parseTalk(obj: JSONObject?): TalkInfo? {
        if (obj == null) return null
        val title = obj.optString("title", "").trim()
        if (title.isBlank()) return null
        return TalkInfo(
            title = title,
            speaker = obj.optString("speaker", "").trim(),
            tstart = obj.optString("tstart", "").trim(),
            tend = obj.optString("tend", "").trim(),
            startEpochSec = obj.optLong("start", 0L),
            endEpochSec = obj.optLong("end", 0L),
            track = obj.optString("track", "").trim(),
            isPause = obj.optString("special", "").equals("pause", ignoreCase = true),
        )
    }
}
