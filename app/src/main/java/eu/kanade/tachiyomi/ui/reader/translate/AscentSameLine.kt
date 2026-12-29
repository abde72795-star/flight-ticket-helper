package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Whether two readings are of one line, after Ascent's woh (m38288S1). The upright boxes of two neighbouring
 * slanted lines overlap heavily, so tilted lines are compared along their own slope instead.
 */
internal object AscentSameLine {
    private const val TILTED_DEGREES = 3f
    private const val MAX_ANGLE_DIFFERENCE = 12f

    private class Line(val x: Float, val y: Float, val angle: Float, val width: Float, val height: Float)

    /** [upright] decides when neither line is tilted: each caller keeps its own overlap rule for those. */
    fun same(first: TextBlock, second: TextBlock, upright: () -> Boolean): Boolean {
        if (abs(first.angle) <= TILTED_DEGREES && abs(second.angle) <= TILTED_DEGREES) return upright()
        val a = lineOf(first)
        val b = lineOf(second)
        if (abs(a.angle - b.angle) > MAX_ANGLE_DIFFERENCE) return false
        val slope = Math.toRadians((a.angle + b.angle) / 2.0)
        val cos = cos(slope).toFloat()
        val sin = sin(slope).toFloat()
        val along = (b.x - a.x) * cos + (b.y - a.y) * sin
        val across = (b.y - a.y) * cos - (b.x - a.x) * sin
        if (abs(across) > min(a.height, b.height) * 0.5f) return false
        val shared = min(a.width / 2, along + b.width / 2) - max(-a.width / 2, along - b.width / 2)
        return shared * 2 >= min(a.width, b.width)
    }

    private fun lineOf(block: TextBlock): Line {
        val c = block.outline()
        return Line(
            x = (c[0] + c[2] + c[4] + c[6]) / 4,
            y = (c[1] + c[3] + c[5] + c[7]) / 4,
            angle = block.angle,
            width = (hypot(c[2] - c[0], c[3] - c[1]) + hypot(c[4] - c[6], c[5] - c[7])) / 2,
            height = (hypot(c[6] - c[0], c[7] - c[1]) + hypot(c[4] - c[2], c[5] - c[3])) / 2,
        )
    }
}
// KMK <--
