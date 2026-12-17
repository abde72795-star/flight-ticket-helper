package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap

// KMK -->
/**
 * Finds dark balloons that hold light lettering (white text on black), which a text locator trained on dark-on-light
 * pages tends to skip. A candidate is a solid dark blob of balloon size with light marks enclosed in it. The result
 * is only a list of regions to read again (inverted), so a wrong candidate costs one short read, never a bad page.
 */
internal object DarkBalloons {
    private const val LIMIT_DARK = 90
    private const val LIMIT_LIGHT = 170
    private const val MAX_SIDE = 1400
    private const val MAX_CANDIDATES = 6

    fun find(bitmap: Bitmap): List<OcrRecovery.Area> {
        val factor = maxOf(1, maxOf(bitmap.width, bitmap.height) / MAX_SIDE)
        val width = maxOf(1, bitmap.width / factor)
        val height = maxOf(1, bitmap.height / factor)
        val small = if (factor == 1) bitmap else Bitmap.createScaledBitmap(bitmap, width, height, false)
        val pixels = IntArray(width * height)
        try {
            small.getPixels(pixels, 0, width, 0, 0, width, height)
        } finally {
            if (small !== bitmap) small.recycle()
        }
        return find(pixels, width, height).map {
            OcrRecovery.Area(it.left * factor, it.top * factor, it.right * factor, it.bottom * factor)
        }
    }

    internal fun find(pixels: IntArray, width: Int, height: Int): List<OcrRecovery.Area> {
        if (width < 16 || height < 16) return emptyList()
        val luma = IntArray(width * height) {
            val p = pixels[it]
            ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
        }
        val label = IntArray(width * height)
        val stack = IntArray(width * height)
        val found = ArrayList<OcrRecovery.Area>()
        val minWidth = maxOf(24, width / 14)
        val minHeight = maxOf(16, width / 30)
        var next = 0
        for (start in luma.indices) {
            if (label[start] != 0 || luma[start] >= LIMIT_DARK) continue
            next++
            var top = 0
            stack[top++] = start
            label[start] = next
            var left = width
            var right = 0
            var upper = height
            var lower = 0
            var count = 0
            while (top > 0) {
                val i = stack[--top]
                val x = i % width
                val y = i / width
                count++
                if (x < left) left = x
                if (x > right) right = x
                if (y < upper) upper = y
                if (y > lower) lower = y
                if (x > 0 && label[i - 1] == 0 && luma[i - 1] < LIMIT_DARK) {
                    label[i - 1] = next
                    stack[top++] = i - 1
                }
                if (x < width - 1 && label[i + 1] == 0 && luma[i + 1] < LIMIT_DARK) {
                    label[i + 1] = next
                    stack[top++] = i + 1
                }
                if (y > 0 && label[i - width] == 0 && luma[i - width] < LIMIT_DARK) {
                    label[i - width] = next
                    stack[top++] = i - width
                }
                if (y < height - 1 && label[i + width] == 0 && luma[i + width] < LIMIT_DARK) {
                    label[i + width] = next
                    stack[top++] = i + width
                }
            }
            val boxW = right - left + 1
            val boxH = lower - upper + 1
            if (boxW < minWidth || boxH < minHeight || boxH > width * 1.6f || boxW.toLong() * boxH > width.toLong() * height * 35 / 100) continue
            if (count.toFloat() / (boxW * boxH) < 0.35f) continue
            // Light marks enclosed between the blob's own pixels, row by row: lettering, not the corners of the box.
            var span = 0
            var light = 0
            for (y in upper..lower) {
                var first = -1
                var last = -1
                for (x in left..right) {
                    if (label[y * width + x] == next) {
                        if (first < 0) first = x
                        last = x
                    }
                }
                if (first < 0) continue
                for (x in first..last) {
                    span++
                    if (luma[y * width + x] > LIMIT_LIGHT) light++
                }
            }
            if (span == 0) continue
            val share = light.toFloat() / span
            if (share < 0.03f || share > 0.5f) continue
            found += OcrRecovery.Area(left, upper, right + 1, lower + 1)
        }
        return found.sortedBy { it.top }.take(MAX_CANDIDATES)
    }
}
// KMK <--
