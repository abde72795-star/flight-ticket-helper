package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlin.math.max
import kotlin.math.min

/**
 * What Ascent erases for each text of a page (`csb.m17416l` and `csb.m17430z`): which rectangle is worked
 * on, which pixels may change, where lettering may be and, for balloons, the second pass over leftovers.
 */
internal object AscentErasePlan {

    class Block(
        val box: BalloonField.Box,
        /** The boxes of the recognised lines; empty means [box]. */
        val lines: List<BalloonField.Box>,
        /** Ground colour: the balloon's paper, or what surrounds the text. */
        val paper: Int,
        /** A vertical column, which OCR often cuts short of its ends. */
        val vertical: Boolean,
        /** Lettering on artwork: no balloon and no flat ground. */
        val onArt: Boolean,
        /** The bounds of the balloon around the text, when there is one. */
        val balloon: BalloonField.Box? = null,
        /** The balloon's inside as {y, x0, x1 inclusive} runs. */
        val runs: List<IntArray> = emptyList(),
        /** Optional exact OCR outlines (8 floats per entry, aligned with [lines] or [box]). */
        val polygons: List<List<Float>> = emptyList(),
    )

    private const val MAX_ART_PAD = 12
    private const val MAX_BALLOON_PAD = 24
    private const val MAX_OVERFLOW_PAD = 8
    private const val MAX_WORK_REACH = 28
    private const val MAX_CONTEXT_PAD = 48

    private fun contextPad(size: Int): Int = (size * 0.45f).toInt().coerceIn(12, MAX_CONTEXT_PAD)

    /** Erases every block and returns, for each, whether anything was rebuilt. */
    fun erase(canvas: AscentInpainter.Canvas, blocks: List<Block>): BooleanArray {
        val secondPasses = ArrayList<() -> Unit>()
        val erased = BooleanArray(blocks.size) { erase(canvas, blocks[it], secondPasses) }
        // After all first passes, so that one text is not taken for the leftovers of another.
        secondPasses.forEach { it() }
        return erased
    }

    /** The height of one line of the lettering: the middle one of the lines' short sides. */
    fun textSize(block: Block): Int {
        val sizes = block.lines.ifEmpty { listOf(block.box) }.map { min(it.width, it.height) }.sorted()
        return sizes[sizes.size / 2].coerceAtLeast(1)
    }

    private fun erase(canvas: AscentInpainter.Canvas, block: Block, secondPasses: MutableList<() -> Unit>): Boolean {
        val size = textSize(block)
        val artPad = (0.12f * size).toInt().coerceIn(2, MAX_ART_PAD)
        val pad = if (block.onArt) artPad else (0.3f * size).toInt().coerceIn(2, MAX_BALLOON_PAD)
        val overflowPad = (0.08f * size).toInt().coerceIn(2, MAX_OVERFLOW_PAD)
        val lines = block.lines.ifEmpty { listOf(block.box) }
        val padded = lines.map { grow(it, pad) }
        val artPadded = lines.map { grow(it, artPad) }
        val balloon = block.balloon.takeIf { block.runs.isNotEmpty() }
        val reach = if (block.onArt) 0.25f else 0.45f
        var work = grow(block.box, min(MAX_WORK_REACH, max(3, (size * reach).toInt())))
        padded.forEach { work = union(work, it) }

        if (balloon == null) {
            if (!block.onArt) {
                val flatQuads = lines.indices.map { index -> grownQuad(block, index, pad) }
                val flatWork = grow(work, contextPad(size))
                return AscentInpainter.erase(
                    canvas,
                    flatWork,
                    size,
                    geometry = { x, y ->
                        lines.indices.any { i ->
                            val quad = flatQuads[i]
                            if (quad != null) inQuad(x, y, quad) else padded[i].holds(x, y)
                        }
                    },
                    paper = block.paper,
                ) != 0
            }
            return eraseOnArt(canvas, block, lines, artPadded, artPad, size)
        }

        // Stay off the balloon's own outline.
        val region = union(balloon, block.box)
        val inset = max(2, (min(region.width, region.height) * 0.03f).toInt())
        val inside = Inside(region, block.runs)
        val overflowIndexes = lines.indices.filter { inside.pointsOutside(lines[it]) >= 3 }
        // Only redirect to artwork mode when EVERY line crosses outside the detected region
        // (e.g. a single large SFX straddling artwork and a dark panel). Never split a multi-word
        // speech balloon into per-word artwork calls — that skips interior words like "STAY OUT".
        if (overflowIndexes.size == lines.size) {
            return eraseOnArt(canvas, block, lines, artPadded, artPad, size)
        }
        work = intersect(work, grow(region, -inset)) ?: return false

        val stretched = if (block.vertical) {
            lines.map { line -> stretch(line, region, inside, size * 4) }
        } else {
            emptyList()
        }
        if (stretched.isNotEmpty()) {
            stretched.forEach { work = union(work, it) }
            work = intersect(work, grow(region, -inset)) ?: work
        }
        val lineQuads = lines.indices.map { index -> grownQuad(block, index, pad) }
        val hasOverflow = overflowIndexes.isNotEmpty()

        val rebuilt = AscentInpainter.erase(
            canvas,
            work,
            size,
            geometry = { x, y ->
                val inLine = lines.indices.any { i ->
                    val quad = lineQuads[i]
                    if (quad != null) inQuad(x, y, quad) else padded[i].holds(x, y)
                }
                (inLine && (!hasOverflow || inside.within(x, y))) ||
                    (inside.onRun(x, y) && stretched.any { it.holds(x, y) })
            },
            allowed = { x, y ->
                if (hasOverflow) {
                    inside.within(x, y)
                } else {
                    lines.indices.any { i ->
                        val quad = lineQuads[i]
                        if (quad != null) inQuad(x, y, quad) else lines[i].holds(x, y)
                    } || inside.within(x, y)
                }
            },
            quietGround = { x, y -> inside.onRun(x, y) && padded.none { it.holds(x, y) } },
            paper = block.paper,
            strokeLimit = 1f,
        )
        // Clean only the protruding outside part of overflowing lines with artwork safety limits,
        // so the balloon's paper colour is never painted onto adjacent artwork.
        var overflowRebuilt = 0
        val ctxPad = contextPad(size)
        for (index in overflowIndexes) {
            val line = grow(lines[index], overflowPad)
            val quad = grownQuad(block, index, overflowPad)
            overflowRebuilt += AscentInpainter.erase(
                canvas,
                grow(line, ctxPad),
                size,
                geometry = { x, y ->
                    !inside.within(x, y) && if (quad != null) inQuad(x, y, quad) else line.holds(x, y)
                },
                allowed = { x, y -> !inside.within(x, y) },
                strokeLimit = 0.55f,
            )
        }
        if (rebuilt == 0 && overflowRebuilt == 0) return false
        if (rebuilt == 0) return true

        val wide = lines.map { grow(it, size) }
        val outerBand = lines.map { grow(it, 3) }
        val innerBand = lines.map { grow(it, -3) }
        val area = work
        secondPasses.add {
            AscentInpainter.clearSpecks(
                canvas,
                area,
                size,
                block.paper,
                inside = { x, y -> inside.within(x, y) && wide.any { it.holds(x, y) } },
                onEdge = { x, y -> outerBand.indices.any { outerBand[it].holds(x, y) && !innerBand[it].holds(x, y) } },
            )
        }
        return true
    }

    /** The balloon as rows and columns. */
    private class Inside(private val region: BalloonField.Box, runs: List<IntArray>) {
        private val byRow = runs.groupBy { it[0] }
        private val rowStart = HashMap<Int, Int>()
        private val rowEnd = HashMap<Int, Int>()
        val columnTop = IntArray(max(0, region.width)) { Int.MAX_VALUE }
        val columnBottom = IntArray(max(0, region.width)) { Int.MIN_VALUE }

        init {
            for ((y, x0, x1) in runs) {
                rowStart[y] = min(rowStart[y] ?: Int.MAX_VALUE, x0)
                rowEnd[y] = max(rowEnd[y] ?: Int.MIN_VALUE, x1)
                for (x in max(x0, region.left)..min(x1, region.right - 1)) {
                    val column = x - region.left
                    columnTop[column] = min(columnTop[column], y)
                    columnBottom[column] = max(columnBottom[column], y)
                }
            }
        }

        fun onRun(x: Int, y: Int): Boolean = byRow[y]?.any { x >= it[1] && x <= it[2] } == true

        /** Between the first and last balloon pixel of both the row and the column, letters included. */
        fun within(x: Int, y: Int): Boolean {
            val column = x - region.left
            if (column < 0 || column >= columnTop.size) return false
            if (y < columnTop[column] || y > columnBottom[column]) return false
            val start = rowStart[y] ?: return false
            val end = rowEnd[y] ?: return false
            return x > start && x < end
        }

        /** How many of the eight corner and edge points of [line] are outside. */
        fun pointsOutside(line: BalloonField.Box): Int {
            var count = 0
            for (i in 0..2) {
                for (j in 0..2) {
                    if (i == 1 && j == 1) continue
                    val x = (line.width - 1) * i / 2 + line.left
                    val y = (line.height - 1) * j / 2 + line.top
                    if (!within(x, y)) count++
                }
            }
            return count
        }
    }

    private fun eraseOnArt(
        canvas: AscentInpainter.Canvas,
        block: Block,
        lines: List<BalloonField.Box>,
        artPadded: List<BalloonField.Box>,
        artPad: Int,
        size: Int,
    ): Boolean {
        var rebuilt = 0
        val refused = ArrayList<Int>()
        val ctxPad = contextPad(size)
        for (i in lines.indices) {
            val line = artPadded[i]
            val quad = grownQuad(block, i, artPad)
            val erased = AscentInpainter.erase(
                canvas,
                grow(line, ctxPad),
                size,
                geometry = { x, y -> if (quad != null) inQuad(x, y, quad) else line.holds(x, y) },
                strokeLimit = 0.55f,
            )
            if (erased > 0) rebuilt += erased else refused += i
        }
        // If sibling words of the same block erased cleanly on this artwork, a refused dense glyph
        // (e.g. bold white-on-dark CJK `的` around 56% ink) must not be left untouched under the
        // Arabic translation; retry it with a slightly wider ink cap.
        if (rebuilt > 0 && refused.isNotEmpty()) {
            for (i in refused) {
                val line = artPadded[i]
                val quad = grownQuad(block, i, artPad)
                rebuilt += AscentInpainter.erase(
                    canvas,
                    grow(line, ctxPad),
                    size,
                    geometry = { x, y -> if (quad != null) inQuad(x, y, quad) else line.holds(x, y) },
                    strokeLimit = 0.72f,
                )
            }
        } else if (rebuilt == 0 && lines.size == 1 && block.polygons.firstOrNull()?.size == 8) {
            // Single rotated SFX word (e.g. thick white+pink `SQUELCH`) can exceed 55% stroke share
            // inside its tight rotated quad; retry once with a slightly wider cap only when the
            // rotated quad itself is already available.
            val line = artPadded[0]
            val quad = grownQuad(block, 0, artPad)
            if (quad != null) {
                rebuilt += AscentInpainter.erase(
                    canvas,
                    grow(line, ctxPad),
                    size,
                    geometry = { x, y -> inQuad(x, y, quad) },
                    strokeLimit = 0.72f,
                )
            }
        }
        return rebuilt != 0
    }

    private fun grownQuad(block: Block, index: Int, pad: Int): List<Float>? {
        val corners = block.polygons.getOrNull(index)?.takeIf { it.size == 8 } ?: return null
        val angle = TextGeometry.angleOf(corners)
        if (angle == 0f) return null
        return TextGeometry.orientedBounds(corners, angle, pad.toFloat())
    }

    private fun inQuad(x: Int, y: Int, q: List<Float>): Boolean {
        val px = x + 0.5f
        val py = y + 0.5f
        var positive = false
        var negative = false
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            val cross = (q[j * 2] - q[i * 2]) * (py - q[i * 2 + 1]) -
                (q[j * 2 + 1] - q[i * 2 + 1]) * (px - q[i * 2])
            if (cross > 0f) positive = true
            if (cross < 0f) negative = true
            if (positive && negative) return false
        }
        return true
    }

    /** [line] extended up and down to the balloon's ends in its columns, by at most [limit]. */
    private fun stretch(line: BalloonField.Box, region: BalloonField.Box, inside: Inside, limit: Int): BalloonField.Box {
        var top = line.top
        var bottom = line.bottom
        for (x in max(line.left, region.left) until min(line.right, region.right)) {
            val column = x - region.left
            if (inside.columnTop[column] > inside.columnBottom[column]) continue
            top = min(top, inside.columnTop[column])
            bottom = max(bottom, inside.columnBottom[column] + 1)
        }
        return BalloonField.Box(line.left, max(top, line.top - limit), line.right, min(bottom, line.bottom + limit))
    }

    private fun BalloonField.Box.holds(x: Int, y: Int) = x >= left && x < right && y >= top && y < bottom

    private fun grow(box: BalloonField.Box, by: Int) =
        BalloonField.Box(box.left - by, box.top - by, box.right + by, box.bottom + by)

    private fun union(a: BalloonField.Box, b: BalloonField.Box) =
        BalloonField.Box(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom))

    private fun intersect(a: BalloonField.Box, b: BalloonField.Box): BalloonField.Box? {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (left >= right || top >= bottom) return null
        return BalloonField.Box(left, top, right, bottom)
    }
}
// KMK <--
