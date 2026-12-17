package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DarkBalloonsTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun page(width: Int, height: Int) = IntArray(width * height) { white }

    private fun fill(pixels: IntArray, width: Int, x0: Int, y0: Int, x1: Int, y1: Int, colour: Int) {
        for (y in y0 until y1) {
            for (x in x0 until x1) pixels[y * width + x] = colour
        }
    }

    private fun oval(pixels: IntArray, width: Int, cx: Int, cy: Int, rx: Int, ry: Int) {
        for (y in cy - ry..cy + ry) {
            for (x in cx - rx..cx + rx) {
                val dx = (x - cx).toFloat() / rx
                val dy = (y - cy).toFloat() / ry
                if (dx * dx + dy * dy <= 1f) pixels[y * width + x] = black
            }
        }
    }

    /** Light "lettering": short strokes in rows, like words. */
    private fun lettering(pixels: IntArray, width: Int, x0: Int, y0: Int) {
        for (row in 0 until 3) {
            for (word in 0 until 4) {
                fill(pixels, width, x0 + word * 22, y0 + row * 12, x0 + word * 22 + 14, y0 + row * 12 + 6, white)
            }
        }
    }

    @Test
    fun `a black balloon with white lettering is found`() {
        val pixels = page(400, 300)
        oval(pixels, 400, 200, 150, 110, 60)
        lettering(pixels, 400, 140, 130)
        val found = DarkBalloons.find(pixels, 400, 300)
        found.size shouldBe 1
        (found[0].left in 80..120) shouldBe true
        (found[0].right in 280..320) shouldBe true
    }

    @Test
    fun `a plain black shape without lettering is not a candidate`() {
        val pixels = page(400, 300)
        oval(pixels, 400, 200, 150, 110, 60)
        DarkBalloons.find(pixels, 400, 300).size shouldBe 0
    }

    @Test
    fun `a white page has none`() {
        DarkBalloons.find(page(400, 300), 400, 300).size shouldBe 0
    }

    @Test
    fun `a dark panel as large as the page is not a balloon`() {
        val pixels = page(400, 300)
        fill(pixels, 400, 0, 0, 400, 300, black)
        lettering(pixels, 400, 100, 100)
        DarkBalloons.find(pixels, 400, 300).size shouldBe 0
    }

    @Test
    fun `a small dark mark is ignored`() {
        val pixels = page(400, 300)
        fill(pixels, 400, 10, 10, 30, 20, black)
        DarkBalloons.find(pixels, 400, 300).size shouldBe 0
    }
}
