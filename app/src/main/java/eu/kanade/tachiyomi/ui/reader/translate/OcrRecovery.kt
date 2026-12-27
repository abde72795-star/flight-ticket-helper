package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// KMK -->
/**
 * Finds regions the first reading left out and plans how to read them again. The reading mode sets the effort:
 * resolution, number of attempts, region count and which models are tried, not just a confidence threshold.
 * Regions are small crops, never whole pages.
 */
internal object OcrRecovery {
    class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2
        val centerY get() = (top + bottom) / 2
        val size get() = min(width, height)
    }

    /**
     * The effort of one mode.
     *
     * @param maxRegions regions read again at most
     * @param attempts readings of one region at most
     * @param enlarge the first enlargement; each next attempt enlarges more
     * @param latinModel a second, Latin model may be tried
     * @param secondEngine another engine reads the region too and the better reading wins
     * @param timeMs the most time one page spends on recovery, so a page is never held back for long
     */
    class Budget(
        val maxRegions: Int,
        val attempts: Int,
        val enlarge: Float,
        val latinModel: Boolean,
        val secondEngine: Boolean,
        val timeMs: Long,
    )

    const val MAX_ENLARGE = 6f
    const val MAX_MISSING = 32
    private const val ATTEMPT_STEP = 0.5f
    private const val MIN_SHARE = 0.25f
    private const val MIN_VERTICAL_OVERLAP = 0.45f
    private const val MAX_LINE_HEIGHT_RATIO = 2.2f
    private const val MAX_VERTICAL_LINE_GAP = 1.4f
    private const val LINE_MIN_LENGTH = 100
    private const val LINE_MAX_THICKNESS = 80

    /** Fast keeps only a light recovery; balanced adds a Latin model; accurate compares two engines. */
    fun budgetFor(level: Int): Budget = when {
        level <= 0 -> Budget(8, 1, 2.5f, latinModel = false, secondEngine = false, timeMs = 1_500L)
        level == 1 -> Budget(12, 2, 3f, latinModel = true, secondEngine = false, timeMs = 4_000L)
        else -> Budget(16, 3, 3.5f, latinModel = true, secondEngine = true, timeMs = 5_000L)
    }

    /**
     * The candidates with no acceptable reading: no read line has its centre inside, and none shares a quarter of
     * the smaller box with it. Order is kept, so the topmost are read again first.
     */
    fun unresolved(candidates: List<Area>, read: List<Area>): List<Area> = candidates.filter { candidate ->
        read.none { line ->
            (line.centerX in candidate.left until candidate.right && line.centerY in candidate.top until candidate.bottom) ||
                shares(candidate, line)
        }
    }

    /** Long and thin, across or down: a line of lettering. Squarish boxes left unread are art or sound effects. */
    fun looksLikeLine(area: Area): Boolean {
        val length = max(area.width, area.height)
        return length >= LINE_MIN_LENGTH && area.size <= LINE_MAX_THICKNESS && length >= area.size * 2
    }

    /** A detector pass is complete only when it found candidates and every candidate has a reading. */
    fun isComplete(candidates: List<Area>, read: List<Area>): Boolean =
        candidates.isNotEmpty() && unresolved(candidates, read).isEmpty()

    /**
     * Merge vertically stacked detector lines into one retry crop. Horizontal-only neighbours
     * remain separate so two adjacent bubbles are never fused by recovery.
     */
    fun groupVerticalLines(areas: List<Area>): List<Area> {
        val boxes = areas.filter { it.width >= 3 && it.height >= 3 }
            .sortedWith(compareBy({ it.top }, { it.left }, { it.bottom }, { it.right }))
        if (boxes.size < 2) return boxes

        val parent = IntArray(boxes.size) { it }
        fun find(index: Int): Int {
            var current = index
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                val first = boxes[i]
                val second = boxes[j]
                val overlapX = min(first.right, second.right) - max(first.left, second.left)
                val overlapShare = overlapX.toFloat() / min(first.width, second.width).coerceAtLeast(1)
                val verticalGap = max(0, max(first.top, second.top) - min(first.bottom, second.bottom))
                val shortHeight = min(first.height, second.height).coerceAtLeast(1)
                val heightRatio = max(first.height, second.height).toFloat() / shortHeight
                if (
                    overlapShare >= MIN_VERTICAL_OVERLAP &&
                    heightRatio <= MAX_LINE_HEIGHT_RATIO &&
                    verticalGap <= shortHeight * MAX_VERTICAL_LINE_GAP
                ) {
                    parent[find(i)] = find(j)
                }
            }
        }
        return boxes.indices.groupBy(::find).values.map { indexes ->
            val members = indexes.map(boxes::get)
            Area(
                members.minOf { it.left },
                members.minOf { it.top },
                members.maxOf { it.right },
                members.maxOf { it.bottom },
            )
        }.sortedWith(compareBy({ it.top }, { it.left }))
    }

    /**
     * Every [missing] region (up to [MAX_MISSING]: an unread balloon is never dropped for the mode's budget), then
     * [suspect] ones while the budget has room, without repeats.
     */
    fun plan(missing: List<Area>, suspect: List<Area>, budget: Budget): List<Area> {
        val all = ArrayList<Area>()
        fun add(area: Area, limit: Int) {
            if (all.size >= limit || area.width <= 0 || area.height <= 0) return
            if (all.none { sameRegion(it, area) }) all += area
        }
        missing.forEach { add(it, MAX_MISSING) }
        suspect.forEach { add(it, budget.maxRegions) }
        return all
    }

    /**
     * Puts the lines of a second reading among the [current] ones. [old] are the current lines of the region;
     * they give way only when the new reading is [better]. A new line over a place nothing holds is always added,
     * even when the crop's margin touches a neighbour; one that repeats a held place is skipped, unless it also
     * covers a [missing] place that the held lines do not.
     */
    fun <T> mergeRecovered(
        current: List<T>,
        old: List<T>,
        best: List<T>,
        better: Boolean,
        missing: List<Area>,
        area: (T) -> Area,
    ): List<T> {
        val result = ArrayList(if (better) current.filterNot { it in old } else current)
        for (line in best) {
            val box = area(line)
            val repeated = result.filter { samePlace(area(it), box) }
            if (repeated.isEmpty()) {
                result += line
                continue
            }
            val fills = missing.any { gap -> shares(gap, box) && repeated.none { shares(gap, area(it)) } }
            val holdsAll = repeated.all { samePlace(box, area(it)) && box.width * box.height >= area(it).width * area(it).height }
            if (fills && holdsAll) {
                result.removeAll(repeated.toSet())
                result += line
            }
        }
        return result
    }

    /** At least half of the smaller box is shared. */
    private fun samePlace(a: Area, b: Area): Boolean {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (w <= 0 || h <= 0) return false
        val smaller = min(a.width.toLong() * a.height, b.width.toLong() * b.height)
        return w.toLong() * h * 2 >= smaller
    }

    /** The crop read for [area]: a margin of half its short side (8..40 px), inside the page. */
    fun cropFor(area: Area, pageWidth: Int, pageHeight: Int): Area {
        val margin = (area.size / 2).coerceIn(8, 40)
        return Area(
            max(0, area.left - margin),
            max(0, area.top - margin),
            min(pageWidth, area.right + margin),
            min(pageHeight, area.bottom + margin),
        )
    }

    /** The enlargement of attempt [attempt] (from 0) for a crop, within the pixel budget of one read. */
    fun scaleFor(crop: Area, budget: Budget, attempt: Int, maxPixels: Long): Float {
        val wanted = (budget.enlarge + ATTEMPT_STEP * attempt).coerceAtMost(MAX_ENLARGE)
        val pixels = max(1L, crop.width.toLong() * crop.height)
        val allowed = sqrt(maxPixels.toDouble() / pixels).toFloat()
        return min(wanted, allowed).coerceAtLeast(1f)
    }

    private fun shares(a: Area, b: Area): Boolean {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (w <= 0 || h <= 0) return false
        val shared = w.toLong() * h
        val smaller = min(a.width.toLong() * a.height, b.width.toLong() * b.height)
        return smaller > 0 && shared >= smaller * MIN_SHARE
    }

    private fun sameRegion(a: Area, b: Area) = shares(a, b) && shares(b, a)
}
// KMK <--
