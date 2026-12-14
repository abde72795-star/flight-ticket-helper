package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class PageOrderTest {

    @Test
    fun `current page comes first, then the pages ahead, then the next chapter`() {
        PageOrder.moveTo(chapterId = 1L, index = 5, nextChapterId = 2L)
        val ranks = listOf(1L to 5, 1L to 6, 1L to 8, 1L to 4, 2L to 0, 1L to 20, 1L to 0)
            .map { (chapter, index) -> PageOrder.rank(chapter, index) }
        ranks shouldBe ranks.sorted()
    }

    @Test
    fun `only the first two selected chapter pages use quick OCR`() {
        PageOrder.moveTo(chapterId = 1L, index = 0, nextChapterId = 2L)
        PageOrder.isQuickPage() shouldBe true
        PageOrder.moveTo(chapterId = 1L, index = 1, nextChapterId = 2L)
        PageOrder.isQuickPage() shouldBe true
        PageOrder.moveTo(chapterId = 1L, index = 2, nextChapterId = 2L)
        PageOrder.isQuickPage() shouldBe false
        PageOrder.moveTo(chapterId = 2L, index = 0, nextChapterId = null)
        PageOrder.isQuickPage() shouldBe true
    }

    @Test
    fun `future pairs include the selected page and only queue its unseen partner`() {
        PageOrder.upcomingPairs(0, 6) shouldBe listOf(listOf(1), listOf(2, 3), listOf(4, 5))
        PageOrder.upcomingPairs(1, 6) shouldBe listOf(listOf(2, 3), listOf(4, 5))
        PageOrder.upcomingPairs(2, 6) shouldBe listOf(listOf(3), listOf(4, 5))
        PageOrder.upcomingPairs(5, 6) shouldBe emptyList()
        PageOrder.upcomingPairs(-1, 3) shouldBe listOf(listOf(0, 1), listOf(2))
    }

    @Test
    fun `look ahead continues into the next chapter`() {
        PageOrder.upcoming(2, 10) shouldBe (3..7).map { false to it }
        PageOrder.upcoming(8, 10) shouldBe listOf(false to 9) + (0..3).map { true to it }
    }

    @Test
    fun `gate serves the lowest priority first and skips cancelled waiters`() = runBlocking {
        val gate = PriorityGate()
        val served = mutableListOf<Int>()
        gate.acquire { 0 }
        val jobs = listOf(3, 1, 2).map { priority ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                gate.acquire { priority }
                served.add(priority)
                gate.release()
            }
        }
        jobs[1].cancel()
        jobs[1].join()
        gate.release()
        jobs.forEach { it.join() }
        served shouldBe listOf(2, 3)
    }
}
