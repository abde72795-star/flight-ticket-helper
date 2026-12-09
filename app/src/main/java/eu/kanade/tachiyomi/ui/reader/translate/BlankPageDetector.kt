package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max

/**
 * Finds blank pages (one flat colour, maybe with scan noise) before any OCR runs, so they are skipped
 * at once. Conservative on purpose: a page with even a short line of text or a few strokes of art is
 * not blank, it goes through OCR as usual.
 */
internal object BlankPageDetector {

    private const val SAMPLE_SIDE = 256

    /** Luminance gap from the page's main tone that counts as ink. */
    private const val INK_GAP = 40

    /** Share of sampled pixels that may be ink on a blank page (scan specks, page edges). */
    private const val MAX_INK_SHARE = 0.0015

    fun isBlank(bitmap: Bitmap): Boolean {
        if (bitmap.width <= 0 || bitmap.height <= 0) return true
        val step = max(1, max(bitmap.width, bitmap.height) / SAMPLE_SIDE)
        val columns = (bitmap.width + step - 1) / step
        val rows = (bitmap.height + step - 1) / step
        val luma = IntArray(columns * rows)
        val row = IntArray(bitmap.width)
        for (r in 0 until rows) {
            val y = r * step
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (c in 0 until columns) {
                val p = row[c * step]
                luma[r * columns + c] = ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
            }
        }
        return isBlank(luma)
    }

    /** Pure decision on sampled luminance values (0..255), unit tested off-device. */
    fun isBlank(luma: IntArray): Boolean {
        if (luma.isEmpty()) return true
        val histogram = IntArray(256)
        luma.forEach { histogram[it.coerceIn(0, 255)]++ }
        val tone = histogram.indices.maxBy { histogram[it] }
        val ink = luma.count { abs(it - tone) > INK_GAP }
        return ink <= luma.size * MAX_INK_SHARE
    }
}
// KMK <--
