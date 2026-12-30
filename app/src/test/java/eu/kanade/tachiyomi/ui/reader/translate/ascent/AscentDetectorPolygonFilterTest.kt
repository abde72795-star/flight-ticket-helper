package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.math.abs
import org.junit.jupiter.api.Test

class AscentDetectorPolygonFilterTest {

    private val square = doubleArrayOf(
        1.0, 1.0,
        4.0, 1.0,
        4.0, 4.0,
        1.0, 4.0,
    )

    private fun scoreMap(value: Float = 0.6f) = FloatArray(6 * 6) { value }

    private fun filter(
        minimumSide: Double = 3.0,
        scores: FloatArray = scoreMap(),
        acceptBounds: (AscentDetectorPolygonFilter.Bounds) -> Boolean = { true },
    ) = AscentDetectorPolygonFilter.filter(
        contourQuadrilateral = square,
        contourMinimumSide = minimumSide,
        probabilityMap = scores,
        mapWidth = 6,
        mapHeight = 6,
        imageWidth = 60,
        imageHeight = 60,
        normalizeCorners = { it },
        acceptBounds = acceptBounds,
    )

    @Test
    fun testH2kMinimumContourSideBelowThreeIsRejected() {
        filter(minimumSide = 2.99) shouldBe null
    }

    @Test
    fun testMeanProbabilityBelowPointFourIsRejected() {
        filter(scores = scoreMap(0.39f)) shouldBe null
    }

    @Test
    fun testAcceptedPolygonMapsAllFourCornersToSourceImageCoordinates() {
        val candidate = requireNotNull(filter())
        candidate.quadrilateral.toList() shouldBe listOf(10, 10, 40, 10, 40, 40, 10, 40)
        candidate.bounds shouldBe AscentDetectorPolygonFilter.Bounds(10, 10, 40, 40)
        assertTrue(abs(candidate.meanScore - 0.6) < 0.000001)
        candidate.contourMinimumSide shouldBe 3.0
        candidate.adjustedMinimumSide shouldBe 5.1
    }

    @Test
    fun testAdjustedMinimumSideMustReachFivePixels() {
        val smallQuad = doubleArrayOf(
            1.0, 1.0,
            2.0, 1.0,
            2.0, 2.0,
            1.0, 2.0,
        )
        val candidate = AscentDetectorPolygonFilter.filter(
            contourQuadrilateral = smallQuad,
            contourMinimumSide = 3.0,
            probabilityMap = scoreMap(),
            mapWidth = 6,
            mapHeight = 6,
            imageWidth = 60,
            imageHeight = 60,
            normalizeCorners = { it },
        )
        candidate shouldBe null
    }

    @Test
    fun testReaderBoundsCallbackCanRejectOtherwiseValidCandidate() {
        filter(acceptBounds = { false }) shouldBe null
        val accepted = requireNotNull(
            filter(acceptBounds = { it.left == 10 && it.right == 40 }),
        )
        accepted.quadrilateral.toList() shouldBe requireNotNull(filter()).quadrilateral.toList()
    }

    @Test
    fun testInvalidProbabilityShapeAndDegeneratePolygonAreRejected() {
        AscentDetectorPolygonFilter.filter(
            contourQuadrilateral = square,
            contourMinimumSide = 3.0,
            probabilityMap = FloatArray(4),
            mapWidth = 6,
            mapHeight = 6,
            imageWidth = 60,
            imageHeight = 60,
            normalizeCorners = { it },
        ) shouldBe null

        val degenerate = doubleArrayOf(1.0, 1.0, 2.0, 2.0, 3.0, 3.0, 4.0, 4.0)
        AscentDetectorPolygonFilter.filter(
            contourQuadrilateral = degenerate,
            contourMinimumSide = 3.0,
            probabilityMap = scoreMap(),
            mapWidth = 6,
            mapHeight = 6,
            imageWidth = 60,
            imageHeight = 60,
            normalizeCorners = { it },
        ) shouldBe null
    }
}
