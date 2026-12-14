package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TranslationBatchPlannerTest {

    @Test
    fun `five bubbles are sent immediately as one bounded batch`() {
        val batches = TranslationBatchPlanner.plan(listOf("one", "two", "three", "four", "five"))
        batches.size shouldBe 1
        batches.single().parts.size shouldBe 5
    }

    @Test
    fun `dense pages are split into bounded batches without losing bubbles`() {
        for (count in listOf(15, 24, 25, 40)) {
            val batches = TranslationBatchPlanner.plan((0 until count).map { "bubble-$it" })
            batches.flatMap { it.parts }.map { it.blockIndex }.distinct().size shouldBe count
            batches.all { it.parts.size <= 8 } shouldBe true
            batches.all { it.parts.sumOf { part -> part.text.length } <= TranslationBatchPlanner.MAX_CHARS } shouldBe true
        }
        TranslationBatchPlanner.plan((0 until 24).map { "bubble-$it" }).size shouldBe 4
    }

    @Test
    fun `long bubble is split at safe boundaries and retains every word`() {
        val original = (0 until 2_000).joinToString(" ") { "word$it." }
        val batches = TranslationBatchPlanner.plan(listOf(original, "small one", "small two"))
        val parts = batches.flatMap { it.parts }.filter { it.blockIndex == 0 }.sortedBy { it.partIndex }
        parts.isNotEmpty() shouldBe true
        parts.all { it.text.length <= TranslationBatchPlanner.MAX_CHARS } shouldBe true
        parts.map { it.partIndex } shouldBe parts.indices.toList()
        parts.all { it.partCount == parts.size } shouldBe true
        parts.joinToString(" ") { it.text }.split(Regex("\\s+")).filter(String::isNotBlank) shouldBe
            original.split(Regex("\\s+")).filter(String::isNotBlank)
    }

    @Test
    fun `short bubbles are not held behind an oversized wall of text`() {
        val long = "long ".repeat(2_000)
        val batches = TranslationBatchPlanner.plan(listOf(long, "first short", "second short"))
        val firstBatch = batches.first().parts
        firstBatch.map { it.blockIndex } shouldBe listOf(1, 2)
    }
}
