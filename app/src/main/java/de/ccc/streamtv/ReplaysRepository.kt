package de.ccc.streamtv

import java.util.concurrent.ConcurrentHashMap

object ReplaysRepository {
    private const val CATALOG_TTL_MS = 5 * 60 * 1000L

    @Volatile
    var latestCatalog: ReplayCatalog? = null
        private set

    @Volatile
    private var fetchedAtMs: Long = 0L

    private val mediaBundleCache = ConcurrentHashMap<String, ReplayMediaBundle>()

    suspend fun getCatalog(forceRefresh: Boolean = false): ReplayCatalog {
        val existing = latestCatalog
        val now = System.currentTimeMillis()
        if (!forceRefresh && existing != null && (now - fetchedAtMs) < CATALOG_TTL_MS) {
            return existing
        }
        val fresh = ReplaysApi.fetchConferenceReplays(ReplaysApi.DEFAULT_CONFERENCE_ACRONYM)
        latestCatalog = fresh
        fetchedAtMs = System.currentTimeMillis()
        return fresh
    }

    fun findEvent(guid: String?): ReplayEvent? {
        if (guid.isNullOrBlank()) return null
        return latestCatalog?.events?.firstOrNull { it.guid == guid }
    }

    suspend fun getMediaBundle(event: ReplayEvent): ReplayMediaBundle {
        mediaBundleCache[event.guid]?.let { return it }
        val recordings = ReplaysApi.fetchEventRecordings(event.eventApiUrl)
        val bundle = ReplaysApi.buildMediaBundle(recordings)
        if (bundle.hasPlayableVideo) {
            mediaBundleCache[event.guid] = bundle
        }
        return bundle
    }
}
