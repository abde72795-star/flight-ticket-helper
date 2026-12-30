package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.hypot

class AscentMinimumAreaRectangleTest {

    @Test
    fun testAxisAlignedRectangleMatchesH2kCornerAndMinimumSideContract() {
        val rectangle = requireNotNull(
            AscentMinimumAreaRectangle.find(
                listOf(
                    AscentMinimumAreaRectangle.Point(0, 0),
                    AscentMinimumAreaRectangle.Point(10, 0),
                    AscentMinimumAreaRectangle.Point(10, 5),
                    AscentMinimumAreaRectangle.Point(0, 5),
                    AscentMinimumAreaRectangle.Point(5, 2),
                ),
            ),
        )

        rectangle.minimumSide shouldBe 5.0
        rectangle.area shouldBe 50.0
        AscentMinimumAreaRectangle.orderCorners(rectangle.corners).toList() shouldBe listOf(
            0.0, 0.0,
            10.0, 0.0,
            10.0, 5.0,
            0.0, 5.0,
        )
    }

    @Test
    fun testDuplicateEndpointsDoNotChangeTheRectangle() {
        val points = listOf(
            AscentMinimumAreaRectangle.Point(1, 1),
            AscentMinimumAreaRectangle.Point(6, 1),
            AscentMinimumAreaRectangle.Point(6, 4),
            AscentMinimumAreaRectangle.Point(1, 4),
            AscentMinimumAreaRectangle.Point(1, 1),
            AscentMinimumAreaRectangle.Point(6, 1),
        )
        val rectangle = requireNotNull(AscentMinimumAreaRectangle.find(points))
        rectangle.minimumSide shouldBe 3.0
        rectangle.area shouldBe 15.0
    }

    @Test
    fun testCollinearAndInsufficientPointsReturnNoRectangle() {
        AscentMinimumAreaRectangle.find(
            listOf(
                AscentMinimumAreaRectangle.Point(0, 0),
                AscentMinimumAreaRectangle.Point(2, 2),
                AscentMinimumAreaRectangle.Point(4, 4),
                AscentMinimumAreaRectangle.Point(6, 6),
            ),
        ) shouldBe null
        AscentMinimumAreaRectangle.find(
            listOf(
                AscentMinimumAreaRectangle.Point(0, 0),
                AscentMinimumAreaRectangle.Point(1, 1),
            ),
        ) shouldBe null
    }

    @Test
    fun testRotatedSquareMinimumAreaAndSideLengthsArePreserved() {
        val rectangle = requireNotNull(
            AscentMinimumAreaRectangle.find(
                listOf(
                    AscentMinimumAreaRectangle.Point(5, 0),
                    AscentMinimumAreaRectangle.Point(10, 5),
                    AscentMinimumAreaRectangle.Point(5, 10),
                    AscentMinimumAreaRectangle.Point(0, 5),
                ),
            ),
        )

        assertTrue(abs(rectangle.minimumSide - hypot(5.0, 5.0)) < 1e-9)
        assertTrue(abs(rectangle.area - 50.0) < 1e-9)
    }

    @Test
    fun testH2kExtractorUsesBothEndpointsOfEveryRunAndThreePixelMinimum() {
        val detection = AscentDetectorOcrPipeline.Detection(
            input = AscentDetectorPostprocessor.InputShape(8, 8, 32, 32, false),
            outputWidth = 8,
            outputHeight = 8,
            probabilities = FloatArray(64),
            runs = emptyList(),
            components = listOf(
                AscentDetectorPostprocessor.Component(
                    runs = listOf(
                        AscentDetectorPostprocessor.Run(1, 1, 4),
                        AscentDetectorPostprocessor.Run(4, 1, 4),
                    ),
                    left = 1,
                    top = 1,
                    right = 4,
                    bottom = 4,
                ),
                AscentDetectorPostprocessor.Component(
                    runs = listOf(
                        AscentDetectorPostprocessor.Run(6, 1, 7),
                    ),
                    left = 1,
                    top = 6,
                    right = 7,
                    bottom = 6,
                ),
            ),
        )

        val contours = AscentH2kContourExtractor.extract(detection)
        contours.size shouldBe 1
        contours.single().minimumSide shouldBe 3.0
        AscentMinimumAreaRectangle.orderCorners(contours.single().corners).toList() shouldBe listOf(
            1.0, 1.0,
            4.0, 1.0,
            4.0, 4.0,
            1.0, 4.0,
        )
    }
}
