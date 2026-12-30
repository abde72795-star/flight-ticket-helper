package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentReaderSchedulingTest {
    @Test
    fun \`below respects stitch flag and page boundaries\`() {
        AscentAheadFetches.below(2, 5, true) shouldBe 3
        AscentAheadFetches.below(4, 5, true) shouldBe null
        AscentAheadFetches.below(-1, 5, true) shouldBe null
        AscentAheadFetches.below(2, 5, false) shouldBe null
    }

    @Test
    fun \`pageOf removes only the strip suffix\`() {
        AscentAheadFetches.pageOf("chapter/page#strip-2") shouldBe "chapter/page"
        AscentAheadFetches.pageOf("chapter/page") shouldBe "chapter/page"
        AscentAheadFetches.pageOf("#strip-2") shouldBe ""
    }

    @Test
    fun \`readyRun returns the contiguous ready prefix\`() {
        AscentAheadFetches.readyRun(6) { it < 3 } shouldBe 3
        AscentAheadFetches.readyRun(4) { true } shouldBe 4
        AscentAheadFetches.readyRun(4) { false } shouldBe 0
        AscentAheadFetches.readyRun(0) { true } shouldBe 0
    }

    @Test
    fun \`toAsk skips complete and already fetching pages\`() {
        val keys = listOf("p0", "p1", "p2", "p3", "p4")
        val complete = setOf(0, 2)
        val fetching = setOf("p3")
        AscentAheadFetches.toAsk(keys, 1, { it in complete }, { it in fetching }) shouldBe listOf(1, 4)
    }

    @Test
    fun \`toAsk returns empty for an invalid starting index\`() {
        val keys = listOf("p0", "p1")
        AscentAheadFetches.toAsk(keys, -1, { false }, { false }) shouldBe emptyList()
        AscentAheadFetches.toAsk(keys, 2, { false }, { false }) shouldBe emptyList()
    }

    @Test
    fun \`toLetGo compares page identity and preserves request order\`() {
        val requests = listOf("page-a#top", "page-b#bottom", "page-c#whole")
        AscentAheadFetches.toLetGo(requests, setOf("page-a", "page-c")) shouldBe listOf("page-b#bottom")
    }

    @Test
    fun \`retry state follows the original two six and fifteen second delays\`() {
        var now = 10_000L
        val retries = AscentPageRetries { now }

        retries.waitBeforeRetry(4) shouldBe null
        retries.take(4) shouldBe false
        retries.failed(4)
        retries.waitBeforeRetry(4) shouldBe 2_000L
        retries.take(4) shouldBe false

        now += 2_000L
        retries.waitBeforeRetry(4) shouldBe 0L
        retries.take(4) shouldBe true

        retries.failed(4)
        retries.waitBeforeRetry(4) shouldBe 6_000L
        now += 5_999L
        retries.take(4) shouldBe false
        now += 1L
        retries.take(4) shouldBe true

        retries.failed(4)
        retries.waitBeforeRetry(4) shouldBe 15_000L
        now += 15_000L
        retries.take(4) shouldBe true

        retries.failed(4)
        retries.waitBeforeRetry(4) shouldBe null
        retries.take(4) shouldBe false
    }

    @Test
    fun \`permanent failure disables retry until the page is reset\`() {
        var now = 100L
        val retries = AscentPageRetries { now }

        retries.failedForGood(7)
        retries.waitBeforeRetry(7) shouldBe null
        retries.take(7) shouldBe false

        retries.loaded(7)
        retries.waitBeforeRetry(7) shouldBe null
        retries.failed(7)
        now += 2_000L
        retries.take(7) shouldBe true

        retries.failedForGood(7)
        retries.waitBeforeRetry(7) shouldBe null
        retries.reset(7)
        retries.waitBeforeRetry(7) shouldBe null
    }
}
