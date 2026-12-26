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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension

/** When artwork under a line cannot be repaired, it must not be painted over with a guessed colour. */
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageRendererFailedRepairTest {

    private val side = 400
    private val box = Rect(150, 180, 250, 210)
    private val tones = intArrayOf(Color.rgb(90, 160, 90), Color.rgb(200, 170, 90), Color.rgb(90, 120, 200))

    private fun artwork() = IntArray(side * side) { tones[(it % side / 7 + it / side / 9) % 3] }

    private fun rendered(source: IntArray, style: RenderStyle): IntArray {
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(source, 0, side, 0, 0, side, side)
        PageRenderer.render(bitmap, listOf(TranslatedBlock(Rect(box), "text", "نص")), style)
        val result = IntArray(side * side)
        bitmap.getPixels(result, 0, side, 0, 0, side, side)
        bitmap.recycle()
        return result
    }

    @Test
    fun artworkIsLeftUntouchedWhenItsRepairFails() {
        val source = artwork()

        rendered(source, RenderStyle()).contentEquals(source) shouldBe true
    }

    @Test
    fun theSamePageIsPaintedWhenRestorationIsTurnedOff() {
        val source = artwork()

        rendered(source, RenderStyle(restoreBackground = false)).contentEquals(source) shouldBe false
    }

    @Test
    fun aFlatCaptionIsStillClearedAndWritten() {
        val source = IntArray(side * side) { Color.WHITE }
        for (y in 190 until 200) {
            for (x in 165 until 235) source[y * side + x] = Color.BLACK
        }

        rendered(source, RenderStyle()).contentEquals(source) shouldBe false
    }
}
// KMK <--
