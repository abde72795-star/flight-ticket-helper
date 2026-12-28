package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentSlicesTest {

    @Test
    fun `only pages taller than four widths are sliced`() {
        AscentSlices.count(800, 3200) shouldBe 1
        AscentSlices.count(800, 3201) shouldBe 2
        AscentSlices.count(800, 60_000) shouldBe 30
    }

    @Test
    fun `slices cover every row once and cut on even rows`() {
        val rows = (0 until 3).map { AscentSlices.rows(10_001, 3, it) }
        rows shouldBe listOf(0 to 3332, 3332 to 6666, 6666 to 10_001)
    }

    /** Rows of 10 pixels: flat white where [blank] holds, else half black. */
    private fun page(rows: Int, blank: (Int) -> Boolean) =
        IntArray(rows * 10) { if (blank(it / 10) || it % 10 < 5) -1 else 0 }

    @Test
    fun `a cut moves to the nearest blank band`() {
        val pixels = page(200) { it in 20 until 40 || it in 150 until 190 }
        AscentSlices.quietCut(pixels, 10, 60, 8) shouldBe 36
        AscentSlices.quietCut(pixels, 10, 140, 8) shouldBe 152
        AscentSlices.quietCut(pixels, 10, 170, 8) shouldBe 170
    }

    @Test
    fun `a cut stays put without a band as tall as required`() {
        AscentSlices.quietCut(page(100) { it in 40 until 47 }, 10, 60, 8) shouldBe 60
        AscentSlices.quietCut(page(100) { it in 40 until 48 }, 10, 60, 8) shouldBe 44
    }
}
// KMK <--
