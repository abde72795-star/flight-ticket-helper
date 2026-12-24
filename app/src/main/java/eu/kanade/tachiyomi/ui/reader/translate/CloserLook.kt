package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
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
    const val SHORT_LATIN_CONFIDENCE = 0.55f

    fun reasons(line: TextBlock, language: String): List<String> {
        val text = line.text
        if (text.isBlank()) return emptyList()
        val reasons = ArrayList<String>()
        val compact = text.filterNot(Char::isWhitespace)
        if (compact.length in 1..2 && compact.all(Char::isDigit)) {
            reasons += "short numeric lookalike"
        }
        val script = scriptOf(line, language)
        if (script == Script.LATIN) {
            val letters = text.count(Char::isLetter)
            val confidence = line.confidence
            val words = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            val hasStandaloneDialogueWord = words.any { word ->
                val token = word.trim { !it.isLetter() }
                token.equals("i", ignoreCase = true) ||
                    token.equals("a", ignoreCase = true) ||
                    token.equals("n", ignoreCase = true)
            }
            val shortWordOrPhrase = (letters in 2..12 && words.size == 1) ||
                (letters in 2..6 && words.size == 2 && hasStandaloneDialogueWord)
            if (shortWordOrPhrase &&
                (confidence == null || !confidence.isFinite() || confidence < SHORT_LATIN_CONFIDENCE)
            ) {
                reasons += "short Latin low confidence"
            }
            if (letters >= 3 && compact.any(Char::isDigit) &&
                confidence != null && confidence.isFinite() && confidence < 0.80f
            ) {
                reasons += "mixed Latin-digit lookalike"
            }
            return reasons
        }
        val floor = confidenceFloor(script)
        if (floor <= 0f) return reasons
        if (looksMisread(text)) reasons += "suspect marks"
        if (suspectBrackets(text)) reasons += "suspect brackets"
        val confidence = line.confidence
        if (confidence == null || !confidence.isFinite() || confidence < floor) {
            reasons += "confidence ${confidence ?: "none"} under $floor"
        }
        return reasons
    }

    /** A bracket pair whose content is only look-alike marks or stray symbols, which no speech holds. */
    fun suspectBrackets(text: String): Boolean {
        var from = 0
        while (true) {
            val open = text.indexOfAny(charArrayOf('(', '（'), from)
            if (open < 0) return false
            val close = text.indexOfAny(charArrayOf(')', '）'), open + 1)
            if (close < 0) return false
            val inside = text.substring(open + 1, close).filterNot { it.isWhitespace() }
            if (inside.isNotEmpty() && inside.all { it in "1lI|!/\\_~`" }) return true
            from = close + 1
        }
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

    /** A copy turned by minus [angle] degrees, so a tilted line lies level for the reader (Ascent's level look). */
    fun levelled(angle: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(-angle) }
        val bounds = RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()).also { matrix.mapRect(it) }
        val turned = Bitmap.createBitmap(
            ceil(bounds.width()).toInt().coerceAtLeast(1),
            ceil(bounds.height()).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        // The corners the turn uncovers take the colour of the crop's own corner, not black.
        val canvas = Canvas(turned)
        canvas.drawColor(bitmap.getPixel(0, 0))
        matrix.postTranslate(-bounds.left, -bounds.top)
        canvas.drawBitmap(bitmap, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        return turned
    }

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
    fun area(
        line: TextBlock,
        others: List<Rect>,
        pageWidth: Int,
        pageHeight: Int,
        expandShortLatin: Boolean = false,
    ): Rect? {
        val box = line.box
        val vertical = line.verticalSource || box.height() > box.width() * 1.4f
        val defaultRoom = ((if (vertical) box.width() else box.height()) * 0.5f).roundToInt()
        // A two-letter OCR fragment may be only the tail of a longer word ("TY" from "WHAT?!").
        // Read substantially more horizontal context, then let trim() stop at neighbouring lines.
        val room = if (expandShortLatin && !vertical) {
            max(defaultRoom, (box.width() * 1.25f).roundToInt())
        } else {
            defaultRoom
        }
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

internal enum class CloserLookDecision { KEPT, AGREED, TAKEN, DROPPED }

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

    /** Under this confidence a short word of mixed-up capitals is taken for marks, not lettering. */
    const val STRAY_CONFIDENCE = 0.35f

    /**
     * A short, unsure Latin reading such as "TBGSso": capitals and small letters thrown together. When the closer look
     * finds nothing there either it is dropped, so it cannot be glued onto the dialogue next to it.
     */
    fun isStrayMarks(line: TextBlock): Boolean {
        val confidence = line.confidence ?: return false
        if (!confidence.isFinite() || confidence >= STRAY_CONFIDENCE) return false
        val text = line.text.trim()
        if (isDigitNoise(text)) return true // KMK
        if (text.any { it.isWhitespace() } || text.length > 8) return false
        if (text.any { !ScriptVote.isLatinLetter(it) }) return false
        val upper = text.count { it.isUpperCase() }
        val lower = text.count { it.isLowerCase() }
        return lower > 0 && upper >= 2 && !(upper == 1 && text.first().isUpperCase())
    }

    // KMK -->
    /** "HESAEADG3": one unsure token of three or more letters with a digit among them is noise, not lettering. */
    fun isDigitNoise(text: String): Boolean {
        if (text.length !in DIGIT_NOISE_LENGTHS) return false
        if (text.any { !ScriptVote.isLatinLetter(it) && !it.isDigit() }) return false
        return text.count { it.isDigit() } in 1..2 && text.count(ScriptVote::isLatinLetter) >= 3
    }

    private val DIGIT_NOISE_LENGTHS = 4..12

    private const val TOP_DOMAINS = "com|net|org|co|io|me|cc|xyz|top|site|club|info|app|tv|to|ly|fm|vip"
    private val WEB_ADDRESS = Regex(
        "(https?://)?(www\\.)?[a-z0-9-]{2,}(\\.[a-z0-9-]{2,})*\\.($TOP_DOMAINS)(/\\S*)?",
        RegexOption.IGNORE_CASE,
    )

    /** A site watermark ("QIMANHWL.COM"): the whole line is one web address, no dialogue, and is left as it is. */
    fun isWebAddress(text: String): Boolean = text.trim().let { it.length <= 64 && WEB_ADDRESS.matches(it) }

    /** Whether [line] is unsure digit noise, which is dropped even when no second look was made. */
    fun isUnsureDigitNoise(line: TextBlock): Boolean {
        val confidence = line.confidence ?: return false
        return confidence.isFinite() && confidence < STRAY_CONFIDENCE && isDigitNoise(line.text.trim())
    }
    // KMK <--

    /** A Japanese second reading is also taken when it is clearly surer than the first and says nearly the same. */
    const val JAPANESE_GAIN = 0.15f
    const val JAPANESE_SURE = 0.65f
    const val SHORT_LATIN_RECOVERY_CONFIDENCE = 0.75f
    const val SHORT_LATIN_AGREEMENT_CONFIDENCE = 0.95f

    /** Share of the longer text that the two readings have in common, in order. */
    fun similarity(a: String, b: String): Float {
        val x = plain(a)
        val y = plain(b)
        if (x.isEmpty() || y.isEmpty()) return 0f
        var previous = IntArray(y.length + 1)
        for (i in 1..x.length) {
            val row = IntArray(y.length + 1)
            for (j in 1..y.length) {
                row[j] = if (x[i - 1] == y[j - 1]) previous[j - 1] + 1 else max(previous[j], row[j - 1])
            }
            previous = row
        }
        return previous[y.length].toFloat() / max(x.length, y.length)
    }

    fun decide(original: TextBlock, candidate: String?, confidence: Float, script: Script): CloserLookDecision {
        if (candidate.isNullOrBlank()) return CloserLookDecision.KEPT
        val originalConfidence = original.confidence
        val originalShortToken = original.text.trim().trim { !it.isLetter() }
        val weakUnknownShortLatin = script == Script.LATIN &&
            originalShortToken.length == 2 &&
            originalShortToken.all(Char::isLetter) &&
            (originalConfidence == null || !originalConfidence.isFinite() ||
                originalConfidence < UncertainTextDetector.SHORT_LATIN_CONFIDENCE) &&
            !LatinOcrFixer.isCommonTwoLetterWord(originalShortToken)
        if (plain(candidate) == plain(original.text)) {
            if (
                weakUnknownShortLatin &&
                (!confidence.isFinite() || confidence < SHORT_LATIN_AGREEMENT_CONFIDENCE)
            ) return CloserLookDecision.KEPT
            return CloserLookDecision.AGREED
        }
        if (!fitsScript(candidate, script)) return CloserLookDecision.KEPT
        val recoverWeakShortLatin = script == Script.LATIN &&
            original.text.count(Char::isLetter) == 2 &&
            (originalConfidence == null || !originalConfidence.isFinite() || originalConfidence < UncertainTextDetector.SHORT_LATIN_CONFIDENCE) &&
            candidate.count(Char::isLetter) >= 3 &&
            confidence >= SHORT_LATIN_RECOVERY_CONFIDENCE
        if (confidence < TAKE_CONFIDENCE && !recoverWeakShortLatin) {
            val before = originalConfidence ?: 0f
            val surer = script == Script.JAPANESE && confidence >= JAPANESE_SURE &&
                confidence - before >= JAPANESE_GAIN && similarity(original.text, candidate) >= 0.5f
            if (!surer) return CloserLookDecision.KEPT
        }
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
    /** Result of the secondary recogniser and any configured fallback. */
    val readStatus: String = "read",
) {
    fun asReportLine(): String =
        "[$primaryEngine] \"$originalText\" conf=${originalConfidence ?: "-"} box=${box.flattenToString()} " +
            "why=${reasons.joinToString("+")} -> [$secondaryEngine] \"${newText ?: ""}\" " +
            "conf=${newConfidence ?: "-"} read_status=$readStatus decision=$decision " +
            "original_retained=${decision == CloserLookDecision.KEPT} ${ms}ms"
}

/** Second look at the lines ML Kit is unsure of, with PP-OCR; the first reading stays on any failure. */
internal class CloserLook(
    private val primaryId: String,
    private val secondary: OcrEngine,
    private val language: String,
    private val maxPixels: Long,
    private val maxRegions: Int = MAX_REGIONS,
    // KMK: the time the second looks may take in all; the lines left over keep their first reading.
    private val timeMs: Long = Long.MAX_VALUE,
    /** Retry an empty/failed secondary detector with the primary OCR on the same enlarged crop. */
    private val fallback: OcrEngine? = null,
) {
    val entries = ArrayList<CloserLookEntry>()

    suspend fun refine(page: Bitmap, lines: List<TextBlock>, betweenRegions: suspend () -> Unit): List<TextBlock> {
        val boxes = lines.map { it.box }
        val result = lines.toMutableList()
        // Ascent goes over the doubted lines in two rounds; a line is read again once, so the second round takes
        // the ones the first had no room for and any a first reading left in doubt for a new reason.
        val asked = HashSet<Rect>()
        var readNow = 0
        val began = SystemClock.elapsedRealtime()
        repeat(ROUNDS) {
            val doubtful = result.mapNotNull { line ->
                if (line.box in asked) return@mapNotNull null
                UncertainTextDetector.reasons(line, language).takeIf { it.isNotEmpty() }?.let { line to it }
            }.take(maxRegions)
            if (doubtful.isEmpty()) return@repeat
            for (item in doubtful) {
                val (line, reasons) = item
                if (SystemClock.elapsedRealtime() - began > timeMs) return@repeat
                asked += Rect(line.box)
                if (readNow++ > 0) betweenRegions()
                val started = SystemClock.elapsedRealtime()
                var crop: TextCrop? = null
                var dropped = false
                val entry: CloserLookEntry = try {
                    val expandShortLatin = UncertainTextDetector.scriptOf(line, language) == Script.LATIN &&
                        line.text.count(Char::isLetter) == 2
                    val area = TextRegionExtractor.area(
                        line,
                        boxes,
                        page.width,
                        page.height,
                        expandShortLatin = expandShortLatin,
                    ) ?: continue
                    crop = TextRegionExtractor.extract(page, area, line.box, maxPixels)
                    // A line tilted by 4 to 50 degrees is turned level first; its places then mean nothing on the
                    // page, so only its words and confidence are used and the line keeps its own box.
                    val turned = abs(line.angle) in LEVEL_MIN..LEVEL_MAX
                    val level = if (turned) crop.levelled(line.angle) else null
                    var usedEngine = secondary
                    val input = level ?: crop.bitmap
                    var readStatus = "secondary-read"
                    val rawRead = try {
                        secondary.recognise(input, language).filter { it.text.isNotBlank() }.also {
                            if (it.isEmpty()) readStatus = "secondary-empty"
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        readStatus = "secondary-error:${error.javaClass.simpleName}"
                        emptyList()
                    } catch (error: LinkageError) {
                        readStatus = "secondary-linkage-error:${error.javaClass.simpleName}"
                        emptyList()
                    }
                    val shortLatinSource = UncertainTextDetector.scriptOf(line, language) == Script.LATIN &&
                        line.text.count(Char::isLetter) == 2
                    val secondaryConfidence = PaddleOcrMath.aggregateConfidence(rawRead)
                    val secondaryLetterCount = rawRead.sumOf { block -> block.text.count(Char::isLetter) }
                    val weakShortLatinSecondary = shortLatinSource && rawRead.isNotEmpty() &&
                        (
                            secondaryConfidence == null || !secondaryConfidence.isFinite() ||
                                secondaryConfidence < OcrResultResolver.SHORT_LATIN_RECOVERY_CONFIDENCE ||
                                (secondaryLetterCount <= 2 &&
                                    secondaryConfidence < OcrResultResolver.SHORT_LATIN_AGREEMENT_CONFIDENCE)
                            )
                    val shouldUseFallback = rawRead.isEmpty() || weakShortLatinSecondary
                    val recoveredRead = if (!shouldUseFallback || fallback == null || fallback === secondary) {
                        rawRead
                    } else {
                        // A non-empty two-letter reading can still be a clipped fragment ("TY" from "WHAT?!").
                        // Retry weak short Latin reads as well as empty/error results with the configured local fallback.
                        usedEngine = fallback
                        readStatus = when {
                            weakShortLatinSecondary -> "secondary-weak-short-latin-fallback"
                            readStatus.startsWith("secondary-error") ||
                                readStatus.startsWith("secondary-linkage-error") -> "secondary-failed-fallback"
                            else -> "secondary-empty-fallback"
                        }
                        try {
                            fallback.recognise(input, language).filter { it.text.isNotBlank() }.also {
                                if (it.isEmpty()) readStatus += "-empty" else readStatus += "-read"
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            readStatus += "-error:${error.javaClass.simpleName}"
                            emptyList()
                        } catch (error: LinkageError) {
                            readStatus += "-linkage-error:${error.javaClass.simpleName}"
                            emptyList()
                        }
                    }
                    val read = try {
                        if (turned) recoveredRead else recoveredRead.map { crop.toPage(it) }
                    } finally {
                        level?.recycle()
                    }
                    val text = read.joinToString(" ") { it.text.trim() }
                    val confidence = PaddleOcrMath.aggregateConfidence(read) ?: 0f
                    val script = UncertainTextDetector.scriptOf(line, language)
                    val decision = OcrResultResolver.decide(line, text, confidence, script)
                    val at = result.indexOf(line)
                    if (at >= 0) {
                        if (decision == CloserLookDecision.TAKEN) {
                            val union = Rect(read.first().box).apply { read.forEach { union(it.box) } }
                            val longer = !turned && text.filter { it.isLetterOrDigit() }.length > line.text.filter { it.isLetterOrDigit() }.length
                            result[at] = if (longer) {
                                line.copy(text = text, confidence = confidence, box = union, angle = read.first().angle, corners = read.first().corners)
                            } else {
                                line.copy(text = text, confidence = confidence)
                            }
                        } else if (decision == CloserLookDecision.AGREED) {
                            result[at] = line.copy(confidence = max(line.confidence ?: 0f, confidence))
                        } else if (read.isEmpty() && OcrResultResolver.isStrayMarks(line)) {
                            result.removeAt(at)
                            dropped = true
                        }
                    }
                    CloserLookEntry(
                        primaryId, line.text, line.confidence, line.box, reasons, usedEngine.id,
                        text, confidence, if (dropped) CloserLookDecision.DROPPED else decision,
                        SystemClock.elapsedRealtime() - started,
                        readStatus,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    failed(line, reasons, started, "exception:${error.javaClass.simpleName}")
                } catch (error: LinkageError) {
                    failed(line, reasons, started, "linkage-error:${error.javaClass.simpleName}")
                } finally {
                    crop?.recycle()
                }
                entries += entry
            }
        }
        return PaddleOcrMath.orderBlocks(result)
    }

    private fun failed(line: TextBlock, reasons: List<String>, started: Long, status: String) = CloserLookEntry(
        primaryId, line.text, line.confidence, line.box, reasons, secondary.id,
        null, null, CloserLookDecision.KEPT, SystemClock.elapsedRealtime() - started, status,
    )

    companion object {
        const val MAX_REGIONS = 12
        const val ROUNDS = 2

        /** Tilts, in degrees, that Ascent turns level before reading again. */
        const val LEVEL_MIN = 4f
        const val LEVEL_MAX = 50f
    }
}
// KMK <--
