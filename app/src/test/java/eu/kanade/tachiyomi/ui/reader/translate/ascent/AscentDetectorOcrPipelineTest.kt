package eu.kanade.tachiyomi.ui.reader.translate.ascent

import ai.onnxruntime.OrtSession
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

class AscentDetectorOcrPipelineTest {

    private fun unusedSession(): OrtSession =
        Proxy.newProxyInstance(
            OrtSession::class.java.classLoader,
            arrayOf(OrtSession::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "toString" -> "unused-detector-session"
                "hashCode" -> 1
                "equals" -> false
                else -> throw UnsupportedOperationException(method.name)
            }
        } as OrtSession

    @Test
    fun testPreparesB2kInputAndExtractsProbabilityRunsAndComponents() {
        var capturedInputName = ""
        var capturedShape = longArrayOf()
        var capturedInputSize = 0
        val output = AscentDetectorOcrPipeline.TensorOutput(
            shape = longArrayOf(1, 1, 2, 4),
            probabilities = floatArrayOf(
                0.1f, 0.9f, 0.8f, 0.1f,
                0.1f, 0.9f, 0.1f, 0.1f,
            ),
        )
        val pipeline = AscentDetectorOcrPipeline(
            session = unusedSession(),
            inputName = "detector_input",
            runner = AscentDetectorOcrPipeline.SessionRunner { _, name, input, shape ->
                capturedInputName = name
                capturedShape = shape
                capturedInputSize = input.size
                output
            },
        )

        val result = pipeline.detect(
            pixels = IntArray(20 * 20) { 0xff808080.toInt() },
            width = 20,
            height = 20,
            maxPixels = 2_000_000,
        )

        capturedInputName shouldBe "detector_input"
        capturedShape.toList() shouldBe listOf(1L, 3L, 64L, 64L)
        capturedInputSize shouldBe 3 * 64 * 64
        result.outputWidth shouldBe 4
        result.outputHeight shouldBe 2
        result.runs shouldHaveSize 2
        result.components shouldHaveSize 1
        result.components.single().left shouldBe 1
        result.components.single().right shouldBe 2
    }

    @Test
    fun testRejectsNonSingleChannelDetectorOutput() {
        val pipeline = AscentDetectorOcrPipeline(
            session = unusedSession(),
            inputName = "detector_input",
            runner = AscentDetectorOcrPipeline.SessionRunner { _, _, _, _ ->
                AscentDetectorOcrPipeline.TensorOutput(
                    shape = longArrayOf(1, 2, 2, 2),
                    probabilities = FloatArray(8),
                )
            },
        )

        shouldThrow<IllegalArgumentException> {
            pipeline.detect(IntArray(4), width = 2, height = 2, maxPixels = 10_000)
        }
    }

    @Test
    fun testRejectsProbabilityCountThatDoesNotMatchOutputShape() {
        val pipeline = AscentDetectorOcrPipeline(
            session = unusedSession(),
            inputName = "detector_input",
            runner = AscentDetectorOcrPipeline.SessionRunner { _, _, _, _ ->
                AscentDetectorOcrPipeline.TensorOutput(
                    shape = longArrayOf(1, 1, 2, 2),
                    probabilities = FloatArray(3),
                )
            },
        )

        shouldThrow<IllegalArgumentException> {
            pipeline.detect(IntArray(4), width = 2, height = 2, maxPixels = 10_000)
        }
    }
}
