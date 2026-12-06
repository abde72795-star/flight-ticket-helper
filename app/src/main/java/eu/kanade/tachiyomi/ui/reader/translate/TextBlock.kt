package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect

/** A recognised piece of text (usually a speech bubble or caption) in image coordinates. */
data class TextBlock(
    val box: Rect,
    val text: String,
    /** Stable within the source page and retained when the translation is cached. */
    val id: String = "",
    /** OCR reading order, used to keep neighbouring dialogue together. */
    val readingOrder: Int = 0,
    /** True when OCR geometry identified this block as part of vertical CJK text. */
    val verticalSource: Boolean = false,
    /** Recognition confidence in 0..1; null means the engine exposes no comparable score. */
    val confidence: Float? = null,
)

/**
 * Keeps one OCR sentence block paired with exactly one provider result and its source geometry.
 * A vertical CJK sentence must never be split into per-column/per-character drawing items.
 */
internal object PageTranslationMapping {
    fun associate(blocks: List<TextBlock>, translations: List<String>): List<TranslatedBlock> {
        require(blocks.size == translations.size) {
            "Translation count does not match the number of OCR blocks"
        }
        return blocks.mapIndexed { index, block ->
            TranslatedBlock(
                block.box,
                block.text,
                translations[index],
                block.id,
                block.readingOrder,
                block.verticalSource,
            )
        }
    }
}

class TranslatedBlock(
    val box: Rect,
    val original: String,
    val translated: String,
    val id: String = "",
    val readingOrder: Int = 0,
    /** Retained through block caching so optional display repair affects only vertical CJK origins. */
    val verticalSource: Boolean = false,
)

/** Raised for failures with a message that can be shown to the reader user. */
class PageTranslationException(message: String, cause: Throwable? = null) : Exception(message, cause)
