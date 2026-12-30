package eu.kanade.tachiyomi.ui.reader.translate.ascent

import ai.onnxruntime.OrtSession
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class AscentPaddleTextRecognizerTest {

    private class FakeRunner(
        private val quickResult: AscentRecognitionResult,
        private val fullResult: AscentRecognitionResult,
    ) : AscentRecognizerSessionRunner {
        val roles = mutableListOf<AscentOnnxSessionFactory.Role>()
        var inputShape = longArrayOf()
        var labels = emptyList<String>()

        override fun run(
            role: AscentOnnxSessionFactory.Role,
            session: OrtSession,
            inputName: String,
            input: FloatArray,
            inputShape: LongArray,
            labels: List<String>,
        ): AscentRecognitionResult {
            roles += role
            this.inputShape = inputShape
            this.labels = labels
            return if (role == AscentOnnxSessionFactory.Role.QUICK_RECOGNIZER) {
                quickResult
            } else {
                fullResult
            }
        }
    }

    private fun region(rotated: Boolean = false) = AscentOcrRegion(
        pixels = intArrayOf(0xff808080.toInt()),
        width = 1,
        height = 1,
        quadrilateral = doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0),
        alreadyRotated = rotated,
    )

    private fun sessions(
        quickAvailable: Boolean,
    ) = AscentOnnxSessionFactory.Sessions(
        detector = fakeSession(),
        recognizer = fakeSession(),
        quickRecognizer = if (quickAvailable) fakeSession() else null,
        detectorInputName = "det",
        recognizerInputName = "rec",
        quickRecognizerInputName = if (quickAvailable) "quick" else null,
    )

    private fun fakeSession(): OrtSession =
        java.lang.reflect.Proxy.newProxyInstance(
            OrtSession::class.java.classLoader,
            arrayOf(OrtSession::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "close" -> null
                "toString" -> "fake-ort-session"
                "hashCode" -> 1
                "equals" -> false
                else -> throw UnsupportedOperationException(method.name)
            }
        } as OrtSession

    @Test
    fun testQuickRecognizerAcceptsHighConfidenceValidText() = runTest {
        val runner = FakeRunner(
            quickResult = AscentRecognitionResult("quick", 0.98f),
            fullResult = AscentRecognitionResult("full", 0.9f),
        )
        val recognizer = AscentPaddleTextRecognizer(runner) { it.isNotBlank() }

        val result = recognizer.recognize(
            region = region(),
            sessions = sessions(quickAvailable = true),
            dictionary = listOf("", "f"),
            quickDictionary = listOf("", "q"),
            quickConfidenceThreshold = 0.97f,
        )

        result.text shouldBe "quick"
        runner.roles shouldBe listOf(AscentOnnxSessionFactory.Role.QUICK_RECOGNIZER)
        runner.inputShape.toList() shouldBe listOf(1L, 3L, 48L, 48L)
        runner.labels shouldBe listOf("", "q")
    }

    @Test
    fun testLowConfidenceQuickRecognitionFallsBackToFullSession() = runTest {
        val runner = FakeRunner(
            quickResult = AscentRecognitionResult("quick", 0.7f),
            fullResult = AscentRecognitionResult("full", 0.99f),
        )
        val recognizer = AscentPaddleTextRecognizer(runner) { true }

        val result = recognizer.recognize(
            region = region(),
            sessions = sessions(quickAvailable = true),
            dictionary = listOf("", "f"),
            quickDictionary = listOf("", "q"),
            quickConfidenceThreshold = 0.97f,
        )

        result.text shouldBe "full"
        runner.roles shouldBe listOf(
            AscentOnnxSessionFactory.Role.QUICK_RECOGNIZER,
            AscentOnnxSessionFactory.Role.RECOGNIZER,
        )
    }

    @Test
    fun testRotatedRegionSkipsQuickSession() = runTest {
        val runner = FakeRunner(
            quickResult = AscentRecognitionResult("quick", 1f),
            fullResult = AscentRecognitionResult("full", 0.9f),
        )
        val recognizer = AscentPaddleTextRecognizer(runner) { true }

        val result = recognizer.recognize(
            region = region(rotated = true),
            sessions = sessions(quickAvailable = true),
            dictionary = listOf("", "f"),
            quickDictionary = listOf("", "q"),
            quickConfidenceThreshold = 0.9f,
        )

        result.text shouldBe "full"
        runner.roles shouldBe listOf(AscentOnnxSessionFactory.Role.RECOGNIZER)
    }

    @Test
    fun testMissingQuickModelUsesMainRecognizerDirectly() = runTest {
        val runner = FakeRunner(
            quickResult = AscentRecognitionResult("quick", 1f),
            fullResult = AscentRecognitionResult("full", 0.9f),
        )
        val recognizer = AscentPaddleTextRecognizer(runner) { true }

        recognizer.recognize(
            region = region(),
            sessions = sessions(quickAvailable = false),
            dictionary = listOf("", "f"),
            quickDictionary = null,
            quickConfidenceThreshold = 0.9f,
        ).text shouldBe "full"
        runner.roles shouldBe listOf(AscentOnnxSessionFactory.Role.RECOGNIZER)
    }
}
