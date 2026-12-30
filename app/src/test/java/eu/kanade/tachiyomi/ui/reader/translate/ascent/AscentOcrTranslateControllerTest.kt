package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class AscentOcrTranslateControllerTest {

    private class FakeMlKit(
        private val result: List<AscentPageOcr.Region> = emptyList(),
        private val error: Throwable? = null,
    ) : AscentMlKitRunner {
        var calls = 0
        override suspend fun recognize(
            image: ByteArray,
            language: AscentOcrModelRegistry.Language,
        ): List<AscentPageOcr.Region> {
            calls++
            error?.let { throw it }
            return result
        }
    }

    private class FakePaddle(
        private val result: List<AscentPageOcr.Region>? = emptyList(),
    ) : AscentPaddleRunner {
        var calls = 0
        override suspend fun recognize(
            image: ByteArray,
            language: AscentOcrModelRegistry.Language,
        ): List<AscentPageOcr.Region>? {
            calls++
            return result
        }
    }

    private fun request(
        language: AscentOcrModelRegistry.Language = AscentOcrModelRegistry.Language.LATIN,
        forcePaddle: Boolean = false,
        modeAllowsMlKit: Boolean = true,
        preferMlKitFirst: Boolean = false,
        paddleAvailability: AscentPaddleAvailability = AscentPaddleAvailability.READY,
    ) = AscentOcrTranslateController.Request(
        image = byteArrayOf(1),
        language = language,
        forcePaddle = forcePaddle,
        modeAllowsMlKit = modeAllowsMlKit,
        modeForcesMlKit = false,
        specialRead = false,
        specialReadPrefersPaddle = false,
        preferMlKitFirst = preferMlKitFirst,
        paddleAvailability = paddleAvailability,
    )

    @Test
    fun testMlKitSuccessReturnsWithoutRunningPaddle() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val controller = controller(mlKit, paddle)

        controller.recognize(request()) shouldBe emptyList()
        mlKit.calls shouldBe 1
        paddle.calls shouldBe 0
    }

    @Test
    fun testForcePaddleSkipsMlKit() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val controller = controller(mlKit, paddle)

        controller.recognize(request(forcePaddle = true)) shouldBe emptyList()
        mlKit.calls shouldBe 0
        paddle.calls shouldBe 1
    }

    @Test
    fun testClosedMlKitRecognizerPropagatesInsteadOfFallingThrough() = runTest {
        val closed = IllegalStateException("closed")
        val mlKit = FakeMlKit(error = closed)
        val paddle = FakePaddle()
        val controller = controller(mlKit, paddle) {
            AscentMlKitFailureClassifier.Kind.RECOGNISER_CLOSED
        }

        var thrown: Throwable? = null
        try {
            controller.recognize(request())
        } catch (error: Throwable) {
            thrown = error
        }
        thrown shouldBe closed
        paddle.calls shouldBe 0
    }

    @Test
    fun testOrdinaryMlKitFailureMarksUnavailableAndFallsBackToPaddle() = runTest {
        val mlKit = FakeMlKit(error = IllegalStateException("not available"))
        val paddle = FakePaddle()
        val controller = controller(mlKit, paddle) {
            AscentMlKitFailureClassifier.Kind.OTHER
        }

        controller.recognize(request()) shouldBe emptyList()
        controller.isMlKitUnavailable(AscentOcrModelRegistry.Language.LATIN) shouldBe true
        paddle.calls shouldBe 1
    }

    @Test
    fun testOptionalModuleFailureRecordsTimestampWithoutMarkingMlKitGone() = runTest {
        var now = 40_000L
        val mlKit = FakeMlKit(error = IllegalStateException("module unavailable"))
        val paddle = FakePaddle()
        val controller = AscentOcrTranslateController(
            mlKitRunner = mlKit,
            paddleRunner = paddle,
            failureClassifier = AscentMlKitFailureClassifier {
                AscentMlKitFailureClassifier.Kind.OPTIONAL_MODULE
            },
            clockMillis = { now },
        )

        controller.recognize(request()) shouldBe emptyList()
        controller.isMlKitUnavailable(AscentOcrModelRegistry.Language.LATIN) shouldBe false
        controller.optionalModuleFailureAt(AscentOcrModelRegistry.Language.LATIN) shouldBe now
    }

    @Test
    fun testAutoLanguageFailedAvailabilityReturnsEmptyBeforePaddle() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val controller = controller(mlKit, paddle)

        controller.recognize(
            request(
                language = AscentOcrModelRegistry.Language.AUTO,
                forcePaddle = true,
                paddleAvailability = AscentPaddleAvailability.FAILED,
            ),
        ) shouldBe emptyList()
        paddle.calls shouldBe 0
    }

    @Test
    fun testAutoLanguageFetchingAvailabilityWithNoTextReturnsEmptyAfterPaddleMiss() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle(result = null)
        val controller = controller(mlKit, paddle)

        controller.recognize(
            request(
                language = AscentOcrModelRegistry.Language.AUTO,
                forcePaddle = true,
                paddleAvailability = AscentPaddleAvailability.FETCHING,
            ),
        ) shouldBe emptyList()
        paddle.calls shouldBe 1
    }

    private fun controller(
        mlKit: FakeMlKit,
        paddle: FakePaddle,
        classifier: (Throwable) -> AscentMlKitFailureClassifier.Kind = {
            AscentMlKitFailureClassifier.Kind.OTHER
        },
    ) = AscentOcrTranslateController(
        mlKitRunner = mlKit,
        paddleRunner = paddle,
        failureClassifier = AscentMlKitFailureClassifier(classifier),
    )
}
