package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentA5pSliceRangePlannerTest {

    @Test
    fun currentSliceIsFirstThenForwardPairsThenBackwardPairs() {
        AscentA5pSliceRangePlanner.pendingRanges(
            sliceCount = 9,
            readingAt = 0.44f,
            alreadyDone = BooleanArray(9),
        ) shouldBe listOf(
            3..3,
            4..5,
            6..7,
            8..8,
            1..2,
            0..0,
        )
    }

    @Test
    fun completedSlicesAreSkippedAndAdjacentPendingSlicesArePaired() {
        val done = booleanArrayOf(
            true, false, false, true, false, false, false, true,
        )

        AscentA5pSliceRangePlanner.pendingRanges(
            sliceCount = done.size,
            readingAt = 0.5f,
            alreadyDone = done,
        ) shouldBe listOf(
            4..4,
            5..6,
            1..2,
        )
    }

    @Test
    fun completedCurrentSliceDoesNotCreateAPlaceholderRange() {
        val done = BooleanArray(5).apply { this[2] = true }
        AscentA5pSliceRangePlanner.pendingRanges(5, 0.4f, done) shouldBe listOf(
            3..4,
            0..1,
        )
    }

    @Test
    fun readingAtIsClampedToTheFirstOrLastValidSlice() {
        AscentA5pSliceRangePlanner.pendingRanges(
            4,
            -3f,
            BooleanArray(4),
        ).first() shouldBe 0..0

        AscentA5pSliceRangePlanner.pendingRanges(
            4,
            10f,
            BooleanArray(4),
        ).first() shouldBe 3..3
    }

    @Test
    fun emptySliceSetReturnsNoRanges() {
        AscentA5pSliceRangePlanner.pendingRanges(0, 0f, BooleanArray(0)) shouldBe emptyList()
    }
}
