package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class FlatFillMaskTest {

    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    @Test
    fun `letters are repainted but the bubble border crossing the area is kept`() {
        val w = 40
        val h = 20
        val pixels = IntArray(w * h) { white }
        // Bubble border: a long dark line along the bottom edge of the area.
        for (x in 0 until w) pixels[(h - 1) * w + x] = black
        // A letter in the middle.
        for (y in 8..11) for (x in 18..21) pixels[y * w + x] = black
        val inside = BooleanArray(w * h) { true }
        val paint = TextEraser.flatFillMask(pixels, w, h, inside, white)
        paint[9 * w + 19] shouldBe true
        paint[(h - 1) * w + 5] shouldBe false
        paint[2 * w + 2] shouldBe true
    }

    @Test
    fun `nothing outside the OCR outline is repainted`() {
        val w = 10
        val h = 10
        val pixels = IntArray(w * h) { white }
        val inside = BooleanArray(w * h) { it % w < 5 }
        val paint = TextEraser.flatFillMask(pixels, w, h, inside, white)
        paint[3] shouldBe true
        paint[7] shouldBe false
    }
}
// KMK <--
