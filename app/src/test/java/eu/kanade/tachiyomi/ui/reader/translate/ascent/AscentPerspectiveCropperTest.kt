package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentPerspectiveCropperTest {

    @Test
    fun testAxisAlignedCropUsesSourceGridAndDoesNotRotateWideRegions() {
        val source = IntArray(4 * 3) { index ->
            0xff000000.toInt() or (index + 1)
        }

        val region = requireNotNull(
            AscentPerspectiveCropper.crop(
                sourcePixels = source,
                sourceWidth = 4,
                sourceHeight = 3,
                quadrilateral = intArrayOf(0, 0, 3, 0, 3, 2, 0, 2),
            ),
        )

        region.width shouldBe 3
        region.height shouldBe 2
        region.alreadyRotated shouldBe false
        region.pixels.map { it and 0x00ffffff } shouldBe listOf(1, 2, 3, 5, 6, 7)
    }

    @Test
    fun testPerspectiveCropUsesBilinearSamplingAndRintChannelRounding() {
        val red = 0x00ff0000
        val blue = 0x000000ff
        val green = 0x0000ff00
        val white = 0x00ffffff
        val source = IntArray(3 * 4) { index ->
            when (index / 3) {
                0 -> red
                1 -> blue
                2 -> green
                else -> white
            }
        }

        val region = requireNotNull(
            AscentPerspectiveCropper.crop(
                sourcePixels = source,
                sourceWidth = 3,
                sourceHeight = 4,
                quadrilateral = intArrayOf(0, 0, 2, 1, 2, 3, 0, 2),
            ),
        )

        region.width shouldBe 2
        region.height shouldBe 2
        region.alreadyRotated shouldBe false
        region.pixels.toList() shouldBe listOf(
            red,
            0x00800080,
            blue,
            0x00008080,
        )
    }

    @Test
    fun testTallCropIsTransposedAndMarkedAsAlreadyRotated() {
        val source = intArrayOf(
            1, 2, 3,
            4, 5, 6,
            7, 8, 9,
        )

        val region = requireNotNull(
            AscentPerspectiveCropper.crop(
                sourcePixels = source,
                sourceWidth = 3,
                sourceHeight = 3,
                quadrilateral = intArrayOf(0, 0, 1, 0, 1, 3, 0, 3),
            ),
        )

        region.width shouldBe 3
        region.height shouldBe 1
        region.alreadyRotated shouldBe true
        region.pixels.toList() shouldBe listOf(1, 4, 7)
    }

    @Test
    fun testDegenerateAndInvalidInputsReturnNull() {
        AscentPerspectiveCropper.crop(
            sourcePixels = IntArray(4),
            sourceWidth = 2,
            sourceHeight = 2,
            quadrilateral = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0),
        ) shouldBe null

        AscentPerspectiveCropper.crop(
            sourcePixels = IntArray(3),
            sourceWidth = 2,
            sourceHeight = 2,
            quadrilateral = intArrayOf(0, 0, 1, 0, 1, 1, 0, 1),
        ) shouldBe null

        AscentPerspectiveCropper.crop(
            sourcePixels = IntArray(4),
            sourceWidth = 2,
            sourceHeight = 2,
            quadrilateral = intArrayOf(0, 0, 1, 0),
        ) shouldBe null
    }
}
