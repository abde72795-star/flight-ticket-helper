package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Ascent's inpainter (class `gbc`, with the two-tone ground test `hac` and the speck pass `trb`), ported
 * from its bytecode. Pure Kotlin on ARGB pixel arrays; all coordinates are page pixels.
 */
internal object AscentInpainter {

    /** The page being cleaned. */
    interface Canvas {
        val width: Int
        val height: Int
        fun pixel(x: Int, y: Int): Int
        fun read(box: BalloonField.Box): IntArray
        fun write(box: BalloonField.Box, pixels: IntArray)
    }

    fun interface Area {
        fun contains(x: Int, y: Int): Boolean
    }

    private const val MAX_PIXELS = 3_000_000
    private const val MAX_SPECK_PIXELS = 1_000_000

    /**
     * Removes the lettering found in [geometry] inside [work] and returns the number of pixels rebuilt.
     *
     * [allowed] limits what may be read or written (null: all of [work]). [quietGround] picks the pixels
     * sampled when the ring around [work] leaves too little (only balloons have it). [paper] is the known
     * ground colour, if any. [strokeLimit] refuses a "lettering" that covers more than that share of the
     * geometry, which means it could not be told from the ground.
     */
    fun erase(
        canvas: Canvas,
        work: BalloonField.Box,
        textSize: Int,
        geometry: Area,
        allowed: Area? = null,
        quietGround: Area? = null,
        paper: Int? = null,
        strokeLimit: Float = 1f,
    ): Int {
        val rect = clip(work, canvas) ?: return 0
        val w = rect.width
        val h = rect.height
        if (w < 2 || h < 2 || rect.area > MAX_PIXELS) return 0
        val n = w * h
        val pixels = canvas.read(rect)

        val open = BooleanArray(n)
        val text = BooleanArray(n)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                open[i] = allowed?.contains(rect.left + x, rect.top + y) ?: true
                text[i] = open[i] && geometry.contains(rect.left + x, rect.top + y)
            }
        }

        val ground = if (paper != null) {
            intArrayOf(paper)
        } else {
            groundColours(canvas, rect, pixels, text, allowed, quietGround)
        }
        if (ground.isEmpty()) return 0

        val threshold = if (paper != null) 45 else 72
        val chromaThreshold = if (paper != null) 0 else 48
        val candidates = ArrayList<Int>()
        for (i in 0 until n) {
            if (!text[i]) continue
            val d = nearest(pixels[i], ground)
            if (d > threshold || (chromaThreshold > 0 && d > chromaThreshold && chromaGap(pixels[i], ground) > 28)) {
                candidates.add(i)
            }
        }
        if (candidates.isEmpty()) return 0

        val step = max(1, candidates.size / 6000)
        val sample = ArrayList<Int>(candidates.size / step + 1)
        for (k in candidates.indices step step) sample.add(pixels[candidates[k]])
        val least = max(3, (sample.size * 0.04f).toInt())
        val lettering = cluster(110, sample).filter { it[1] >= least }.take(4).map { it[0] }.toIntArray()
        if (lettering.isEmpty()) return 0

        val strokes = BooleanArray(n)
        var found = 0
        for (i in candidates) {
            val near = nearest(pixels[i], lettering)
            if (near <= 120 && near < nearest(pixels[i], ground)) {
                strokes[i] = true
                found++
            }
        }
        if (found == 0) return 0
        if (strokeLimit < 1f && found > text.count { it } * strokeLimit) return 0

        addEnclosed(strokes, text, w, h)

        // Round (not square) growth wraps tightly around letter curves and soft/coloured outlines.
        val beside = dilateRound(strokes, text, w, h, (textSize * 0.08f).toInt().coerceIn(2, 6))
        for (i in 0 until n) {
            if (beside[i] && !strokes[i] && nearest(pixels[i], ground) > 30) strokes[i] = true
        }
        val hole = dilateRound(strokes, text, w, h, (textSize * 0.04f).toInt().coerceIn(1, 3))
        val near = dilateRound(hole, open, w, h, 3)

        val source = BooleanArray(n)
        var any = false
        for (i in 0 until n) {
            if (!open[i] || near[i]) continue
            val toText = nearest(pixels[i], lettering)
            if (toText > 120 || toText >= nearest(pixels[i], ground)) {
                source[i] = true
                any = true
            }
        }
        if (!any) {
            // Fall back to a tighter exclusion rim so very small crops can still reconstruct cleanly.
            val tightNear = dilateRound(hole, open, w, h, 1)
            for (i in 0 until n) {
                if (!open[i] || tightNear[i]) continue
                val toText = nearest(pixels[i], lettering)
                if (toText > 120 || toText >= nearest(pixels[i], ground)) {
                    source[i] = true
                    any = true
                }
            }
        }
        if (!any) return 0

        rebuild(pixels, source, hole, open, w, h)
        canvas.write(rect, pixels)
        return hole.count { it }
    }

    private fun clip(box: BalloonField.Box, canvas: Canvas): BalloonField.Box? {
        val left = max(0, box.left)
        val top = max(0, box.top)
        val right = min(canvas.width, box.right)
        val bottom = min(canvas.height, box.bottom)
        if (left >= right || top >= bottom) return null
        return BalloonField.Box(left, top, right, bottom)
    }

    /**
     * The colours around the lettering: a ring just outside the text mask (so wide push-pull context
     * never drags in an unrelated neighbouring panel or wall), falling back to a ring outside [rect]
     * or a grid inside it when the tight ring leaves too few samples.
     */
    private fun groundColours(
        canvas: Canvas,
        rect: BalloonField.Box,
        pixels: IntArray,
        text: BooleanArray,
        allowed: Area?,
        quietGround: Area?,
    ): IntArray {
        val samples = ArrayList<Int>(256)
        fun take(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= canvas.width || y >= canvas.height) return
            if (allowed != null && !allowed.contains(x, y)) return
            samples.add(canvas.pixel(x, y))
        }
        fun sampleRing(box: BalloonField.Box, distances: IntArray) {
            val stepX = max(1, box.width / 64)
            val stepY = max(1, box.height / 32)
            for (d in distances) {
                var x = box.left - d
                while (x <= box.right + d) {
                    take(x, box.top - d)
                    take(x, box.bottom - 1 + d)
                    x += stepX
                }
                var y = box.top - d
                while (y <= box.bottom + d) {
                    take(box.left - d, y)
                    take(box.right - 1 + d, y)
                    y += stepY
                }
            }
        }
        var minX = rect.width
        var minY = rect.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until rect.height) {
            val row = y * rect.width
            for (x in 0 until rect.width) {
                if (!text[row + x]) continue
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX >= minX && maxY >= minY) {
            val textBox = BalloonField.Box(
                rect.left + minX,
                rect.top + minY,
                rect.left + maxX + 1,
                rect.top + maxY + 1,
            )
            sampleRing(textBox, intArrayOf(2, 4, 6))
        }
        if (samples.size < 12) {
            samples.clear()
            sampleRing(rect, intArrayOf(1, 2, 3))
        }
        if (samples.size < 12) {
            samples.clear()
            val gridX = max(1, rect.width / 40)
            val gridY = max(1, rect.height / 40)
            for (pass in 0..1) {
                if (pass == 0 && quietGround == null) continue
                var y = rect.top
                while (y < rect.bottom) {
                    var x = rect.left
                    while (x < rect.right) {
                        if (pass == 1 || quietGround!!.contains(x, y)) take(x, y)
                        x += gridX
                    }
                    y += gridY
                }
                if (samples.size >= 12) break
                samples.clear()
            }
        }
        val ring = cluster(40, samples)
        if (ring.isEmpty()) return IntArray(0)

        val inside = ArrayList<Int>()
        val step = max(1, pixels.size / 6000)
        for (i in pixels.indices step step) if (text[i]) inside.add(pixels[i])

        if (quietGround == null) {
            val tones = twoTone(pixels, rect.width, text)
            val firstRingShare = tones?.let { t ->
                ring.sumOf { if (distance(it[0], t.first) <= 110) it[1] else 0 }.toFloat() / samples.size
            } ?: 1f
            val secondRingShare = tones?.let { t ->
                ring.sumOf { if (distance(it[0], t.second) <= 60) it[1] else 0 }.toFloat() / samples.size
            } ?: 0f
            // Trust the two-tone split only when its lettering tone is absent from the ring AND its
            // ground tone genuinely matches the surrounding ring (avoids bleached ground means when
            // white-filled or white-outlined SFX letters are present). Also skip adding tones.second
            // when a kept ring colour is already within cluster tolerance (40) of it, so a pastel
            // outline blended into Otsu's ground half cannot pull the ground threshold toward ink.
            if (tones != null && firstRingShare < 0.15f && secondRingShare >= 0.2f) {
                val kept = ring.filterNot { nearTone(tones, it[0], 110) && it[1] < samples.size * 0.15f }.map { it[0] }
                val extra = if (kept.any { distance(it, tones.second) <= 40 }) {
                    emptyList()
                } else {
                    listOf(tones.second or OPAQUE)
                }
                return (kept + extra).toIntArray()
            }
        }
        // A colour of the ring that is also common inside the text is lettering, unless it covers a
        // meaningful side of the ring (e.g. artwork bordering a dark panel behind an SFX).
        val common = cluster(110, inside).filter { it[1] >= inside.size * 0.1f }
        var picked = ring.filter { colour ->
            val share = ring.sumOf { if (distance(it[0], colour[0]) <= 110) it[1] else 0 }
            share.toFloat() / samples.size >= 0.15f ||
                common.isEmpty() ||
                common.none { distance(it[0], colour[0]) <= 110 }
        }
        if (picked.isEmpty()) picked = ring
        if (quietGround != null) {
            picked = picked.filter { it[1] >= samples.size * 0.04f }.ifEmpty { picked.take(1) }
        }
        return IntArray(picked.size) { picked[it][0] }
    }

    /** Colours grouped greedily within [tolerance] of a group's mean, largest group first: {colour, count}. */
    private fun cluster(tolerance: Int, colours: List<Int>): List<IntArray> {
        if (colours.isEmpty()) return emptyList()
        val groups = ArrayList<IntArray>()
        for (colour in colours) {
            val r = red(colour)
            val g = green(colour)
            val b = blue(colour)
            var best: IntArray? = null
            var bestDistance = Int.MAX_VALUE
            for (group in groups) {
                val d = abs(group[0] / group[3] - r) + abs(group[1] / group[3] - g) + abs(group[2] / group[3] - b)
                if (d < bestDistance) {
                    best = group
                    bestDistance = d
                }
            }
            if (best == null || bestDistance > tolerance) {
                groups.add(intArrayOf(r, g, b, 1))
            } else {
                best[0] += r
                best[1] += g
                best[2] += b
                best[3]++
            }
        }
        return groups.sortedByDescending { it[3] }
            .map { intArrayOf(rgb(it[0] / it[3], it[1] / it[3], it[2] / it[3]), it[3]) }
    }

    /** Text pixels walled in by strokes (the inside of outlined or decorative characters) are lettering too. */
    private fun addEnclosed(strokes: BooleanArray, text: BooleanArray, w: Int, h: Int) {
        val n = w * h
        val reached = BooleanArray(n)
        val queue = IntArray(n)
        var size = 0
        fun visit(i: Int) {
            if (reached[i] || strokes[i]) return
            reached[i] = true
            queue[size++] = i
        }
        for (x in 0 until w) {
            visit(x)
            visit((h - 1) * w + x)
        }
        for (y in 0 until h) {
            visit(y * w)
            visit(y * w + w - 1)
        }
        for (i in 0 until n) if (!text[i]) visit(i)
        var head = 0
        while (head < size) {
            val i = queue[head++]
            val x = i % w
            if (x > 0) visit(i - 1)
            if (x < w - 1) visit(i + 1)
            if (i >= w) visit(i - w)
            if (i < n - w) visit(i + w)
        }
        var inText = 0
        var enclosed = 0
        for (i in 0 until n) {
            if (!text[i]) continue
            inText++
            if (!reached[i] && !strokes[i]) enclosed++
        }
        if (enclosed == 0 || enclosed > inText * 0.6f) return
        for (i in 0 until n) if (text[i] && !reached[i]) strokes[i] = true
    }

    /** [mask] grown by a Euclidean disk of [radius], kept inside [limit] so corners never look boxy. */
    private fun dilateRound(mask: BooleanArray, limit: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        if (radius <= 0) return BooleanArray(mask.size) { mask[it] && limit[it] }
        val out = BooleanArray(mask.size)
        val r2 = radius * radius
        val offsets = ArrayList<IntArray>()
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                if (dx * dx + dy * dy <= r2) offsets.add(intArrayOf(dx, dy))
            }
        }
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (!mask[row + x]) continue
                for (offset in offsets) {
                    val nx = x + offset[0]
                    val ny = y + offset[1]
                    if (nx in 0 until w && ny in 0 until h) {
                        val idx = ny * w + nx
                        if (limit[idx]) out[idx] = true
                    }
                }
            }
        }
        return out
    }

    /** [mask] grown by a square of [radius], kept inside [limit]. */
    private fun dilate(mask: BooleanArray, limit: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        val rows = BooleanArray(mask.size)
        for (y in 0 until h) {
            var last = -radius - 1
            for (x in 0 until w) {
                if (mask[y * w + x]) last = x
                if (x - last <= radius) rows[y * w + x] = true
            }
            var next = w + radius + 1
            for (x in w - 1 downTo 0) {
                if (mask[y * w + x]) next = x
                if (next - x <= radius) rows[y * w + x] = true
            }
        }
        val out = BooleanArray(mask.size)
        for (x in 0 until w) {
            var last = -radius - 1
            for (y in 0 until h) {
                if (rows[y * w + x]) last = y
                if (y - last <= radius) out[y * w + x] = true
            }
            var next = h + radius + 1
            for (y in h - 1 downTo 0) {
                if (rows[y * w + x]) next = y
                if (next - y <= radius) out[y * w + x] = true
            }
        }
        for (i in out.indices) if (!limit[i]) out[i] = false
        return out
    }

    private class Level(val w: Int, val h: Int) {
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        val weight = FloatArray(w * h)
    }

    /** Push-pull over a pyramid from the [source] pixels, then four smoothing passes over the [hole]. */
    private fun rebuild(pixels: IntArray, source: BooleanArray, hole: BooleanArray, open: BooleanArray, w: Int, h: Int) {
        val levels = ArrayList<Level>()
        val base = Level(w, h)
        for (i in pixels.indices) {
            if (!source[i]) continue
            base.r[i] = red(pixels[i]).toFloat()
            base.g[i] = green(pixels[i]).toFloat()
            base.b[i] = blue(pixels[i]).toFloat()
            base.weight[i] = 1f
        }
        levels.add(base)
        while (levels.last().w > 1 || levels.last().h > 1) {
            val fine = levels.last()
            val coarse = Level((fine.w + 1) / 2, (fine.h + 1) / 2)
            for (y in 0 until fine.h) {
                for (x in 0 until fine.w) {
                    val i = y * fine.w + x
                    if (fine.weight[i] <= 0f) continue
                    val j = (y / 2) * coarse.w + x / 2
                    coarse.r[j] += fine.r[i]
                    coarse.g[j] += fine.g[i]
                    coarse.b[j] += fine.b[i]
                    coarse.weight[j] += fine.weight[i]
                }
            }
            for (j in coarse.weight.indices) {
                val weight = coarse.weight[j]
                if (weight <= 0f) continue
                val kept = min(1f, weight)
                val scale = kept / weight
                coarse.r[j] *= scale
                coarse.g[j] *= scale
                coarse.b[j] *= scale
                coarse.weight[j] = kept
            }
            levels.add(coarse)
        }
        val sum = FloatArray(4)
        for (level in levels.size - 2 downTo 0) {
            val fine = levels[level]
            val coarse = levels[level + 1]
            fun add(x: Int, y: Int, share: Float) {
                val j = y * coarse.w + x
                val weight = coarse.weight[j]
                if (weight <= 0f || share <= 0f) return
                sum[0] += coarse.r[j] / weight * share
                sum[1] += coarse.g[j] / weight * share
                sum[2] += coarse.b[j] / weight * share
                sum[3] += share
            }
            for (y in 0 until fine.h) {
                val cy = ((y + 0.5f) / 2f - 0.5f).coerceIn(0f, (coarse.h - 1).toFloat())
                val y0 = cy.toInt()
                val y1 = min(coarse.h - 1, y0 + 1)
                val fy = cy - y0
                for (x in 0 until fine.w) {
                    val i = y * fine.w + x
                    val have = fine.weight[i]
                    if (have >= 1f) continue
                    val cx = ((x + 0.5f) / 2f - 0.5f).coerceIn(0f, (coarse.w - 1).toFloat())
                    val x0 = cx.toInt()
                    val x1 = min(coarse.w - 1, x0 + 1)
                    val fx = cx - x0
                    sum.fill(0f)
                    add(x0, y0, (1f - fx) * (1f - fy))
                    add(x1, y0, fx * (1f - fy))
                    add(x0, y1, (1f - fx) * fy)
                    add(x1, y1, fx * fy)
                    if (sum[3] <= 0f) continue
                    fine.r[i] += sum[0] / sum[3] * (1f - have)
                    fine.g[i] += sum[1] / sum[3] * (1f - have)
                    fine.b[i] += sum[2] / sum[3] * (1f - have)
                    fine.weight[i] = 1f
                }
            }
        }
        repeat(8) { pass ->
            val forward = pass % 2 == 0
            val yRange = if (forward) 0 until h else h - 1 downTo 0
            val xRange = if (forward) 0 until w else w - 1 downTo 0
            for (y in yRange) {
                for (x in xRange) {
                    val i = y * w + x
                    if (!hole[i]) continue
                    var r = 0f
                    var g = 0f
                    var b = 0f
                    var count = 0
                    fun add(j: Int) {
                        if (!open[j]) return
                        r += base.r[j]
                        g += base.g[j]
                        b += base.b[j]
                        count++
                    }
                    if (x > 0) add(i - 1)
                    if (x < w - 1) add(i + 1)
                    if (y > 0) add(i - w)
                    if (y < h - 1) add(i + w)
                    if (count != 0) {
                        base.r[i] = r / count
                        base.g[i] = g / count
                        base.b[i] = b / count
                    }
                }
            }
        }
        for (i in pixels.indices) {
            if (!hole[i]) continue
            pixels[i] = (pixels[i] and OPAQUE) or
                (base.r[i].toInt().coerceIn(0, 255) shl 16) or
                (base.g[i].toInt().coerceIn(0, 255) shl 8) or
                base.b[i].toInt().coerceIn(0, 255)
        }
    }

    // ---- two-tone ground (hac) ------------------------------------------------------------------------------

    /**
     * The text area split into two clearly different tones, as on a ground printed in dots. Returns
     * (lettering, ground), or null when the two cannot be told apart.
     */
    fun twoTone(pixels: IntArray, w: Int, mask: BooleanArray): Pair<Int, Int>? {
        val histogram = IntArray(256)
        var total = 0
        for (i in pixels.indices) {
            if (!mask[i]) continue
            histogram[luma(pixels[i])]++
            total++
        }
        if (total < 24) return null
        var all = 0.0
        for (i in 0 until 256) all += i.toDouble() * histogram[i]
        var below = 0
        var belowSum = 0.0
        var best = -1.0
        var split = 0
        for (i in 0 until 255) {
            below += histogram[i]
            belowSum += histogram[i].toDouble() * i
            if (below == 0) continue
            val above = total - below
            if (above == 0) break
            val gap = belowSum / below - (all - belowSum) / above
            val score = below.toDouble() * above * gap * gap
            if (score > best) {
                best = score
                split = i
            }
        }
        val dark = LongArray(3)
        val light = LongArray(3)
        var darkCount = 0
        for (i in pixels.indices) {
            if (!mask[i]) continue
            val colour = pixels[i]
            val into = if (luma(colour) <= split) {
                darkCount++
                dark
            } else {
                light
            }
            into[0] += red(colour).toLong()
            into[1] += green(colour).toLong()
            into[2] += blue(colour).toLong()
        }
        val lightCount = total - darkCount
        if (darkCount == 0 || lightCount == 0) return null
        fun mean(channels: LongArray, count: Int) =
            (((channels[0] / count).toInt()) shl 16) or (((channels[1] / count).toInt()) shl 8) or
                (channels[2] / count).toInt()
        val darkMean = mean(dark, darkCount)
        val lightMean = mean(light, lightCount)
        if (distance(darkMean, lightMean) < 120) return null
        val isDark = BooleanArray(pixels.size) { luma(pixels[it]) <= split }
        val darkWhole = largestShare(isDark, w, true)
        val lightWhole = largestShare(isDark, w, false)
        val limit = total * 0.35f
        // The connected tone is the ground; when neither is, the rarer one is the lettering.
        return when {
            lightWhole >= 0.75f && darkWhole <= lightWhole - 0.15f -> darkMean to lightMean
            darkWhole >= 0.75f && lightWhole <= darkWhole - 0.15f -> lightMean to darkMean
            darkCount <= limit -> darkMean to lightMean
            lightCount <= limit -> lightMean to darkMean
            else -> null
        }
    }

    /** The share of the pixels equal to [value] that the largest connected piece of them holds. */
    private fun largestShare(mask: BooleanArray, w: Int, value: Boolean): Float {
        val n = mask.size
        val seen = BooleanArray(n)
        val queue = IntArray(n)
        var total = 0
        var largest = 0
        for (start in 0 until n) {
            if (mask[start] != value || seen[start]) continue
            seen[start] = true
            queue[0] = start
            var size = 1
            var head = 0
            fun visit(j: Int) {
                if (mask[j] == value && !seen[j]) {
                    seen[j] = true
                    queue[size++] = j
                }
            }
            while (head < size) {
                val i = queue[head++]
                val x = i % w
                if (x > 0) visit(i - 1)
                if (x < w - 1) visit(i + 1)
                if (i >= w) visit(i - w)
                if (i < n - w) visit(i + w)
            }
            total += size
            largest = max(largest, size)
        }
        return if (total == 0) 0f else largest.toFloat() / total
    }

    fun nearTone(tones: Pair<Int, Int>, colour: Int, within: Int): Boolean {
        val d = distance(colour, tones.first)
        return d <= within && d < distance(colour, tones.second)
    }

    // ---- specks left in the balloon (trb) -------------------------------------------------------------------

    /**
     * Fills the small dark remains (dots, stroke ends) a first pass left inside [work]. [inside] is where a
     * speck may lie; [onEdge] is the band around the text boxes, the only place a larger one may be.
     */
    fun clearSpecks(
        canvas: Canvas,
        work: BalloonField.Box,
        textSize: Int,
        paper: Int,
        inside: Area,
        onEdge: Area,
    ) {
        val rect = clip(work, canvas) ?: return
        val w = rect.width
        val h = rect.height
        if (w < 3 || h < 3 || rect.area > MAX_SPECK_PIXELS) return
        val n = w * h
        val pixels = canvas.read(rect)
        val square = textSize.toLong() * textSize
        val small = max(6, (0.02f * square).toInt())
        val large = max(small, (square * 0.08f).toInt())

        // 0: ground, 1: not yet visited, 2: visited.
        val marked = ByteArray(n)
        for (i in 0 until n) if (distance(pixels[i], paper) > 90) marked[i] = 1

        fun within(i: Int, area: Area) = area.contains(rect.left + i % w, rect.top + i / w)
        fun neighbours(i: Int, action: (Int) -> Unit) {
            val x = i % w
            val y = i / w
            for (dy in -1..1) {
                if (y + dy < 0 || y + dy >= h) continue
                for (dx in -1..1) {
                    if ((dx == 0 && dy == 0) || x + dx < 0 || x + dx >= w) continue
                    action((y + dy) * w + x + dx)
                }
            }
        }

        val specks = ArrayList<IntArray>()
        val queue = IntArray(n)
        for (start in 0 until n) {
            if (marked[start].toInt() != 1) continue
            marked[start] = 2
            queue[0] = start
            var size = 1
            var head = 0
            var touches = false
            while (head < size) {
                val i = queue[head++]
                val x = i % w
                val y = i / w
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) touches = true
                neighbours(i) { j ->
                    if (marked[j].toInt() == 1) {
                        marked[j] = 2
                        queue[size++] = j
                    }
                }
            }
            if (touches || size > large) continue
            if (size > small && !(0 until size).all { within(queue[it], onEdge) }) continue
            var strong = false
            var allInside = true
            for (k in 0 until size) {
                if (distance(pixels[queue[k]], paper) > 200) strong = true
                if (!within(queue[k], inside)) {
                    allInside = false
                    break
                }
            }
            if (strong && allInside) {
                specks.add(queue.copyOfRange(0, size))
                // Many such dots are a pattern of the artwork, not leftovers.
                if (specks.size > 12) return
            }
        }
        if (specks.isEmpty()) return

        val fills = ArrayList<IntArray>()
        for (speck in specks) {
            val own = speck.toHashSet()
            val ring = LinkedHashSet<Int>()
            for (i in speck) neighbours(i) { if (it !in own) ring.add(it) }
            if (ring.any { !within(it, inside) }) continue
            val outer = LinkedHashSet<Int>()
            for (i in ring) neighbours(i) { if (it !in own && it !in ring) outer.add(it) }
            val colour = mean(pixels, outer.filter { distance(pixels[it], paper) <= 90 })
                ?: mean(pixels, ring)
                ?: (paper or OPAQUE)
            for (i in speck) fills.add(intArrayOf(i, colour))
            for (i in ring) if (distance(pixels[i], colour) > 30) fills.add(intArrayOf(i, colour))
        }
        if (fills.isEmpty()) return
        for ((i, colour) in fills) pixels[i] = (pixels[i] and OPAQUE) or (colour and 0xFFFFFF)
        canvas.write(rect, pixels)
    }

    private fun mean(pixels: IntArray, indexes: Collection<Int>): Int? {
        if (indexes.isEmpty()) return null
        var r = 0L
        var g = 0L
        var b = 0L
        for (i in indexes) {
            r += red(pixels[i])
            g += green(pixels[i])
            b += blue(pixels[i])
        }
        val count = indexes.size
        return OPAQUE or ((r / count).toInt() shl 16) or ((g / count).toInt() shl 8) or (b / count).toInt()
    }

    private const val OPAQUE = 0xFF shl 24

    private fun red(colour: Int) = (colour shr 16) and 0xFF
    private fun green(colour: Int) = (colour shr 8) and 0xFF
    private fun blue(colour: Int) = colour and 0xFF
    private fun rgb(r: Int, g: Int, b: Int) = OPAQUE or (r shl 16) or (g shl 8) or b
    private fun luma(colour: Int) = (red(colour) * 299 + green(colour) * 587 + blue(colour) * 114) / 1000

    fun distance(a: Int, b: Int) = abs(red(a) - red(b)) + abs(green(a) - green(b)) + abs(blue(a) - blue(b))

    private fun chroma(colour: Int): Int {
        val r = red(colour)
        val g = green(colour)
        val b = blue(colour)
        return max(r, max(g, b)) - min(r, min(g, b))
    }

    /** Difference in colourfulness between [colour] and its closest ground colour (catches pastel SFX outlines). */
    private fun chromaGap(colour: Int, among: IntArray): Int {
        val c = chroma(colour)
        var best = Int.MAX_VALUE
        for (other in among) best = min(best, abs(c - chroma(other)))
        return best
    }

    private fun nearest(colour: Int, among: IntArray): Int {
        var best = Int.MAX_VALUE
        for (other in among) best = min(best, distance(colour, other))
        return best
    }
}
// KMK <--
