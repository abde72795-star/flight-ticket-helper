package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TranslationBatchPlannerTest {

    private fun TranslationBatch.chars() = parts.sumOf { it.text.length }

    private fun texts(count: Int, length: Int) = List(count) { "a".repeat(length - 1) + "." }

    @Test
    fun `five bubbles are sent immediately as one batch`() {
        val batches = TranslationBatchPlanner.plan(listOf("one", "two", "three", "four", "five"))
        batches.size shouldBe 1
        batches.single().parts.size shouldBe 5
    }

    @Test
    fun `the first batch holds 400 characters and every later one 700`() {
        val batches = TranslationBatchPlanner.plan(texts(count = 60, length = 100))
        batches.map { it.chars() } shouldBe listOf(400, 700, 400, 700, 400, 700, 400, 700, 400, 700, 400, 100)
    }

    @Test
    fun noBatchExceedsItsTierWhenTheNextWholeBubbleDoesNotFit() {
        TranslationBatchPlanner.plan(listOf("a".repeat(200), "b".repeat(220), "c")).map { it.chars() } shouldBe
            listOf(200, 221)
        TranslationBatchPlanner.plan(listOf("a".repeat(200), "b".repeat(221))).map { it.chars() } shouldBe
            listOf(200, 221)
    }

    @Test
    fun `two short bubbles on a long page are sent at once without waiting for more text`() {
        val texts = listOf("Run!", "Where are you going?")
        ProgressiveReading.readyCount(texts, 0, flushPartial = true) shouldBe 2
        TranslationBatchPlanner.plan(texts).size shouldBe 1
    }

    @Test
    fun `later language runs continue the sequence of the page`() {
        val batches = TranslationBatchPlanner.plan(texts(count = 22, length = 100), startBatch = 1)
        batches.map { it.chars() } shouldBe listOf(700, 400, 700, 400)
    }

    @Test
    fun `dense pages keep every bubble in reading order`() {
        for (count in listOf(5, 15, 25, 40)) {
            val batches = TranslationBatchPlanner.plan(List(count) { "bubble number $it of this page." })
            batches.flatMap { it.parts }.map { it.blockIndex } shouldBe (0 until count).toList()
            batches.forEachIndexed { number, batch ->
                val limit = TranslationBatchPlanner.limitFor(number) + TranslationBatchPlanner.SLACK_CHARS
                (batch.chars() <= limit) shouldBe true
            }
        }
    }

    @Test
    fun anOverSizedBubbleIsSplitAcrossExactTierLimits() {
        val batches = TranslationBatchPlanner.plan(listOf("x".repeat(900)))
        batches.map { it.chars() } shouldBe listOf(400, 500)
        batches.flatMap { it.parts }.map { it.partCount }.distinct() shouldBe listOf(2)
        batches.forEachIndexed { index, batch ->
            (batch.chars() <= TranslationBatchPlanner.limitFor(index)) shouldBe true
        }
    }

    @Test
    fun `a text longer than a full batch is split at sentence ends and keeps every word`() {
        val original = (0 until 600).joinToString(" ") { "word$it." }
        val parts = TranslationBatchPlanner.plan(listOf(original)).flatMap { it.parts }
        (parts.size > 1) shouldBe true
        val limit = TranslationBatchPlanner.MAX_CHARS + TranslationBatchPlanner.SLACK_CHARS
        parts.all { it.text.length <= limit } shouldBe true
        parts.all { it.text.endsWith(".") } shouldBe true
        parts.all { it.partCount == parts.size } shouldBe true
        parts.joinToString(" ") { it.text } shouldBe original
    }

    // KMK -->
    @Test
    fun `a larger configured size scales every batch and sends fewer of them`() {
        val texts = List(10) { "y".repeat(200) }
        val usual = TranslationBatchPlanner.plan(texts).size
        TranslationBatchPlanner.configure(1400)
        try {
            TranslationBatchPlanner.limitFor(0) shouldBe 400
            TranslationBatchPlanner.limitFor(1) shouldBe 700
            val batches = TranslationBatchPlanner.plan(texts)
            batches.map { it.chars() } shouldBe listOf(400, 600, 400, 600)
            (batches.size == usual) shouldBe true
            batches.forEachIndexed { index, batch ->
                (batch.parts.sumOf { it.text.length } <= TranslationBatchPlanner.limitFor(index)) shouldBe true
            }
        } finally {
            TranslationBatchPlanner.configure(TranslationBatchPlanner.MAX_CHARS)
        }
        TranslationBatchPlanner.limitFor(0) shouldBe 400
    }

    @Test
    fun `the first batch stays small when the others are large`() {
        TranslationBatchPlanner.configure(3500)
        try {
            TranslationBatchPlanner.limitFor(0) shouldBe TranslationBatchPlanner.MAX_FIRST_BATCH_CHARS
            TranslationBatchPlanner.limitFor(1) shouldBe 700
            val batches = TranslationBatchPlanner.plan(List(12) { "z".repeat(200) })
            batches.map { it.chars() } shouldBe listOf(400, 600, 400, 600, 400)
        } finally {
            TranslationBatchPlanner.configure(TranslationBatchPlanner.MAX_CHARS)
        }
    }

    @Test
    fun `the configured size stays within its bounds`() {
        try {
            TranslationBatchPlanner.configure(1)
            TranslationBatchPlanner.configuredChars() shouldBe TranslationBatchPlanner.MIN_CONFIGURED_CHARS
            TranslationBatchPlanner.configure(1_000_000)
            TranslationBatchPlanner.configuredChars() shouldBe TranslationBatchPlanner.MAX_CONFIGURED_CHARS
        } finally {
            TranslationBatchPlanner.configure(TranslationBatchPlanner.MAX_CHARS)
        }
    }
    // KMK <--
}
