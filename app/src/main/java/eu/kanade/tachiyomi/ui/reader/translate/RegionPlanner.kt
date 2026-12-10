package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

// KMK -->
/**
 * Region-first reading: the quick detector only says where lettering is; this joins its line boxes into
 * text regions (a bubble, a caption, a paragraph) that OCR then reads one by one, cropped and enlarged,
 * the way a hand-drawn selection is read.
 */
internal object RegionPlanner {
    /** Lines whose gap is within this many line heights belong to the same region. */
    private const val LINE_GAP = 0.9f

    /** Words of one line: horizontal gap within this many line heights. */
    private const val WORD_GAP = 0.8f

    /** Room left around a region so no letter is cut, in line heights. */
    private const val PAD = 0.45f
    private const val MIN_PAD = 6

    /** Fragments smaller than this (both sides) are noise, not letters. */
    private const val MIN_SIDE = 5

    /**
     * Joins [lines] into padded regions inside a [width] x [height] page; padded regions that touch are
     * joined too, so every region can be read alone without reading a line twice.
     */
    fun regions(lines: List<Rect>, width: Int, height: Int): List<Rect> {
        val boxes = lines.filter { it.width() >= MIN_SIDE || it.height() >= MIN_SIDE }
        if (boxes.isEmpty()) return emptyList()
        val parent = IntArray(boxes.size) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                if (belongTogether(boxes[i], boxes[j])) parent[find(i)] = find(j)
            }
        }
        val groups = boxes.indices.groupBy(::find).values
        var padded = groups.map { members ->
            val area = Rect(boxes[members.first()])
            members.forEach { area.union(boxes[it]) }
            val lineSize = members.map { thickness(boxes[it]) }.sorted()[members.size / 2]
            val pad = max(MIN_PAD, (lineSize * PAD).toInt())
            Rect(
                (area.left - pad).coerceAtLeast(0),
                (area.top - pad).coerceAtLeast(0),
                (area.right + pad).coerceAtMost(width),
                (area.bottom + pad).coerceAtMost(height),
            )
        }
        // Padded regions that overlap are read as one.
        var changed = true
        while (changed) {
            changed = false
            val joined = ArrayList<Rect>()
            for (region in padded) {
                val hit = joined.firstOrNull { Rect.intersects(it, region) }
                if (hit != null) {
                    hit.union(region)
                    changed = true
                } else {
                    joined.add(Rect(region))
                }
            }
            padded = joined
        }
        return padded.sortedWith(compareBy({ it.top }, { it.left }))
    }

    /** Height of a horizontal line, width of a vertical column. */
    private fun thickness(box: Rect): Int = max(1, min(box.width(), box.height()))

    private fun belongTogether(a: Rect, b: Rect): Boolean {
        val size = min(thickness(a), thickness(b)).toFloat()
        val horizontalGap = max(0, max(a.left, b.left) - min(a.right, b.right))
        val verticalGap = max(0, max(a.top, b.top) - min(a.bottom, b.bottom))
        val overlapX = min(a.right, b.right) - max(a.left, b.left)
        val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
        // Lines of different sizes are different texts (a title above a paragraph stays apart only by gap).
        val ratio = max(thickness(a), thickness(b)).toFloat() / size
        if (ratio > 2.2f) return false
        return when {
            // Stacked lines of one paragraph: they share some width and sit close.
            overlapX > 0 && verticalGap <= size * LINE_GAP -> true
            // Words or columns side by side on the same line.
            overlapY > 0 && horizontalGap <= size * WORD_GAP -> true
            else -> false
        }
    }
}
// KMK <--
