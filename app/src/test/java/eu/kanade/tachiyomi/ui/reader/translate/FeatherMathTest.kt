package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class FeatherMathTest {

    private val size = 41

    /** A square hole in the middle of a 41×41 window. */
    private fun hole(): BooleanArray = BooleanArray(size * size) { i ->
        val x = i % size
        val y = i / size
        x in 15..25 && y in 15..25
    }

    @Test
    fun `paste weight is full in the hole and fades smoothly to nothing outside it`() {
        val weights = FeatherMath.pasteWeights(hole(), size, size, feather = 6)
        val row = 20 * size
        weights[row + 20] shouldBe 1f
        weights[row + 25] shouldBe 1f
        // Moving away from the hole, every step weighs less, and the art beyond the band is untouched.
        val outward = (26..34).map { weights[row + it] }
        outward.zipWithNext().all { (a, b) -> b <= a } shouldBe true
        (weights[row + 26] in 0.5f..1f) shouldBe true
        weights[row + 33] shouldBe 0f
        weights[0] shouldBe 0f
    }

    @Test
    fun `blur is strongest at the centre of the hole and vanishes at its edge`() {
        val weights = FeatherMath.blurWeights(hole(), size, size, strength = 0.8f)
        val row = 20 * size
        weights[row + 20] shouldBe 0.8f
        (weights[row + 15] < weights[row + 18]) shouldBe true
        (weights[row + 18] < weights[row + 20]) shouldBe true
        weights[row + 14] shouldBe 0f
    }

    @Test
    fun `dilate grows a single point into a round patch`() {
        val mask = BooleanArray(size * size).also { it[20 * size + 20] = true }
        val grown = FeatherMath.dilate(mask, size, size, 3)
        grown[20 * size + 23] shouldBe true
        grown[20 * size + 24] shouldBe false
        grown[23 * size + 23] shouldBe false
    }

    @Test
    fun `reflect padding mirrors positions back inside the window`() {
        FeatherMath.reflect(-1, 10) shouldBe 1
        FeatherMath.reflect(10, 10) shouldBe 8
        FeatherMath.reflect(5, 10) shouldBe 5
    }

    @Test
    fun `blur keeps a flat plane unchanged`() {
        val flat = FloatArray(100) { 200f }
        FeatherMath.blur(flat, 10, 10, 2).all { kotlin.math.abs(it - 200f) < 0.01f } shouldBe true
    }
}
// KMK <--
