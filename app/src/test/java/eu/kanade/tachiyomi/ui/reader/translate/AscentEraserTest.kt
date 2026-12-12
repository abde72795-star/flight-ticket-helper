package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import io.kotest.matchers.shouldBe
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
