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
    fun `focus cancels pages behind and ranks the visible page before its reserve`() {
        PageOrder.focus(null, 0)
        PageOrder.moveTo(chapterId = 10L, index = 5, nextChapterId = 11L)
        PageOrder.focus(chapterId = 10L, index = 6)

        PageOrder.VISIBLE_WINDOW shouldBe 1
        PageOrder.rank(10L, 6) shouldBe 0
        PageOrder.rank(10L, 7) shouldBe 1
        PageOrder.rank(10L, 5) shouldBe PageOrder.AHEAD + 1
        PageOrder.rank(11L, 0) shouldBe PageOrder.AHEAD + 2
        PageOrder.focus(null, 0)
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

    @Test
    fun selectedPageIdentityIncludesTheChapter() {
        PageOrder.moveTo(chapterId = 55L, index = 7, nextChapterId = 56L)
        PageOrder.selectedPage() shouldBe (55L to 7)
        PageOrder.selectedIndex() shouldBe 7
    }
}
