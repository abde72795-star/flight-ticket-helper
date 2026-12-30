package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlin.math.ceil

/**
 * Kotlin port of Ascent PageTranslation.ScreenDistance.
 */
internal object AscentScreenDistance {

    fun measure(halves: Int, shown: Boolean): Int =
        halves * 2 + if (shown) 0 else 1

    fun fromPageOffset(offset: Int): Int {
        val halves = if (offset >= 0) offset * 2 else (-offset * 2) - 1
        return measure(halves, shown = offset == 0)
    }

    fun fromScreenPosition(top: Float, bottom: Float, part: Float? = null): Int {
        val span = (bottom - top).coerceAtLeast(MIN_SPAN)
        val position = part ?: top.coerceIn(0f, 1f)
        val distance = when {
            position > bottom -> (position - bottom) / span
            position < top -> 1.5f * (top - position) / span
            else -> 0f
        }
        val halves = ceil(distance * 2f).toInt().coerceIn(0, MAX_HALVES)
        val shown = top >= 0f && top < 1f
        return measure(halves, shown)
    }

    private const val MIN_SPAN = 1.0e-4f
    private const val MAX_HALVES = 10_000
}
