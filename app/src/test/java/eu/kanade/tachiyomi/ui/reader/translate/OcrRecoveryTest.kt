package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class OcrRecoveryTest {

    private fun area(l: Int, t: Int, r: Int, b: Int) = OcrRecovery.Area(l, t, r, b)

    @Test
    fun `only long thin boxes look like a line of lettering`() {
        OcrRecovery.looksLikeLine(OcrRecovery.Area(100, 100, 420, 130)) shouldBe true
        OcrRecovery.looksLikeLine(OcrRecovery.Area(552, 2257, 781, 2518)) shouldBe false
        OcrRecovery.looksLikeLine(OcrRecovery.Area(38, 9391, 115, 9419)) shouldBe false
    }

    @Test
    fun `a candidate with a line inside is resolved and one with none is not`() {
        val read = listOf(area(100, 100, 180, 130))
        val candidates = listOf(area(90, 90, 200, 140), area(400, 400, 440, 420))
        val missing = OcrRecovery.unresolved(candidates, read)
        missing.size shouldBe 1
        missing.single().left shouldBe 400
    }

    @Test
    fun `a region pass is incomplete when any detected candidate remains unread`() {
        val candidates = listOf(area(10, 10, 60, 40), area(200, 200, 260, 240))
        OcrRecovery.isComplete(candidates, listOf(area(12, 12, 58, 38))) shouldBe false
        OcrRecovery.isComplete(candidates, listOf(area(12, 12, 58, 38), area(205, 205, 255, 235))) shouldBe true
        OcrRecovery.isComplete(candidates, emptyList()) shouldBe false
        OcrRecovery.isComplete(emptyList(), emptyList()) shouldBe false
    }

    @Test
    fun `a one-character bubble counts as read`() {
        OcrRecovery.unresolved(listOf(area(50, 50, 70, 70)), listOf(area(52, 52, 68, 68))).size shouldBe 0
    }

    @Test
    fun `a line that only touches a candidate does not resolve it`() {
        OcrRecovery.unresolved(listOf(area(0, 0, 100, 100)), listOf(area(95, 95, 300, 300))).size shouldBe 1
    }

    @Test
    fun `the budget grows with the reading mode`() {
        val fast = OcrRecovery.budgetFor(0)
        val balanced = OcrRecovery.budgetFor(1)
        val accurate = OcrRecovery.budgetFor(2)
        (fast.maxRegions < balanced.maxRegions && balanced.maxRegions < accurate.maxRegions) shouldBe true
        (fast.attempts < balanced.attempts && balanced.attempts < accurate.attempts) shouldBe true
        (fast.enlarge <= balanced.enlarge && balanced.enlarge <= accurate.enlarge) shouldBe true
        (fast.timeMs < balanced.timeMs && balanced.timeMs < accurate.timeMs) shouldBe true
        fast.latinModel shouldBe false
        balanced.latinModel shouldBe true
        balanced.secondEngine shouldBe false
        accurate.secondEngine shouldBe true
    }

    @Test
    fun `stacked missing lines become one retry crop and adjacent bubbles remain separate`() {
        val firstBubble = listOf(
            area(120, 100, 300, 128),
            area(95, 132, 325, 160),
            area(90, 164, 330, 192),
            area(112, 196, 308, 224),
            area(130, 228, 290, 256),
        )
        val adjacentBubble = listOf(
            area(350, 100, 520, 128),
            area(360, 132, 510, 160),
        )

        val groups = OcrRecovery.groupVerticalLines(firstBubble + adjacentBubble)

        groups.size shouldBe 2
        groups[0].left shouldBe 90
        groups[0].top shouldBe 100
        groups[0].right shouldBe 330
        groups[0].bottom shouldBe 256
        groups[1].left shouldBe 350
        groups[1].top shouldBe 100
        groups[1].right shouldBe 520
        groups[1].bottom shouldBe 160
    }

    @Test
    fun `partial horizontal overlap does not merge neighbouring bubbles`() {
        val first = area(100, 100, 300, 128)
        val neighbour = area(220, 132, 420, 160)

        val groups = OcrRecovery.groupVerticalLines(listOf(first, neighbour))

        groups.size shouldBe 2
    }

    @Test
    fun `the plan joins missing and doubtful regions without repeats within the budget`() {
        val region = area(10, 10, 60, 40)
        val plan = OcrRecovery.plan(listOf(region), listOf(area(12, 12, 58, 38), area(200, 200, 260, 240)), OcrRecovery.budgetFor(0))
        plan.size shouldBe 2
        val many = (0 until 30).map { area(it * 100, 0, it * 100 + 50, 30) }
        OcrRecovery.plan(emptyList(), many, OcrRecovery.budgetFor(1)).size shouldBe OcrRecovery.budgetFor(1).maxRegions
        // Unread places are never dropped for the mode's budget.
        OcrRecovery.plan(many, emptyList(), OcrRecovery.budgetFor(0)).size shouldBe 30
    }

    @Test
    fun `a recovered line touching its neighbour is still added, a repeated one is not`() {
        val held = area(10, 10, 110, 50)
        val touching = area(10, 35, 110, 90)
        val repeated = area(12, 12, 108, 48)
        val merged = OcrRecovery.mergeRecovered(
            current = listOf(held),
            old = emptyList(),
            best = listOf(repeated, touching),
            better = true,
            missing = listOf(area(10, 55, 110, 90)),
            area = { it },
        )
        merged shouldBe listOf(held, touching)
    }

    @Test
    fun `the crop has a margin of half the short side and stays on the page`() {
        val crop = OcrRecovery.cropFor(area(100, 100, 140, 120), 1000, 1000)
        crop.left shouldBe 90
        crop.top shouldBe 90
        crop.right shouldBe 150
        crop.bottom shouldBe 130
        val edge = OcrRecovery.cropFor(area(0, 0, 30, 20), 1000, 1000)
        edge.left shouldBe 0
        edge.top shouldBe 0
        val wide = OcrRecovery.cropFor(area(100, 100, 600, 500), 1000, 1000)
        wide.left shouldBe 60
    }

    @Test
    fun `the enlargement rises with each attempt and respects the pixel budget`() {
        val budget = OcrRecovery.budgetFor(2)
        val crop = area(0, 0, 100, 100)
        val first = OcrRecovery.scaleFor(crop, budget, 0, 2_000_000L)
        val second = OcrRecovery.scaleFor(crop, budget, 1, 2_000_000L)
        (second > first) shouldBe true
        (OcrRecovery.scaleFor(crop, budget, 9, 2_000_000L) <= OcrRecovery.MAX_ENLARGE) shouldBe true
        val bounded = OcrRecovery.scaleFor(area(0, 0, 1000, 1000), budget, 0, 1_000_000L)
        bounded shouldBe 1f
    }
}
