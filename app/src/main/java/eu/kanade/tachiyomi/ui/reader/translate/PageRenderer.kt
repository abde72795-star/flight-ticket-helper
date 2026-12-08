package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextDirectionHeuristics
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
    val inpaint: String = InpaintModel.OPENCV.id,
    /** KMK: the text copies the original lettering (colour, weight, outline), so heavier Arabic is allowed. */
    val matchOriginal: Boolean = false,
)

/**
 * Draws translated text over the original text regions of a page.
 * Draws in place when [render] receives a mutable ARGB_8888 bitmap (it never touches the original file).
 */
object PageRenderer {

    /** Part of the cache key, bump when the output of [render] changes. */
    const val VERSION = 25 // HSL ink correction preserves the source hue; invalidate older rendered pages

    private const val PADDING_PX = 4
    private const val MIN_TEXT_PX = 9f
    private const val MIN_MATCHED_WEIGHT = 700 // Never reproduce faint source lettering at a thin weight
    private const val MIN_READABLE_SHARE = 0.024f // KMK
    private const val TITLE_RATIO = 2.2f // KMK
    private const val BUBBLE_MARGIN = 0.08f // KMK
    private const val ARABIC_TALLEST = "أإلكىيجحعغ" // KMK
    private const val INK_DISTANCE = 120 // KMK
    private const val MIN_INK_SAMPLES = 8 // KMK
    private const val MIN_INK_CONTRAST = 90.0 // KMK
    private const val INK_GRID = 200 // KMK
    private const val SPLIT_DISTANCE = 110 // KMK
    private const val MIN_SPLIT_SHARE = 0.15f // KMK
    private const val SHADOW_OFFSET = 0.012f // KMK
    private const val OUTLINE_BASE = 0.06f // KMK

    fun render(source: Bitmap, blocks: List<TranslatedBlock>, style: RenderStyle, targetLanguage: String = "",
        modelErase: (Bitmap, Rect, List<Rect>) -> Boolean = { _, _, _ -> false },
        onOpenCv: (nanoseconds: Long) -> Unit = {},
        onModelFailed: () -> Unit = {},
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
        val prepared = expandOcrBoxes(out, blocks).map { block ->
            val area = block.box
            val background = sampleBackground(out, area)
            // KMK: look of the original lettering, read before the page is erased.
            Prepared(block, area, background, null, sampleInk(out, area, background))
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        // KMK -->
        // Sizes and bubble limits are worked out on the untouched page, before anything is erased.
        val written = prepared.filter { it.block.translated.isNotBlank() }
        // Text may use the inside of a flat bubble; on artwork it stays on the block it replaces.
        // Two texts found in one bubble must not both take the whole of it.
        // The room comes from the cleaned bubble around the text, never from the shape of the OCR lines.
        val page = if (written.isEmpty()) null else CaptionRegion.page(out)
        val separated = separateAreas(
            written.map { room(page!!, it.area.toArea(), it.background, it.block.verticalSource, out.width) },
            written.map { it.block.box.toArea() },
        )
        val textAreas = written.indices.associate {
            written[it] to Rect(separated[it].left, separated[it].top, separated[it].right, separated[it].bottom)
        }
        val fitted = written.map { fittedSize(it.block.translated, textAreas.getValue(it), style, targetLanguage) }
        val common = commonTextSize(fitted, out.width)
        val scale = style.fontScale.coerceIn(0.5f, 3f)
        // The reader's zoom applies on top; drawFitted wraps and then shrinks whatever would leave the bubble.
        val sizes = written.indices.associate { written[it] to unifiedTextSize(fitted[it], common) * scale }
        val restored = HashSet<Prepared>()
        // KMK <--
        for (p in prepared) {
            // Empty translations stay untouched; every recognized text category is eligible for translation.
            if (p.block.translated.isBlank()) continue
            // KMK -->
            if (style.restoreBackground && !TextEraser.isFlat(out, p.area, p.background)) {
                val useModel = style.inpaint != InpaintModel.OPENCV.id
                if (modelErase(out, p.area, written.map { it.area })) {
                    restored.add(p)
                    continue
                }
                if (useModel) onModelFailed()
                val started = System.nanoTime()
                if (TextEraser.erase(out, p.area)) {
                    onOpenCv(System.nanoTime() - started)
                    restored.add(p)
                    continue
                }
            }
            // KMK <--
            fill.color = p.background
            if (p.silhouette != null) canvas.drawPath(p.silhouette, fill) else {
                val radius = min(p.area.width(), p.area.height()) * 0.12f
                canvas.drawRoundRect(RectF(p.area), radius, radius, fill)
            }
        }
        for (p in written) {
            // KMK: text placed back on artwork always gets an outline to stay readable.
            var textStyle = if (p in restored) style.copy(strokeEnabled = true) else style
            // KMK -->
            // In automatic mode the translation copies the original lettering: colour, weight, outline, shadow.
            val ink = p.ink
            if (ink != null && style.textColor == TextColorMode.AUTO) {
                textStyle = textStyle.copy(
                    matchOriginal = true,
                    textColor = TextColorMode.CUSTOM,
                    customColor = ensureReadableInk(ink.color, p.background), // Preserve hue, but raise contrast when source ink is washed out
                    weight = max(style.weight.coerceIn(700, 800), MIN_MATCHED_WEIGHT), // Keep translated lettering bold even when the source scan is faint
                    strokeEnabled = textStyle.strokeEnabled || ink.outline != null,
                    strokeColor = ink.outline ?: textStyle.strokeColor,
                    strokeWidth = if (ink.outline != null) ink.outlineWidth else textStyle.strokeWidth,
                    shadowEnabled = textStyle.shadowEnabled || ink.shadow,
                    shadowColor = if (ink.shadow) {
                        ((ink.outline ?: Color.BLACK) and 0xFFFFFF) or 0xA0000000.toInt()
                    } else {
                        textStyle.shadowColor
                    },
                )
            }
            // KMK <--
            drawFitted(
                canvas, p.block.translated, textAreas.getValue(p), p.background, textStyle, targetLanguage, p.silhouette,
                sizes.getValue(p),
            )
        }
        return out
    }

    private class Prepared(
        val block: TranslatedBlock,
        val area: Rect,
        val background: Int,
        val silhouette: Path?,
        // KMK -->
        val ink: Ink? = null,
        // KMK <--
    )

    // KMK -->
    /**
     * Look of the lettering that was on the page before it was replaced: fill colour, rough weight,
     * outline colour and width when the letters have one, and whether they cast a shadow (3D or offset look).
     */
    internal class Ink(
        val color: Int,
        val weight: Int,
        val outline: Int? = null,
        val outlineWidth: Float = 0.11f,
        val shadow: Boolean = false,
    )

    private fun colourGap(a: Int, b: Int) =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

    /**
     * Reads the lettering inside [area]: the pixels that differ most from [background] are ink. When they fall
     * into two distinct colours the one along the outer edge is the outline and the other the fill; an offset
     * between the two means a shadow. The weight follows how much of the block the strokes cover. Null when
     * there is too little text or it barely differs from the background, so the usual black/white choice applies.
     */
    internal fun sampleInk(bitmap: Bitmap, area: Rect, background: Int): Ink? {
        val box = Rect(area)
        if (!box.intersect(0, 0, bitmap.width, bitmap.height)) return null
        val step = max(1, max(box.width(), box.height()) / INK_GRID)
        val gw = box.width() / step
        val gh = box.height() / step
        if (gw < 4 || gh < 4) return null
        val pixels = IntArray(box.width() * box.height())
        bitmap.getPixels(pixels, 0, box.width(), box.left, box.top, box.width(), box.height())
        val colors = IntArray(gw * gh)
        val gaps = IntArray(gw * gh)
        val ink = BooleanArray(gw * gh)
        var inkCount = 0
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                val c = pixels[gy * step * box.width() + gx * step]
                val i = gy * gw + gx
                colors[i] = c
                gaps[i] = colourGap(c, background)
                if (gaps[i] >= INK_DISTANCE) {
                    ink[i] = true
                    inkCount++
                }
            }
        }
        if (inkCount < MIN_INK_SAMPLES) return null
        val weight = when {
            inkCount.toFloat() / (gw * gh) < 0.10f -> 500
            inkCount.toFloat() / (gw * gh) < 0.18f -> 600
            else -> 700
        }

        // Two colours: seed with the strongest ink pixel and the ink pixel farthest from it, then refine.
        val inkIndexes = ink.indices.filter { ink[it] }
        var c1 = colors[inkIndexes.maxByOrNull { gaps[it] }!!]
        var c2 = colors[inkIndexes.maxByOrNull { colourGap(colors[it], c1) }!!]
        val group = IntArray(gw * gh)
        repeat(4) {
            val sums = Array(2) { LongArray(4) }
            for (i in inkIndexes) {
                val g = if (colourGap(colors[i], c1) <= colourGap(colors[i], c2)) 0 else 1
                group[i] = g
                sums[g][0] += Color.red(colors[i]).toLong()
                sums[g][1] += Color.green(colors[i]).toLong()
                sums[g][2] += Color.blue(colors[i]).toLong()
                sums[g][3]++
            }
            fun mean(g: Int, fallback: Int) = if (sums[g][3] == 0L) fallback else Color.rgb(
                (sums[g][0] / sums[g][3]).toInt(), (sums[g][1] / sums[g][3]).toInt(), (sums[g][2] / sums[g][3]).toInt(),
            )
            c1 = mean(0, c1)
            c2 = mean(1, c2)
        }
        val count = IntArray(2)
        val edges = IntArray(2)
        val sumX = DoubleArray(2)
        val sumY = DoubleArray(2)
        fun isInk(x: Int, y: Int) = x in 0 until gw && y in 0 until gh && ink[y * gw + x]
        for (i in inkIndexes) {
            val g = group[i]
            val x = i % gw
            val y = i / gw
            count[g]++
            sumX[g] += x
            sumY[g] += y
            if (!isInk(x - 1, y) || !isInk(x + 1, y) || !isInk(x, y - 1) || !isInk(x, y + 1)) edges[g]++
        }
        val separate = colourGap(c1, c2) >= SPLIT_DISTANCE && min(count[0], count[1]) >= inkCount * MIN_SPLIT_SHARE
        if (!separate) {
            val core = inkIndexes.sortedByDescending { gaps[it] }.take(max(MIN_INK_SAMPLES, inkCount / 4)) // KMK: the strongest quarter, so edge blending does not wash the colour out
            val reds = core.map { Color.red(colors[it]) }.sorted()
            val greens = core.map { Color.green(colors[it]) }.sorted()
            val blues = core.map { Color.blue(colors[it]) }.sorted()
            val color = Color.rgb(reds[reds.size / 2], greens[greens.size / 2], blues[blues.size / 2])
            // The colour must stand out from the bubble or the text would vanish.
            if (abs(luminance(color) - luminance(background)) < MIN_INK_CONTRAST) return null
            return Ink(color, weight)
        }
        val outlineGroup = if (edges[0].toFloat() / count[0] >= edges[1].toFloat() / count[1]) 0 else 1
        val fillGroup = 1 - outlineGroup
        val fill = if (fillGroup == 0) c1 else c2
        val outline = if (outlineGroup == 0) c1 else c2
        val outlineShare = count[outlineGroup].toFloat() / inkCount
        // Centres of the two colours apart from each other: the second colour is a shadow, not a ring.
        val offset = kotlin.math.hypot(
            sumX[0] / count[0] - sumX[1] / count[1],
            sumY[0] / count[0] - sumY[1] / count[1],
        ) * step
        val shadow = offset > max(box.width(), box.height()) * SHADOW_OFFSET
        return Ink(fill, weight, outline, (OUTLINE_BASE + outlineShare * 0.2f).coerceIn(0.07f, 0.16f), shadow)
    }
    // KMK <--

    /**
     * Expand each OCR box by a bounded margin to cover the glyph edges during replacement.
     */
    /**
     * Cover only the OCR-reported text region, with an approximately 1 mm safety margin.
     * The source page is a raster without reliable DPI metadata, so 180 px/in is used as
     * a conservative manga-page reference (25.4 mm/in). The margin is clamped for small
     * and very large scans. No speech-bubble expansion or guessed region is performed.
     */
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
        reds.sort(); greens.sort(); blues.sort()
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
        ) 0f else 1f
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
        val weight = effectiveFontWeight(text, style.weight, style.matchOriginal) // KMK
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
    internal fun effectiveFontWeight(text: String, requestedWeight: Int, heavy: Boolean = false): Int =
        // KMK: when copying heavy lettering from the page, Arabic may go up to bold
        if (text.any { isArabicChar(it.code) }) requestedWeight.coerceIn(400, if (heavy) 700 else 600)
        else requestedWeight.coerceIn(100, 900)

    /** Keep Arabic outlines proportional and prevent heavy joins at small sizes. */
    internal fun effectiveStrokeWidth(text: String, textSize: Float, configuredWidth: Float, wide: Boolean = false): Float {
        return if (text.any { isArabicChar(it.code) }) {
            // Keep Arabic joins and counters open: use a narrow outline, never a heavy halo.
            max(0.55f, textSize * configuredWidth.coerceIn(0.025f, if (wide) 0.065f else 0.05f))
        } else {
            max(0.8f, textSize * configuredWidth.coerceIn(0.035f, 0.055f))
        }
    }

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
    internal fun commonTextSize(fitted: List<Float>, pageWidth: Int): Float {
        val median = fitted.sorted().getOrNull(fitted.size / 2) ?: MIN_TEXT_PX
        return max(median, pageWidth * MIN_READABLE_SHARE)
    }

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

    private fun room(page: CaptionRegion.Page, box: Area, background: Int, vertical: Boolean, pageWidth: Int): Area {
        val found = CaptionRegion.room(page, box, background)
        if (found != null) {
            // Keep clear of the outline.
            val x = ((found.right - found.left) * BUBBLE_MARGIN / 2).roundToInt()
            val y = ((found.bottom - found.top) * BUBBLE_MARGIN / 2).roundToInt()
            val inner = Area(found.left + x, found.top + y, found.right - x, found.bottom - y)
            val enough = (inner.right - inner.left) >= (box.right - box.left) * 0.7f
            if (enough) return inner
        }
        return if (vertical) widen(box, pageWidth) else box
    }

    /** Without a caption around it, a narrow column is widened about its centre. */
    internal fun widen(box: Area, pageWidth: Int): Area {
        val width = box.right - box.left
        val wanted = min(pageWidth, max(width, min(width * 3, box.bottom - box.top)))
        val left = ((box.left + box.right - wanted) / 2).coerceIn(0, pageWidth - wanted)
        return box.copy(left = left, right = left + wanted)
    }

    // KMK <--

    private fun drawFitted(
        canvas: Canvas,
        text: String,
        area: Rect,
        background: Int,
        style: RenderStyle,
        targetLanguage: String,
        silhouette: Path?,
        size: Float,
    ) {
        val inner = Rect(area).apply { inset(PADDING_PX / 2, PADDING_PX / 2) }
        val width = max(1, inner.width())
        val height = max(1, inner.height())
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
        paint.textSize = size // KMK: chosen for the whole page, shrunk below only if it cannot fit
        if (style.shadowEnabled) {
            val radius = max(1f, paint.textSize * style.shadowRadius)
            paint.setShadowLayer(radius, radius / 2f, radius / 2f, withOpacity(style.shadowColor, style.opacity))
        }
        // The translation is fitted to the detected bubble itself, not to OCR's original
        // line box. Keep the layout within the bubble and reduce oversized text if needed.
        val layoutWidth = width
        var layout = buildLayout(text, paint, layoutWidth, style, targetLanguage)
        // KMK: also shrink while a single word is wider than the bubble.
        val longestWord = text.split(Regex("\\s+")).maxByOrNull { paint.measureText(it) }.orEmpty()
        while ((layout.height > height || paint.measureText(longestWord) > width) && paint.textSize > MIN_TEXT_PX) {
            paint.textSize = max(MIN_TEXT_PX, paint.textSize - 1f)
            layout = buildLayout(text, paint, layoutWidth, style, targetLanguage)
        }
        val left = inner.left.toFloat()
        val top = inner.centerY() - layout.height / 2f
        canvas.save()
        if (style.constrainTextToBubble && silhouette != null) canvas.clipPath(silhouette) else canvas.clipRect(inner.left, inner.top, inner.right, inner.bottom)
        canvas.translate(left, top)
        if (style.strokeEnabled) {
            // Outline keeps the text readable when the erased bubble fill is imperfect.
            val strokeColor = style.strokeColor ?: outlineFor(color) // KMK
            val stroke = TextPaint(paint).apply {
                clearShadowLayer()
                this.style = Paint.Style.STROKE
                strokeJoin = Paint.Join.ROUND
                strokeWidth = effectiveStrokeWidth(text, paint.textSize, style.strokeWidth, style.matchOriginal) // KMK
                this.color = withOpacity(strokeColor, style.opacity)
            }
            buildLayout(text, stroke, layoutWidth, style, targetLanguage).draw(canvas)
        }
        layout.draw(canvas)
        canvas.restore()
    }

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
    fun detect(bitmap: Bitmap, textBox: Rect): Rect {
        val seed = Rect(textBox).apply {
            left = left.coerceIn(0, bitmap.width)
            right = right.coerceIn(0, bitmap.width)
            top = top.coerceIn(0, bitmap.height)
            bottom = bottom.coerceIn(0, bitmap.height)
        }
        if (seed.width() < 2 || seed.height() < 2) return seed

        val background = PageRenderer.sampleBackground(bitmap, seed)
        // OCR boxes can be very narrow for vertical CJK text. Give the detector enough
        // room to reach the actual balloon edge, while still stopping at a detected
        // contrast boundary and keeping the search bounded on unframed artwork.
        val horizontalLimit = min(bitmap.width, max(seed.width() * 4, seed.width() + 56))
        val verticalLimit = min(bitmap.height, max(seed.height() * 4, seed.height() + 56))
        val xStep = max(1, seed.width() / 90)
        val yStep = max(1, seed.height() / 90)

        fun similar(x: Int, y: Int): Boolean {
            val pixel = bitmap.getPixel(x.coerceIn(0, bitmap.width - 1), y.coerceIn(0, bitmap.height - 1))
            val dr = Color.red(pixel) - Color.red(background)
            val dg = Color.green(pixel) - Color.green(background)
            val db = Color.blue(pixel) - Color.blue(background)
            return dr * dr + dg * dg + db * db <= 72 * 72
        }

        fun horizontalPass(x: Int): Boolean {
            var good = 0
            var total = 0
            for (i in 0..6) {
                val y = seed.top + seed.height() * (25 + i * 8) / 100
                if (similar(x, y)) good++
                total++
            }
            return good >= total - 2
        }

        fun verticalPass(y: Int): Boolean {
            var good = 0
            var total = 0
            for (i in 0..6) {
                val x = seed.left + seed.width() * (25 + i * 8) / 100
                if (similar(x, y)) good++
                total++
            }
            return good >= total - 2
        }

        var left = seed.left
        var right = seed.right - 1
        var top = seed.top
        var bottom = seed.bottom - 1
        var leftBoundaryFound = false
        var rightBoundaryFound = false
        var topBoundaryFound = false
        var bottomBoundaryFound = false
        var distance = 0
        while (left > 0 && distance < horizontalLimit) {
            val next = max(0, left - xStep)
            if (!horizontalPass(next)) {
                leftBoundaryFound = true
                break
            }
            left = next
            distance += xStep
        }
        distance = 0
        while (right < bitmap.width - 1 && distance < horizontalLimit) {
            val next = min(bitmap.width - 1, right + xStep)
            if (!horizontalPass(next)) {
                rightBoundaryFound = true
                break
            }
            right = next
            distance += xStep
        }
        distance = 0
        while (top > 0 && distance < verticalLimit) {
            val next = max(0, top - yStep)
            if (!verticalPass(next)) {
                topBoundaryFound = true
                break
            }
            top = next
            distance += yStep
        }
        distance = 0
        while (bottom < bitmap.height - 1 && distance < verticalLimit) {
            val next = min(bitmap.height - 1, bottom + yStep)
            if (!verticalPass(next)) {
                bottomBoundaryFound = true
                break
            }
            bottom = next
            distance += yStep
        }

        // Only expand along edges where an actual contrast boundary was encountered.
        // If the scan reaches its safety limit without finding an outline, keep the OCR edge:
        // expanding an unframed page background is what creates oversized replacement bubbles.
        val insetX = max(1, (right - left + 1) / 90)
        val insetY = max(1, (bottom - top + 1) / 90)
        val detectedLeft = if (leftBoundaryFound) (left + insetX).coerceAtLeast(0) else seed.left
        val detectedRight = if (rightBoundaryFound) (right + 1 - insetX).coerceAtMost(bitmap.width) else seed.right
        val detectedTop = if (topBoundaryFound) (top + insetY).coerceAtLeast(0) else seed.top
        val detectedBottom = if (bottomBoundaryFound) (bottom + 1 - insetY).coerceAtMost(bitmap.height) else seed.bottom
        return Rect(
            min(seed.left, detectedLeft),
            min(seed.top, detectedTop),
            max(seed.right, detectedRight),
            max(seed.bottom, detectedBottom),
        )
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
