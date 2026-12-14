package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test

class CleanBackgroundTest {

    private fun missing(vararg covered: IntArray) =
        CleanBackground.uncovered(intArrayOf(100, 100, 300, 200), covered.toList())?.toList()

    @Test
    fun `only what was never rebuilt is left`() {
        missing() shouldBe listOf(100, 100, 300, 200)
        missing(intArrayOf(90, 90, 310, 210)) shouldBe null
        missing(intArrayOf(104, 103, 297, 198)) shouldBe null
        missing(intArrayOf(90, 90, 200, 210)) shouldBe listOf(200, 100, 300, 200)
        missing(intArrayOf(90, 90, 200, 210), intArrayOf(200, 90, 310, 210)) shouldBe null
    }

    @Test
    fun `a patch keeps only what the repair changed`() {
        CleanBackground.changesOnly(intArrayOf(-1, -16777216, -1), intArrayOf(-1, -1, -1)).toList() shouldBe
            listOf(0, -1, 0)
    }

    @Test
    fun `permit goes to a nearer page between two model runs`() = runTest {
        val gate = PriorityGate()
        val order = mutableListOf<String>()
        gate.acquire { 5 }
        val nearer = launch {
            gate.acquire { 0 }
            order.add("nearer")
            gate.release()
        }
        yield()
        gate.yieldTo { 5 }
        order.add("back")
        nearer.join()
        order shouldBe listOf("nearer", "back")
    }
}
