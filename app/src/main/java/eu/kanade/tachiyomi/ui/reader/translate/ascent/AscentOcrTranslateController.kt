package eu.kanade.tachiyomi.ui.reader.translate.ascent

/** ML Kit exception classification keeps optional feature modules separate from permanent failure. */
internal fun interface AscentMlKitFailureClassifier {
    fun classify(error: Throwable): Kind

    enum class Kind {
        RECOGNISER_CLOSED,
        ML_KIT_GONE,
        OPTIONAL_MODULE,
        OTHER,
    }
}

internal interface AscentMlKitRunner {
    suspend fun recognize(
        image: ByteArray,
        language: AscentOcrModelRegistry.Language,
    ): List<AscentPageOcr.Region>
}

internal interface AscentPaddleRunner {
    suspend fun recognize(
        image: ByteArray,
        language: AscentOcrModelRegistry.Language,
    ): List<AscentPageOcr.Region>?
}

/** woh/znh OCR routing controller. */
internal class AscentOcrTranslateController(
    private val mlKitRunner: AscentMlKitRunner,
    private val paddleRunner: AscentPaddleRunner,
    private val failureClassifier: AscentMlKitFailureClassifier,
    private val clockMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {

    data class Request(
        val image: ByteArray,
        val language: AscentOcrModelRegistry.Language,
        val forcePaddle: Boolean,
        val modeAllowsMlKit: Boolean,
        val modeForcesMlKit: Boolean,
        val specialRead: Boolean,
        val specialReadPrefersPaddle: Boolean,
        val preferMlKitFirst: Boolean,
        val paddleAvailability: AscentPaddleAvailability,
    )

    private val unavailableMlKitLanguages = HashSet<AscentOcrModelRegistry.Language>()
    private val optionalModuleFailures = HashMap<AscentOcrModelRegistry.Language, Long>()

    suspend fun recognize(request: Request): List<AscentPageOcr.Region>? {
        val language = request.language
        val mlKitUnavailable = synchronized(unavailableMlKitLanguages) {
            language in unavailableMlKitLanguages
        }
        val initialEngine = AscentOcrRoutingPolicy.initialEngine(
            language = language,
            forcePaddle = request.forcePaddle,
            mlKitUnavailable = mlKitUnavailable,
            modeAllowsMlKit = request.modeAllowsMlKit,
            modeForcesMlKit = request.modeForcesMlKit,
            specialRead = request.specialRead,
            specialReadPrefersPaddle = request.specialReadPrefersPaddle,
            preferMlKitFirst = request.preferMlKitFirst,
        )

        if (initialEngine == AscentOcrRoutingPolicy.Engine.ML_KIT) {
            try {
                return mlKitRunner.recognize(request.image, language)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                val kind = failureClassifier.classify(error)
                if (
                    AscentOcrRoutingPolicy.initialFailureAction(
                        recogniserClosed = kind == AscentMlKitFailureClassifier.Kind.RECOGNISER_CLOSED,
                    ) == AscentOcrRoutingPolicy.InitialFailureAction.PROPAGATE_CLOSED
                ) {
                    throw error
                }
                when (kind) {
                    AscentMlKitFailureClassifier.Kind.OPTIONAL_MODULE -> {
                        synchronized(optionalModuleFailures) {
                            optionalModuleFailures[language] = clockMillis()
                        }
                    }
                    AscentMlKitFailureClassifier.Kind.ML_KIT_GONE,
                    AscentMlKitFailureClassifier.Kind.OTHER,
                    -> synchronized(unavailableMlKitLanguages) {
                        unavailableMlKitLanguages += language
                    }
                    AscentMlKitFailureClassifier.Kind.RECOGNISER_CLOSED -> Unit
                }
            }
        }

        if (
            !AscentOcrRoutingPolicy.requiresPaddleAttempt(
                language,
                request.paddleAvailability,
            )
        ) {
            return if (
                AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(
                    language,
                    request.paddleAvailability,
                )
            ) {
                emptyList()
            } else {
                null
            }
        }

        val paddleResult = paddleRunner.recognize(request.image, language)
        if (
            paddleResult == null &&
            AscentOcrRoutingPolicy.returnsEmptyAfterPaddleMissForAutoLanguage(
                language,
                request.paddleAvailability,
            )
        ) {
            return emptyList()
        }
        return paddleResult
    }

    fun isMlKitUnavailable(language: AscentOcrModelRegistry.Language): Boolean =
        synchronized(unavailableMlKitLanguages) { language in unavailableMlKitLanguages }

    fun optionalModuleFailureAt(language: AscentOcrModelRegistry.Language): Long? =
        synchronized(optionalModuleFailures) { optionalModuleFailures[language] }

    fun clearMlKitUnavailable(language: AscentOcrModelRegistry.Language) {
        synchronized(unavailableMlKitLanguages) { unavailableMlKitLanguages.remove(language) }
    }
}
