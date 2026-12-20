package org.beyondmaps.live

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Finds the code in a picture and reads it. The picture is its light alone, a byte a point, as a camera hands it over. */
object CodeReader {
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)

    /**
     * [stride]: how many bytes a row takes in [light], which can be more than the [width] of the picture. The code may
     * lie any way round, dark on light. Null when none can be read.
     */
    fun read(light: ByteArray, stride: Int, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || stride < width || light.size < (height - 1L) * stride + width) return null
        return try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(light, stride, height, 0, 0, width, height, false))), hints).text
        } catch (e: ReaderException) {
            null
        }
    }
}
