package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Flat-bubble helpers: tells whether a text area sits on one plain colour and repaints it with that colour. */
internal object TextEraser {

    /** Accept credible text-line slopes through 60 degrees; reject near-vertical or ambiguous blocks. */
    internal fun normaliseTextRotation(degrees: Double): Float {
        if (!degrees.isFinite()) return 0f
        var angle = degrees
        // Reduce equivalent baseline directions modulo 180 degrees only.
        // Preserve steep but readable captions through 60 degrees; reject near-vertical
        // directions rather than folding them into shallow angles and rotating artwork.
        while (angle > 90.0) angle -= 180.0
        while (angle < -90.0) angle += 180.0
        return angle.takeIf { kotlin.math.abs(it) in 1.2..60.0 }?.toFloat() ?: 0f
    }

    /** True when most of the ring around [area] has the colour [background]. */
    fun isFlat(bitmap: Bitmap, area: Rect, background: Int): Boolean {
        var total = 0
        var close = 0
        fun take(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= bitmap.width || y >= bitmap.height) return
            val c = bitmap.getPixel(x, y)
            total++
            val difference = abs(Color.red(c) - Color.red(background)) +
                abs(Color.green(c) - Color.green(background)) + abs(Color.blue(c) - Color.blue(background))
            if (difference <= FLAT_DIFFERENCE) close++
        }
        val step = max(1, max(area.width(), area.height()) / 80)
        for (x in area.left until area.right step step) {
            take(x, area.top - 2)
            take(x, area.bottom + 1)
        }
        for (y in area.top until area.bottom step step) {
            take(area.left - 2, y)
            take(area.right + 1, y)
        }
        return total > 0 && close >= total * FLAT_SHARE
    }

    /**
     * Stricter flatness test used before any box/flat-fill path when no speech balloon was found:
     * rejects shaded skin, textured floors, soft gradients, and crossing contour lines so they go
     * through glyph-aware inpainting instead of getting covered by a solid or gradient rectangle.
     */
    fun isUniformFlat(bitmap: Bitmap, area: Rect, background: Int): Boolean {
        var total = 0
        var close = 0
        var outliers = 0
        fun take(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= bitmap.width || y >= bitmap.height) return
            val c = bitmap.getPixel(x, y)
            total++
            val difference = abs(Color.red(c) - Color.red(background)) +
                abs(Color.green(c) - Color.green(background)) + abs(Color.blue(c) - Color.blue(background))
            if (difference <= UNIFORM_FLAT_DIFFERENCE) close++
            if (difference > UNIFORM_FLAT_OUTLIER) outliers++
        }
        val step = max(1, max(area.width(), area.height()) / 80)
        for (x in area.left until area.right step step) {
            take(x, area.top - 2)
            take(x, area.bottom + 1)
        }
        for (y in area.top until area.bottom step step) {
            take(area.left - 2, y)
            take(area.right + 1, y)
        }
        return total > 0 &&
            close >= total * UNIFORM_FLAT_SHARE &&
            outliers <= total * UNIFORM_OUTLIER_SHARE
    }

    // KMK -->
    /**
     * Flat bubble: repaints the OCR outline with the bubble colour, except the bubble's own border when
     * the outline reaches it. Works on the outline anchored by OCR only, never on a guessed region.
     * False when the area is empty, so the caller paints the plain outline.
     */
    fun fillFlat(bitmap: Bitmap, area: Rect, outline: List<Float>, background: Int): Boolean {
        val box = Rect(area)
        if (outline.size != 8 || !box.intersect(0, 0, bitmap.width, bitmap.height) || box.width() < 2 || box.height() < 2) {
            return false
        }
        val width = box.width()
        val height = box.height()
        val inside = BooleanArray(width * height)
        val shape = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        try {
            val canvas = android.graphics.Canvas(shape)
            canvas.translate(-box.left.toFloat(), -box.top.toFloat())
            canvas.drawPath(PageRenderer.outlinePath(outline), android.graphics.Paint().apply { color = Color.WHITE })
            val alpha = IntArray(width * height)
            shape.getPixels(alpha, 0, width, 0, 0, width, height)
            for (i in alpha.indices) inside[i] = (alpha[i] ushr 24) != 0
        } finally {
            shape.recycle()
        }
        // KMK -->
        // The bubble colour is read from a band just OUTSIDE the OCR outline, never from inside it: inside are
        // the letters and their halo (white edges on black text, a big red letter), which made the fill copy them.
        val innerPixels = IntArray(width * height)
        bitmap.getPixels(innerPixels, 0, width, box.left, box.top, width, height)
        val bubble = surroundColour(bitmap, box, inside) ?: dominantColour(innerPixels, inside) ?: background
        // Letters and their halo often stick out of the OCR outline, so a window around it is read and every
        // letter that starts inside is followed to where it ends.
        val reach = letterReach(min(width, height))
        val window = Rect(box.left - reach, box.top - reach, box.right + reach, box.bottom + reach)
        if (!window.intersect(0, 0, bitmap.width, bitmap.height)) return false
        val windowWidth = window.width()
        val windowHeight = window.height()
        val windowInside = BooleanArray(windowWidth * windowHeight)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (inside[y * width + x]) {
                    windowInside[(y + box.top - window.top) * windowWidth + x + box.left - window.left] = true
                }
            }
        }
        val pixels = IntArray(windowWidth * windowHeight)
        bitmap.getPixels(pixels, 0, windowWidth, window.left, window.top, windowWidth, windowHeight)
        val paint = flatFillMask(pixels, windowWidth, windowHeight, windowInside, bubble)
        // The colours around the text continue through it and fade in at its edge; one solid colour would show
        // as a rectangle on a tinted or gradient bubble.
        if (paint.any { it } && softFill(bitmap, window, paint, bubble, min(width, height))) return true
        var changed = false
        for (i in pixels.indices) {
            if (paint[i]) {
                pixels[i] = bubble or (0xFF shl 24)
                changed = true
            }
        }
        if (changed) {
            bitmap.setPixels(pixels, 0, windowWidth, window.left, window.top, windowWidth, windowHeight)
        }
        return changed
        // KMK <--
    }

    // KMK -->
    /** How far past the OCR outline a letter or its halo is followed. */
    internal fun letterReach(side: Int): Int = (side / 2).coerceIn(12, 48)
    // KMK <--

    // KMK -->
    private fun softFill(bitmap: Bitmap, box: Rect, paint: BooleanArray, bubble: Int, side: Int): Boolean {
        val outer = Rect(box.left - SOFT_REACH, box.top - SOFT_REACH, box.right + SOFT_REACH, box.bottom + SOFT_REACH)
        if (!outer.intersect(0, 0, bitmap.width, bitmap.height)) return false
        val width = outer.width()
        val height = outer.height()
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, outer.left, outer.top, width, height)
        val outerPaint = BooleanArray(width * height)
        val offsetX = box.left - outer.left
        val offsetY = box.top - outer.top
        for (y in 0 until box.height()) {
            for (x in 0 until box.width()) {
                if (paint[y * box.width() + x]) outerPaint[(y + offsetY) * width + x + offsetX] = true
            }
        }
        val lineSize = side.coerceIn(8, 48)
        val soft = AscentEraser.softFlatFill(pixels, width, height, outerPaint, bubble, lineSize) ?: return false
        bitmap.setPixels(soft, 0, width, outer.left, outer.top, width, height)
        return true
    }

    private const val SOFT_REACH = 24
    // KMK <--

    /**
     * Dominant colour of a band that starts [gapFor] pixels outside the OCR outline and is [bandFor] wide,
     * taken all round it, so one odd side (a tail, the border) cannot decide the colour. Null when the band
     * has too few pixels (outline against the page edge).
     */
    private fun surroundColour(bitmap: Bitmap, box: Rect, inside: BooleanArray): Int? {
        val side = min(box.width(), box.height())
        val gap = gapFor(side)
        val reach = gap + bandFor(side)
        val outer = Rect(box.left - reach, box.top - reach, box.right + reach, box.bottom + reach)
        if (!outer.intersect(0, 0, bitmap.width, bitmap.height)) return null
        val width = outer.width()
        val height = outer.height()
        val grid = BooleanArray(width * height)
        for (y in 0 until box.height()) {
            for (x in 0 until box.width()) {
                if (!inside[y * box.width() + x]) continue
                val gx = box.left + x - outer.left
                val gy = box.top + y - outer.top
                if (gx in 0 until width && gy in 0 until height) grid[gy * width + gx] = true
            }
        }
        val ring = ringMask(grid, width, height, gap, reach)
        if (ring.count { it } < MIN_RING_PIXELS) return null
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, outer.left, outer.top, width, height)
        return dominantColour(pixels, ring)
    }

    internal fun gapFor(side: Int): Int = max(2, side / 8)

    internal fun bandFor(side: Int): Int = (side / 3).coerceIn(4, 20)

    /** Pixels farther than [gap] and at most [reach] (square distance) from [inside]. */
    internal fun ringMask(inside: BooleanArray, width: Int, height: Int, gap: Int, reach: Int): BooleanArray {
        val near = dilate(inside, width, height, gap)
        val far = dilate(inside, width, height, reach)
        return BooleanArray(inside.size) { far[it] && !near[it] }
    }

    private fun dilate(mask: BooleanArray, width: Int, height: Int, radius: Int): BooleanArray {
        val horizontal = BooleanArray(mask.size)
        for (y in 0 until height) {
            var last = -1_000_000
            val row = y * width
            val reachedFromLeft = BooleanArray(width)
            for (x in 0 until width) {
                if (mask[row + x]) last = x
                reachedFromLeft[x] = x - last <= radius
            }
            last = 1_000_000
            for (x in width - 1 downTo 0) {
                if (mask[row + x]) last = x
                horizontal[row + x] = reachedFromLeft[x] || last - x <= radius
            }
        }
        val out = BooleanArray(mask.size)
        for (x in 0 until width) {
            var last = -1_000_000
            val fromTop = BooleanArray(height)
            for (y in 0 until height) {
                if (horizontal[y * width + x]) last = y
                fromTop[y] = y - last <= radius
            }
            last = 1_000_000
            for (y in height - 1 downTo 0) {
                if (horizontal[y * width + x]) last = y
                out[y * width + x] = fromTop[y] || last - y <= radius
            }
        }
        return out
    }

    /**
     * Which pixels of a flat bubble to repaint, over a window larger than the OCR outline ([inside]):
     * everything inside the outline, plus every stroke that starts there and ends within the window,
     * followed past the outline. A stroke that runs out of the window, or lies mostly outside the outline,
     * is the bubble border or artwork and is kept.
     */
    internal fun flatFillMask(pixels: IntArray, width: Int, height: Int, inside: BooleanArray, background: Int): BooleanArray {
        val ink = BooleanArray(pixels.size) { colourGap(pixels[it], background) > LETTER_GAP }
        val keep = BooleanArray(pixels.size)
        val letters = BooleanArray(pixels.size)
        val seen = BooleanArray(pixels.size)
        val stack = IntArray(pixels.size)
        val members = IntArray(pixels.size)
        for (start in pixels.indices) {
            if (!inside[start] || !ink[start] || seen[start]) continue
            var top = 0
            var count = 0
            var within = 0
            var leaves = false
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val p = stack[--top]
                members[count++] = p
                if (inside[p]) within++
                val x = p % width
                val y = p / width
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1) leaves = true
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx !in 0 until width || ny !in 0 until height) continue
                        val q = ny * width + nx
                        if (ink[q] && !seen[q]) {
                            seen[q] = true
                            stack[top++] = q
                        }
                    }
                }
            }
            val target = if (leaves || within * 2 < count) keep else letters
            for (k in 0 until count) target[members[k]] = true
        }
        // A wrongly sampled bubble colour makes the whole background look like ink and keeps everything;
        // then nothing would be erased, so the whole outline is repainted instead.
        val insideCount = inside.count { it }
        val kept = inside.indices.count { inside[it] && keep[it] }
        if (insideCount > 0 && kept > insideCount * MAX_BORDER_SHARE) return inside.copyOf()
        // Two pixels more around each letter take its faint antialiased edge with it.
        val grown = dilate(letters, width, height, 2)
        return BooleanArray(pixels.size) { !keep[it] && (inside[it] || grown[it]) }
    }

    /** Average of the most common colour (5 bits a channel) among the [inside] pixels. */
    internal fun dominantColour(pixels: IntArray, inside: BooleanArray): Int? {
        val counts = IntArray(1 shl 15)
        for (i in pixels.indices) {
            if (!inside[i]) continue
            val p = pixels[i]
            counts[(p shr 9 and 0x7C00) or (p shr 6 and 0x3E0) or (p shr 3 and 0x1F)]++
        }
        var bucket = -1
        var most = 0
        for (k in counts.indices) {
            if (counts[k] > most) {
                most = counts[k]
                bucket = k
            }
        }
        if (bucket < 0) return null
        var r = 0L
        var g = 0L
        var b = 0L
        var n = 0L
        for (i in pixels.indices) {
            if (!inside[i]) continue
            val p = pixels[i]
            if (((p shr 9 and 0x7C00) or (p shr 6 and 0x3E0) or (p shr 3 and 0x1F)) != bucket) continue
            r += p shr 16 and 0xFF
            g += p shr 8 and 0xFF
            b += p and 0xFF
            n++
        }
        return Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun colourGap(a: Int, b: Int) =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))
    // KMK <--

    private const val FLAT_DIFFERENCE = 36
    private const val FLAT_SHARE = 0.85
    private const val UNIFORM_FLAT_DIFFERENCE = 18
    private const val UNIFORM_FLAT_SHARE = 0.94
    private const val UNIFORM_FLAT_OUTLIER = 60
    private const val UNIFORM_OUTLIER_SHARE = 0.02
    private const val LETTER_GAP = 36 // KMK: farther than this from the bubble colour is a stroke or its halo
    private const val MAX_BORDER_SHARE = 0.35 // KMK: more kept "border" than this means a wrong colour
    private const val MIN_RING_PIXELS = 12 // KMK: fewer pixels outside the outline is not a sample
}
// KMK <--
