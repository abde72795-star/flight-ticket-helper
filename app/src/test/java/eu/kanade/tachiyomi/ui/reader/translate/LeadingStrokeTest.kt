package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class LeadingStrokeTest {

    private fun strip(width: Int, height: Int, inkColumns: Set<Int>): IntArray =
        IntArray(width * height) { if ((it % width) in inkColumns) 0 else 255 }

    @Test
    fun `no ink at the edge means no growth`() {
        PaddleOcrMath.leadingStrokeExtension(strip(20, 10, emptySet()), 20, 10) shouldBe 0
        PaddleOcrMath.leadingStrokeExtension(strip(20, 10, setOf(3, 4)), 20, 10) shouldBe 0
    }

    @Test
    fun `a stroke touching the edge extends the box to its far side`() {
        PaddleOcrMath.leadingStrokeExtension(strip(20, 10, setOf(16, 17, 18, 19)), 20, 10) shouldBe 4
    }

    @Test
    fun `a one column gap is bridged but a wider space stops growth`() {
        PaddleOcrMath.leadingStrokeExtension(strip(20, 10, setOf(10, 11, 13, 14, 15, 16, 17, 18, 19)), 20, 10) shouldBe 10
        PaddleOcrMath.leadingStrokeExtension(strip(20, 10, setOf(8, 9, 14, 15, 16, 17, 18, 19)), 20, 10) shouldBe 6
    }
}
// KMK <--
