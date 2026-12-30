package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect

/**
 * Input line retained by woh.n1 after OCR-row filtering and grouping.
 * It intentionally exposes only the fields consumed by the source Yjh constructor.
 */
internal data class AscentYjhTextLine(
    val text: String,
    val bounds: Rect,
)

/** Group-level metadata consumed by woh.n1. */
internal data class AscentYjhTextGroup(
    val text: String,
    val fontScale: Float,
    val isArt: Boolean,
)

/**
 * Port of woh.m38320n1(yjh, List<pkh>, xzm).
 *
 * [lineHeight] is the result of the caller's woh.m38335v0 median-size calculation;
 * keeping it as an explicit input prevents this constructor port from silently replacing
 * the source's orientation/duplicate-line policy with a guessed heuristic.
 */
internal object AscentYjhLineGroupFactory {

    fun create(
        source: AscentYjh,
        lines: List<AscentYjhTextLine>,
        group: AscentYjhTextGroup,
        lineHeight: Int,
    ): AscentYjh {
        require(lines.isNotEmpty()) { "A Yjh line group must contain at least one OCR line" }

        val textBounds = Rect(lines.first().bounds)
        lines.forEach { textBounds.union(it.bounds) }

        // woh.n1 keeps the source d rectangle unless it is smaller than the joined OCR bounds.
        val layoutBounds = if (area(source.d) < area(textBounds)) {
            Rect(textBounds)
        } else {
            source.d
        }

        val regionBounds = Rect(source.e).apply { union(textBounds) }
        val appendedLineRects = lines.map { Rect(it.bounds) }

        return AscentYjh(
            a = group.text,
            b = textBounds,
            c = source.c,
            d = layoutBounds,
            e = regionBounds,
            f = source.f,
            g = source.g,
            h = maxOf(1, lineHeight),
            i = group.isArt,
            j = source.j,
            k = source.k,
            l = source.l + appendedLineRects,
            m = 0f,
            n = null,
            o = group.fontScale,
            p = source.p,
            q = lines.size,
            r = source.r,
            s = null,
            t = false,
        )
    }

    private fun area(rect: Rect): Long =
        rect.width().coerceAtLeast(0).toLong() * rect.height().coerceAtLeast(0).toLong()
}
