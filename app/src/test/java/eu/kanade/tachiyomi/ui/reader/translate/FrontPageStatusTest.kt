package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class FrontPageStatusTest {

    private fun tracker() = FrontPageStatus("idle") { it.startsWith("working") }

    @Test
    fun `a page read in the background never shows as working`() {
        val tracker = tracker()
        var rank = 3
        tracker.start({ rank }, "working")
        tracker.current() shouldBe "idle"
    }

    @Test
    fun `the page in front shows its own progress and then done`() {
        val tracker = tracker()
        val front = tracker.start({ 0 }, "working-ocr")
        tracker.current() shouldBe "working-ocr"
        tracker.update(front, "working-draw")
        tracker.current() shouldBe "working-draw"
        tracker.finish(front, "done")
        tracker.current() shouldBe "done"
    }

    @Test
    fun `background work does not hide that the front page is finished`() {
        val tracker = tracker()
        val front = tracker.start({ 0 }, "working")
        tracker.start({ 4 }, "working")
        tracker.finish(front, "done")
        tracker.current() shouldBe "done"
    }

    @Test
    fun `a page translated ahead shows done on arrival and never scans`() {
        val tracker = tracker()
        var rank = 1
        val job = tracker.start({ rank }, "working")
        tracker.finish(job, "done")
        tracker.current() shouldBe "idle"
        rank = 0
        tracker.current() shouldBe "done"
    }

    @Test
    fun `a job started for the next page becomes the front job when the reader turns to it`() {
        val tracker = tracker()
        var rank = 1
        tracker.start({ rank }, "working-ocr")
        tracker.current() shouldBe "idle"
        rank = 0
        tracker.current() shouldBe "working-ocr"
    }

    @Test
    fun `leaving a finished page for another shows nothing until that one reports`() {
        val tracker = tracker()
        var rank = 0
        val job = tracker.start({ rank }, "working")
        tracker.finish(job, "done")
        tracker.current() shouldBe "done"
        rank = 1
        tracker.current() shouldBe "idle"
    }

    @Test
    fun `a busy front job wins over a finished one`() {
        val tracker = tracker()
        val first = tracker.start({ 0 }, "working")
        tracker.finish(first, "done")
        tracker.start({ 0 }, "working-manual")
        tracker.current() shouldBe "working-manual"
    }
}
