package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.ceil

/**
 * Port of Ascent a5p.m238d() and a5p.m242k().
 *
 * A page is split only when height > width * 4. The slice count is
 * max(ceil(height / (width * 2.5)), 2). Slice boundaries are mapped
 * proportionally to the page height and rounded down to even rows.
 */
internal object AscentTallPagePlanner {

    data class Slice(
        val index: Int,
        val top: Int,
        val bottom: Int,
    ) {
        val height: Int get() = bottom - top
    }

    fun sliceCount(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        if (height.toLong() <= width.toLong() * 4L) return 1

        return ceil(height / (width * 2.5)).toInt().coerceAtLeast(2)
    }

    fun plan(width: Int, height: Int): List<Slice> {
        val count = sliceCount(width, height)
        if (count <= 0) return emptyList()

        return buildList(count) {
            for (index in 0 until count) {
                val top = boundary(height, index, count)
                val bottom = boundary(height, index + 1, count)
                if (bottom > top) {
                    add(Slice(index, top, bottom))
                }
            }
        }
    }

    private fun boundary(height: Int, index: Int, count: Int): Int {
        if (index <= 0) return 0
        if (index >= count) return height
        val proportional = (height.toLong() * index / count).toInt()
        return proportional - (proportional and 1)
    }
}
