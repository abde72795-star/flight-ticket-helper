package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure helpers of the PaddleOCR pipeline (no Android, no ONNX), so they can be unit tested. */
object PaddleOcrMath {

    const val DET_REPO = "PaddlePaddle/PP-OCRv6_tiny_det_onnx"
    const val DEFAULT_REC_REPO = "PaddlePaddle/PP-OCRv6_tiny_rec_onnx"
    const val V6_SMALL_DET_REPO = "PaddlePaddle/PP-OCRv6_small_det_onnx"
    const val V6_SMALL_REC_REPO = "PaddlePaddle/PP-OCRv6_small_rec_onnx"
    const val V5_DET_REPO = "PaddlePaddle/PP-OCRv5_mobile_det_onnx"
    const val V5_DEFAULT_REC_REPO = "PaddlePaddle/PP-OCRv5_mobile_rec_onnx"
    // FP32 mirror of Kellenok PP-OCRv6 Manga v0.3. ONNX Runtime CPU does not execute FP16 ops.
    const val MANGA_REPO = "neavo/PP-OCRv6-Manga"
    const val MANGA_REVISION = "851eb0e"

    /**
     * Distinguish Manga's detector and recogniser even though both live in one repository.
     * Other profiles use the repository identity because both model filenames are inference.onnx.
     */
    internal fun isDetectorSession(repository: String, detectorRepository: String, modelPath: String): Boolean =
        when {
            modelPath.startsWith("det/") -> true
            modelPath.startsWith("rec/") -> false
            else -> repository == detectorRepository
        }

    /** Language-to-recogniser routing is centralised and unit-tested; it never changes the user's engine choice. */
    fun recognitionRepo(language: String, mobileV5: Boolean = false): String =
        OcrLanguageProfiles.recognitionRepository(language, mobileV5)

    fun modelUrl(repo: String, file: String) = "https://huggingface.co/$repo/resolve/main/$file"

    fun mangaModelUrl(file: String) = "https://huggingface.co/$MANGA_REPO/resolve/$MANGA_REVISION/$file"

    /** Reads the `character_dict` list of a PaddleOCR `inference.yml`. */
    fun parseDictionary(yml: String): List<String> {
        val lines = yml.lines()
        val start = lines.indexOfFirst { it.trim() == "character_dict:" }
        if (start < 0) return emptyList()
        val chars = ArrayList<String>()
        for (i in start + 1 until lines.size) {
            val line = lines[i]
            val m = ITEM.matchEntire(line) ?: if (line.isBlank()) continue else break
            val item = m.groupValues[1]
            chars.add(unquote(item.drop(1)).ifEmpty { " " })
        }
        return chars
    }

    private val ITEM = Regex("""^\s*-(| .*)$""")

    private fun unquote(raw: String): String {
        if (raw.length >= 2 && raw.first() == '\'' && raw.last() == '\'') {
            return raw.substring(1, raw.length - 1).replace("''", "'")
        }
        if (raw.length >= 2 && raw.first() == '"' && raw.last() == '"') {
            return raw.substring(1, raw.length - 1).replace("\\\\", "\u0000").replace("\\\"", "\"").replace("\u0000", "\\")
        }
        return raw
    }

    /**
     * CTC greedy decoding. [scores] holds [steps] x [classes] values, class 0 is the blank,
     * class i (i >= 1) is `dictionary[i - 1]`, an extra last class is a space.
     * Returns the text and the mean confidence of the emitted characters.
     */
    fun ctcDecode(scores: Array<FloatArray>, dictionary: List<String>): Pair<String, Float> {
        val sb = StringBuilder()
        var last = -1
        var sum = 0f
        var count = 0
        for (step in scores) {
            var best = 0
            var bestValue = step[0]
            for (c in 1 until step.size) {
                if (step[c] > bestValue) {
                    bestValue = step[c]
                    best = c
                }
            }
            if (best != 0 && best != last) {
                val ch = when {
                    best - 1 < dictionary.size -> dictionary[best - 1]
                    best - 1 == dictionary.size -> " "
                    else -> ""
                }
                sb.append(ch)
                sum += bestValue
                count++
            }
            last = best
        }
        return sb.toString() to if (count == 0) 0f else sum / count
    }

    class Box(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        // KMK -->
        /** Slope of the detected text region, from its pixel moments (degrees, image space). */
        val angle: Float = 0f,
        /** Corners of the tilted line (see [AscentDetection]), when the detector reports them. */
        val quad: IntArray? = null,
        // KMK <--
    ) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /**
     * Detect a real vertical-text layout without relying only on the number of boxes.
     * A manga page can contain just one or two long vertical columns among many horizontal
     * bubbles, so their share of the detected text area matters as well.
     */
    fun shouldFallbackForVerticalText(boxes: List<Box>): Boolean {
        if (boxes.isEmpty()) return false
        val vertical = boxes.filter { it.height >= 24 && it.height > it.width * 1.5f }
        if (vertical.isEmpty()) return false
        val totalArea = boxes.sumOf { it.width.coerceAtLeast(1).toLong() * it.height.coerceAtLeast(1) }
        val verticalArea = vertical.sumOf { it.width.coerceAtLeast(1).toLong() * it.height.coerceAtLeast(1) }
        return vertical.size * 5 >= boxes.size || verticalArea * 100 >= totalArea * 12
    }

    // KMK -->
    /**
     * How many columns a box must grow to the left so a first letter cut by the detector is read whole.
     * [gray] is a strip [width] wide that ends at the box's left edge (its last column touches the box).
     * Ink is whatever differs strongly from the strip's median; the growth follows ink that continues
     * from the edge, allowing a one column gap, and stops at the first wider empty space.
     */
    fun leadingStrokeExtension(gray: IntArray, width: Int, height: Int): Int {
        if (width <= 0 || height <= 0 || gray.size < width * height) return 0
        val sorted = gray.copyOf(width * height).also { it.sort() }
        val median = sorted[sorted.size / 2]
        fun inked(x: Int): Boolean {
            for (y in 0 until height) if (kotlin.math.abs(gray[y * width + x] - median) > LEADING_INK_GAP) return true
            return false
        }
        if (!inked(width - 1) && !(width > 1 && inked(width - 2))) return 0
        var last = width
        var gap = 0
        for (x in width - 1 downTo 0) {
            if (inked(x)) {
                last = x
                gap = 0
            } else if (++gap > 1) {
                break
            }
        }
        return width - last
    }

    private const val LEADING_INK_GAP = 60
    // KMK <--

    // KMK -->
    /**
     * Confidence at which the small, fast recogniser's reading of a line is kept instead of reading the
     * line again with the full recogniser (0 fast, 1 medium, 2 accurate). Above 1.0 means never keep it.
     */
    fun quickKeepThreshold(level: Int): Float = when (level) {
        0 -> ReadingMode.ML_KIT.sure
        1 -> ReadingMode.PP_TINY.sure
        else -> ReadingMode.PP_FAST.sure
    }

    /**
     * A quick reading is trusted only when it is plain Latin text and punctuation, and no letter sits
     * directly against a digit (the usual O/0 and I/1 confusions), so doubtful readings are read again.
     */
    fun isCleanQuickText(text: String): Boolean {
        if (text.isBlank()) return false
        // Short numeric-only decodes can be letter confusions (TO -> 10, IS -> 15).
        // Force the larger recogniser to inspect the original crop; never rewrite digits to letters.
        if (text.length in 1..2 && text.all(Char::isDigit)) return false
        var previous = ' '
        for (c in text) {
            val plain = c.code < 0x250 || c.code in 0x2000 until 0x2058
            if (!plain) return false
            if ((c.isDigit() && previous.isLetter()) || (c.isLetter() && previous.isDigit())) return false
            previous = c
        }
        return true
    }

    fun keepQuickReading(text: String, confidence: Float, level: Int): Boolean =
        confidence >= quickKeepThreshold(level) && isCleanQuickText(text)
    // KMK <--

    // KMK -->
    /**
     * Probability above which a pixel counts as lettering, by reading level (0 fast, 1 medium, 2 accurate).
     * A lower value finds fainter or thinner lines (more complete, a little more noise, which the
     * confidence filters then remove). The fast level uses the medium value: at the usual 0.30 it
     * missed many words, even inside one bubble.
     */
    fun detectionThreshold(level: Int, manga: Boolean): Float = when {
        manga -> when (level) {
            0 -> 0.12f
            1 -> 0.12f
            else -> 0.10f
        }
        else -> when (level) {
            0 -> 0.22f
            1 -> 0.22f
            else -> 0.18f
        }
    }

    /**
     * Lowest mean probability a detected box must have, by reading level. A lower detector threshold finds
     * more lines and some noise, so the more careful levels also keep only boxes the detector is sure of;
     * the fastest level keeps everything. A confidence filter set by hand can only raise this.
     */
    fun detectionBoxScoreFloor(level: Int): Float = when (level) {
        0 -> 0f
        1 -> 0.22f
        else -> 0.30f
    }
    // KMK <--

    /**
     * DB post-processing: threshold the probability map [prob] (width [w] x height [h], row major),
     * take 4-connected components as text regions, drop weak or tiny ones and grow each box
     * (the map only covers the shrunk core of the text).
     */
    fun detectBoxes(
        prob: FloatArray,
        w: Int,
        h: Int,
        threshold: Float = 0.3f,
        minScore: Float = 0.5f,
        unclip: Float = 1.3f,
        minSize: Int = 2,
        minDensity: Float = 0.008f,
        maxAreaRatio: Float = 0.25f,
    ): List<Box> {
        require(w > 0 && h > 0 && prob.size == w * h) { "Invalid OCR probability map dimensions" }
        val pageArea = w.toLong() * h
        val minComponentPixels = max(4, (pageArea * 0.000001).toInt())
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val boxes = ArrayList<Box>()
        // KMK -->
        // Per-row extent of the current component, so lines of a dense paragraph that touch in the
        // probability map can be cut apart again at the rows where almost no text pixel is left.
        val rowHits = IntArray(h)
        val rowMinX = IntArray(h) { w }
        val rowMaxX = IntArray(h) { -1 }
        // KMK <--
        for (start in 0 until w * h) {
            if (seen[start] || prob[start] <= threshold) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var minX = w
            var minY = h
            var maxX = 0
            var maxY = 0
            var sum = 0f
            var n = 0
            // KMK -->
            var momentX = 0.0
            var momentY = 0.0
            var momentXX = 0.0
            var momentYY = 0.0
            var momentXY = 0.0
            // KMK <--
            while (sp > 0) {
                val p = stack[--sp]
                val x = p % w
                val y = p / w
                sum += prob[p]
                n++
                // KMK -->
                momentX += x
                momentY += y
                momentXX += x.toDouble() * x
                momentYY += y.toDouble() * y
                momentXY += x.toDouble() * y
                rowHits[y]++
                if (x < rowMinX[y]) rowMinX[y] = x
                if (x > rowMaxX[y]) rowMaxX[y] = x
                // KMK <--
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                // Eight-neighbour connectivity keeps thin diagonal strokes in one glyph component.
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny !in 0 until h) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx !in 0 until w) continue
                        val q = ny * w + nx
                        if (!seen[q] && prob[q] > threshold) {
                            seen[q] = true
                            stack[sp++] = q
                        }
                    }
                }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            val boundsArea = bw.toLong() * bh
            val density = n.toFloat() / boundsArea.coerceAtLeast(1L)
            val aspect = bw.toFloat() / bh.coerceAtLeast(1)
            // Reject isolated specks, huge illustration regions and sparse decorative contours
            // before unclip. The limits still admit long horizontal and vertical manga lines.
            // KMK -->
            val bands = splitRows(rowHits, rowMinX, rowMaxX, minY, maxY, minSize)
            for (row in minY..maxY) {
                rowHits[row] = 0
                rowMinX[row] = w
                rowMaxX[row] = -1
            }
            // KMK <--
            if (n < minComponentPixels || min(bw, bh) < minSize ||
                sum / n < minScore || density < minDensity ||
                boundsArea.toDouble() / pageArea > maxAreaRatio ||
                aspect !in 0.025f..40f
            ) {
                continue
            }
            // KMK -->
            val angle = TextGeometry.principalAngle(n.toLong(), momentX, momentY, momentXX, momentYY, momentXY)
            if (bands.size > 1) {
                // A dense paragraph merged into one region: every line gets its own box, so the
                // single-line recogniser reads each of them instead of failing on the whole block.
                for (band in bands) {
                    val lw = band[2] - band[0] + 1
                    val lh = band[3] - band[1] + 1
                    val ld = (lw * lh * unclip / (2f * (lw + lh))).roundToInt()
                    boxes.add(
                        Box(max(0, band[0] - ld), max(0, band[1] - ld), min(w, band[2] + 1 + ld), min(h, band[3] + 1 + ld), 0f),
                    )
                }
                continue
            }
            val d = (bw * bh * unclip / (2f * (bw + bh))).roundToInt()
            boxes.add(Box(max(0, minX - d), max(0, minY - d), min(w, maxX + 1 + d), min(h, maxY + 1 + d), angle))
            // KMK <--
        }
        return boxes
    }

    // KMK -->
    /**
     * Cuts one detected region into text lines at the rows where it nearly vanishes.
     * Returns left, top, right, bottom of each line, or a single entry when the region is one line.
     * Only horizontal paragraphs are split: every line must be clearly wider than it is tall, and
     * the lines must have similar heights, so a tall vertical column or a drawing is never cut.
     */
    internal fun splitRows(
        rowHits: IntArray,
        rowMinX: IntArray,
        rowMaxX: IntArray,
        top: Int,
        bottom: Int,
        minSize: Int = 2,
    ): List<IntArray> {
        val whole = listOf(intArrayOf((top..bottom).minOf { rowMinX[it] }, top, (top..bottom).maxOf { rowMaxX[it] }, bottom))
        val height = bottom - top + 1
        if (height < 2 * max(minSize, 3)) return whole
        val peak = (top..bottom).maxOf { rowHits[it] }
        if (peak <= 0) return whole
        val floor = max(1, (peak * SPLIT_VALLEY_SHARE).toInt())
        val runs = ArrayList<IntArray>()
        var start = -1
        for (row in top..bottom + 1) {
            val inside = row <= bottom && rowHits[row] > floor
            if (inside && start < 0) start = row
            if (!inside && start >= 0) {
                if (row - start >= max(minSize, 2)) runs += intArrayOf(start, row - 1)
                start = -1
            }
        }
        if (runs.size < 2) return whole
        val heights = runs.map { it[1] - it[0] + 1 }.sorted()
        val median = heights[heights.size / 2]
        if (heights.first() < median * 0.45f || heights.last() > median * 2.2f) return whole
        val lines = runs.map { (from, to) ->
            // The thin valley rows are left out; the unclip margin of each line covers them again.
            intArrayOf((from..to).minOf { rowMinX[it] }, from, (from..to).maxOf { rowMaxX[it] }, to)
        }
        if (lines.any { (it[2] - it[0] + 1) < (it[3] - it[1] + 1) * 1.5f }) return whole
        return lines
    }

    private const val SPLIT_VALLEY_SHARE = 0.10f
    // KMK <--

    /**
     * Groups recognised text lines into speech bubbles / captions: lines that overlap horizontally,
     * follow each other closely and have similar height are joined.
     */
    fun mergeLines(
        lines: List<TextBlock>,
        joinStacked: Boolean = false, // KMK
        sameSpeechRegion: (TextBlock, TextBlock) -> Boolean = { _, _ -> true },
    ): List<TextBlock> {
        // OCR engines may return one box per word or glyph. Reassemble adjacent fragments
        // on the same horizontal baseline before grouping stacked lines into a dialogue block.
        // KMK: tall CJK columns are read right to left by mergeVerticalColumns; joining them here
        // as a horizontal row would put them left to right.
        val (columns, rows) = lines.partition(::isTallCjkColumn)
        val horizontal = mergeHorizontalFragments(rows, sameSpeechRegion)
        val groups = ArrayList<MutableList<TextBlock>>()
        for (line in horizontal.sortedWith(compareBy({ it.box.top }, { it.box.left }))) {
            val target = groups.firstOrNull { group ->
                // KMK: lines set tightly under each other are one sentence even if no bubble outline was found.
                (
                    group.all { existing -> sameSpeechRegion(existing, line) } ||
                        (joinStacked && group.any { existing -> isStackedLine(existing, line) })
                    ) &&
                    // KMK: two ovals drawn into each other are one outline but two texts.
                    group.any { existing -> sharesColumn(existing, line) } &&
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
            TextBlock(
                box,
                text,
                confidence = aggregateConfidence(ordered),
                angle = angle,
                corners = outline,
                lines = ordered.flatMap { it.lineBoxes() },
            )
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
        sameSpeechRegion: (TextBlock, TextBlock) -> Boolean,
    ): List<TextBlock> {
        val rows = ArrayList<MutableList<TextBlock>>()
        for (line in lines.sortedWith(compareBy({ it.box.centerY() }, { it.box.left }))) {
            val target = rows.firstOrNull { row ->
                // KMK: a title's characters set wide apart on art find no shared balloon.
                row.all { existing -> sameSpeechRegion(existing, line) || isSpacedLettering(existing, line) } &&
                    row.any { existing ->
                        sameHorizontalRow(existing, line) && canJoinHorizontalFragments(existing, line) &&
                            !areSeparateLines(existing, line) // KMK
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
            TextBlock(
                bounds,
                text.toString(),
                confidence = aggregateConfidence(ordered),
                angle = angle,
                corners = outline,
                lines = ordered.flatMap { it.lineBoxes() },
            )
            // KMK <--
        }
    }

    // KMK -->
    /** Lines of one paragraph stand over one another; lines of two texts set side by side do not. */
    private fun sharesColumn(first: TextBlock, second: TextBlock): Boolean =
        sharesColumn(first.box.left, first.box.right, second.box.left, second.box.right)

    fun sharesColumn(firstLeft: Int, firstRight: Int, secondLeft: Int, secondRight: Int): Boolean {
        val overlap = min(firstRight, secondRight) - max(firstLeft, secondLeft)
        return overlap * 10 >= min(firstRight - firstLeft, secondRight - secondLeft) * 3
    }

    /**
     * Two whole lines, not two pieces of one: each has several words and they sit at different heights,
     * as the neighbouring lines of two joined balloons do.
     */
    private fun areSeparateLines(first: TextBlock, second: TextBlock): Boolean = areSeparateLines(
        first.text,
        first.box.centerY(),
        first.box.height(),
        second.text,
        second.box.centerY(),
        second.box.height(),
    )

    fun areSeparateLines(
        first: String,
        firstCenter: Int,
        firstHeight: Int,
        second: String,
        secondCenter: Int,
        secondHeight: Int,
    ): Boolean {
        fun words(text: String) = text.trim().split(' ').count { word -> word.any(Char::isLetter) }
        return words(first) >= 3 && words(second) >= 3 &&
            abs(firstCenter - secondCenter) * 2 > min(firstHeight, secondHeight)
    }

    private fun isSpacedLettering(first: TextBlock, second: TextBlock): Boolean =
        isSpacedPair(first.text, first.box.height(), second.text, second.box.height())

    /** Two single Chinese characters of much the same size, as the letters of one spaced title are. */
    fun isSpacedPair(first: String, firstHeight: Int, second: String, secondHeight: Int): Boolean {
        fun single(text: String) = text.filter { it.isLetter() }.let { it.length == 1 && it[0].code in 0x3400..0x9FFF }
        return single(first) && single(second) &&
            max(firstHeight, secondHeight) <= min(firstHeight, secondHeight) * 1.4f
    }
    // KMK <--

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
            )
        }.sortedByDescending { it.centerX }
    }

    /** Android adapter used by the live OCR pipeline. */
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

        // ML Kit may return several short line fragments for one physical vertical column.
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
            )
        }
        val merged = mergeVerticalColumnSegments(
            columns = columnBlocks.map { VerticalTextColumn(it.box.left, it.box.top, it.box.right, it.box.bottom, it.text, it.confidence) },
            sameSpeechRegion = { a, b ->
                sameSpeechRegion(
                    TextBlock(android.graphics.Rect(a.left, a.top, a.right, a.bottom), a.text),
                    TextBlock(android.graphics.Rect(b.left, b.top, b.right, b.bottom), b.text),
                )
            },
        ).map {
            TextBlock(
                android.graphics.Rect(it.left, it.top, it.right, it.bottom),
                it.text,
                verticalSource = true,
                confidence = it.confidence,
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
        val overlap = min(first.box.bottom, second.box.bottom) - max(first.box.top, second.box.top)
        val minHeight = min(first.box.height(), second.box.height()).coerceAtLeast(1)
        return overlap.toFloat() / minHeight >= 0.35f ||
            abs(first.box.centerY() - second.box.centerY()) <= max(8, (minHeight * 0.35f).toInt())
    }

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
