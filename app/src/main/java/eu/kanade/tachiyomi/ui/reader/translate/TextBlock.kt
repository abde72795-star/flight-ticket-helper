package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect

/** One OCR word with its original-image geometry and source separator. */
data class OcrWordBox(
    val text: String,
    val separator: String,
    val box: Rect,
    val angle: Float = 0f,
    val corners: List<Float> = emptyList(),
) {
    fun offsetBy(dx: Int, dy: Int): OcrWordBox = copy(
        box = Rect(box).apply { offset(dx, dy) },
        corners = if (corners.size == 8) TextGeometry.offset(corners, dx.toFloat(), dy.toFloat()) else corners,
    )
}

/** A recognised piece of text (usually a speech bubble or caption) in image coordinates. */
data class TextBlock(
    val box: Rect,
    val text: String,
    val id: String = "",
    val readingOrder: Int = 0,
    val verticalSource: Boolean = false,
    val confidence: Float? = null,
    val angle: Float = 0f,
    val corners: List<Float> = emptyList(),
    /** Word-level OCR geometry, preserved for engines such as Chromium Lens. */
    val wordBoxes: List<OcrWordBox> = emptyList(),
) {
    fun outline(): List<Float> = corners.takeIf { it.size == 8 } ?: TextGeometry.rectCorners(
        box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(),
    )

    fun offsetBy(dx: Int, dy: Int): TextBlock = copy(
        box = Rect(box).apply { offset(dx, dy) },
        corners = if (corners.size == 8) TextGeometry.offset(corners, dx.toFloat(), dy.toFloat()) else corners,
        wordBoxes = wordBoxes.map { it.offsetBy(dx, dy) },
    )
}

/** Box, angle and outline of several OCR pieces joined into one block. */
internal fun mergedGeometry(parts: List<TextBlock>): Triple<Rect, Float, List<Float>> {
    val bounds = Rect(parts.first().box)
    parts.drop(1).forEach { bounds.union(it.box) }
    val angle = TextGeometry.mergedAngle(parts.map { it.angle }, parts.map { it.box.width().coerceAtLeast(1).toFloat() })
    val outline = TextGeometry.orientedBounds(parts.flatMap { it.outline() }, angle)
    return Triple(bounds, angle, outline)
}

internal object PageTranslationMapping {
    fun associate(blocks: List<TextBlock>, translations: List<String>): List<TranslatedBlock> {
        require(blocks.size == translations.size) { "Translation count does not match the number of OCR blocks" }
        return blocks.mapIndexed { index, block ->
            TranslatedBlock(
                block.box, block.text, translations[index], block.id, block.readingOrder,
                block.verticalSource, block.angle, block.outline(), block.wordBoxes,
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
    val verticalSource: Boolean = false,
    val angle: Float = 0f,
    val corners: List<Float> = emptyList(),
    val wordBoxes: List<OcrWordBox> = emptyList(),
) {
    fun outline(): List<Float> = corners.takeIf { it.size == 8 } ?: TextGeometry.rectCorners(
        box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(),
    )
}

class PageTranslationException(message: String, cause: Throwable? = null) : Exception(message, cause)
