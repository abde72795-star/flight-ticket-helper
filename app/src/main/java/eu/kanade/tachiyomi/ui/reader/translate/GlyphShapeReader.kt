package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs

// KMK -->
/**
 * Settles the 0/O, 5/S and 1/I/T of a line from the page's own pixels: a line holding digits is cut out, its ink
 * separated, and its glyphs matched one to one with its characters. A line whose glyphs do not match, a tilted or
 * vertical line, and mixed-case text are left exactly as read.
 */
internal object GlyphShapeReader {
    private const val MAX_LINE_PIXELS = 400_000
    private const val MAX_TILT = 4f

    fun fix(page: Bitmap, lines: List<TextBlock>): List<TextBlock> {
        if (lines.none { candidate(it) }) return lines
        return lines.map { line ->
            if (!candidate(line)) return@map line
            val text = runCatching { read(page, line) }.getOrNull()
            if (text == null || text == line.text) line else line.copy(text = text)
        }
    }

    private fun candidate(line: TextBlock): Boolean {
        val text = line.text
        return text.length in 2..80 && text.any(Char::isDigit) && text.none(Char::isLowerCase) &&
            !line.verticalSource && abs(line.angle) < MAX_TILT && line.box.width() > line.box.height() &&
            ScriptDetector.detect(text) == Script.LATIN
    }

    private fun read(page: Bitmap, line: TextBlock): String? {
        val area = Rect(line.box).apply { inset(-2, -2) }
        if (!area.intersect(0, 0, page.width, page.height) || area.width() < 8 || area.height() < 8) return null
        if (area.width().toLong() * area.height() > MAX_LINE_PIXELS) return null
        val pixels = IntArray(area.width() * area.height())
        page.getPixels(pixels, 0, area.width(), area.left, area.top, area.width(), area.height())
        val histogram = IntArray(256)
        val luminance = IntArray(pixels.size) {
            val c = pixels[it]
            ((Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000).also { value -> histogram[value]++ }
        }
        val threshold = AscentEraser.otsuThreshold(histogram)
        if (threshold < 0) return null
        val dark = luminance.count { it <= threshold }
        // Lettering is the smaller side of the split.
        val inkIsDark = dark * 2 < luminance.size
        val ink = BooleanArray(luminance.size) { (luminance[it] <= threshold) == inkIsDark }
        return GlyphShapeFixer.fixText(line.text, ink, area.width(), area.height())
    }
}
// KMK <--
