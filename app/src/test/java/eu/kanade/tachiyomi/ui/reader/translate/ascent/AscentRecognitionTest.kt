package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.math.abs
import org.junit.jupiter.api.Test

class AscentCtcGreedyDecoderTest {

    @Test
    fun testGreedyDecoderCollapsesAdjacentRepeatsAndSkipsBlank() {
        val scores = floatArrayOf(
            0.1f, 0.9f, 0.0f,
            0.1f, 0.8f, 0.1f,
            0.95f, 0.02f, 0.03f,
            0.1f, 0.0f, 0.9f,
            0.1f, 0.85f, 0.05f,
        )

        val result = AscentCtcGreedyDecoder.decode(
            scores = scores,
            timeSteps = 5,
            classCount = 3,
            labels = listOf("", "A", "B"),
        )

        result.text shouldBe "A BA".replace(" ", "")
        assertTrue(abs(result.confidence - ((0.9f + 0.9f + 0.85f) / 3f)) < 0.000001f)
    }

    @Test
    fun testBlankSeparatesEqualLabelsSoTheyAreBothEmitted() {
        val scores = floatArrayOf(
            0.0f, 1.0f,
            1.0f, 0.0f,
            0.0f, 0.95f,
        )

        val result = AscentCtcGreedyDecoder.decode(
            scores = scores,
            timeSteps = 3,
            classCount = 2,
            labels = listOf("", "X"),
        )

        result.text shouldBe "XX"
        result.confidence shouldBe 0.975f
    }

    @Test
    fun testAllBlankOrRepeatedBlankOutputHasZeroConfidence() {
        val scores = floatArrayOf(
            0.9f, 0.1f,
            0.8f, 0.2f,
            0.99f, 0.01f,
        )

        val result = AscentCtcGreedyDecoder.decode(
            scores = scores,
            timeSteps = 3,
            classCount = 2,
            labels = listOf("", "X"),
        )

        result.text shouldBe ""
        result.confidence shouldBe 0f
    }

    @Test
    fun testInvalidLabelIndexContributesConfidenceButNotText() {
        val result = AscentCtcGreedyDecoder.decode(
            scores = floatArrayOf(0.1f, 0.2f, 0.9f),
            timeSteps = 1,
            classCount = 3,
            labels = listOf(""),
        )

        result.text shouldBe ""
        result.confidence shouldBe 0.9f
    }

    @Test
    fun testTiedScoresKeepTheFirstClassIndex() {
        val result = AscentCtcGreedyDecoder.decode(
            scores = floatArrayOf(0.1f, 0.8f, 0.8f),
            timeSteps = 1,
            classCount = 3,
            labels = listOf("", "FIRST", "SECOND"),
        )

        result.text shouldBe "FIRST"
        result.confidence shouldBe 0.8f
    }
}

class AscentQuickRecognizerFallbackTest {

    private fun region(rotated: Boolean = false) = AscentOcrRegion(
        pixels = intArrayOf(0xff112233.toInt()),
        width = 1,
        height = 1,
        quadrilateral = doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0),
        alreadyRotated = rotated,
    )

    @Test
    fun testQuickResultIsAcceptedAtOrAboveThresholdWhenTextPassesValidator() {
        val fallback = AscentQuickRecognizerFallback { it.isNotBlank() }
        var fullCalls = 0
        val quick = AscentRecognitionResult("valid", 0.97f)

        val result = fallback.recognize(
            region = region(),
            quickRecognizerAvailable = true,
            confidenceThreshold = 0.97f,
            runQuick = { quick },
            runFull = {
                fullCalls++
                AscentRecognitionResult("full", 0.9f)
            },
        )

        result shouldBe quick
        fallback.quickAttemptCount() shouldBe 1
        fallback.quickAcceptedCount() shouldBe 1
        fullCalls shouldBe 0
    }

    @Test
    fun testQuickLowConfidenceFallsBackToFullRecognizer() {
        val fallback = AscentQuickRecognizerFallback { it.isNotBlank() }
        var quickCalls = 0
        var fullCalls = 0

        val result = fallback.recognize(
            region = region(),
            quickRecognizerAvailable = true,
            confidenceThreshold = 0.98f,
            runQuick = {
                quickCalls++
                AscentRecognitionResult("small", 0.8f)
            },
            runFull = {
                fullCalls++
                AscentRecognitionResult("complete", 0.99f)
            },
        )

        result.text shouldBe "complete"
        quickCalls shouldBe 1
        fullCalls shouldBe 1
        fallback.quickAttemptCount() shouldBe 1
        fallback.quickAcceptedCount() shouldBe 0
    }

    @Test
    fun testQuickInvalidTextFallsBackEvenWithHighConfidence() {
        val fallback = AscentQuickRecognizerFallback { false }
        var fullCalls = 0

        val result = fallback.recognize(
            region = region(),
            quickRecognizerAvailable = true,
            confidenceThreshold = 0.9f,
            runQuick = { AscentRecognitionResult("invalid", 0.99f) },
            runFull = {
                fullCalls++
                AscentRecognitionResult("full", 0.9f)
            },
        )

        result.text shouldBe "full"
        fullCalls shouldBe 1
        fallback.quickAcceptedCount() shouldBe 0
    }

    @Test
    fun testRotatedRegionSkipsQuickRecognizerAndUsesFull() {
        val fallback = AscentQuickRecognizerFallback { true }
        var quickCalls = 0
        var fullCalls = 0

        fallback.recognize(
            region = region(rotated = true),
            quickRecognizerAvailable = true,
            confidenceThreshold = 0.9f,
            runQuick = {
                quickCalls++
                AscentRecognitionResult("quick", 1f)
            },
            runFull = {
                fullCalls++
                AscentRecognitionResult("full", 0.9f)
            },
        ).text shouldBe "full"

        quickCalls shouldBe 0
        fullCalls shouldBe 1
        fallback.quickAttemptCount() shouldBe 0
    }

    @Test
    fun testQuickThresholdAboveOneSkipsSmallRecognizer() {
        val fallback = AscentQuickRecognizerFallback { true }
        var quickCalls = 0

        val result = fallback.recognize(
            region = region(),
            quickRecognizerAvailable = true,
            confidenceThreshold = 1.01f,
            runQuick = {
                quickCalls++
                AscentRecognitionResult("quick", 1f)
            },
            runFull = { AscentRecognitionResult("full", 0.9f) },
        )

        result.text shouldBe "full"
        quickCalls shouldBe 0
        fallback.quickAttemptCount() shouldBe 0
    }

    @Test
    fun testMissingQuickRecognizerUsesFullWithoutIncrementingQuickCounter() {
        val fallback = AscentQuickRecognizerFallback { true }

        val result = fallback.recognize(
            region = region(),
            quickRecognizerAvailable = false,
            confidenceThreshold = 0.97f,
            runQuick = { error("Quick recognizer must not be called") },
            runFull = { AscentRecognitionResult("full", 0.9f) },
        )

        result.text shouldBe "full"
        fallback.quickAttemptCount() shouldBe 0
        fallback.quickAcceptedCount() shouldBe 0
    }
}
