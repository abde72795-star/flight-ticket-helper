package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Shared validation before any OCR line is merged, translated or rendered. */
internal object OcrPostProcessor {

    fun filterOcr(
        bitmap: Bitmap,
        items: List<TextBlock>,
        confidenceThresholdPercent: Int,
        backgroundSensitivity: Int,
        qualityFiltersEnabled: Boolean = true,
    ): List<TextBlock> {
        if (bitmap.width <= 0 || bitmap.height <= 0) return emptyList()
        // KMK: an engine's box may overshoot the page by a few pixels; the text in it is still there.
        return items.map { item -> onPage(item, bitmap.width, bitmap.height) }.filter { item ->
            val text = item.text.trim()
            isAcceptedCandidate(
                text = text,
                left = item.box.left,
                top = item.box.top,
                right = item.box.right,
                bottom = item.box.bottom,
                pageWidth = bitmap.width,
                pageHeight = bitmap.height,
                confidence = item.confidence,
                confidenceThresholdPercent = confidenceThresholdPercent,
                backgroundIsClean = {
                    isOnCleanBackground(bitmap, item.box, backgroundSensitivity)
                },
                qualityFiltersEnabled = qualityFiltersEnabled,
            )
        }
    }

    // KMK -->
    private fun onPage(item: TextBlock, width: Int, height: Int): TextBlock {
        fun Rect.clipped() = Rect(max(left, 0), max(top, 0), min(right, width), min(bottom, height))
        val box = item.box
        if (box.left >= 0 && box.top >= 0 && box.right <= width && box.bottom <= height) return item
        return item.copy(box = box.clipped(), lines = item.lines.map { it.clipped() })
    }

    /** What drawn art is often read as: one Latin letter or digit, or a doubtful one or two characters. */
    fun isArtNoise(text: String, confidence: Float?): Boolean {
        val glyphs = text.filter(Char::isLetterOrDigit)
        val loneLatin = glyphs.length == 1 && glyphs[0].code < 0x250
        val doubtful = glyphs.length <= 2 && confidence != null && confidence < SURE_ON_ART
        return loneLatin || doubtful
    }

    private const val SURE_ON_ART = 0.8f
    // KMK <--

    /**
     * Applies geometry/confidence and background rules to one OCR result.
     * Keeps the complete selection decision unit-testable without Bitmap.
     */
    internal fun isAcceptedCandidate(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        pageWidth: Int,
        pageHeight: Int,
        confidence: Float?,
        confidenceThresholdPercent: Int,
        backgroundIsClean: () -> Boolean,
        qualityFiltersEnabled: Boolean = true,
    ): Boolean {
        // Classify script and writing direction before applying any heuristic gate.
        val profile = classifyCandidate(text, right - left, bottom - top)
        if (!qualityFiltersEnabled) {
            return isSafeRawCandidate(text, left, top, right, bottom, pageWidth, pageHeight)
        }
        val configuredThreshold = confidenceThresholdPercent.coerceIn(0, 100) / 100f
        val letterCount = text.count(Char::isLetter)
        val wordCount = text.trim().split(Regex("\\s+")).count { it.any(Char::isLetter) }
        val textHeightFloor = maxOf(3f, minOf(pageWidth, pageHeight) * 0.0045f)
        // Short dialogue (including two-word fragments) keeps a bounded, non-zero confidence floor.
        val shortOrSmall = letterCount in 1..6 || (letterCount <= 18 && wordCount in 2..4) ||
            (bottom - top) < textHeightFloor * 1.6f
        val confidenceThreshold = if (shortOrSmall) minOf(configuredThreshold, 0.35f) else configuredThreshold
        if (!isValidCandidate(
                text = text,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                confidence = confidence,
                confidenceThreshold = confidenceThreshold,
                profile = profile,
            )
        ) {
            return false
        }

        // Keep the long-sentence and high-confidence exemptions from the OCR quality gate.
        val longSentence = isLongSentence(text)
        val confidentText = confidence?.let { it >= 0.88f } == true
        return longSentence || confidentText || backgroundIsClean()
    }

    internal fun isValidCandidate(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        pageWidth: Int,
        pageHeight: Int,
        confidence: Float?,
        confidenceThreshold: Float,
        profile: CandidateProfile = classifyCandidate(text, right - left, bottom - top),
    ): Boolean {
        val value = text.trim()
        if (value.isEmpty() || pageWidth <= 0 || pageHeight <= 0) return false
        if (left < 0 || top < 0 || right > pageWidth || bottom > pageHeight) return false
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return false

        // Once OCR has recovered a substantial natural-language sentence, bypass the
        // short-fragment confidence and geometry filters; keep only safe box/bounds checks.
        if (isLongSentence(value)) return true

        // An engine without confidence output remains unknown, not fabricated as 1.0.
        if (confidence != null &&
            (!confidence.isFinite() || confidence !in 0f..1f || confidence < confidenceThreshold)
        ) {
            return false
        }
        val letters = value.count { it.isLetter() }
        val marks = value.count {
            val type = Character.getType(it)
            type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
        }
        val letterLike = letters + if (profile.script == CandidateScript.ARABIC) marks else 0
        val minimumLetters = when {
            profile.script == CandidateScript.CJK -> 1
            profile.script == CandidateScript.LATIN && letters == 1 &&
                (
                    value.equals("i", ignoreCase = true) || value.equals("a", ignoreCase = true) ||
                        (confidence != null && confidence.isFinite() && confidence >= 0.90f)
                    ) -> 1
            else -> 2
        }
        if (letterLike < minimumLetters) return false
        // KMK: CJK exclamations trail long dots ("啧……"), which say nothing about whether the letters are real.
        val counted = if (profile.script == CandidateScript.CJK) value.count(Char::isLetterOrDigit) else value.length
        if (profile.script != CandidateScript.ARABIC && letters.toFloat() / counted < 0.5f) return false
        // Use the shorter page dimension so long webtoon canvases do not reject valid text.
        val minTextHeight = maxOf(3f, minOf(pageWidth, pageHeight) * 0.0045f)
        if (height < minTextHeight) return false
        // Do not reject a recognised line by a universal width/height ratio.
        // Script and direction are already classified; confidence, text composition and background
        // provide the quality gates without assuming every language has the same glyph geometry.
        return true
    }

    /** Script and direction are determined before geometry/confidence/background filtering. */
    internal fun classifyCandidate(text: String, width: Int, height: Int): CandidateProfile {
        // Avoid String.codePoints(), which is unavailable on some supported Android API levels.
        val codePoints = ArrayList<Int>(text.length)
        var offset = 0
        while (offset < text.length) {
            val codePoint = Character.codePointAt(text, offset)
            codePoints.add(codePoint)
            offset += Character.charCount(codePoint)
        }
        val cjk = codePoints.count(::isCjkCodePoint)
        val arabic = codePoints.count(::isArabicCodePoint)
        val latin = codePoints.count {
            Character.UnicodeScript.of(it) == Character.UnicodeScript.LATIN && Character.isLetter(it)
        }
        val script = when {
            cjk > 0 && cjk >= arabic && cjk >= latin -> CandidateScript.CJK
            arabic > 0 && arabic >= latin -> CandidateScript.ARABIC
            latin > 0 -> CandidateScript.LATIN
            else -> CandidateScript.OTHER
        }
        val direction = if (script == CandidateScript.CJK && height > width * 1.2f) {
            CandidateDirection.VERTICAL
        } else {
            CandidateDirection.HORIZONTAL
        }
        return CandidateProfile(script, direction)
    }

    internal enum class CandidateScript { LATIN, CJK, ARABIC, OTHER }
    internal enum class CandidateDirection { HORIZONTAL, VERTICAL }
    internal data class CandidateProfile(val script: CandidateScript, val direction: CandidateDirection)

    /** Raw comparison mode bypasses heuristic rejection but keeps text and coordinate safety. */
    internal fun isSafeRawCandidate(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        pageWidth: Int,
        pageHeight: Int,
    ): Boolean {
        if (text.isBlank() || text.none(Char::isLetterOrDigit)) return false
        if (pageWidth <= 0 || pageHeight <= 0) return false
        if (left < 0 || top < 0 || right > pageWidth || bottom > pageHeight) return false
        return right > left && bottom > top
    }

    private fun isCjkCodePoint(cp: Int): Boolean =
        cp in 0x2E80..0x9FFF || cp in 0xF900..0xFAFF ||
            cp in 0x3040..0x30FF || cp in 0xAC00..0xD7AF || cp in 0x20000..0x2FA1F

    private fun isArabicCodePoint(cp: Int): Boolean =
        cp in 0x0600..0x06FF || cp in 0x0750..0x077F || cp in 0x08A0..0x08FF ||
            cp in 0xFB50..0xFDFF || cp in 0xFE70..0xFEFF

    /** Identifies substantial natural-language lines before aggressive geometry gates. */
    internal fun isLongSentence(text: String): Boolean {
        val value = text.trim()
        if (value.isEmpty() || value.none { it.isWhitespace() }) return false
        val words = value.split(Regex("\\s+")).count { token -> token.any(Char::isLetter) }
        val letters = value.count(Char::isLetter)
        return words >= 5 || letters >= 28
    }

    /** Slider 0 disables background filtering; 100 applies the strongest exclusion. */
    internal fun backgroundStdLimit(sensitivity: Int): Double {
        val level = sensitivity.coerceIn(0, 100) / 100.0
        return 255.0 * (1.0 - level)
    }

    /** Samples the 6 px perimeter around the OCR box. */
    internal fun isOnCleanBackground(bitmap: Bitmap, rect: Rect, sensitivity: Int): Boolean {
        if (bitmap.width <= 0 || bitmap.height <= 0 || rect.width() <= 0 || rect.height() <= 0) return false
        if (sensitivity <= 0) return true
        val pad = 6
        val x1 = (rect.left - pad).coerceAtLeast(0)
        val y1 = (rect.top - pad).coerceAtLeast(0)
        val x2 = (rect.right + pad).coerceAtMost(bitmap.width - 1)
        val y2 = (rect.bottom + pad).coerceAtMost(bitmap.height - 1)
        if (x2 <= x1 || y2 <= y1) return false

        val values = ArrayList<Double>()
        fun sample(x: Int, y: Int) {
            val pixel = bitmap.getPixel(x, y)
            values.add(0.299 * Color.red(pixel) + 0.587 * Color.green(pixel) + 0.114 * Color.blue(pixel))
        }
        var x = x1
        while (x <= x2) {
            sample(x, y1)
            if (y2 != y1) sample(x, y2)
            x += 3
        }
        var y = y1 + 3
        while (y < y2) {
            sample(x1, y)
            if (x2 != x1) sample(x2, y)
            y += 3
        }
        if (values.size < 4) return false
        val mean = values.average()
        val variance = values.sumOf { (it - mean) * (it - mean) } / values.size
        // Strictly monotonic: increasing sensitivity can only make the background test stricter.
        // No median-based exception may silently weaken the 100% setting.
        return sqrt(variance) <= backgroundStdLimit(sensitivity)
    }
}
