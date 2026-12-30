package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlin.math.ceil

/**
 * Source-backed portion of Ascent a5p's page geometry.
 *
 * Mirrors a5p.d(byte[]) slice-count calculation and a5p.k(...) slice-boundary
 * calculation. Encoded-image format probing is kept separate because a5p.n()
 * delegates WebP parsing to another source helper that must also be ported.
 */
internal object AscentSliceGeometry {

    data class Slice(
        val index: Int,
        val count: Int,
        val key: String,
        val top: Int,
        val bottom: Int,
        val width: Int,
    ) {
        val height: Int get() = bottom - top
    }

    /** a5p.d(): only images taller than four times their width are divided. */
    fun sliceCount(width: Int, height: Int): Int {
        if (width <= 0 || height.toLong() <= width.toLong() * 4L) return 1
        return ceil(height / (width * 2.5f)).toInt().coerceAtLeast(2)
    }

    /**
     * a5p.k(): proportional boundaries are rounded down to an even y-coordinate.
     * The first and final boundaries remain exactly 0 and [height].
     */
    fun slice(
        width: Int,
        height: Int,
        key: String,
        index: Int,
        count: Int,
    ): Slice {
        require(width > 0) { "Image width must be positive" }
        require(height >= 0) { "Image height must not be negative" }
        require(count >= 1) { "Slice count must be positive" }

        val top = boundary(height, count, index)
        val bottom = boundary(height, count, index + 1)
        val sliceKey = if (count <= 1) key else "$key#$index/$count"

        return Slice(
            index = index,
            count = count,
            key = sliceKey,
            top = top,
            bottom = bottom,
            width = width,
        )
    }

    private fun boundary(height: Int, count: Int, boundaryIndex: Int): Int {
        if (boundaryIndex <= 0) return 0
        if (boundaryIndex >= count) return height

        val proportional = (height.toLong() * boundaryIndex / count).toInt()
        return proportional and -2
    }
}
