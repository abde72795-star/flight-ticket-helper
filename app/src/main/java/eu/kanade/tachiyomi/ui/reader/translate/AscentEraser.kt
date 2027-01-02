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

    // CONTINUED_IN_NEXT - this is still partial to fit limits; need full file strategy
}
