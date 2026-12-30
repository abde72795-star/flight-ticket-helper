package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class AscentZnhOcrRouterTest {

    private class FakeMlKit(
        private val outcomes: List<Any?> = listOf(emptyList<AscentPageOcr.Region>()),
    ) : AscentMlKitRunner {
        var calls = 0

        @Suppress("UNCHECKED_CAST")
        override suspend fun recognize(
            image: ByteArray,
            language: AscentOcrModelRegistry.Language,
        ): List<AscentPageOcr.Region> {
            val outcome = outcomes.getOrElse(calls) { outcomes.lastOrNull() }
            calls++
            if (outcome is Throwable) throw outcome
            return outcome as? List<AscentPageOcr.Region> ?: emptyList()
        }
    }

    private class FakePaddle(
        private val result: List<AscentPageOcr.Region>? = emptyList(),
        private val error: Throwable? = null,
    ) : AscentPaddleRunner {
        var calls = 0

        override suspend fun recognize(
            image: ByteArray,
            language: AscentOcrModelRegistry.Language,
        ): List<AscentPageOcr.Region>? {
            calls++
            error?.let { throw it }
            return result
        }
    }

    private fun request(
        language: AscentOcrModelRegistry.Language = AscentOcrModelRegistry.Language.LATIN,
        mode: AscentOcrMode = AscentOcrMode.ML_KIT,
        forcePaddle: Boolean = false,
        specialRead: Boolean = false,
        preferMlKitFirst: Boolean = false,
        availability: AscentPaddleAvailability = AscentPaddleAvailability.READY,
        sourceLanguageTag: String = "en",
        sourceIsLowTier: Boolean = false,
        translationBatchInProgress: Boolean = false,
        activeLanguageDownload: () -> Boolean = { false },
        otherOptionalDownload: () -> Boolean = { false },
        deferred: () -> Unit = {},
    ) = AscentZnhOcrRouter.Request(
        image = byteArrayOf(1, 2, 3),
        language = language,
        mode = mode,
        forcePaddle = forcePaddle,
        specialRead = specialRead,
        sourceLanguageTag = sourceLanguageTag,
        preferMlKitFirst = preferMlKitFirst,
        sourceIsLowTier = sourceIsLowTier,
        translationBatchInProgress = translationBatchInProgress,
        paddleAvailability = { availability },
        isLanguageDownloadActive = activeLanguageDownload,
        anotherOptionalModuleDownloadActive = otherOptionalDownload,
        markPaddleFetchDeferred = deferred,
    )

    private fun router(
        mlKit: FakeMlKit,
        paddle: FakePaddle,
        state: AscentZnhProcessState = AscentZnhProcessState(),
        classify: (Throwable) -> AscentMlKitFailureClassifier.Kind = {
            AscentMlKitFailureClassifier.Kind.OTHER
        },
    ) = AscentZnhOcrRouter(
        mlKitRunner = mlKit,
        paddleRunner = paddle,
        failureClassifier = AscentMlKitFailureClassifier(classify),
        processState = state,
    )

    @Test
    fun ordinaryLatinMlKitModeUsesTheFirstMlKitAttemptAndReturnsImmediately() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val router = router(mlKit, paddle)

        router.recognize(request()) shouldBe emptyList()
        mlKit.calls shouldBe 1
        paddle.calls shouldBe 0
    }

    @Test
    fun dedicatedPaddleScriptSkipsMlKitAndUsesReadyPaddle() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val router = router(mlKit, paddle)

        router.recognize(
            request(language = AscentOcrModelRegistry.Language.CYRILLIC),
        ) shouldBe emptyList()

        mlKit.calls shouldBe 0
        paddle.calls shouldBe 1
    }

    @Test
    fun dedicatedPaddleScriptReportsFetchingAndFailedWithDifferentSourceStates() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val router = router(mlKit, paddle)

        val fetching = runCatching {
            router.recognize(
                request(
                    language = AscentOcrModelRegistry.Language.ARABIC,
                    availability = AscentPaddleAvailability.FETCHING,
                ),
            )
        }.exceptionOrNull()
        (fetching is AscentRecogniserStateException.Fetching) shouldBe true
        (fetching as AscentRecogniserStateException.Fetching).downloadFailed shouldBe false

        val failed = runCatching {
            router.recognize(
                request(
                    language = AscentOcrModelRegistry.Language.ARABIC,
                    availability = AscentPaddleAvailability.FAILED,
                ),
            )
        }.exceptionOrNull()
        (failed is AscentRecogniserStateException.Fetching) shouldBe true
        (failed as AscentRecogniserStateException.Fetching).downloadFailed shouldBe true

        mlKit.calls shouldBe 0
        paddle.calls shouldBe 0
    }

    @Test
    fun dedicatedPaddleScriptWithNoRecognizerReturnsTheSourceEmptyResult() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val router = router(mlKit, paddle)

        router.recognize(
            request(
                language = AscentOcrModelRegistry.Language.CYRILLIC,
                availability = AscentPaddleAvailability.NONE,
            ),
        ) shouldBe emptyList()

        mlKit.calls shouldBe 0
        paddle.calls shouldBe 0
    }

    @Test
    fun nonDedicatedScriptFallsBackToMlKitWhilePaddleModelsAreFetching() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val router = router(mlKit, paddle)

        router.recognize(
            request(
                mode = AscentOcrMode.PP_TINY,
                availability = AscentPaddleAvailability.FETCHING,
            ),
        ) shouldBe emptyList()

        mlKit.calls shouldBe 1
        paddle.calls shouldBe 0
    }

    @Test
    fun failedInitialMlKitAttemptMarksTheProcessAndStillTriesReadyPaddle() = runTest {
        val mlKit = FakeMlKit(
            outcomes = listOf(IllegalStateException("ML Kit process is unavailable")),
        )
        val paddle = FakePaddle()
        val state = AscentZnhProcessState()
        val router = router(mlKit, paddle, state)

        router.recognize(request()) shouldBe emptyList()
        state.mlKitUnavailableForProcess shouldBe true
        mlKit.calls shouldBe 1
        paddle.calls shouldBe 1
    }

    @Test
    fun processWideMlKitUnavailableIsNotLimitedToTheLanguageThatFailed() = runTest {
        val state = AscentZnhProcessState()
        val failedRouter = router(
            FakeMlKit(outcomes = listOf(IllegalStateException("gone"))),
            FakePaddle(),
            state,
        )
        failedRouter.recognize(request()) shouldBe emptyList()
        state.mlKitUnavailableForProcess shouldBe true

        val fallbackMlKit = FakeMlKit()
        val fallbackPaddle = FakePaddle()
        val fallbackRouter = router(fallbackMlKit, fallbackPaddle, state)
        val error = runCatching {
            fallbackRouter.recognize(
                request(
                    language = AscentOcrModelRegistry.Language.LATIN,
                    mode = AscentOcrMode.PP_FULL,
                    availability = AscentPaddleAvailability.NONE,
                ),
            )
        }.exceptionOrNull()

        (error is AscentRecogniserStateException.Unavailable) shouldBe true
        fallbackMlKit.calls shouldBe 0
    }

    @Test
    fun optionalModuleFailureDoesNotMarkTheProcessMlKitUnavailable() = runTest {
        var now = 10_000L
        val state = AscentZnhProcessState { now }
        val mlKit = FakeMlKit(
            outcomes = listOf(IllegalStateException("optional module is not installed")),
        )
        val paddle = FakePaddle()
        val router = AscentZnhOcrRouter(
            mlKitRunner = mlKit,
            paddleRunner = paddle,
            failureClassifier = AscentMlKitFailureClassifier {
                AscentMlKitFailureClassifier.Kind.OPTIONAL_MODULE
            },
            processState = state,
        )

        router.recognize(request()) shouldBe emptyList()
        state.mlKitUnavailableForProcess shouldBe false
        state.optionalModuleFailureAt(AscentOcrModelRegistry.Language.LATIN) shouldBe now
        paddle.calls shouldBe 1
    }

    @Test
    fun secondMlKitFailurePropagatesOptionalModuleUntilCooldownOrActiveFetch() = runTest {
        val state = AscentZnhProcessState { 50_000L }
        val original = IllegalStateException("optional module unavailable")
        val mlKit = FakeMlKit(outcomes = listOf(original, original))
        val paddle = FakePaddle(result = null)
        val router = AscentZnhOcrRouter(
            mlKitRunner = mlKit,
            paddleRunner = paddle,
            failureClassifier = AscentMlKitFailureClassifier {
                AscentMlKitFailureClassifier.Kind.OPTIONAL_MODULE
            },
            processState = state,
        )

        state.markOptionalModuleFailure(AscentOcrModelRegistry.Language.LATIN)
        val thrown = runCatching {
            router.recognize(
                request(
                    mode = AscentOcrMode.PP_TINY,
                    availability = AscentPaddleAvailability.FETCHING,
                ),
            )
        }.exceptionOrNull()

        thrown shouldBe original
        mlKit.calls shouldBe 1
    }

    @Test
    fun forcePaddleSkipsTheFirstRouteButRetainsTheSourceFallbackMlKitAttempt() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val router = router(mlKit, paddle)

        router.recognize(request(forcePaddle = true)) shouldBe emptyList()
        mlKit.calls shouldBe 1
        paddle.calls shouldBe 0
    }

    @Test
    fun forcePaddleYieldsEmptyWhilePaddleIsFetchingAfterMlKitFailure() = runTest {
        val mlKit = FakeMlKit(
            outcomes = listOf(IllegalStateException("not available")),
        )
        val paddle = FakePaddle()
        var deferredCalls = 0
        val router = router(
            mlKit,
            paddle,
            classify = { AscentMlKitFailureClassifier.Kind.ML_KIT_GONE },
        )

        router.recognize(
            request(
                forcePaddle = true,
                mode = AscentOcrMode.PP_FULL,
                availability = AscentPaddleAvailability.FETCHING,
                deferred = { deferredCalls++ },
            ),
        ) shouldBe emptyList()

        // forcePaddle skips the first ML Kit route and reaches one fallback ML Kit call.
        mlKit.calls shouldBe 1
        paddle.calls shouldBe 0
        deferredCalls shouldBe 1
    }

    @Test
    fun specialReadSkipsMlKitFirstOnlyWhenModeAndBothReaderGatesPermitPaddle() = runTest {
        val mlKit = FakeMlKit()
        val paddle = FakePaddle()
        val router = router(mlKit, paddle)

        router.recognize(
            request(
                language = AscentOcrModelRegistry.Language.JAPANESE,
                mode = AscentOcrMode.ML_PLUS_PP,
                specialRead = true,
                sourceLanguageTag = "ja",
                sourceIsLowTier = false,
                translationBatchInProgress = false,
                availability = AscentPaddleAvailability.READY,
            ),
        ) shouldBe emptyList()

        mlKit.calls shouldBe 0
        paddle.calls shouldBe 1
    }
}
