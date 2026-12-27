package de.ccc.streamtv

object StreamRepository {
    @Volatile
    var latest: ConferenceStreams? = null

    suspend fun refresh(): ConferenceStreams {
        val data = CccApi.fetchMainHalls()
        latest = data
        return data
    }

    fun findRoom(slug: String?): RoomStream? {
        val rooms = latest?.rooms ?: return null
        if (slug.isNullOrBlank()) return rooms.firstOrNull()
        return rooms.firstOrNull { it.slug == slug } ?: rooms.firstOrNull()
    }
}
