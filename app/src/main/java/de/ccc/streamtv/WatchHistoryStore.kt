package de.ccc.streamtv

import android.content.Context

object WatchHistoryStore {
    private const val PREFS_NAME = "ccc_replay_watch_history"
    private const val MIN_RESUME_MS = 10_000L
    private const val END_THRESHOLD_MS = 25_000L
    private const val WATCHED_FRACTION = 0.93f

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveProgress(context: Context, guid: String, positionMs: Long, durationMs: Long) {
        if (guid.isBlank() || durationMs <= 0L) return
        val clampedPos = positionMs.coerceIn(0L, durationMs)
        val fraction = clampedPos.toFloat() / durationMs.toFloat()
        val isCompleted = fraction >= WATCHED_FRACTION || (durationMs - clampedPos) <= END_THRESHOLD_MS

        prefs(context).edit()
            .putLong("pos_$guid", if (isCompleted) durationMs else clampedPos)
            .putLong("dur_$guid", durationMs)
            .putBoolean("done_$guid", isCompleted)
            .apply()
    }

    fun getResumePositionMs(context: Context, guid: String): Long {
        val p = prefs(context)
        if (p.getBoolean("done_$guid", false)) return 0L
        val pos = p.getLong("pos_$guid", 0L)
        val dur = p.getLong("dur_$guid", 0L)
        if (pos < MIN_RESUME_MS) return 0L
        if (dur > 0L && (dur - pos) <= END_THRESHOLD_MS) return 0L
        return pos
    }

    fun getProgressFraction(context: Context, guid: String): Float? {
        val p = prefs(context)
        if (p.getBoolean("done_$guid", false)) return 1.0f
        val pos = p.getLong("pos_$guid", 0L)
        val dur = p.getLong("dur_$guid", 0L)
        if (pos < MIN_RESUME_MS || dur <= 0L) return null
        return (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    }

    fun isWatched(context: Context, guid: String): Boolean {
        return prefs(context).getBoolean("done_$guid", false)
    }
}
