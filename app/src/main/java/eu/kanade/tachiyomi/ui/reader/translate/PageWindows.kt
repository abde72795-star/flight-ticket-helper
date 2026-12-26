package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Reading a page window by window, the way a hand-drawn selection is read: a band of the page is cut out with
 * margin, enlarged and read alone, so small or faint lettering gets larger for the detector.
 *
 * Windows are bands across the whole width, never side by side, so a line of text is never cut in two. Each band
 * reads a little beyond its core (the margin is wider than any line is tall), and a line belongs to the window
 * whose core holds its centre: every line is read whole in exactly one window.
 */
internal object PageWindows {
    const val CORE_HEIGHT = 560
    const val MARGIN = 80

    /** The width a window is enlarged towards, and the most it is enlarged. */
    const val TARGET_SIDE = 1400f
    const val MAX_ENLARGE = 2f

    /** Below this enlargement a window shows the detector nothing new. */
    const val MIN_ENLARGE = 1.15f

    /** A longer page (a webtoon strip) is left to the strip reading. */
    const val MAX_WINDOWS = 10

    /** A line read this surely is added when no line of the first reading covers it. */
    const val ADD_CONFIDENCE = 0.40f

    /** At most this many windows are read again when they are picked by what the first reading missed. */
    const val GAP_WINDOWS = 4

    class Window(val area: Rect, val core: Rect)

    fun plan(width: Int, height: Int): List<Window> {
        if (width <= 0 || height <= 0) return emptyList()
        val windows = ArrayList<Window>()
        var top = 0
        while (top < height) {
            var bottom = min(height, top + CORE_HEIGHT)
            // A short tail joins the window before it.
            if (height - bottom < CORE_HEIGHT / 3) bottom = height
            windows += Window(
                Rect(0, max(0, top - MARGIN), width, min(height, bottom + MARGIN)),
                Rect(0, top, width, bottom),
            )
            top = bottom
        }
        return windows
    }

    /**
     * The windows worth an enlarged reading: those whose core holds lettering left unread ([unreadRows] are the
     * centre rows of such places), most misses first, then nearest to [focusRow]. With [everyWindow] the rest
     * follow in the same order.
     */
    fun select(
        windows: List<Window>,
        unreadRows: List<Int>,
        focusRow: Int?,
        limit: Int,
        everyWindow: Boolean = false,
    ): List<Window> = windows
        .map { window -> window to unreadRows.count { it >= window.core.top && it < window.core.bottom } }
        .filter { (_, misses) -> everyWindow || misses > 0 }
        .sortedWith(
            compareByDescending<Pair<Window, Int>> { it.second }
                .thenBy { (window, _) -> focusRow?.let { abs((window.core.top + window.core.bottom) / 2 - it) } ?: 0 }
                .thenBy { it.first.core.top },
        )
        .take(limit.coerceAtLeast(0))
        .map { it.first }

    /** The enlargement of a window, within the pixel budget of one read. */
    fun factor(areaWidth: Int, areaHeight: Int, budgetPixels: Long): Float {
        val wanted = (TARGET_SIDE / max(areaWidth, areaHeight)).coerceIn(1f, MAX_ENLARGE)
        val budget = sqrt(budgetPixels.toDouble() / (areaWidth.toLong() * areaHeight)).toFloat()
        return min(wanted, budget).coerceAtLeast(0.05f)
    }

    /** Lines of [extra] that no line of [base] covers are added; the rest of [extra] only repeats [base]. */
    fun addMissed(base: List<TextBlock>, extra: List<TextBlock>): List<TextBlock> {
        val added = extra.filter { line ->
            val confidence = line.confidence
            line.text.isNotBlank() && (confidence == null || confidence >= ADD_CONFIDENCE) &&
                base.none { overlaps(it.box, line.box) }
        }
        if (added.isEmpty()) return base
        return PaddleOcrMath.orderBlocks(base + added)
    }

    /**
     * Merge fallback OCR with already-streamed regions. Geometry alone determines duplicates;
     * low-confidence and short new lines are retained for the normal downstream quality gate.
     */
    fun addUnseen(base: List<TextBlock>, extra: List<TextBlock>): List<TextBlock> {
        val added = extra.filter { line ->
            line.text.isNotBlank() && base.none { overlaps(it.box, line.box) }
        }
        if (added.isEmpty()) return base
        return PaddleOcrMath.orderBlocks(base + added)
    }

    /** Whether the boxes share at least a third of the smaller one. */
    fun overlaps(a: Rect, b: Rect): Boolean {
        val shared = Rect(a)
        if (!shared.intersect(b)) return false
        val area = shared.width().toLong() * shared.height()
        val smaller = min(a.width().toLong() * a.height(), b.width().toLong() * b.height())
        return smaller > 0 && area * 3 >= smaller
    }
}
// KMK <--
