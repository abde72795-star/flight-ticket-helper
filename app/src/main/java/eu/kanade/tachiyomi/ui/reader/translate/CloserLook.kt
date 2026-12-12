package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

/** Why a line is read a second time. */
internal object UncertainTextDetector {
    /** Reasons the reading of [block] is doubtful; empty means it is good and is not read again. */
    fun reasons(block: TextBlock, confidenceThreshold: Float, others: List<TextBlock>): List<String> {
        val text = block.text.trim()
        val reasons = ArrayList<String>()
        if (text.isEmpty()) return listOf("empty")
        block.confidence?.takeIf { it.isFinite() && it < confidenceThreshold }?.let { reasons += "low confidence %.2f".format(it) }
        val visible = text.filterNot { it.isWhitespace() }
        if ('�' in text || text.any { it.isISOControl() }) reasons += "unreadable characters"
        val oddSymbols = visible.count { !it.isLetterOrDigit() && it !in ".,!?'\"-:;…()~" }
        if (visible.isNotEmpty() && oddSymbols * 100 / visible.length >= 25) reasons += "unexpected symbols"
        if (visible.length >= 4 && visible.toSet().size == 1) reasons += "repeated character"
        if (text.windowed(2).any { (it[0].isLetter() && it[1].isDigit()) || (it[0].isDigit() && it[1].isLetter()) } &&
            visible.count { it.isDigit() } * 3 < visible.length
        ) {
            reasons += "letters mixed with digits"
        }
        // A long box with very little text is probably a partial reading.
        val longSide = max(block.box.width(), block.box.height())
        val shortSide = max(1, min(block.box.width(), block.box.height()))
        if (visible.length <= 2 && longSide > shortSide * 3 && longSide > 60) reasons += "short text for its size"
        if (others.any { it !== block && Rect.intersects(it.box, block.box) && overlapRatio(it.box, block.box) > 0.5f }) {
            reasons += "overlaps another reading"
        }
        return reasons
    }

    private fun overlapRatio(a: Rect, b: Rect): Float {
        val w = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0)
        val h = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
        val smaller = min(a.width().toLong() * a.height(), b.width().toLong() * b.height()).coerceAtLeast(1)
        return w.toLong() * h / smaller.toFloat()
    }
}

/** A crop of the original page and how to bring its readings back to page coordinates. */
internal class TextCrop(val bitmap: Bitmap, val left: Int, val top: Int, val factor: Float, val original: Rect) {
    fun recycle() = bitmap.recycle()

    /** Page-space copy of a line read in this crop, using the shared affine coordinate mapper. */
    fun toPage(line: TextBlock): TextBlock {
        val transform = OcrCoordinateTransform.cropToOriginalPage(factor, left, top)
        val bounds = transform.mapBounds(line.box.left, line.box.top, line.box.right, line.box.bottom)
        val corners = if (line.corners.size == 8) transform.mapCorners(line.corners) else line.corners
        return line.copy(
            box = Rect(bounds[0], bounds[1], bounds[2], bounds[3]),
            corners = corners,
            angle = if (corners.size == 8) TextGeometry.angleOf(corners) else transform.mapAngle(line.angle),
        )
    }
}

/** Cuts a doubtful line out of the untouched page, with a margin so no stroke is clipped. */
internal object TextRegionExtractor {
    private const val TARGET_SIDE = 640f
    private const val MAX_ENLARGE = 3f

    fun extract(page: Bitmap, box: Rect, maxPixels: Long): TextCrop? {
        val margin = max(6, (min(box.width(), box.height()) * 0.35f).roundToInt())
        val area = Rect(
            (box.left - margin).coerceAtLeast(0),
            (box.top - margin).coerceAtLeast(0),
            (box.right + margin).coerceAtMost(page.width),
            (box.bottom + margin).coerceAtMost(page.height),
        )
        if (area.width() < 4 || area.height() < 4) return null
        val base = Bitmap.createBitmap(page, area.left, area.top, area.width(), area.height())
        val longest = max(area.width(), area.height()).toFloat()
        val budget = kotlin.math.sqrt(maxPixels.toDouble() / (area.width().toLong() * area.height())).toFloat()
        val factor = min(min(TARGET_SIDE / longest, MAX_ENLARGE), budget).coerceAtLeast(0.05f)
        val input = if (kotlin.math.abs(factor - 1f) > 0.01f) {
            Bitmap.createScaledBitmap(
                base,
                max(16, (area.width() * factor).roundToInt()),
                max(16, (area.height() * factor).roundToInt()),
                true,
            ).also { if (it !== base) base.recycle() }
        } else {
            base
        }
        return TextCrop(input, area.left, area.top, factor, Rect(box))
    }
}

internal enum class CloserLookDecision { ORIGINAL, REPLACED, REJECTED }

/** Weighted comparison of two readings of the same place. */
internal object OcrResultResolver {
    /** The second reading must beat the first by this much, or the first stays. */
    const val REPLACE_MARGIN = 0.08f

    fun score(lines: List<TextBlock>, language: String): Float {
        if (lines.isEmpty()) return 0f
        val text = lines.joinToString(" ") { it.text }.trim()
        val visible = text.filterNot { it.isWhitespace() }
        if (visible.isEmpty()) return 0f
        val confidence = lines.mapNotNull { it.confidence?.takeIf(Float::isFinite) }
            .takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0.5f
        val letters = visible.count { it.isLetter() }.toFloat() / visible.length
        val odd = visible.count { !it.isLetterOrDigit() && it !in ".,!?'\"-:;…()~" }.toFloat() / visible.length
        val unreadable = if ('�' in text) 1f else 0f
        val length = min(1f, visible.length / 12f)
        val script = ScriptDetector.detect(text)
        val fits = when {
            language == TranslationLanguages.AUTO -> 1f
            language == "ja" -> if (script == Script.JAPANESE || script == Script.CHINESE) 1f else 0f
            language == "zh" -> if (script == Script.CHINESE) 1f else 0f
            language == "ko" -> if (script == Script.KOREAN) 1f else 0f
            language == "ar" -> if (script == Script.ARABIC) 1f else 0f
            else -> if (script == Script.LATIN) 1f else 0f
        }
        return confidence * 0.40f + letters * 0.20f + length * 0.15f + fits * 0.15f - odd * 0.30f - unreadable * 0.5f
    }

    fun decide(original: List<TextBlock>, candidate: List<TextBlock>, language: String): CloserLookDecision {
        if (candidate.isEmpty()) return CloserLookDecision.REJECTED
        return if (score(candidate, language) >= score(original, language) + REPLACE_MARGIN) {
            CloserLookDecision.REPLACED
        } else {
            CloserLookDecision.REJECTED
        }
    }
}

/** One doubtful line and what happened to it, for the diagnostic report. */
internal data class CloserLookEntry(
    val primaryEngine: String,
    val originalText: String,
    val originalConfidence: Float?,
    val box: Rect,
    val reasons: List<String>,
    val secondaryEngine: String,
    val newText: String?,
    val newConfidence: Float?,
    val decision: CloserLookDecision,
    val ms: Long,
) {
    fun asReportLine(): String =
        "[$primaryEngine] \"$originalText\" conf=${originalConfidence ?: "-"} box=${box.flattenToString()} " +
            "why=${reasons.joinToString("+")} -> [$secondaryEngine] \"${newText ?: ""}\" " +
            "conf=${newConfidence ?: "-"} $decision ${ms}ms"
}

/** Second look at the doubtful lines only, with an independent engine; the first reading stays on any failure. */
internal class CloserLook(
    private val primaryId: String,
    private val secondary: OcrEngine,
    private val language: String,
    private val confidenceThreshold: Float,
    private val maxPixels: Long,
    private val maxRegions: Int = MAX_REGIONS,
) {
    val entries = ArrayList<CloserLookEntry>()

    suspend fun refine(page: Bitmap, lines: List<TextBlock>, betweenRegions: suspend () -> Unit): List<TextBlock> {
        val doubtful = lines.mapNotNull { line ->
            UncertainTextDetector.reasons(line, confidenceThreshold, lines).takeIf { it.isNotEmpty() }?.let { line to it }
        }.sortedBy { (line, _) -> line.confidence ?: 0f }.take(maxRegions)
        if (doubtful.isEmpty()) return lines
        val replaced = HashMap<TextBlock, List<TextBlock>>()
        for ((index, item) in doubtful.withIndex()) {
            val (line, reasons) = item
            if (index > 0) betweenRegions()
            val started = SystemClock.elapsedRealtime()
            var crop: TextCrop? = null
            try {
                crop = TextRegionExtractor.extract(page, line.box, maxPixels) ?: continue
                val read = secondary.recognise(crop.bitmap, language)
                    .filter { it.text.isNotBlank() }
                    .map { crop.toPage(it) }
                    // Only readings that belong to this place; neighbours are never duplicated.
                    .filter { line.box.contains(it.box.centerX(), it.box.centerY()) || Rect.intersects(line.box, it.box) }
                val decision = OcrResultResolver.decide(listOf(line), read, language)
                if (decision == CloserLookDecision.REPLACED) replaced[line] = read
                entries += CloserLookEntry(
                    primaryId, line.text, line.confidence, line.box, reasons, secondary.id,
                    read.joinToString(" ") { it.text }, read.mapNotNull { it.confidence }.takeIf { it.isNotEmpty() }?.average()?.toFloat(),
                    decision, SystemClock.elapsedRealtime() - started,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                entries += CloserLookEntry(
                    primaryId, line.text, line.confidence, line.box, reasons, secondary.id,
                    null, null, CloserLookDecision.ORIGINAL, SystemClock.elapsedRealtime() - started,
                )
            } catch (error: LinkageError) {
                entries += CloserLookEntry(
                    primaryId, line.text, line.confidence, line.box, reasons, secondary.id,
                    null, null, CloserLookDecision.ORIGINAL, SystemClock.elapsedRealtime() - started,
                )
            } finally {
                crop?.recycle()
            }
        }
        if (replaced.isEmpty()) return lines
        return PaddleOcrMath.orderBlocks(lines.flatMap { replaced[it] ?: listOf(it) })
    }

    companion object {
        const val MAX_REGIONS = 12
    }
}
// KMK <--
