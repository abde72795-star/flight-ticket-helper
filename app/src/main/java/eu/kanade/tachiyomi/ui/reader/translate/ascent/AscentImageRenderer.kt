package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

internal data class AscentRenderRegion(
    val bounds: RectF,
    val translatedText: String,
    val rotationDegrees: Float,
    val maximumTextSizePx: Float,
    val minimumTextSizePx: Float,
    val textColor: Int,
    val outlineColor: Int,
    val outlineWidthPx: Float,
    val typeface: Typeface = Typeface.DEFAULT,
    val useHyphenation: Boolean = false,
    val isArt: Boolean = false,
    val isSmall: Boolean = false,
    val letteringColorOverride: String? = null,
    val sourceArtOutlineColor: Int = outlineColor,
    val sourceSmallOutlineColor: Int = outlineColor,
    val sourceFontSizePx: Float? = null,
    val fontScale: Float = 1f,
    val isVertical: Boolean = false,
)

/** Required adapter to the original gbc background restoration stage. */
internal fun interface AscentBackgroundRestorer {
    fun restore(bitmap: Bitmap, region: AscentRenderRegion): Boolean
}

/**
 * csb Canvas/StaticLayout rendering core.
 *
 * All background restoration runs before the first text draw. A region whose background
 * could not be restored is not painted, preventing text from being drawn over uncleared text.
 */
internal class AscentImageRenderer(
    private val backgroundRestorer: AscentBackgroundRestorer,
) {

    data class RenderResult(
        val restoredRegions: Int,
        val drawnRegions: Int,
        val skippedRegions: Int,
    )

    private data class FittedLayout(
        val layout: StaticLayout,
        val textSizePx: Float,
    )

    fun render(
        page: Bitmap,
        regions: List<AscentRenderRegion>,
    ): RenderResult {
        require(!page.isRecycled) { "Page bitmap is already recycled" }

        val validRegions = regions.filter { isValidRegion(page, it) }
        val restoredRegions = validRegions.filter { backgroundRestorer.restore(page, it) }
        val canvas = Canvas(page)
        var drawn = 0

        for (region in restoredRegions) {
            val fitted = createFittingLayout(region) ?: continue
            drawRegion(canvas, region, fitted.textSizePx)
            drawn++
        }

        return RenderResult(
            restoredRegions = restoredRegions.size,
            drawnRegions = drawn,
            skippedRegions = regions.size - drawn,
        )
    }

    private fun isValidRegion(
        page: Bitmap,
        region: AscentRenderRegion,
    ): Boolean {
        val bounds = region.bounds
        return !bounds.isEmpty &&
            bounds.left >= 0f &&
            bounds.top >= 0f &&
            bounds.right <= page.width.toFloat() &&
            bounds.bottom <= page.height.toFloat() &&
            region.translatedText.isNotBlank() &&
            region.minimumTextSizePx > 0f &&
            region.maximumTextSizePx >= region.minimumTextSizePx &&
            region.outlineWidthPx >= 0f
    }

    private fun createFittingLayout(region: AscentRenderRegion): FittedLayout? {
        val width = region.bounds.width().toInt().coerceAtLeast(1)
        val height = region.bounds.height()
        var lower = region.minimumTextSizePx
        var upper = region.sourceFontSizePx?.let { sourceSize ->
            minOf(
                region.maximumTextSizePx,
                AscentCsbRenderStyle.preferredMaximumTextSize(
                    originalTextSizePx = sourceSize,
                    isVertical = region.isVertical,
                    scale = region.fontScale,
                ),
            )
        } ?: region.maximumTextSizePx
        if (AscentCsbRenderStyle.isTooNarrow(width.toFloat(), lower)) return null
        var best: FittedLayout? = null

        repeat(TEXT_SIZE_SEARCH_ITERATIONS) {
            val candidateSize = (lower + upper) / 2f
            val candidate = createLayout(region, width, candidateSize)
            if (fits(candidate, width, height)) {
                best = FittedLayout(candidate, candidateSize)
                lower = candidateSize
            } else {
                upper = candidateSize
            }
        }

        if (best != null) return best
        val minimumLayout = createLayout(region, width, region.minimumTextSizePx)
        return if (fits(minimumLayout, width, height)) {
            FittedLayout(minimumLayout, region.minimumTextSizePx)
        } else {
            null
        }
    }

    private fun createLayout(
        region: AscentRenderRegion,
        width: Int,
        textSize: Float,
    ): StaticLayout {
        val paint = createTextPaint(region, textSize, Paint.Style.FILL)
        return StaticLayout.Builder
            .obtain(region.translatedText, 0, region.translatedText.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, LINE_SPACING_MULTIPLIER)
            .setIncludePad(false)
            .setHyphenationFrequency(
                if (region.useHyphenation) HYPHENATION_FREQUENCY else 0,
            )
            .setBreakStrategy(BREAK_STRATEGY)
            .build()
    }

    private fun fits(layout: StaticLayout, width: Int, height: Float): Boolean {
        if (layout.height > height) return false
        val widestLine = AscentCsbRenderStyle.widestLineWidth(
            (0 until layout.lineCount).map(layout::getLineWidth),
        )
        return widestLine <= width.toFloat()
    }

    private fun drawRegion(
        canvas: Canvas,
        region: AscentRenderRegion,
        textSize: Float,
    ) {
        val saveCount = canvas.save()
        try {
            canvas.translate(region.bounds.left, region.bounds.top)
            canvas.rotate(
                region.rotationDegrees,
                region.bounds.width() / 2f,
                region.bounds.height() / 2f,
            )
            canvas.clipRect(0f, 0f, region.bounds.width(), region.bounds.height())

            val outlineLayout = createLayout(
                region = region,
                width = region.bounds.width().toInt().coerceAtLeast(1),
                textSize = textSize,
                paintStyle = Paint.Style.STROKE,
            )
            outlineLayout.draw(canvas)

            val fillLayout = createLayout(
                region = region,
                width = region.bounds.width().toInt().coerceAtLeast(1),
                textSize = textSize,
                paintStyle = Paint.Style.FILL,
            )
            fillLayout.draw(canvas)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun createLayout(
        region: AscentRenderRegion,
        width: Int,
        textSize: Float,
        paintStyle: Paint.Style,
    ): StaticLayout {
        val paint = createTextPaint(region, textSize, paintStyle)
        return StaticLayout.Builder
            .obtain(region.translatedText, 0, region.translatedText.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, LINE_SPACING_MULTIPLIER)
            .setIncludePad(false)
            .setHyphenationFrequency(
                if (region.useHyphenation) HYPHENATION_FREQUENCY else 0,
            )
            .setBreakStrategy(BREAK_STRATEGY)
            .build()
    }

    private fun createTextPaint(
        region: AscentRenderRegion,
        textSize: Float,
        style: Paint.Style,
    ): TextPaint {
        val colors = AscentCsbRenderStyle.colors(
            sourceFillColor = region.textColor,
            preferenceHex = region.letteringColorOverride,
            sourceArtOutline = region.sourceArtOutlineColor,
            sourceSmallOutline = region.sourceSmallOutlineColor,
            isArt = region.isArt,
            isSmall = region.isSmall,
        )
        return TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = if (style == Paint.Style.STROKE) colors.outline else colors.fill
            this.textSize = textSize
            typeface = region.typeface
            textAlign = Paint.Align.CENTER
            this.style = style
            strokeWidth = AscentCsbRenderStyle.outlineWidthPx(
                textSizePx = textSize,
                isArt = region.isArt,
                isSmall = region.isSmall,
            )
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
    }

    companion object {
        const val LINE_SPACING_MULTIPLIER = 1.05f
        const val TEXT_SIZE_SEARCH_ITERATIONS = 9
        const val BREAK_STRATEGY = 1
        const val HYPHENATION_FREQUENCY = 2
    }
}
