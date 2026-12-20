package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class StripOrderTest {

    @Test
    fun `a tall page is cut into the strips the reading uses`() {
        StripOrder.count(10_000, 1500, 100) shouldBe 7
        StripOrder.count(1_600, 1500, 100) shouldBe 1
        StripOrder.count(1_601, 1500, 100) shouldBe 2
        StripOrder.count(500, 1500, 100) shouldBe 1
    }

    @Test
    fun `without a focus the strips go from the top down`() {
        val done = BooleanArray(4)
        val order = ArrayList<Int>()
        var next = StripOrder.next(done, -1, 0)
        while (next >= 0) {
            order += next
            done[next] = true
            next = StripOrder.next(done, -1, 0)
        }
        order shouldBe listOf(0, 1, 2, 3)
    }

    @Test
    fun `the reader's strip goes first, then below it, then what is above`() {
        val done = BooleanArray(7)
        val order = ArrayList<Int>()
        var next = StripOrder.next(done, -1, 3)
        while (next >= 0) {
            order += next
            done[next] = true
            next = StripOrder.next(done, -1, 3)
        }
        order shouldBe listOf(3, 4, 5, 6, 0, 1, 2)
    }

    @Test
    fun `the reader scrolling on moves the reading to where they are`() {
        val done = booleanArrayOf(true, true, false, false, false, false, false)
        StripOrder.next(done, 2, 0) shouldBe 3 // reading strip 2, still at the top: carry on in order
        StripOrder.next(done, 2, 5) shouldBe 5 // they have scrolled to strip 5: jump there
        done[5] = true
        StripOrder.next(done, -1, 5) shouldBe 6
        done[6] = true
        StripOrder.next(done, -1, 5) shouldBe 2
    }

    @Test
    fun `no strip is left when all are read`() {
        StripOrder.next(booleanArrayOf(true, true), -1, 1) shouldBe -1
        StripOrder.next(booleanArrayOf(false), 0, 0) shouldBe -1
    }

    @Test
    fun `in order every line is settled`() {
        val done = booleanArrayOf(true, true, false, false)
        // a line at the bottom edge of strip 1 is the reading's own front: left to the read-down-to cut
        StripOrder.settled(2_900, 3_050, 2_975, done, 1500, 300) shouldBe true
        StripOrder.settled(100, 200, 150, done, 1500, 300) shouldBe true
    }

    @Test
    fun `a line at the edge of a strip whose neighbour is unread is held back`() {
        // strips 3 and 4 read first; the reader's strip 3 starts at row 4500
        val done = booleanArrayOf(false, false, false, true, true, false, false)
        StripOrder.settled(4_520, 4_600, 4_560, done, 1500, 300) shouldBe false // top edge of 3, strip 2 unread
        StripOrder.settled(5_000, 5_100, 5_050, done, 1500, 300) shouldBe true // well inside strip 3
        StripOrder.settled(6_200, 6_300, 6_250, done, 1500, 300) shouldBe true // strip 4's top: strip 3 is read
        // after the top is read, strip 1's bottom edge borders the unread strip 2
        val later = booleanArrayOf(true, true, false, true, true, false, false)
        StripOrder.settled(2_800, 2_950, 2_875, later, 1500, 300) shouldBe false
        StripOrder.settled(1_700, 1_800, 1_750, later, 1500, 300) shouldBe true
    }
}
// KMK <--
