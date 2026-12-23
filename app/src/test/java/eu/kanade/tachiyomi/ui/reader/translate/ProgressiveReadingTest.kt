package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class ProgressiveReadingTest {

    private fun text(length: Int) = "a".repeat(length)

    @Test
    fun firstPartialBatchIsDispatchedAfterItsQuietWindow() {
        ProgressiveReading.readyCount(listOf(text(150), text(200)), 0) shouldBe 0
        ProgressiveReading.readyCount(listOf(text(150), text(200)), 0, flushPartial = true) shouldBe 2
        ProgressiveReading.readyCount(listOf(text(150), text(260)), 0) shouldBe 1
    }

    @Test
    fun `the first batch stops before the text that does not fit`() {
        ProgressiveReading.readyCount(listOf(text(300), text(100), text(300)), 0) shouldBe 2
    }

    @Test
    fun `the second batch waits for seven hundred characters`() {
        ProgressiveReading.readyCount(listOf(text(500)), 1) shouldBe 0
        ProgressiveReading.readyCount(listOf(text(500), text(200)), 1) shouldBe 2
    }

    @Test
    fun `partial batches respect 100 and 400 character send floors`() {
        ProgressiveReading.readyCount(listOf(text(99)), 0, flushPartial = true) shouldBe 0
        ProgressiveReading.readyCount(listOf(text(100)), 0, flushPartial = true) shouldBe 1
        ProgressiveReading.readyCount(listOf(text(399)), 1, flushPartial = true) shouldBe 0
        ProgressiveReading.readyCount(listOf(text(400)), 1, flushPartial = true) shouldBe 1
        ProgressiveReading.readyCount(listOf(text(50)), 2, forceFinal = true) shouldBe 1
    }

    @Test
    fun `texts near the unread part are not settled`() {
        ProgressiveReading.settledAbove(1600, listOf(30, 32, 34)) shouldBe 1504
        ProgressiveReading.settledAbove(1600, listOf(80, 80, 80)) shouldBe 1440
        ProgressiveReading.settledAbove(500, listOf(30, 32, 34), cleanCut = true) shouldBe 468
    }

    @Test
    fun `a normal page is cut into bands inside its gutters`() {
        val clear = BooleanArray(1500)
        for (y in 0 until 30) clear[y] = true
        for (y in 480 until 520) clear[y] = true
        for (y in 980 until 1000) clear[y] = true

        ProgressiveReading.cutRows(clear) shouldBe listOf(500, 990)
    }

    @Test
    fun `no band is shorter than the least and short runs are not cut`() {
        ProgressiveReading.cutRows(BooleanArray(700) { true }) shouldBe emptyList<Int>()
        ProgressiveReading.cutRows(BooleanArray(1500) { it in 700..703 }) shouldBe emptyList<Int>()
        ProgressiveReading.cutRows(BooleanArray(1000) { it < 600 }) shouldBe listOf(400)
    }

    @Test
    fun `lettering on a row makes it unfit for a cut`() {
        val white = IntArray(100) { 0xFFFFFF }
        ProgressiveReading.uniform(white, 0, 100) shouldBe true
        white[50] = 0
        ProgressiveReading.uniform(white, 0, 100) shouldBe false
    }
}
// KMK <--
