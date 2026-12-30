package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentDetectorPostprocessorTest {

    @Test
    fun testTinyInputIsPaddedToThirtyTwoByThirtyTwoBeforeScaling() {
        val pixels = intArrayOf(1, 2, 3, 4, 5, 6)
        val prepared = AscentDetectorPostprocessor.prepareInput(
            pixels = pixels,
            width = 3,
            height = 2,
            maxPixels = 2_000_000,
        )

        prepared.shape.paddedSource shouldBe true
        prepared.region.width shouldBe 32
        prepared.region.height shouldBe 32
        prepared.region.pixels[0] shouldBe 1
        prepared.region.pixels[1] shouldBe 2
        prepared.region.pixels[2] shouldBe 3
        prepared.region.pixels[32] shouldBe 4
        prepared.region.pixels[33] shouldBe 5
        prepared.region.pixels[34] shouldBe 6
        prepared.region.pixels[3] shouldBe 0
    }

    @Test
    fun testNarrowInputIsScaledUntilItsSmallestSideReachesSixtyFour() {
        val prepared = AscentDetectorPostprocessor.prepareInput(
            pixels = IntArray(10 * 100),
            width = 10,
            height = 100,
            maxPixels = 2_000_000,
        )

        prepared.shape.tensorWidth shouldBe 64
        prepared.shape.tensorHeight shouldBe 640
        prepared.shape.paddedSource shouldBe false
    }

    @Test
    fun testLongInputIsFirstCappedAtFourThousandPixelsOnItsLargestSide() {
        val prepared = AscentDetectorPostprocessor.prepareInput(
            pixels = IntArray(10 * 10_000),
            width = 10,
            height = 10_000,
            maxPixels = 100_000_000,
        )

        prepared.shape.sourceWidth shouldBe 10
        prepared.shape.sourceHeight shouldBe 10_000
        prepared.shape.tensorHeight shouldBe 4_000
        prepared.shape.tensorWidth shouldBe 32
    }

    @Test
    fun testDetectorPixelBudgetFurtherScalesBothAxes() {
        val prepared = AscentDetectorPostprocessor.prepareInput(
            pixels = IntArray(1_000 * 1_000),
            width = 1_000,
            height = 1_000,
            maxPixels = 250_000,
        )

        prepared.shape.tensorWidth shouldBe 512
        prepared.shape.tensorHeight shouldBe 512
    }

    @Test
    fun testDetectorRunExtractorUsesStrictPointTwoThresholdAndInclusiveEnds() {
        val scores = floatArrayOf(
            0.1f, 0.21f, 0.9f, 0.2f, 0.8f, 0.1f,
            0.25f, 0.5f, 0.1f, 0.3f, 0.31f, 0.2f,
        )

        AscentDetectorPostprocessor.extractRuns(scores, width = 6, height = 2) shouldBe listOf(
            AscentDetectorPostprocessor.Run(0, 1, 2),
            AscentDetectorPostprocessor.Run(0, 4, 4),
            AscentDetectorPostprocessor.Run(1, 0, 1),
            AscentDetectorPostprocessor.Run(1, 3, 4),
        )
    }

    @Test
    fun testAdjacentOverlappingRunsMergeIntoOneConnectedComponent() {
        val runs = listOf(
            AscentDetectorPostprocessor.Run(0, 1, 3),
            AscentDetectorPostprocessor.Run(1, 2, 4),
            AscentDetectorPostprocessor.Run(2, 3, 5),
            AscentDetectorPostprocessor.Run(4, 3, 5),
            AscentDetectorPostprocessor.Run(4, 8, 9),
        )

        val components = AscentDetectorPostprocessor.connectedComponents(runs)
        components.size shouldBe 3
        components[0].runs.size shouldBe 3
        components[0].left shouldBe 1
        components[0].right shouldBe 5
        components[0].top shouldBe 0
        components[0].bottom shouldBe 2
        components[1].runs.size shouldBe 1
        components[2].runs.size shouldBe 1
    }

    @Test
    fun testTwoPointerGroupingHandlesSeveralSeparatedIntervalsOnAdjacentRows() {
        val runs = listOf(
            AscentDetectorPostprocessor.Run(0, 0, 2),
            AscentDetectorPostprocessor.Run(0, 6, 8),
            AscentDetectorPostprocessor.Run(1, 1, 3),
            AscentDetectorPostprocessor.Run(1, 7, 9),
        )

        val components = AscentDetectorPostprocessor.connectedComponents(runs)
        components.size shouldBe 2
        components[0].runs.size shouldBe 2
        components[1].runs.size shouldBe 2
    }

    @Test
    fun testSeparateRunsOnSameRowDoNotMerge() {
        val runs = listOf(
            AscentDetectorPostprocessor.Run(0, 0, 1),
            AscentDetectorPostprocessor.Run(0, 5, 6),
        )

        AscentDetectorPostprocessor.connectedComponents(runs).size shouldBe 2
    }
}
