package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect

/**
 * Kotlin port of woh.v(ArrayList<yjh>) and woh.w(yjh).
 *
 * This is the source's final loose-row-to-balloon merge pass. It does not replace woh.O(),
 * which is responsible for creating the Yjh inputs from page OCR and region analysis.
 */
internal object AscentYjhRowMerger {

    fun isMergeable(row: AscentYjh): Boolean =
        !row.i &&
            row.m == 0f &&
            row.n == null &&
            row.r.isEmpty()

    fun merge(rows: List<AscentYjh>): List<AscentYjh> {
        if (rows.isEmpty()) return rows

        val consumed = BooleanArray(rows.size)
        val mergedAt = arrayOfNulls<AscentYjh>(rows.size)

        for (baseIndex in rows.indices) {
            val base = rows[baseIndex]
            if (consumed[baseIndex] || base.c.isEmpty() || !isMergeable(base)) continue

            for (candidateIndex in rows.indices) {
                if (candidateIndex == baseIndex || consumed[candidateIndex]) continue
                val candidate = rows[candidateIndex]
                val candidateIsBelow = verticalCenterTwice(candidate.b) > verticalCenterTwice(base.b)
                val upperText = if (candidateIsBelow) base.a else candidate.a
                if (
                    candidate.c.isNotEmpty() ||
                    candidate.p ||
                    !isMergeable(candidate) ||
                    candidate.q !in MIN_JOIN_COUNT..MAX_JOIN_COUNT ||
                    candidate.o < MIN_JOIN_CONFIDENCE ||
                    endsWithSentencePunctuation(upperText)
                ) {
                    continue
                }

                if (!passesGeometry(base, candidate)) continue

                val joinedText = if (candidateIsBelow) {
                    "${base.a} ${candidate.a}"
                } else {
                    "${candidate.a} ${base.a}"
                }
                val joinedBounds = Rect(base.b).apply { union(candidate.b) }
                val joinedRegionBounds = Rect(base.e).apply { union(candidate.b) }

                mergedAt[baseIndex] = AscentYjh(
                    a = joinedText,
                    b = joinedBounds,
                    c = base.c,
                    d = base.d,
                    e = joinedRegionBounds,
                    f = base.f,
                    g = base.g,
                    h = base.h,
                    i = false,
                    j = false,
                    k = base.k,
                    l = base.l,
                    m = 0f,
                    n = null,
                    o = minOf(base.m, candidate.o),
                    p = base.p,
                    q = base.q + candidate.q,
                    r = listOf(candidate),
                    s = base.s,
                    t = false,
                )
                consumed[baseIndex] = true
                consumed[candidateIndex] = true
            }
        }

        if (mergedAt.all { it == null }) return rows

        return buildList(rows.size) {
            rows.indices.forEach { index ->
                val merged = mergedAt[index]
                when {
                    merged != null -> add(merged)
                    !consumed[index] -> add(rows[index])
                }
            }
        }
    }

    private fun passesGeometry(base: AscentYjh, candidate: AscentYjh): Boolean {
        val baseRegionArea = area(base.e)
        val baseTextArea = area(base.b)
        if (baseRegionArea < baseTextArea * MIN_REGION_TO_TEXT_AREA_RATIO) return false

        val maximumScale = maxOf(base.h, candidate.h)
        val minimumScale = maxOf(1, minOf(base.h, candidate.h))
        if (maximumScale * SCALE_RATIO_DENOMINATOR > minimumScale * SCALE_RATIO_NUMERATOR) {
            return false
        }

        val upper: Rect
        val lower: Rect
        if (verticalCenterTwice(candidate.b) > verticalCenterTwice(base.b)) {
            upper = base.b
            lower = candidate.b
        } else {
            upper = candidate.b
            lower = base.b
        }

        val verticalGap = lower.top - upper.bottom
        val maxHeight = maxOf(base.h, candidate.h)
        if (verticalGap < -(maxHeight / VERTICAL_OVERLAP_DIVISOR) || verticalGap > maxHeight) {
            return false
        }

        val horizontalOverlap = minOf(upper.right, lower.right) - maxOf(upper.left, lower.left)
        val minimumWidth = minOf(upper.width(), lower.width())
        if (horizontalOverlap * HORIZONTAL_OVERLAP_DENOMINATOR < minimumWidth) return false

        return candidate.b.left < base.e.right &&
            candidate.b.right > base.e.left &&
            candidate.b.top < base.e.bottom &&
            candidate.b.bottom > base.e.top
    }

    private fun endsWithSentencePunctuation(text: String): Boolean {
        val last = text.trimEnd().lastOrNull() ?: return false
        return last.code in SENTENCE_PUNCTUATION
    }

    private fun verticalCenterTwice(rect: Rect): Int = rect.top + rect.bottom

    private fun area(rect: Rect): Long =
        rect.width().coerceAtLeast(0).toLong() * rect.height().coerceAtLeast(0).toLong()

    private const val MIN_JOIN_COUNT = 1
    private const val MAX_JOIN_COUNT = 3
    private const val MIN_JOIN_CONFIDENCE = 0.65f
    private const val MIN_REGION_TO_TEXT_AREA_RATIO = 2L
    private const val SCALE_RATIO_NUMERATOR = 3
    private const val SCALE_RATIO_DENOMINATOR = 2
    private const val VERTICAL_OVERLAP_DIVISOR = 3
    private const val HORIZONTAL_OVERLAP_DENOMINATOR = 2

    private val SENTENCE_PUNCTUATION = setOf(
        0x2E, 0x21, 0x3F, 0x3002, 0xFF01, 0xFF1F, 0x2026, 0x2025,
        0x300D, 0x300F, 0xFF09, 0x29, 0x22, 0x27, 0x201D, 0x2019,
        0x7E, 0xFF5E, 0x0964, 0x0965, 0x061F, 0x06D4,
    )
}
