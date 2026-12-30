package eu.kanade.tachiyomi.ui.reader.translate.ascent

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
        AscentOcrLanguageResolver.resolve("und", listOf("こんにちは")) shouldBe
            AscentOcrModelRegistry.Language.JAPANESE
        AscentOcrLanguageResolver.resolve("auto", listOf("안녕하세요")) shouldBe
            AscentOcrModelRegistry.Language.KOREAN
        AscentOcrLanguageResolver.resolve("auto", listOf("مرحبا")) shouldBe
            AscentOcrModelRegistry.Language.ARABIC
        AscentOcrLanguageResolver.resolve("auto", listOf("Hello")) shouldBe
            AscentOcrModelRegistry.Language.LATIN
    }

    @Test
    fun testUnsupportedScriptsRemainUnmapped() {
        AscentOcrLanguageResolver.resolve("he") shouldBe null
        AscentOcrLanguageResolver.resolve("bn") shouldBe null
        AscentOcrLanguageResolver.resolve("auto", listOf("שלום")) shouldBe null
    }

}
