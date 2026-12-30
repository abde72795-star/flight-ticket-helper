package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Color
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
        return rgb or (0xff shl 24)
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
            linearizeSrgbChannel(Color.red(fillColor)) * 0.2126 +
                linearizeSrgbChannel(Color.green(fillColor)) * 0.7152 +
                linearizeSrgbChannel(Color.blue(fillColor)) * 0.0722
        return if (luminance > 0.179) Color.BLACK else Color.WHITE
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
        return max(
            13f,
            max(
                (if (isVertical) 0.9f else 1f) * originalTextSizePx * scale,
                min(originalTextSizePx * 1.4f, 18f),
            ),
        )
    }

    /** csb.m17403F: narrow regions are rejected below 4.5 × font size. */
    fun isTooNarrow(widthPx: Float, textSizePx: Float): Boolean =
        widthPx < textSizePx * 4.5f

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
}
