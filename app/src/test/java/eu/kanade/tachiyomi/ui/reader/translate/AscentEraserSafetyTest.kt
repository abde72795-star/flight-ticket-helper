package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.app.Application
import android.graphics.Color
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import kotlin.math.abs

/** Synthetic pages: whatever the eraser decides, it must not repaint the drawing far from the lettering. */
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
class AscentEraserSafetyTest {

    private val width = 200
    private val height = 140

    private fun image(colour: (x: Int, y: Int) -> Int) =
        IntArray(width * height) { colour(it % width, it / width) }

    private fun zone(inside: (x: Int, y: Int) -> Boolean) =
        BooleanArray(width * height) { inside(it % width, it / width) }

    private val textBox = zone { x, y -> x in 70 until 130 && y in 58 until 82 }

    /** Pixels more than 40 px away from the text box that were changed. */
    private fun damagedFarAway(before: IntArray, after: IntArray?): Int {
        if (after == null) return 0
        return before.indices.count {
            val x = it % width
            val y = it / width
            (x < 30 || x >= 170 || y < 18 || y >= 122) && before[it] != after[it]
        }
    }

    private fun letters(x: Int, y: Int) = x in 80 until 120 && y in 68 until 72

    @Test
    fun whiteLetteringInABlackBalloonBecomesBlack() {
        val pixels = image { x, y -> if (letters(x, y)) Color.WHITE else Color.BLACK }

        val restored = AscentEraser.inpaint(pixels, width, height, textBox, 10)!!

        (AscentEraser.colourDistance(restored[70 * width + 100], Color.BLACK) < 30) shouldBe true
        damagedFarAway(pixels, restored) shouldBe 0
    }

    @Test
    fun aLinePassingWellBehindTheLetteringIsKept() {
        val pixels = image { x, y -> if (letters(x, y) || y in 110 until 112) Color.BLACK else Color.WHITE }

        val restored = AscentEraser.inpaint(pixels, width, height, textBox, 10)!!

        (0 until width).count { restored[110 * width + it] == Color.BLACK } shouldBe width
    }

    @Test
    fun texturedArtworkIsNeverRepaintedFarFromTheLettering() {
        val tones = intArrayOf(Color.rgb(90, 160, 90), Color.rgb(200, 170, 90), Color.rgb(90, 120, 200))
        val pixels = image { x, y -> if (letters(x, y)) Color.BLACK else tones[(x / 7 + y / 9) % 3] }

        damagedFarAway(pixels, AscentEraser.inpaint(pixels, width, height, textBox, 10)) shouldBe 0
    }

    @Test
    fun aTiltedOutlineDoesNotRepaintTheCornersOfItsBounds() {
        val tilted = zone { x, y -> abs((y - 70) - (x - 100) / 3) <= 12 && x in 55 until 145 }
        val pixels = image { x, y ->
            if (abs((y - 70) - (x - 100) / 3) <= 2 && x in 70 until 130) Color.BLACK else Color.WHITE
        }

        val restored = AscentEraser.inpaint(pixels, width, height, tilted, 10)!!

        (AscentEraser.colourDistance(restored[70 * width + 100], Color.WHITE) < 30) shouldBe true
        damagedFarAway(pixels, restored) shouldBe 0
    }

    @Test
    fun lettersWithAThickShadowDoNotDamageTheSurroundings() {
        val shadow = Color.rgb(120, 120, 120)
        val pixels = image { x, y ->
            when {
                letters(x, y) -> Color.BLACK
                letters(x - 4, y - 4) -> shadow
                else -> Color.WHITE
            }
        }

        val restored = AscentEraser.inpaint(pixels, width, height, textBox, 10)!!

        (AscentEraser.colourDistance(restored[70 * width + 100], Color.WHITE) < 30) shouldBe true
        damagedFarAway(pixels, restored) shouldBe 0
    }
}
// KMK <--
