package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Whole-page speech-balloon finder.
 *
 * ASCENT profile: a faithful port of what Ascent v1.0.30 does (classes th3, qh3, rh3, sh3 of its classes4.dex):
 *  - one working copy of the page, at most about 3 megapixels;
 *  - for a text box, 25 x 13 samples are taken over the box and a margin around it;
 *  - the balloon's paper colour is the 4-bit-quantised colour that at least 42 % of the samples share;
 *  - a 4-connected flood fill from pixels of that colour (sum of |dR|+|dG|+|dB| <= 60 from the seed colour);
 *  - eight reasons to refuse the result (see [Reject]);
 *  - holes (glyphs) are filled, the largest empty rectangle is found, and every pixel of the balloon is
 *    owned by it, so that the next text box that lands on those pixels gets the same balloon without a fill.
 *
 * SHINOBU profile: the same pipeline plus what Ascent lacks:
 *  - colour comparison on a 3 x 3 smoothed copy, so JPEG noise and screentone do not break the fill;
 *  - a growth rule with a local step (a slow gradient is allowed) next to the fixed distance from the seed colour;
 *  - strong luminance edges are barriers;
 *  - "opening by reconstruction": the fill runs only through pixels that have clearance of [rho] pixels,
 *    so gaps in the outline and thin necks between touching balloons cannot be crossed; the lost rim is
 *    then restored by dilating at most [rho] pixels;
 *  - a median colour as the reference instead of one pixel, and a consensus test when no 4-bit bin wins;
 *  - a confidence score from the outline coverage, the convexity (solidity) and the size.
 *
 * Pure Kotlin on IntArray (ARGB): it has no Android dependency, so it can be unit-tested on the JVM.
 */
internal class BalloonField private constructor(
    private val src: IntArray,
    val width: Int,
    val height: Int,
    val scale: Int,
    strip: Boolean,
    val profile: Profile,
) {
    enum class Profile { ASCENT, SHINOBU }

    /** The reasons a fill is refused. The first eight are Ascent's own sh3 enum, in its order. */
    enum class Reject { TINY, NO_MAJORITY, NO_SEED, ESCAPED, MISSES_TEXT, TOO_SMALL, TOO_BIG, SPARSE }

    class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val area: Long get() = width.toLong() * height
        override fun toString() = "${width}x$height@$left,$top"
    }

    class Balloon internal constructor(
        val id: Int,
        /** The box of the filled area, full-size page pixels. */
        val bounds: Box,
        /** The largest rectangle that fits wholly inside, full-size page pixels. */
        val room: Box,
        /** The paper colour (opaque ARGB). */
        val ground: Int,
        /** 0..1. Ascent has no such number; SHINOBU combines outline coverage, convexity and size. */
        val confidence: Float,
        /** Share of the balloon's edge that has an outline just outside it (SHINOBU only, else 1). */
        val outline: Float,
        /** Filled area divided by the area of its convex hull (SHINOBU only, else 1). */
        val solidity: Float,
        internal val frame: Box,
        /** Exact interior at working resolution, over [frame]: the fill plus the glyph holes, minus dropped holes. */
        internal val exact: BooleanArray,
        /** Each row filled from its first to its last pixel, minus the carved-out holes (the room comes from it). */
        internal val hull: BooleanArray,
        /** The raw fill before any hole was handled. */
        internal val raw: BooleanArray,
        internal val scale: Int,
    ) {
        fun contains(x: Int, y: Int): Boolean {
            val fx = x / scale - frame.left
            val fy = y / scale - frame.top
            if (fx < 0 || fy < 0 || fx >= frame.width || fy >= frame.height) return false
            return exact[fy * frame.width + fx]
        }

        /** Number of working pixels in the exact interior. */
        val pixels: Int by lazy(LazyThreadSafetyMode.NONE) { exact.count { it } }

        /** Scan-line runs {y, x0, x1 inclusive} in full-size page pixels, as Ascent keeps them. */
        fun runs(): List<IntArray> {
            val out = ArrayList<IntArray>()
            val w = frame.width
            for (row in 0 until frame.height) {
                var x = 0
                while (x < w) {
                    if (exact[row * w + x]) {
                        var e = x
                        while (e < w && exact[row * w + e]) e++
                        for (k in 0 until scale) {
                            out.add(
                                intArrayOf(
                                    (frame.top + row) * scale + k,
                                    (frame.left + x) * scale,
                                    (frame.left + e) * scale - 1,
                                ),
                            )
                        }
                        x = e
                    } else {
                        x++
                    }
                }
            }
            return out
        }
    }

    // ---- state ----------------------------------------------------------------------------------------------
    private val n = width * height
    private val owner = ShortArray(n) { -1 }
    private val mark = BooleanArray(n)
    private val balloonList = ArrayList<Balloon>()
    private val cap: Int = run {
        val reach = (width * 2.5).toLong()
        val rows = if (strip) reach else min(height.toLong(), reach)
        (width.toLong() * rows * 0.22).toInt()
    }
    private val touched = IntArray(cap + 16)
    private val bins = IntArray(4096)

    /** How often each [Reject] reason refused a fill. */
    val rejects = IntArray(Reject.values().size)

    /** The reason the most recent [claim] was refused, null after a success. */
    var lastRefusal: Reject? = null
        private set

    private fun refuse(reason: Reject) {
        rejects[reason.ordinal]++
        lastRefusal = reason
    }

    /** Fill area / text area for each accepted balloon (Ascent logs the median and the maximum). */
    val areaRatios = ArrayList<Int>()

    val balloons: List<Balloon> get() = balloonList

    private val soft: IntArray by lazy { if (profile == Profile.SHINOBU) smooth(src, width, height) else src }
    private val edge: ShortArray by lazy { sobel(soft, width, height) }

    private var cacheState = ByteArray(0)
    private val cacheList = IntList()

    private class IntList(cap: Int = 1024) {
        var a = IntArray(cap)
        var size = 0
        fun add(v: Int) {
            if (size == a.size) a = a.copyOf(size * 2)
            a[size++] = v
        }
        fun clear() {
            size = 0
        }
    }

    // ---- public API --------------------------------------------------------------------------------------------

    /** The balloon already found at [box] (full-size pixels), without any new fill. Ascent's th3.a / th3.f. */
    fun lookup(box: Box): Balloon? {
        val r = Box(
            box.left / scale,
            box.top / scale,
            max(box.left / scale + 1, box.right / scale),
            max(box.top / scale + 1, box.bottom / scale),
        )
        if (r.width < 1 || r.height < 1) return null
        return lookupWork(r)
    }

    /**
     * A loose line (one whose own fill failed) belongs to a balloon when a third of it lies in the balloon's box
     * and the page colour around it is the balloon's paper colour (Ascent: overlap*3 >= area and m38277N0).
     */
    fun attach(box: Box): Balloon? {
        lookup(box)?.let { return it }
        val sample = surroundColour(box)
        for (b in balloonList) {
            val ox = max(0, min(box.right, b.bounds.right) - max(box.left, b.bounds.left))
            val oy = max(0, min(box.bottom, b.bounds.bottom) - max(box.top, b.bounds.top))
            if (ox.toLong() * oy * 3 >= box.area && distance(sample, b.ground) <= TOLERANCE) return b
        }
        return null
    }

    /** The median colour of a 3-pixel band just outside [box] (Ascent: wu4.a). */
    fun surroundColour(box: Box): Int {
        val l = box.left / scale
        val t = box.top / scale
        val r = max(l + 1, box.right / scale)
        val b = max(t + 1, box.bottom / scale)
        val rs = ArrayList<Int>()
        val gs = ArrayList<Int>()
        val bs = ArrayList<Int>()
        fun take(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= width || y >= height) return
            val c = src[y * width + x]
            rs.add((c shr 16) and 255)
            gs.add((c shr 8) and 255)
            bs.add(c and 255)
        }
        val sx = max(1, (r - l) / 24)
        val sy = max(1, (b - t) / 12)
        var x = l
        while (x < r) {
            for (k in 1..3) {
                take(x, t - k)
                take(x, b + k - 1)
            }
            x += sx
        }
        var y = t
        while (y < b) {
            for (k in 1..3) {
                take(l - k, y)
                take(r + k - 1, y)
            }
            y += sy
        }
        if (rs.isEmpty()) return -1
        rs.sort()
        gs.sort()
        bs.sort()
        val m = rs.size / 2
        return (0xFF shl 24) or (rs[m] shl 16) or (gs[m] shl 8) or bs[m]
    }

    /**
     * Fills the balloon around a text box. [textBox] is in full-size page pixels, [angleDeg] the tilt of the
     * text. Returns null when the text is not inside a closed balloon of one colour; see [rejects] for why.
     */
    fun claim(textBox: Box, angleDeg: Float = 0f): Balloon? {
        lastRefusal = null
        val r = Box(
            textBox.left / scale,
            textBox.top / scale,
            max(textBox.left / scale + 1, textBox.right / scale),
            max(textBox.top / scale + 1, textBox.bottom / scale),
        )
        if (r.width < 3 || r.height < 3 || r.left < 0 || r.top < 0 || r.right > width || r.bottom > height) {
            refuse(Reject.TINY)
            return null
        }
        lookupWork(r)?.let { return it }

        // 25 x 13 samples over the box and a margin: a third of the short side across the text,
        // a tenth of the long side (at most the short side) along it.
        val minDim = min(r.width, r.height)
        val across = max(2, minDim / 3)
        val along = max(2, min(max(r.width, r.height) / 10, minDim))
        val vertical = r.height > r.width
        val mx = if (vertical) across else along
        val my = if (vertical) along else across
        val x0 = r.left - mx
        val y0 = r.top - my
        val x1 = r.right + mx
        val y1 = r.bottom + my
        val samples = IntArray(13 * 25)
        var ns = 0
        for (iy in 0..12) {
            val y = ((y1 - y0) * iy) / 12 + y0
            for (ix in 0..24) {
                val x = ((x1 - x0) * ix) / 24 + x0
                if (x in 0 until width && y in 0 until height) samples[ns++] = y * width + x
            }
        }
        if (ns < 40) {
            refuse(Reject.TINY)
            return null
        }

        // The colour that most samples share (4 bits per channel).
        java.util.Arrays.fill(bins, 0)
        var best = 0
        var bestBin = 0
        for (i in 0 until ns) {
            val c = pix(samples[i])
            val bin = (((c shr 16) and 255) shr 4 shl 8) or (((c shr 8) and 255) shr 4 shl 4) or ((c and 255) shr 4)
            val v = ++bins[bin]
            if (v > best) {
                best = v
                bestBin = bin
            }
        }
        var ref = 0
        if (best >= ns * 0.42) {
            ref = if (profile == Profile.ASCENT) firstOfBin(samples, ns, bestBin) else medianOfBin(samples, ns, bestBin)
        } else if (profile == Profile.SHINOBU) {
            // A gradient or a halftone splits the 4-bit bins. Accept when most samples are near the median colour.
            val med = medianOf(samples, ns)
            var near = 0
            for (i in 0 until ns) if (distance(pix(samples[i]), med) <= TOLERANCE) near++
            if (near >= ns * 0.55) ref = med
        }
        if (ref == 0) {
            refuse(Reject.NO_MAJORITY)
            return null
        }

        val rho0 = if (profile == Profile.SHINOBU) (minDim / 8).coerceIn(1, 3) else 0
        val attempts = if (profile == Profile.SHINOBU) intArrayOf(rho0, 0) else intArrayOf(0)
        var lastReject = Reject.NO_SEED
        for (rho in attempts) {
            val outcome = attempt(r, samples, ns, ref, angleDeg, rho)
            if (outcome.balloon != null) return outcome.balloon
            lastReject = outcome.reject ?: lastReject
        }
        refuse(lastReject)
        return null
    }

    /**
     * The room a translation may use: a rectangle grown from [textBox] while eleven samples along each new edge
     * stay inside the balloon, by steps of a quarter of the line height, at most three line heights per side
     * (Ascent: woh.G2, here without tilt).
     */
    fun growRoom(balloon: Balloon, textBox: Box): Box {
        val f = balloon.frame
        val line = max(1, min(textBox.width, textBox.height) / scale)
        val step = max(2, min(line / 4, 8))
        val limit = line * 3
        var l = textBox.left / scale
        var t = textBox.top / scale
        var r = max(l + 1, textBox.right / scale)
        var b = max(t + 1, textBox.bottom / scale)
        fun inside(x: Int, y: Int): Boolean {
            val fx = x - f.left
            val fy = y - f.top
            return fx in 0 until f.width && fy in 0 until f.height && balloon.hull[fy * f.width + fx]
        }
        fun rowOk(y: Int, a: Int, c: Int): Boolean = (0..10).all { inside(a + (c - a) * it / 10, y) }
        fun colOk(x: Int, a: Int, c: Int): Boolean = (0..10).all { inside(x, a + (c - a) * it / 10) }
        var grown = 0
        while (grown < limit && colOk(l - step, t, b)) {
            l -= step
            grown += step
        }
        grown = 0
        while (grown < limit && colOk(r + step, t, b)) {
            r += step
            grown += step
        }
        grown = 0
        while (grown < limit && rowOk(t - step, l, r)) {
            t -= step
            grown += step
        }
        grown = 0
        while (grown < limit && rowOk(b + step, l, r)) {
            b += step
            grown += step
        }
        return Box(l * scale, t * scale, r * scale, b * scale)
    }

    /** One line per refusal reason, then the balloon count, like Ascent's diagnostic string. */
    fun summary(): String {
        val reasons = Reject.values().filter { rejects[it.ordinal] > 0 }
            .joinToString(" ") { it.name.lowercase() + "=" + rejects[it.ordinal] }
        return "${balloonList.size} balloon(s)" + if (reasons.isEmpty()) "" else "; refused: $reasons"
    }

    // ---- the fill ---------------------------------------------------------------------------------------------------

    private class Outcome(val balloon: Balloon?, val reject: Reject?)

    private fun pix(i: Int): Int = if (profile == Profile.ASCENT) src[i] else soft[i]

    private fun similarToRef(i: Int, ref: Int) = distance(pix(i), ref) <= TOLERANCE

    private fun attempt(r: Box, samples: IntArray, ns: Int, ref: Int, angleDeg: Float, rho: Int): Outcome {
        val shinobu = profile == Profile.SHINOBU
        if (shinobu && rho > 0 && cacheState.size != n) cacheState = ByteArray(n)

        fun likeCore(i: Int): Boolean =
            owner[i] < 0 && edge[i] <= EDGE_BARRIER && distance(soft[i], ref) <= DRIFT

        fun clear(i: Int): Boolean {
            val s = cacheState[i].toInt()
            if (s != 0) return s == 1
            val x = i % width
            val y = i / width
            var ok = true
            loop@ for (yy in max(0, y - rho)..min(height - 1, y + rho)) {
                for (xx in max(0, x - rho)..min(width - 1, x + rho)) {
                    if (!likeCore(yy * width + xx)) {
                        ok = false
                        break@loop
                    }
                }
            }
            cacheState[i] = if (ok) 1 else 2
            cacheList.add(i)
            return ok
        }

        /** Whether pixel [i], reached from [from], may join the fill. */
        fun admit(i: Int, from: Int): Boolean {
            if (mark[i] || owner[i] >= 0) return false
            if (!shinobu) return similarToRef(i, ref)
            if (!likeCore(i)) return false
            if (rho > 0 && !clear(i)) return false
            if (distance(soft[i], ref) <= TOLERANCE) return true
            return from >= 0 && distance(soft[i], soft[from]) <= STEP
        }

        var tn = 0
        // seeds: first inside the inscribed ellipse of the text box, then anywhere among the samples
        for (pass in 0..1) {
            for (k in 0 until ns) {
                val i = samples[k]
                if (pass == 0) {
                    val dx = ((i % width) + 0.5f - (r.left + r.right) / 2f) / (r.width / 2f)
                    val dy = ((i / width) + 0.5f - (r.top + r.bottom) / 2f) / (r.height / 2f)
                    if (dx * dx + dy * dy > 1f) continue
                }
                if (admit(i, -1) && tn < touched.size - 8) {
                    mark[i] = true
                    touched[tn++] = i
                }
            }
            if (tn > 0) break
        }
        if (tn == 0) {
            resetCache()
            return Outcome(null, Reject.NO_SEED)
        }

        val radians = Math.toRadians(angleDeg.toDouble())
        val cs = cos(radians).toFloat()
        val sn = sin(radians).toFloat()
        val tilted = angleDeg != 0f
        var minX = width
        var minY = height
        var maxX = 0
        var maxY = 0
        var minU = Float.MAX_VALUE
        var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        var head = 0
        var escaped = false
        var depthFrontierStart = 0

        fun grow(i: Int) {
            val x = i % width
            val y = i / width
            if (x > 0 && admit(i - 1, i)) {
                mark[i - 1] = true
                touched[tn++] = i - 1
            }
            if (x < width - 1 && admit(i + 1, i)) {
                mark[i + 1] = true
                touched[tn++] = i + 1
            }
            if (y > 0 && admit(i - width, i)) {
                mark[i - width] = true
                touched[tn++] = i - width
            }
            if (y < height - 1 && admit(i + width, i)) {
                mark[i + width] = true
                touched[tn++] = i + width
            }
        }

        while (head < tn) {
            val i = touched[head++]
            val x = i % width
            val y = i / width
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            if (tilted) {
                val u = y * sn + x * cs
                val v = y * cs - x * sn
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            grow(i)
            if (tn > cap) {
                escaped = true
                break
            }
        }

        // SHINOBU: restore the rim that the clearance test took away, at most rho pixels (8-connected).
        if (!escaped && shinobu && rho > 0) {
            val savedRho = rho
            depthFrontierStart = 0
            var frontierEnd = tn
            for (step in 1..savedRho) {
                val from = depthFrontierStart
                for (k in from until frontierEnd) {
                    val i = touched[k]
                    val x = i % width
                    val y = i / width
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val xx = x + dx
                            val yy = y + dy
                            if (xx < 0 || yy < 0 || xx >= width || yy >= height) continue
                            val j = yy * width + xx
                            if (mark[j] || owner[j] >= 0 || !likeCore(j)) continue
                            if (distance(soft[j], ref) > TOLERANCE && distance(soft[j], soft[i]) > STEP) continue
                            if (tn > cap) {
                                escaped = true
                                break
                            }
                            mark[j] = true
                            touched[tn++] = j
                            if (xx < minX) minX = xx
                            if (xx > maxX) maxX = xx
                            if (yy < minY) minY = yy
                            if (yy > maxY) maxY = yy
                            if (tilted) {
                                val u = yy * sn + xx * cs
                                val v = yy * cs - xx * sn
                                if (u < minU) minU = u
                                if (u > maxU) maxU = u
                                if (v < minV) minV = v
                                if (v > maxV) maxV = v
                            }
                        }
                    }
                }
                depthFrontierStart = frontierEnd
                frontierEnd = tn
                if (escaped) break
            }
        }
        resetCache()

        val frame = Box(minX, minY, maxX + 1, maxY + 1)
        val rotatedArea = if (tilted && tn > 0) ((maxU - minU) + 1.0) * ((maxV - minV) + 1.0) else 0.0
        val textArea = r.area
        val verdict: Reject? = if (escaped) {
            Reject.ESCAPED
        } else {
            val ox = max(0, min(frame.right, r.right) - max(frame.left, r.left)).toLong()
            val oy = max(0, min(frame.bottom, r.bottom) - max(frame.top, r.top)).toLong()
            if (textArea <= 0 || 100 * ox * oy / textArea < 75) {
                Reject.MISSES_TEXT
            } else {
                var frameArea = frame.area.toDouble()
                if (frameArea < 1.3 * textArea) {
                    Reject.TOO_SMALL
                } else if (frameArea > 60.0 * textArea) {
                    Reject.TOO_BIG
                } else {
                    if (rotatedArea > 0.0) frameArea = min(frameArea, rotatedArea)
                    if (tn >= frameArea * 0.42) null else Reject.SPARSE
                }
            }
        }
        if (verdict != null) {
            for (k in 0 until tn) mark[touched[k]] = false
            return Outcome(null, verdict)
        }
        if (textArea > 0) areaRatios.add((frame.area / textArea).toInt())
        return Outcome(build(frame, r, rho), null)
    }

    private fun resetCache() {
        for (k in 0 until cacheList.size) cacheState[cacheList.a[k]] = 0
        cacheList.clear()
    }

    /** Holes, ownership, colour, hull, room: everything after a fill has been accepted. */
    private fun build(frame: Box, text: Box, rho: Int): Balloon {
        val fw = frame.width
        val fh = frame.height
        val cells = fw * fh
        val fill = BooleanArray(cells)
        for (y in 0 until fh) {
            val row = (frame.top + y) * width + frame.left
            for (x in 0 until fw) fill[y * fw + x] = mark[row + x]
        }
        val raw = fill.copyOf()
        val textMin = min(text.width, text.height)

        // what the frame's edge reaches without crossing the fill is outside
        val seen = BooleanArray(cells)
        val stack = IntList(max(16, fw + fh))
        fun push(i: Int) {
            if (fill[i] || seen[i]) return
            seen[i] = true
            stack.add(i)
        }
        for (x in 0 until fw) {
            push(x)
            push((fh - 1) * fw + x)
        }
        for (y in 0 until fh) {
            push(y * fw)
            push(y * fw + fw - 1)
        }
        while (stack.size > 0) {
            val i = stack.a[--stack.size]
            val x = i % fw
            val y = i / fw
            if (x > 0) push(i - 1)
            if (x < fw - 1) push(i + 1)
            if (y > 0) push(i - fw)
            if (y < fh - 1) push(i + fw)
        }

        // the rest are holes: glyphs, other balloons, drawings
        var carved: BooleanArray? = null // not part of the balloon at all
        var dropped: BooleanArray? = null // filled and owned, but not part of the exact interior
        val comp = IntList(256)
        for (start in 0 until cells) {
            if (seen[start] || fill[start]) continue
            comp.clear()
            seen[start] = true
            comp.add(start)
            var k = 0
            var hx0 = fw
            var hx1 = 0
            var hy0 = fh
            var hy1 = 0
            var touchesOwned = false
            while (k < comp.size) {
                val i = comp.a[k++]
                val x = i % fw
                val y = i / fw
                if (x < hx0) hx0 = x
                if (x > hx1) hx1 = x
                if (y < hy0) hy0 = y
                if (y > hy1) hy1 = y
                if (owner[(frame.top + y) * width + frame.left + x] >= 0) touchesOwned = true
                if (x > 0 && !seen[i - 1] && !fill[i - 1]) {
                    seen[i - 1] = true
                    comp.add(i - 1)
                }
                if (x < fw - 1 && !seen[i + 1] && !fill[i + 1]) {
                    seen[i + 1] = true
                    comp.add(i + 1)
                }
                if (y > 0 && !seen[i - fw] && !fill[i - fw]) {
                    seen[i - fw] = true
                    comp.add(i - fw)
                }
                if (y < fh - 1 && !seen[i + fw] && !fill[i + fw]) {
                    seen[i + fw] = true
                    comp.add(i + fw)
                }
            }
            val w = hx1 - hx0 + 1
            val h = hy1 - hy0 + 1
            val size = comp.size
            val thin = min(w, h) <= 2f * textMin
            var toCarved = touchesOwned || w <= 0 || h <= 0
            if (!toCarved && !thin && size >= w.toLong() * h * 0.62f) toCarved = true
            if (toCarved) {
                if (carved == null) carved = BooleanArray(cells)
                for (q in 0 until comp.size) carved[comp.a[q]] = true
                continue
            }
            for (q in 0 until comp.size) fill[comp.a[q]] = true
            var drop = !thin
            if (thin) {
                val longest = max(w, h)
                drop = longest >= textMin * 0.4f && size <= longest.toFloat() * textMin * 0.12f
            }
            if (drop) {
                if (dropped == null) dropped = BooleanArray(cells)
                for (q in 0 until comp.size) dropped[comp.a[q]] = true
            }
        }

        // own the pixels, and take the paper colour from the original fill
        val id = balloonList.size
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var sc = 0L
        for (y in 0 until fh) {
            val row = (frame.top + y) * width + frame.left
            for (x in 0 until fw) {
                val wasFill = mark[row + x]
                mark[row + x] = false
                if (fill[y * fw + x]) {
                    owner[row + x] = id.toShort()
                    if (wasFill) {
                        val c = src[row + x]
                        sr += (c shr 16) and 255
                        sg += (c shr 8) and 255
                        sb += c and 255
                        sc++
                    }
                }
            }
        }
        val ground = if (sc == 0L) {
            -1
        } else {
            (0xFF shl 24) or ((sr / sc).toInt() shl 16) or ((sg / sc).toInt() shl 8) or (sb / sc).toInt()
        }

        // each row from its first to its last pixel, without the carved holes
        val hull = BooleanArray(cells)
        for (y in 0 until fh) {
            var first = -1
            var last = -1
            for (x in 0 until fw) {
                if (fill[y * fw + x]) {
                    if (first < 0) first = x
                    last = x
                }
            }
            if (first >= 0) for (x in first..last) hull[y * fw + x] = true
        }
        if (carved != null) for (i in 0 until cells) if (carved[i]) hull[i] = false
        val rect = largestRectangle(hull, fw, fh)
        val room = if (rect == null) {
            Box(frame.left * scale, frame.top * scale, frame.right * scale, frame.bottom * scale)
        } else {
            Box(
                (rect[0] + frame.left) * scale,
                (rect[1] + frame.top) * scale,
                (rect[2] + frame.left + 1) * scale,
                (rect[3] + frame.top + 1) * scale,
            )
        }
        if (dropped != null) for (i in 0 until cells) if (dropped[i]) fill[i] = false

        var outline = 1f
        var solidity = 1f
        var confidence = 1f
        if (profile == Profile.SHINOBU) {
            outline = outlineCoverage(frame, fill, ground)
            solidity = solidityOf(fill, fw, fh)
            val cover = 1f
            val ratio = if (text.area > 0) frame.area.toFloat() / text.area else 1f
            val sizeTerm = when {
                ratio < 1.6f -> 0.4f
                ratio <= 30f -> 1f
                else -> (1f - (ratio - 30f) / 30f).coerceIn(0.2f, 1f)
            }
            confidence = (
                0.45f * ((outline - 0.30f) / 0.60f).coerceIn(0f, 1f) +
                    0.30f * ((solidity - 0.50f) / 0.40f).coerceIn(0f, 1f) +
                    0.15f * sizeTerm + 0.10f * cover
                ).coerceIn(0f, 1f)
        }
        val balloon = Balloon(
            id,
            Box(frame.left * scale, frame.top * scale, frame.right * scale, frame.bottom * scale),
            room, ground, confidence, outline, solidity, frame, fill, hull, raw, scale,
        )
        balloonList.add(balloon)
        return balloon
    }

    /** Share of the balloon's edge pixels that have a strong edge or a clearly darker pixel within 4 px outside. */
    private fun outlineCoverage(frame: Box, fill: BooleanArray, ground: Int): Float {
        val fw = frame.width
        val fh = frame.height
        val paper = luma(ground)
        fun inFill(x: Int, y: Int) = x in 0 until fw && y in 0 until fh && fill[y * fw + x]
        var total = 0
        var covered = 0
        val reach = 4
        for (y in 0 until fh) {
            for (x in 0 until fw) {
                if (!fill[y * fw + x]) continue
                for (d in 0..3) {
                    val dx = if (d == 0) {
                        -1
                    } else if (d == 1) {
                        1
                    } else {
                        0
                    }
                    val dy = if (d == 2) {
                        -1
                    } else if (d == 3) {
                        1
                    } else {
                        0
                    }
                    if (inFill(x + dx, y + dy)) continue
                    var onImage = true
                    var hit = false
                    for (k in 1..reach) {
                        val px = frame.left + x + dx * k
                        val py = frame.top + y + dy * k
                        if (px < 0 || py < 0 || px >= width || py >= height) {
                            onImage = false
                            break
                        }
                        val i = py * width + px
                        if (edge[i] >= EDGE_BARRIER / 2 || luma(soft[i]) <= paper - 60) {
                            hit = true
                            break
                        }
                    }
                    if (!onImage) continue
                    total++
                    if (hit) covered++
                }
            }
        }
        return if (total == 0) 1f else covered.toFloat() / total
    }

    private fun lookupWork(r: Box): Balloon? {
        val votes = HashMap<Int, Int>(4)
        var inBounds = 0
        for (iy in 0 until 5) {
            val y = ((iy * 2 + 1) * r.height) / 10 + r.top
            for (ix in 0 until 7) {
                val x = ((ix * 2 + 1) * r.width) / 14 + r.left
                if (x in 0 until width && y in 0 until height) {
                    inBounds++
                    val o = owner[y * width + x].toInt()
                    if (o >= 0) votes[o] = (votes[o] ?: 0) + 1
                }
            }
        }
        if (inBounds == 0) return null
        val top = votes.entries.maxByOrNull { it.value } ?: return null
        return if (top.value * 2 >= inBounds) balloonList[top.key] else null
    }

    private fun firstOfBin(samples: IntArray, ns: Int, bin: Int): Int {
        for (i in 0 until ns) if (binOf(pix(samples[i])) == bin) return pix(samples[i])
        return pix(samples[0])
    }

    private fun medianOfBin(samples: IntArray, ns: Int, bin: Int): Int {
        val rs = ArrayList<Int>()
        val gs = ArrayList<Int>()
        val bs = ArrayList<Int>()
        for (i in 0 until ns) {
            val c = pix(samples[i])
            if (binOf(c) == bin) {
                rs.add((c shr 16) and 255)
                gs.add((c shr 8) and 255)
                bs.add(c and 255)
            }
        }
        rs.sort()
        gs.sort()
        bs.sort()
        val m = rs.size / 2
        return (0xFF shl 24) or (rs[m] shl 16) or (gs[m] shl 8) or bs[m]
    }

    private fun medianOf(samples: IntArray, ns: Int): Int {
        val rs = IntArray(ns)
        val gs = IntArray(ns)
        val bs = IntArray(ns)
        for (i in 0 until ns) {
            val c = pix(samples[i])
            rs[i] = (c shr 16) and 255
            gs[i] = (c shr 8) and 255
            bs[i] = c and 255
        }
        rs.sort()
        gs.sort()
        bs.sort()
        return (0xFF shl 24) or (rs[ns / 2] shl 16) or (gs[ns / 2] shl 8) or bs[ns / 2]
    }

    companion object {
        /** Ascent: sum of the three channel differences. */
        const val TOLERANCE = 60

        /** SHINOBU: a pixel may differ this much from its neighbour in the fill (slow gradients). */
        const val STEP = 14

        /** SHINOBU: and at most this much from the seed colour overall. */
        const val DRIFT = 150

        /** SHINOBU: luminance step (3 x 3 Sobel, |gx|+|gy|) that the fill never crosses. */
        const val EDGE_BARRIER = 200

        fun create(
            pixels: IntArray,
            width: Int,
            height: Int,
            scale: Int,
            strip: Boolean,
            profile: Profile = Profile.SHINOBU,
        ): BalloonField? {
            if (width < 16 || height < 16 || pixels.size < width * height) return null
            return BalloonField(pixels, width, height, scale, strip, profile)
        }

        /** Ascent's working scale: the page is reduced until it has at most about three megapixels. */
        fun workScale(width: Int, height: Int, maxPixels: Double = 3_000_000.0): Int =
            max(1, ceil(sqrt(width.toDouble() * height / maxPixels)).toInt())

        fun distance(a: Int, b: Int): Int =
            abs(((a shr 16) and 255) - ((b shr 16) and 255)) +
                abs(((a shr 8) and 255) - ((b shr 8) and 255)) +
                abs((a and 255) - (b and 255))

        private fun binOf(c: Int): Int =
            (((c shr 16) and 255) shr 4 shl 8) or (((c shr 8) and 255) shr 4 shl 4) or ((c and 255) shr 4)

        private fun luma(c: Int): Int = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 151 + (c and 255) * 28) shr 8

        /** 3 x 3 box blur of the colour channels. */
        fun smooth(p: IntArray, w: Int, h: Int): IntArray {
            val tmp = IntArray(p.size)
            val out = IntArray(p.size)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val a = p[row + max(0, x - 1)]
                    val b = p[row + x]
                    val c = p[row + min(w - 1, x + 1)]
                    val r = (((a shr 16) and 255) + ((b shr 16) and 255) + ((c shr 16) and 255)) / 3
                    val g = (((a shr 8) and 255) + ((b shr 8) and 255) + ((c shr 8) and 255)) / 3
                    val bl = ((a and 255) + (b and 255) + (c and 255)) / 3
                    tmp[row + x] = (r shl 16) or (g shl 8) or bl
                }
            }
            for (y in 0 until h) {
                val up = max(0, y - 1) * w
                val mid = y * w
                val dn = min(h - 1, y + 1) * w
                for (x in 0 until w) {
                    val a = tmp[up + x]
                    val b = tmp[mid + x]
                    val c = tmp[dn + x]
                    val r = (((a shr 16) and 255) + ((b shr 16) and 255) + ((c shr 16) and 255)) / 3
                    val g = (((a shr 8) and 255) + ((b shr 8) and 255) + ((c shr 8) and 255)) / 3
                    val bl = ((a and 255) + (b and 255) + (c and 255)) / 3
                    out[mid + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                }
            }
            return out
        }

        /** |gx|+|gy| of the Sobel operator on luminance. */
        fun sobel(p: IntArray, w: Int, h: Int): ShortArray {
            val l = IntArray(p.size) { luma(p[it]) }
            val out = ShortArray(p.size)
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    val gx = (l[i - w + 1] + 2 * l[i + 1] + l[i + w + 1]) - (l[i - w - 1] + 2 * l[i - 1] + l[i + w - 1])
                    val gy = (l[i + w - 1] + 2 * l[i + w] + l[i + w + 1]) - (l[i - w - 1] + 2 * l[i - w] + l[i - w + 1])
                    out[i] = min(32767, abs(gx) + abs(gy)).toShort()
                }
            }
            return out
        }

        /**
         * The largest all-true rectangle of a mask, as {left, top, right, bottom} inclusive, or null
         * (Ascent: qh3.a, a histogram and a stack, row by row).
         */
        fun largestRectangle(mask: BooleanArray, w: Int, h: Int): IntArray? {
            val heights = IntArray(w)
            val stackIdx = IntArray(w + 1)
            var best: IntArray? = null
            var bestArea = 0
            for (y in 0 until h) {
                for (x in 0 until w) heights[x] = if (mask[y * w + x]) heights[x] + 1 else 0
                var sp = 0
                var x = 0
                while (x <= w) {
                    val cur = if (x == w) 0 else heights[x]
                    while (sp > 0 && heights[stackIdx[sp - 1]] >= cur) {
                        val hh = heights[stackIdx[--sp]]
                        val left = if (sp == 0) 0 else stackIdx[sp - 1] + 1
                        val area = (x - left) * hh
                        if (hh > 0 && area > bestArea) {
                            bestArea = area
                            best = intArrayOf(left, y - hh + 1, x - 1, y)
                        }
                    }
                    stackIdx[sp++] = x
                    x++
                }
            }
            return best
        }

        /** Area of the convex hull of the mask, from the first and the last pixel of each row. */
        private fun solidityOf(mask: BooleanArray, w: Int, h: Int): Float {
            var count = 0
            val xs = ArrayList<IntArray>()
            for (y in 0 until h) {
                var first = -1
                var last = -1
                for (x in 0 until w) {
                    if (mask[y * w + x]) {
                        count++
                        if (first < 0) first = x
                        last = x
                    }
                }
                if (first >= 0) {
                    xs.add(intArrayOf(first, y))
                    xs.add(intArrayOf(last + 1, y + 1))
                    xs.add(intArrayOf(first, y + 1))
                    xs.add(intArrayOf(last + 1, y))
                }
            }
            if (xs.size < 3) return 1f
            xs.sortWith(compareBy({ it[0] }, { it[1] }))
            fun cross(o: IntArray, a: IntArray, b: IntArray): Long =
                (a[0] - o[0]).toLong() * (b[1] - o[1]) - (a[1] - o[1]).toLong() * (b[0] - o[0])
            val hull = ArrayList<IntArray>()
            for (p in xs) {
                while (hull.size >= 2 && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0) {
                    hull.removeAt(hull.size - 1)
                }
                hull.add(p)
            }
            val lower = hull.size + 1
            for (k in xs.size - 2 downTo 0) {
                val p = xs[k]
                while (hull.size >= lower && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0) {
                    hull.removeAt(hull.size - 1)
                }
                hull.add(p)
            }
            var area2 = 0L
            for (k in 0 until hull.size - 1) {
                area2 += hull[k][0].toLong() * hull[k + 1][1] - hull[k + 1][0].toLong() * hull[k][1]
            }
            val area = abs(area2) / 2.0
            return if (area <= 0.0) 1f else min(1f, (count / area).toFloat())
        }
    }
}
