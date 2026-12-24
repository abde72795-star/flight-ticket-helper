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
    private const val ATTEMPT_STEP = 0.5f
    private const val MIN_SHARE = 0.25f

    /** Fast keeps only a light recovery; balanced adds a Latin model; accurate compares two engines. */
    fun budgetFor(level: Int): Budget = when {
        level <= 0 -> Budget(3, 1, 2.5f, latinModel = false, secondEngine = false, timeMs = 1_000L)
        level == 1 -> Budget(8, 2, 3f, latinModel = true, secondEngine = false, timeMs = 2_500L)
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

    /** A detector pass is complete only when it found candidates and every candidate has a reading. */
    fun isComplete(candidates: List<Area>, read: List<Area>): Boolean =
        candidates.isNotEmpty() && unresolved(candidates, read).isEmpty()

    /** Every [suspect] region plus the [missing] ones, without repeats, within [budget]. */
    fun plan(missing: List<Area>, suspect: List<Area>, budget: Budget): List<Area> {
        val all = ArrayList<Area>()
        for (area in missing + suspect) {
            if (area.width <= 0 || area.height <= 0) continue
            if (all.none { sameRegion(it, area) }) all += area
        }
        return all.take(budget.maxRegions)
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
