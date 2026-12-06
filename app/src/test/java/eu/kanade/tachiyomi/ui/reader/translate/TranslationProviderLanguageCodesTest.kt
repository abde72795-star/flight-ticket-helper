package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TranslationProviderLanguageCodesTest {
    @Test
    fun `google and mymemory use simplified Chinese locale tags`() {
        TranslationProviderLanguageCodes.google("zh") shouldBe "zh-CN"
        TranslationProviderLanguageCodes.myMemory("zh") shouldBe "zh-CN"
        TranslationProviderLanguageCodes.google(TranslationLanguages.AUTO) shouldBe "auto"
    }

    @Test
    fun `deepl maps Chinese and Portuguese to supported locale tags`() {
        TranslationProviderLanguageCodes.deepL("zh") shouldBe "zh-Hans"
        TranslationProviderLanguageCodes.deepL("pt") shouldBe "pt-BR"
    }

    @Test
    fun `microsoft uses script-specific Chinese tag for both directions`() {
        TranslationProviderLanguageCodes.microsoft("zh") shouldBe "zh-Hans"
        TranslationProviderLanguageCodes.microsoft("en") shouldBe "en"
    }

    @Test
    fun `yandex maps Chinese and regional language aliases`() {
        TranslationProviderLanguageCodes.yandex("zh-Hant") shouldBe "zh"
        TranslationProviderLanguageCodes.yandex("pt-BR") shouldBe "pt"
        TranslationProviderLanguageCodes.yandex("nb") shouldBe "no"
    }

    @Test
    fun `caiyun maps traditional Chinese to Taiwan locale`() {
        TranslationProviderLanguageCodes.caiyun("zh-Hant") shouldBe "zh-TW"
    }
}
