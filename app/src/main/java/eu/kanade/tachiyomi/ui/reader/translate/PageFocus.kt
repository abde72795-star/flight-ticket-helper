package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.RectF
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

// KMK -->
/**
 * Where the reader is looking on the page, as fractions of the image. It is asked between the strips of a tall page,
 * so reading can start where the reader is and follow them when they scroll.
 */
internal class PageFocus(val area: suspend () -> RectF?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PageFocus>
}

/** The order in which the strips of a tall page are read, and which lines of a half-read page can be trusted. */
internal object StripOrder {
    /** How many strips of [strip] rows (the last may be shorter; each read with [overlap] more) cover [height]. */
    fun count(height: Int, strip: Int, overlap: Int): Int {
        var count = 1
        while ((count - 1) * strip + strip + overlap < height) count++
        return count
    }

    /** The strip holding row [row]. */
    fun stripAt(row: Int, strip: Int, count: Int): Int = (row / strip).coerceIn(0, count - 1)

    /**
     * The next strip to read: the first unread one at or below [from] (the strip the reader is on, 0 without one),
     * else the first unread one above it. [except] is the strip being read now. -1 when none is left.
     */
    fun next(done: BooleanArray, except: Int, from: Int): Int {
        val start = from.coerceIn(0, maxOf(0, done.size - 1))
        for (i in start until done.size) if (!done[i] && i != except) return i
        for (i in 0 until start) if (!done[i] && i != except) return i
        return -1
    }

    /**
     * Whether a line in strip [strip]'s neighbourhood is safe to translate: one near the edge of an unread strip may
     * be the half of a balloon. The bottom edge of the lowest strip read is the reading's own front, not checked here.
     */
    fun settled(
        top: Int,
        bottom: Int,
        centerY: Int,
        done: BooleanArray,
        stripHeight: Int,
        guard: Int,
    ): Boolean {
        val s = stripAt(centerY, stripHeight, done.size)
        val highest = done.lastIndexOf(true)
        val topOpen = s > 0 && !done[s - 1] && top < s * stripHeight + guard
        val bottomOpen = s < highest && !done[s + 1] && bottom > (s + 1) * stripHeight - guard
        return !topOpen && !bottomOpen
    }
}
// KMK <--
