package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/**
 * Direct ports of the a5p Bitmap helpers used by its regular and sliced-page pipelines.
 *
 * Source descriptors in a5p.smali:
 * - e([B)Landroid/graphics/Bitmap;   // m239e: mutable ARGB_8888 decode
 * - h(Bitmap)[B                     // m240h: JPEG quality 92
 */
internal object AscentA5pBitmapCodec {

    /**
     * Mirrors a5p.m239e: decode the full encoded image as a mutable ARGB_8888 bitmap.
     * Any decode exception is converted to null by the source implementation.
     */
    fun decodeMutableArgb8888(encodedImage: ByteArray): Bitmap? = try {
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(encodedImage, 0, encodedImage.size, options)
    } catch (_: Throwable) {
        null
    }

    /**
     * Mirrors a5p.m240h exactly: JPEG output at quality 0x5c (92), initial
     * ByteArrayOutputStream capacity 0x10000 (65,536 bytes).
     *
     * As in the source, the boolean result of Bitmap.compress is not used.
     */
    fun encodeJpeg92(bitmap: Bitmap): ByteArray {
        val output = ByteArrayOutputStream(INITIAL_OUTPUT_CAPACITY)
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
        return output.toByteArray()
    }

    const val JPEG_QUALITY = 92
    const val INITIAL_OUTPUT_CAPACITY = 65_536
}
