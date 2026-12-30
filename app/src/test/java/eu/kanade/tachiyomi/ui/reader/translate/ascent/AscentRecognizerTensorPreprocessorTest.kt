package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentRecognizerTensorPreprocessorTest {

    private fun region(
        width: Int,
        height: Int,
        rotated: Boolean = false,
        pixels: IntArray? = null,
    ) = AscentOcrRegion(
        pixels = pixels ?: IntArray(width * height),
        width = width,
        height = height,
        quadrilateral = doubleArrayOf(
            0.0,
            0.0,
            width.toDouble(),
            0.0,
            width.toDouble(),
            height.toDouble(),
            0.0,
            height.toDouble(),
        ),
        alreadyRotated = rotated,
    )

    @Test
    fun testRegularCropUsesFortyEightPixelHeightAndAspectWidth() {
        val shape = AscentRecognizerTensorPreprocessor.targetShape(region(2, 1))
        shape.height shouldBe 48
        shape.contentWidth shouldBe 96
        shape.tensorWidth shouldBe 96
    }

    @Test
    fun testRotatedCropUsesThreeHundredTwentyPixelMinimumWidth() {
        val shape = AscentRecognizerTensorPreprocessor.targetShape(
            region(2, 1, rotated = true),
        )
        shape.height shouldBe 48
        shape.contentWidth shouldBe 96
        shape.tensorWidth shouldBe 320
    }

    @Test
    fun testTallCropUsesMinimumEightPixelTensorWidthAndRightPadding() {
        val shape = AscentRecognizerTensorPreprocessor.targetShape(region(1, 2_000))
        shape.contentWidth shouldBe 1
        shape.tensorWidth shouldBe 8
    }

    @Test
    fun testVeryWideCropIsClampedAtThirtyTwoHundredPixels() {
        val shape = AscentRecognizerTensorPreprocessor.targetShape(region(10_000, 1))
        shape.contentWidth shouldBe 3_200
        shape.tensorWidth shouldBe 3_200
    }

    @Test
    fun testRecognizerUsesMinusOneToOneNormalization() {
        val gray = 0xff808080.toInt()
        val data = AscentRecognizerTensorPreprocessor.toPlanarNchw(
            region(width = 1, height = 1, pixels = intArrayOf(gray)),
        )
        val normalized = ((128f / 255f) - 0.5f) / 0.5f
        val planeSize = 48 * 48

        data.size shouldBe planeSize * 3
        data[0] shouldBe normalized
        data[planeSize] shouldBe normalized
        data[planeSize * 2] shouldBe normalized
    }

    @Test
    fun testRecognizerLeavesUnusedRightHandTensorColumnsZero() {
        val gray = 0xff808080.toInt()
        val data = AscentRecognizerTensorPreprocessor.toPlanarNchw(
            region(width = 1, height = 2_000, pixels = IntArray(2_000) { gray }),
        )
        val planeSize = 48 * 8

        data[0] shouldBe ((128f / 255f) - 0.5f) / 0.5f
        data[1] shouldBe 0f
        data[planeSize] shouldBe ((128f / 255f) - 0.5f) / 0.5f
        data[planeSize + 1] shouldBe 0f
    }
}
