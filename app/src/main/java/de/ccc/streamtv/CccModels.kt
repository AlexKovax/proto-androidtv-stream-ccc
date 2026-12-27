package de.ccc.streamtv

import kotlin.math.ceil

data class TalkInfo(
    val title: String,
    val speaker: String,
    val tstart: String,
    val tend: String,
    val startEpochSec: Long,
    val endEpochSec: Long,
    val track: String,
    val isPause: Boolean,
) {
    val timeRange: String
        get() = if (tstart.isNotBlank() && tend.isNotBlank()) "$tstart–$tend" else ""

    fun progressFraction(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Float? {
        if (startEpochSec <= 0L || endEpochSec <= startEpochSec) return null
        val elapsed = (nowEpochSec - startEpochSec).toFloat()
        val total = (endEpochSec - startEpochSec).toFloat()
        return (elapsed / total).coerceIn(0f, 1f)
    }

    fun remainingMinutes(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Int? {
        if (startEpochSec <= 0L || endEpochSec <= startEpochSec) return null
        val remSec = endEpochSec - nowEpochSec
        if (remSec <= 0L) return 0
        return ceil(remSec / 60.0).toInt()
    }
}

data class RoomStream(
    val slug: String,
    val scheduleName: String,
    val display: String,
    val streamKey: String,
    val hlsUrl: String,
    val posterUrl: String,
    val currentTalk: TalkInfo?,
    val nextTalk: TalkInfo?,
)

data class ConferenceStreams(
    val conferenceTitle: String,
    val conferenceSlug: String,
    val scheduleUrl: String,
    val rooms: List<RoomStream>,
)

data class ScheduleEvent(
    val startTime: String,
    val durationMinutes: Int,
    val startEpochSec: Long,
    val endEpochSec: Long,
    val title: String,
    val speakers: String,
    val track: String,
    val language: String,
    val abstractText: String,
)

data class ScheduleDay(
    val index: Int,
    val date: String,
    val startEpochSec: Long,
    val endEpochSec: Long,
    val eventsByRoom: Map<String, List<ScheduleEvent>>,
)
