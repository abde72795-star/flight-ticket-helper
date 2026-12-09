package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Geometry of recognised text, kept from the OCR pass so later stages never read the image again
 * to find where and at what angle the text sits.
 *
 * Corners are 8 floats in image pixels: top-left, top-right, bottom-right, bottom-left of the text
 * in its own reading frame. Angles are degrees in image space (y down), so a positive angle is a
 * clockwise slope, the same convention as `Canvas.rotate`.
 *
 * Pure JVM code: no Android types, so it is unit tested off-device.
 */
internal object TextGeometry {

    /** Below this the text counts as horizontal. */
    const val MIN_TILT = 1f

    /** Steeper slopes are a layout (vertical columns), not a tilted line. */
    const val MAX_TILT = 60f

    /** Folds any direction into a credible tilt of a text line, or 0 when it is not one. */
    fun normaliseAngle(degrees: Double): Float {
        if (!degrees.isFinite()) return 0f
        var angle = degrees % 180.0
        if (angle > 90.0) angle -= 180.0
        if (angle <= -90.0) angle += 180.0
        val magnitude = abs(angle)
        return if (magnitude < MIN_TILT || magnitude > MAX_TILT) 0f else angle.toFloat()
    }

    fun rectCorners(left: Float, top: Float, right: Float, bottom: Float): List<Float> =
        listOf(left, top, right, top, right, bottom, left, bottom)

    /** Slope of the top edge (first corner to second corner). */
    fun angleOf(corners: List<Float>): Float {
        if (corners.size != 8) return 0f
        val dx = (corners[2] - corners[0]).toDouble()
        val dy = (corners[3] - corners[1]).toDouble()
        if (dx == 0.0 && dy == 0.0) return 0f
        return normaliseAngle(Math.toDegrees(atan2(dy, dx)))
    }

    /**
     * The rotated rectangle of a text line whose axis-aligned bounds are the given box, for engines that
     * report only bounds and an angle. Falls back to the box itself when the angle cannot fit it.
     */
    fun cornersFromBounds(left: Float, top: Float, right: Float, bottom: Float, angle: Float): List<Float> {
        val box = rectCorners(left, top, right, bottom)
        if (abs(angle) < MIN_TILT || abs(angle) >= 45f) return box
        val radians = Math.toRadians(abs(angle).toDouble())
        val c = cos(radians)
        val s = sin(radians)
        val width = (right - left).toDouble()
        val height = (bottom - top).toDouble()
        val denominator = c * c - s * s
        if (denominator <= 1e-6) return box
        val lineWidth = (width * c - height * s) / denominator
        val lineHeight = (height * c - width * s) / denominator
        if (lineWidth <= 1.0 || lineHeight <= 1.0) return box
        val cx = (left + right) / 2.0
        val cy = (top + bottom) / 2.0
        return centredRectangle(cx, cy, lineWidth, lineHeight, angle)
    }

    /** Corners of a [width] x [height] rectangle centred on ([cx], [cy]) and turned by [angle]. */
    fun centredRectangle(cx: Double, cy: Double, width: Double, height: Double, angle: Float): List<Float> {
        val radians = Math.toRadians(angle.toDouble())
        val c = cos(radians)
        val s = sin(radians)
        val hw = width / 2.0
        val hh = height / 2.0
        val local = listOf(-hw to -hh, hw to -hh, hw to hh, -hw to hh)
        return local.flatMap { (u, v) -> listOf((cx + u * c - v * s).toFloat(), (cy + u * s + v * c).toFloat()) }
    }

    /** Smallest rectangle turned by [angle] that contains every point of [points] (x, y pairs). */
    fun orientedBounds(points: List<Float>, angle: Float, grow: Float = 0f): List<Float> {
        require(points.size >= 2 && points.size % 2 == 0) { "Points must be x, y pairs" }
        val radians = Math.toRadians(angle.toDouble())
        val c = cos(radians)
        val s = sin(radians)
        var minU = Double.MAX_VALUE
        var maxU = -Double.MAX_VALUE
        var minV = Double.MAX_VALUE
        var maxV = -Double.MAX_VALUE
        for (i in points.indices step 2) {
            val x = points[i].toDouble()
            val y = points[i + 1].toDouble()
            val u = x * c + y * s
            val v = -x * s + y * c
            minU = min(minU, u)
            maxU = max(maxU, u)
            minV = min(minV, v)
            maxV = max(maxV, v)
        }
        minU -= grow
        minV -= grow
        maxU += grow
        maxV += grow
        val frame = listOf(minU to minV, maxU to minV, maxU to maxV, minU to maxV)
        return frame.flatMap { (u, v) -> listOf((u * c - v * s).toFloat(), (u * s + v * c).toFloat()) }
    }

    /** Width and height of the text in its own reading frame. */
    fun frameSize(corners: List<Float>): Pair<Float, Float> {
        if (corners.size != 8) return 0f to 0f
        fun distance(a: Int, b: Int): Float {
            val dx = corners[b * 2] - corners[a * 2]
            val dy = corners[b * 2 + 1] - corners[a * 2 + 1]
            return kotlin.math.sqrt(dx * dx + dy * dy)
        }
        return distance(0, 1) to distance(1, 2)
    }

    /** Axis-aligned bounds (left, top, right, bottom) of [corners]. */
    fun bounds(corners: List<Float>): FloatArray {
        val xs = corners.filterIndexed { i, _ -> i % 2 == 0 }
        val ys = corners.filterIndexed { i, _ -> i % 2 == 1 }
        return floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
    }

    fun offset(corners: List<Float>, dx: Float, dy: Float): List<Float> =
        corners.mapIndexed { i, value -> if (i % 2 == 0) value + dx else value + dy }

    fun scale(corners: List<Float>, factor: Float): List<Float> = corners.map { it * factor }

    /** Scales x and y separately; the slope of the text changes with an unequal scale. */
    fun scaleAngle(angle: Float, sx: Float, sy: Float): Float {
        if (angle == 0f) return 0f
        val radians = Math.toRadians(angle.toDouble())
        return normaliseAngle(Math.toDegrees(atan2(sin(radians) * sy, cos(radians) * sx)))
    }

    /**
     * One angle for several lines read as one block: their slopes weighted by line width. Lines that
     * disagree strongly have no shared tilt, so the block stays horizontal.
     */
    fun mergedAngle(angles: List<Float>, weights: List<Float>): Float {
        if (angles.isEmpty()) return 0f
        val total = weights.sum().takeIf { it > 0f } ?: return 0f
        val mean = angles.indices.sumOf { (angles[it] * weights[it]).toDouble() } / total
        if (angles.any { abs(it - mean) > 12.0 }) return 0f
        return normaliseAngle(mean)
    }

    /**
     * Principal direction of a set of pixels from their second moments, or 0 when the pixels are not
     * clearly longer in one direction (a single glyph, a blob).
     */
    fun principalAngle(n: Long, sumX: Double, sumY: Double, sumXX: Double, sumYY: Double, sumXY: Double): Float {
        if (n < 8) return 0f
        val mx = sumX / n
        val my = sumY / n
        val xx = sumXX / n - mx * mx
        val yy = sumYY / n - my * my
        val xy = sumXY / n - mx * my
        val trace = xx + yy
        val gap = kotlin.math.sqrt(((xx - yy) * (xx - yy)) / 4.0 + xy * xy)
        val major = trace / 2.0 + gap
        val minor = trace / 2.0 - gap
        if (minor <= 0.0 || major / minor < 4.0) return 0f
        return normaliseAngle(Math.toDegrees(0.5 * atan2(2.0 * xy, xx - yy)))
    }
}
// KMK <--
