package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// KMK -->
/**
 * Region-first reading: the quick detector only says where lettering is; this joins its line boxes into
 * text regions (a bubble, a caption, a paragraph) that OCR then reads one by one, cropped and enlarged,
 * the way a hand-drawn selection is read.
 */
internal object RegionPlanner {
    /**
     * Chooses the largest useful crop scale without exceeding the device's per-region pixel budget.
     *
     * targetMaxSide is a soft detail ceiling; maxEnlarge prevents extreme upscaling of tiny crops.
     * The memory budget remains the hard limit on the output OCR bitmap.
     */
    fun scaleFactor(
        width: Int,
        height: Int,
        pixelBudget: Long,
        targetMaxSide: Float = 5000f,
        maxEnlarge: Float = 3f,
    ): Float {
        require(width > 0 && height > 0 && pixelBudget > 0L)
        require(targetMaxSide > 0f && maxEnlarge > 0f)

        val area = width.toLong() * height.toLong()
        // Leave a small rounding margin because the caller rounds scaled bitmap dimensions to integers.
        val desiredScale = min(targetMaxSide / max(width, height).toFloat(), maxEnlarge)
        val budgetScale = sqrt(pixelBudget.toDouble() / area).toFloat()
        // Apply a rounding margin only when the memory budget is the active constraint.
        val safeBudgetScale = if (budgetScale <= desiredScale) budgetScale * 0.999f else budgetScale
        return min(desiredScale, safeBudgetScale).coerceAtLeast(0.05f)
    }

    /** Lines whose gap is within this many line heights belong to the same region. */
    private const val LINE_GAP = 0.9f

    /** Words of one line: horizontal gap within this many line heights. */
    private const val WORD_GAP = 0.8f

    /** Room left around a region so no letter is cut, in line heights. */
    private const val PAD = 0.45f
    private const val MIN_PAD = 6

    /** Fragments smaller than this (both sides) are noise, not letters. */
    private const val MIN_SIDE = 3

    /** Smaller detector boxes are specks of art, not lettering. */
    private const val MIN_TEXT_SIDE = 11

    /** Centred lines of one size this many line heights apart are read together, with what lies between them. */
    private const val BRIDGE_GAP = 5f
    private const val BRIDGE_RATIO = 1.3f

    fun isTextSized(box: Rect): Boolean = min(box.width(), box.height()) >= MIN_TEXT_SIDE

    /** Removes near-identical detector boxes returned by adjacent overlapping strips. */
    fun deduplicateBoxes(lines: List<Rect>): List<Rect> {
        val unique = ArrayList<Rect>()
        val ordered = lines.filter { it.width() > 0 && it.height() > 0 }
            .sortedWith(compareBy({ it.top }, { it.left }, { it.bottom }, { it.right }))
        for (candidate in ordered) {
            val duplicate = unique.firstOrNull { existing ->
                val left = max(existing.left, candidate.left)
                val top = max(existing.top, candidate.top)
                val right = min(existing.right, candidate.right)
                val bottom = min(existing.bottom, candidate.bottom)
                val intersection = (right - left).coerceAtLeast(0).toLong() *
                    (bottom - top).coerceAtLeast(0).toLong()
                val smaller = min(
                    existing.width().toLong() * existing.height(),
                    candidate.width().toLong() * candidate.height(),
                )
                smaller > 0L && intersection.toDouble() / smaller.toDouble() >= 0.85
            }
            if (duplicate == null) unique += Rect(candidate) else duplicate.union(candidate)
        }
        return unique.sortedWith(compareBy({ it.top }, { it.left }))
    }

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
        // The detector can miss the middle lines of a bubble; its first and last must not be read apart.
        val bridged = overlapX > 0 && ratio <= BRIDGE_RATIO && verticalGap <= size * BRIDGE_GAP &&
            a.width() > a.height() && b.width() > b.height() && abs(a.centerX() - b.centerX()) <= size
        return when {
            bridged -> true
            // Stacked lines of one paragraph: they share some width and sit close.
            overlapX > 0 && verticalGap <= size * LINE_GAP -> true
            // Words or columns side by side on the same line.
            overlapY > 0 && horizontalGap <= size * WORD_GAP -> true
            else -> false
        }
    }
}
// KMK <--
