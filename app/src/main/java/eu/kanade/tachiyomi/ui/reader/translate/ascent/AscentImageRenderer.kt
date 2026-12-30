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
    /** Original zrb metadata required by csb.l -> gbc.f background restoration. */
    val backgroundRepair: AscentCsbBackgroundState? = null,
)

/** Required adapter to the original gbc background restoration stage. */
internal fun interface AscentBackgroundRestorer {
    fun restore(bitmap: Bitmap, region: AscentRenderRegion): Boolean

    /**
     * Source csb.z batches every region's GBC pass before invoking any deferred trb cleanup.
     * Simple restorers may keep the default per-region behavior; the GBC/CSB adapter overrides
     * this to preserve the source's two-phase ordering across the complete page.
     */
    fun restoreAll(bitmap: Bitmap, regions: List<AscentRenderRegion>): Int =
        regions.count { restore(bitmap, it) }
}

/**
 * csb Canvas/StaticLayout rendering core.
 *
 * Source csb first attempts background removal for every eligible zrb region, records/logs
 * regions where gbc erased nothing, then continues to layout and draw translated text. A failed
 * erasure attempt is not a condition that suppresses the source text-rendering stage.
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
        // csb.z completes all background-removal attempts before creating/drawing on Canvas.
        // gbc returning zero is reported by csb.w but does not suppress the translated overlay.
        val restoredRegions = backgroundRestorer.restoreAll(page, validRegions)
        val canvas = Canvas(page)
        var drawn = 0

        for (region in validRegions) {
            val fitted = createFittingLayout(region) ?: continue
            drawRegion(canvas, region, fitted.textSizePx)
            drawn++
        }

        return RenderResult(
            restoredRegions = restoredRegions,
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
        val minimumTextSize = region.minimumTextSizePx
        val sourceMaximum = region.sourceFontSizePx?.let { sourceSize ->
            AscentCsbRenderStyle.preferredMaximumTextSize(
                originalTextSizePx = sourceSize,
                isVertical = region.isVertical,
                scale = region.fontScale,
            )
        } ?: region.maximumTextSizePx

        // csb.o starts its search at min(rect.height, source maximum), not at the raw
        // user maximum. This avoids spending all nine search steps above the available height.
        val maximumTextSize = minOf(height, region.maximumTextSizePx, sourceMaximum)
        if (maximumTextSize < minimumTextSize) return null
        if (AscentCsbRenderStyle.isTooNarrow(width.toFloat(), minimumTextSize)) return null

        val fittedSize = AscentCsbRenderStyle.largestFittingTextSize(
            minimumTextSizePx = minimumTextSize,
            maximumTextSizePx = maximumTextSize,
        ) { candidateSize ->
            fits(createLayout(region, width, candidateSize), width, height)
        }

        if (fittedSize != null) {
            return FittedLayout(
                layout = createLayout(region, width, fittedSize),
                textSizePx = fittedSize,
            )
        }

        // The source has a separate permissive fallback for one CSB layout mode. This
        // renderer does not infer that mode from OCR flags; retain the previous safe behavior
        // and draw only when the minimum layout actually fits.
        val minimumLayout = createLayout(region, width, minimumTextSize)
        return if (fits(minimumLayout, width, height)) {
            FittedLayout(minimumLayout, minimumTextSize)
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
        const val BREAK_STRATEGY = 1
        const val HYPHENATION_FREQUENCY = 2
    }
}
