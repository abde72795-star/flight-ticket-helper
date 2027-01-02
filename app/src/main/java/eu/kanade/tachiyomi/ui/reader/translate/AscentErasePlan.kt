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
    )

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
        val pad = max(2, ((if (block.onArt) 0.12f else 0.3f) * size).toInt())
        val lines = block.lines.ifEmpty { listOf(block.box) }
        val padded = lines.map { grow(it, pad) }
        val balloon = block.balloon.takeIf { block.runs.isNotEmpty() }
        val reach = when {
            block.onArt -> 0.25f
            balloon != null -> 1.6f
            else -> 0.45f
        }
        var work = grow(block.box, max(3, (size * reach).toInt()))
        padded.forEach { work = union(work, it) }

        if (balloon == null) {
            if (!block.onArt) {
                return AscentInpainter.erase(
                    canvas,
                    work,
                    size,
                    geometry = { x, y -> padded.any { it.holds(x, y) } },
                    paper = block.paper,
                ) != 0
            }
            var rebuilt = 0
            for (line in padded) {
                rebuilt += AscentInpainter.erase(
                    canvas,
                    grow(line, 4),
                    size,
                    geometry = { x, y -> line.holds(x, y) },
                    strokeLimit = 0.55f,
                )
            }
            return rebuilt != 0
        }

        // Stay off the balloon's own outline.
        val region = union(balloon, block.box)
        val inset = max(2, (min(region.width, region.height) * 0.03f).toInt())
        work = intersect(work, grow(region, -inset)) ?: return false
        val inside = Inside(region, block.runs)
        val core = work

        val stretched = if (block.vertical) {
            lines.map { line -> stretch(line, region, inside, size * 4) }
        } else {
            emptyList()
        }
        if (stretched.isNotEmpty()) {
            stretched.forEach { work = union(work, it) }
            work = intersect(work, grow(region, -inset)) ?: work
        }
        // Lines that stick out of the balloon are cleaned outside it too.
        val overflowing = lines.indices.filter { inside.pointsOutside(lines[it]) >= 3 }.map { padded[it] }
        overflowing.forEach { work = union(work, it) }

        val rebuilt = AscentInpainter.erase(
            canvas,
            work,
            size,
            geometry = { x, y ->
                lines.any { it.holds(x, y) } ||
                    overflowing.any { it.holds(x, y) } ||
                    (inside.onRun(x, y) && (core.holds(x, y) || stretched.any { it.holds(x, y) }))
            },
            allowed = { x, y ->
                lines.any { it.holds(x, y) } || inside.within(x, y) || overflowing.any { it.holds(x, y) }
            },
            quietGround = { x, y -> inside.onRun(x, y) && padded.none { it.holds(x, y) } },
        )
        if (rebuilt == 0) return false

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
