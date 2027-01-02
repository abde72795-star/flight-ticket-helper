package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class RenderStyle(
    val fontScale: Float = 1f,
    val textColor: TextColorMode = TextColorMode.AUTO,
    val customColor: Int = Color.BLACK,
    val weight: Int = 700,
    /** Imported font file; null draws with the system font. */
    val fontPath: String? = null,
    /** Hash of the font file, part of the cache key so replacing a font redraws pages. */
    val fontKey: String = "",
    val strokeEnabled: Boolean = true,
    /** null: opposite of the text colour. */
    val strokeColor: Int? = null,
    val strokeWidth: Float = 0.055f,
    val shadowEnabled: Boolean = false,
    val shadowColor: Int = 0xA0000000.toInt(),
    val shadowRadius: Float = 0.08f,
    val lineSpacing: Float = 0.95f,
    val lineHeightExtra: Float = 0f,
    val alignment: TextAlign = TextAlign.CENTER,
    val opacity: Float = 1f,
    val constrainTextToBubble: Boolean = false,
    /** KMK: rebuild the artwork under text that is not on a flat bubble. */
    val restoreBackground: Boolean = true,
    /** KMK: experimental, id of the [InpaintModel] that rebuilds that artwork. */
    val inpaint: String = InpaintModel.ASCENT_UV.id,
)

/**
 * Draws translated text over the original text regions of a page.
 * Draws in place when [render] receives a mutable ARGB_8888 bitmap (it never touches the original file).
 */
object PageRenderer {

    /** Part of the cache key, bump when the output of [render] changes. */
    // KMK -->
    const val VERSION = 45 // Strict flat check, round glyph-aware erase, full-context inpaint, ellipsis paragraph upgrade.
    // KMK <--

    private const val PADDING_PX = 4
    private const val LINE_SLACK = 6
    private const val MIN_TEXT_PX = 9f

    // KMK: shadows up to this blur radius (pixels) are drawn as an offset copy of the text, not a blurred layer.
    private const val HARD_SHADOW_MAX_PX = 4f
    private const val MIN_READABLE_SHARE = 0.024f // KMK
    private const val ARABIC_READABLE_SHARE = 0.032f // KMK
    private const val TITLE_RATIO = 2.2f // KMK
    private const val BUBBLE_MARGIN = 0.08f // KMK
    private const val ARABIC_TALLEST = "أإلكىيجحعغ" // KMK
    // KMK -->
    private const val ARABIC_MIN_PX = 18f
    private const val ARABIC_FLOOR_SHARE = 0.028f
    private const val GROW_MAX_WIDTH_SHARE = 0.62f
    private const val GROW_MAX_WIDTH_FACTOR = 1.35f // KMK
    private const val GROW_MAX_HEIGHT_FACTOR = 1.6f // KMK
    private const val SOURCE_EM_FACTOR = 1.2f // KMK
    private const val ARABIC_OVER_SOURCE = 1.1f // KMK
    private const val ARABIC_LEGIBLE_PX = 12f // KMK
    private const val ARABIC_HARD_MIN_SHARE = 0.8f // KMK
    private const val FREE_TEXT_OVER_SOURCE = 1.05f // KMK
    private const val BUBBLE_TEXT_OVER_SOURCE = 1.6f // KMK
    // KMK <--
    private const val INK_DISTANCE = 120
    private const val MIN_INK_SAMPLES = 8
    private const val INK_GRID = 200

    internal fun render(
        source: Bitmap,
        blocks: List<TranslatedBlock>,
        style: RenderStyle,
        targetLanguage: String = "", // KMK: internal, takes the internal page map
        // KMK: (page, area, OCR boxes, exact OCR outlines grown by the erase margin)
        modelErase: (Bitmap, Rect, List<Rect>, List<List<Float>>) -> Boolean = { _, _, _, _ -> false },
        onModelFailed: () -> Unit = {},
        // KMK: bubble map of the untouched page, made beside OCR; worked out here when absent.
        analysedPage: CaptionRegion.Page? = null,
        // KMK: (reading order, where and how large the block's translation went), for the diagnostics report
        onLayout: (Int, String) -> Unit = { _, _ -> },
        neighbours: List<Rect> = emptyList(),
    ): Bitmap {
        val out = if (source.isMutable && source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
                ?: throw PageTranslationException("Not enough memory to draw the translated page")
        }
        val canvas = Canvas(out)
        // First erase every region, then write: neighbouring regions must not erase freshly drawn text.
        // Cover the recognized text box with a small margin; do not infer a larger bubble area.
        // KMK -->
        val marginPx = (min(out.width, out.height) * 0.006f).roundToInt().coerceIn(6, 32)
        // KMK <--
        val prepared = blocks.sortedBy { it.readingOrder }.map { block ->
            // KMK -->
            // The OCR outline and angle are the only source of truth: the image is never read again
            // to find where the text is or how it slopes. The erase shape is that outline grown by a
            // small margin for antialiased edges, turned with the text, never the bubble shape.
            val eraseOutline = eraseOutline(block, marginPx)
            val bounds = TextGeometry.bounds(eraseOutline)
            val area = Rect(
                bounds[0].toInt().coerceIn(0, out.width),
                bounds[1].toInt().coerceIn(0, out.height),
                kotlin.math.ceil(bounds[2].toDouble()).toInt().coerceIn(0, out.width),
                kotlin.math.ceil(bounds[3].toDouble()).toInt().coerceIn(0, out.height),
            )
            val background = sampleBackground(out, area)
            Prepared(
                block,
                area,
                background,
                null,
                sampleInk(out, area, background),
                // Arabic and other RTL targets stay horizontal; the other targets follow the OCR angle.
                outputRotation(targetLanguage, block.angle, block.translated),
                eraseOutline,
            )
            // KMK <--
        }
        // KMK -->
        val restorationOutlines = prepared.filter { it.block.translated.isNotBlank() }.map { it.eraseOutline }
        // KMK <--
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        // KMK -->
        // Sizes and bubble limits are worked out on the untouched page, before anything is erased.
        val written = prepared.filter { it.block.translated.isNotBlank() }
        // Text may use the inside of a flat bubble; on artwork it stays on the block it replaces.
        // Two texts found in one bubble must not both take the whole of it.
        // The room comes from the cleaned bubble around the text, never from the shape of the OCR lines.
        val page = if (written.isEmpty()) null else analysedPage?.takeIf { it.matches(out) } ?: CaptionRegion.page(out)
        val rooms = written.map { room(page!!, it.area.toArea(), it.block.box.toArea(), it.background, it.block.verticalSource, out.width) }
        val inBalloon = written.indices.filter { rooms[it].second }.map { written[it] }.toSet()
        val others = neighbours.filter { other -> written.none { Rect.intersects(it.block.box, other) } }
            .map { it.toArea() }
        val separated = separateAreas(
            rooms.map { it.first } + others,
            written.map { it.block.box.toArea() } + others,
        )
        val textAreas = written.indices.associate {
            written[it] to Rect(separated[it].left, separated[it].top, separated[it].right, separated[it].bottom)
        }
        val fitted = written.map { fittedSize(it.block.translated, textAreas.getValue(it), style, targetLanguage) }
        val common = commonTextSize(fitted, out.width, targetLanguage)
        val scale = style.fontScale.coerceIn(0.5f, 3f)
        // The reader's zoom applies on top; drawFitted wraps and then shrinks whatever would leave the bubble.
        val sizes = written.indices.associate { written[it] to unifiedTextSize(fitted[it], common) * scale }
        val restored = HashSet<Prepared>()
        val keptOriginal = HashSet<Prepared>() // art whose repair failed: nothing is painted or written there
        val cleared = if (style.restoreBackground && page != null) {
            ascentErase(out, page, written, restored)
        } else {
            emptySet()
        }
        // KMK <--
        for (p in prepared) {
            // Empty translations stay untouched; every recognized text category is eligible for translation.
            if (p.block.translated.isBlank()) continue
            if (p in cleared) continue
            // KMK -->
            if (style.restoreBackground && !TextEraser.isUniformFlat(out, p.area, p.background)) {
                // Restoration always receives original OCR glyph boxes. The fitted translation
                // rectangles are a separate coordinate space and must never drive the inpaint mask.
                if (modelErase(out, p.area, restorationTextBoxes(written.map { it.block }), restorationOutlines)) { // KMK
                    restored.add(p)
                    continue
                }
                onModelFailed()
                // A block of an estimated colour destroys a drawing; when both erasers refuse on non-flat
                // artwork, keep the original untouched instead of painting a solid box (even beside a dark panel).
                keptOriginal.add(p)
                continue
            }
            // KMK <--
            fill.color = p.background
            // KMK -->
            // Flat bubble: paint over exactly the OCR outline of the text (turned with it), not the bubble.
            // The bubble border is spared where the grown outline reaches it.
            if (p.silhouette != null) {
                canvas.drawPath(p.silhouette, fill)
            } else if (!TextEraser.fillFlat(out, p.area, p.eraseOutline, p.background)) {
                if (!style.restoreBackground) {
                    canvas.drawPath(outlinePath(p.eraseOutline), fill)
                } else {
                    keptOriginal.add(p)
                }
            }
            // KMK <--
        }
        for (p in written) {
            if (p in keptOriginal) continue // KMK
            // KMK: text placed back on artwork always gets an outline to stay readable.
            var textStyle = if (p in restored) style.copy(strokeEnabled = true) else style
            // KMK -->
            // In automatic mode the translation copies the original lettering: colour, weight, outline, shadow.
            val ink = p.ink
            if (ink != null && style.textColor == TextColorMode.AUTO) {
                textStyle = textStyle.copy(
                    // Reuse only the inner ink colour; font weight, outline and shadow stay independent.
                    textColor = TextColorMode.CUSTOM,
                    customColor = ensureReadableInk(ink.color, p.background),
                )
            }
            // KMK <--
            // KMK -->
            val room = textAreas.getValue(p)
            onLayout(
                p.block.readingOrder,
                "#${p.block.readingOrder} box=${p.block.box.toShortString()} room=${room.toShortString()} " +
                    "size=${sizes.getValue(p).roundToInt()} em=${sourceEm(p.block).roundToInt()} " +
                    "bubble=${p.silhouette != null} restored=${p in restored} \"${p.block.original.take(24).replace('\n', ' ')}\"",
            )
            // KMK <--
            drawFitted(
                canvas, p.block.translated, textAreas.getValue(p), p.background, textStyle, targetLanguage, p.silhouette,
                sizes.getValue(p),
                p.rotationDegrees,
                sourceEm(p.block), // KMK
                inBalloon = p in inBalloon,
            )
        }
        return out
    }

    // KMK -->
    /** Run Ascent's original page-level erasure plan before the VCH fallback eraser. */
    private fun ascentErase(
        out: Bitmap,
        page: CaptionRegion.Page,
        texts: List<Prepared>,
        onArt: MutableSet<Prepared>,
    ): Set<Prepared> {
        val blocks = texts.map { p ->
            val box = p.block.box
            val balloon = CaptionRegion.balloonAt(page, box.toArea())
            // Chromium Lens already supplies word rectangles. Keep any word centered inside the block,
            // and include the full block box when word boxes only cover a fraction of it (so missing
            // glyphs like `碰` next to `一` or a second line like `生气` are never left behind).
            val matched = p.block.wordBoxes.filter { word ->
                val line = word.box
                line.centerX() in (box.left - LINE_SLACK)..(box.right + LINE_SLACK) &&
                    line.centerY() in (box.top - LINE_SLACK)..(box.bottom + LINE_SLACK)
            }
            val incompleteWords = if (matched.isEmpty()) {
                true
            } else {
                // Check both total covered word area and outer span so a missing middle glyph
                // (e.g. `的` between `假` and `!`) or clipped outer letters (e.g. `S`/`H` in `SQUELCH`)
                // trigger a single unified erase over the full block box instead of smearing partial
                // child boxes first and re-erasing over the damage.
                val boxArea = box.width().coerceAtLeast(1).toLong() * box.height().coerceAtLeast(1)
                val coveredArea = matched.sumOf { word ->
                    word.box.width().coerceAtLeast(1).toLong() * word.box.height().coerceAtLeast(1)
                }
                val unionLeft = matched.minOf { it.box.left }
                val unionTop = matched.minOf { it.box.top }
                val unionRight = matched.maxOf { it.box.right }
                val unionBottom = matched.maxOf { it.box.bottom }
                val edgeSlack = max(8, min(box.width(), box.height()) / 5)
                val missingEdge = unionLeft - box.left > edgeSlack ||
                    box.right - unionRight > edgeSlack ||
                    unionTop - box.top > edgeSlack ||
                    box.bottom - unionBottom > edgeSlack
                coveredArea < boxArea * 7 / 10 || missingEdge
            }
            val lines = if (incompleteWords) emptyList() else matched.map { it.box }
            val polygons = if (incompleteWords) {
                listOf(p.block.outline())
            } else {
                matched.map { it.corners.takeIf { c -> c.size == 8 } ?: emptyList() }
            }
            AscentErasePlan.Block(
                box = box.toEraseBox(),
                lines = lines.map { it.toEraseBox() },
                paper = balloon?.ground ?: p.background,
                vertical = p.block.verticalSource,
                onArt = balloon == null && !TextEraser.isUniformFlat(out, p.area, p.background),
                balloon = balloon?.bounds,
                runs = balloon?.runs().orEmpty(),
                polygons = polygons,
            )
        }
        val erased = AscentErasePlan.erase(BitmapCanvas(out), blocks)
        return texts.indices.filter { erased[it] }.mapTo(HashSet()) { index ->
            texts[index].also { if (blocks[index].onArt) onArt.add(it) }
        }
    }

    private fun Rect.toEraseBox() = BalloonField.Box(left, top, right, bottom)

    private class BitmapCanvas(private val bitmap: Bitmap) : AscentInpainter.Canvas {
        override val width: Int get() = bitmap.width
        override val height: Int get() = bitmap.height
        override fun pixel(x: Int, y: Int): Int = bitmap.getPixel(x, y)

        override fun read(box: BalloonField.Box): IntArray {
            val pixels = IntArray(box.width * box.height)
            bitmap.getPixels(pixels, 0, box.width, box.left, box.top, box.width, box.height)
            return pixels
        }

        override fun write(box: BalloonField.Box, pixels: IntArray) {
            bitmap.setPixels(pixels, 0, box.width, box.left, box.top, box.width, box.height)
        }
    }
    // KMK <--

    /** Original OCR geometry for inpainting; deliberately independent of fitted translation boxes. */
    internal fun restorationTextBoxes(blocks: List<TranslatedBlock>): List<Rect> =
        blocks.sortedBy { it.readingOrder }.map { Rect(it.box) }

    private class Prepared(
        val block: TranslatedBlock,
        val area: Rect,
        val background: Int,
        val silhouette: Path?,
        // KMK -->
        val ink: Ink? = null,
        val rotationDegrees: Float = 0f,
        /** OCR outline grown by the erase margin; the only shape that is erased. */
        val eraseOutline: List<Float> = emptyList(),
        // KMK <--
    )

    // KMK -->
    /** The OCR outline of [block] grown by [margin] pixels in its own reading frame. */
    internal fun eraseOutline(block: TranslatedBlock, margin: Int): List<Float> =
        TextGeometry.orientedBounds(block.outline(), block.angle, margin.toFloat())

    internal fun outlinePath(corners: List<Float>): Path = Path().apply {
        moveTo(corners[0], corners[1])
        lineTo(corners[2], corners[3])
        lineTo(corners[4], corners[5])
        lineTo(corners[6], corners[7])
        close()
    }
    // KMK <--

    // KMK -->
    /** The only source property retained: a representative colour from solid glyph pixels. */
    internal class Ink(val color: Int)

    private fun channelRed(color: Int) = (color ushr 16) and 0xFF
    private fun channelGreen(color: Int) = (color ushr 8) and 0xFF
    private fun channelBlue(color: Int) = color and 0xFF

    private fun colourGap(a: Int, b: Int) =
        abs(channelRed(a) - channelRed(b)) +
            abs(channelGreen(a) - channelGreen(b)) +
            abs(channelBlue(a) - channelBlue(b))

    /** Android Bitmap adapter; the sampling algorithm below is pure JVM code and directly testable. */
    internal fun sampleInk(bitmap: Bitmap, area: Rect, background: Int): Ink? {
        val box = Rect(area)
        if (!box.intersect(0, 0, bitmap.width, bitmap.height)) return null
        val pixels = IntArray(box.width() * box.height())
        bitmap.getPixels(pixels, 0, box.width(), box.left, box.top, box.width(), box.height())
        return sampleInkPixels(pixels, box.width(), box.height(), background)?.let(::Ink)
    }

    /** Selects representative solid glyph colour from a row-major ARGB pixel buffer. */
    internal fun sampleInkPixels(pixels: IntArray, width: Int, height: Int, background: Int): Int? {
        if (width < 4 || height < 4 || pixels.size < width * height) return null
        val step = max(1, max(width, height) / INK_GRID)
        val gw = width / step
        val gh = height / step
        if (gw < 4 || gh < 4) return null
        val colors = IntArray(gw * gh)
        val gaps = IntArray(gw * gh)
        val mask = BooleanArray(gw * gh)
        val candidates = ArrayList<Int>()
        for (y in 0 until gh) {
            for (x in 0 until gw) {
                val i = y * gw + x
                val c = pixels[y * step * width + x * step]
                colors[i] = c
                gaps[i] = colourGap(c, background)
                if (gaps[i] >= INK_DISTANCE) {
                    mask[i] = true
                    candidates += i
                }
            }
        }
        if (candidates.size < MIN_INK_SAMPLES) return null
        val neighbours = IntArray(gw * gh)
        for (i in candidates) {
            val x = i % gw
            val y = i / gw
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx in 0 until gw && ny in 0 until gh && mask[ny * gw + nx]) neighbours[i]++
                }
            }
        }
        val core = candidates.filter { neighbours[it] >= 6 }
        val selected = when {
            core.size >= MIN_INK_SAMPLES -> core
            candidates.count { neighbours[it] >= 4 } >= MIN_INK_SAMPLES -> candidates.filter { neighbours[it] >= 4 }
            else -> candidates.sortedByDescending { gaps[it] }.take(max(MIN_INK_SAMPLES, candidates.size / 5))
        }
        fun median(channel: (Int) -> Int): Int {
            val values = selected.map { channel(colors[it]) }.sorted()
            return values[values.size / 2]
        }
        return (0xFF shl 24) or (median(::channelRed) shl 16) or
            (median(::channelGreen) shl 8) or median(::channelBlue)
    }
    // KMK <--

    // Expand each OCR box by a bounded margin to cover glyph edges during replacement.
    // Cover only the OCR-reported text region, with an approximately 1 mm safety margin.
    // The source page is a raster without reliable DPI metadata, so 180 px/in is used as
    // a conservative manga-page reference (25.4 mm/in). The margin is clamped for small
    // and very large scans. No speech-bubble expansion or guessed region is performed.
    internal fun expandOcrBoxes(
        bitmap: Bitmap,
        blocks: List<TranslatedBlock>,
    ): List<TranslatedBlock> {
        val marginPx = (min(bitmap.width, bitmap.height) * 0.006f).roundToInt().coerceIn(6, 32)
        return blocks.sortedBy { it.readingOrder }.map { block ->
            val area = Rect(block.box).apply { inset(-marginPx, -marginPx) }.apply {
                left = left.coerceIn(0, bitmap.width)
                top = top.coerceIn(0, bitmap.height)
                right = right.coerceIn(0, bitmap.width)
                bottom = bottom.coerceIn(0, bitmap.height)
            }
            TranslatedBlock(
                box = area,
                original = block.original,
                translated = block.translated,
                id = block.id,
                readingOrder = block.readingOrder,
                verticalSource = block.verticalSource,
            )
        }
    }

    /** Median colour of a thin ring just outside [area]: bubble interior is usually flat white or tinted. */
    internal fun sampleBackground(bitmap: Bitmap, area: Rect): Int {
        val reds = ArrayList<Int>()
        val greens = ArrayList<Int>()
        val blues = ArrayList<Int>()
        val step = max(1, max(area.width(), area.height()) / 60)
        fun take(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= bitmap.width || y >= bitmap.height) return
            val c = bitmap.getPixel(x, y)
            reds.add(Color.red(c))
            greens.add(Color.green(c))
            blues.add(Color.blue(c))
        }
        val ring = 3
        var x = area.left
        while (x < area.right) {
            take(x, area.top - ring)
            take(x, area.bottom + ring - 1)
            x += step
        }
        var y = area.top
        while (y < area.bottom) {
            take(area.left - ring, y)
            take(area.right + ring - 1, y)
            y += step
        }
        if (reds.isEmpty()) return Color.WHITE
        reds.sort()
        greens.sort()
        blues.sort()
        val m = reds.size / 2
        return Color.rgb(reds[m], greens[m], blues[m])
    }

    /** Median colour sampled just inside the detected balloon boundary, not outside it. */
    private fun sampleBubbleFill(bitmap: Bitmap, area: Rect): Int {
        val insetX = max(2, area.width() / 12)
        val insetY = max(2, area.height() / 12)
        val inner = Rect(area).apply {
            inset(min(insetX, max(0, width() / 3)), min(insetY, max(0, height() / 3)))
        }
        val reds = ArrayList<Int>()
        val greens = ArrayList<Int>()
        val blues = ArrayList<Int>()
        val step = max(1, max(inner.width(), inner.height()) / 80)
        fun add(x: Int, y: Int) {
            if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) return
            val pixel = bitmap.getPixel(x, y)
            reds += Color.red(pixel)
            greens += Color.green(pixel)
            blues += Color.blue(pixel)
        }
        var x = inner.left
        while (x < inner.right) {
            add(x, inner.top)
            add(x, inner.bottom - 1)
            x += step
        }
        var y = inner.top
        while (y < inner.bottom) {
            add(inner.left, y)
            add(inner.right - 1, y)
            y += step
        }
        if (reds.isEmpty()) return Color.WHITE
        reds.sort()
        greens.sort()
        blues.sort()
        val middle = reds.size / 2
        return Color.rgb(reds[middle], greens[middle], blues[middle])
    }

    private fun luminance(color: Int): Double =
        0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)

    private fun linearChannel(value: Int): Double {
        val channel = value / 255.0
        return if (channel <= 0.04045) channel / 12.92 else Math.pow((channel + 0.055) / 1.055, 2.4)
    }

    private fun relativeLuminance(color: Int): Double =
        0.2126 * linearChannel(Color.red(color)) +
            0.7152 * linearChannel(Color.green(color)) +
            0.0722 * linearChannel(Color.blue(color))

    private fun contrastRatio(foreground: Int, background: Int): Double {
        val a = relativeLuminance(foreground)
        val b = relativeLuminance(background)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    private fun rgbToHsl(color: Int): FloatArray {
        val red = Color.red(color) / 255f
        val green = Color.green(color) / 255f
        val blue = Color.blue(color) / 255f
        val maximum = max(red, max(green, blue))
        val minimum = min(red, min(green, blue))
        val delta = maximum - minimum
        val lightness = (maximum + minimum) / 2f
        val saturation = if (delta == 0f) 0f else delta / (1f - abs(2f * lightness - 1f))
        val hue = when {
            delta == 0f -> 0f
            maximum == red -> 60f * (((green - blue) / delta) % 6f)
            maximum == green -> 60f * ((blue - red) / delta + 2f)
            else -> 60f * ((red - green) / delta + 4f)
        }.let { if (it < 0f) it + 360f else it }
        return floatArrayOf(hue, saturation, lightness)
    }

    private fun hslToColor(hue: Float, saturation: Float, lightness: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val c = (1f - abs(2f * lightness - 1f)) * saturation
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = lightness - c / 2f
        val (red, green, blue) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color.rgb(
            ((red + m) * 255f).roundToInt().coerceIn(0, 255),
            ((green + m) * 255f).roundToInt().coerceIn(0, 255),
            ((blue + m) * 255f).roundToInt().coerceIn(0, 255),
        )
    }

    /** Adjust lightness in HSL so the source hue and saturation remain stable. */
    internal fun ensureReadableInk(color: Int, background: Int, minimumRatio: Double = 4.5): Int {
        val opaque = Color.rgb(Color.red(color), Color.green(color), Color.blue(color))
        val requiredRatio = minimumRatio.coerceIn(1.0, 21.0)
        if (contrastRatio(opaque, background) >= requiredRatio) return opaque

        val hsl = rgbToHsl(opaque)
        val targetLightness = if (
            contrastRatio(Color.BLACK, background) >= contrastRatio(Color.WHITE, background)
        ) {
            0f
        } else {
            1f
        }
        var low = 0f
        var high = 1f
        repeat(20) {
            val amount = (low + high) / 2f
            val candidateLightness = hsl[2] + (targetLightness - hsl[2]) * amount
            val candidate = hslToColor(hsl[0], hsl[1], candidateLightness)
            if (contrastRatio(candidate, background) >= requiredRatio) high = amount else low = amount
        }
        return hslToColor(hsl[0], hsl[1], hsl[2] + (targetLightness - hsl[2]) * high)
    }

    internal fun pickTextColor(background: Int, mode: TextColorMode): Int = when (mode) {
        TextColorMode.BLACK -> Color.BLACK
        TextColorMode.WHITE -> Color.WHITE
        TextColorMode.AUTO, TextColorMode.CUSTOM -> if (luminance(background) > 140) Color.BLACK else Color.WHITE
    }

    private val typefaces = java.util.concurrent.ConcurrentHashMap<String, Typeface>()

    private fun baseTypeface(style: RenderStyle, text: String): Typeface {
        val weight = effectiveFontWeight(text, style.weight)
        val custom = style.fontPath?.let { path ->
            val cacheKey = "$path|${style.fontKey}|$weight"
            typefaces[cacheKey] ?: runCatching {
                val file = java.io.File(path)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    Typeface.Builder(file)
                        .setWeight(weight)
                        .setItalic(false)
                        .build()
                } else {
                    Typeface.createFromFile(file)
                }
            }.getOrNull()?.also { typefaces[cacheKey] = it }
        } ?: Typeface.DEFAULT
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            Typeface.create(custom, weight, false)
        } else {
            Typeface.create(custom, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    /** Cap synthetic bolding for Arabic so joins and counters remain legible. */
    internal fun effectiveFontWeight(text: String, requestedWeight: Int): Int =
        if (text.any { isArabicChar(it.code) }) {
            requestedWeight.coerceIn(400, 600)
        } else {
            requestedWeight.coerceIn(100, 900)
        }

    // KMK -->
    /**
     * Total width of the outline stroke. The lettering is drawn over it, so only half shows: the widths are
     * twice what should be seen. Arabic stays narrower than Latin so joins and counters stay open.
     */
    internal fun effectiveStrokeWidth(text: String, textSize: Float, configuredWidth: Float): Float {
        return if (text.any { isArabicChar(it.code) }) {
            max(ARABIC_STROKE_MIN_PX, textSize * (configuredWidth * 2f).coerceIn(0.05f, 0.11f))
        } else {
            max(LATIN_STROKE_MIN_PX, textSize * (configuredWidth * 2.4f).coerceIn(0.07f, 0.14f))
        }
    }

    private const val ARABIC_STROKE_MIN_PX = 1.6f
    private const val LATIN_STROKE_MIN_PX = 2f
    // KMK <--

    // KMK -->
    /** Black around light lettering, white around dark lettering, custom text colours included. */
    internal fun outlineFor(textColor: Int): Int {
        val light = ((textColor shr 16) and 0xFF) * 299 + ((textColor shr 8) and 0xFF) * 587 + (textColor and 0xFF) * 114
        return if (light > 140_000) Color.BLACK else Color.WHITE
    }
    // KMK <--

    private fun withOpacity(color: Int, opacity: Float): Int =
        Color.argb((Color.alpha(color) * opacity.coerceIn(0f, 1f)).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    // KMK -->
    private fun fittedSize(text: String, area: Rect, style: RenderStyle, targetLanguage: String): Float {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = baseTypeface(style, text) }
        val width = max(1, area.width() - PADDING_PX)
        val height = max(1, area.height() - PADDING_PX)
        return max(fitTextSize(text, width, height, paint, style, targetLanguage), MIN_TEXT_PX)
    }

    /** The median fitted size of the page, never smaller than what stays readable at this page width. */
    internal fun commonTextSize(fitted: List<Float>, pageWidth: Int, targetLanguage: String = ""): Float {
        val median = fitted.sorted().getOrNull(fitted.size / 2) ?: MIN_TEXT_PX
        val share = if (isRtlTarget(targetLanguage)) ARABIC_READABLE_SHARE else MIN_READABLE_SHARE // KMK
        return max(median, pageWidth * share)
    }

    // KMK -->
    /**
     * Every target follows the OCR angle of the source text, up to 60 degrees; right-to-left targets only
     * when the tilt is real (8 degrees or more), never the angle of the balloon.
     */
    internal fun outputRotation(targetLanguage: String, sourceRotation: Float, translated: String = ""): Float {
        val limited = sourceRotation.coerceIn(-MAX_TEXT_TILT, MAX_TEXT_TILT)
        // A slight slope of a right-to-left line is measurement noise; a real tilt is followed up to the limit.
        if (isRtlTarget(targetLanguage, translated) && abs(limited) < RTL_MIN_TILT) return 0f
        // The new text follows 93% of the source slope, never the full angle.
        return limited * TILT_FOLLOW
    }

    internal const val TILT_FOLLOW = 0.93f

    internal const val MAX_TEXT_TILT = 60f
    private const val RTL_MIN_TILT = 8f

    internal fun isRtlTarget(targetLanguage: String, text: String = ""): Boolean =
        targetLanguage.substringBefore('-').substringBefore('_').lowercase() in RTL_LANGUAGES ||
            text.any { isArabicChar(it.code) }

    private val RTL_LANGUAGES = setOf("ar", "fa", "ur", "ps", "he", "iw", "yi", "sd", "ug", "ckb", "ku")
    // KMK <--

    /** Every block gets the common size, except real titles which are far larger than the rest. */
    internal fun unifiedTextSize(fitted: Float, common: Float): Float =
        if (fitted > common * TITLE_RATIO) fitted else common

    internal data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun overlaps(other: Area) = left < other.right && other.left < right && top < other.bottom && other.top < bottom
    }

    private fun Rect.toArea() = Area(left, top, right, bottom)

    /** Cuts overlapping drawing [areas] apart along the gap between the text [sources] they came from. */
    internal fun separateAreas(areas: List<Area>, sources: List<Area>): List<Area> {
        val result = areas.toMutableList()
        for (i in result.indices) {
            for (j in i + 1 until result.size) {
                if (!result[i].overlaps(result[j])) continue
                val a = sources[i]
                val b = sources[j]
                val gapX = max(a.left, b.left) - min(a.right, b.right)
                val gapY = max(a.top, b.top) - min(a.bottom, b.bottom)
                if (gapY >= gapX) {
                    val upper = if (a.top + a.bottom <= b.top + b.bottom) i else j
                    val lower = if (upper == i) j else i
                    val cut = (sources[upper].bottom + sources[lower].top) / 2
                    result[upper] = result[upper].copy(bottom = max(result[upper].top + 1, min(result[upper].bottom, cut)))
                    result[lower] = result[lower].copy(top = min(result[lower].bottom - 1, max(result[lower].top, cut)))
                } else {
                    val first = if (a.left + a.right <= b.left + b.right) i else j
                    val second = if (first == i) j else i
                    val cut = (sources[first].right + sources[second].left) / 2
                    result[first] = result[first].copy(right = max(result[first].left + 1, min(result[first].right, cut)))
                    result[second] = result[second].copy(left = min(result[second].right - 1, max(result[second].left, cut)))
                }
            }
        }
        return result
    }

    /** The place for the text, and whether it is the inside of a detected balloon or caption. */
    private fun room(
        page: CaptionRegion.Page,
        area: Area,
        textBox: Area,
        background: Int,
        vertical: Boolean,
        pageWidth: Int,
    ): Pair<Area, Boolean> {
        val found = CaptionRegion.room(page, area, background)
        if (found != null) {
            // Keep clear of the outline.
            val x = ((found.right - found.left) * BUBBLE_MARGIN / 2).roundToInt()
            val y = ((found.bottom - found.top) * BUBBLE_MARGIN / 2).roundToInt()
            val inner = Area(found.left + x, found.top + y, found.right - x, found.bottom - y)
            val enough = (inner.right - inner.left) >= (area.right - area.left) * 0.7f
            if (enough) return centred(inner, textBox) to true
        }
        return (if (vertical) widen(textBox, pageWidth) else textBox) to false
    }

    /**
     * The part of [room] centred on the original text [box]. A bubble painted like the page around it lets the
     * measured room leak past a thin outline; centred and bounded by the text's own size, the translation stays
     * where the original was instead of moving above or beside its bubble.
     */
    internal fun centred(room: Area, box: Area): Area {
        val width = max(1, box.right - box.left)
        val height = max(1, box.bottom - box.top)
        val x = (box.left + box.right) / 2
        val y = (box.top + box.bottom) / 2
        val halfWidth = min(min(x - room.left, room.right - x), max(width * 8, height * 15 / 2) / 10)
        val halfHeight = min(min(y - room.top, room.bottom - y), max(height * 5 / 4, width / 2))
        val wide = max(halfWidth, width / 2)
        val tall = max(halfHeight, height / 2)
        return Area(x - wide, y - tall, x + wide, y + tall)
    }

    /** Without a caption around it, a narrow column is widened about its centre. */
    internal fun widen(box: Area, pageWidth: Int): Area {
        val width = box.right - box.left
        val wanted = min(pageWidth, max(width, min(width * 3, box.bottom - box.top)))
        val left = ((box.left + box.right - wanted) / 2).coerceIn(0, pageWidth - wanted)
        return box.copy(left = left, right = left + wanted)
    }

    // KMK <--

    /** Whether a line of text remains inside its target box after matching the source slope. */
    internal fun rotatedBoundsFit(
        boxWidth: Float,
        boxHeight: Float,
        textWidth: Float,
        textHeight: Float,
        rotationDegrees: Float,
    ): Boolean {
        val radians = kotlin.math.abs(rotationDegrees) * kotlin.math.PI / 180.0
        val cosine = kotlin.math.cos(radians)
        val sine = kotlin.math.sin(radians)
        val projectedWidth = textWidth * cosine + textHeight * sine
        val projectedHeight = textWidth * sine + textHeight * cosine
        return projectedWidth <= boxWidth + 0.5f && projectedHeight <= boxHeight + 0.5f
    }

    private fun drawFitted(
        canvas: Canvas,
        text: String,
        area: Rect,
        background: Int,
        style: RenderStyle,
        targetLanguage: String,
        silhouette: Path?,
        size: Float,
        rotationDegrees: Float = 0f,
        sourceEm: Float = 0f, // KMK
        inBalloon: Boolean = false,
    ) {
        // KMK -->
        val rtl = isRtlTarget(targetLanguage, text)
        var inner = Rect(area).apply { inset(PADDING_PX / 2, PADDING_PX / 2) }
        var width = max(1, inner.width())
        var height = max(1, inner.height())
        // KMK <--
        val color = if (style.textColor == TextColorMode.CUSTOM) style.customColor else pickTextColor(background, style.textColor)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = baseTypeface(style, text)
            this.color = withOpacity(color, style.opacity)
            // KMK -->
            isLinearText = true
            isSubpixelText = true
            isDither = true
            // KMK <--
        }
        // KMK: chosen for the whole page, shrunk below only if it cannot fit. Arabic never goes under a
        // readable floor: the source size of the English text plays no part in it.
        // KMK: the floor follows the size of the text being replaced (a little larger, for clarity), so a
        // long translation shrinks to stay in its balloon instead of growing out of it.
        val readableFloor = if (rtl) arabicFloorFor(sourceEm, canvas.width) else MIN_TEXT_PX
        // KMK -->
        // Lettering outside a bubble (sound effects, titles, labels) never comes out much larger than the
        // original, however much empty art surrounds it; text in a bubble may use the page-wide size.
        val ceiling = if (rtl && sourceEm > 0f) {
            max(readableFloor, sourceEm * (if (silhouette == null) FREE_TEXT_OVER_SOURCE else BUBBLE_TEXT_OVER_SOURCE))
        } else {
            Float.MAX_VALUE
        }
        paint.textSize = kotlin.math.min(max(size, readableFloor), ceiling)
        // KMK <--
        // KMK -->
        // A small shadow is a second, offset copy of the text (see below): a blurred shadow layer makes the CPU
        // canvas draw every glyph as a blurred path, which is much slower. Larger radii keep the soft blur.
        val hardShadow = style.shadowEnabled && max(1f, paint.textSize * style.shadowRadius) <= HARD_SHADOW_MAX_PX
        if (style.shadowEnabled && !hardShadow) {
            val radius = max(1f, paint.textSize * style.shadowRadius)
            paint.setShadowLayer(radius, radius / 2f, radius / 2f, withOpacity(style.shadowColor, style.opacity))
        }
        // KMK <--
        // The translation is fitted to the detected bubble itself, not to OCR's original
        // line box. Keep the layout within the bubble and reduce oversized text if needed.
        var layoutWidth = width // KMK
        var layout = buildLayout(text, paint, layoutWidth, style, targetLanguage)
        // KMK: also shrink while a single word is wider than the bubble.
        val longestWord = text.split(Regex("\\s+")).maxByOrNull { paint.measureText(it) }.orEmpty()
        fun rotatedLayoutFits(): Boolean {
            if (kotlin.math.abs(rotationDegrees) < 1f) return true
            val contentWidth = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) } ?: 0f
            return rotatedBoundsFit(width.toFloat(), height.toFloat(), contentWidth, layout.height.toFloat(), rotationDegrees)
        }
        // A slanted line needs a little more projected room than its unrotated line layout.
        // Shrink only as much as needed so matching the original angle does not clip glyphs.
        val minimumSize = readableFloor // KMK
        while ((layout.height > height || paint.measureText(longestWord) > width || !rotatedLayoutFits()) &&
            paint.textSize > minimumSize
        ) {
            paint.textSize = max(minimumSize, paint.textSize - 1f)
            layout = buildLayout(text, paint, layoutWidth, style, targetLanguage)
        }
        // KMK -->
        // At the readable floor the Arabic still does not fit the original place: the room grows around
        // the centre of the original text instead of the letters shrinking.
        if (rtl && silhouette != null && (layout.height > height || paint.measureText(longestWord) > width)) {
            // In a bubble the letters shrink a little first, so the text stays inside its outline.
            val bubbleMinimum = max(MIN_TEXT_PX + 2f, readableFloor * ARABIC_HARD_MIN_SHARE)
            while ((layout.height > height || paint.measureText(longestWord) > width) && paint.textSize > bubbleMinimum) {
                paint.textSize = max(bubbleMinimum, paint.textSize - 1f)
                layout = buildLayout(text, paint, layoutWidth, style, targetLanguage)
            }
        }
        // Inside a balloon the letters shrink; the room never grows past its outline.
        fun overflows() = layout.height > height || paint.measureText(longestWord) > width
        if (inBalloon) {
            while (overflows() && paint.textSize > MIN_TEXT_PX) {
                paint.textSize = max(MIN_TEXT_PX, paint.textSize - 1f)
                layout = buildLayout(text, paint, layoutWidth, style, targetLanguage)
            }
        }
        // Text on artwork (or too long even at the smallest size) may take a little more room.
        if (rtl && overflows()) {
            val grown = growAround(area, text, paint, style, targetLanguage, canvas.width, canvas.height)
            inner = Rect(grown).apply { inset(PADDING_PX / 2, PADDING_PX / 2) }
            width = max(1, inner.width())
            height = max(1, inner.height())
            layoutWidth = width
            layout = buildLayout(text, paint, layoutWidth, style, targetLanguage)
            // The room is capped to the balloon's neighbourhood: below the floor, shrink rather than leave it.
            val hardMinimum = max(MIN_TEXT_PX + 2f, readableFloor * ARABIC_HARD_MIN_SHARE)
            while ((layout.height > height || paint.measureText(longestWord) > width) && paint.textSize > hardMinimum) {
                paint.textSize = max(hardMinimum, paint.textSize - 1f)
                layout = buildLayout(text, paint, layoutWidth, style, targetLanguage)
            }
        }
        // KMK <--
        val left = inner.left.toFloat()
        val top = inner.centerY() - layout.height / 2f
        canvas.save()
        if (kotlin.math.abs(rotationDegrees) >= 1f) {
            // Rotate around [inner], the actual clipped placement rect, so a shifted/grown room
            // never swings translated lettering outside its own bubble.
            canvas.rotate(rotationDegrees, inner.exactCenterX(), inner.exactCenterY())
        }
        // KMK: a grown Arabic room is never clipped back to the smaller bubble outline.
        val grownRoom = inner.width() > area.width() || inner.height() > area.height()
        if (style.constrainTextToBubble && silhouette != null && !grownRoom) canvas.clipPath(silhouette) else canvas.clipRect(inner.left, inner.top, inner.right, inner.bottom)
        canvas.translate(left, top)
        // KMK -->
        if (hardShadow) {
            val offset = max(1f, paint.textSize * style.shadowRadius) / 2f
            val shadow = TextPaint(paint).apply { this.color = withOpacity(style.shadowColor, style.opacity) }
            canvas.save()
            canvas.translate(offset, offset)
            buildLayout(text, shadow, layoutWidth, style, targetLanguage).draw(canvas)
            canvas.restore()
        }
        // KMK <--
        if (style.strokeEnabled) {
            // Outline keeps the text readable when the erased bubble fill is imperfect.
            val strokeColor = style.strokeColor ?: outlineFor(color) // KMK
            val stroke = TextPaint(paint).apply {
                clearShadowLayer()
                this.style = Paint.Style.STROKE
                strokeJoin = Paint.Join.ROUND
                strokeWidth = effectiveStrokeWidth(text, paint.textSize, style.strokeWidth)
                this.color = withOpacity(strokeColor, style.opacity)
            }
            buildLayout(text, stroke, layoutWidth, style, targetLanguage).draw(canvas)
        }
        layout.draw(canvas)
        canvas.restore()
    }

    // KMK -->
    /**
     * About the size of the text a block replaces, from its box and character count (a Latin character is about
     * 0.7 em squared of box); 0 when it cannot be told.
     */
    internal fun sourceEm(block: TranslatedBlock): Float {
        val chars = block.original.count { !it.isWhitespace() }
        val area = block.box.width().toFloat() * block.box.height()
        if (chars < 3 || area <= 0f) return 0f
        return SOURCE_EM_FACTOR * kotlin.math.sqrt(area / chars)
    }

    /** A little above the original size, never above the page-wide readable floor nor below a legible 12 px. */
    internal fun arabicFloorFor(sourceEm: Float, pageWidth: Int): Float {
        val pageFloor = arabicReadableFloor(pageWidth)
        if (sourceEm <= 0f) return pageFloor
        return (sourceEm * ARABIC_OVER_SOURCE).coerceIn(ARABIC_LEGIBLE_PX, max(ARABIC_LEGIBLE_PX, pageFloor))
    }

    /** Smallest Arabic size that stays comfortable to read on a page [pageWidth] pixels wide. */
    internal fun arabicReadableFloor(pageWidth: Int): Float = max(ARABIC_MIN_PX, pageWidth * ARABIC_FLOOR_SHARE)

    /**
     * Widens (then heightens) [area] about its centre until [text] at the paint's size fits, staying on
     * the page. Used only when the readable Arabic size cannot fit the original place.
     */
    private fun growAround(
        area: Rect,
        text: String,
        paint: TextPaint,
        style: RenderStyle,
        targetLanguage: String,
        pageWidth: Int,
        pageHeight: Int,
    ): Rect {
        val longestWord = text.split(Regex("\\s+")).maxOfOrNull { paint.measureText(it) } ?: 0f
        // The room may grow only a little beyond the place of the original text, never across the page.
        val maxWidth = max(
            area.width(),
            min(min(pageWidth, (pageWidth * GROW_MAX_WIDTH_SHARE).roundToInt()), (area.width() * GROW_MAX_WIDTH_FACTOR).roundToInt()),
        )
        val minWidth = max(area.width(), (longestWord + PADDING_PX * 2).roundToInt()).coerceAtMost(maxWidth)
        var width = minWidth
        var layout = buildLayout(text, paint, max(1, width - PADDING_PX), style, targetLanguage)
        val steps = 12
        for (step in 1..steps) {
            if (layout.height + PADDING_PX <= max(area.height(), (width * 0.8f).roundToInt())) break
            width = minWidth + (maxWidth - minWidth) * step / steps
            layout = buildLayout(text, paint, max(1, width - PADDING_PX), style, targetLanguage)
        }
        val height = min(
            pageHeight,
            max(area.height(), min(layout.height + PADDING_PX * 2, (area.height() * GROW_MAX_HEIGHT_FACTOR).roundToInt())),
        )
        val left = (area.centerX() - width / 2).coerceIn(0, max(0, pageWidth - width))
        val top = (area.centerY() - height / 2).coerceIn(0, max(0, pageHeight - height))
        return Rect(left, top, min(pageWidth, left + width), min(pageHeight, top + height))
    }
    // KMK <--

    private fun isArabicChar(code: Int): Boolean =
        code in 0x0600..0x06FF || code in 0x0750..0x077F ||
            code in 0x08A0..0x08FF || code in 0xFB50..0xFDFF || code in 0xFE70..0xFEFF

    // KMK -->
    /** Extra space per line for fonts whose Arabic glyphs are taller than the line they declare. */
    private fun arabicLineExtra(paint: TextPaint): Float {
        val bounds = Rect()
        paint.getTextBounds(ARABIC_TALLEST, 0, ARABIC_TALLEST.length, bounds)
        val metrics = paint.fontMetrics
        return max(0f, bounds.height() - (metrics.descent - metrics.ascent))
    }

    private fun buildLayout(text: String, paint: TextPaint, width: Int, style: RenderStyle, targetLanguage: String): StaticLayout {
        val arabic = text.any { isArabicChar(it.code) }
        val extra = paint.textSize * style.lineHeightExtra + if (arabic) arabicLineExtra(paint) else 0f
        val spacing = if (arabic) max(1f, style.lineSpacing) else style.lineSpacing
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            // Output direction belongs to the TARGET language, never to the OCR source geometry.
            .setTextDirection(targetDirection(targetLanguage, text))
            .setAlignment(
                when (style.alignment) {
                    TextAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
                    TextAlign.START -> Layout.Alignment.ALIGN_NORMAL
                    TextAlign.END -> Layout.Alignment.ALIGN_OPPOSITE
                },
            )
            .setIncludePad(false)
            .setLineSpacing(extra, spacing)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) builder.setUseLineSpacingFromFallbacks(true)
        return builder.build()
    }
    // KMK <--

    /** Resolve paragraph direction from the translated language/text, independently of OCR source orientation. */
    private fun targetDirection(targetLanguage: String, text: String) = when (targetLanguage.substringBefore('-').lowercase()) {
        "ar", "fa", "ur", "ps", "he", "yi", "sd", "ug" -> TextDirectionHeuristics.FIRSTSTRONG_RTL
        "" -> if (text.any { isArabicChar(it.code) }) TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR
        else -> TextDirectionHeuristics.FIRSTSTRONG_LTR
    }

    /** Largest text size (px) for which [text] wrapped to [width] fits inside [height]. */
    internal fun fitTextSize(
        text: String,
        width: Int,
        height: Int,
        template: TextPaint,
        style: RenderStyle = RenderStyle(),
        targetLanguage: String = "",
    ): Float {
        var low = MIN_TEXT_PX
        var high = max(MIN_TEXT_PX, min(height.toFloat(), width.toFloat()))
        val paint = TextPaint(template)
        repeat(12) {
            val mid = (low + high) / 2f
            paint.textSize = mid
            val layout = buildLayout(text, paint, width, style, targetLanguage)
            if (layout.height <= height) low = mid else high = mid
        }
        return low
    }
}

/**
 * Finds the flat interior of a comic speech balloon around an OCR seed rectangle.
 * It follows local colour continuity until a high-contrast outline or artwork edge is reached.
 * The scan is bounded, so full-page backgrounds cannot swallow the entire page.
 */
internal object BubbleRegionDetector {
    internal data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun width(): Int = right - left
        fun height(): Int = bottom - top
        val isEmpty: Boolean get() = right <= left || bottom <= top
        fun contains(l: Int, t: Int, r: Int, b: Int): Boolean =
            left <= l && top <= t && right >= r && bottom >= b
    }
    internal enum class Rejection {
        TINY,
        NO_MAJORITY,
        NO_SEED,
        ESCAPED,
        MISSES_TEXT,
        TOO_SMALL,
        TOO_BIG,
        SPARSE,
    }

    internal data class Detection(
        val bounds: Bounds,
        val inscribed: Bounds,
        val rejection: Rejection?,
        val fillRatio: Float,
        val textCoverage: Float,
        val reusedOwner: Boolean = false,
        /** 0 when no balloon; the same non-zero id for every OCR line that lies in one balloon. */
        val balloonId: Int = 0,
        /** 0..1: outline coverage, convexity and size of the balloon (see BalloonField). */
        val confidence: Float = 0f,
        /** The balloon's paper colour (opaque ARGB), 0 when no balloon. */
        val ground: Int = 0,
    )

    private const val DEFAULT_MAX_PIXELS = 2_000_000L
    private val sessions = java.util.WeakHashMap<Bitmap, Session>()

    /** One session per page bitmap, so pixel ownership persists across all OCR lines of that page. */
    fun session(bitmap: Bitmap, maxPixels: Long = DEFAULT_MAX_PIXELS): Session = synchronized(sessions) {
        sessions.getOrPut(bitmap) { Session(bitmap, maxPixels) }
    }

    /** The inscribed rectangle of the balloon around [textBox]; the text box itself when there is none. */
    fun detect(bitmap: Bitmap, textBox: Rect): Rect = session(bitmap).detect(textBox)

    class Session(bitmap: Bitmap, maxPixels: Long) {
        private val factor: Int
        private val engine: Engine

        init {
            val pixelCount = bitmap.width.toLong() * bitmap.height.toLong()
            val ratio = pixelCount.toDouble() / maxPixels.coerceAtLeast(1L).toDouble()
            factor = max(1, kotlin.math.ceil(kotlin.math.sqrt(ratio)).toInt())
            val width = max(1, bitmap.width / factor)
            val height = max(1, bitmap.height / factor)
            val thumbnail = if (width == bitmap.width && height == bitmap.height) {
                bitmap
            } else {
                Bitmap.createScaledBitmap(bitmap, width, height, true)
            }
            val pixels = IntArray(width * height)
            thumbnail.getPixels(pixels, 0, width, 0, 0, width, height)
            if (thumbnail !== bitmap) thumbnail.recycle()
            engine = Engine(pixels, width, height, factor, bitmap.width, bitmap.height)
        }

        fun detect(textBox: Rect): Rect {
            val inner = detectDetailed(textBox).inscribed
            return Rect(inner.left, inner.top, inner.right, inner.bottom)
        }

        fun detectDetailed(textBox: Rect): Detection =
            engine.detect(Bounds(textBox.left, textBox.top, textBox.right, textBox.bottom))
    }

    /** Pure pixel entry point used by regression tests; coordinates are already thumbnail pixels. */
    internal fun detectPixels(pixels: IntArray, width: Int, height: Int, textBox: Bounds): Detection =
        Engine(pixels, width, height, 1, width, height).detect(textBox)

    /** One BalloonField per page; every call is serialised because OCR slices arrive from several coroutines. */
    private class Engine(
        pixels: IntArray,
        private val width: Int,
        private val height: Int,
        private val factor: Int,
        private val originalWidth: Int,
        private val originalHeight: Int,
    ) {
        private val field: BalloonField? =
            BalloonField.create(pixels, width, height, factor, false, BalloonField.Profile.SHINOBU)

        @Synchronized
        fun detect(input: Bounds): Detection {
            val box = Bounds(
                input.left.coerceIn(0, originalWidth),
                input.top.coerceIn(0, originalHeight),
                input.right.coerceIn(0, originalWidth),
                input.bottom.coerceIn(0, originalHeight),
            )
            val field = field ?: return rejected(box, Rejection.TINY)
            val text = BalloonField.Box(box.left, box.top, box.right, box.bottom)
            // A text box that lands on pixels a balloon already owns gets that balloon without a new fill
            // (th3.a / th3.f).
            var balloon = field.lookup(text)
            var reused = balloon != null
            if (balloon == null) balloon = field.claim(text)
            if (balloon == null) {
                val reason = field.lastRefusal
                // A loose line joins the balloon that surrounds it (woh.O: a third of the line inside the balloon's
                // box, and the colour around it is the balloon's own paper colour).
                balloon = field.attach(text)
                reused = balloon != null
                if (balloon == null) {
                    return rejected(box, reason?.let { Rejection.valueOf(it.name) } ?: Rejection.NO_SEED)
                }
            }
            val frameArea = balloon.frame.width.toLong() * balloon.frame.height
            val fillRatio = if (frameArea > 0L) balloon.pixels.toFloat() / frameArea.toFloat() else 0f
            return Detection(
                bounds = clamp(balloon.bounds),
                inscribed = clamp(balloon.room),
                rejection = null,
                fillRatio = fillRatio,
                textCoverage = coverage(balloon, text),
                reusedOwner = reused,
                balloonId = balloon.id + 1,
                confidence = balloon.confidence,
                ground = balloon.ground,
            )
        }

        /** The share of the text box that lies inside the balloon, from a 25 x 13 grid. */
        private fun coverage(balloon: BalloonField.Balloon, text: BalloonField.Box): Float {
            var inside = 0
            var total = 0
            for (row in 0..12) {
                val y = (text.top + (text.height - 1).coerceAtLeast(0) * row / 12)
                for (column in 0..24) {
                    val x = (text.left + (text.width - 1).coerceAtLeast(0) * column / 24)
                    total++
                    if (balloon.contains(x, y)) inside++
                }
            }
            return if (total == 0) 0f else inside.toFloat() / total
        }

        private fun clamp(box: BalloonField.Box) = Bounds(
            box.left.coerceIn(0, originalWidth),
            box.top.coerceIn(0, originalHeight),
            box.right.coerceIn(0, originalWidth),
            box.bottom.coerceIn(0, originalHeight),
        )

        private fun rejected(box: Bounds, reason: Rejection) = Detection(box, box, reason, 0f, 0f)
    }
}

/** Scanline contour extraction: follows the actual fill boundary instead of imposing a
 * rounded rectangle. It supports curved, angular and jagged silhouettes within the
 * bounded region already found by BubbleRegionDetector. */
internal object BubbleSilhouetteDetector {
    fun detect(bitmap: Bitmap, area: Rect, fillColor: Int): Path? {
        if (area.width() < 8 || area.height() < 8) return null
        val path = Path()
        var validRows = 0
        val red = Color.red(fillColor)
        val green = Color.green(fillColor)
        val blue = Color.blue(fillColor)
        val tolerance = 58 * 58
        val leftBound = area.left.coerceAtLeast(0)
        val rightBound = area.right.coerceAtMost(bitmap.width)
        val topBound = area.top.coerceAtLeast(0)
        val bottomBound = area.bottom.coerceAtMost(bitmap.height)
        val spanWidth = rightBound - leftBound
        val spanHeight = bottomBound - topBound
        if (spanWidth <= 0 || spanHeight <= 0) return null
        val pixels = IntArray(spanWidth * spanHeight)
        bitmap.getPixels(pixels, 0, spanWidth, leftBound, topBound, spanWidth, spanHeight)
        for (y in topBound until bottomBound) {
            var left = -1
            var right = -1
            var count = 0
            for (x in leftBound until rightBound) {
                val pixel = pixels[(y - topBound) * spanWidth + (x - leftBound)]
                val dr = Color.red(pixel) - red
                val dg = Color.green(pixel) - green
                val db = Color.blue(pixel) - blue
                if (dr * dr + dg * dg + db * db <= tolerance) {
                    if (left < 0) left = x
                    right = x
                    count++
                }
            }
            if (left >= 0 && right - left >= 3 && count >= (area.width() * 0.16f).toInt().coerceAtLeast(3)) {
                path.addRect(
                    (left - 2).coerceAtLeast(leftBound).toFloat(),
                    (y - 1).coerceAtLeast(topBound).toFloat(),
                    (right + 3).coerceAtMost(rightBound).toFloat(),
                    (y + 2).coerceAtMost(bottomBound).toFloat(),
                    Path.Direction.CW,
                )
                validRows++
            }
        }
        return path.takeIf { validRows >= (area.height() * 0.45f).toInt() }
    }
}
