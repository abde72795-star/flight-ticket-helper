package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Color
import eu.kanade.tachiyomi.ui.reader.translate.font.FontStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.PreferenceStore

enum class TextAlign(val id: String) {
    CENTER("center"),
    START("start"),
    END("end"),
    ;

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id } ?: CENTER
    }
}

/**
 * Appearance of the translated text. Independent from the AI settings: changing the font never
 * triggers a new translation request, only a redraw of cached results.
 */
class TextStylePreferences(
    private val preferenceStore: PreferenceStore,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Imported font used when there is no font for the target language; blank = system bold font. */
    fun defaultFontId() = preferenceStore.getString("pref_tstyle_font_default", "")

    /** JSON map: target language code to imported font id. */
    fun languageFonts() = preferenceStore.getString("pref_tstyle_font_languages", "{}")

    fun fontScale() = preferenceStore.getFloat("pref_page_translation_font_scale", 1f)

    /** 100..900 */
    fun weight() = preferenceStore.getInt("pref_tstyle_weight", 700)

    fun textColorMode() = preferenceStore.getString("pref_page_translation_text_color", TextColorMode.AUTO.id)

    fun customColor() = preferenceStore.getInt("pref_tstyle_color", Color.BLACK)

    fun strokeEnabled() = preferenceStore.getBoolean("pref_tstyle_stroke", true)

    fun strokeColor() = preferenceStore.getInt("pref_tstyle_stroke_color", Color.WHITE)

    /** false: stroke takes the opposite of the text colour. */
    fun strokeCustomColor() = preferenceStore.getBoolean("pref_tstyle_stroke_custom", false)

    /** Stroke width as a fraction of the text size. */
    fun strokeWidth() = preferenceStore.getFloat("pref_tstyle_stroke_width", 0.055f)

    fun shadowEnabled() = preferenceStore.getBoolean("pref_tstyle_shadow", false)

    fun shadowColor() = preferenceStore.getInt("pref_tstyle_shadow_color", 0xA0000000.toInt())

    fun shadowRadius() = preferenceStore.getFloat("pref_tstyle_shadow_radius", 0.08f)

    /** Line spacing multiplier. */
    fun lineSpacing() = preferenceStore.getFloat("pref_tstyle_line_spacing", 0.95f)

    /** Extra space between lines as a fraction of the text size. */
    fun lineHeightExtra() = preferenceStore.getFloat("pref_tstyle_line_height", 0f)

    fun alignment() = preferenceStore.getString("pref_tstyle_align", TextAlign.CENTER.id)

    fun opacity() = preferenceStore.getFloat("pref_tstyle_opacity", 1f)

    /** Optional text-only constraint; disabled preserves the existing free-size mode. */
    fun constrainTextToBubble() = preferenceStore.getBoolean("pref_tstyle_constrain_text_to_bubble", false)

    // KMK -->
    /** White around black lettering and black around white lettering. */
    fun autoOutline() = preferenceStore.getBoolean("pref_tstyle_auto_outline", true)

    /** Selected background restoration engine. */
    fun inpaintModel() = preferenceStore.getString("pref_tstyle_inpaint_model", InpaintModel.LAMA.id)

    /** Real master switch: when off, neither LaMa nor OpenCV is invoked. */
    fun restoreBackgroundEnabled() = preferenceStore.getBoolean("pref_tstyle_restore_background_enabled", true)

    /** Bumped when a download ends or a new measurement is asked for, so open pages are drawn again. */
    fun inpaintRevision() = preferenceStore.getInt("pref_tstyle_inpaint_revision", 0)
    // KMK <--

    fun fontForLanguage(language: String): String? {
        val map = runCatching { json.decodeFromString<Map<String, String>>(languageFonts().get()) }.getOrDefault(emptyMap())
        return map[language]?.takeIf { it.isNotBlank() } ?: defaultFontId().get().takeIf { it.isNotBlank() }
    }

    /** The font set specifically for [language], ignoring the default font. */
    fun languageFont(language: String): String? {
        val map = runCatching { json.decodeFromString<Map<String, String>>(languageFonts().get()) }.getOrDefault(emptyMap())
        return map[language]?.takeIf { it.isNotBlank() }
    }

    fun setLanguageFont(language: String, fontId: String?) {
        val map = runCatching { json.decodeFromString<Map<String, String>>(languageFonts().get()) }
            .getOrDefault(emptyMap()).toMutableMap()
        if (fontId.isNullOrBlank()) map.remove(language) else map[language] = fontId
        languageFonts().set(json.encodeToString(map))
    }

    /** Forgets fonts that no longer exist. */
    fun forgetFont(fontId: String) {
        if (defaultFontId().get() == fontId) defaultFontId().set("")
        val map = runCatching { json.decodeFromString<Map<String, String>>(languageFonts().get()) }
            .getOrDefault(emptyMap()).filterValues { it != fontId }
        languageFonts().set(json.encodeToString(map))
    }

    fun resetToDefaults() {
        listOf(
            defaultFontId(), languageFonts(), fontScale(), weight(), textColorMode(), customColor(), strokeEnabled(),
            strokeColor(), strokeCustomColor(), strokeWidth(), shadowEnabled(), shadowColor(), shadowRadius(),
            lineSpacing(), lineHeightExtra(), alignment(), opacity(), constrainTextToBubble(),
            autoOutline(),
            inpaintModel(), restoreBackgroundEnabled(),
        ).forEach { it.delete() }
    }

    /** The style for text in [language], with the font file resolved. */
    fun renderStyle(language: String, fonts: FontStore): RenderStyle {
        val fontId = fontForLanguage(language)
        val file = fontId?.let { fonts.file(it) }
        val fontKey = fontId?.let { id -> fonts.fonts().firstOrNull { it.id == id }?.sha256 }.orEmpty()
        return RenderStyle(
            fontScale = fontScale().get(),
            textColor = TextColorMode.fromId(textColorMode().get()),
            customColor = customColor().get(),
            weight = weight().get(),
            fontPath = file?.absolutePath,
            fontKey = if (file != null) fontKey else "",
            strokeEnabled = autoOutline().get() || (strokeEnabled().get() && strokeCustomColor().get()), // KMK
            strokeColor = if (!autoOutline().get() && strokeCustomColor().get()) strokeColor().get() else null, // KMK
            strokeWidth = strokeWidth().get(),
            shadowEnabled = shadowEnabled().get(),
            shadowColor = shadowColor().get(),
            shadowRadius = shadowRadius().get(),
            lineSpacing = lineSpacing().get(),
            lineHeightExtra = lineHeightExtra().get(),
            alignment = TextAlign.fromId(alignment().get()),
            opacity = opacity().get(),
            constrainTextToBubble = constrainTextToBubble().get(),
            restoreBackground = true, // KMK: background restoration is always on
            inpaint = InpaintModel.fromId(inpaintModel().get())
                .takeIf { it == InpaintModel.OPENCV || LamaEraser.isDownloaded(it) }?.id ?: InpaintModel.OPENCV.id, // KMK
        )
    }

    /** Emits when any appearance setting changes, so open pages can be redrawn. */
    fun changes(): Flow<Any> = combine<Any, List<Any>>(
        listOf<Flow<Any>>(
            defaultFontId().changes(), languageFonts().changes(), fontScale().changes(), weight().changes(),
            textColorMode().changes(), customColor().changes(), strokeEnabled().changes(), strokeColor().changes(),
            strokeCustomColor().changes(), strokeWidth().changes(), shadowEnabled().changes(), shadowColor().changes(),
            shadowRadius().changes(), lineSpacing().changes(), lineHeightExtra().changes(), alignment().changes(),
            opacity().changes(), constrainTextToBubble().changes(), autoOutline().changes(),
            inpaintModel().changes(), restoreBackgroundEnabled().changes(), inpaintRevision().changes(), // KMK
        ),
    ) { it.toList() }
}
