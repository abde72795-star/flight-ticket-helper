package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldBeLessThan
import io.kotest.matchers.shouldBeGreaterThan
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
class AscentEraserTest {

    @Test
    fun otsuSeparatesTwoLuminancePopulations() {
        val histogram = IntArray(256)
        histogram[12] = 40
        histogram[235] = 60

        AscentEraser.otsuThreshold(histogram) shouldBe 12
    }

    @Test
    fun otsuRejectsConstantOrEmptyHistogram() {
        AscentEraser.otsuThreshold(IntArray(256)) shouldBe -1
        val constant = IntArray(256)
        constant[128] = 20
        AscentEraser.otsuThreshold(constant) shouldBe -1
    }

    @Test
    fun horizontalAndVerticalGrowthFormsSquareMask() {
        val source = BooleanArray(25)
        source[2 * 5 + 2] = true

        val result = AscentEraser.dilateMask(source, 5, 5, 1)

        result.count { it } shouldBe 9
        result[1 * 5 + 1] shouldBe true
        result[3 * 5 + 3] shouldBe true
        result[0] shouldBe false
    }

    @Test
    fun reconstructsAFlatBackgroundUnderARecognisedStroke() {
        val bitmap = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val pixels = IntArray(80 * 60) { Color.WHITE }
        for (y in 28..31) for (x in 25..54) pixels[y * 80 + x] = Color.BLACK
        bitmap.setPixels(pixels, 0, 80, 0, 0, 80, 60)

        val restored = AscentEraser.erase(
            bitmap,
            Rect(15, 15, 65, 45),
            listOf(Rect(25, 28, 55, 32)),
            listOf(TextGeometry.rectCorners(19f, 22f, 61f, 38f)),
        )

        restored shouldBe true
        bitmap.getPixel(40, 30) shouldBe Color.WHITE
        bitmap.getPixel(5, 5) shouldBe Color.WHITE
        bitmap.recycle()
    }

    @Test
    fun reconstructsFlatColourUnderAnOcrStroke() {
        val bitmap = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val pixels = IntArray(80 * 60) { Color.WHITE }
        for (y in 28..31) for (x in 25..54) pixels[y * 80 + x] = Color.BLACK
        bitmap.setPixels(pixels, 0, 80, 0, 0, 80, 60)

        val restored = AscentEraser.erase(
            bitmap,
            Rect(15, 15, 65, 45),
            listOf(Rect(25, 28, 55, 32)),
            listOf(TextGeometry.rectCorners(19f, 22f, 61f, 38f)),
        )

        restored shouldBe true
        bitmap.getPixel(40, 30) shouldBe Color.WHITE
        bitmap.getPixel(5, 5) shouldBe Color.WHITE
        bitmap.recycle()
    }


    @Test
    fun localBackgroundSamplingPreservesBlueToWhiteBubbleGradient() {
        val width = 60
        val height = 32
        val repairMask = BooleanArray(width * height)
        val original = IntArray(width * height) { index ->
            val x = index % width
            val fraction = x / (width - 1f)
            Color.rgb(
                (32 + 218 * fraction).toInt(),
                (92 + 156 * fraction).toInt(),
                (188 + 67 * fraction).toInt(),
            )
        }
        // Simulate dark glyphs after the OCR mask has been expanded around the full text.
        for (y in 10..21) {
            for (x in 18..42) {
                val index = y * width + x
                repairMask[index] = true
                original[index] = Color.BLACK
            }
        }
        val pyramidFallback = IntArray(original.size) { Color.GRAY }
        val backgroundPalette = listOf(
            Color.rgb(32, 92, 188),
            Color.rgb(250, 244, 255),
            Color.rgb(140, 168, 222),
        )

        val locallyRestored = AscentEraser.reconstructLocalBackground(
            original = original,
            pyramid = pyramidFallback,
            repairMask = repairMask,
            backgroundPalette = backgroundPalette,
            width = width,
            height = height,
            textScale = 18,
        )
        val blurred = AscentEraser.blurReconstruction(
            source = locallyRestored,
            repairMask = repairMask,
            width = width,
            height = height,
            passes = 3,
        )

        val expectedFraction = 30 / (width - 1f)
        val expected = Color.rgb(
            (32 + 218 * expectedFraction).toInt(),
            (92 + 156 * expectedFraction).toInt(),
            (188 + 67 * expectedFraction).toInt(),
        )
        val actual = blurred[15 * width + 30]
        kotlin.math.abs(Color.red(actual) - Color.red(expected)) shouldBeLessThan 35
        kotlin.math.abs(Color.green(actual) - Color.green(expected)) shouldBeLessThan 35
        kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) shouldBeLessThan 35
        Color.red(blurred[15 * width + 38]) shouldBeGreaterThan Color.red(blurred[15 * width + 22])
    }

    @Test
    fun geometryGuardPreventsGrowthOutsidePermittedRegion() {
        val source = BooleanArray(25)
        source[2 * 5 + 2] = true
        val allowed = BooleanArray(25) { it / 5 == 2 }

        val result = AscentEraser.dilateMask(source, 5, 5, 2, allowed)

        result.count { it } shouldBe 5
        result[1 * 5 + 2] shouldBe false
        result[2 * 5 + 0] shouldBe true
    }
}
// KMK <--
