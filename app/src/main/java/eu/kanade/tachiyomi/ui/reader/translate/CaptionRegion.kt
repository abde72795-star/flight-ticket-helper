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

    class Page(val pixels: IntArray, val width: Int, val height: Int, val factor: Int)

    fun page(bitmap: Bitmap): Page {
        val factor = max(1, bitmap.width / WORK_WIDTH)
        val width = max(1, bitmap.width / factor)
        val height = max(1, bitmap.height / factor)
        val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        return Page(pixels, width, height, factor)
    }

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
        val f = page.factor
        val grown = grow(
            page.pixels,
            page.width,
            page.height,
            PageRenderer.Area(box.left / f, box.top / f, box.right / f, box.bottom / f),
            background,
        ) ?: return null
        return PageRenderer.Area(grown.left * f, grown.top * f, grown.right * f, grown.bottom * f)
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
