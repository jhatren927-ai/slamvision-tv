package com.slamvision.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executor

/** Small poster loader for the Archive.org search grid: memory only, ~24 MB, 3 downloads at a time. */
class PosterCache(private val io: Executor, private val onLoaded: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val loading = HashSet<String>()
    private val failed = HashSet<String>()

    /** The poster if it is ready; otherwise starts loading it and returns null. */
    fun get(url: String): Bitmap? {
        if (url.isBlank()) return null
        cache.get(url)?.let { return it }
        if (url in loading || url in failed || loading.size >= 3) return null
        loading.add(url)
        io.execute {
            val bmp = runCatching { download(url) }.getOrNull()
            main.post {
                loading.remove(url)
                if (bmp != null) cache.put(url, bmp) else failed.add(url)
                onLoaded()
            }
        }
        return null
    }

    private fun download(url: String): Bitmap? {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", Api.USER_AGENT)
            if (c.responseCode !in 200..299) return null
            val bytes = c.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 360) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } finally {
            c.disconnect()
        }
    }
}
