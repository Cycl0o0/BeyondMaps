package org.beyondmaps.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * The picture the person chose for themselves, on the button to their own things. It is kept in the app's files: no
 * site is asked for it, and none is sent it.
 */
class Portrait(private val context: Context) {
    private val file = File(context.filesDir, NAME)
    private val shown by lazy { MutableStateFlow(if (file.exists()) BitmapFactory.decodeFile(file.path) else null) }
    val picture: StateFlow<Bitmap?> get() = shown.asStateFlow()

    /** Keeps the middle of a picture, small: it is drawn in a disc of a few dozen points. False when it cannot be read. */
    suspend fun take(from: Uri): Boolean = withContext(Dispatchers.IO) {
        val square = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, from)) { decoder, info, _ ->
                val scale = (SIDE.toFloat() / minOf(info.size.width, info.size.height)).coerceAtMost(1f)
                val wide = (info.size.width * scale).roundToInt().coerceAtLeast(1)
                val high = (info.size.height * scale).roundToInt().coerceAtLeast(1)
                val side = minOf(wide, high)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(wide, high)
                decoder.crop = Rect((wide - side) / 2, (high - side) / 2, (wide - side) / 2 + side, (high - side) / 2 + side)
            }
        }.getOrNull() ?: return@withContext false
        val kept = runCatching { file.outputStream().use { square.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, it) } }.getOrDefault(false)
        if (kept) shown.value = square else file.delete()
        kept
    }

    fun forget() {
        file.delete()
        shown.value = null
    }

    private companion object {
        const val NAME = "portrait.webp"
        const val SIDE = 384
    }
}
