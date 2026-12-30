package de.ccc.streamtv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

object ThumbnailLoader {
    // Small map for the 5 live room thumbnails (always refreshed)
    private val liveCache = ConcurrentHashMap<String, Bitmap>()

    // Bounded LRU cache for replay thumbnails so low-RAM TV boxes stay safe
    private val replayCache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 8).coerceIn(4 * 1024, 24 * 1024)
        object : LruCache<String, Bitmap>(cacheKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.byteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    fun getCached(url: String): Bitmap? = liveCache[url] ?: replayCache.get(url)

    suspend fun loadFresh(url: String): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "CCCLiveTV/1.0 (AndroidTV)")
            }
            if (conn.responseCode in 200..299) {
                val bytes = conn.inputStream.use { it.readBytes() }
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (bmp != null) {
                    liveCache[url] = bmp
                }
                bmp
            } else {
                liveCache[url]
            }
        } catch (_: Exception) {
            liveCache[url]
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun loadReplayThumb(url: String, maxWidthPx: Int = 480): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        replayCache.get(url)?.let { return@withContext it }

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                useCaches = true
                setRequestProperty("User-Agent", "CCCLiveTV/1.0 (AndroidTV)")
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val bytes = conn.inputStream.use { it.readBytes() }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

            var sampleSize = 1
            if (bounds.outWidth > maxWidthPx && maxWidthPx > 0) {
                while ((bounds.outWidth / (sampleSize * 2)) >= maxWidthPx) {
                    sampleSize *= 2
                }
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (bmp != null) {
                replayCache.put(url, bmp)
            }
            bmp
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
