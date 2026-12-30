package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentRetryAllowanceTest {
    @Test
    fun failureBackoffUsesLinearStepsAndCapsAtTheSourceMaximum() {
        val retries = AscentRetryAllowance()

        retries.failed("page", 0L) shouldBe 5_000L
        retries.due(5_000L).shouldContainExactly("page")

        retries.failed("page", 5_000L) shouldBe 10_000L
        retries.due(15_000L).shouldContainExactly("page")

        retries.failed("page", 15_000L) shouldBe 15_000L
        retries.due(30_000L).shouldContainExactly("page")

        retries.failed("page", 30_000L) shouldBe 20_000L
        retries.due(50_000L).shouldContainExactly("page")

        retries.failed("page", 50_000L) shouldBe 25_000L
        retries.due(75_000L).shouldContainExactly("page")

        retries.failed("page", 75_000L) shouldBe 30_000L
        retries.due(105_000L).shouldContainExactly("page")

        retries.failed("page", 105_000L) shouldBe 30_000L
    }

    @Test
    fun anEarlierPageCanMoveTheSinglePendingTimerForward() {
        val retries = AscentRetryAllowance()

        retries.failed("same", 0L) shouldBe 5_000L
        retries.due(5_000L).shouldContainExactly("same")

        retries.failed("same", 5_000L) shouldBe 10_000L
        retries.failed("new", 6_000L) shouldBe 5_000L

        retries.due(11_000L).toSet() shouldBe setOf("same", "new")
    }

    @Test
    fun answeredRestoresRetryAllowanceAndSchedulesRemainingPages() {
        val retries = AscentRetryAllowance(max = 1)

        retries.failed("first", 0L) shouldBe 5_000L
        retries.failed("second", 1_000L).shouldBeNull()

        retries.answered(2_000L).shouldBeNull()
        retries.due(5_000L).toSet() shouldBe setOf("first", "second")

        retries.failed("fresh", 6_000L) shouldBe 5_000L
    }

    @Test
    fun worthWaitingUsesTheSourceTwentySecondHorizonAndPendingWindow() {
        val retries = AscentRetryAllowance()

        retries.failed("page", 1_000L) shouldBe 5_000L
        retries.worthWaiting("page") shouldBe true
        retries.worthWaiting("missing") shouldBe false

        retries.failed("page", 6_000L).shouldBeNull()
        retries.worthWaiting("page") shouldBe true

        retries.failed("page", 11_000L).shouldBeNull()
        retries.worthWaiting("page") shouldBe false
    }

    @Test
    fun settledAndAfreshRemoveRetryState() {
        val retries = AscentRetryAllowance()

        retries.failed("page", 1_000L) shouldBe 5_000L
        retries.isUnsettled("page") shouldBe true
        retries.settled("page") shouldBe true
        retries.isUnsettled("page") shouldBe false
        retries.settled("page") shouldBe false

        retries.failed("other", 2_000L).shouldBeNull()
        retries.afresh("other")
        retries.isUnsettled("other") shouldBe false
        retries.due(100_000L).shouldBeEmpty()
    }

    @Test
    fun clearResetsFailuresAndPendingAllowance() {
        val retries = AscentRetryAllowance(max = 1)

        retries.failed("page", 1_000L) shouldBe 5_000L
        retries.clear()

        retries.isUnsettled("page") shouldBe false
        retries.next(2_000L).shouldBeNull()
        retries.failed("fresh", 2_000L) shouldBe 5_000L
    }
}
