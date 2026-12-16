package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RepeatedTitleMemoryTest {
    @Test
    fun `normalizes repeated heading text`() {
        RepeatedTitleMemory.normalize("  CHAPTER— 12!! ") shouldBe "chapter 12"
    }

    @Test
    fun `recognises short headings in stable edge regions but not dialogue sentences`() {
        RepeatedTitleMemory.isCandidate("Chapter 12", 0.07f, 0.022f) shouldBe true
        RepeatedTitleMemory.isCandidate(
            "I cannot believe you came back after all these years.",
            0.50f,
            0.33f,
        ) shouldBe false
    }

    @Test
    fun `reuses only when text language provider and position match on another page`() {
        val entries = mutableListOf<RepeatedTitleEntry>()
        RepeatedTitleMemory.remember(
            entries, "Chapter 12", "الفصل 12", 0.07f, 0.022f,
            "en", "ar", "provider-a", "page-a", now = 1L,
        )
        RepeatedTitleMemory.find(
            entries, "CHAPTER 12", 0.074f, 0.023f,
            "en", "ar", "provider-a", "page-b", now = 2L,
        )?.translated shouldBe "الفصل 12"
        RepeatedTitleMemory.find(
            entries,
            "CHAPTER 12",
            0.07f,
            0.022f,
            "en",
            "ar",
            "provider-b",
            "page-c",
        ) shouldBe null
        RepeatedTitleMemory.find(
            entries,
            "CHAPTER 12",
            0.07f,
            0.022f,
            "en",
            "ar",
            "provider-a",
            "page-b",
        ) shouldBe null
    }
}
