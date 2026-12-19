package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.max
import kotlin.math.min

// KMK -->
/** The ink of one printed character, trimmed to its own box. */
internal class Glyph(val width: Int, val height: Int, private val ink: BooleanArray) {
    fun at(x: Int, y: Int): Boolean = x in 0 until width && y in 0 until height && ink[y * width + x]

    /** Share of the cells in [x0, x1) by [y0, y1) that are ink. */
    fun fill(x0: Int, y0: Int, x1: Int, y1: Int): Float {
        var count = 0
        var total = 0
        for (y in max(0, y0) until min(height, y1)) {
            for (x in max(0, x0) until min(width, x1)) {
                total++
                if (ink[y * width + x]) count++
            }
        }
        return if (total == 0) 0f else count.toFloat() / total
    }

    val aspect: Float get() = width.toFloat() / height

    /** Whether the ink encloses some background (the eye of a 0, an O, an 8). */
    fun hasHole(): Boolean {
        val seen = BooleanArray((width + 2) * (height + 2))
        val stride = width + 2
        val queue = ArrayDeque<Int>()
        queue.add(0)
        seen[0] = true
        while (queue.isNotEmpty()) {
            val at = queue.removeFirst()
            val x = at % stride
            val y = at / stride
            for ((dx, dy) in NEIGHBOURS) {
                val nx = x + dx
                val ny = y + dy
                if (nx !in 0 until stride || ny !in 0 until height + 2) continue
                val next = ny * stride + nx
                if (seen[next] || at(nx - 1, ny - 1)) continue
                seen[next] = true
                queue.add(next)
            }
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (!at(x, y) && !seen[(y + 1) * stride + x + 1]) return true
            }
        }
        return false
    }

    /** Ink columns / rows of the glyph's first rows, as a share of its width. */
    fun rowCoverage(from: Int, to: Int): Float {
        var columns = 0
        for (x in 0 until width) if ((from until to).any { at(x, it) }) columns++
        return columns.toFloat() / width
    }

    /** Leftmost to rightmost ink of the first [rows] rows, as a share of the width. */
    fun topSpan(rows: Int): Float {
        var left = width
        var right = -1
        for (y in 0 until min(rows, height)) {
            for (x in 0 until width) {
                if (at(x, y)) {
                    left = min(left, x)
                    right = max(right, x)
                }
            }
        }
        return if (right < left) 0f else (right - left + 1).toFloat() / width
    }

    fun rowWidth(y: Int): Int = (0 until width).count { at(it, y) }

    private companion object {
        val NEIGHBOURS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    }
}

/**
 * What a printed shape is, whatever the font draws it like: a zero is a narrow oval beside the round O, a 5 has
 * a straight bar across its top where an S curves, a T has its bar and no foot where a 1 has a flag or a base and
 * an I is a plain bar. Each answers null when the shape does not settle it.
 */
internal object GlyphShape {
    /** Narrower than this (width over height) it is a zero; wider than [LETTER_O] it is the letter. */
    const val ZERO_MAX_ASPECT = 0.72f
    const val LETTER_O_MIN_ASPECT = 0.86f
    private const val FIVE_BAR = 0.88f
    private const val S_BAR = 0.78f

    fun zeroOrO(glyph: Glyph): Char? {
        if (glyph.height < MIN_SIDE || !glyph.hasHole()) return null
        return when {
            glyph.aspect <= ZERO_MAX_ASPECT -> '0'
            glyph.aspect >= LETTER_O_MIN_ASPECT -> 'O'
            else -> null
        }
    }

    fun fiveOrS(glyph: Glyph): Char? {
        if (glyph.height < MIN_SIDE || glyph.hasHole()) return null
        val span = glyph.topSpan(max(1, glyph.height / 12))
        return when {
            span >= FIVE_BAR -> '5'
            span <= S_BAR -> 'S'
            else -> null
        }
    }

    fun oneOrBar(glyph: Glyph): Char? {
        if (glyph.height < MIN_SIDE || glyph.hasHole()) return null
        val band = max(1, glyph.height / 8)
        val top = glyph.rowCoverage(0, band)
        val bottom = glyph.rowCoverage(glyph.height - band, glyph.height)
        val stem = glyph.fill(glyph.width / 2, 0, glyph.width / 2 + 1, glyph.height)
        if (top >= 0.85f && bottom >= 0.85f) return 'I'
        if (top >= 0.85f && bottom < 0.6f && stem >= 0.75f) return 'T'
        if (glyph.aspect > 0.7f) return null
        val widths = (0 until glyph.height).map { glyph.rowWidth(it) }.sorted()
        val median = max(1, widths[widths.size / 2])
        val ratio = widths.last().toFloat() / median
        return when {
            ratio >= 1.7f -> '1'
            ratio <= 1.3f -> 'I'
            else -> null
        }
    }

    private const val MIN_SIDE = 6
}

/** Cuts a line's ink into one glyph per printed character, and settles digit-or-letter characters by shape. */
internal object GlyphSegmenter {
    /** Runs of ink columns, left to right; a dot over an i or the two parts of a ! share their column. */
    fun columnRuns(ink: BooleanArray, width: Int, height: Int): List<IntRange> {
        val runs = ArrayList<IntRange>()
        var start = -1
        for (x in 0..width) {
            val inked = x < width && (0 until height).any { ink[it * width + x] }
            if (inked && start < 0) start = x
            if (!inked && start >= 0) {
                runs += start until x
                start = -1
            }
        }
        return runs
    }

    fun glyph(ink: BooleanArray, width: Int, height: Int, run: IntRange): Glyph? {
        var top = height
        var bottom = -1
        for (y in 0 until height) {
            for (x in run) {
                if (ink[y * width + x]) {
                    top = min(top, y)
                    bottom = max(bottom, y)
                }
            }
        }
        if (bottom < top) return null
        val w = run.last - run.first + 1
        val h = bottom - top + 1
        return Glyph(w, h, BooleanArray(w * h) { ink[(top + it / w) * width + run.first + it % w] })
    }
}

internal object GlyphShapeFixer {
    private val TOKEN = Regex("[A-Za-z0-9]+")
    private val DIGITS = setOf('0', '5', '1')

    /**
     * [text] with the digit-or-letter characters of its numeric-looking tokens settled by the shape of their
     * glyphs in [ink] (a [width] by [height] mask of the line). Anything uncertain, or a line whose glyphs cannot
     * be matched one to one with its characters, stays as read.
     */
    fun fixText(text: String, ink: BooleanArray, width: Int, height: Int): String {
        if (text.none(Char::isDigit) || text.any(Char::isLowerCase)) return text
        val positions = text.indices.filter { !text[it].isWhitespace() }
        val runs = GlyphSegmenter.columnRuns(ink, width, height)
        if (runs.size != positions.size) return text
        val glyphs = runs.map { GlyphSegmenter.glyph(ink, width, height, it) ?: return text }
        val tallest = glyphs.maxOf { it.height }
        val result = text.toCharArray()
        for (token in TOKEN.findAll(text)) {
            if (token.value.none(Char::isDigit)) continue
            val verdicts = HashMap<Int, Char>()
            for (index in token.range) {
                val glyph = glyphs[positions.indexOf(index)]
                if (glyph.height * 10 < tallest * 7) continue
                val verdict = when (text[index]) {
                    '0', 'O' -> GlyphShape.zeroOrO(glyph)
                    '5', 'S' -> GlyphShape.fiveOrS(glyph)
                    '1', 'I', 'l', 'T' -> GlyphShape.oneOrBar(glyph)
                    else -> null
                } ?: continue
                verdicts[index] = verdict
            }
            // One token is all digits or all letters; shapes that disagree settle nothing.
            if (verdicts.values.any { it in DIGITS } && verdicts.values.any { it !in DIGITS }) continue
            // A 2, 3, 4... in the token makes it a number; a B, H, R... makes it a word or a code.
            val surelyNumber = token.value.any { it.isDigit() && it !in "015" }
            val surelyWord = token.value.any { it.isLetter() && it !in "OSITl" }
            if (surelyNumber && verdicts.values.any { it !in DIGITS }) continue
            if (surelyWord && verdicts.values.any { it in DIGITS }) continue
            for ((index, char) in verdicts) result[index] = char
        }
        return String(result)
    }
}
// KMK <--
