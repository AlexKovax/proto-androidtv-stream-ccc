package de.ccc.streamtv

data class TalkInfo(
    val title: String,
    val speaker: String,
    val tstart: String,
    val tend: String,
    val track: String,
    val isPause: Boolean,
) {
    val timeRange: String
        get() = if (tstart.isNotBlank() && tend.isNotBlank()) "$tstart–$tend" else ""
}

data class RoomStream(
    val slug: String,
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
    val rooms: List<RoomStream>,
)
