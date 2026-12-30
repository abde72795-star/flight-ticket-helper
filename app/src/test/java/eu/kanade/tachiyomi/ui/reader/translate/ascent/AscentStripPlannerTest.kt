package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentStripPlannerTest {

    private class Page(val index: Int)

    private fun pages(count: Int): List<Page> = List(count) { Page(it) }

    private fun image(page: Page): ByteArray = byteArrayOf(page.index.toByte())

    private fun plan(
        pages: List<Page>,
        current: Page,
        missing: Set<Int> = emptySet(),
        tall: Boolean = false,
    ): AscentStripPlanner.Plan<Page>? = AscentStripPlanner.plan(
        pages = pages,
        currentPage = current,
        currentImage = image(current),
        keyOf = { page, bytes -> "p${page.index}:${bytes.size}" },
        readPage = { page -> if (page.index in missing) null else image(page) },
        isManyScreensTall = { tall },
    )

    @Test
    fun \`middle group keeps one context page around four core pages\`() {
        val pages = pages(10)
        val result = requireNotNull(plan(pages, pages[5]))

        result.pages.map { it.index } shouldBe listOf(3, 4, 5, 6, 7, 8)
        result.want shouldBe 2
        result.coreFrom shouldBe 1
        result.coreTo shouldBe 5
        result.moreAbove shouldBe true
        result.moreBelow shouldBe true
        result.nextKeys shouldBe listOf("p9:1")
        result.nextImages.size shouldBe 1
    }

    @Test
    fun \`first group has no upper context and follow ups stop at eight pages\`() {
        val pages = pages(20)
        val result = requireNotNull(plan(pages, pages[1]))

        result.pages.map { it.index } shouldBe listOf(0, 1, 2, 3, 4)
        result.want shouldBe 1
        result.coreFrom shouldBe 0
        result.coreTo shouldBe 4
        result.moreAbove shouldBe false
        result.moreBelow shouldBe true
        result.nextKeys.size shouldBe 8
        result.nextKeys.first() shouldBe "p5:1"
        result.nextKeys.last() shouldBe "p12:1"
    }

    @Test
    fun \`last group uses its previous context and reports no pages below\`() {
        val pages = pages(7)
        val result = requireNotNull(plan(pages, pages[6]))

        result.pages.map { it.index } shouldBe listOf(3, 4, 5, 6)
        result.want shouldBe 3
        result.coreFrom shouldBe 1
        result.coreTo shouldBe 4
        result.moreAbove shouldBe true
        result.moreBelow shouldBe false
        result.nextKeys shouldBe emptyList()
    }

    @Test
    fun \`missing page breaks contiguous expansion in that direction\`() {
        val pages = pages(9)
        val result = requireNotNull(plan(pages, pages[4], missing = setOf(5)))

        result.pages.map { it.index } shouldBe listOf(3, 4)
        result.want shouldBe 1
        result.coreFrom shouldBe 1
        result.coreTo shouldBe 2
        result.moreAbove shouldBe true
        result.moreBelow shouldBe true
        result.nextKeys shouldBe emptyList()
    }

    @Test
    fun \`single available image is accepted only for tall pages\`() {
        val pages = pages(8)

        plan(pages, pages[2], missing = setOf(1, 3, 4)) shouldBe null

        val tall = requireNotNull(
            plan(pages, pages[2], missing = setOf(1, 3, 4), tall = true),
        )
        tall.pages.map { it.index } shouldBe listOf(2)
        tall.want shouldBe 0
        tall.coreFrom shouldBe 0
        tall.coreTo shouldBe 1
        tall.moreAbove shouldBe true
        tall.moreBelow shouldBe true
    }

    @Test
    fun \`one page chapters and a non-identical current page are not processed\`() {
        val one = pages(1)
        plan(one, one[0]) shouldBe null

        val chapter = pages(4)
        plan(chapter, Page(2)) shouldBe null
    }
}
