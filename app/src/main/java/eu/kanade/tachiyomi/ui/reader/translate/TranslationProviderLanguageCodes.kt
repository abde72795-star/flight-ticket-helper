package eu.kanade.tachiyomi.ui.reader.translate

/** Provider-specific language tags. UI and OCR language IDs remain canonical ISO codes. */
internal object TranslationProviderLanguageCodes {
    fun google(language: String): String = when (language) {
        TranslationLanguages.AUTO -> "auto"
        "zh" -> "zh-CN"
        else -> language
    }

    fun myMemory(language: String): String = google(language)

    fun deepL(language: String): String = when (language) {
        "zh" -> "zh-Hans"
        "pt" -> "pt-BR"
        else -> language
    }

    fun yandex(language: String): String = when (language) {
        "zh", "zh-Hans", "zh-Hant" -> "zh"
        "pt-BR" -> "pt"
        "nb" -> "no"
        else -> language
    }

    fun microsoft(language: String): String = when (language) {
        "zh" -> "zh-Hans"
        else -> language
    }

    fun caiyun(language: String): String = when (language) {
        "zh-Hant" -> "zh-TW"
        else -> language
    }
}
