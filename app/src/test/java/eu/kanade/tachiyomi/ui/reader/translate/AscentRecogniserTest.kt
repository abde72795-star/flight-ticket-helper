package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentRecogniserTest {

    private val width = 320
    private val height = 160

    private fun map(vararg bars: IntArray): FloatArray {
        val map = FloatArray(width * height)
        for ((left, top, right, bottom) in bars) {
            for (y in top until bottom) for (x in left until right) map[y * width + x] = 0.9f
        }
        return map
    }

    @Test
    fun `two lines stay apart, grow by area times 1,4 over perimeter, and a speck is dropped`() {
        val lines = AscentDetection.lines(
            map(intArrayOf(10, 10, 100, 22), intArrayOf(10, 60, 100, 72), intArrayOf(200, 100, 201, 101)),
            width,
            height,
            width,
            height,
        )

        lines.map { it.toList() } shouldBe listOf(
            listOf(3, 3, 106, 3, 106, 28, 3, 28),
            listOf(3, 53, 106, 53, 106, 78, 3, 78),
        )
    }

    @Test
    fun `detector sizes are multiples of 32 within the pixel limit`() {
        AscentDetection.inputSize(720, 1600, 2_000_000) shouldBe (704 to 1600)
        AscentDetection.inputSize(20, 20, 700_000) shouldBe (64 to 64)
    }

    @Test
    fun `a column is turned flat and padded, a flat line is not`() {
        val image = IntArray(100 * 100) { it % 100 }

        val column = AscentLineCrop.cut(image, 100, 100, intArrayOf(10, 10, 30, 10, 30, 70, 10, 70))!!
        column.turned shouldBe true
        (column.width to column.height) shouldBe (60 to 20)
        column.pixels[0] shouldBe 29
        AscentLineCrop.input(column).width shouldBe 320

        val line = AscentLineCrop.cut(image, 100, 100, intArrayOf(10, 10, 70, 10, 70, 30, 10, 30))!!
        line.turned shouldBe false
        line.pixels[0] shouldBe 10
        AscentLineCrop.input(line).width shouldBe 144
    }

    @Test
    fun `right to left text is put back in order, keeping latin words and numbers`() {
        // "مرحبا OK GO 12.5" as the recogniser reads it, left to right.
        AscentRightToLeft.reorder("12.5 OK GO ابحرم") shouldBe "مرحبا OK GO 12.5"
        AscentRightToLeft.reorder("(ال)") shouldBe "(لا)"
    }
}
