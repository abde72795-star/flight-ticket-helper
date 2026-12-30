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
    // KMK -->
    /** Tilt of the text line in degrees, measured once by OCR (see [TextGeometry]). */
    val angle: Float = 0f,
    /** Exact text outline from OCR as 8 floats (TL, TR, BR, BL); empty means [box] itself. */
    val corners: List<Float> = emptyList(),
    /** The boxes of the lines joined into this block; empty means [box] is the only one. */
    val lines: List<Rect> = emptyList(),
    // KMK <--
) {
    // KMK -->
    fun lineBoxes(): List<Rect> = lines.ifEmpty { listOf(box) }

    /** The OCR outline of the text, never re-measured from the image. */
    fun outline(): List<Float> = corners.takeIf { it.size == 8 } ?: TextGeometry.rectCorners(
        box.left.toFloat(),
        box.top.toFloat(),
        box.right.toFloat(),
        box.bottom.toFloat(),
    )

    /** Moved by ([dx], [dy]) with its outline, for strips read separately. */
    fun offsetBy(dx: Int, dy: Int): TextBlock = copy(
        box = Rect(box).apply { offset(dx, dy) },
        corners = if (corners.size == 8) TextGeometry.offset(corners, dx.toFloat(), dy.toFloat()) else corners,
        lines = lines.map { line -> Rect(line).apply { offset(dx, dy) } },
    )
    // KMK <--
}

// KMK -->
/** Box, angle and outline of several OCR pieces joined into one block. */
internal fun mergedGeometry(parts: List<TextBlock>): Triple<Rect, Float, List<Float>> {
    val bounds = Rect(parts.first().box)
    parts.drop(1).forEach { bounds.union(it.box) }
    val angle = TextGeometry.mergedAngle(parts.map { it.angle }, parts.map { it.box.width().coerceAtLeast(1).toFloat() })
    val outline = TextGeometry.orientedBounds(parts.flatMap { it.outline() }, angle)
    return Triple(bounds, angle, outline)
}
// KMK <--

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
                // KMK -->
                block.angle,
                block.outline(),
                block.lines,
                // KMK <--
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
    // KMK -->
    /** OCR tilt of the source text; kept with the translation so no later stage reads the image for it. */
    val angle: Float = 0f,
    /** OCR outline of the source text (8 floats); the eraser follows it exactly. Empty means [box]. */
    val corners: List<Float> = emptyList(),
    /** The boxes of the source lines; the eraser works line by line. Empty means [box]. */
    val lines: List<Rect> = emptyList(),
    // KMK <--
) {
    // KMK -->
    fun outline(): List<Float> = corners.takeIf { it.size == 8 } ?: TextGeometry.rectCorners(
        box.left.toFloat(),
        box.top.toFloat(),
        box.right.toFloat(),
        box.bottom.toFloat(),
    )
    // KMK <--
}

/** Raised for failures with a message that can be shown to the reader user. */
class PageTranslationException(message: String, cause: Throwable? = null) : Exception(message, cause)
