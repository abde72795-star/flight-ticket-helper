package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// KMK -->
/**
 * Ascent's join of a balloon's text with loose rows that go on from it (`woh.v`): rows that spill
 * out of the outline, so no balloon claimed them, while the sentence above them is unfinished.
 */
internal object AscentSpeechJoin {
    private const val SENTENCE_ENDS = ".!?。！？…‥」』）)\"'”’~～।॥؟۔"
    private const val MAX_LOOSE_LINES = 3
    private const val MIN_CONFIDENCE = 0.65f
    private const val LEVEL_DEGREES = 2f

    /** One grouped text. [balloon] is null for text no balloon claimed. */
    class Piece(
        val text: String,
        val box: BubbleRegionDetector.Bounds,
        val lines: Int,
        val confidence: Float,
        val angle: Float,
        val balloon: BubbleRegionDetector.Bounds?,
    )

    /** Pairs of (balloon text, loose rows) to join; every piece appears at most once. */
    fun pairs(pieces: List<Piece>): List<Pair<Int, Int>> {
        val taken = BooleanArray(pieces.size)
        val pairs = ArrayList<Pair<Int, Int>>()
        for (host in pieces.indices) {
            if (taken[host] || pieces[host].balloon == null) continue
            val loose = pieces.indices.firstOrNull { it != host && !taken[it] && goesOn(pieces[host], pieces[it]) }
                ?: continue
            taken[host] = true
            taken[loose] = true
            pairs += host to loose
        }
        return pairs
    }

    /** Whether the loose text is read before the balloon's own. */
    fun isAbove(loose: Piece, host: Piece): Boolean =
        loose.box.top + loose.box.bottom <= host.box.top + host.box.bottom

    private fun goesOn(host: Piece, loose: Piece): Boolean {
        val balloon = host.balloon ?: return false
        if (loose.balloon != null || abs(host.angle) > LEVEL_DEGREES || abs(loose.angle) > LEVEL_DEGREES) return false
        if (loose.lines !in 1..MAX_LOOSE_LINES || loose.confidence < MIN_CONFIDENCE) return false

        val above = isAbove(loose, host)
        val first = (if (above) loose.text else host.text).trimEnd()
        if (first.isNotEmpty() && first.last() in SENTENCE_ENDS) return false

        if (area(balloon) < area(host.box) * 2) return false
        val hostLine = host.box.height() / host.lines.coerceAtLeast(1)
        val looseLine = loose.box.height() / loose.lines.coerceAtLeast(1)
        val line = max(hostLine, looseLine)
        if (line * 2 > max(1, min(hostLine, looseLine)) * 3) return false

        val upper = if (above) loose.box else host.box
        val lower = if (above) host.box else loose.box
        val gap = lower.top - upper.bottom
        if (gap < -line / 3 || gap > line) return false
        val shared = min(upper.right, lower.right) - max(upper.left, lower.left)
        if (shared * 2 < min(upper.width(), lower.width())) return false

        // The loose rows must still touch the balloon they spilled out of.
        val box = loose.box
        return box.left < balloon.right && box.right > balloon.left && box.top < balloon.bottom && box.bottom > balloon.top
    }

    private fun area(bounds: BubbleRegionDetector.Bounds): Long =
        max(0, bounds.width()).toLong() * max(0, bounds.height())

    /** Applies the join to grouped OCR blocks; [balloonOf] is the balloon that claimed a block, if any. */
    fun join(blocks: List<TextBlock>, balloonOf: (TextBlock) -> BubbleRegionDetector.Bounds?): List<TextBlock> {
        val pieces = blocks.map {
            Piece(
                text = it.text,
                box = BubbleRegionDetector.Bounds(it.box.left, it.box.top, it.box.right, it.box.bottom),
                lines = it.text.count { c -> c == '\n' } + 1,
                confidence = it.confidence ?: 1f,
                angle = it.angle,
                balloon = balloonOf(it),
            )
        }
        val pairs = pairs(pieces)
        if (pairs.isEmpty()) return blocks
        val result = ArrayList<TextBlock?>(blocks)
        for ((host, loose) in pairs) {
            val parts = if (isAbove(pieces[loose], pieces[host])) {
                listOf(blocks[loose], blocks[host])
            } else {
                listOf(blocks[host], blocks[loose])
            }
            val (box, angle, outline) = mergedGeometry(parts)
            result[host] = blocks[host].copy(
                box = box,
                text = parts.joinToString("\n") { it.text.trim() },
                confidence = parts.mapNotNull { it.confidence }.minOrNull(),
                angle = angle,
                corners = outline,
                lines = parts.flatMap { it.lineBoxes() },
            )
            result[loose] = null
        }
        return result.filterNotNull()
    }
}
// KMK <--
