package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BatchRulesTest {

    @Test
    fun `limits of the three kinds of batch`() {
        BatchRules.minimumFor(0) shouldBe 100
        BatchRules.minimumFor(1) shouldBe 400
        BatchRules.minimumFor(2) shouldBe 300
        BatchRules.minimumFor(7) shouldBe 300
        BatchRules.capFor(0) shouldBe 400
        BatchRules.capFor(1) shouldBe 700
        BatchRules.capFor(5) shouldBe 700
    }

    @Test
    fun `the caps are the ones the planner cuts batches at`() {
        for (batch in 0..6) TranslationBatchPlanner.limitFor(batch) shouldBe BatchRules.capFor(batch)
    }

    @Test
    fun `the first request waits for 100 characters`() {
        BatchRules.mayDispatch(chars = 99, bubbles = 3, batchNumber = 0, pageFinished = false) shouldBe false
        BatchRules.mayDispatch(chars = 100, bubbles = 3, batchNumber = 0, pageFinished = false) shouldBe true
    }

    @Test
    fun `seventy characters go out when four or five bubbles are ready`() {
        BatchRules.mayDispatch(chars = 70, bubbles = 4, batchNumber = 0, pageFinished = false) shouldBe true
        BatchRules.mayDispatch(chars = 70, bubbles = 5, batchNumber = 0, pageFinished = false) shouldBe true
        BatchRules.mayDispatch(chars = 70, bubbles = 3, batchNumber = 0, pageFinished = false) shouldBe false
        BatchRules.mayDispatch(chars = 69, bubbles = 5, batchNumber = 0, pageFinished = false) shouldBe false
    }

    @Test
    fun `the second request waits for 400 and later ones for 300`() {
        BatchRules.mayDispatch(chars = 399, bubbles = 9, batchNumber = 1, pageFinished = false) shouldBe false
        BatchRules.mayDispatch(chars = 400, bubbles = 9, batchNumber = 1, pageFinished = false) shouldBe true
        BatchRules.mayDispatch(chars = 299, bubbles = 9, batchNumber = 2, pageFinished = false) shouldBe false
        BatchRules.mayDispatch(chars = 300, bubbles = 9, batchNumber = 2, pageFinished = false) shouldBe true
        // The 70-character exception is for the first request only.
        BatchRules.mayDispatch(chars = 70, bubbles = 5, batchNumber = 1, pageFinished = false) shouldBe false
    }

    @Test
    fun `nothing stays behind when the page is finished`() {
        BatchRules.mayDispatch(chars = 5, bubbles = 1, batchNumber = 3, pageFinished = true) shouldBe true
        BatchRules.mayDispatch(chars = 0, bubbles = 0, batchNumber = 0, pageFinished = true) shouldBe false
    }

    @Test
    fun `three starved large pages in a row translate what there is at once`() {
        BatchRules.mayDispatch(chars = 20, bubbles = 1, batchNumber = 0, pageFinished = false, starvedPages = 2) shouldBe false
        BatchRules.mayDispatch(chars = 20, bubbles = 1, batchNumber = 0, pageFinished = false, starvedPages = 3) shouldBe true
    }
}
