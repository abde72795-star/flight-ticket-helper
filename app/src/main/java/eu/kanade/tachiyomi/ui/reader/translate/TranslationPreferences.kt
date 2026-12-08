package eu.kanade.tachiyomi.ui.reader.translate

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Settings of the page translation feature (what and how to translate).
 * Provider profiles and API keys live in [eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore],
 * fonts and text appearance in [TextStylePreferences].
 */
class TranslationPreferences(
    private val preferenceStore: PreferenceStore,
) {
    fun enabled() = preferenceStore.getBoolean("pref_page_translation_enabled", false)

    /** Language code of the text in the page, or [TranslationLanguages.AUTO]. */
    fun sourceLanguage() = preferenceStore.getString("pref_page_translation_source", TranslationLanguages.AUTO)

    /**
     * OCR recognition dictionary language, independent from the translation source language.
     * AUTO uses the engine's default multilingual dictionary; engines with script-union OCR ignore it.
     */
    fun ocrRecognitionLanguage() = preferenceStore.getString("pref_page_translation_ocr_language", TranslationLanguages.AUTO)

    /** One of [TranslationEngine.id]: the AI model of the user, or the free online engine. */
    fun engine() = preferenceStore.getString("pref_page_translation_engine", TranslationEngine.AI.id)

    /** OCR selection: smart, PP-OCRv6 ONNX, PP-OCRv5 ONNX/NCNN, or ML Kit. */
    fun ocrEngine() = preferenceStore.getString("pref_page_translation_ocr_engine", OcrEngineMode.PADDLE.id)

    fun targetLanguage() = preferenceStore.getString("pref_page_translation_target", "en")

    /** One of [StyleTemplate.id]. */
    fun styleTemplate() = preferenceStore.getString("pref_page_translation_style", StyleTemplate.NATURAL.id)

    /** Free text instructions written by the user, sent with every request. */
    fun customStyle() = preferenceStore.getString("pref_page_translation_custom_style", "")

    /** 0 disables background filtering; 100 applies its strongest exclusion. */
    fun ocrBackgroundSensitivity() = preferenceStore.getInt("pref_page_translation_ocr_background_sensitivity", 0)

    /** Translation language scope: 1=primary, 2=primary+one, 3=primary+two. */
    fun translationLanguageStage() = preferenceStore.getInt("pref_page_translation_language_stage", 1)

    /** Optional manual second language; AUTO chooses the next most prevalent detected language. */
    fun translationSecondaryLanguage() = preferenceStore.getString("pref_page_translation_language_secondary", TranslationLanguages.AUTO)

    /** Optional manual third language; AUTO chooses the next most prevalent detected language. */
    fun translationTertiaryLanguage() = preferenceStore.getString("pref_page_translation_language_tertiary", TranslationLanguages.AUTO)

    /** Minimum OCR confidence (0..100%); 0 accepts every scored candidate that passes text/geometry checks. */
    fun ocrConfidenceThreshold() = preferenceStore.getInt("pref_page_translation_ocr_confidence_threshold", 0)

    /** When off, background and confidence filters are bypassed; text validity and geometry checks remain. */
    fun ocrQualityFiltersEnabled() = preferenceStore.getBoolean("pref_page_translation_ocr_quality_filters_enabled", true)

    /** Invalidates the reader after the encrypted PaddleOCR Cloud token changes. */
    fun ocrCloudCredentialVersion() = preferenceStore.getInt(Preference.appStateKey("paddle_ocr_cloud_token_version"), 0)

    fun requestOcrCloudCredentialReload() {
        val version = ocrCloudCredentialVersion()
        version.set(version.get() + 1)
    }

    /** Invalidates the reader after the encrypted GLM-OCR API key changes. */
    fun glmOcrCloudCredentialVersion() = preferenceStore.getInt(Preference.appStateKey("glm_ocr_cloud_token_version"), 0)

    fun requestGlmOcrCloudCredentialReload() {
        val version = glmOcrCloudCredentialVersion()
        version.set(version.get() + 1)
    }

    /** Sends the page image to a vision capable model as context. Separate from plain text translation. */
    fun visionEnabled() = preferenceStore.getBoolean("pref_page_translation_vision", false)

    fun cacheMaxMb() = preferenceStore.getInt("pref_page_translation_cache_mb", 64)

    /** Number of OCR blocks sent together to the translation provider. */
    fun batchSize() = preferenceStore.getInt("pref_page_translation_batch_size", 90)

    /** Delay between consecutive translation batches, independent from batch size. */
    fun translationSpeed() = preferenceStore.getInt("pref_page_translation_speed", 1)
    // KMK -->
    /** Copies what OCR actually read on the visible page, before any grouping. */
    fun ocrDiagnostics() = preferenceStore.getBoolean("pref_page_translation_ocr_diagnostics", false)
    /** How many pages with text are kept translated ahead of the reader. */
    fun textPagesAhead() = preferenceStore.getInt("pref_page_translation_text_pages_ahead", 3)
    /** Strength of the first, quick reading of the pages ahead: 0 fast, 1 medium. */
    fun scoutLevel() = preferenceStore.getInt("pref_page_translation_scout_level", 0)
    // KMK <--

    /** Bumped by "translate again" so that cached results are skipped. */
    fun epoch() = preferenceStore.getInt(Preference.appStateKey("page_translation_epoch"), 0)

    // Floating window
    fun popupBackgroundColor() = preferenceStore.getInt("pref_page_translation_popup_background_color", android.graphics.Color.rgb(16, 16, 16))
    fun popupBackgroundOpacity() = preferenceStore.getFloat("pref_page_translation_popup_background_opacity", 0.95f)
    fun popupBorderColor() = preferenceStore.getInt("pref_page_translation_popup_border_color", android.graphics.Color.rgb(156, 39, 176))
    fun popupBorderOpacity() = preferenceStore.getFloat("pref_page_translation_popup_border_opacity", 1f)

    /** Popup layout and appearance; these affect only the reader controls, never translation output. */
    fun popupWidthScale() = preferenceStore.getFloat("pref_page_translation_popup_width", 0.94f)
    fun popupCornerRadius() = preferenceStore.getFloat("pref_page_translation_popup_corner_radius", 25f)
    fun popupControlScale() = preferenceStore.getFloat("pref_page_translation_popup_control_scale", 1f)
    // KMK -->
    /** Home-page tiles of the popup shown as circles instead of wide rectangles. */
    fun popupCircleTiles() = preferenceStore.getBoolean("pref_page_translation_popup_circle_tiles", false)
    // KMK <--
    fun popupStyle() = preferenceStore.getString("pref_page_translation_popup_style", "glass")

    fun popupEnabled() = preferenceStore.getBoolean("pref_page_translation_popup", true)

    fun popupCollapsed() = preferenceStore.getBoolean(Preference.appStateKey("page_translation_popup_collapsed"), true)

    /** Icon position as a fraction (0..1) of the reader width / height. */
    fun popupIconX() = preferenceStore.getFloat(Preference.appStateKey("page_translation_popup_x"), 0.85f)

    fun popupIconY() = preferenceStore.getFloat(Preference.appStateKey("page_translation_popup_y"), 0.75f)

    fun requestRetranslate() {
        val epoch = epoch()
        epoch.set(epoch.get() + 1)
    }

    /** Emits whenever a setting that changes the translated page changes, so open pages can reload. */
    @OptIn(FlowPreview::class)
    fun reloadSignal(extra: Flow<Any>): Flow<List<Any>> = combine<Any, List<Any>>(
        enabled().changes(),
        engine().changes(),
        sourceLanguage().changes(),
        ocrRecognitionLanguage().changes(),
        targetLanguage().changes(),
        ocrEngine().changes(),
        batchSize().changes(),
        visionEnabled().changes(),
        ocrBackgroundSensitivity().changes(),
        ocrConfidenceThreshold().changes(),
        translationLanguageStage().changes(),
        translationSecondaryLanguage().changes(),
        translationTertiaryLanguage().changes(),
        ocrQualityFiltersEnabled().changes(),
        ocrCloudCredentialVersion().changes(),
        glmOcrCloudCredentialVersion().changes(),
        styleTemplate().changes(),
        customStyle().changes(),
        epoch().changes(),
        extra,
    ) { values -> values.toList() }.debounce(RELOAD_DEBOUNCE_MS)

    private companion object {
        const val RELOAD_DEBOUNCE_MS = 400L
    }
}

enum class StyleTemplate(val id: String, val instruction: String) {
    PROFESSIONAL("professional", "Use a polished, professional register and keep terminology consistent."),
    NATURAL("natural", "Use natural, colloquial everyday speech, the way people really talk."),
    LITERAL("literal", "Translate as literally as possible while staying grammatical; do not paraphrase."),
    NOVEL("novel", "Use a literary, novel-like tone with fluid, descriptive narration."),
    MANHWA("manhwa", "Use a comic (manhwa) style: short, punchy lines that fit speech balloons and keep the emotion."),
    YOUTH("youth", "Use youthful, casual language and slang suited to young readers."),
    CUSTOM("custom", ""),
    ;

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id } ?: NATURAL
    }
}

enum class TextColorMode(val id: String) {
    AUTO("auto"),
    BLACK("black"),
    WHITE("white"),
    CUSTOM("custom"),
    ;

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class TranslationEngine(val id: String) {
    AI("ai"),
    ONLINE("online"),
    MYMEMORY("mymemory"),
    YANDEX("yandex"),
    REVERSO("reverso"),
    MICROSOFT("microsoft"),
    DEEPL_WEB("deepl-web"),
    CAIYUN("caiyun"),
    GOOGLE_WEB("google-web"),
    YANDEX_WEB("yandex-web"),
    BING_WEB("bing-web"),
    DEEPL_SITE_WEB("deepl-site-web"),
}

enum class OcrEngineMode(val id: String) {
    PADDLE("paddle"),
    PADDLE_MANGA_V6("paddle-manga-v6"),
    PADDLE_V5("paddle-v5"),
    NCNN("ncnn"),
    MLKIT("mlkit"),
    PADDLE_CLOUD("paddle-cloud"),
    PADDLE_VL_CLOUD("paddle-vl-cloud"),
    GLM_OCR_CLOUD("glm-ocr-cloud"),
    ;

    companion object {
        // Legacy saved "auto" values migrate safely to a manual local engine.
        // KMK -->
        // Only the GLM-OCR cloud engine is kept; saved Paddle cloud choices fall back to the local engine.
        fun fromId(id: String) = entries.firstOrNull { it.id == id && it != PADDLE_CLOUD && it != PADDLE_VL_CLOUD } ?: PADDLE
        // KMK <--
    }
}

object TranslationLanguages {
    const val AUTO = "auto"

    /** code to English name; the name is also used inside LLM prompts. */
    val all: List<Pair<String, String>> = listOf(
        "en" to "English",
        "ar" to "Arabic",
        "ja" to "Japanese",
        "ko" to "Korean",
        "zh" to "Chinese",
        "fr" to "French",
        "de" to "German",
        "es" to "Spanish",
        "pt" to "Portuguese",
        "it" to "Italian",
        "ru" to "Russian",
        "tr" to "Turkish",
        "id" to "Indonesian",
        "vi" to "Vietnamese",
        "th" to "Thai",
        "hi" to "Hindi",
    )

    fun nameOf(code: String): String = all.firstOrNull { it.first == code }?.second ?: code

    // KMK -->
    /** Name for the screen, in the app's language (Arabic names in an Arabic app). [nameOf] stays English for prompts. */
    fun displayNameOf(code: String): String {
        val locale = java.util.Locale.getDefault()
        val name = java.util.Locale.forLanguageTag(code).getDisplayName(locale)
        return if (name.isBlank() || name == code) nameOf(code) else name.replaceFirstChar { it.uppercase(locale) }
    }

    /** [all] with names for the screen. */
    val display: List<Pair<String, String>> get() = all.map { it.first to displayNameOf(it.first) }
    // KMK <--
}
