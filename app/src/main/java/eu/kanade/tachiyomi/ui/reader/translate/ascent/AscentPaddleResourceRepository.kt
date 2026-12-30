package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Process
import ai.onnxruntime.OrtEnvironment
import java.io.File
import java.io.IOException

/**
 * Concrete bridge between u9i/iqi model files, t1k dictionaries, n9i session caching and b2k.
 *
 * A language is not exposed as ready until its detector, recognizer and dictionary are all
 * available and parsed. Optional Quick assets never block the main recognizer.
 */
internal class AscentPaddleResourceRepository(
    context: Context,
    private val environment: OrtEnvironment,
    private val runtimeOptions: String,
    modelDirectory: File = File(context.applicationContext.filesDir, MODEL_DIRECTORY),
    private val profileProvider: () -> AscentPaddleEngineManager.DeviceProfile = {
        sourceDeviceProfile(context.applicationContext, runtimeOptions)
    },
) : AutoCloseable {

    private val appContext = context.applicationContext
    private val options = AscentRuntimeOptions(runtimeOptions)
    private val downloader = AscentOcrModelDownloader(
        modelDirectory = modelDirectory,
        activeNetworkIdentity = ::activeNetworkIdentity,
    )
    private val engineManager = AscentPaddleEngineManager(
        createSession = { request ->
            AscentOnnxSessionFactory.openSessions(
                environment = environment,
                detectorFile = downloader.targetFile(request.detector),
                recognizerFile = downloader.targetFile(request.recognizer.model),
                threads = request.profile.threads,
                deviceProfile = request.profile,
                quickRecognizerFile = request.quickRecognizer?.model?.let(downloader::targetFile),
            )
        },
        quickEligible = { language -> language == AscentOcrModelRegistry.Language.LATIN },
        runtimeOptions = runtimeOptions,
    )


    /**
     * Returns null while u9i is fetching files, while a retry backoff is active, or when ONNX
     * session construction failed. Calling again after the downloader finishes retries the lookup.
     *
     * [quickAllowed] is the caller's source z/z3l decision. The explicit `quick=` option in
     * a5p.f436s overrides it, matching n9i.m30522b().
     */
    fun resourcesForLanguage(
        language: AscentOcrModelRegistry.Language,
        quickAllowed: Boolean,
    ): AscentPaddleLanguageResources? {
        if (language == AscentOcrModelRegistry.Language.AUTO) return null
        val recognizer = AscentOcrModelRegistry.recognizer(language) ?: return null

        // u9i schedules the detector, model and dictionary as a single language group.
        if (!downloader.requestLanguage(language)) return null

        val mainRawDictionary = readDictionary(recognizer.dictionary) ?: return null
        val mainDictionary = AscentOcrDictionary.withSpecialTokens(mainRawDictionary)
        val profile = profileProvider()
        val quickEnabled = options.boolean("quick", quickAllowed) &&
            language == AscentOcrModelRegistry.Language.LATIN

        val quickAssets = if (quickEnabled) loadQuickAssets() else null
        val session = engineManager.acquire(
            language = language,
            profile = profile,
            dictionaryEntries = mainDictionary,
            quickModeEnabled = quickEnabled,
            quickAssets = quickAssets,
        ) ?: return null

        return AscentPaddleLanguageResources(
            sessions = session,
            mainDictionary = mainDictionary,
            quickDictionary = quickAssets?.dictionaryEntries,
            quickConfidenceThreshold = quickAssets?.confidenceThreshold
                ?: options.decimal("sure", DEFAULT_QUICK_CONFIDENCE),
            deviceProfile = profile,
        )
    }

    /**
     * Creates the concrete single-page Ascent OCR adapter used by the mixed ML Kit/PP route.
     * The same session instance is supplied to both detector inference and recognition for a page.
     */
    fun pageRecognizer(
        quickAllowed: Boolean,
        isValidText: (String) -> Boolean,
        acceptBounds: (AscentDetectorPolygonFilter.Bounds) -> Boolean = { true },
    ): AscentPaddlePageRecognizer {
        val textRecognizer = AscentPaddleTextRecognizer(
            runner = AscentOrtRecognizerSessionRunner(),
            isValidText = isValidText,
        )
        val pageEngine = AscentPaddlePageOcrEngine(
            detect = { pixels, width, height, maxPixels, sessions ->
                AscentDetectorOcrPipeline.forSessions(sessions).detect(
                    pixels = pixels,
                    width = width,
                    height = height,
                    maxPixels = maxPixels,
                )
            },
            resourcesForLanguage = { language ->
                resourcesForLanguage(language, quickAllowed)
            },
            recognizer = textRecognizer,
            acceptBounds = acceptBounds,
        )
        return AscentPaddlePageRecognizer { pixels, width, height, language ->
            pageEngine.recognize(pixels, width, height, language)
        }
    }


    /**
     * Exact n9i.l() availability query backed by u9i.g()/d() state:
     * - NONE when n9i's runtime is unavailable or the language has no descriptor.
     * - READY when detector, recognizer and dictionary have the exact source byte lengths.
     * - FETCHING while download is active or fewer than three retry attempts have failed.
     * - FAILED after the third recorded failed attempt.
     *
     * Calling this method schedules the original language bundle when it is not ready,
     * matching n9i.l() calling u9i.d() before inspecting retry attempts.
     */
    fun availability(language: AscentOcrModelRegistry.Language): AscentPaddleAvailability {
        if (engineManager.isRuntimeUnavailable()) return AscentPaddleAvailability.NONE
        if (language == AscentOcrModelRegistry.Language.AUTO) return AscentPaddleAvailability.NONE
        if (AscentOcrModelRegistry.recognizer(language) == null) return AscentPaddleAvailability.NONE
        if (downloader.isLanguageReady(language)) return AscentPaddleAvailability.READY

        downloader.requestLanguage(language)
        if (downloader.isLanguageReady(language)) return AscentPaddleAvailability.READY

        return if (downloader.languageRetryAttempts(language) >= MAX_LANGUAGE_FAILURES) {
            AscentPaddleAvailability.FAILED
        } else {
            AscentPaddleAvailability.FETCHING
        }
    }

    fun requestModels(language: AscentOcrModelRegistry.Language): Boolean =
        downloader.requestLanguage(language)

    fun onTrimMemory(level: Int): Boolean = engineManager.onTrimMemory(level)

    fun onLowMemory() = engineManager.onLowMemory()

    internal fun isLanguageReady(language: AscentOcrModelRegistry.Language): Boolean =
        downloader.isLanguageReady(language)

    internal fun sessionCount(): Int = engineManager.sessionCount()

    override fun close() {
        engineManager.close()
        downloader.close()
    }

    private fun loadQuickAssets(): AscentPaddleEngineManager.QuickRecognizerAssets? {
        val quick = AscentOcrModelRegistry.quick
        val modelFile = downloader.requestFile(quick.model) ?: return null
        val dictionaryFile = downloader.requestFile(quick.dictionary) ?: return null
        val entries = parseDictionaryFile(dictionaryFile) ?: return null
        val specialEntries = AscentOcrDictionary.withSpecialTokens(entries)
        val confidence = runCatching {
            options.decimal("sure", DEFAULT_QUICK_CONFIDENCE)
        }.getOrNull() ?: return null
        return AscentPaddleEngineManager.QuickRecognizerAssets(
            model = quick.model,
            dictionaryEntries = specialEntries,
            confidenceThreshold = confidence,
        )
    }

    private fun readDictionary(model: AscentOcrModelRegistry.ModelFile): List<String>? {
        val file = downloader.requestFile(model) ?: return null
        return parseDictionaryFile(file)
    }

    private fun parseDictionaryFile(file: File): List<String>? = try {
        AscentOcrDictionaryParser.parse(file.readText(Charsets.UTF_8))
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    /** Exact u9i.m36507f(): the active Network's string identity, or null on failure. */
    private fun activeNetworkIdentity(): String? = try {
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        manager?.activeNetwork?.toString()
    } catch (_: RuntimeException) {
        null
    }

    companion object {
        const val MODEL_DIRECTORY = "ascent-ocr-models"
        const val DEFAULT_QUICK_CONFIDENCE = 0.97f
        const val MAX_LANGUAGE_FAILURES = 3

        /**
         * Android profile inputs from n9i.m30529j()/m30522b(). The fallback CPU count mirrors
         * zkj.m46819b's documented clamp when device-topology probing cannot supply a value.
         */
        fun sourceDeviceProfile(
            context: Context,
            runtimeOptions: String,
            detectedCpuThreads: Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6),
        ): AscentPaddleEngineManager.DeviceProfile {
            val appContext = context.applicationContext
            val memoryInfo = ActivityManager.MemoryInfo()
            val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (activityManager != null) {
                runCatching { activityManager.getMemoryInfo(memoryInfo) }
            }
            val options = AscentRuntimeOptions(runtimeOptions)
            val threads = options.integer("threads", detectedCpuThreads)
            val lines = options.integer("lines", detectedCpuThreads)
            val overrides = buildMap {
                options.value("max")?.let { put("max", it) }
                options.value("block")?.let { put("block", it) }
                options.value("spin")?.let { put("spin", it) }
                options.value("lines")?.let { put("lines", it) }
            }
            return AscentPaddleEngineManager.deviceProfile(
                is64Bit = Process.is64Bit(),
                totalMemoryBytes = memoryInfo.totalMem,
                deviceThreads = threads,
                deviceLines = lines,
                overrides = overrides,
            )
        }
    }
}
