package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

/**
 * The flat balloon or caption around a text block, found by filling its background colour outwards.
 * Unlike a straight edge search it flows around neighbouring columns of the same caption.
 */
internal object CaptionRegion {
    private const val WORK_WIDTH = 480
    private const val TOLERANCE = 3 * 30 * 30
    private const val MAX_PAGE_SHARE = 0.45
    private const val MIN_FILL = 0.4

    // Ascent works at up to ~3 MP; this page map stays under 2 MP so two maps per page remain affordable.
    private const val BALLOON_MAX_PIXELS = 2_000_000.0
    private const val MIN_BALLOON_CONFIDENCE = 0.4f

    class Page(
        val pixels: IntArray,
        val width: Int,
        val height: Int,
        val factor: Int,
        internal val balloons: BalloonField? = null,
    ) {
        // KMK: true when this map was made from a page of the size of [bitmap].
        fun matches(bitmap: Bitmap): Boolean {
            val f = max(1, bitmap.width / WORK_WIDTH)
            return f == factor && max(1, bitmap.width / f) == width && max(1, bitmap.height / f) == height
        }
    }

    fun page(bitmap: Bitmap): Page {
        val factor = max(1, bitmap.width / WORK_WIDTH)
        val width = max(1, bitmap.width / factor)
        val height = max(1, bitmap.height / factor)
        val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        return Page(pixels, width, height, factor, balloonField(bitmap))
    }

    /** The page's Ascent balloon map, or null when the page is too small or memory runs out. */
    private fun balloonField(bitmap: Bitmap): BalloonField? = try {
        val scale = BalloonField.workScale(bitmap.width, bitmap.height, BALLOON_MAX_PIXELS)
        val width = max(1, bitmap.width / scale)
        val height = max(1, bitmap.height / scale)
        val small = if (width == bitmap.width && height == bitmap.height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, width, height, true)
        }
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        BalloonField.create(pixels, width, height, scale, false, BalloonField.Profile.SHINOBU)
    } catch (_: Throwable) {
        null
    }

    /**
     * Ascent's text room (woh.m38263G2): the text box grown a few steps at a time while sample points on
     * each edge stay inside the balloon the text was found in. Null when no confident balloon owns the text.
     */
    private fun balloonRoom(field: BalloonField, box: PageRenderer.Area): PageRenderer.Area? {
        val text = BalloonField.Box(box.left, box.top, box.right, box.bottom)
        return synchronized(field) {
            val balloon = field.lookup(text) ?: field.claim(text) ?: field.attach(text)
            if (balloon == null || balloon.confidence < MIN_BALLOON_CONFIDENCE) {
                null
            } else {
                val grown = field.growRoom(balloon, text)
                if (grown.width < text.width || grown.height < text.height) {
                    null
                } else {
                    PageRenderer.Area(grown.left, grown.top, grown.right, grown.bottom)
                }
            }
        }
    }

    /** The balloon around the text at [box] (full-size page pixels), or null when none is confidently its own. */
    fun balloonAt(page: Page, box: PageRenderer.Area): BalloonField.Balloon? {
        val field = page.balloons ?: return null
        val text = BalloonField.Box(box.left, box.top, box.right, box.bottom)
        return synchronized(field) {
            val balloon = field.lookup(text) ?: field.claim(text) ?: field.attach(text)
            balloon?.takeIf { it.confidence >= MIN_BALLOON_CONFIDENCE }
        }
    }

    // KMK -->
    /** The room of the balloon around the text at [box] (full-size page pixels). */
    fun roomAt(page: Page, box: PageRenderer.Area): PageRenderer.Area? = page.balloons?.let { balloonRoom(it, box) }
    // KMK <--

    /** [box] and the result are in full-size page pixels; null when there is no enclosed flat area. */
    fun find(page: Page, box: PageRenderer.Area, background: Int): PageRenderer.Area? {
        val f = page.factor
        val found = fill(
            page.pixels,
            page.width,
            page.height,
            PageRenderer.Area(box.left / f, box.top / f, box.right / f, box.bottom / f),
            background,
        ) ?: return null
        return PageRenderer.Area(found.left * f, found.top * f, found.right * f, found.bottom * f)
    }

    fun fill(pixels: IntArray, width: Int, height: Int, box: PageRenderer.Area, background: Int): PageRenderer.Area? {
        val seen = BooleanArray(pixels.size)
        val stack = IntArray(pixels.size)
        var size = 0
        var count = 0
        var left = width
        var top = height
        var right = 0
        var bottom = 0
        fun visit(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= width || y >= height) return
            val index = y * width + x
            if (seen[index] || !similar(pixels[index], background)) return
            seen[index] = true
            stack[size++] = index
        }
        for (y in box.top - 2..box.bottom + 2) {
            for (x in box.left - 2..box.right + 2) visit(x, y)
        }
        while (size > 0) {
            val index = stack[--size]
            val x = index % width
            val y = index / width
            count++
            left = min(left, x)
            top = min(top, y)
            right = max(right, x + 1)
            bottom = max(bottom, y + 1)
            visit(x - 1, y)
            visit(x + 1, y)
            visit(x, y - 1)
            visit(x, y + 1)
        }
        if (count == 0) return null
        val area = (right - left).toLong() * (bottom - top)
        if (area > width.toLong() * height * MAX_PAGE_SHARE || count < area * MIN_FILL) return null
        if (left > box.left + 2 || top > box.top + 2 || right < box.right - 2 || bottom < box.bottom - 2) return null
        return PageRenderer.Area(left, top, right, bottom)
    }

    /**
     * The room the translation may use: a rectangle grown from the erased text while every new edge
     * stays on the bubble's own colour, so it cannot cross the outline whatever the bubble's shape.
     */
    fun room(page: Page, box: PageRenderer.Area, background: Int): PageRenderer.Area? {
        page.balloons?.let { field -> balloonRoom(field, box)?.let { return it } }
        val f = page.factor
        val seed = PageRenderer.Area(box.left / f, box.top / f, box.right / f, box.bottom / f)
        val strict = grow(page.pixels, page.width, page.height, seed, background)
        // Ascent's tolerant strip probe is used when strict colour-continuity growth cannot
        // safely follow a noisy/anti-aliased balloon edge. It is not an inpainting operation.
        val ascent = expandAscent(
            page.pixels,
            page.width,
            page.height,
            seed,
            background,
            min(seed.right - seed.left, seed.bottom - seed.top),
        )
        // The strict connected-colour boundary is the safer result whenever it exists.
        // The tolerant Ascent probe is a fallback for antialias/noise cases where strict growth
        // cannot proceed; choosing whichever rectangle is larger can cross into a neighbouring
        // balloon with a similar fill colour and erase artwork outside the source caption.
        val grown = strict ?: ascent ?: return null
        val maxArea = page.width.toLong() * page.height * MAX_PAGE_SHARE
        if (area(grown) > maxArea) {
            return strict?.let {
                PageRenderer.Area(it.left * f, it.top * f, it.right * f, it.bottom * f)
            }
        }
        return PageRenderer.Area(grown.left * f, grown.top * f, grown.right * f, grown.bottom * f)
    }

    /**
     * Ascent v1.0.30's fallback balloon-boundary expansion (decompiled m38272L1/m38275M1).
     * It probes each newly added strip every 2 px, accepts at most 2% of samples whose summed
     * RGB distance from the sampled fill exceeds 60, and stops at the first failed edge.
     *
     * [limit] is the Ascent expansion unit: horizontal reach is 2x and vertical reach is 1x.
     * Coordinates are in the same pixel space as [pixels].
     */
    internal fun expandAscent(
        pixels: IntArray,
        width: Int,
        height: Int,
        box: PageRenderer.Area,
        background: Int,
        limit: Int,
    ): PageRenderer.Area? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null
        val unit = limit.coerceAtLeast(1)
        val step = max(2, unit / 8)
        var left = box.left.coerceIn(0, width)
        var top = box.top.coerceIn(0, height)
        var right = box.right.coerceIn(0, width)
        var bottom = box.bottom.coerceIn(0, height)
        if (right <= left || bottom <= top) return null

        fun stripMatches(x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
            val l = x0.coerceIn(0, width)
            val t = y0.coerceIn(0, height)
            val r = x1.coerceIn(0, width)
            val b = y1.coerceIn(0, height)
            if (r <= l || b <= t) return false
            var samples = 0
            var outliers = 0
            var y = t
            while (y < b) {
                var x = l
                while (x < r) {
                    val pixel = pixels[y * width + x]
                    val distance =
                        kotlin.math.abs(((pixel shr 16) and 0xFF) - ((background shr 16) and 0xFF)) +
                            kotlin.math.abs(((pixel shr 8) and 0xFF) - ((background shr 8) and 0xFF)) +
                            kotlin.math.abs((pixel and 0xFF) - (background and 0xFF))
                    if (distance > 60) outliers++
                    samples++
                    x += 2
                }
                y += 2
            }
            return samples > 0 && outliers <= samples * 0.02f
        }

        var moved = 0
        val horizontalReach = unit * 2
        while (moved < horizontalReach) {
            val next = (left - step).coerceAtLeast(0)
            if (!stripMatches(next, top, left, bottom)) break
            left = next
            moved += step
        }
        moved = 0
        while (moved < horizontalReach) {
            val next = (right + step).coerceAtMost(width)
            if (!stripMatches(right, top, next, bottom)) break
            right = next
            moved += step
        }
        moved = 0
        while (moved < unit) {
            val next = (top - step).coerceAtLeast(0)
            if (!stripMatches(left, next, right, top)) break
            top = next
            moved += step
        }
        moved = 0
        while (moved < unit) {
            val next = (bottom + step).coerceAtMost(height)
            if (!stripMatches(left, bottom, right, next)) break
            bottom = next
            moved += step
        }
        return PageRenderer.Area(left, top, right, bottom)
    }

    fun grow(pixels: IntArray, width: Int, height: Int, box: PageRenderer.Area, background: Int): PageRenderer.Area? {
        val boxWidth = box.right - box.left
        val boxHeight = box.bottom - box.top
        if (boxWidth < 2 || boxHeight < 2) return null
        val maxWidth = max(boxWidth * 5 / 2, boxHeight)
        val maxHeight = boxHeight * 2

        // The lettering itself is not background: start from the box and test only what is added.
        var left = box.left.coerceIn(0, width)
        var top = box.top.coerceIn(0, height)
        var right = box.right.coerceIn(0, width)
        var bottom = box.bottom.coerceIn(0, height)
        fun clearColumn(x: Int) = x in 0 until width && (top until bottom).all { similar(pixels[it * width + x], background) }
        fun clearRow(y: Int) = y in 0 until height && (left until right).all { similar(pixels[y * width + it], background) }

        // Shrink a box whose margin already pokes through the outline.
        var shrinks = min(boxWidth, boxHeight) / 5
        while (shrinks-- > 0 && !(clearColumn(left) && clearColumn(right - 1) && clearRow(top) && clearRow(bottom - 1))) {
            left++
            top++
            right--
            bottom--
        }
        if (!(clearColumn(left) && clearColumn(right - 1) && clearRow(top) && clearRow(bottom - 1))) return null

        var growing = true
        while (growing) {
            growing = false
            if (right - left < maxWidth && clearColumn(left - 1)) {
                left--
                growing = true
            }
            if (right - left < maxWidth && clearColumn(right)) {
                right++
                growing = true
            }
            if (bottom - top < maxHeight && clearRow(top - 1)) {
                top--
                growing = true
            }
            if (bottom - top < maxHeight && clearRow(bottom)) {
                bottom++
                growing = true
            }
        }
        return PageRenderer.Area(left, top, right, bottom)
    }

    private fun area(box: PageRenderer.Area): Long =
        (box.right - box.left).coerceAtLeast(0).toLong() * (box.bottom - box.top).coerceAtLeast(0)

    private fun similar(pixel: Int, background: Int): Boolean {
        val r = ((pixel shr 16) and 0xFF) - ((background shr 16) and 0xFF)
        val g = ((pixel shr 8) and 0xFF) - ((background shr 8) and 0xFF)
        val b = (pixel and 0xFF) - (background and 0xFF)
        return r * r + g * g + b * b <= TOLERANCE
    }

    /**
     * Columns standing tightly side by side with level tops are one sentence, whether or not a bubble
     * outline was found around them. Returns their indexes grouped, right to left.
     */
    fun tightColumns(boxes: List<PageRenderer.Area>, isColumn: List<Boolean>): List<List<Int>> {
        val parent = IntArray(boxes.size) { it }
        fun root(i: Int): Int = if (parent[i] == i) i else root(parent[i]).also { parent[i] = it }
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                if (!isColumn[i] || !isColumn[j]) continue
                val a = boxes[i]
                val b = boxes[j]
                val narrow = min(a.right - a.left, b.right - b.left)
                val gap = max(a.left, b.left) - min(a.right, b.right)
                val overlap = min(a.bottom, b.bottom) - max(a.top, b.top)
                if (gap <= narrow * 0.6f && overlap > 0 && kotlin.math.abs(a.top - b.top) <= narrow * 1.5f) {
                    parent[root(i)] = root(j)
                }
            }
        }
        return boxes.indices.groupBy(::root).values.map { group -> group.sortedByDescending { boxes[it].left + boxes[it].right } }
    }

    // KMK -->

    /**
     * Texts of one hand selection that stand apart, each its own group: two boxes stay together only while the
     * space between them is no more than the smaller of their line thicknesses [lines].
     */
    fun apart(boxes: List<PageRenderer.Area>, lines: List<Int>): List<List<Int>> {
        val parent = IntArray(boxes.size) { it }
        fun root(i: Int): Int = if (parent[i] == i) i else root(parent[i]).also { parent[i] = it }
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                val a = boxes[i]
                val b = boxes[j]
                val reach = min(lines[i], lines[j])
                val across = max(a.left, b.left) - min(a.right, b.right)
                val down = max(a.top, b.top) - min(a.bottom, b.bottom)
                if (across <= reach && down <= reach) parent[root(j)] = root(i)
            }
        }
        return boxes.indices.groupBy(::root).values.toList()
    }
    // KMK <--

    /** Indexes of [boxes] that share a caption, each group in vertical reading order. */
    fun group(boxes: List<PageRenderer.Area>, regions: List<PageRenderer.Area?>): List<List<Int>> {
        val groups = ArrayList<MutableList<Int>>()
        for (index in boxes.indices) {
            val region = regions[index]
            val target = region?.let {
                groups.firstOrNull { group -> regions[group.first()]?.let { other -> samePlace(region, other) } == true }
            }
            if (target == null) groups.add(mutableListOf(index)) else target.add(index)
        }
        return groups.map { readingOrder(it, boxes) }
    }

    private fun samePlace(a: PageRenderer.Area, b: PageRenderer.Area): Boolean {
        val width = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0).toLong()
        val height = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0).toLong()
        val larger = max(
            (a.right - a.left).toLong() * (a.bottom - a.top),
            (b.right - b.left).toLong() * (b.bottom - b.top),
        )
        return width * height >= larger * 0.8
    }

    /** Rows of columns from the top, right to left within a row. */
    private fun readingOrder(indexes: List<Int>, boxes: List<PageRenderer.Area>): List<Int> {
        val bands = ArrayList<MutableList<Int>>()
        var bandBottom = 0
        for (index in indexes.sortedBy { boxes[it].top }) {
            if (bands.isEmpty() || boxes[index].top >= bandBottom) {
                bands.add(mutableListOf(index))
                bandBottom = boxes[index].bottom
            } else {
                bands.last().add(index)
                bandBottom = max(bandBottom, boxes[index].bottom)
            }
        }
        return bands.flatMap { band -> band.sortedByDescending { boxes[it].left + boxes[it].right } }
    }
}
// KMK <--
