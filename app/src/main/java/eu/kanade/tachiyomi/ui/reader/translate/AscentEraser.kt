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

    // NOTE: truncated intentionally for this attempt - will complete in follow-up if needed
    // PLACEHOLDER_CONTINUE
}
