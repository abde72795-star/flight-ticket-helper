package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentA5pWindowPolicyTest {


    @Test
    fun singleSliceNeighbourRequiresMatchingWidthAndExactlyOneSlice() {
        val pages = mapOf(
            0 to AscentImageDimensions.Dimensions(80, 300),
            1 to AscentImageDimensions.Dimensions(80, 500),
            2 to AscentImageDimensions.Dimensions(120, 300),
        )
        AscentA5pWindowPolicy.singleSliceNeighbourDimensions(
            pageCount = 3,
            pageIndex = 0,
            expectedWidth = 80,
            dimensionsAt = pages::get,
        ) shouldBe pages[0]

        AscentA5pWindowPolicy.singleSliceNeighbourDimensions(
            pageCount = 3,
            pageIndex = 1,
            expectedWidth = 80,
            dimensionsAt = pages::get,
        ) shouldBe null

        AscentA5pWindowPolicy.singleSliceNeighbourDimensions(
            pageCount = 3,
            pageIndex = 2,
            expectedWidth = 80,
            dimensionsAt = pages::get,
        ) shouldBe null

        AscentA5pWindowPolicy.singleSliceNeighbourDimensions(
            pageCount = 3,
            pageIndex = 3,
            expectedWidth = 80,
            dimensionsAt = pages::get,
        ) shouldBe null
    }

    @Test
    fun splitSliceNeighbourRequiresMoreThanOneSliceAndMatchingWidth() {
        val pages = mapOf(
            0 to AscentImageDimensions.Dimensions(80, 500),
            1 to AscentImageDimensions.Dimensions(100, 500),
            2 to AscentImageDimensions.Dimensions(80, 300),
        )
        AscentA5pWindowPolicy.splitSliceNeighbourDimensions(
            pageCount = 3,
            pageIndex = 0,
            expectedWidth = 80,
            dimensionsAt = pages::get,
        ) shouldBe pages[0]

        AscentA5pWindowPolicy.splitSliceNeighbourDimensions(
            pageCount = 3,
            pageIndex = 1,
            expectedWidth = 80,
            dimensionsAt = pages::get,
        ) shouldBe null

        AscentA5pWindowPolicy.splitSliceNeighbourDimensions(
            pageCount = 3,
            pageIndex = 2,
            expectedWidth = 80,
            dimensionsAt = pages::get,
        ) shouldBe null
    }

    @Test
    fun singleSliceNeighbourBudgetUsesSourceWidthAndCombinedByteCount() {
        val current = AscentImageDimensions.Dimensions(80, 300)
        val fitting = AscentImageDimensions.Dimensions(80, 200)
        val tooWide = AscentImageDimensions.Dimensions(100, 200)

        AscentA5pWindowPolicy.canAppendSingleSliceNeighbour(
            current,
            currentWorkingBytes = 20_000,
            budgetBytes = 40_000,
            neighbour = fitting,
        ) shouldBe true

        AscentA5pWindowPolicy.canAppendSingleSliceNeighbour(
            current,
            currentWorkingBytes = 20_000,
            budgetBytes = 35_000,
            neighbour = fitting,
        ) shouldBe false

        AscentA5pWindowPolicy.canAppendSingleSliceNeighbour(
            current,
            currentWorkingBytes = 20_000,
            budgetBytes = 40_000,
            neighbour = tooWide,
        ) shouldBe false

        AscentA5pWindowPolicy.canAppendSingleSliceNeighbour(
            current,
            currentWorkingBytes = 20_000,
            budgetBytes = 40_000,
            neighbour = null,
        ) shouldBe false
    }

    @Test
    fun expandsBudgetOnlyWhenTheCombinedAllocationFitsTheExpandedCeiling() {
        AscentA5pWindowPolicy.chooseWorkingBudget(
            baseBudgetBytes = 6_000_000,
            expandedBudgetBytes = 12_000_000,
            currentWorkingBytes = 5_000_000,
            neighbourWorkingBytes = 3_000_000,
        ) shouldBe 8_000_000

        AscentA5pWindowPolicy.chooseWorkingBudget(
            baseBudgetBytes = 6_000_000,
            expandedBudgetBytes = 12_000_000,
            currentWorkingBytes = 5_000_000,
            neighbourWorkingBytes = 7_000_000,
        ) shouldBe 6_000_000
    }

    @Test
    fun doesNotExpandWhenCurrentOrNeighbourAllocationIsInvalid() {
        AscentA5pWindowPolicy.chooseWorkingBudget(6, 12, 0, 3) shouldBe 6
        AscentA5pWindowPolicy.chooseWorkingBudget(6, 12, 7, 3) shouldBe 6
        AscentA5pWindowPolicy.chooseWorkingBudget(6, 12, 4, 0) shouldBe 6
    }

    @Test
    fun budgetOverflowFallsBackToTheBaseLimit() {
        AscentA5pWindowPolicy.chooseWorkingBudget(
            baseBudgetBytes = Long.MAX_VALUE - 4,
            expandedBudgetBytes = Long.MAX_VALUE,
            currentWorkingBytes = Long.MAX_VALUE - 2,
            neighbourWorkingBytes = 9,
        ) shouldBe Long.MAX_VALUE - 4
    }

    @Test
    fun pageOrderStartsAtCurrentAndInterleavesBackwardsFirst() {
        AscentA5pWindowPolicy.pageOrder(
            currentIndex = 4,
            firstIndex = 0,
            endExclusive = 9,
            backwardFirst = true,
        ) shouldBe listOf(4, 3, 5, 2, 6, 1, 7, 0, 8)
    }

    @Test
    fun pageOrderInterleavesForwardsFirstWhenRequested() {
        AscentA5pWindowPolicy.pageOrder(
            currentIndex = 4,
            firstIndex = 0,
            endExclusive = 9,
            backwardFirst = false,
        ) shouldBe listOf(4, 5, 3, 6, 2, 7, 1, 8, 0)
    }

    @Test
    fun pageOrderSupportsPartialWindowsAtChapterEdges() {
        AscentA5pWindowPolicy.pageOrder(
            currentIndex = 0,
            firstIndex = 0,
            endExclusive = 4,
            backwardFirst = true,
        ) shouldBe listOf(0, 1, 2, 3)

        AscentA5pWindowPolicy.pageOrder(
            currentIndex = 3,
            firstIndex = 0,
            endExclusive = 4,
            backwardFirst = false,
        ) shouldBe listOf(3, 2, 1, 0)
    }
}
