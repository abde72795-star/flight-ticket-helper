package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect
import eu.kanade.tachiyomi.ui.reader.translate.TextBlock
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentOcrLanguageResolverTest {

    @Test
    fun testExplicitLanguageCodesMapToOriginalAscentFamilies() {
        AscentOcrLanguageResolver.resolve("en") shouldBe AscentOcrModelRegistry.Language.LATIN
        AscentOcrLanguageResolver.resolve("ja-JP") shouldBe AscentOcrModelRegistry.Language.JAPANESE
        AscentOcrLanguageResolver.resolve("zh-Hans") shouldBe AscentOcrModelRegistry.Language.CHINESE
        AscentOcrLanguageResolver.resolve("ko") shouldBe AscentOcrModelRegistry.Language.KOREAN
        AscentOcrLanguageResolver.resolve("ru") shouldBe AscentOcrModelRegistry.Language.CYRILLIC
        AscentOcrLanguageResolver.resolve("ar") shouldBe AscentOcrModelRegistry.Language.ARABIC
        AscentOcrLanguageResolver.resolve("hi") shouldBe AscentOcrModelRegistry.Language.DEVANAGARI
        AscentOcrLanguageResolver.resolve("el") shouldBe AscentOcrModelRegistry.Language.GREEK
    }

    @Test
    fun testExplicitScriptSubtagOverridesLanguageDefault() {
        AscentOcrLanguageResolver.resolve("sr-Latn") shouldBe AscentOcrModelRegistry.Language.LATIN
        AscentOcrLanguageResolver.resolve("sr-Cyrl") shouldBe AscentOcrModelRegistry.Language.CYRILLIC
        AscentOcrLanguageResolver.resolve("fa-Arab") shouldBe AscentOcrModelRegistry.Language.ARABIC
        AscentOcrLanguageResolver.resolve("und-Latn") shouldBe AscentOcrModelRegistry.Language.LATIN
    }

    @Test
    fun testAutoUsesUnicodeScriptEvidenceAndDoesNotGuessWhenNoTextExists() {
        AscentOcrLanguageResolver.resolve("auto") shouldBe null
        AscentOcrLanguageResolver.resolve("und", listOf(block("こんにちは"))) shouldBe
            AscentOcrModelRegistry.Language.JAPANESE
        AscentOcrLanguageResolver.resolve("auto", listOf(block("안녕하세요"))) shouldBe
            AscentOcrModelRegistry.Language.KOREAN
        AscentOcrLanguageResolver.resolve("auto", listOf(block("مرحبا"))) shouldBe
            AscentOcrModelRegistry.Language.ARABIC
        AscentOcrLanguageResolver.resolve("auto", listOf(block("Hello"))) shouldBe
            AscentOcrModelRegistry.Language.LATIN
    }

    @Test
    fun testUnsupportedScriptsRemainUnmapped() {
        AscentOcrLanguageResolver.resolve("he") shouldBe null
        AscentOcrLanguageResolver.resolve("bn") shouldBe null
        AscentOcrLanguageResolver.resolve("auto", listOf(block("שלום"))) shouldBe null
    }

    private fun block(text: String) = TextBlock(
        box = Rect(0, 0, 10, 10),
        text = text,
    )
}
