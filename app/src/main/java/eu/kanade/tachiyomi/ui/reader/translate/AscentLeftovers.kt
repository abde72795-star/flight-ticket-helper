package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import eu.kanade.tachiyomi.ui.reader.translate.AscentEdgeLook.Box
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Ascent's search for lettering left unread inside a balloon: strokes of the text's own size that no line
 * covers, and the parts of a line that reach past its box. What is found here is only a place to read;
 * the reading decides ([AscentReread]).
 */
internal object AscentLeftovers {

    class Text(
        val box: Box,
        val lines: List<Box>,
        val vertical: Boolean,
        val confidence: Float,
        /** Characters in the text read so far. */
        val length: Int,
        val lineHeight: Int,
    )

    /** Ink this far from the paper's luma is lettering. */
    private const val INK_CONTRAST = 50

    /**
     * The places to read again. [pixels] are those of [window] (the balloon's room), [runs] the balloon's
     * rows as {y, first x, last x}, [others] the lines of the texts around.
     */
    fun find(
        pixels: IntArray,
        window: Box,
        runs: List<IntArray>,
        paper: Int,
        text: Text,
        others: List<Box>,
        chineseOrJapanese: Boolean,
    ): List<Box> {
        if (runs.isEmpty() || window.isEmpty || text.lines.isEmpty()) return emptyList()
        val look = Look(pixels, window, runs, paper, text, others)
        val density = look.unreadDensity()
        val unread = density >= AscentReread.UNREAD_DENSITY
        if (!unread && (!chineseOrJapanese || !text.vertical || density < 0.05f)) return emptyList()
        val clusters = look.clusters()
        if (!unread && clusters.none { it.strong }) return emptyList()
        return clusters.map { it.box }
    }

    private class Blob(val box: Box, val count: Int)

    private class Result(val box: Box, val strong: Boolean, val count: Int)

    private class Cluster(var box: Box, val line: Int, var count: Int, val members: MutableList<Blob>)

    private class Look(
        private val pixels: IntArray,
        private val window: Box,
        runs: List<IntArray>,
        paper: Int,
        private val text: Text,
        private val others: List<Box>,
    ) {
        private val h = max(1, text.lineHeight)
        private val size = h.toFloat()
        private val vertical = text.vertical
        private val paperLuma = luma(paper)
        private val rowMin = IntArray(window.height) { Int.MAX_VALUE }
        private val rowMax = IntArray(window.height) { Int.MIN_VALUE }
        private val columnMin = IntArray(window.width) { Int.MAX_VALUE }
        private val columnMax = IntArray(window.width) { Int.MIN_VALUE }

        init {
            for ((y, x0, x1) in runs.map { Triple(it[0], it[1], it[2]) }) {
                val row = y - window.top
                if (row in 0 until window.height) {
                    rowMin[row] = min(rowMin[row], x0)
                    rowMax[row] = max(rowMax[row], x1)
                }
                for (x in max(x0, window.left)..min(x1, window.right - 1)) {
                    val column = x - window.left
                    columnMin[column] = min(columnMin[column], y)
                    columnMax[column] = max(columnMax[column], y)
                }
            }
        }

        private val Box.acrossStart get() = if (vertical) left else top
        private val Box.acrossEnd get() = if (vertical) right else bottom
        private val Box.alongStart get() = if (vertical) top else left
        private val Box.alongEnd get() = if (vertical) bottom else right
        private val Box.acrossSize get() = acrossEnd - acrossStart
        private val Box.alongSize get() = alongEnd - alongStart
        private val Box.acrossCentre get() = (acrossStart + acrossEnd) / 2f
        private val Box.thin get() = min(width, height) < size * 0.7f

        private fun across(box: Box, start: Int, end: Int) =
            if (vertical) box.copy(left = start, right = end) else box.copy(top = start, bottom = end)

        private fun acrossShared(a: Box, b: Box) =
            min(a.acrossEnd, b.acrossEnd) - max(a.acrossStart, b.acrossStart) >=
                min(a.acrossSize, b.acrossSize) * 0.5f

        private fun alongOverlap(a: Box, b: Box) = min(a.alongEnd, b.alongEnd) - max(a.alongStart, b.alongStart)

        /** The ink no line covers, in units of one character cell. */
        fun unreadDensity(): Float {
            val around = text.lines.map { line ->
                val by = (size * 0.3f).roundToInt()
                val grown = line.grown(by)
                if (line.height > line.width * 1.4f) grown.copy(right = line.right + (size * 0.75f).roundToInt()) else grown
            }
            val blobs = blobs(around, listOf(window))
            if (blobs.isNotEmpty()) {
                val width = blobs.maxOf { it.box.right } - blobs.minOf { it.box.left }
                val height = blobs.maxOf { it.box.bottom } - blobs.minOf { it.box.top }
                // Ink spread both ways over a large area is a drawing, not lettering.
                if (min(width, height) > size * 6f) return 0f
            }
            var total = blobs.sumOf { it.count }
            val extras = besideNarrowLines()
            if (extras.isNotEmpty()) {
                fun inExtra(blob: Blob): Boolean {
                    val x = (blob.box.left + blob.box.right) / 2
                    val y = (blob.box.top + blob.box.bottom) / 2
                    return extras.any { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
                }
                val beside = blobs(text.lines, extras).filter {
                    inExtra(it) && min(it.box.width, it.box.height) >= size * 0.45f && it.count >= size * size * 0.12f
                }.sumOf { it.count }
                total += max(0, beside - blobs.filter(::inExtra).sumOf { it.count })
            }
            return total / (size * size)
        }

        /** A column far narrower than a character has lost its other half: the place left of it. */
        private fun besideNarrowLines(): List<Box> = text.lines.mapNotNull { line ->
            val width = line.width
            if (width <= 0 || width >= size * 0.7f || line.height <= width * 1.4f) return@mapNotNull null
            val covered = text.lines.any { other ->
                val gap = line.left - other.right
                !other.thin &&
                    other.height > other.width * 1.4f &&
                    gap > -width &&
                    gap <= size * 0.5f &&
                    (min(line.bottom, other.bottom) - max(line.top, other.top)) * 2 >= line.height
            }
            if (covered) return@mapNotNull null
            Box(
                (line.left - size * 1.2f).roundToInt(),
                line.top - (size * 0.5f).roundToInt(),
                line.left,
                line.bottom + (size * 0.5f).roundToInt(),
            )
        }

        /** The 8-connected pieces of ink inside the balloon and [bounds], away from [mask]. */
        private fun blobs(mask: List<Box>, bounds: List<Box>): List<Blob> {
            val area = Box(
                bounds.minOf { it.left },
                bounds.minOf { it.top },
                bounds.maxOf { it.right },
                bounds.maxOf { it.bottom },
            ).within(window)
            if (area.isEmpty) return emptyList()
            val w = area.width
            val height = area.height
            val ink = BooleanArray(w * height)
            for (y in area.top until area.bottom) {
                val row = y - window.top
                for (x in area.left until area.right) {
                    val column = x - window.left
                    if (x <= rowMin[row] || x >= rowMax[row]) continue
                    if (y < columnMin[column] || y > columnMax[column]) continue
                    if (abs(luma(pixels[row * window.width + column]) - paperLuma) < INK_CONTRAST) continue
                    ink[(y - area.top) * w + (x - area.left)] = true
                }
            }
            for (box in mask) {
                val part = box.within(area)
                for (y in part.top until part.bottom) {
                    for (x in part.left until part.right) ink[(y - area.top) * w + (x - area.left)] = false
                }
            }
            val stack = IntArray(w * height)
            val out = ArrayList<Blob>()
            for (start in ink.indices) {
                if (!ink[start]) continue
                // A piece is cleared as it is counted.
                ink[start] = false
                stack[0] = start
                var depth = 1
                var count = 0
                var minX = w
                var minY = height
                var maxX = -1
                var maxY = -1
                while (depth > 0) {
                    val at = stack[--depth]
                    count++
                    val x = at % w
                    val y = at / w
                    minX = min(minX, x)
                    maxX = max(maxX, x)
                    minY = min(minY, y)
                    maxY = max(maxY, y)
                    for (ny in max(0, y - 1)..min(height - 1, y + 1)) {
                        for (nx in max(0, x - 1)..min(w - 1, x + 1)) {
                            val next = ny * w + nx
                            if (ink[next]) {
                                ink[next] = false
                                stack[depth++] = next
                            }
                        }
                    }
                }
                val long = max(maxX - minX + 1, maxY - minY + 1)
                val short = min(maxX - minX + 1, maxY - minY + 1)
                if (long >= size * 0.25f && count >= 6 && short <= size * 2.5f) {
                    out.add(Blob(Box(area.left + minX, area.top + minY, area.left + maxX + 1, area.top + maxY + 1), count))
                }
            }
            return out
        }

        /** The ink around the text gathered into lines or columns: three at most, the fullest first. */
        fun clusters(): List<Result> {
            val search = text.box.grown(max(16, 2 * h))
            val mask = (text.lines + others).map { if (it.thin) it else it.grown((size * 0.3f).roundToInt()) }
            val blobs = blobs(mask, listOf(search))
            if (blobs.isEmpty()) return emptyList()
            val full = text.lines.indices.filter {
                val line = text.lines[it]
                !line.thin && (text.lines.size == 1 || (line.height > line.width * 1.4f) == vertical)
            }
            val filtered = blobs.filter { it.box.alongSize <= size * 2.5f || it.box.acrossSize >= size * 0.3f }
            val candidates = filtered.filter {
                min(it.box.width, it.box.height) >= size * 0.45f && it.count >= size * size * 0.12f
            }

            val groups = ArrayList<ArrayList<Blob>>()
            val means = ArrayList<Float>()
            for (blob in candidates.sortedBy { it.box.acrossCentre }) {
                val home = means.indexOfFirst { abs(it - blob.box.acrossCentre) <= size * 0.6f }
                if (home < 0) {
                    groups.add(arrayListOf(blob))
                    means.add(blob.box.acrossCentre)
                } else {
                    groups[home].add(blob)
                    means[home] += (blob.box.acrossCentre - means[home]) / groups[home].size
                }
            }

            val clusters = ArrayList<Cluster>()
            for (group in groups) {
                var segment = ArrayList<Blob>()
                var end = Int.MIN_VALUE
                for (blob in group.sortedBy { it.box.alongStart }) {
                    if (segment.isNotEmpty() && blob.box.alongStart - end > size * 1.5f) {
                        place(segment, filtered, full, clusters)
                        segment = ArrayList()
                    }
                    segment.add(blob)
                    end = max(end, blob.box.alongEnd)
                }
                if (segment.isNotEmpty()) place(segment, filtered, full, clusters)
            }
            punctuation(filtered, full, clusters)
            return finish(merged(clusters), search.within(window))
        }

        /** One stretch of a group of pieces: joined to the line it continues, or a line of its own. */
        private fun place(segment: List<Blob>, filtered: List<Blob>, full: List<Int>, clusters: MutableList<Cluster>) {
            var box = union(segment.map { it.box })
            if (box.acrossSize > size * 1.6f) return
            val centre = box.acrossCentre
            var count = segment.sumOf { it.count }
            for (blob in filtered) {
                if (blob in segment || abs(blob.box.acrossCentre - centre) > size * 0.6f) continue
                if (blob.box.alongStart <= box.alongEnd + size * 1.5f &&
                    blob.box.alongEnd >= box.alongStart - size * 1.5f
                ) {
                    box = union(listOf(box, blob.box))
                    count += blob.count
                }
            }
            val line = full.firstOrNull {
                val other = text.lines[it]
                acrossShared(other, box) &&
                    max(other.alongStart - box.alongEnd, box.alongStart - other.alongEnd) <= size
            } ?: -1
            if (line < 0) {
                val half = max(box.acrossSize.toFloat(), size * 1.1f) / 2f
                val middle = box.acrossCentre
                box = across(box, (middle - half).roundToInt(), (middle + half).roundToInt())
                val same = clusters.firstOrNull {
                    it.line < 0 &&
                        abs(it.box.acrossCentre - box.acrossCentre) <= size * 0.6f &&
                        alongOverlap(it.box, box) > 0
                }
                if (same != null) {
                    same.box = union(listOf(same.box, box))
                    same.count += count
                    same.members.addAll(segment)
                    return
                }
            }
            clusters.add(Cluster(box, line, count, segment.toMutableList()))
        }

        /** Small marks just before or after a line that nothing else was joined to. */
        private fun punctuation(filtered: List<Blob>, full: List<Int>, clusters: MutableList<Cluster>) {
            for (index in full) {
                if (clusters.any { it.line == index }) continue
                val line = text.lines[index]
                for (before in listOf(true, false)) {
                    val marks = filtered.filter {
                        val gap = if (before) line.alongStart - it.box.alongEnd else it.box.alongStart - line.alongEnd
                        acrossShared(line, it.box) && gap >= -size * 0.2f && gap <= size * 0.5f
                    }
                    if (marks.isEmpty()) continue
                    val box = union(marks.map { it.box })
                    if (min(box.width, box.height) >= size * 0.25f && max(box.width, box.height) >= size * 0.3f) {
                        clusters.add(Cluster(box, index, marks.sumOf { it.count }, ArrayList()))
                    }
                }
            }
        }

        private fun merged(clusters: List<Cluster>): List<Cluster> {
            val out = ArrayList<Cluster>()
            for (cluster in clusters) {
                val same = if (cluster.line < 0) null else out.firstOrNull { it.line == cluster.line }
                if (same == null) {
                    out.add(cluster)
                } else {
                    same.box = union(listOf(same.box, cluster.box))
                    same.count += cluster.count
                    same.members.addAll(cluster.members)
                }
            }
            return out
        }

        private fun finish(clusters: List<Cluster>, limit: Box): List<Result> = clusters.mapNotNull { cluster ->
            var box = cluster.box
            if (cluster.line >= 0) {
                val line = text.lines[cluster.line]
                box = union(listOf(box, line))
                if (box.acrossSize > size * 1.6f) {
                    box = across(
                        box,
                        (line.acrossStart - size * 0.15f).roundToInt(),
                        (line.acrossEnd + size * 0.15f).roundToInt(),
                    )
                }
            } else if (cluster.members.isNotEmpty()) {
                // A thin line beside the new one (its reading marks) is not read with it.
                val own = union(cluster.members.map { it.box })
                var start = box.acrossStart
                var end = box.acrossEnd
                for (line in text.lines) {
                    if (!line.thin || alongOverlap(line, box) <= 0) continue
                    val middle = line.acrossCentre.toInt()
                    if (middle >= own.acrossEnd && middle < end) end = middle
                    if (middle <= own.acrossStart && middle > start) start = middle
                }
                box = across(box, start, end)
            }
            val along = (size * 0.12f).roundToInt()
            box = if (vertical) {
                box.copy(top = box.top - along, bottom = box.bottom + along)
            } else {
                box.copy(left = box.left - along, right = box.right + along)
            }
            box = box.within(limit)
            if (box.isEmpty) return@mapNotNull null
            val members = cluster.members
            val strong = cluster.line < 0 &&
                members.size >= 2 &&
                members.all { max(it.box.width, it.box.height) <= size * 1.3f } &&
                members.sumOf { it.count.toDouble() / (it.box.width * it.box.height) } >= members.size * 0.35
            Result(box, strong, cluster.count)
        }.sortedByDescending { it.count }.take(3)

        private fun union(boxes: List<Box>) = Box(
            boxes.minOf { it.left },
            boxes.minOf { it.top },
            boxes.maxOf { it.right },
            boxes.maxOf { it.bottom },
        )

        private fun luma(colour: Int) =
            ((colour shr 16 and 0xFF) * 299 + (colour shr 8 and 0xFF) * 587 + (colour and 0xFF) * 114) / 1000
    }
}
// KMK <--
