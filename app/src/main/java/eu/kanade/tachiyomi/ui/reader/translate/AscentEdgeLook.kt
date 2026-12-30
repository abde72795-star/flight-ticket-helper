package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Ascent's look past the edge: lettering that reaches the edge of its balloon or caption often goes on
 * beyond it, so the strip beside that edge is searched for one more line or column that the first
 * reading missed. What is found here is only a place to read; the reading decides ([accepts]).
 */
internal object AscentEdgeLook {

    /** A rectangle in page pixels, right and bottom excluded. */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val isEmpty get() = width <= 0 || height <= 0

        fun within(outer: Box) = Box(
            max(left, outer.left),
            max(top, outer.top),
            min(right, outer.right),
            min(bottom, outer.bottom),
        )

        fun grown(by: Int) = Box(left - by, top - by, right + by, bottom + by)
    }

    /** [read] is what to cut and read, [report] the box of the line if the reading is accepted. */
    data class Found(val read: Box, val report: Box)

    /** Below this luma the balloon is a dark one, and every side of it is looked past. */
    private const val DARK_PAPER = 96

    /**
     * The Chinese, Japanese or Korean code a page is read in: the chosen one, or on automatic the one its
     * lettering shows. Null for every other language, which this look does not serve.
     */
    fun language(chosen: String, texts: List<String>): String? {
        val code = chosen.substringBefore('-').lowercase()
        if (code == "zh" || code == "ja" || code == "ko") return code
        if (code != "auto") return null
        val all = texts.joinToString("")
        val han = all.count { ofScript(it, "zh") }
        val kana = all.count { it.code in 0x3040..0x30FF }
        val hangul = all.count { ofScript(it, "ko") }
        return when {
            hangul > 0 && hangul >= han + kana -> "ko"
            kana > 0 && kana * 4 >= han + kana -> "ja"
            han > 0 -> "zh"
            else -> null
        }
    }

    /** The median line height of a group; the width of its columns when it is set vertically. */
    fun lineHeight(lines: List<Box>, vertical: Boolean): Int {
        val sizes = lines.map { if (vertical) it.width else it.height }.sorted()
        return sizes.getOrElse(sizes.size / 2) { 0 }
    }

    /**
     * How far to look past each side (left, top, right, bottom) of [room]: one line's pitch, past the
     * sides the lettering reaches. Columns are only added left or right, lines only above or below.
     */
    fun reach(lines: List<Box>, room: Box, lineHeight: Int, vertical: Boolean, paper: Int): IntArray {
        val reach = IntArray(4)
        if (lineHeight <= 0) return reach
        val text = textLines(lines, lineHeight, vertical)
        if (text.isEmpty()) return reach
        val starts = text.map { if (vertical) it.left else it.top }.sorted()
        val gaps = starts.zipWithNext { a, b -> b - a }.filter { it > lineHeight * 0.7f }.sorted()
        val pitch = if (gaps.isEmpty()) lineHeight * 1.5f else gaps[gaps.size / 2].toFloat()
        val step = (lineHeight * 0.25f + pitch.coerceIn(lineHeight * 1.1f, lineHeight * 2.2f)).roundToInt()
        val dark = luma(paper) < DARK_PAPER
        for (side in sides(vertical)) {
            if (dark || text.any { onEdge(it, room, side, lineHeight) }) reach[side] = step
        }
        return reach
    }

    /**
     * The places past the edges of a group where lettering like its own stands, one per side at most.
     * [pixels] are those of [window], which holds [room] grown by [reach]; [others] are the lines of the
     * groups around, [paper] the colour the group is written on.
     */
    fun find(
        pixels: IntArray,
        window: Box,
        room: Box,
        lines: List<Box>,
        others: List<Box>,
        lineHeight: Int,
        vertical: Boolean,
        paper: Int,
    ): List<Found> {
        val reach = reach(lines, room, lineHeight, vertical, paper)
        val page = Window(pixels, window)
        return sides(vertical).filter { reach[it] > 0 }.mapNotNull { side ->
            Look(page, room, lines, others, lineHeight, vertical, paper, side, reach[side]).find()
        }
    }

    /**
     * Whether a reading of a found place is taken: the model is sure of it, most of its letters are of
     * [language]'s script, and it holds more than a single mark.
     */
    fun accepts(text: String, confidence: Float, language: String): Boolean {
        if (confidence < 0.8f) return false
        var letters = 0
        var inScript = 0
        for (c in text) {
            if (!Character.isLetter(c)) continue
            letters++
            if (ofScript(c, language)) inScript++
        }
        return inScript > 0 && inScript * 2 > letters && text.count { it.isLetterOrDigit() } >= 2
    }

    private fun ofScript(c: Char, language: String): Boolean {
        val han = c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF || c.code in 0xF900..0xFAFF
        return when (language) {
            "zh" -> han
            "ja" -> han || c.code in 0x3040..0x30FF
            "ko" -> c.code in 0xAC00..0xD7A3 || c.code in 0x1100..0x11FF || c.code in 0x3130..0x318F
            else -> false
        }
    }

    private fun sides(vertical: Boolean) = if (vertical) listOf(0, 2) else listOf(1, 3)

    private fun Box.edge(side: Int) = when (side) {
        0 -> left
        1 -> top
        2 -> right
        else -> bottom
    }

    private fun onEdge(line: Box, room: Box, side: Int, lineHeight: Int): Boolean {
        val gap = if (side < 2) line.edge(side) - room.edge(side) else room.edge(side) - line.edge(side)
        return gap <= lineHeight * 0.15f
    }

    /** Lines large enough to be text, and set the same way as their group. */
    private fun textLines(lines: List<Box>, lineHeight: Int, vertical: Boolean) = lines.filter {
        !it.isEmpty &&
            min(it.width, it.height) >= lineHeight * 0.7f &&
            (lines.size == 1 || (it.height > it.width * 1.4f) == vertical)
    }

    private fun luma(colour: Int) =
        ((colour shr 16 and 0xFF) * 299 + (colour shr 8 and 0xFF) * 587 + (colour and 0xFF) * 114) / 1000

    private class Window(val pixels: IntArray, val box: Box) {
        operator fun get(x: Int, y: Int) = pixels[(y - box.top) * box.width + (x - box.left)]
    }

    private class Blob(val box: Box, val count: Int)

    /** The search past one [side]; "across" runs towards that side, "along" the way the text is read. */
    private class Look(
        private val page: Window,
        private val room: Box,
        private val lines: List<Box>,
        private val others: List<Box>,
        private val lineHeight: Int,
        private val vertical: Boolean,
        private val paper: Int,
        private val side: Int,
        private val reach: Int,
    ) {
        private val low = side < 2
        private val height = lineHeight.toFloat()

        private val Box.acrossStart get() = if (vertical) left else top
        private val Box.acrossEnd get() = if (vertical) right else bottom
        private val Box.alongStart get() = if (vertical) top else left
        private val Box.alongEnd get() = if (vertical) bottom else right
        private val Box.acrossSize get() = acrossEnd - acrossStart
        private val Box.alongSize get() = alongEnd - alongStart

        private fun box(acrossStart: Int, alongStart: Int, acrossEnd: Int, alongEnd: Int) = if (vertical) {
            Box(acrossStart, alongStart, acrossEnd, alongEnd)
        } else {
            Box(alongStart, acrossStart, alongEnd, acrossEnd)
        }

        fun find(): Found? {
            val text = textLines(lines, lineHeight, vertical)
            val onEdge = text.filter { onEdge(it, room, side, lineHeight) }
            // A dark balloon is looked past even where no line reaches its edge.
            val pool = onEdge.ifEmpty { if (luma(paper) < DARK_PAPER) text else emptyList() }
            val line = pool.maxByOrNull { if (low) -it.edge(side) else it.edge(side) } ?: return null

            val around = line.grown(max(2, (height * 0.15f).roundToInt())).within(page.box)
            if (around.width < 2 || around.height < 2) return null
            val crop = IntArray(around.width * around.height)
            val inside = BooleanArray(crop.size)
            for (y in around.top until around.bottom) {
                for (x in around.left until around.right) {
                    val i = (y - around.top) * around.width + (x - around.left)
                    crop[i] = page[x, y]
                    inside[i] = x >= line.left && x < line.right && y >= line.top && y < line.bottom
                }
            }
            val tones = AscentInpainter.twoTone(crop, around.width, inside) ?: return null
            if (onEdge.isEmpty() && luma(tones.first) <= luma(tones.second)) return null
            val within = AscentInpainter.distance(tones.first, tones.second)
            fun isInk(x: Int, y: Int) = AscentInpainter.nearTone(tones, page[x, y], within)

            // The size of the line's own ink is the measure for what may be found.
            var acrossMin = Int.MAX_VALUE
            var acrossMax = Int.MIN_VALUE
            var alongMin = Int.MAX_VALUE
            var alongMax = Int.MIN_VALUE
            val own = line.within(page.box)
            for (y in own.top until own.bottom) {
                for (x in own.left until own.right) {
                    if (!isInk(x, y)) continue
                    val across = if (vertical) x else y
                    val along = if (vertical) y else x
                    acrossMin = min(acrossMin, across)
                    acrossMax = max(acrossMax, across)
                    alongMin = min(alongMin, along)
                    alongMax = max(alongMax, along)
                }
            }
            if (acrossMax < acrossMin) return null
            val ownSize = acrossMax - acrossMin + 1
            if (ownSize < height * 0.3f) return null

            /** How much of what is not ink in [area] has the group's paper colour. */
            fun paperShare(area: Box): Float {
                val part = area.within(page.box)
                var plain = 0
                var same = 0
                for (y in part.top until part.bottom) {
                    for (x in part.left until part.right) {
                        if (isInk(x, y)) continue
                        plain++
                        if (AscentInpainter.distance(page[x, y], paper) <= 45) same++
                    }
                }
                return if (plain == 0) 1f else same.toFloat() / plain
            }

            val from = line.edge(side)
            val strip = box(
                if (low) from - reach else from,
                (text.minOf { it.alongStart } - height).toInt(),
                if (low) from else from + reach,
                (text.maxOf { it.alongEnd } + height).roundToInt(),
            ).within(page.box)
            if (strip.isEmpty || strip.acrossSize < ownSize * 0.7f) return null

            val blobs = blobs(strip, ::isInk)
            val small = blobs.filterNot { isLarge(it.box) }
            if (small.isEmpty() || small.size > 150) return null
            // Nearest to the line first.
            val sorted = if (low) {
                small.sortedByDescending { it.box.acrossEnd }
            } else {
                small.sortedBy { it.box.acrossStart }
            }

            for (cluster in clusters(sorted)) {
                val union = union(cluster)
                val size = union.acrossSize
                val gap = if (low) from - union.acrossEnd else union.acrossStart - from
                // Small marks right against the line are its own punctuation, not a new line.
                if (size < ownSize * 0.4f && gap <= height * 0.15f) continue

                if (size < ownSize * 0.7f || size > ownSize * 1.3f) return null
                val far = if (low) strip.acrossStart else strip.acrossEnd
                // Ink running into the far side of the strip is a drawing that goes on.
                if (cluster.any { if (low) it.box.acrossStart <= far else it.box.acrossEnd >= far }) return null
                val length = union.alongSize
                if (length < height * 1.5f) return null
                val marks = cluster.count { max(it.box.width, it.box.height) >= height * 0.45f }
                if (marks < 2 && length < size * 1.8f) return null
                val density = cluster.sumOf { it.count }.toFloat() / (length.toFloat() * size)
                if (density < 0.06f || density > 0.6f) return null

                // It starts where the other lines start, or is centred as they are.
                val starts = text.map { it.alongStart } + alongMin
                val centres = text.map { (it.alongStart + it.alongEnd) / 2 } + (alongMin + alongMax) / 2
                val centre = (union.alongStart + union.alongEnd) / 2
                if (starts.none { abs(it - union.alongStart) <= height } &&
                    centres.none { abs(it - centre) <= height }
                ) {
                    return null
                }

                // Nothing large may stand between the line and what was found.
                val blocked = blobs.any {
                    isLarge(it.box) &&
                        min(it.box.alongEnd, union.alongEnd) > max(it.box.alongStart, union.alongStart) &&
                        if (low) it.box.acrossEnd > union.acrossStart else it.box.acrossStart < union.acrossEnd
                }
                if (blocked) return null

                val read = box(
                    (union.acrossStart - height * 0.15f).toInt(),
                    (union.alongStart - height * 0.6f).toInt(),
                    (union.acrossEnd + height * 0.15f).roundToInt(),
                    (union.alongEnd + height * 0.6f).roundToInt(),
                ).within(page.box)
                if (read.isEmpty || paperShare(union) < paperShare(line) - 0.3f) return null
                return Found(read, union.grown(max(1, (height * 0.15f).roundToInt())).within(page.box))
            }
            return null
        }

        /** Too long or too thick to be a character. */
        private fun isLarge(box: Box) = box.alongSize > height * 3f || min(box.width, box.height) > height * 2.5f

        /** The 8-connected pieces of ink in [strip], away from every line already read. */
        private fun blobs(strip: Box, isInk: (Int, Int) -> Boolean): List<Blob> {
            val w = strip.width
            val h = strip.height
            val taken = BooleanArray(w * h)
            for (line in lines + others) {
                val part = line.within(strip)
                for (y in part.top until part.bottom) {
                    for (x in part.left until part.right) taken[(y - strip.top) * w + (x - strip.left)] = true
                }
            }
            val ink = BooleanArray(w * h) { !taken[it] && isInk(strip.left + it % w, strip.top + it / w) }
            val seen = BooleanArray(w * h)
            val stack = IntArray(w * h)
            val out = ArrayList<Blob>()
            for (start in ink.indices) {
                if (!ink[start] || seen[start]) continue
                seen[start] = true
                stack[0] = start
                var top = 1
                var count = 0
                var minX = w
                var minY = h
                var maxX = -1
                var maxY = -1
                while (top > 0) {
                    val at = stack[--top]
                    count++
                    val x = at % w
                    val y = at / w
                    minX = min(minX, x)
                    maxX = max(maxX, x)
                    minY = min(minY, y)
                    maxY = max(maxY, y)
                    for (ny in max(0, y - 1)..min(h - 1, y + 1)) {
                        for (nx in max(0, x - 1)..min(w - 1, x + 1)) {
                            val next = ny * w + nx
                            if (ink[next] && !seen[next]) {
                                seen[next] = true
                                stack[top++] = next
                            }
                        }
                    }
                }
                if (max(maxX - minX + 1, maxY - minY + 1) >= height * 0.25f && count >= 6) {
                    val box = Box(strip.left + minX, strip.top + minY, strip.left + maxX + 1, strip.top + maxY + 1)
                    out.add(Blob(box, count))
                }
            }
            return out
        }

        /** Pieces that overlap across the text belong to one line or column. */
        private fun clusters(blobs: List<Blob>): List<List<Blob>> {
            fun overlap(a: Box, b: Box) =
                min(a.acrossEnd, b.acrossEnd) - max(a.acrossStart, b.acrossStart) > -height * 0.2f

            val out = ArrayList<ArrayList<Blob>>()
            for (blob in blobs) {
                val home = out.firstOrNull { cluster -> cluster.any { overlap(it.box, blob.box) } }
                if (home == null) out.add(arrayListOf(blob)) else home.add(blob)
            }
            var merged = true
            while (merged) {
                merged = false
                search@ for (i in out.indices) {
                    for (j in i + 1 until out.size) {
                        if (overlap(union(out[i]), union(out[j]))) {
                            out[i].addAll(out.removeAt(j))
                            merged = true
                            break@search
                        }
                    }
                }
            }
            return if (low) {
                out.sortedByDescending { union(it).acrossEnd }
            } else {
                out.sortedBy { union(it).acrossStart }
            }
        }

        private fun union(blobs: List<Blob>) = Box(
            blobs.minOf { it.box.left },
            blobs.minOf { it.box.top },
            blobs.maxOf { it.box.right },
            blobs.maxOf { it.box.bottom },
        )
    }
}
// KMK <--
