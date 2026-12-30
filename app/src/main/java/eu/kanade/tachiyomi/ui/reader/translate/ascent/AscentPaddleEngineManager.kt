package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Source-backed n9i session pool and device profile.
 *
 * Model-file lookup and dictionary parsing are supplied by the model repository (u9i/t1k).
 * The cache-key join is the direct pxh.m33565r concatenation port.
 */
internal class AscentPaddleEngineManager<S : AutoCloseable>(
    private val createSession: (SessionRequest) -> S,
    private val quickEligible: (AscentOcrModelRegistry.Language) -> Boolean,
    private val cacheKeyFactory: (modelName: String, quickSuffix: String, options: String) -> String = AscentOcrCacheKey::build,
    private val runtimeOptions: String,
    private val clockMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) : AutoCloseable {

    data class DeviceProfile(
        val lowTier: Boolean,
        val maxPixels: Int,
        val block: Boolean,
        val spin: Boolean,
        val lines: Int,
        val threads: Int,
    )

    data class QuickRecognizerAssets(
        val model: AscentOcrModelRegistry.ModelFile,
        val dictionaryEntries: List<String>,
        val confidenceThreshold: Float = 0.97f,
    )

    data class SessionRequest(
        val language: AscentOcrModelRegistry.Language,
        val recognizer: AscentOcrModelRegistry.Recognizer,
        val detector: AscentOcrModelRegistry.ModelFile,
        val dictionaryEntries: List<String>,
        val reverseOutput: Boolean,
        val profile: DeviceProfile,
        val quickRecognizer: QuickRecognizerAssets?,
        val cacheKey: String,
    )

    private data class Entry<S>(
        val language: AscentOcrModelRegistry.Language,
        val cacheKey: String,
        val session: S,
    )

    private data class Failure(
        val retryAtMillis: Long,
        val lastDelayMillis: Long,
    )

    private val sessions = ArrayList<Entry<S>>(MAX_SESSIONS)
    private val failures = HashMap<String, Failure>()
    private var runtimeUnavailable = false
    private var lastUsedAtMillis = 0L

    @Synchronized
    fun acquire(
        language: AscentOcrModelRegistry.Language,
        profile: DeviceProfile,
        dictionaryEntries: List<String>,
        quickModeEnabled: Boolean,
        quickAssets: QuickRecognizerAssets? = null,
    ): S? {
        if (runtimeUnavailable) return null

        val recognizer = AscentOcrModelRegistry.recognizer(language) ?: return null
        val shouldUseQuick = quickModeEnabled && quickEligible(language)
        val actualQuick = if (shouldUseQuick) quickAssets else null

        // n9i uses an empty suffix only when both optional quick files were found.
        // Otherwise it appends "+quick" to the recognizer name before pxh.m33563r().
        val quickSuffix = if (actualQuick != null) "" else "+quick"
        val cacheKey = cacheKeyFactory(
            recognizer.model.fileName,
            quickSuffix,
            runtimeOptions,
        )

        val existing = sessions.indexOfFirst { it.cacheKey == cacheKey }
        if (existing >= 0) {
            val entry = sessions.removeAt(existing)
            sessions.add(entry)
            lastUsedAtMillis = clockMillis()
            return entry.session
        }

        val now = clockMillis()
        val failure = failures[cacheKey]
        if (failure != null && now < failure.retryAtMillis) return null

        // The source evicts prior configurations for the same script before constructing one.
        val replaced = sessions.filter { it.language == language }
        sessions.removeAll(replaced.toSet())
        replaced.forEach { closeQuietly(it.session) }

        // At most two recognizer sessions are retained, oldest access first.
        while (sessions.size >= MAX_SESSIONS) {
            closeQuietly(sessions.removeAt(0).session)
        }

        val request = SessionRequest(
            language = language,
            recognizer = recognizer,
            detector = AscentOcrModelRegistry.detector,
            dictionaryEntries = dictionaryEntries,
            reverseOutput = recognizer.reverseOutput,
            profile = profile,
            quickRecognizer = actualQuick,
            cacheKey = cacheKey,
        )

        return try {
            val session = createSession(request)
            sessions.add(Entry(language, cacheKey, session))
            failures.remove(cacheKey)
            lastUsedAtMillis = now
            session
        } catch (_: LinkageError) {
            // The original marks the ORT runtime unavailable but leaves cached sessions intact.
            runtimeUnavailable = true
            null
        } catch (_: Exception) {
            val previousDelay = failure?.lastDelayMillis
            val nextDelay = if (previousDelay == null) {
                INITIAL_BACKOFF_MS
            } else {
                (previousDelay * 2L).coerceAtMost(MAX_BACKOFF_MS)
            }
            failures[cacheKey] = Failure(
                retryAtMillis = now + nextDelay,
                lastDelayMillis = nextDelay,
            )

            // n9i closes and clears every cached runtime after an ordinary session failure.
            closeAllLocked()
            null
        }
    }

    /** n9i.m30525f(): refreshes the timestamp used by its delayed tidy operation. */
    @Synchronized
    fun markUsed() {
        lastUsedAtMillis = clockMillis()
    }

    @Synchronized
    fun shouldReleaseForTrim(level: Int): Boolean = when {
        level >= TRIM_COMPLETE -> true
        level == TRIM_RUNNING_LOW -> true
        level == TRIM_UI_HIDDEN -> clockMillis() - lastUsedAtMillis > UI_HIDDEN_IDLE_MS
        else -> false
    }

    @Synchronized
    fun onTrimMemory(level: Int): Boolean {
        if (!shouldReleaseForTrim(level)) return false
        closeAllLocked()
        return true
    }

    @Synchronized
    fun onLowMemory() {
        closeAllLocked()
    }

    @Synchronized
    fun sessionCount(): Int = sessions.size

    @Synchronized
    fun isRuntimeUnavailable(): Boolean = runtimeUnavailable

    @Synchronized
    fun nextRetryInMillis(
        language: AscentOcrModelRegistry.Language,
        quickAssetsAvailable: Boolean = false,
    ): Long? {
        val recognizer = AscentOcrModelRegistry.recognizer(language) ?: return null
        val suffix = if (quickAssetsAvailable && quickEligible(language)) "" else "+quick"
        val key = cacheKeyFactory(
            recognizer.model.fileName,
            suffix,
            runtimeOptions,
        )
        val failure = failures[key] ?: return null
        return (failure.retryAtMillis - clockMillis()).coerceAtLeast(0L)
    }

    override fun close() {
        synchronized(this) {
            closeAllLocked()
        }
    }

    private fun closeAllLocked() {
        sessions.forEach { closeQuietly(it.session) }
        sessions.clear()
    }

    private fun closeQuietly(session: S) {
        try {
            session.close()
        } catch (_: Throwable) {
            // Source cleanup proceeds even when an ORT session is already invalid.
        }
    }

    companion object {
        const val MAX_SESSIONS = 2
        const val INITIAL_BACKOFF_MS = 30_000L
        const val MAX_BACKOFF_MS = 600_000L

        const val TRIM_UI_HIDDEN = 10
        const val TRIM_RUNNING_LOW = 15
        const val TRIM_COMPLETE = 40
        const val UI_HIDDEN_IDLE_MS = 30_000L

        const val LOW_TIER_MEMORY_BYTES = 5_368_709_120L
        const val LOW_TIER_MAX_PIXELS = 700_000
        const val NORMAL_MAX_PIXELS = 2_000_000

        fun deviceProfile(
            is64Bit: Boolean,
            totalMemoryBytes: Long,
            deviceThreads: Int,
            deviceLines: Int,
            overrides: Map<String, String> = emptyMap(),
        ): DeviceProfile {
            val lowTier = !is64Bit || totalMemoryBytes < LOW_TIER_MEMORY_BYTES
            return DeviceProfile(
                lowTier = lowTier,
                maxPixels = overrides["max"]?.toInt()
                    ?: if (lowTier) LOW_TIER_MAX_PIXELS else NORMAL_MAX_PIXELS,
                block = overrides["block"]?.let { it == "1" } ?: !lowTier,
                spin = overrides["spin"]?.let { it == "1" } ?: true,
                lines = overrides["lines"]?.toInt() ?: deviceLines,
                threads = deviceThreads,
            )
        }
    }
}
