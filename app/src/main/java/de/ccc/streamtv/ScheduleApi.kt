package de.ccc.streamtv

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

object ScheduleRepository {
    private const val CACHE_TTL_MS = 15 * 60 * 1000L

    @Volatile
    private var cachedUrl: String? = null

    @Volatile
    private var cachedAtMs: Long = 0L

    @Volatile
    private var cachedDays: List<ScheduleDay>? = null

    suspend fun getDays(scheduleUrl: String): List<ScheduleDay> = withContext(Dispatchers.IO) {
        if (scheduleUrl.isBlank()) {
            throw IllegalStateException("No schedule URL available")
        }
        val now = System.currentTimeMillis()
        val existing = cachedDays
        if (existing != null && cachedUrl == scheduleUrl && (now - cachedAtMs) < CACHE_TTL_MS) {
            return@withContext existing
        }

        val conn = (URL(scheduleUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/xml, text/xml")
            setRequestProperty("User-Agent", "CCCLiveTV/1.0 (AndroidTV)")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            val days = conn.inputStream.use { parseScheduleXml(it) }
            cachedUrl = scheduleUrl
            cachedDays = days
            cachedAtMs = System.currentTimeMillis()
            days
        } finally {
            conn.disconnect()
        }
    }

    fun selectActiveDay(days: List<ScheduleDay>, nowEpochSec: Long = System.currentTimeMillis() / 1000L): ScheduleDay? {
        if (days.isEmpty()) return null
        days.firstOrNull { nowEpochSec in it.startEpochSec..it.endEpochSec }?.let { return it }
        return if (nowEpochSec < days.first().startEpochSec) days.first() else days.last()
    }

    fun eventsForRoom(day: ScheduleDay, room: RoomStream): List<ScheduleEvent> {
        val candidates = listOf(room.scheduleName, room.slug, room.display)
        for (name in candidates) {
            if (name.isBlank()) continue
            day.eventsByRoom[name]?.let { return it }
            val match = day.eventsByRoom.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
            if (match != null) return match.value
        }
        return emptyList()
    }

    private fun parseScheduleXml(input: InputStream): List<ScheduleDay> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, "UTF-8")

        val days = mutableListOf<ScheduleDay>()
        var currentDayIndex = 0
        var currentDayDate = ""
        var currentDayStart = 0L
        var currentDayEnd = 0L
        var currentDayRooms = linkedMapOf<String, MutableList<ScheduleEvent>>()

        var currentRoomName: String? = null
        var inEvent = false
        var evDateStr = ""
        var evStart = ""
        var evDuration = ""
        var evTitle = ""
        var evTrack = ""
        var evLang = ""
        var evAbstract = ""
        var evPersons = mutableListOf<String>()
        var currentTag: String? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name
                    currentTag = tag
                    when (tag) {
                        "day" -> {
                            currentDayIndex = parser.getAttributeValue(null, "index")?.toIntOrNull() ?: (days.size + 1)
                            currentDayDate = parser.getAttributeValue(null, "date") ?: ""
                            currentDayStart = parseIsoEpochSec(parser.getAttributeValue(null, "start"))
                            currentDayEnd = parseIsoEpochSec(parser.getAttributeValue(null, "end"))
                            currentDayRooms = linkedMapOf()
                        }
                        "room" -> {
                            if (!inEvent) {
                                currentRoomName = parser.getAttributeValue(null, "name") ?: ""
                                currentDayRooms.getOrPut(currentRoomName!!) { mutableListOf() }
                            }
                        }
                        "event" -> {
                            inEvent = true
                            evDateStr = ""
                            evStart = ""
                            evDuration = ""
                            evTitle = ""
                            evTrack = ""
                            evLang = ""
                            evAbstract = ""
                            evPersons = mutableListOf()
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inEvent) {
                        val text = parser.text ?: ""
                        when (currentTag) {
                            "date" -> evDateStr += text
                            "start" -> evStart += text
                            "duration" -> evDuration += text
                            "title" -> evTitle += text
                            "track" -> evTrack += text
                            "language" -> evLang += text
                            "abstract" -> evAbstract += text
                            "person" -> {
                                val trimmed = text.trim()
                                if (trimmed.isNotEmpty()) evPersons.add(trimmed)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name
                    if (tag == "event" && inEvent) {
                        val startSec = parseIsoEpochSec(evDateStr.trim())
                        val durMin = parseDurationMinutes(evDuration.trim())
                        val endSec = if (startSec > 0L) startSec + durMin * 60L else 0L
                        val roomKey = currentRoomName
                        if (!roomKey.isNullOrBlank() && evTitle.isNotBlank()) {
                            currentDayRooms.getOrPut(roomKey) { mutableListOf() }.add(
                                ScheduleEvent(
                                    startTime = evStart.trim(),
                                    durationMinutes = durMin,
                                    startEpochSec = startSec,
                                    endEpochSec = endSec,
                                    title = evTitle.trim(),
                                    speakers = evPersons.joinToString(", "),
                                    track = evTrack.trim(),
                                    language = evLang.trim().uppercase(Locale.US),
                                    abstractText = evAbstract.trim().replace(Regex("\\s+"), " "),
                                )
                            )
                        }
                        inEvent = false
                    } else if (tag == "room" && !inEvent) {
                        currentRoomName = null
                    } else if (tag == "day") {
                        val sortedRooms = currentDayRooms.mapValues { (_, list) ->
                            list.sortedBy { it.startEpochSec }
                        }
                        days.add(
                            ScheduleDay(
                                index = currentDayIndex,
                                date = currentDayDate,
                                startEpochSec = currentDayStart,
                                endEpochSec = currentDayEnd,
                                eventsByRoom = sortedRooms,
                            )
                        )
                    }
                    currentTag = null
                }
            }
            eventType = parser.next()
        }
        return days
    }

    private fun parseDurationMinutes(duration: String): Int {
        val parts = duration.split(":")
        if (parts.size < 2) return 0
        val h = parts[0].toIntOrNull() ?: 0
        val m = parts[1].toIntOrNull() ?: 0
        return h * 60 + m
    }

    private fun parseIsoEpochSec(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        val normalized = when {
            iso.endsWith("Z") -> iso.dropLast(1) + "+0000"
            iso.length >= 6 && (iso[iso.length - 6] == '+' || iso[iso.length - 6] == '-') && iso[iso.length - 3] == ':' ->
                iso.substring(0, iso.length - 3) + iso.substring(iso.length - 2)
            else -> iso
        }
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
            (sdf.parse(normalized)?.time ?: 0L) / 1000L
        } catch (_: Exception) {
            0L
        }
    }
}
