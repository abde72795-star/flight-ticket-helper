package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Source csb/gld lettering and layout constants.
 *
 * Color parsing, relative luminance and outline-width selection mirror gld.m21461b/m21463d/
 * m21465f and csb.m17409e/m17403F/m17404G/m17430z.
 */
internal object AscentCsbRenderStyle {

    data class Colors(
        val fill: Int,
        val outline: Int,
        val hasPreferenceOverride: Boolean,
    )

    fun parseLetteringColor(value: String?): Int? {
        if (value == null || value.length != 7 || value[0] != '#') return null
        var rgb = 0
        for (index in 1 until value.length) {
            val digit = value[index].digitToIntOrNull(16) ?: return null
            rgb = (rgb shl 4) or digit
        }
        return rgb or 0xff000000.toInt()
    }

    fun linearizeSrgbChannel(value: Int): Double {
        val channel = value.coerceIn(0, 255) / 255.0
        return if (channel <= 0.04045) {
            channel / 12.92
        } else {
            ((channel + 0.055) / 1.055).pow(2.4)
        }
    }

    fun contrastingOutlineColor(fillColor: Int): Int {
        val luminance =
            linearizeSrgbChannel(red(fillColor)) * 0.2126 +
                linearizeSrgbChannel(green(fillColor)) * 0.7152 +
                linearizeSrgbChannel(blue(fillColor)) * 0.0722
        return if (luminance > 0.179) BLACK else WHITE
    }

    fun colors(
        sourceFillColor: Int,
        preferenceHex: String?,
        sourceArtOutline: Int,
        sourceSmallOutline: Int,
        isArt: Boolean,
        isSmall: Boolean,
    ): Colors {
        val override = parseLetteringColor(preferenceHex)
        val fill = override ?: sourceFillColor
        val outline = if (override != null) {
            contrastingOutlineColor(fill)
        } else {
            when {
                isArt -> sourceArtOutline
                isSmall -> sourceSmallOutline
                else -> contrastingOutlineColor(fill)
            }
        }
        return Colors(
            fill = fill,
            outline = outline,
            hasPreferenceOverride = override != null,
        )
    }

    /** csb.m17409e: Ascent's per-region maximum text-size preference. */
    fun preferredMaximumTextSize(
        originalTextSizePx: Float,
        isVertical: Boolean,
        scale: Float,
    ): Float {
        require(originalTextSizePx.isFinite() && originalTextSizePx > 0f)
        require(scale.isFinite() && scale > 0f)
        val scaledSourceSize = (if (isVertical) 0.9f else 1f) * originalTextSizePx * scale
        val cappedSourceSize = min(originalTextSizePx * 1.4f, 18f)
        return max(13f, max(scaledSourceSize, cappedSourceSize))
    }

    /** csb.m17403F: narrow regions are rejected below 4.5 × font size. */
    fun isTooNarrow(widthPx: Float, textSizePx: Float): Boolean =
        widthPx < textSizePx * 4.5f

    /**
     * csb.o: nine-step binary search for the largest text size that fits the source rectangle.
     * The source uses the same lower/upper midpoint update and returns null when no candidate fit.
     */
    fun largestFittingTextSize(
        minimumTextSizePx: Float,
        maximumTextSizePx: Float,
        fits: (Float) -> Boolean,
    ): Float? {
        require(minimumTextSizePx.isFinite() && minimumTextSizePx > 0f)
        require(maximumTextSizePx.isFinite() && maximumTextSizePx > 0f)
        if (maximumTextSizePx < minimumTextSizePx) return null

        var lower = minimumTextSizePx
        var upper = maximumTextSizePx
        var best: Float? = null
        repeat(TEXT_SIZE_SEARCH_ITERATIONS) {
            val candidate = (lower + upper) / 2f
            if (fits(candidate)) {
                best = candidate
                lower = candidate
            } else {
                upper = candidate
            }
        }
        return best
    }

    /** csb.m17404G: max StaticLayout line width. */
    fun widestLineWidth(lineWidths: Iterable<Float>): Float =
        lineWidths.maxOfOrNull { it.coerceAtLeast(0f) } ?: 0f

    /** csb.m17430z: outline stroke depends on region class and fitted font size. */
    fun outlineWidthPx(textSizePx: Float, isArt: Boolean, isSmall: Boolean): Float {
        require(textSizePx.isFinite() && textSizePx > 0f)
        return when {
            isArt -> max(2.5f, textSizePx * 0.22f)
            isSmall -> max(2f, textSizePx * 0.16f)
            else -> max(2f, textSizePx * 0.1f)
        }
    }

    private fun red(color: Int): Int = (color ushr 16) and 0xff
    private fun green(color: Int): Int = (color ushr 8) and 0xff
    private fun blue(color: Int): Int = color and 0xff

    const val TEXT_SIZE_SEARCH_ITERATIONS = 9

    private const val BLACK = -0x1000000
    private const val WHITE = -1
}
