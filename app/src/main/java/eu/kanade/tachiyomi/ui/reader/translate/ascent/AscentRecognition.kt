package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * b2k.o() result model and greedy CTC decoder.
 *
 * The ONNX recognizer output is interpreted as [timeSteps, classCount]. Class zero is CTC
 * blank. Consecutive repeated classes are collapsed, but a blank resets the repeated-class
 * state. Confidence is the arithmetic mean of per-step maxima for nonblank, non-repeated
 * tokens, matching the source's result builder.
 */
internal data class AscentRecognitionResult(
    val text: String,
    val confidence: Float,
)

internal object AscentCtcGreedyDecoder {

    fun decode(
        scores: FloatArray,
        timeSteps: Int,
        classCount: Int,
        labels: List<String>,
    ): AscentRecognitionResult {
        require(timeSteps >= 0) { "timeSteps must not be negative" }
        require(classCount > 0) { "classCount must be positive" }
        require(scores.size.toLong() >= timeSteps.toLong() * classCount) {
            "Recognizer output does not contain the declared tensor shape"
        }

        val text = StringBuilder()
        var previousClass = -1
        var confidenceTotal = 0.0
        var confidenceCount = 0

        for (time in 0 until timeSteps) {
            val rowStart = time * classCount
            var bestClass = 0
            var bestScore = scores[rowStart]

            for (classIndex in 1 until classCount) {
                val score = scores[rowStart + classIndex]
                if (score > bestScore) {
                    bestScore = score
                    bestClass = classIndex
                }
            }

            if (bestClass != CTC_BLANK && bestClass != previousClass) {
                if (bestClass < labels.size) {
                    text.append(labels[bestClass])
                }
                confidenceTotal += bestScore.toDouble()
                confidenceCount++
            }

            // Blank steps reset CTC repeat collapse for the following time step.
            previousClass = bestClass
        }

        val confidence = if (confidenceCount == 0) {
            0f
        } else {
            (confidenceTotal / confidenceCount).toFloat()
        }

        return AscentRecognitionResult(text.toString(), confidence)
    }

    private const val CTC_BLANK = 0
}

/**
 * b2k.k(): tries the small recognizer first, then falls back to the full recognizer.
 *
 * The text validity check is injected because its obfuscated K2k implementation is not
 * included in the available diagnostic source tree; no substitute regex is invented here.
 */
internal class AscentQuickRecognizerFallback(
    private val isValidText: (String) -> Boolean,
) {

    private val quickAttempts = java.util.concurrent.atomic.AtomicInteger()
    private val quickAccepted = java.util.concurrent.atomic.AtomicInteger()

    fun recognize(
        region: AscentOcrRegion,
        quickRecognizerAvailable: Boolean,
        confidenceThreshold: Float,
        runQuick: () -> AscentRecognitionResult,
        runFull: () -> AscentRecognitionResult,
    ): AscentRecognitionResult {
        if (
            quickRecognizerAvailable &&
            !region.alreadyRotated &&
            confidenceThreshold <= MAX_QUICK_CONFIDENCE
        ) {
            quickAttempts.incrementAndGet()
            val quickResult = runQuick()
            if (
                quickResult.confidence >= confidenceThreshold &&
                isValidText(quickResult.text)
            ) {
                quickAccepted.incrementAndGet()
                return quickResult
            }
        }

        return runFull()
    }

    fun quickAttemptCount(): Int = quickAttempts.get()

    fun quickAcceptedCount(): Int = quickAccepted.get()

    private companion object {
        const val MAX_QUICK_CONFIDENCE = 1.0f
    }
}
