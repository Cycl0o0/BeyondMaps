package org.beyondmaps.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Photos of places, from the sites that publish them. Held in memory only; nothing is sent but the request. */
class ImageLoader {
    private val client = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).followSslRedirects(false).build()
    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun cached(url: String): Bitmap? = cache.get(url)

    suspend fun load(url: String, targetPx: Int): Bitmap? = cached(url) ?: withContext(Dispatchers.IO) {
        try {
            val bytes = runInterruptible {
                client.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android)").header("Accept", "image/*").build()).execute().use { r ->
                    if (!r.isSuccessful) null else r.peekBody(MAX).bytes()
                }
            } ?: return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            // Icons and tracking pixels are not photos.
            if (bounds.outWidth < 200 || bounds.outHeight < 150) return@withContext null
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetPx) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.also { cache.put(url, it) }
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        const val MAX = 10L * 1024 * 1024
    }
}
