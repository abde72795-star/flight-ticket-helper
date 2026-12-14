package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class ProgressiveReadingTest {

    private fun text(length: Int) = "a".repeat(length)

    @Test
    fun `nothing is sent until the first batch is full`() {
        ProgressiveReading.readyCount(listOf(text(150), text(200)), 0) shouldBe 0
        ProgressiveReading.readyCount(listOf(text(150), text(260)), 0) shouldBe 2
    }

    @Test
    fun `the first batch stops before the text that does not fit`() {
        ProgressiveReading.readyCount(listOf(text(300), text(100), text(300)), 0) shouldBe 2
    }

    @Test
    fun `the second batch waits for seven hundred characters`() {
        ProgressiveReading.readyCount(listOf(text(500)), 1) shouldBe 0
        ProgressiveReading.readyCount(listOf(text(500), text(210)), 1) shouldBe 2
    }

    @Test
    fun `texts near the unread part are not settled`() {
        ProgressiveReading.settledAbove(1600, listOf(30, 32, 34)) shouldBe 1504
        ProgressiveReading.settledAbove(1600, listOf(80, 80, 80)) shouldBe 1440
    }
}
// KMK <--
