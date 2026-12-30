package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Exact source helpers used by trb.invoke(), recovered from syo.smali
 * (Chromium build chromium-ChromePublic.aab-stable-805903978).
 */
internal object AscentSyoColorSelector {

    /** syo.b(II): absolute RGB Manhattan distance; alpha is ignored. */
    fun rgbDistance(first: Int, second: Int): Int =
        kotlin.math.abs(((first ushr 16) and 0xff) - ((second ushr 16) and 0xff)) +
            kotlin.math.abs(((first ushr 8) and 0xff) - ((second ushr 8) and 0xff)) +
            kotlin.math.abs((first and 0xff) - (second and 0xff))

    /**
     * syo.c([I,List<Integer>): integer mean of exactly the supplied flattened pixel indexes.
     * Empty candidates return null; channel division truncates toward zero and the source forces
     * the resulting colour opaque.
     */
    fun averageCandidateColor(pixels: IntArray, candidates: List<Int>): Int? {
        if (candidates.isEmpty()) return null

        var red = 0L
        var green = 0L
        var blue = 0L
        for (index in candidates) {
            val color = pixels[index]
            red += (color ushr 16) and 0xff
            green += (color ushr 8) and 0xff
            blue += color and 0xff
        }

        val count = candidates.size.toLong()
        return ColorChannels.opaque(
            red = (red / count).toInt(),
            green = (green / count).toInt(),
            blue = (blue / count).toInt(),
        )
    }

    /**
     * syo.a(III): visit neighbors in source row-major order, excluding the center and image
     * exterior. A callback keeps the same source ordering without allocating one list per pixel.
     */
    inline fun forEachNeighbor(
        index: Int,
        width: Int,
        height: Int,
        action: (Int) -> Unit,
    ) {
        require(width > 0 && height > 0) { "Image dimensions must be positive" }
        require(index in 0 until Math.multiplyExact(width, height)) { "Pixel index is outside the image" }

        val row = index / width
        val column = index % width
        for (dy in -1..1) {
            val y = row + dy
            if (y !in 0 until height) continue
            val rowOffset = y * width
            for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val x = column + dx
                if (x in 0 until width) action(rowOffset + x)
            }
        }
    }

    private object ColorChannels {
        fun opaque(red: Int, green: Int, blue: Int): Int =
            (0xff shl 24) or (red shl 16) or (green shl 8) or blue
    }
}
