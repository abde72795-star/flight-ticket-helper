package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shinpo UV: removes lettering from artwork without a model. It follows the method seen in the static
 * analysis of Ascent's eraser, written anew.
 *
 * 1. The ground colours come from a ring around the lettering, checked against a light/dark split of the text zone.
 * 2. Ink is what in the zone is unlike the ground and close to the few ink colours found.
 * 3. What the ink walls off from the ground (the inside of outlined letters) is erased with it.
 * 4. The mask grows over soft edges, is filled from clean pixels only by a push-pull pyramid, and evened out.
 * 5. On a mostly one-coloured ground, the few crumbs of letters left by the lettering are cleared too.
 *
 * A closed balloon or caption is found first: the lettering is then looked for inside its shape only, so its
 * line is never erased and its colour alone fills the gap.
 *
 * Artwork (a ground of several colours) is treated more carefully: a narrower margin, and nothing is
 * touched when the supposed ink covers most of the zone.
 *
 * Only masked pixels change, and the bitmap is written only after the whole repair succeeds.
 */
internal object AscentEraser {

    private const val MAX_REGION_PIXELS = 3_000_000 // KMK: the limit of Ascent's gbc
    private const val MAX_READ_PIXELS = 500_000
    private const val BACKGROUND_CLUSTER_DISTANCE = 40
    private const val INK_CLUSTER_DISTANCE = 110
    private const val BACKGROUND_CANDIDATE_DISTANCE = 84
    // KMK: gbc's floor when the paper colour is known (a balloon), so faint traces of letters go too.
    private const val KNOWN_GROUND_CANDIDATE_DISTANCE = 45
    private const val INK_DISTANCE = 120
    private const val ANTIALIAS_DISTANCE = 36
    private const val PALETTE_SEPARATION = 120
    private const val MIN_BORDER_SAMPLES = 12
    private const val MAX_CONTEXT_SAMPLES = 6_000
    private const val MAX_INK_COLOURS = 3
    private const val MIN_INK_SHARE = 0.1f
    private const val MIN_MASK_PIXELS = 3
    private const val MAX_MASK_SHARE = 0.92f
    private const val MAX_ENCLOSED_SHARE = 0.5f
    private const val SMOOTH_PASSES = 4

    /** A block box can hold several lines; past this its size says nothing about the lettering. */
    private const val MAX_LINE_SIZE = 64
    private const val MAX_BUBBLE_CONTEXT = 240
    private const val FLAT_GROUND_SHARE = 0.8f
    private const val FLAT_MARGIN = 0.30f
    private const val ART_MARGIN = 0.12f
    private const val MAX_ART_INK_SHARE = 0.55f
    private const val SPLIT_GROUND_SHARE = 0.2f // KMK
    private const val SOFT_GROUND_GAP = 60 // KMK
    private const val SPECK_DISTANCE = 90
    private const val SPECK_STRONG_DISTANCE = 200
    private const val SPECK_EDGE = 3
    private const val SPECK_SOFT_DISTANCE = 30
    private const val MAX_SPECKS = 12
    private const val BUBBLE_TOLERANCE = 60
    private const val BUBBLE_MIN_COVER = 0.75f
    private const val BUBBLE_REACH = 0.6f
    private const val CONNECT_REACH = 0.6f
    private const val CONNECT_MAX_SHARE = 0.35f
    private const val GLOW_DISTANCE = 40 // KMK
    private const val GLOW_REACH = 0.9f // KMK
    private const val FEATHER_MAX = 10 // KMK: was 2; a wide fade is what hides the edge of a repair
    private const val SOFT_EDGE_REACH = 3

    private data class ColourCluster(
        var red: Long,
        var green: Long,
        var blue: Long,
        var count: Int,
    ) {
        fun colour(): Int = Color.rgb(
            (red / count).toInt().coerceIn(0, 255),
            (green / count).toInt().coerceIn(0, 255),
            (blue / count).toInt().coerceIn(0, 255),
        )

        fun add(colour: Int) {
            red += Color.red(colour)
            green += Color.green(colour)
            blue += Color.blue(colour)
            count++
        }
    }

    internal data class PaletteColour(val colour: Int, val count: Int)

    /**
     * Attempts to remove lettering inside the original OCR geometry.
     *
     * [area] is the renderer's page-space block. [texts] and [outlines] are original OCR geometry,
     * not the fitted translation rectangles. A false result leaves [bitmap] untouched so the caller
     * can safely use its existing OpenCV fallback.
     */
    fun erase(
        bitmap: Bitmap,
        area: Rect,
        texts: List<Rect>,
        outlines: List<List<Float>>,
        onNote: (String) -> Unit = {}, // KMK: what the eraser did, for the diagnostics report
    ): Boolean {
        if (bitmap.isRecycled || area.width() < 3 || area.height() < 3) return false
        val bounds = Rect(area)
        if (!bounds.intersect(0, 0, bitmap.width, bitmap.height)) return false
        fun logSkip(at: Rect, reason: String) {
            logSkip0(at, reason)
            onNote("${at.toShortString()} skipped: $reason")
        }
        if (bounds.width().toLong() * bounds.height() > MAX_REGION_PIXELS) {
            logSkip(bounds, "region exceeds 3,000,000 pixels")
            return false
        }

        val scale = textScale(bounds, texts)
        // The scan-line geometry path in Ascent expands the work patch by about 1.6 text heights.
        val context = (scale * 1.6f).roundToInt().coerceIn(12, 96)
        fun patch(margin: Int) = Rect(bounds).apply {
            inset(-margin, -margin)
            intersect(0, 0, bitmap.width, bitmap.height)
        }
        // A wider patch lets a whole balloon be seen; a very large one falls back to the close surroundings.
        val wide = patch(max(context, min(max(bounds.width(), bounds.height()) / 2, MAX_BUBBLE_CONTEXT)))
        val work = if (wide.width().toLong() * wide.height() <= MAX_REGION_PIXELS) wide else patch(context)
        val pixelCount = work.width().toLong() * work.height()
        if (pixelCount <= 0L || pixelCount > MAX_REGION_PIXELS) {
            logSkip(bounds, "working patch exceeds the memory guard")
            return false
        }

        return runCatching {
            val width = work.width()
            val height = work.height()
            val original = readPixels(bitmap, work)
            val geometry = buildGeometryMask(work, bounds, texts, outlines)
            if (geometry.count { it } < MIN_MASK_PIXELS) {
                logSkip(bounds, "OCR geometry is empty")
                return false
            }

            val lineSize = min(scale, MAX_LINE_SIZE)
            val restored = inpaint(original, width, height, geometry, lineSize) { logSkip(bounds, it) }
                ?: return false
            // Commit atomically: no partial pixels are written when any earlier stage fails.
            bitmap.setPixels(restored, 0, width, work.left, work.top, width, height)
            onNote("${bounds.toShortString()} erased")
            true
        }.onFailure { error ->
            logcat(LogPriority.WARN, error) { "Ascent Inpainter failed; OpenCV fallback will take over" }
        }.getOrDefault(false)
    }

    private fun textScale(area: Rect, texts: List<Rect>): Int {
        // The thickness of a line, so that a tall vertical column does not count as huge lettering.
        val sizes = texts.asSequence()
            .filter { Rect.intersects(it, area) }
            .map { min(it.width(), it.height()) }
            .filter { it >= 3 }
            .sorted()
            .toList()
        return (sizes.getOrNull(sizes.size / 2) ?: min(area.width(), area.height()))
            .coerceIn(3, 256)
    }

    /**
     * The patch [pixels] with the lettering inside [geometry] removed, or null when lettering and ground
     * cannot be told apart safely. [lineSize] is the thickness of a text line in pixels.
     */
    internal fun inpaint(
        pixels: IntArray,
        width: Int,
        height: Int,
        geometry: BooleanArray,
        lineSize: Int,
        onSkip: (String) -> Unit = {},
    ): IntArray? {
        val bubble = bubbleInterior(pixels, width, height, geometry)
        val zone: BooleanArray
        val backgrounds: List<Int>
        // The one colour under the lettering, when there is one; null on artwork.
        val ground: Int?
        if (bubble != null) {
            // Inside a closed balloon, reach a little past the text box, and never onto the balloon's line.
            val near = dilateMask(geometry, width, height, (lineSize * BUBBLE_REACH).roundToInt().coerceIn(8, 32))
            zone = BooleanArray(pixels.size) { near[it] && bubble.inside[it] }
            ground = bubble.ground
            backgrounds = listOf(bubble.ground)
        } else {
            fun zoneOf(margin: Float) =
                dilateMask(geometry, width, height, (lineSize * margin).roundToInt().coerceIn(4, 18))
            val flatZone = zoneOf(FLAT_MARGIN)
            val zoneRadius = (lineSize * FLAT_MARGIN).roundToInt().coerceIn(4, 18)
            val ringRadius = (lineSize * 1.05f).roundToInt().coerceIn(zoneRadius + 2, 48)
            var ring = collectGeometryRingSamples(pixels, width, height, geometry, flatZone, ringRadius)
            if (ring.size < MIN_BORDER_SAMPLES) ring = collectBorderSamples(pixels, width, height)
            val around = clusterColours(ring, BACKGROUND_CLUSTER_DISTANCE)
            val flat = around.isNotEmpty() && around.first().count >= ring.size * FLAT_GROUND_SHARE
            zone = if (flat) flatZone else zoneOf(ART_MARGIN)
            ground = if (flat) around.first().colour else null
            backgrounds = groundColours(pixels, width, height, zone, around, ring.size)
        }
        val zoneCount = zone.count { it }
        if (zoneCount < MIN_MASK_PIXELS) return skip(onSkip, "OCR geometry produced no usable zone")
        if (backgrounds.isEmpty()) return skip(onSkip, "no background palette")
        // Distance to the nearest ground colour, worked out once per pixel and shared by every step below.
        val groundDistance = IntArray(pixels.size) { -1 }
        fun groundGap(index: Int): Int {
            var value = groundDistance[index]
            if (value < 0) {
                value = nearestDistance(pixels[index], backgrounds)
                groundDistance[index] = value
            }
            return value
        }
        // KMK: as gbc does, take fainter pixels for lettering inside a balloon of known colour.
        val candidateDistance = if (bubble != null) KNOWN_GROUND_CANDIDATE_DISTANCE else BACKGROUND_CANDIDATE_DISTANCE
        val candidates = ArrayList<Int>()
        for (index in pixels.indices) {
            if (zone[index] && groundGap(index) > candidateDistance) {
                candidates.add(pixels[index])
            }
        }
        if (candidates.size < MIN_MASK_PIXELS) return skip(onSkip, "no lettering candidates")
        val sampled = thin(candidates)
        val inks = clusterColours(sampled, INK_CLUSTER_DISTANCE)
            .filter { it.count >= max(MIN_MASK_PIXELS, (sampled.size * MIN_INK_SHARE).toInt()) }
            .take(MAX_INK_COLOURS)
            .map { it.colour }
        if (inks.isEmpty()) return skip(onSkip, "no lettering colour")

        fun inkAt(index: Int): Boolean {
            val ink = nearestDistance(pixels[index], inks)
            return ink <= INK_DISTANCE && ink < groundGap(index)
        }

        val mask = BooleanArray(pixels.size) { index ->
            zone[index] && groundGap(index) > candidateDistance && inkAt(index)
        }
        val strokes = mask.count { it }
        if (strokes == 0) return skip(onSkip, "no strokes")
        if (ground == null && strokes > zoneCount * MAX_ART_INK_SHARE) {
            return skip(onSkip, "the lettering is not told from the artwork")
        }
        addEnclosed(mask, zone, zoneCount, width, height)
        // A letter cut by the edge of the text box (a tail, a tip) is erased whole, on a one-coloured ground.
        if (ground != null) {
            growConnectedInk(mask, zone, geometry, bubble?.inside, width, height, lineSize, zoneCount) { index ->
                groundGap(index) > candidateDistance && inkAt(index)
            }
        }
        // KMK -->
        // On a one-coloured ground, whatever is joined to the lettering and is not ground is its glow or shadow.
        if (ground != null) {
            growConnectedInk(mask, zone, geometry, bubble?.inside, width, height, lineSize, zoneCount, GLOW_REACH) { index ->
                groundGap(index) > GLOW_DISTANCE
            }
        }
        // KMK <--

        // Soft edges: only next to lettering, and only what is not plainly ground.
        val grown = dilateMask(mask, width, height, (lineSize * 0.10f).toInt().coerceIn(2, 8), zone)
        for (index in mask.indices) {
            if (grown[index] && !mask[index] && groundGap(index) > ANTIALIAS_DISTANCE) {
                mask[index] = true
            }
        }
        val repair = dilateMask(mask, width, height, (lineSize * 0.06f).toInt().coerceIn(2, 5), zone)
        val repairCount = repair.count { it }
        if (repairCount < MIN_MASK_PIXELS || repairCount > zoneCount * MAX_MASK_SHARE) {
            return skip(onSkip, "repair mask is empty or too broad")
        }

        // Clean sources: near the repair, past its soft rim, and never left-over ink.
        val rim = dilateMask(repair, width, height, 2)
        val near = dilateMask(repair, width, height, (lineSize / 2).coerceIn(8, 48))
        val sources = BooleanArray(pixels.size) {
            near[it] && !rim[it] && (bubble == null || bubble.inside[it]) && !inkAt(it)
        }
        if (sources.none { it }) return skip(onSkip, "no clean pixels to fill from")
        // The fill also covers a thin ring just outside the repair, so the two can be blended without a seam.
        val feather = (lineSize * 0.22f).roundToInt().coerceIn(2, FEATHER_MAX) // KMK
        val ring = dilateMask(repair, width, height, feather, if (bubble != null) bubble.inside else null)
        val filled = fill(pixels, width, height, ring, sources)
        val result = feathered(pixels, filled, repair, width, height, feather)
        if (ground != null) clearSpecks(result, width, height, geometry, ground, lineSize, bubble?.inside)
        return result
    }

    // KMK -->
    /**
     * Repaints [paint], the text area of a bubble that looks flat, from the colours around it so a tint or a
     * gradient continues through it, and fades the edge out over several pixels. A solid fill of one colour
     * shows as a rectangle on any bubble that is not perfectly flat. Null when too little clean ground
     * surrounds the area (the caller then keeps its flat colour).
     */
    internal fun softFlatFill(pixels: IntArray, width: Int, height: Int, paint: BooleanArray, ground: Int, lineSize: Int): IntArray? {
        val reach = (lineSize * 0.6f).roundToInt().coerceIn(6, 40)
        val feather = (lineSize * 0.22f).roundToInt().coerceIn(2, FEATHER_MAX)
        val rim = dilateMask(paint, width, height, 2)
        val near = dilateMask(paint, width, height, reach)
        val sources = BooleanArray(pixels.size) {
            near[it] && !rim[it] && colourDistance(pixels[it], ground) <= SOFT_GROUND_GAP
        }
        if (sources.count { it } < MIN_MASK_PIXELS) return null
        val ring = dilateMask(paint, width, height, feather)
        val filled = fill(pixels, width, height, ring, sources)
        return feathered(pixels, filled, paint, width, height, feather)
    }
    // KMK <--

    /**
     * The repaired pixels fully, and a ring of [radius] pixels around them blended from the original into the
     * repair, so no edge of the mask shows on a gradient or a coloured ground.
     */
    internal fun feathered(
        original: IntArray,
        filled: IntArray,
        repair: BooleanArray,
        width: Int,
        height: Int,
        radius: Int,
    ): IntArray {
        val result = original.copyOf()
        val alpha = blurredMask(repair, width, height, radius)
        for (index in original.indices) {
            // KMK -->
            // A box blur of a mask is 0.5 at its edge; doubled and eased it is 1 at the edge and 0 at the radius,
            // so the repair fades out smoothly instead of stepping.
            val weight = if (repair[index]) 1f else (alpha[index] * 2f).coerceAtMost(1f).let { it * it * (3f - 2f * it) }
            // KMK <--
            if (weight <= 0f) continue
            val from = original[index]
            val to = filled[index]
            if (from == to) continue
            fun mix(a: Int, b: Int) = (a + (b - a) * weight).roundToInt().coerceIn(0, 255)
            result[index] = (from and -0x1000000) or
                (mix(Color.red(from), Color.red(to)) shl 16) or
                (mix(Color.green(from), Color.green(to)) shl 8) or
                mix(Color.blue(from), Color.blue(to))
        }
        return result
    }

    /** [mask] as 0..1 after a box blur of [radius] in each direction (a cheap, even feather). */
    internal fun blurredMask(mask: BooleanArray, width: Int, height: Int, radius: Int): FloatArray {
        val horizontal = IntArray(mask.size)
        val result = FloatArray(mask.size)
        val span = 2 * radius + 1
        for (y in 0 until height) {
            val row = y * width
            var sum = 0
            for (x in 0..min(radius, width - 1)) if (mask[row + x]) sum++
            for (x in 0 until width) {
                if (x > 0) {
                    if (x + radius < width && mask[row + x + radius]) sum++
                    if (x - radius - 1 >= 0 && mask[row + x - radius - 1]) sum--
                }
                horizontal[row + x] = sum
            }
        }
        // Whole counts all the way, so an empty area is exactly 0 and a full one exactly 1.
        val total = span.toFloat() * span
        for (x in 0 until width) {
            var sum = 0
            for (y in 0..min(radius, height - 1)) sum += horizontal[y * width + x]
            for (y in 0 until height) {
                if (y > 0) {
                    if (y + radius < height) sum += horizontal[(y + radius) * width + x]
                    if (y - radius - 1 >= 0) sum -= horizontal[(y - radius - 1) * width + x]
                }
                result[y * width + x] = sum / total
            }
        }
        return result
    }

    /**
     * Adds to [mask] the lettering-coloured pixels joined to it just beyond the text box, so a stroke the box
     * cut is removed whole. [inkAt] says whether a pixel is lettering. Growth stays within [CONNECT_REACH] line
     * heights of the box and inside [inside] (the balloon) when there is one; if it would add a large part of
     * the zone (a frame or a line of the artwork joined to the lettering), nothing is added.
     */
    internal fun growConnectedInk(
        mask: BooleanArray,
        zone: BooleanArray,
        geometry: BooleanArray,
        inside: BooleanArray?,
        width: Int,
        height: Int,
        lineSize: Int,
        zoneCount: Int,
        reachFactor: Float = CONNECT_REACH, // KMK
        inkAt: (Int) -> Boolean,
    ) {
        val reach = dilateMask(geometry, width, height, (lineSize * reachFactor).roundToInt().coerceIn(3, 20), inside)
        val queue = IntArray(mask.size)
        var tail = 0
        val added = BooleanArray(mask.size)
        for (index in mask.indices) if (mask[index]) queue[tail++] = index
        var head = 0
        var count = 0
        while (head < tail) {
            val at = queue[head++]
            val x = at % width
            val y = at / width
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val next = ny * width + nx
                    if (mask[next] || added[next] || !reach[next] || !inkAt(next)) continue
                    added[next] = true
                    count++
                    queue[tail++] = next
                }
            }
            if (count > zoneCount * CONNECT_MAX_SHARE) return
        }
        for (index in added.indices) if (added[index]) mask[index] = true
        // The repair is later held inside the zone, so the zone takes in what was added and its soft edge.
        val softEdge = dilateMask(added, width, height, SOFT_EDGE_REACH, reach)
        for (index in softEdge.indices) if (softEdge[index]) zone[index] = true
    }

    /**
     * Clears crumbs the mask missed (dots, tips of letters): small shapes strongly unlike [ground] near the
     * lettering. Larger ones only when they sit on the edge of a text box, where a letter was cut. Many such
     * shapes are a pattern of the artwork, and then nothing is touched.
     */
    private fun clearSpecks(
        pixels: IntArray,
        width: Int,
        height: Int,
        geometry: BooleanArray,
        ground: Int,
        lineSize: Int,
        inside: BooleanArray?,
    ) {
        val smallest = max(6, (lineSize * lineSize * 0.02f).toInt())
        val largest = max(smallest, (lineSize * lineSize * 0.08f).toInt())
        val reach = dilateMask(geometry, width, height, lineSize.coerceIn(8, 32))
        if (inside != null) for (index in reach.indices) reach[index] = reach[index] && inside[index]
        val outer = dilateMask(geometry, width, height, SPECK_EDGE)
        val outside = BooleanArray(geometry.size) { !geometry[it] }
        val nearOutside = dilateMask(outside, width, height, SPECK_EDGE)
        val unlike = BooleanArray(pixels.size) { colourDistance(pixels[it], ground) > SPECK_DISTANCE }

        val seen = BooleanArray(pixels.size)
        val queue = IntArray(pixels.size)
        val specks = ArrayList<IntArray>()
        for (start in pixels.indices) {
            if (!unlike[start] || seen[start]) continue
            var head = 0
            var tail = 0
            var open = false
            seen[start] = true
            queue[tail++] = start
            while (head < tail) {
                val at = queue[head++]
                val x = at % width
                val y = at / width
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1) open = true
                forNeighbours(at, width, height) { next ->
                    if (unlike[next] && !seen[next]) {
                        seen[next] = true
                        queue[tail++] = next
                    }
                }
            }
            if (open || tail > largest) continue
            val speck = queue.copyOf(tail)
            if (speck.any { !reach[it] }) continue
            if (tail > smallest && speck.any { !outer[it] || !nearOutside[it] }) continue
            if (speck.none { colourDistance(pixels[it], ground) > SPECK_STRONG_DISTANCE }) continue
            specks.add(speck)
            if (specks.size > MAX_SPECKS) return
        }

        for (speck in specks) {
            val inside = speck.toHashSet()
            val rim = LinkedHashSet<Int>()
            for (at in speck) forNeighbours(at, width, height) { if (it !in inside) rim.add(it) }
            if (rim.any { !reach[it] }) continue
            val beyond = LinkedHashSet<Int>()
            for (at in rim) forNeighbours(at, width, height) { if (it !in inside && it !in rim) beyond.add(it) }
            val clean = beyond.filter { colourDistance(pixels[it], ground) <= SPECK_DISTANCE }
            val colour = if (clean.isEmpty()) ground else mean(pixels, clean)
            val soft = rim.filter { colourDistance(pixels[it], colour) > SPECK_SOFT_DISTANCE }
            for (at in speck.asList() + soft) {
                pixels[at] = (pixels[at] and -0x1000000) or (colour and 0x00FFFFFF)
            }
        }
    }

    /** Calls [action] for the up to eight neighbours of [at]. */
    private inline fun forNeighbours(at: Int, width: Int, height: Int, action: (Int) -> Unit) {
        val x = at % width
        val y = at / width
        for (dy in -1..1) {
            for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                if (x + dx in 0 until width && y + dy in 0 until height) action(at + dy * width + dx)
            }
        }
    }

    private fun mean(pixels: IntArray, at: List<Int>): Int {
        var red = 0L
        var green = 0L
        var blue = 0L
        for (index in at) {
            red += Color.red(pixels[index])
            green += Color.green(pixels[index])
            blue += Color.blue(pixels[index])
        }
        return Color.rgb((red / at.size).toInt(), (green / at.size).toInt(), (blue / at.size).toInt())
    }

    /** [inside] is the balloon with the letters it holds; [ground] is its colour. */
    private class Bubble(val inside: BooleanArray, val ground: Int)

    /**
     * The closed balloon or caption the lettering sits in. Null when its colour runs to the edge of the patch
     * (no closed shape), or when too much of the text box would fall outside it.
     */
    private fun bubbleInterior(pixels: IntArray, width: Int, height: Int, geometry: BooleanArray): Bubble? {
        val boxed = ArrayList<Int>()
        for (index in pixels.indices) if (geometry[index]) boxed.add(pixels[index])
        if (boxed.isEmpty()) return null
        val ground = clusterColours(thin(boxed), BACKGROUND_CLUSTER_DISTANCE).first().colour
        val like = BooleanArray(pixels.size) { colourDistance(pixels[it], ground) <= BUBBLE_TOLERANCE }

        // The largest closed area of that colour reaching under the text; the page outside a balloon is not closed.
        val seen = BooleanArray(pixels.size)
        val queue = IntArray(pixels.size)
        var best = IntArray(0)
        for (start in pixels.indices) {
            if (!geometry[start] || !like[start] || seen[start]) continue
            var head = 0
            var tail = 0
            var open = false
            seen[start] = true
            queue[tail++] = start
            fun visit(next: Int) {
                if (like[next] && !seen[next]) {
                    seen[next] = true
                    queue[tail++] = next
                }
            }
            while (head < tail) {
                val at = queue[head++]
                val x = at % width
                val y = at / width
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1) open = true
                if (x > 0) visit(at - 1)
                if (x + 1 < width) visit(at + 1)
                if (y > 0) visit(at - width)
                if (y + 1 < height) visit(at + width)
            }
            if (!open && tail > best.size) best = queue.copyOf(tail)
        }
        if (best.isEmpty()) return null

        // What the patch edge reaches without crossing that area is outside; the rest is the balloon.
        val region = BooleanArray(pixels.size)
        for (index in best) region[index] = true
        val outside = floodConnectedBackground(region, BooleanArray(pixels.size) { true }, width, height)
        val inside = BooleanArray(pixels.size) { !outside[it] }
        var covered = 0
        for (index in pixels.indices) if (geometry[index] && inside[index]) covered++
        return if (covered >= boxed.size * BUBBLE_MIN_COVER) Bubble(inside, ground) else null
    }

    private fun skip(onSkip: (String) -> Unit, reason: String): IntArray? {
        onSkip(reason)
        return null
    }

    private fun thin(colours: List<Int>): List<Int> {
        val step = max(1, colours.size / MAX_CONTEXT_SAMPLES)
        return if (step == 1) colours else colours.filterIndexed { index, _ -> index % step == 0 }
    }

    /** What lies under the lettering: the ring's colours, corrected by what the text zone itself shows. */
    private fun groundColours(
        pixels: IntArray,
        width: Int,
        height: Int,
        zone: BooleanArray,
        around: List<PaletteColour>,
        ringSize: Int,
    ): List<Int> {
        // KMK -->
        // The ground of a two-tone split is the mean of its light (or dark) side. With a third tone, such as
        // light edges around dark letters on a mid-coloured ground, that mean is a colour found nowhere in
        // the zone, so every real ground pixel would read as lettering; such a split is dropped.
        val split = splitZone(pixels, zone, width, height)?.takeIf { (_, ground) ->
            var zoneSize = 0
            var onGround = 0
            for (index in pixels.indices) {
                if (!zone[index]) continue
                zoneSize++
                if (colourDistance(pixels[index], ground) <= BACKGROUND_CLUSTER_DISTANCE) onGround++
            }
            onGround >= zoneSize * SPLIT_GROUND_SHARE
        }
        // KMK <--
        if (split != null) {
            val (ink, ground) = split
            val kept = around.map { it.colour }.filter {
                val toInk = colourDistance(it, ink)
                toInk > INK_CLUSTER_DISTANCE || toInk >= colourDistance(it, ground)
            }
            // Stray ring colours (a border, a speck) are not ground.
            val common = around.filter { it.count >= ringSize * 0.04f }.map { it.colour }.toSet()
            return (kept.filter { it in common } + ground).distinct()
        }
        val inside = ArrayList<Int>()
        for (index in pixels.indices) if (zone[index]) inside.add(pixels[index])
        val sample = thin(inside)
        val dominant = clusterColours(sample, INK_CLUSTER_DISTANCE).filter { it.count >= sample.size * 0.1f }
        val matching = around.filter { cluster ->
            val close = dominant.filter { colourDistance(it.colour, cluster.colour) <= INK_CLUSTER_DISTANCE }
            close.isEmpty() || close.sumOf { it.count } >= sample.size * 0.3f
        }.ifEmpty { around }
        val common = matching.filter { it.count >= ringSize * 0.04f }.ifEmpty { matching.take(1) }
        return common.map { it.colour }
    }

    /**
     * Splits the zone into light and dark, and says which is ink and which is ground: the ground hangs
     * together, or else the ink is the small part. Null when the zone does not show two clear tones.
     */
    private fun splitZone(pixels: IntArray, zone: BooleanArray, width: Int, height: Int): Pair<Int, Int>? {
        val histogram = IntArray(256)
        var total = 0
        for (index in pixels.indices) {
            if (zone[index]) {
                histogram[luminance(pixels[index])]++
                total++
            }
        }
        if (total < 24) return null
        val threshold = otsuThreshold(histogram)
        if (threshold < 0) return null

        val masks = arrayOf(BooleanArray(pixels.size), BooleanArray(pixels.size))
        val sums = Array(2) { LongArray(3) }
        val counts = IntArray(2)
        for (index in pixels.indices) {
            if (!zone[index]) continue
            val colour = pixels[index]
            val side = if (luminance(colour) <= threshold) 0 else 1
            masks[side][index] = true
            sums[side][0] += Color.red(colour).toLong()
            sums[side][1] += Color.green(colour).toLong()
            sums[side][2] += Color.blue(colour).toLong()
            counts[side]++
        }
        if (counts[0] == 0 || counts[1] == 0) return null
        val (dark, light) = List(2) { side ->
            Color.rgb(
                (sums[side][0] / counts[side]).toInt(),
                (sums[side][1] / counts[side]).toInt(),
                (sums[side][2] / counts[side]).toInt(),
            )
        }
        if (colourDistance(dark, light) < PALETTE_SEPARATION) return null
        val darkHolds = largestComponentRatio(masks[0], width, height)
        val lightHolds = largestComponentRatio(masks[1], width, height)
        return when {
            lightHolds >= 0.75f && darkHolds <= lightHolds - 0.15f -> dark to light
            darkHolds >= 0.75f && lightHolds <= darkHolds - 0.15f -> light to dark
            counts[0] <= total * 0.35f -> dark to light
            counts[1] <= total * 0.35f -> light to dark
            else -> null
        }
    }

    /**
     * Adds to [mask] what it walls off from the ground, such as the white inside of black-edged letters,
     * unless that is so much of the zone that the wall is more likely a frame around the artwork.
     */
    private fun addEnclosed(mask: BooleanArray, zone: BooleanArray, zoneCount: Int, width: Int, height: Int) {
        val open = floodConnectedBackground(mask, zone, width, height)
        var enclosed = 0
        for (index in mask.indices) if (zone[index] && !open[index] && !mask[index]) enclosed++
        if (enclosed == 0 || enclosed > zoneCount * MAX_ENCLOSED_SHARE) return
        for (index in mask.indices) if (zone[index] && !open[index]) mask[index] = true
    }

    private fun readPixels(bitmap: Bitmap, area: Rect): IntArray {
        val width = area.width()
        val height = area.height()
        val result = IntArray(width * height)
        val stripHeight = max(1, MAX_READ_PIXELS / width)
        var y = 0
        while (y < height) {
            val rows = min(stripHeight, height - y)
            bitmap.getPixels(result, y * width, width, area.left, area.top + y, width, rows)
            y += rows
        }
        return result
    }

    private fun buildGeometryMask(
        work: Rect,
        requestedArea: Rect,
        texts: List<Rect>,
        outlines: List<List<Float>>,
    ): BooleanArray {
        val width = work.width()
        val height = work.height()
        val result = BooleanArray(width * height)
        val relevantOutlines = outlines.filter { polygon ->
            if (polygon.size != 8) {
                false
            } else {
                val bounds = polygonBounds(polygon)
                bounds != null && Rect.intersects(bounds, requestedArea)
            }
        }
        if (relevantOutlines.isNotEmpty()) {
            relevantOutlines.forEach { fillPolygon(result, width, height, work, it) }
        } else {
            val relevantBoxes = texts.filter { Rect.intersects(it, requestedArea) }
            if (relevantBoxes.isNotEmpty()) {
                relevantBoxes.forEach { fillRectangle(result, width, height, work, it) }
            } else {
                fillRectangle(result, width, height, work, requestedArea)
            }
        }
        return result
    }

    private fun polygonBounds(points: List<Float>): Rect? {
        if (points.size != 8) return null
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (index in 0 until 4) {
            left = min(left, points[index * 2])
            right = max(right, points[index * 2])
            top = min(top, points[index * 2 + 1])
            bottom = max(bottom, points[index * 2 + 1])
        }
        return Rect(
            floor(left).toInt(),
            floor(top).toInt(),
            ceil(right).toInt(),
            ceil(bottom).toInt(),
        )
    }

    /** Scan-line polygon fill in original page coordinates, translated into the working patch. */
    private fun fillPolygon(
        mask: BooleanArray,
        width: Int,
        height: Int,
        work: Rect,
        points: List<Float>,
    ) {
        val intersections = DoubleArray(4)
        for (y in 0 until height) {
            val scanY = work.top + y + 0.5
            var found = 0
            for (edge in 0 until 4) {
                val next = (edge + 1) % 4
                val x1 = points[edge * 2].toDouble()
                val y1 = points[edge * 2 + 1].toDouble()
                val x2 = points[next * 2].toDouble()
                val y2 = points[next * 2 + 1].toDouble()
                if ((y1 <= scanY && y2 > scanY) || (y2 <= scanY && y1 > scanY)) {
                    intersections[found++] = x1 + (scanY - y1) * (x2 - x1) / (y2 - y1)
                }
            }
            if (found < 2) continue
            intersections.sort(0, found)
            var pair = 0
            while (pair + 1 < found) {
                val left = ceil(intersections[pair] - work.left - 0.5).toInt().coerceIn(0, width)
                val right = ceil(intersections[pair + 1] - work.left - 0.5).toInt().coerceIn(0, width)
                for (x in left until right) mask[y * width + x] = true
                pair += 2
            }
        }
    }

    private fun fillRectangle(mask: BooleanArray, width: Int, height: Int, work: Rect, rect: Rect) {
        val left = (rect.left - work.left).coerceIn(0, width)
        val top = (rect.top - work.top).coerceIn(0, height)
        val right = (rect.right - work.left).coerceIn(0, width)
        val bottom = (rect.bottom - work.top).coerceIn(0, height)
        for (y in top until bottom) {
            java.util.Arrays.fill(mask, y * width + left, y * width + right, true)
        }
    }

    private fun collectBorderSamples(pixels: IntArray, width: Int, height: Int): MutableList<Int> {
        val samples = ArrayList<Int>(256)
        val stepX = max(1, width / 64)
        val stepY = max(1, height / 32)
        for (radius in 1..3) {
            val top = radius.coerceAtMost(height - 1)
            val bottom = (height - 1 - radius).coerceAtLeast(0)
            val left = radius.coerceAtMost(width - 1)
            val right = (width - 1 - radius).coerceAtLeast(0)
            for (x in 0 until width step stepX) {
                samples.add(pixels[top * width + x])
                samples.add(pixels[bottom * width + x])
            }
            for (y in 0 until height step stepY) {
                samples.add(pixels[y * width + left])
                samples.add(pixels[y * width + right])
            }
        }
        return samples
    }

    /**
     * Collects background samples from a ring surrounding OCR geometry.
     * The inner exclusion zone removes glyph edges and antialiasing; the outer limit avoids bubble borders
     * and unrelated artwork. Samples are evenly capped to keep the operation inexpensive on phones.
     */
    private fun collectGeometryRingSamples(
        pixels: IntArray,
        width: Int,
        height: Int,
        geometry: BooleanArray,
        innerZone: BooleanArray,
        outerRadius: Int,
    ): MutableList<Int> {
        val outer = dilateMask(geometry, width, height, outerRadius)
        var ringCount = 0
        for (index in outer.indices) if (outer[index] && !innerZone[index]) ringCount++
        if (ringCount == 0) return mutableListOf()

        val stride = max(1, ringCount / MAX_CONTEXT_SAMPLES)
        val samples = ArrayList<Int>(min(MAX_CONTEXT_SAMPLES, ringCount))
        var seen = 0
        for (index in outer.indices) {
            if (!outer[index] || innerZone[index]) continue
            if (seen % stride == 0) samples.add(pixels[index])
            seen++
        }
        return samples
    }

    internal fun clusterColours(colours: List<Int>, tolerance: Int): List<PaletteColour> {
        if (colours.isEmpty()) return emptyList()
        val clusters = ArrayList<ColourCluster>()
        for (colour in colours) {
            var best: ColourCluster? = null
            var bestDistance = Int.MAX_VALUE
            for (cluster in clusters) {
                val distance = colourDistance(colour, cluster.colour())
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = cluster
                }
            }
            if (best == null || bestDistance > tolerance) {
                clusters.add(
                    ColourCluster(
                        Color.red(colour).toLong(),
                        Color.green(colour).toLong(),
                        Color.blue(colour).toLong(),
                        1,
                    ),
                )
            } else {
                best.add(colour)
            }
        }
        return clusters
            .map { PaletteColour(it.colour(), it.count) }
            .sortedByDescending { it.count }
    }

    internal fun colourDistance(first: Int, second: Int): Int =
        abs(Color.red(first) - Color.red(second)) +
            abs(Color.green(first) - Color.green(second)) +
            abs(Color.blue(first) - Color.blue(second))

    private fun nearestDistance(colour: Int, palette: List<Int>): Int {
        var best = Int.MAX_VALUE
        for (candidate in palette) best = min(best, colourDistance(colour, candidate))
        return best
    }

    private fun luminance(colour: Int): Int =
        (Color.red(colour) * 299 + Color.green(colour) * 587 + Color.blue(colour) * 114) / 1000

    internal fun otsuThreshold(histogram: IntArray): Int {
        if (histogram.size != 256) return -1
        val total = histogram.sum()
        if (total < 2) return -1
        var weightedTotal = 0.0
        for (value in 0..255) weightedTotal += value.toDouble() * histogram[value]
        var backgroundWeight = 0
        var backgroundSum = 0.0
        var bestVariance = -1.0
        var threshold = -1
        for (value in 0 until 255) {
            backgroundWeight += histogram[value]
            if (backgroundWeight == 0) continue
            val foregroundWeight = total - backgroundWeight
            if (foregroundWeight == 0) break
            backgroundSum += value.toDouble() * histogram[value]
            val backgroundMean = backgroundSum / backgroundWeight
            val foregroundMean = (weightedTotal - backgroundSum) / foregroundWeight
            val difference = backgroundMean - foregroundMean
            val variance = backgroundWeight.toDouble() * foregroundWeight * difference * difference
            if (variance > bestVariance) {
                bestVariance = variance
                threshold = value
            }
        }
        return threshold
    }

    private fun largestComponentRatio(mask: BooleanArray, width: Int, height: Int): Float {
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var total = 0
        var largest = 0
        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                total++
                if (x > 0) tail = enqueue(mask, visited, queue, tail, index - 1)
                if (x + 1 < width) tail = enqueue(mask, visited, queue, tail, index + 1)
                if (y > 0) tail = enqueue(mask, visited, queue, tail, index - width)
                if (y + 1 < height) tail = enqueue(mask, visited, queue, tail, index + width)
            }
            largest = max(largest, tail)
        }
        return if (total == 0) 0f else largest.toFloat() / total
    }

    private fun enqueue(
        mask: BooleanArray,
        visited: BooleanArray,
        queue: IntArray,
        tail: Int,
        index: Int,
    ): Int {
        if (!mask[index] || visited[index]) return tail
        visited[index] = true
        queue[tail] = index
        return tail + 1
    }

    private fun floodConnectedBackground(
        possibleInk: BooleanArray,
        zone: BooleanArray,
        width: Int,
        height: Int,
    ): BooleanArray {
        val connected = BooleanArray(possibleInk.size)
        val queue = IntArray(possibleInk.size)
        var head = 0
        var tail = 0

        fun seed(index: Int) {
            if (!possibleInk[index] && !connected[index]) {
                connected[index] = true
                queue[tail++] = index
            }
        }

        for (x in 0 until width) {
            seed(x)
            seed((height - 1) * width + x)
        }
        for (y in 0 until height) {
            seed(y * width)
            seed(y * width + width - 1)
        }
        // All pixels outside the OCR zone are known background/context seeds.
        for (index in zone.indices) if (!zone[index]) seed(index)

        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            if (x > 0) tail = floodEnqueue(possibleInk, connected, queue, tail, index - 1)
            if (x + 1 < width) tail = floodEnqueue(possibleInk, connected, queue, tail, index + 1)
            if (y > 0) tail = floodEnqueue(possibleInk, connected, queue, tail, index - width)
            if (y + 1 < height) tail = floodEnqueue(possibleInk, connected, queue, tail, index + width)
        }
        return connected
    }

    private fun floodEnqueue(
        possibleInk: BooleanArray,
        connected: BooleanArray,
        queue: IntArray,
        tail: Int,
        index: Int,
    ): Int {
        if (possibleInk[index] || connected[index]) return tail
        connected[index] = true
        queue[tail] = index
        return tail + 1
    }

    /**
     * Horizontal then vertical dilation, constrained by the supplied geometry mask when present. Only the box
     * around the set pixels (grown by [radius]) is visited: the masks are small next to the working patch.
     */
    internal fun dilateMask(
        source: BooleanArray,
        width: Int,
        height: Int,
        radius: Int,
        allowed: BooleanArray? = null,
    ): BooleanArray {
        require(source.size == width * height)
        require(allowed == null || allowed.size == source.size)
        if (radius <= 0) return source.copyOf()
        var minX = width
        var maxX = -1
        var minY = height
        var maxY = -1
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (!source[row + x]) continue
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                maxY = y
            }
        }
        val result = BooleanArray(source.size)
        if (maxX < 0) return result
        val left = max(0, minX - radius)
        val right = min(width - 1, maxX + radius)
        val top = max(0, minY - radius)
        val bottom = min(height - 1, maxY + radius)

        // A pixel is set when any source pixel lies within [radius] on its row, then within [radius] on its column.
        val horizontal = BooleanArray(source.size)
        val prefix = IntArray(max(width, height) + 2)
        for (y in minY..maxY) {
            val row = y * width
            for (x in minX..maxX) prefix[x - minX + 1] = prefix[x - minX] + if (source[row + x]) 1 else 0
            for (x in left..right) {
                val from = max(minX, x - radius)
                val to = min(maxX, x + radius)
                if (to >= from && prefix[to - minX + 1] - prefix[from - minX] > 0) horizontal[row + x] = true
            }
        }
        for (x in left..right) {
            for (y in minY..maxY) prefix[y - minY + 1] = prefix[y - minY] + if (horizontal[y * width + x]) 1 else 0
            for (y in top..bottom) {
                val from = max(minY, y - radius)
                val to = min(maxY, y + radius)
                if (to < from || prefix[to - minY + 1] - prefix[from - minY] == 0) continue
                val index = y * width + x
                if (allowed == null || allowed[index]) result[index] = true
            }
        }
        return result
    }

    /** One level of the pyramid: colours multiplied by how much each pixel can be trusted. */
    private class Level(val width: Int, val height: Int) {
        val red = FloatArray(width * height)
        val green = FloatArray(width * height)
        val blue = FloatArray(width * height)
        val weight = FloatArray(width * height)

        fun halved(): Level {
            val half = Level((width + 1) / 2, (height + 1) / 2)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val from = y * width + x
                    val to = (y / 2) * half.width + x / 2
                    half.red[to] += red[from]
                    half.green[to] += green[from]
                    half.blue[to] += blue[from]
                    half.weight[to] += weight[from]
                }
            }
            for (index in half.weight.indices) {
                val total = half.weight[index]
                if (total > 1f) {
                    half.red[index] /= total
                    half.green[index] /= total
                    half.blue[index] /= total
                    half.weight[index] = 1f
                }
            }
            return half
        }

        /** Tops up every pixel that is not fully trusted from the [coarse] level above it. */
        fun pull(coarse: Level) {
            for (y in 0 until height) {
                val cy = ((y + 0.5f) / 2f - 0.5f).coerceIn(0f, coarse.height - 1f)
                val y0 = cy.toInt()
                val y1 = min(y0 + 1, coarse.height - 1)
                val fy = cy - y0
                for (x in 0 until width) {
                    val index = y * width + x
                    val missing = 1f - weight[index]
                    if (missing <= 0f) continue
                    val cx = ((x + 0.5f) / 2f - 0.5f).coerceIn(0f, coarse.width - 1f)
                    val x0 = cx.toInt()
                    val x1 = min(x0 + 1, coarse.width - 1)
                    val fx = cx - x0
                    var r = 0f
                    var g = 0f
                    var b = 0f
                    var w = 0f
                    fun take(at: Int, share: Float) {
                        r += coarse.red[at] * share
                        g += coarse.green[at] * share
                        b += coarse.blue[at] * share
                        w += coarse.weight[at] * share
                    }
                    take(y0 * coarse.width + x0, (1f - fx) * (1f - fy))
                    take(y0 * coarse.width + x1, fx * (1f - fy))
                    take(y1 * coarse.width + x0, (1f - fx) * fy)
                    take(y1 * coarse.width + x1, fx * fy)
                    if (w <= 0f) continue
                    red[index] += r / w * missing
                    green[index] += g / w * missing
                    blue[index] += b / w * missing
                    weight[index] = 1f
                }
            }
        }
    }

    /** Fills [repair] from [sources], working only on the box around both. */
    private fun fill(
        pixels: IntArray,
        width: Int,
        height: Int,
        repair: BooleanArray,
        sources: BooleanArray,
    ): IntArray {
        var left = width
        var top = height
        var right = 0
        var bottom = 0
        for (index in pixels.indices) {
            if (!repair[index] && !sources[index]) continue
            left = min(left, index % width)
            right = max(right, index % width + 1)
            top = min(top, index / width)
            bottom = max(bottom, index / width + 1)
        }
        val base = Level(right - left, bottom - top)
        for (y in 0 until base.height) {
            for (x in 0 until base.width) {
                val from = (y + top) * width + x + left
                if (!sources[from]) continue
                val to = y * base.width + x
                val colour = pixels[from]
                base.red[to] = Color.red(colour).toFloat()
                base.green[to] = Color.green(colour).toFloat()
                base.blue[to] = Color.blue(colour).toFloat()
                base.weight[to] = 1f
            }
        }
        val levels = arrayListOf(base)
        while (levels.last().width > 1 || levels.last().height > 1) levels.add(levels.last().halved())
        for (index in levels.size - 2 downTo 0) levels[index].pull(levels[index + 1])

        val masked = ArrayList<Int>()
        for (y in 0 until base.height) {
            for (x in 0 until base.width) {
                if (repair[(y + top) * width + x + left]) masked.add(y * base.width + x)
            }
        }
        // Each masked pixel becomes the mean of its four neighbours, which removes the pyramid's blocks.
        repeat(SMOOTH_PASSES) {
            for (index in masked) {
                val x = index % base.width
                val y = index / base.width
                var r = 0f
                var g = 0f
                var b = 0f
                var n = 0
                fun take(at: Int) {
                    r += base.red[at]
                    g += base.green[at]
                    b += base.blue[at]
                    n++
                }
                if (x > 0) take(index - 1)
                if (x + 1 < base.width) take(index + 1)
                if (y > 0) take(index - base.width)
                if (y + 1 < base.height) take(index + base.width)
                if (n == 0) continue
                base.red[index] = r / n
                base.green[index] = g / n
                base.blue[index] = b / n
            }
        }

        val result = pixels.copyOf()
        for (index in masked) {
            val to = (index / base.width + top) * width + index % base.width + left
            // Alpha belongs to the source artwork; only the colour is rebuilt.
            val colour = Color.rgb(
                base.red[index].roundToInt().coerceIn(0, 255),
                base.green[index].roundToInt().coerceIn(0, 255),
                base.blue[index].roundToInt().coerceIn(0, 255),
            )
            result[to] = (pixels[to] and -0x1000000) or (colour and 0x00FFFFFF)
        }
        return result
    }

    private fun logSkip0(area: Rect, reason: String) {
        logcat(LogPriority.DEBUG) { "Ascent Inpainter skipped " + area.toShortString() + ": " + reason }
    }
}
// KMK <--
