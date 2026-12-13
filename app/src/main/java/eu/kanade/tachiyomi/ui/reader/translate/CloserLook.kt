package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Which lines ML Kit is unsure of, by language, as Ascent decides it. */
internal object UncertainTextDetector {
    /** Confidence under which a line of this script is doubted; Latin text is never doubted by confidence. */
    fun confidenceFloor(script: Script): Float = when (script) {
        Script.KOREAN -> 0.5f
        Script.JAPANESE -> 0.6f
        Script.CHINESE -> 0.7f
        else -> 0f
    }

    fun scriptOf(line: TextBlock, language: String): Script = when (language.substringBefore('-').substringBefore('_').lowercase()) {
        "ko" -> Script.KOREAN
        "ja" -> Script.JAPANESE
        "zh" -> Script.CHINESE
        else -> ScriptDetector.detect(line.text)
    }

    /** Why [line] is read again; empty means it stands. */
    fun reasons(line: TextBlock, language: String): List<String> {
        val text = line.text
        val floor = confidenceFloor(scriptOf(line, language))
        if (floor <= 0f || text.isBlank()) return emptyList()
        val reasons = ArrayList<String>()
        if (looksMisread(text)) reasons += "suspect marks"
        val confidence = line.confidence
        if (confidence == null || !confidence.isFinite() || confidence < floor) {
            reasons += "confidence ${confidence ?: "none"} under $floor"
        }
        return reasons
    }

    /** A 1, l, I or | right after a kana or kanji, with nothing readable after it, is a long-vowel mark misread. */
    fun looksMisread(text: String): Boolean {
        for (i in 1 until text.length) {
            if (text[i] !in "1lI|") continue
            val before = text[i - 1]
            if (!(ScriptVote.isKana(before) || ScriptVote.isHan(before)) || before in "ー・゛゜ヽヾゝゞ") continue
            var next = i + 1
            while (next < text.length && text[next] == ' ') next++
            if (next == text.length) return true
            val c = text[next]
            if (!c.isLetterOrDigit()) return true
        }
        return false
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

/** Cuts a doubtful line out of the untouched page, with room along the line and none beside its neighbours. */
internal object TextRegionExtractor {
    private const val TARGET_SIDE = 640f
    private const val MAX_ENLARGE = 3f

    /** Half a letter along the reading direction and 2 pixels across, so no stroke is clipped. */
    fun area(line: TextBlock, others: List<Rect>, pageWidth: Int, pageHeight: Int): Rect? {
        val box = line.box
        val vertical = line.verticalSource || box.height() > box.width() * 1.4f
        val room = ((if (vertical) box.width() else box.height()) * 0.5f).roundToInt()
        val grown = if (vertical) {
            Rect(box.left - 2, box.top - room, box.right + 2, box.bottom + room)
        } else {
            Rect(box.left - room, box.top - 2, box.right + room, box.bottom + 2)
        }
        trim(grown, box, vertical, others)
        grown.intersect(0, 0, pageWidth, pageHeight)
        return grown.takeIf { it.width() >= 4 && it.height() >= 4 }
    }

    /** Where another line stands on the same row (or column), the crop stops halfway through the gap. */
    private fun trim(grown: Rect, box: Rect, vertical: Boolean, others: List<Rect>) {
        val start = if (vertical) box.top else box.left
        val end = if (vertical) box.bottom else box.right
        val crossStart = if (vertical) box.left else box.top
        val crossEnd = if (vertical) box.right else box.bottom
        var lower = if (vertical) grown.top else grown.left
        var upper = if (vertical) grown.bottom else grown.right
        for (other in others) {
            if (other == box) continue
            val oStart = if (vertical) other.top else other.left
            val oEnd = if (vertical) other.bottom else other.right
            val oCrossStart = if (vertical) other.left else other.top
            val oCrossEnd = if (vertical) other.right else other.bottom
            val cross = min(oCrossEnd, crossEnd) - max(oCrossStart, crossStart)
            if (cross <= 0 || cross * 2 < max(oCrossEnd - oCrossStart, crossEnd - crossStart)) continue
            val along = (min(oEnd, end) - max(oStart, start)) * 2
            if (along > end - start || along > oEnd - oStart) continue
            if (oStart + oEnd < start + end) lower = max(lower, (oEnd + start) / 2) else upper = min(upper, (end + oStart + 1) / 2)
        }
        // A crop squeezed under half the line is no use: the line's own extent is kept.
        if (upper <= lower || (upper - lower) * 2 < end - start) {
            lower = start
            upper = end
        }
        if (vertical) {
            grown.top = lower
            grown.bottom = upper
        } else {
            grown.left = lower
            grown.right = upper
        }
    }

    fun extract(page: Bitmap, area: Rect, original: Rect, maxPixels: Long): TextCrop {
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
        return TextCrop(input, area.left, area.top, factor, Rect(original))
    }
}

internal enum class CloserLookDecision { KEPT, AGREED, TAKEN }

/** Whether PP-OCR's second reading is taken, as Ascent decides it. */
internal object OcrResultResolver {
    /** The second reading is taken only at this confidence. */
    const val TAKE_CONFIDENCE = 0.85f

    /** A lone letter must be this sure, and be kana, hangul or kanji. */
    const val LONE_LETTER_CONFIDENCE = 0.95f

    /** More than half of the letters must belong to the language's script. */
    fun fitsScript(text: String, script: Script): Boolean {
        var letters = 0
        var fitting = 0
        for (c in text) {
            if (!c.isLetter()) continue
            letters++
            val fits = when (script) {
                Script.KOREAN -> ScriptVote.isHangul(c)
                Script.JAPANESE -> ScriptVote.isKana(c) || ScriptVote.isHan(c)
                Script.CHINESE -> ScriptVote.isHan(c)
                Script.LATIN -> ScriptVote.isLatinLetter(c)
                else -> true
            }
            if (fits) fitting++
        }
        return letters > 0 && fitting * 2 > letters
    }

    private fun plain(text: String) = text.filterNot { it.isWhitespace() }

    fun decide(original: TextBlock, candidate: String?, confidence: Float, script: Script): CloserLookDecision {
        if (candidate.isNullOrBlank()) return CloserLookDecision.KEPT
        if (plain(candidate) == plain(original.text)) return CloserLookDecision.AGREED
        if (confidence < TAKE_CONFIDENCE || !fitsScript(candidate, script)) return CloserLookDecision.KEPT
        val letters = candidate.filter { it.isLetter() }
        if (letters.length < 2) {
            val lone = letters.firstOrNull() ?: return CloserLookDecision.KEPT
            val readable = ScriptVote.isKana(lone) || ScriptVote.isHangul(lone) || ScriptVote.isHan(lone)
            if (!readable || confidence < LONE_LETTER_CONFIDENCE) return CloserLookDecision.KEPT
        }
        return CloserLookDecision.TAKEN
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

/** Second look at the lines ML Kit is unsure of, with PP-OCR; the first reading stays on any failure. */
internal class CloserLook(
    private val primaryId: String,
    private val secondary: OcrEngine,
    private val language: String,
    private val maxPixels: Long,
    private val maxRegions: Int = MAX_REGIONS,
) {
    val entries = ArrayList<CloserLookEntry>()

    suspend fun refine(page: Bitmap, lines: List<TextBlock>, betweenRegions: suspend () -> Unit): List<TextBlock> {
        val doubtful = lines.mapNotNull { line ->
            UncertainTextDetector.reasons(line, language).takeIf { it.isNotEmpty() }?.let { line to it }
        }.take(maxRegions)
        if (doubtful.isEmpty()) return lines
        val boxes = lines.map { it.box }
        val result = lines.toMutableList()
        for ((index, item) in doubtful.withIndex()) {
            val (line, reasons) = item
            if (index > 0) betweenRegions()
            val started = SystemClock.elapsedRealtime()
            var crop: TextCrop? = null
            val entry: CloserLookEntry = try {
                val area = TextRegionExtractor.area(line, boxes, page.width, page.height) ?: continue
                crop = TextRegionExtractor.extract(page, area, line.box, maxPixels)
                val read = secondary.recognise(crop.bitmap, language)
                    .filter { it.text.isNotBlank() }
                    .map { crop.toPage(it) }
                val text = read.joinToString(" ") { it.text.trim() }
                val confidence = read.mapNotNull { it.confidence?.takeIf(Float::isFinite) }.minOrNull() ?: 0f
                val script = UncertainTextDetector.scriptOf(line, language)
                val decision = OcrResultResolver.decide(line, text, confidence, script)
                val at = result.indexOf(line)
                if (at >= 0) {
                    if (decision == CloserLookDecision.TAKEN) {
                        val union = Rect(read.first().box).apply { read.forEach { union(it.box) } }
                        val longer = text.filter { it.isLetterOrDigit() }.length > line.text.filter { it.isLetterOrDigit() }.length
                        result[at] = if (longer) {
                            line.copy(text = text, confidence = confidence, box = union, angle = read.first().angle, corners = read.first().corners)
                        } else {
                            line.copy(text = text, confidence = confidence)
                        }
                    } else if (decision == CloserLookDecision.AGREED) {
                        result[at] = line.copy(confidence = max(line.confidence ?: 0f, confidence))
                    }
                }
                CloserLookEntry(
                    primaryId, line.text, line.confidence, line.box, reasons, secondary.id,
                    text, confidence, decision, SystemClock.elapsedRealtime() - started,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failed(line, reasons, started)
            } catch (error: LinkageError) {
                failed(line, reasons, started)
            } finally {
                crop?.recycle()
            }
            entries += entry
        }
        return PaddleOcrMath.orderBlocks(result)
    }

    private fun failed(line: TextBlock, reasons: List<String>, started: Long) = CloserLookEntry(
        primaryId, line.text, line.confidence, line.box, reasons, secondary.id,
        null, null, CloserLookDecision.KEPT, SystemClock.elapsedRealtime() - started,
    )

    companion object {
        const val MAX_REGIONS = 12
    }
}
// KMK <--
