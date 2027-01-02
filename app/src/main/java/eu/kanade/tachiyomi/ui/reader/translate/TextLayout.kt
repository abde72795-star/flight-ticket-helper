package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Pure text-block layout helpers for geometry returned by Chromium Lens. */
object TextLayout {

    /**
     * Groups recognised text lines into speech bubbles / captions: lines that overlap horizontally,
     * follow each other closely and have similar height are joined.
     */
    fun mergeLines(
        lines: List<TextBlock>,
        joinStacked: Boolean = false, // KMK
        sameSpeechRegion: (TextBlock, TextBlock) -> Boolean? = { _, _ -> true },
    ): List<TextBlock> {
        // Chromium Lens may return one box per word or glyph. Reassemble adjacent fragments
        // on the same horizontal baseline before grouping stacked lines into a dialogue block.
        // KMK: tall CJK columns are read right to left by mergeVerticalColumns; joining them here
        // as a horizontal row would put them left to right.
        val (columns, rows) = lines.partition(::isTallCjkColumn)
        val horizontal = mergeHorizontalFragments(rows, sameSpeechRegion)
        val groups = ArrayList<MutableList<TextBlock>>()
        for (line in horizontal.sortedWith(compareBy({ it.box.top }, { it.box.left }))) {
            val target = groups.firstOrNull { group ->
                // A positive "different balloon" result is authoritative. Geometry may join
                // stacked lines only when the detector could not establish ownership.
                val ownership = group.map { existing -> sameSpeechRegion(existing, line) }
                (
                    ownership.all { it == true } ||
                        (joinStacked && ownership.none { it == false } &&
                            group.any { existing -> isStackedLine(existing, line) })
                    ) &&
                    group.none { existing -> sameHorizontalRow(existing, line) } &&
                    belongsWithinSpeechGroup(group, line)
            }
            if (target != null) target.add(line) else groups.add(mutableListOf(line))
        }
        val merged = groups.map { group ->
            val rtl = isRightToLeftGroup(group)
            val ordered = group.sortedWith(compareBy<TextBlock> { it.box.top }.thenBy { if (rtl) -it.box.right else it.box.left })
            // KMK -->
            val (box, angle, outline) = mergedGeometry(ordered)
            val text = ordered.joinToString(separator = "\n") { it.text.trim() }
            TextBlock(box, text, confidence = aggregateConfidence(ordered), angle = angle, corners = outline, wordBoxes = ordered.flatMap { it.wordBoxes })
            // KMK <--
        }
        return orderBlocks(merged + columns) // KMK
    }

    // KMK -->
    private fun isTallCjkColumn(block: TextBlock): Boolean =
        ScriptDetector.isCjk(block.text) && block.box.height() >= 24 && block.box.height() > block.box.width() * 1.5f

    private fun isStackedLine(first: TextBlock, second: TextBlock): Boolean {
        val height = min(first.box.height(), second.box.height()).coerceAtLeast(1)
        val width = min(first.box.width(), second.box.width()).coerceAtLeast(1)
        val overlap = min(first.box.right, second.box.right) - max(first.box.left, second.box.left)
        val gap = max(first.box.top, second.box.top) - min(first.box.bottom, second.box.bottom)
        return overlap >= width * 0.5f && gap <= height * 0.8f
    }
    // KMK <--

    private fun mergeHorizontalFragments(
        lines: List<TextBlock>,
        sameSpeechRegion: (TextBlock, TextBlock) -> Boolean?,
    ): List<TextBlock> {
        val rows = ArrayList<MutableList<TextBlock>>()
        for (line in lines.sortedWith(compareBy({ it.box.centerY() }, { it.box.left }))) {
            val target = rows.firstOrNull { row ->
                val ownership = row.map { existing -> sameSpeechRegion(existing, line) }
                ownership.none { it == false } &&
                    row.any { existing ->
                        sameHorizontalRow(existing, line) && canJoinHorizontalFragments(existing, line)
                    }
            }
            if (target == null) rows.add(mutableListOf(line)) else target.add(line)
        }
        return rows.map { row ->
            val rtl = isRightToLeftGroup(row)
            val ordered = if (rtl) row.sortedByDescending { it.box.right } else row.sortedBy { it.box.left }
            val bounds = android.graphics.Rect(ordered.first().box)
            ordered.drop(1).forEach { bounds.union(it.box) }
            val text = StringBuilder()
            var previous: TextBlock? = null
            for (block in ordered) {
                val prior = previous
                if (prior != null && needsHorizontalSpace(prior, block)) text.append(' ')
                text.append(block.text.trim())
                previous = block
            }
            // KMK -->
            val (_, angle, outline) = mergedGeometry(ordered)
            TextBlock(bounds, text.toString(), confidence = aggregateConfidence(ordered), angle = angle, corners = outline, wordBoxes = ordered.flatMap { it.wordBoxes })
            // KMK <--
        }
    }

    private fun canJoinHorizontalFragments(first: TextBlock, second: TextBlock): Boolean {
        val height = min(first.box.height(), second.box.height()).coerceAtLeast(1)
        val gap = max(0, max(first.box.left, second.box.left) - min(first.box.right, second.box.right))
        val cjk = ScriptDetector.isCjk(first.text) || ScriptDetector.isCjk(second.text)
        val maxGap = max(8, (height * if (cjk) 0.9f else 1.15f).toInt())
        return gap <= maxGap
    }

    private fun needsHorizontalSpace(previous: TextBlock, current: TextBlock): Boolean {
        // [previous] and [current] are already in the row's reading order,
        // including right-to-left Japanese rows.
        val a = previous.text.trim().lastOrNull() ?: return false
        val b = current.text.trim().firstOrNull() ?: return false
        if (b in ".,!?;:，。！？；：、)]}»」』】）" || a in "([{«「『【（") return false
        val height = min(previous.box.height(), current.box.height()).coerceAtLeast(1)
        val gap = max(0, max(previous.box.left, current.box.left) - min(previous.box.right, current.box.right))
        val aCjk = ScriptDetector.isCjk(previous.text)
        val bCjk = ScriptDetector.isCjk(current.text)
        if (aCjk && bCjk) return false
        val threshold = if (aCjk || bCjk) height * 0.18f else height * 0.28f
        return gap > threshold
    }

    /** Pure geometry/text representation used to unit-test vertical column grouping off-device. */
    data class VerticalTextColumn(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val text: String,
        val confidence: Float? = null,
        val wordBoxes: List<OcrWordBox> = emptyList(),
    ) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2
    }

    /**
     * Merge adjacent vertical CJK columns into dialogue regions. Manga order is
     * top-to-bottom inside a column, then right-to-left across columns.
     */
    fun mergeVerticalColumnSegments(
        columns: List<VerticalTextColumn>,
        sameSpeechRegion: (VerticalTextColumn, VerticalTextColumn) -> Boolean = { _, _ -> true },
    ): List<VerticalTextColumn> {
        if (columns.size < 2) return columns
        val groups = ArrayList<MutableList<VerticalTextColumn>>()
        for (column in columns.sortedByDescending { it.centerX }) {
            val group = groups.firstOrNull { candidate ->
                candidate.all { sameSpeechRegion(it, column) } &&
                    candidate.any { areAdjacentVerticalColumns(it, column) }
            }
            if (group == null) groups.add(mutableListOf(column)) else group.add(column)
        }
        return groups.map { group ->
            val ordered = group.sortedByDescending { it.centerX }
            VerticalTextColumn(
                left = ordered.minOf { it.left },
                top = ordered.minOf { it.top },
                right = ordered.maxOf { it.right },
                bottom = ordered.maxOf { it.bottom },
                text = ordered.joinToString(separator = "") { it.text.replace("\n", "").trim() },
                confidence = aggregateTextConfidence(ordered.map { it.text to it.confidence }),
                wordBoxes = ordered.flatMap { it.wordBoxes },
            )
        }.sortedByDescending { it.centerX }
    }

    /** Combines vertical text blocks from Chromium Lens. */
    fun mergeVerticalColumns(
        blocks: List<TextBlock>,
        sameSpeechRegion: (TextBlock, TextBlock) -> Boolean = { _, _ -> true },
    ): List<TextBlock> {
        fun isVertical(block: TextBlock): Boolean =
            ScriptDetector.isCjk(block.text) && block.box.height() >= 24 &&
                block.box.height() > block.box.width() * 1.2f

        val vertical = blocks.filter(::isVertical)
        if (vertical.isEmpty()) return blocks
        val nonVertical = blocks.filterNot(::isVertical)

        // Chromium Lens may return several short line fragments for one physical vertical column.
        // Join those fragments top-to-bottom before considering neighbouring columns.
        val fragmentGroups = ArrayList<MutableList<TextBlock>>()
        for (fragment in vertical.sortedWith(compareBy({ it.box.centerX() }, { it.box.top }))) {
            val target = fragmentGroups.mapNotNull { group ->
                val left = group.minOf { it.box.left }
                val right = group.maxOf { it.box.right }
                val top = group.minOf { it.box.top }
                val bottom = group.maxOf { it.box.bottom }
                val overlapX = min(right, fragment.box.right) - max(left, fragment.box.left)
                val overlapRatio = overlapX.toFloat() / min(right - left, fragment.box.width()).coerceAtLeast(1)
                val gapY = max(0, max(top, fragment.box.top) - min(bottom, fragment.box.bottom))
                val typicalHeight = group.map { it.box.height() }.average().toFloat().coerceAtLeast(1f)
                val maxGap = max(24, (max(typicalHeight, fragment.box.height().toFloat()) * 1.5f).toInt())
                if (overlapRatio >= 0.35f && gapY <= maxGap && group.all { sameSpeechRegion(it, fragment) }) {
                    abs((left + right) / 2 - fragment.box.centerX()) to group
                } else {
                    null
                }
            }.minByOrNull { it.first }?.second
            if (target == null) fragmentGroups.add(mutableListOf(fragment)) else target.add(fragment)
        }

        val columnBlocks = fragmentGroups.map { group ->
            val ordered = group.sortedBy { it.box.top }
            val bounds = android.graphics.Rect(ordered.first().box)
            ordered.drop(1).forEach { bounds.union(it.box) }
            TextBlock(
                bounds,
                ordered.joinToString(separator = "") { it.text.replace("\n", "").trim() },
                verticalSource = true,
                confidence = aggregateConfidence(ordered),
                wordBoxes = ordered.flatMap { it.wordBoxes },
            )
        }
        val merged = mergeVerticalColumnSegments(
            columns = columnBlocks.map { VerticalTextColumn(it.box.left, it.box.top, it.box.right, it.box.bottom, it.text, it.confidence, it.wordBoxes) },
            sameSpeechRegion = { a, b ->
                sameSpeechRegion(
                    TextBlock(android.graphics.Rect(a.left, a.top, a.right, a.bottom), a.text, wordBoxes = a.wordBoxes),
                    TextBlock(android.graphics.Rect(b.left, b.top, b.right, b.bottom), b.text, wordBoxes = b.wordBoxes),
                )
            },
        ).map {
            TextBlock(
                android.graphics.Rect(it.left, it.top, it.right, it.bottom),
                it.text,
                verticalSource = true,
                confidence = it.confidence,
                wordBoxes = it.wordBoxes,
            )
        }
        return orderBlocks(nonVertical + merged)
    }

    private fun areAdjacentVerticalColumns(a: VerticalTextColumn, b: VerticalTextColumn): Boolean {
        val minHeight = min(a.height, b.height).coerceAtLeast(1)
        val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (overlapY.toFloat() / minHeight < 0.45f) return false
        val gapX = max(0, max(a.left, b.left) - min(a.right, b.right))
        val maxWidth = max(a.width, b.width).coerceAtLeast(1)
        if (gapX > max(16, (maxWidth * 1.1f).toInt())) return false
        val heightRatio = max(a.height, b.height).toFloat() / min(a.height, b.height).coerceAtLeast(1)
        return heightRatio <= 2.2f
    }

    /**
     * Vertical CJK columns retain manga right-to-left/top-to-bottom order.
     * Horizontal rows infer direction from their own Unicode text, independently per row.
     */
    fun orderBlocks(blocks: List<TextBlock>): List<TextBlock> {
        if (blocks.size < 2) return blocks
        val verticalCjk = blocks.filter { block ->
            block.verticalSource || (ScriptDetector.isCjk(block.text) && block.box.height() > block.box.width() * 1.35f)
        }
        val totalArea = blocks.sumOf { it.box.width().coerceAtLeast(1).toLong() * it.box.height().coerceAtLeast(1) }
        val verticalArea = verticalCjk.sumOf { it.box.width().coerceAtLeast(1).toLong() * it.box.height().coerceAtLeast(1) }
        val verticalLayout = verticalCjk.isNotEmpty() &&
            (verticalCjk.size * 5 >= blocks.size || verticalArea * 100 >= totalArea * 12)
        val rows = ArrayList<MutableList<TextBlock>>()
        for (block in blocks.filterNot { it in verticalCjk }.sortedBy { it.box.top }) {
            val row = rows.firstOrNull { candidate -> candidate.any { sameHorizontalRow(it, block) } }
            if (row == null) rows.add(mutableListOf(block)) else row.add(block)
        }
        if (verticalLayout) {
            // Keep vertical manga columns right-to-left, but treat each horizontal row as
            // one reading unit so its own Chinese/English direction is preserved.
            data class ReadingUnit(val blocks: List<TextBlock>, val centerX: Float, val top: Int, val vertical: Boolean)
            val units = verticalCjk.map { block ->
                ReadingUnit(listOf(block), block.box.exactCenterX(), block.box.top, vertical = true)
            } + rows.map { row ->
                val left = row.minOf { it.box.left }
                val right = row.maxOf { it.box.right }
                ReadingUnit(row, (left + right) / 2f, row.minOf { it.box.top }, vertical = false)
            }
            return units.sortedWith(compareByDescending<ReadingUnit> { it.centerX }.thenBy { it.top })
                .flatMap { unit ->
                    if (unit.vertical) {
                        unit.blocks.sortedBy { it.box.top }
                    } else if (isRightToLeftGroup(unit.blocks)) {
                        unit.blocks.sortedByDescending { it.box.right }
                    } else {
                        unit.blocks.sortedBy { it.box.left }
                    }
                }
        }
        return rows.sortedBy { row -> row.minOf { it.box.top } }.flatMap { row ->
            if (isRightToLeftGroup(row)) row.sortedByDescending { it.box.right } else row.sortedBy { it.box.left }
        }
    }

    private fun isRightToLeftGroup(blocks: List<TextBlock>): Boolean {
        var rtlWeight = 0
        var ltrWeight = 0
        blocks.forEach { block ->
            val weight = block.text.count(Char::isLetter).coerceAtLeast(1)
            val script = ScriptDetector.detect(block.text)
            val readsRightToLeft = ScriptDetector.isRightToLeft(block.text) || script == Script.JAPANESE
            if (readsRightToLeft) rtlWeight += weight else ltrWeight += weight
        }
        return rtlWeight > 0 && rtlWeight >= ltrWeight
    }

    private fun sameHorizontalRow(first: TextBlock, second: TextBlock): Boolean {
        if (isPartlyOverlappedStack(first, second)) return false // KMK
        val overlap = min(first.box.bottom, second.box.bottom) - max(first.box.top, second.box.top)
        val minHeight = min(first.box.height(), second.box.height()).coerceAtLeast(1)
        return overlap.toFloat() / minHeight >= 0.35f ||
            abs(first.box.centerY() - second.box.centerY()) <= max(8, (minHeight * 0.35f).toInt())
    }

    // KMK -->
    /**
     * Two lines over each other that share most of the narrower one's width, whose boxes touch or overlap a little
     * and whose centres are apart ("SHEN BAIIS THE" above "REAL THREAT HERE", 10 px of overlap) are a stack of lines,
     * never fragments of one row: the overlap of a tall box with a short one must not count as one baseline.
     */
    private fun isPartlyOverlappedStack(first: TextBlock, second: TextBlock): Boolean {
        val minHeight = min(first.box.height(), second.box.height()).coerceAtLeast(1)
        val minWidth = min(first.box.width(), second.box.width()).coerceAtLeast(1)
        val shared = min(first.box.right, second.box.right) - max(first.box.left, second.box.left)
        if (shared < minWidth * 0.5f) return false
        val overlap = min(first.box.bottom, second.box.bottom) - max(first.box.top, second.box.top)
        if (overlap > minHeight * 0.8f) return false
        return abs(first.box.centerY() - second.box.centerY()) > minHeight * 0.25f
    }
    // KMK <--

    private fun belongsWithinSpeechGroup(group: List<TextBlock>, candidate: TextBlock): Boolean {
        if (group.isEmpty()) return false
        val heights = group.map { it.box.height().coerceAtLeast(1) }.sorted()
        val typicalHeight = heights[heights.size / 2]
        val candidateHeight = candidate.box.height().coerceAtLeast(1)
        val heightRatio = max(typicalHeight, candidateHeight).toFloat() / min(typicalHeight, candidateHeight)
        if (heightRatio > 2f) return false
        val groupTop = group.minOf { it.box.top }
        val groupBottom = group.maxOf { it.box.bottom }
        val verticalGap = when {
            candidate.box.top >= groupBottom -> candidate.box.top - groupBottom
            groupTop >= candidate.box.bottom -> groupTop - candidate.box.bottom
            else -> 0
        }
        return verticalGap <= 1.35f * min(typicalHeight, candidateHeight)
    }

    /** Preserve CJK line flow while keeping word boundaries when CJK and Latin lines mix. */
    fun normalizeForTranslation(text: String): String {
        val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (lines.size < 2) return lines.joinToString(" ")
        return buildString {
            lines.forEachIndexed { index, line ->
                if (index > 0) {
                    val previous = lines[index - 1].lastOrNull()
                    val next = line.firstOrNull()
                    val previousCjk = previous?.let(::isCjkCharacter) == true
                    val nextCjk = next?.let(::isCjkCharacter) == true
                    val closingPunctuation = next != null && next in ".,!?;:，。！？；：、)]}»」』】）"
                    val openingPunctuation = previous != null && previous in "([{«「『【（"
                    if (!(previousCjk && nextCjk) && !closingPunctuation && !openingPunctuation) append(' ')
                }
                append(line)
            }
        }
    }

    private fun isCjkCharacter(char: Char): Boolean =
        char.code in 0x2E80..0x9FFF || char.code in 0xF900..0xFAFF ||
            char.code in 0x3040..0x30FF || char.code in 0x31F0..0x31FF
    /** A speech block uses all recognised lines; a tiny weak line cannot veto the whole bubble. */
    internal fun aggregateConfidence(blocks: List<TextBlock>): Float? =
        aggregateTextConfidence(blocks.map { it.text to it.confidence })

    /** Confidence is weighted by alphanumeric content, not by the number of OCR boxes. */
    internal fun aggregateTextConfidence(lines: List<Pair<String, Float?>>): Float? {
        val known = lines.mapNotNull { (text, confidence) ->
            confidence?.takeIf { it.isFinite() && it in 0f..1f }?.let { score ->
                text.count(Char::isLetterOrDigit).coerceAtLeast(1).toLong() to score
            }
        }
        if (known.isEmpty()) return null
        val totalWeight = known.sumOf { it.first }
        if (totalWeight <= 0L) return null
        val weightedScore = known.sumOf { (weight, score) -> weight * score.toDouble() }
        return (weightedScore / totalWeight).toFloat().coerceIn(0f, 1f)
    }
}
