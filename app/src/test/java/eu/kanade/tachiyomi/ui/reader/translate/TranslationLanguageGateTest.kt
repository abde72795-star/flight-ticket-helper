package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TranslationLanguageGateTest {

    private val weights = linkedMapOf(
        "en" to 120.0,
        "zh" to 85.0,
        "ko" to 35.0,
        "ar" to 12.0,
    )

    @Test
    fun `short unidentified or misread Latin lettering is not lost`() {
        TranslationLanguageGate.assignAllowed(
            listOf("HUH?", "WAIT NO", "this is clearly a long French sentence", "123"),
            listOf(null, "nl", "fr", null),
            setOf("en"),
        ) shouldBe mapOf(0 to "en", 1 to "en")
        TranslationLanguageGate.assignAllowed(listOf("HUH?"), listOf(null), setOf("ko")) shouldBe emptyMap()
    }

    @Test
    fun `stage one allows only the selected source language`() {
        TranslationLanguageGate.selectAllowedLanguages(
            weights,
            "en",
            1,
            TranslationLanguages.AUTO,
            TranslationLanguages.AUTO,
        ) shouldBe setOf("en")
    }

    @Test
    fun `moderate auto mode adds the most prevalent other language`() {
        TranslationLanguageGate.selectAllowedLanguages(
            weights,
            "en",
            2,
            TranslationLanguages.AUTO,
            TranslationLanguages.AUTO,
        ) shouldBe linkedSetOf("en", "zh")
    }

    @Test
    fun `moderate manual mode uses only the selected second language`() {
        TranslationLanguageGate.selectAllowedLanguages(
            weights,
            "en",
            2,
            "ko",
            TranslationLanguages.AUTO,
        ) shouldBe linkedSetOf("en", "ko")
    }

    @Test
    fun `expanded mode allows at most three selected languages`() {
        TranslationLanguageGate.selectAllowedLanguages(
            weights,
            "en",
            3,
            TranslationLanguages.AUTO,
            TranslationLanguages.AUTO,
        ) shouldBe linkedSetOf("en", "zh", "ko")
    }

    @Test
    fun `auto primary selects one dominant page language instead of every language`() {
        TranslationLanguageGate.selectAllowedLanguages(
            weights,
            TranslationLanguages.AUTO,
            1,
            TranslationLanguages.AUTO,
            TranslationLanguages.AUTO,
        ) shouldBe setOf("en")
    }

    @Test
    fun shortLatinFragmentsRetainPageContextAndOneLetterDialogue() {
        TranslationLanguageGate.latinContextText(listOf("i", "see", "yes", "boss", "thank")) shouldBe
            "i see yes boss thank"
        TranslationLanguageGate.assignAllowed(
            listOf("n", "i see", "yes", "boss", "thank"),
            listOf(null, null, null, null, null),
            setOf("en"),
        ) shouldBe mapOf(0 to "en", 1 to "en", 2 to "en", 3 to "en", 4 to "en")
    }
}
