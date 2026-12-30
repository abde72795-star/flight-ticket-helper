package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** Source exceptions raised by Ascent znh for Paddle model state. */
internal sealed class AscentRecogniserStateException(
    message: String,
) : Exception(message) {
    class Fetching(
        val language: AscentOcrModelRegistry.Language,
        val downloadFailed: Boolean,
    ) : AscentRecogniserStateException(
        if (downloadFailed) {
            "The $language text recogniser could not be fetched"
        } else {
            "The $language text recogniser is being fetched (an optional module is still downloading)"
        },
    )

    class Resting(
        val language: AscentOcrModelRegistry.Language,
    ) : AscentRecogniserStateException(
        "The $language text recogniser could not be loaded; read again later",
    )

    class Unavailable(
        val language: AscentOcrModelRegistry.Language,
    ) : AscentRecogniserStateException(
        "Nothing on this phone reads $language",
    )
}

internal class AscentMlKitGoneException :
    Exception("ML Kit recognisers cannot be obtained in this process")

/**
 * Shared process state matching n9i.f62564l and vzf's optional-module timestamps.
 * It must be provided as an application singleton, not recreated for each page.
 */
internal class AscentZnhProcessState(
    private val clockMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    @Volatile
    var mlKitUnavailableForProcess: Boolean = false
        private set

    private val optionalModuleFailures = ConcurrentHashMap<AscentOcrModelRegistry.Language, Long>()

    fun markMlKitUnavailable() {
        mlKitUnavailableForProcess = true
    }

    fun clearMlKitUnavailableForTests() {
        mlKitUnavailableForProcess = false
    }

    fun markOptionalModuleFailure(language: AscentOcrModelRegistry.Language) {
        optionalModuleFailures[language] = clockMillis()
    }

    fun optionalModuleFailureAt(language: AscentOcrModelRegistry.Language): Long? =
        optionalModuleFailures[language]

    fun optionalModuleFailureExpired(language: AscentOcrModelRegistry.Language): Boolean {
        val at = optionalModuleFailureAt(language) ?: return false
        return clockMillis() - at > AscentOcrRoutingPolicy.OPTIONAL_MODULE_TIMEOUT_MS
    }
}

/**
 * Faithful Kotlin port of the OCR route in znh.invokeSuspend().
 *
 * It performs the source's two distinct ML Kit attempts, language-specific Paddle state
 * handling, dedicated-script exceptions and the force-Paddle fallback behavior. Paddle model
 * availability is read dynamically because the first ML Kit call can overlap model downloads.
 */
internal class AscentZnhOcrRouter(
    private val mlKitRunner: AscentMlKitRunner,
    private val paddleRunner: AscentPaddleRunner,
    private val failureClassifier: AscentMlKitFailureClassifier,
    private val processState: AscentZnhProcessState,
    private val clockMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {

    data class Request(
        val image: ByteArray,
        val language: AscentOcrModelRegistry.Language,
        val mode: AscentOcrMode,
        /** znh.x: skip the ordinary Paddle-status preamble and remap fallback outcomes. */
        val forcePaddle: Boolean,
        /** znh.y: special read path. */
        val specialRead: Boolean,
        val sourceLanguageTag: String,
        val preferMlKitFirst: Boolean,
        val sourceIsLowTier: Boolean,
        /** woh.f95003K0: a whole-page batch is already processing. */
        val translationBatchInProgress: Boolean,
        val paddleAvailability: () -> AscentPaddleAvailability,
        val isLanguageDownloadActive: () -> Boolean = { false },
        /** vzf.c: another optional OCR module transfer is active. */
        val anotherOptionalModuleDownloadActive: () -> Boolean = { false },
        /** Sets woh.f95073n when a forced read must yield while Paddle is fetching. */
        val markPaddleFetchDeferred: () -> Unit = {},
    )

    suspend fun recognize(request: Request): List<AscentPageOcr.Region> {
        val language = request.language
        val dedicatedPaddleLanguage = AscentOcrModePolicy.hasDedicatedPaddleLanguage(language)
        val hasPaddleRoute = AscentOcrModePolicy.hasPaddleRecognizer(
            language,
            request.sourceLanguageTag,
        )
        val modePrefersMlKit = AscentOcrModePolicy.prefersMlKitForMode(
            request.mode,
            language,
        )
        val specialReadPrefersPaddle = AscentOcrModePolicy.specialReadPrefersPaddle(
            mode = request.mode,
            language = language,
            sourceLanguageTag = request.sourceLanguageTag,
            sourceIsLowTier = request.sourceIsLowTier,
            translationBatchInProgress = request.translationBatchInProgress,
            paddleAvailability = request.paddleAvailability(),
        )

        val shouldTryMlKitFirst =
            !request.forcePaddle &&
                !dedicatedPaddleLanguage &&
                !processState.mlKitUnavailableForProcess &&
                !(request.specialRead && modePrefersMlKit && specialReadPrefersPaddle) &&
                (
                    modePrefersMlKit ||
                        (!request.specialRead && AscentOcrModePolicy.modeMayStartWithMlKit(request.mode)) ||
                        (!request.specialRead && request.preferMlKitFirst)
                    )

        if (shouldTryMlKitFirst) {
            try {
                return mlKitRunner.recognize(request.image, language)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                when (failureClassifier.classify(error)) {
                    AscentMlKitFailureClassifier.Kind.RECOGNISER_CLOSED -> throw error
                    AscentMlKitFailureClassifier.Kind.OPTIONAL_MODULE ->
                        processState.markOptionalModuleFailure(language)
                    AscentMlKitFailureClassifier.Kind.ML_KIT_GONE,
                    AscentMlKitFailureClassifier.Kind.OTHER,
                    -> processState.markMlKitUnavailable()
                }
            }
        }

        // First Paddle status pass: the source does this only when forcePaddle is false.
        if (!request.forcePaddle && hasPaddleRoute) {
            when (val availability = request.paddleAvailability()) {
                AscentPaddleAvailability.READY -> {
                    val result = paddleRunner.recognize(request.image, language)
                    if (result != null) return result
                    if (dedicatedPaddleLanguage) {
                        throw AscentRecogniserStateException.Resting(language)
                    }
                }
                AscentPaddleAvailability.FETCHING -> {
                    if (dedicatedPaddleLanguage) {
                        throw AscentRecogniserStateException.Fetching(language, downloadFailed = false)
                    }
                }
                AscentPaddleAvailability.FAILED -> {
                    if (dedicatedPaddleLanguage) {
                        throw AscentRecogniserStateException.Fetching(language, downloadFailed = true)
                    }
                }
                AscentPaddleAvailability.NONE,
                AscentPaddleAvailability.UNKNOWN,
                -> if (dedicatedPaddleLanguage) return emptyList()
            }
        } else if (!request.forcePaddle && dedicatedPaddleLanguage) {
            return emptyList()
        }

        // Second ML Kit attempt: n9i's process-wide runtime-unavailable flag becomes MlKitGone.
        val fallbackFailure = try {
            if (processState.mlKitUnavailableForProcess) {
                throw AscentMlKitGoneException()
            }
            return mlKitRunner.recognize(request.image, language)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            error
        }

        val failureKind = when (fallbackFailure) {
            is AscentMlKitGoneException -> AscentMlKitFailureClassifier.Kind.ML_KIT_GONE
            else -> failureClassifier.classify(fallbackFailure)
        }
        if (failureKind == AscentMlKitFailureClassifier.Kind.RECOGNISER_CLOSED) {
            throw fallbackFailure
        }

        val optionalModuleFailure = failureKind == AscentMlKitFailureClassifier.Kind.OPTIONAL_MODULE
        if (optionalModuleFailure) {
            val timestampExpired = processState.optionalModuleFailureExpired(language)
            val transferActive = request.isLanguageDownloadActive() ||
                request.anotherOptionalModuleDownloadActive()
            if (!timestampExpired && !transferActive) throw fallbackFailure
        } else if (failureKind != AscentMlKitFailureClassifier.Kind.ML_KIT_GONE) {
            throw fallbackFailure
        }

        if (!request.forcePaddle) {
            val availability = request.paddleAvailability()
            throw when (availability) {
                AscentPaddleAvailability.READY ->
                    AscentRecogniserStateException.Resting(language)
                AscentPaddleAvailability.FETCHING ->
                    AscentRecogniserStateException.Fetching(language, downloadFailed = false)
                AscentPaddleAvailability.FAILED ->
                    AscentRecogniserStateException.Fetching(language, downloadFailed = true)
                AscentPaddleAvailability.NONE,
                AscentPaddleAvailability.UNKNOWN,
                -> AscentRecogniserStateException.Unavailable(language)
            }
        }

        // forcePaddle=true: the second failure is resolved against fresh n9i status.
        when (request.paddleAvailability()) {
            AscentPaddleAvailability.READY -> {
                val result = paddleRunner.recognize(request.image, language)
                if (result != null) return result
                throw fallbackFailure
            }
            AscentPaddleAvailability.FETCHING,
            AscentPaddleAvailability.FAILED,
            -> {
                request.markPaddleFetchDeferred()
                return emptyList()
            }
            AscentPaddleAvailability.NONE,
            AscentPaddleAvailability.UNKNOWN,
            -> {
                if (failureKind == AscentMlKitFailureClassifier.Kind.ML_KIT_GONE || optionalModuleFailure) {
                    throw AscentRecogniserStateException.Unavailable(language)
                }
                throw fallbackFailure
            }
        }
    }

    companion object {
        const val OPTIONAL_MODULE_TIMEOUT_MS = 120_000L
    }
}
