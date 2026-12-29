package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

// KMK -->
/**
 * Text detector input and post-processing ported from Ascent's recogniser (`b2k`, `h2k`, `d2k`, `e2k`).
 * A line is a quadrilateral: four corners as x,y pairs in the order top-left, top-right,
 * bottom-right, bottom-left. No Android types, so it can be unit tested.
 */
internal object AscentDetection {
    const val TEXT_PIXEL = 0.2f
    const val BOX_SCORE = 0.4
    private const val UNCLIP = 1.4
    private const val MAX_SIDE = 4000
    private const val MIN_SIDE = 64
    private const val MAX_COMPONENTS = 3000
    private const val SAME_ROW = 10

    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    class Input(val data: FloatArray, val width: Int, val height: Int, val sourceWidth: Int, val sourceHeight: Int)

    /** Width and height the page is resized to: both multiples of 32, at most [maxPixels] in all. */
    fun inputSize(width: Int, height: Int, maxPixels: Int): Pair<Int, Int> {
        var w = width
        var h = height
        if (min(w, h) < MIN_SIDE) {
            val up = MIN_SIDE.toDouble() / min(w, h)
            w = (w * up).toInt()
            h = (h * up).toInt()
        }
        if (max(w, h) > MAX_SIDE) {
            val down = MAX_SIDE.toDouble() / max(w, h)
            w = (w * down).toInt()
            h = (h * down).toInt()
        }
        if (w.toLong() * h > maxPixels) {
            val down = sqrt(maxPixels.toDouble() / (w.toLong() * h))
            w = (w * down).toInt()
            h = (h * down).toInt()
        }
        return max(round(w / 32.0).toInt() * 32, 32) to max(round(h / 32.0).toInt() * 32, 32)
    }

    /** The detector's tensor (planes blue, green, red) for an ARGB picture. */
    fun input(argb: IntArray, width: Int, height: Int, maxPixels: Int): Input {
        var pixels = argb
        var w = width
        var h = height
        if (w + h < MIN_SIDE) {
            w = max(32, width)
            h = max(32, height)
            pixels = IntArray(w * h)
            for (y in 0 until height) argb.copyInto(pixels, y * w, y * width, y * width + width)
        }
        val (outW, outH) = inputSize(w, h, maxPixels)
        val plane = outW * outH
        val out = FloatArray(3 * plane)
        val columns = Resize(outW, w)
        val rows = Resize(outH, h)
        for (y in 0 until outH) {
            val top = rows.low[y] * w
            val bottom = rows.high[y] * w
            val fy = rows.fraction[y]
            for (x in 0 until outW) {
                val left = columns.low[x]
                val right = columns.high[x]
                val fx = columns.fraction[x]
                val i = y * outW + x
                for (channel in 0 until 3) {
                    val shift = channel * 8
                    val a = (pixels[top + left] ushr shift and 0xFF) * (1f - fx) + (pixels[top + right] ushr shift and 0xFF) * fx
                    val b = (pixels[bottom + left] ushr shift and 0xFF) * (1f - fx) + (pixels[bottom + right] ushr shift and 0xFF) * fx
                    val value = (a * (1f - fy) + b * fy) * (1f / 255f)
                    out[channel * plane + i] = (value - MEAN[channel]) / STD[channel]
                }
            }
        }
        // Boxes are scaled back to the picture that was asked about, padding included.
        return Input(out, outW, outH, w, h)
    }

    /** Where each of [to] samples falls among [from] pixels (pixel centres aligned). */
    class Resize(to: Int, from: Int) {
        val low = IntArray(to)
        val high = IntArray(to)
        val fraction = FloatArray(to)

        init {
            val step = from.toDouble() / to
            for (i in 0 until to) {
                val at = ((i + 0.5) * step - 0.5).coerceIn(0.0, from - 1.0)
                val floor = floor(at).toInt()
                low[i] = floor
                high[i] = min(floor + 1, from - 1)
                fraction[i] = (at - floor).toFloat()
            }
        }
    }

    /**
     * The text lines of a probability [map] of [mapWidth] x [mapHeight], scaled to a picture of
     * [width] x [height], top to bottom and then left to right.
     */
    fun lines(
        map: FloatArray,
        mapWidth: Int,
        mapHeight: Int,
        width: Int,
        height: Int,
        textPixel: Float = TEXT_PIXEL,
        boxScore: Double = BOX_SCORE,
    ): List<IntArray> {
        require(mapWidth > 0 && mapHeight > 0 && map.size >= mapWidth * mapHeight) { "Invalid OCR probability map" }
        val found = ArrayList<IntArray>()
        for (outline in components(map, mapWidth, mapHeight, textPixel)) {
            val (rect, side) = minAreaRect(outline.first, outline.second) ?: continue
            if (side < 3.0) continue
            val quad = ordered(rect)
            if (scoreInside(map, mapWidth, mapHeight, quad) < boxScore) continue
            val grown = unclip(quad) ?: continue
            val corners = ordered(grown)
            found += IntArray(8) { i ->
                if (i % 2 == 0) {
                    round(corners[i] * width / mapWidth).toInt().coerceIn(0, width)
                } else {
                    round(corners[i] * height / mapHeight).toInt().coerceIn(0, height)
                }
            }
        }
        val sorted = found.sortedWith(compareBy<IntArray> { it[1] }.thenBy { it[0] }).toMutableList()
        // Lines that start within a few rows of each other are one row, read left to right.
        for (i in 0 until sorted.size - 1) {
            for (j in i downTo 0) {
                val next = sorted[j + 1]
                val previous = sorted[j]
                if (abs(next[1] - previous[1]) >= SAME_ROW || next[0] >= previous[0]) break
                sorted[j] = next
                sorted[j + 1] = previous
            }
        }
        return sorted
    }

    /** The end points of every row run of each 8-connected group of text pixels. */
    private fun components(map: FloatArray, w: Int, h: Int, textPixel: Float): List<Pair<IntArray, IntArray>> {
        var rows = IntArray(1024)
        var starts = IntArray(1024)
        var ends = IntArray(1024)
        var count = 0
        val firstOfRow = IntArray(h + 1)
        for (y in 0 until h) {
            firstOfRow[y] = count
            var x = 0
            while (x < w) {
                if (map[y * w + x] <= textPixel) {
                    x++
                    continue
                }
                var end = x + 1
                while (end < w && map[y * w + end] > textPixel) end++
                if (count == rows.size) {
                    rows = rows.copyOf(count * 2)
                    starts = starts.copyOf(count * 2)
                    ends = ends.copyOf(count * 2)
                }
                rows[count] = y
                starts[count] = x
                ends[count] = end - 1
                count++
                x = end
            }
        }
        firstOfRow[h] = count

        val parent = IntArray(count) { it }
        fun root(index: Int): Int {
            var i = index
            while (parent[i] != i) {
                parent[i] = parent[parent[i]]
                i = parent[i]
            }
            return i
        }
        for (y in 1 until h) {
            var above = firstOfRow[y - 1]
            var here = firstOfRow[y]
            while (above < firstOfRow[y] && here < firstOfRow[y + 1]) {
                if (ends[above] + 1 >= starts[here] && ends[here] + 1 >= starts[above]) {
                    val a = root(above)
                    val b = root(here)
                    if (a != b) parent[max(a, b)] = min(a, b)
                }
                if (ends[above] < ends[here]) above++ else here++
            }
        }

        val groups = LinkedHashMap<Int, MutableList<Int>>()
        for (i in 0 until count) groups.getOrPut(root(i)) { ArrayList() }.add(i)
        return groups.values.take(MAX_COMPONENTS).map { runs ->
            val xs = IntArray(runs.size * 2)
            val ys = IntArray(runs.size * 2)
            runs.forEachIndexed { n, run ->
                xs[n * 2] = starts[run]
                ys[n * 2] = rows[run]
                xs[n * 2 + 1] = ends[run]
                ys[n * 2 + 1] = rows[run]
            }
            xs to ys
        }
    }

    /** The smallest rectangle around the points and its shorter side, or null for a point or a line. */
    private fun minAreaRect(xs: IntArray, ys: IntArray): Pair<DoubleArray, Double>? {
        val points = LongArray(xs.size) { (xs[it].toLong() shl 32) or (ys[it].toLong() and 0xFFFFFFFFL) }
        points.sort()
        var n = 0
        for (i in points.indices) {
            if (i == 0 || points[i] != points[i - 1]) points[n++] = points[i]
        }
        if (n < 3) return null
        val px = LongArray(n) { points[it] shr 32 }
        val py = LongArray(n) { points[it].toInt().toLong() }

        val hull = IntArray(n * 2)
        var size = 0
        fun push(p: Int, floor: Int) {
            while (size - floor >= 2) {
                val a = hull[size - 2]
                val b = hull[size - 1]
                if ((px[p] - px[a]) * (py[b] - py[a]) - (py[p] - py[a]) * (px[b] - px[a]) > 0) break
                size--
            }
            hull[size++] = p
        }
        for (p in 0 until n) push(p, 0)
        size--
        val lower = size
        for (p in n - 1 downTo 0) push(p, lower)
        size--
        if (size < 3) return null

        var best: DoubleArray? = null
        var bestArea = Double.MAX_VALUE
        var bestSide = 0.0
        for (edge in 0 until size) {
            val a = hull[edge]
            val b = hull[(edge + 1) % size]
            val length = hypot((px[b] - px[a]).toDouble(), (py[b] - py[a]).toDouble())
            val dx = (px[b] - px[a]) / length
            val dy = (py[b] - py[a]) / length
            var minU = Double.MAX_VALUE
            var maxU = -Double.MAX_VALUE
            var minV = Double.MAX_VALUE
            var maxV = -Double.MAX_VALUE
            for (k in 0 until size) {
                val x = px[hull[k]].toDouble()
                val y = py[hull[k]].toDouble()
                val u = x * dx + y * dy
                val v = y * dx - x * dy
                minU = min(minU, u)
                maxU = max(maxU, u)
                minV = min(minV, v)
                maxV = max(maxV, v)
            }
            val area = (maxU - minU) * (maxV - minV)
            if (area < bestArea) {
                bestArea = area
                bestSide = min(maxU - minU, maxV - minV)
                val us = doubleArrayOf(minU, maxU, maxU, minU)
                val vs = doubleArrayOf(minV, minV, maxV, maxV)
                best = DoubleArray(8) { i ->
                    val u = us[i / 2]
                    val v = vs[i / 2]
                    if (i % 2 == 0) u * dx - v * dy else u * dy + v * dx
                }
            }
        }
        return best?.let { it to bestSide }
    }

    /** Puts four corners in the order top-left, top-right, bottom-right, bottom-left. */
    fun ordered(points: DoubleArray): DoubleArray {
        val byX = intArrayOf(0, 1, 2, 3).sortedBy { points[it * 2] }
        val leftTop = if (points[byX[1] * 2 + 1] > points[byX[0] * 2 + 1]) 0 else 1
        val rightTop = if (points[byX[3] * 2 + 1] > points[byX[2] * 2 + 1]) 2 else 3
        val order = intArrayOf(byX[leftTop], byX[rightTop], byX[5 - rightTop], byX[1 - leftTop])
        return DoubleArray(8) { points[order[it / 2] * 2 + it % 2] }
    }

    private fun scoreInside(map: FloatArray, w: Int, h: Int, quad: DoubleArray): Double {
        var minX = quad[0]
        var maxX = quad[0]
        var minY = quad[1]
        var maxY = quad[1]
        for (i in 1 until 4) {
            minX = min(minX, quad[i * 2])
            maxX = max(maxX, quad[i * 2])
            minY = min(minY, quad[i * 2 + 1])
            maxY = max(maxY, quad[i * 2 + 1])
        }
        val left = floor(minX).toInt().coerceIn(0, w - 1)
        val right = ceil(maxX).toInt().coerceIn(0, w - 1)
        val top = floor(minY).toInt().coerceIn(0, h - 1)
        val bottom = ceil(maxY).toInt().coerceIn(0, h - 1)
        val xs = DoubleArray(4) { floor(quad[it * 2] - left) }
        val ys = DoubleArray(4) { floor(quad[it * 2 + 1] - top) }
        var twice = 0.0
        for (i in 0 until 4) twice += xs[i] * ys[(i + 1) % 4] - xs[(i + 1) % 4] * ys[i]
        val sign = if (twice >= 0.0) 1.0 else -1.0
        val ex = DoubleArray(4) { xs[(it + 1) % 4] - xs[it] }
        val ey = DoubleArray(4) { ys[(it + 1) % 4] - ys[it] }
        val length = DoubleArray(4) { hypot(ex[it], ey[it]) }
        var sum = 0.0
        var count = 0
        for (y in 0..bottom - top) {
            for (x in 0..right - left) {
                var inside = true
                for (i in 0 until 4) {
                    if (length[i] != 0.0 && ((y - ys[i]) * ex[i] - (x - xs[i]) * ey[i]) * sign / length[i] < -0.5) {
                        inside = false
                        break
                    }
                }
                if (inside) {
                    sum += map[(top + y) * w + left + x]
                    count++
                }
            }
        }
        return if (count == 0) 0.0 else sum / count
    }

    /** The map only marks the core of a line: grows the rectangle by area * 1.4 / perimeter. */
    private fun unclip(q: DoubleArray): DoubleArray? {
        val ax = q[2] - q[0]
        val ay = q[3] - q[1]
        val bx = q[6] - q[0]
        val by = q[7] - q[1]
        val width = hypot(ax, ay)
        val height = hypot(bx, by)
        if (width <= 0.0 || height <= 0.0) return null
        val grow = width * height * UNCLIP / ((width + height) * 2.0)
        if (2.0 * grow + min(width, height) < 5.0) return null
        val wx = ax / width * grow
        val wy = ay / width * grow
        val hx = bx / height * grow
        val hy = by / height * grow
        return doubleArrayOf(
            q[0] - wx - hx,
            q[1] - wy - hy,
            q[2] + wx - hx,
            q[3] + wy - hy,
            q[4] + wx + hx,
            q[5] + wy + hy,
            q[6] - wx + hx,
            q[7] - wy + hy,
        )
    }
}
// KMK <--
