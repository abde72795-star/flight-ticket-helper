package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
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
        return items.filter { item ->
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
        // A two-letter Latin hallucination such as "TY" at 0.40 must not be translated as a real bubble.
        val shortLatin = text.trim().trim { it in ".,!?;:\"'()[]{}“”‘’" }
        if (
            profile.script == CandidateScript.LATIN &&
            shortLatin.length == 2 &&
            shortLatin.all(Char::isLetter) &&
            (confidence == null || !confidence.isFinite() || confidence < UncertainTextDetector.SHORT_LATIN_CONFIDENCE) &&
            !LatinOcrFixer.isCommonTwoLetterWord(shortLatin)
        ) {
            return false
        }
        val letterCount = text.count(Char::isLetter)
        val wordCount = text.trim().split(Regex("\\s+")).count { it.any(Char::isLetter) }
        val textHeightFloor = maxOf(3f, minOf(pageWidth, pageHeight) * 0.0045f)
        // Short dialogue (including two-word fragments) keeps a bounded, non-zero confidence floor.
        val numericOnly = text.isNotBlank() && text.all { it.isDigit() }
        val shortOrSmall = numericOnly || letterCount in 1..6 ||
            (letterCount <= 18 && wordCount in 2..4) || (bottom - top) < textHeightFloor * 1.6f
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

        // Text length alone is not evidence of a correct OCR reading. Reject a clear
        // clipped-fragment pattern before the normal confidence/background decision.
        if (profile.script == CandidateScript.LATIN &&
            isSuspiciousLatinFragment(text) &&
            (confidence == null || confidence < FRAGMENT_CONFIDENCE_FLOOR)
        ) {
            return false
        }
        val confidentText = confidence?.let { it >= 0.88f } == true
        val supportedShortText = shortOrSmall && confidence?.let { it >= confidenceThreshold } == true
        return confidentText || supportedShortText || backgroundIsClean()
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

        // An engine without confidence output remains unknown, not fabricated as 1.0.
        // Long strings still obey confidence and geometry checks: length cannot repair a clipped crop.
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
        val digits = value.count(Char::isDigit)
        val numericOnly = letters == 0 && digits > 0
        val letterLike = letters + digits + if (profile.script == CandidateScript.ARABIC) marks else 0
        val minimumLetters = when {
            profile.script == CandidateScript.CJK -> 1
            numericOnly -> 1
            profile.script == CandidateScript.LATIN && letters == 1 &&
                (
                    value.equals("i", ignoreCase = true) || value.equals("a", ignoreCase = true) ||
                        (confidence != null && confidence.isFinite() && confidence >= 0.90f)
                    ) -> 1
            // KMK -->
            // A lone Arabic letter can be a whole word ("و"); only a sure, legible reading of one is kept.
            profile.script == CandidateScript.ARABIC && letters == 1 && minOf(width, height) >= MIN_LONE_LETTER_PX &&
                confidence != null && confidence.isFinite() && confidence >= LONE_LETTER_CONFIDENCE -> 1
            // KMK <--
            else -> 2
        }
        if (letterLike < minimumLetters) return false
        if (!numericOnly && profile.script != CandidateScript.ARABIC &&
            letters.toFloat() / value.length < 0.5f
        ) return false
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

    private const val FRAGMENT_CONFIDENCE_FLOOR = 0.65f

    // KMK -->
    private const val LONE_LETTER_CONFIDENCE = 0.90f
    private const val MIN_LONE_LETTER_PX = 9
    // KMK <--

    /**
     * Detects the clipped OCR pattern seen when a crop drops the start/end of a line.
     * Require several orphan single-letter tokens in a long Latin line; "I" and "A" are
     * valid dialogue and never count as fragments.
     */
    private fun isSuspiciousLatinFragment(text: String): Boolean {
        val tokens = Regex("[\\p{L}\\p{N}']+")
            .findAll(text)
            .map { it.value }
            .toList()
        if (tokens.size < 5) return false
        val orphanLetters = tokens.count {
            it.length == 1 && !it.equals("i", ignoreCase = true) && !it.equals("a", ignoreCase = true)
        }
        return orphanLetters >= 2 && orphanLetters.toFloat() / tokens.size >= 0.18f
    }

    /** Identifies substantial natural-language lines for diagnostics/tests, not as a quality exemption. */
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
