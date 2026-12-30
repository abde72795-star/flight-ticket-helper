package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Kotlin port of Ascent h2k.m21911a/m21912b/m21913c.
 *
 * The source builds a monotonic convex hull from the run endpoints, tests every hull edge as
 * a candidate rectangle axis, and retains the minimum-area enclosing rectangle. The source's
 * g2k second field is the shorter rectangle side (not polygon area); that value is exposed as
 * [Rectangle.minimumSide] because b2k uses it for its three-pixel eligibility check.
 */
internal object AscentMinimumAreaRectangle {

    data class Point(val x: Int, val y: Int)

    data class Rectangle(
        /** Four corners in h2k.m21913c order, eight doubles: x0,y0,...,x3,y3. */
        val corners: DoubleArray,
        val minimumSide: Double,
        val area: Double,
    )

    fun find(points: List<Point>): Rectangle? {
        if (points.size < 3) return null

        val sorted = points.distinct().sortedWith(
            compareBy<Point> { it.x }.thenBy { it.y },
        )
        if (sorted.size < 3) return null

        val hull = convexHull(sorted)
        if (hull.size < 3) return null

        var bestArea = Double.MAX_VALUE
        var bestMinimumSide = 0.0
        var bestCorners: DoubleArray? = null

        for (index in hull.indices) {
            val start = hull[index]
            val end = hull[(index + 1) % hull.size]
            val deltaX = end.x.toDouble() - start.x.toDouble()
            val deltaY = end.y.toDouble() - start.y.toDouble()
            val edgeLength = hypot(deltaX, deltaY)
            if (edgeLength <= 0.0) continue

            val axisX = deltaX / edgeLength
            val axisY = deltaY / edgeLength
            val perpendicularX = -axisY
            val perpendicularY = axisX

            var minimumAlong = Double.MAX_VALUE
            var maximumAlong = -Double.MAX_VALUE
            var minimumAcross = Double.MAX_VALUE
            var maximumAcross = -Double.MAX_VALUE

            for (point in hull) {
                val x = point.x.toDouble()
                val y = point.y.toDouble()
                val along = x * axisX + y * axisY
                val across = x * perpendicularX + y * perpendicularY
                minimumAlong = min(minimumAlong, along)
                maximumAlong = max(maximumAlong, along)
                minimumAcross = min(minimumAcross, across)
                maximumAcross = max(maximumAcross, across)
            }

            val width = maximumAlong - minimumAlong
            val height = maximumAcross - minimumAcross
            val candidateArea = width * height
            if (!candidateArea.isFinite() || candidateArea >= bestArea) continue

            fun x(along: Double, across: Double): Double =
                axisX * along + perpendicularX * across

            fun y(along: Double, across: Double): Double =
                axisY * along + perpendicularY * across

            bestCorners = doubleArrayOf(
                x(minimumAlong, minimumAcross),
                y(minimumAlong, minimumAcross),
                x(maximumAlong, minimumAcross),
                y(maximumAlong, minimumAcross),
                x(maximumAlong, maximumAcross),
                y(maximumAlong, maximumAcross),
                x(minimumAlong, maximumAcross),
                y(minimumAlong, maximumAcross),
            )
            bestArea = candidateArea
            bestMinimumSide = min(width, height)
        }

        val corners = bestCorners ?: return null
        if (bestMinimumSide <= 0.0) return null
        return Rectangle(
            corners = corners,
            minimumSide = bestMinimumSide,
            area = bestArea,
        )
    }

    /**
     * Exact h2k.m21912b point order: stable ascending-X insertion sort, then choose the
     * upper/lower point from each left/right pair. Output is top-left, top-right,
     * bottom-right, bottom-left for ordinary reading-oriented rectangles.
     */
    fun orderCorners(corners: DoubleArray): DoubleArray {
        require(corners.size == 8) { "A quadrilateral must contain four x/y points" }

        val order = intArrayOf(0, 1, 2, 3)
        for (index in 1 until 4) {
            var cursor = index
            while (cursor > 0) {
                val current = order[cursor]
                val previous = order[cursor - 1]
                if (corners[current * 2] >= corners[previous * 2]) break
                order[cursor] = previous
                order[cursor - 1] = current
                cursor--
            }
        }

        val leftTop = if (
            corners[order[1] * 2 + 1] > corners[order[0] * 2 + 1]
        ) {
            0
        } else {
            1
        }
        val rightTop = if (
            corners[order[3] * 2 + 1] > corners[order[2] * 2 + 1]
        ) {
            2
        } else {
            3
        }

        val indices = intArrayOf(
            order[leftTop],
            order[rightTop],
            order[5 - rightTop],
            order[1 - leftTop],
        )
        return DoubleArray(8) { index ->
            corners[indices[index / 2] * 2 + index % 2]
        }
    }

    private fun convexHull(sorted: List<Point>): List<Point> {
        val lower = ArrayList<Point>(sorted.size)
        for (point in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), point) <= 0.0) {
                lower.removeAt(lower.lastIndex)
            }
            lower += point
        }

        val upper = ArrayList<Point>(sorted.size)
        for (point in sorted.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), point) <= 0.0) {
                upper.removeAt(upper.lastIndex)
            }
            upper += point
        }

        if (lower.size <= 1 || upper.size <= 1) return emptyList()
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        return lower + upper
    }

    private fun cross(first: Point, middle: Point, last: Point): Double {
        val firstX = middle.x.toDouble() - first.x.toDouble()
        val firstY = middle.y.toDouble() - first.y.toDouble()
        val secondX = last.x.toDouble() - first.x.toDouble()
        val secondY = last.y.toDouble() - first.y.toDouble()
        return firstX * secondY - secondX * firstY
    }
}

/** h2k contour input is the two inclusive endpoints of every probability-map run. */
internal object AscentH2kContourExtractor : AscentDetectorContourExtractor {

    const val MINIMUM_CONTOUR_SIDE = 3.0

    override fun extract(
        detection: AscentDetectorOcrPipeline.Detection,
    ): List<AscentDetectorContour> {
        val contours = ArrayList<AscentDetectorContour>(detection.components.size)
        for (component in detection.components) {
            val points = ArrayList<AscentMinimumAreaRectangle.Point>(component.runs.size * 2)
            component.runs.forEach { run ->
                points += AscentMinimumAreaRectangle.Point(run.startX, run.row)
                points += AscentMinimumAreaRectangle.Point(run.endX, run.row)
            }
            val rectangle = AscentMinimumAreaRectangle.find(points) ?: continue
            if (rectangle.minimumSide < MINIMUM_CONTOUR_SIDE) continue
            contours += AscentDetectorContour(
                corners = rectangle.corners,
                minimumSide = rectangle.minimumSide,
            )
        }
        return contours
    }
}
