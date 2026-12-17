package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

// KMK -->
/**
 * Light lettering on a dark balloon (white text on black) is what OCR models read worst: they are trained on dark text
 * on a light ground. A region that gives nothing, and is mostly dark, is read again with its colours inverted.
 */
internal object Inversion {
    /** Share of pixels darker than [LUMA_LIMIT]; a balloon with light text is mostly dark. */
    fun darkShare(pixels: IntArray): Float {
        if (pixels.isEmpty()) return 0f
        var dark = 0
        for (pixel in pixels) {
            val r = pixel shr 16 and 0xFF
            val g = pixel shr 8 and 0xFF
            val b = pixel and 0xFF
            if ((r * 299 + g * 587 + b * 114) / 1000 < LUMA_LIMIT) dark++
        }
        return dark.toFloat() / pixels.size
    }

    fun worthTrying(share: Float): Boolean = share >= MIN_DARK_SHARE

    /** The share of dark pixels of [bitmap], sampled on a coarse grid so a large crop costs nothing. */
    fun darkShare(bitmap: Bitmap): Float {
        val step = maxOf(1, maxOf(bitmap.width, bitmap.height) / SAMPLES)
        val sampled = ArrayList<Int>()
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                sampled += bitmap.getPixel(x, y)
                x += step
            }
            y += step
        }
        return darkShare(sampled.toIntArray())
    }

    /** A copy with every colour inverted; the caller recycles it. */
    fun invertedCopy(bitmap: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 255f,
                        0f, -1f, 0f, 0f, 255f,
                        0f, 0f, -1f, 0f, 255f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
        Canvas(out).drawBitmap(bitmap, 0f, 0f, paint)
        return out
    }

    private const val LUMA_LIMIT = 90
    private const val MIN_DARK_SHARE = 0.45f
    private const val SAMPLES = 48
}
// KMK <--
