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
}
// KMK <--
