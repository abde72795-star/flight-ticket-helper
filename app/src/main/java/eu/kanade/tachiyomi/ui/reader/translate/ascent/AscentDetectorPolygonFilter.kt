package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Source-derived candidate filtering from b2k.j().
 *
 * The contour generator (h2k.c/g2k) and corner-order normalizer (h2k.b) are injected because
 * their class bodies are missing from the committed diagnostic source tree. Everything after
 * receiving their four-corner polygon is implemented here: area gate, clipped polygon bounds,
 * signed-distance point inclusion, mean detector score gate, minimum adjusted side gate and
 * mapping back to source-image coordinates.
 */
internal object AscentDetectorPolygonFilter {

    const val MIN_POLYGON_AREA = 3.0
    const val MINIMUM_MEAN_SCORE = 0.4
    const val MINIMUM_ADJUSTED_SIDE = 5.0
    const val EDGE_TOLERANCE_PIXELS = 0.5

    data class Bounds(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    data class Candidate(
        val quadrilateral: IntArray,
        val bounds: Bounds,
        val meanScore: Double,
        val reportedArea: Double,
        val adjustedMinimumSide: Double,
    )

    fun filter(
        contourQuadrilateral: DoubleArray,
        contourArea: Double,
        probabilityMap: FloatArray,
        mapWidth: Int,
        mapHeight: Int,
        imageWidth: Int,
        imageHeight: Int,
        normalizeCorners: (DoubleArray) -> DoubleArray,
        acceptBounds: (Bounds) -> Boolean = { true },
    ): Candidate? {
        if (!contourArea.isFinite() || contourArea < MIN_POLYGON_AREA) return null
        if (
            mapWidth <= 0 ||
            mapHeight <= 0 ||
            imageWidth <= 0 ||
            imageHeight <= 0 ||
            probabilityMap.size.toLong() < mapWidth.toLong() * mapHeight
        ) {
            return null
        }

        val corners = normalizeCorners(contourQuadrilateral.copyOf())
        if (corners.size != 8 || corners.any { !it.isFinite() }) return null

        val polygonX = DoubleArray(4) { floor(corners[it * 2]) }
        val polygonY = DoubleArray(4) { floor(corners[it * 2 + 1]) }
        val left = floor(polygonX.minOrNull()!!).toInt().coerceIn(0, mapWidth - 1)
        val right = ceil(polygonX.maxOrNull()!!).toInt().coerceIn(0, mapWidth - 1)
        val top = floor(polygonY.minOrNull()!!).toInt().coerceIn(0, mapHeight - 1)
        val bottom = ceil(polygonY.maxOrNull()!!).toInt().coerceIn(0, mapHeight - 1)
        if (right < left || bottom < top) return null

        val signedArea = signedArea(polygonX, polygonY)
        if (abs(signedArea) < 1e-9) return null
        val orientation = if (signedArea >= 0.0) 1.0 else -1.0

        var totalScore = 0.0
        var includedPixels = 0
        for (y in top..bottom) {
            for (x in left..right) {
                if (!isInsideWithTolerance(x.toDouble(), y.toDouble(), polygonX, polygonY, orientation)) {
                    continue
                }
                totalScore += probabilityMap[y * mapWidth + x].toDouble()
                includedPixels++
            }
        }

        if (includedPixels == 0) return null
        val meanScore = totalScore / includedPixels
        if (meanScore < MINIMUM_MEAN_SCORE) return null

        val firstSide = hypot(
            corners[2] - corners[0],
            corners[3] - corners[1],
        )
        val secondSide = hypot(
            corners[6] - corners[0],
            corners[7] - corners[1],
        )
        if (firstSide <= 0.0 || secondSide <= 0.0) return null

        // b2k uses the 1.4 harmonic-side inset allowance before checking the 5-pixel minimum.
        val insetAllowance = firstSide * secondSide * 1.4 / (2.0 * (firstSide + secondSide))
        val adjustedMinimumSide = min(firstSide, secondSide) + 2.0 * insetAllowance
        if (adjustedMinimumSide < MINIMUM_ADJUSTED_SIDE) return null

        val outputCorners = IntArray(8)
        for (corner in 0 until 4) {
            val x = corners[corner * 2] * imageWidth.toDouble() / mapWidth.toDouble()
            val y = corners[corner * 2 + 1] * imageHeight.toDouble() / mapHeight.toDouble()
            outputCorners[corner * 2] = Math.rint(x).toInt().coerceIn(0, imageWidth - 1)
            outputCorners[corner * 2 + 1] = Math.rint(y).toInt().coerceIn(0, imageHeight - 1)
        }

        val outputBounds = Bounds(
            left = outputCorners.filterIndexed { index, _ -> index % 2 == 0 }.minOrNull()!!,
            top = outputCorners.filterIndexed { index, _ -> index % 2 == 1 }.minOrNull()!!,
            right = outputCorners.filterIndexed { index, _ -> index % 2 == 0 }.maxOrNull()!!,
            bottom = outputCorners.filterIndexed { index, _ -> index % 2 == 1 }.maxOrNull()!!,
        )
        if (!acceptBounds(outputBounds)) return null

        return Candidate(
            quadrilateral = outputCorners,
            bounds = outputBounds,
            meanScore = meanScore,
            reportedArea = contourArea,
            adjustedMinimumSide = adjustedMinimumSide,
        )
    }

    private fun signedArea(x: DoubleArray, y: DoubleArray): Double {
        var total = 0.0
        for (index in 0 until 4) {
            val next = (index + 1) % 4
            total += x[index] * y[next] - x[next] * y[index]
        }
        return total / 2.0
    }

    private fun isInsideWithTolerance(
        pointX: Double,
        pointY: Double,
        polygonX: DoubleArray,
        polygonY: DoubleArray,
        orientation: Double,
    ): Boolean {
        for (index in 0 until 4) {
            val next = (index + 1) % 4
            val deltaX = polygonX[next] - polygonX[index]
            val deltaY = polygonY[next] - polygonY[index]
            val edgeLength = hypot(deltaX, deltaY)
            if (edgeLength == 0.0) continue

            val cross = deltaX * (pointY - polygonY[index]) -
                deltaY * (pointX - polygonX[index])
            val signedDistance = cross * orientation / edgeLength
            if (signedDistance < -EDGE_TOLERANCE_PIXELS) return false
        }
        return true
    }
}
