package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import kotlin.math.ceil

/**
 * A long strip too large to hold as one bitmap is read slice by slice, after Ascent: the slice plan is a5p
 * (m238d, m242k) and rows are decoded as in p4p. Ascent also joins sentences across slices; that is not ported.
 * Instead, and not from Ascent, each cut moves to a nearby blank band so that it does not split a balloon.
 */
internal object AscentSlices {
    /** JPEG cannot hold a taller picture. */
    private const val MAX_HEIGHT = 65_500

    private const val FLAT_RANGE = 24

    /** Slices of a page: one, unless it is taller than four widths, then about 2.5 widths each. */
    fun count(width: Int, height: Int): Int =
        if (width > 0 && height > width.toLong() * 4) ceil(height / (width * 2.5f)).toInt().coerceAtLeast(2) else 1

    /** First row and the row after the last one of slice [index]; inner cuts fall on even rows. */
    fun rows(height: Int, count: Int, index: Int): Pair<Int, Int> {
        fun cut(at: Int) = when {
            at <= 0 -> 0
            at >= count -> height
            else -> (height.toLong() * at / count).toInt().let { it - (it and 1) }
        }
        return cut(index) to cut(index + 1)
    }

    /**
     * The middle of the blank band nearest to row [planned] of a [width] wide block of [pixels], made even;
     * [planned] when there is none. A band is [minRows] rows or more, each of one colour from edge to edge,
     * so the gap between two lines of text is too small and a balloon outline breaks it.
     */
    fun quietCut(pixels: IntArray, width: Int, planned: Int, minRows: Int): Int {
        val rows = pixels.size / width
        var best = planned
        var bestDistance = Int.MAX_VALUE
        var start = 0
        for (y in 0..rows) {
            if (y < rows && isFlat(pixels, y * width, width)) continue
            if (y - start >= minRows) {
                // Inside a wide band, stay as close to the planned cut as half a minimal band allows.
                val half = (minRows - 1) / 2
                val cut = planned.coerceIn(start + half, y - 1 - half)
                val distance = kotlin.math.abs(cut - planned)
                if (distance < bestDistance) {
                    best = cut - (cut and 1)
                    bestDistance = distance
                }
            }
            start = y + 1
        }
        return best
    }

    private fun isFlat(pixels: IntArray, offset: Int, width: Int): Boolean {
        var low = 255
        var high = 0
        for (x in offset until offset + width) {
            val colour = pixels[x]
            // Green stands for the brightness; JPEG noise stays within the tolerance.
            val level = colour shr 8 and 0xff
            if (level < low) low = level
            if (level > high) high = level
            if (high - low > FLAT_RANGE) return false
        }
        return true
    }

    private fun cuts(decoder: BitmapRegionDecoder, width: Int, height: Int, count: Int): IntArray {
        val cuts = IntArray(count + 1) { if (it == count) height else rows(height, count, it).first }
        val reach = width / 2
        for (index in 1 until count) {
            val top = (cuts[index] - reach).coerceAtLeast(0).let { it - (it and 1) }
            val bottom = (cuts[index] + reach).coerceAtMost(height)
            val window = decoder.decodeRegion(Rect(0, top, width, bottom), BitmapFactory.Options()) ?: continue
            val pixels = IntArray(window.width * window.height)
            window.getPixels(pixels, 0, window.width, 0, 0, window.width, window.height)
            cuts[index] = top + quietCut(pixels, window.width, cuts[index] - top, (width / 20).coerceAtLeast(8))
            window.recycle()
        }
        return cuts
    }

    /** Width and height when the page must be sliced: a long strip of more than [limit] pixels, else null. */
    fun oversizedStrip(bytes: ByteArray, limit: Long): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        val tooLarge = width > 0 && width.toLong() * height > limit
        return if (tooLarge && count(width, height) > 1 && height <= MAX_HEIGHT) width to height else null
    }

    /**
     * Translates the strip slice by slice and puts it together again. A slice [translateSlice] leaves alone
     * keeps its original picture. Null when no slice changed.
     */
    suspend fun translate(
        bytes: ByteArray,
        width: Int,
        height: Int,
        translateSlice: suspend (ByteArray) -> ByteArray?,
    ): ByteArray? {
        @Suppress("DEPRECATION")
        val decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            ?: throw PageTranslationException("Could not decode the image")
        var page: Bitmap? = null
        try {
            // Half the memory of ARGB_8888; the whole strip has to be held to be encoded again.
            val whole = try {
                Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
            } catch (_: OutOfMemoryError) {
                throw PageTranslationException("Not enough memory for this long page")
            }
            page = whole
            val canvas = Canvas(whole)
            val count = count(width, height)
            var changed = false
            val cuts = cuts(decoder, width, height, count)
            for (index in 0 until count) {
                val top = cuts[index]
                val bottom = cuts[index + 1]
                val original = decoder.decodeRegion(Rect(0, top, width, bottom), BitmapFactory.Options())
                    ?: throw PageTranslationException("Could not decode the image")
                val translated = try {
                    translateSlice(encode(original))
                } catch (e: Throwable) {
                    original.recycle()
                    throw e
                }
                val drawn = translated?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                if (drawn != null) changed = true
                val source = drawn ?: original
                canvas.drawBitmap(source, null, Rect(0, top, width, bottom), null)
                drawn?.recycle()
                original.recycle()
            }
            return if (changed) encode(whole) else null
        } finally {
            page?.recycle()
            decoder.recycle()
        }
    }

    private fun encode(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
            throw PageTranslationException("Could not encode the translated page")
        }
        return out.toByteArray()
    }
}
// KMK <--
