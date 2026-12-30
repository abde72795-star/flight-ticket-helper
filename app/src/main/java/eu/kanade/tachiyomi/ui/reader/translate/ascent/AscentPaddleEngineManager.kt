package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Source-backed session pool and device profile from Ascent n9i.
 *
 * The concrete ONNX Runtime session is supplied by [createSession]. Model download/file
 * verification remain owned by Ascent's model loader (u9i/iqi), not duplicated here.
 */
internal class AscentPaddleEngineManager<S : AutoCloseable>(
    private val createSession: (SessionRequest) -> S,
    private val clockMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val runtimeVersion: String,
) : AutoCloseable {

    data class DeviceProfile(
        val lowTier: Boolean,
        val maxPixels: Int,
        val block: Boolean,
        val spin: Boolean,
        val lines: Int,
        val threads: Int,
    )

    data class SessionConfig(
        val profile: DeviceProfile,
        val quickRecognizer: AscentOcrModelRegistry.Recognizer?,
    )

    data class SessionRequest(
        val language: AscentOcrModelRegistry.Language,
        val recognizer: AscentOcrModelRegistry.Recognizer,
        val detector: AscentOcrModelRegistry.ModelFile,
        val config: SessionConfig,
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
        requestQuickRecognizer: Boolean,
    ): S? {
        if (runtimeUnavailable) return null

        val recognizer = AscentOcrModelRegistry.recognizer(language) ?: return null
        val quickRecognizer = requestQuickRecognizer.takeIf {
            it && language == AscentOcrModelRegistry.Language.LATIN
        }?.let { AscentOcrModelRegistry.quick }

        val cacheKey = buildString {
            append(recognizer.model.fileName)
            append('+')
            append(recognizer.dictionary.fileName)
            if (quickRecognizer != null) {
                append("+quick:")
                append(quickRecognizer.model.fileName)
                append('+')
                append(quickRecognizer.dictionary.fileName)
            }
            append('|')
            append(runtimeVersion)
        }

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

        // n9i removes older sessions for the same script before changing its profile.
        val replaced = sessions.filter { it.language == language }
        sessions.removeAll(replaced.toSet())
        replaced.forEach { closeQuietly(it.session) }

        // The source retains at most two sessions, evicting least-recently-used first.
        while (sessions.size >= MAX_SESSIONS) {
            closeQuietly(sessions.removeAt(0).session)
        }

        val request = SessionRequest(
            language = language,
            recognizer = recognizer,
            detector = AscentOcrModelRegistry.detector,
            config = SessionConfig(profile, quickRecognizer),
            cacheKey = cacheKey,
        )

        return try {
            val session = createSession(request)
            sessions.add(Entry(language, cacheKey, session))
            failures.remove(cacheKey)
            lastUsedAtMillis = now
            session
        } catch (error: LinkageError) {
            // ONNX Runtime is not packaged/available in this process: do not keep retrying it.
            runtimeUnavailable = true
            closeAllLocked()
            null
        } catch (_: Exception) {
            val previousDelay = failure?.lastDelayMillis ?: INITIAL_BACKOFF_MS
            val nextDelay = if (failure == null) {
                INITIAL_BACKOFF_MS
            } else {
                (previousDelay * 2L).coerceAtMost(MAX_BACKOFF_MS)
            }
            failures[cacheKey] = Failure(
                retryAtMillis = now + nextDelay,
                lastDelayMillis = nextDelay,
            )
            closeAllLocked()
            null
        }
    }

    /** Mirrors n9i.f(): called after successful use to postpone memory-idle release. */
    @Synchronized
    fun markUsed() {
        lastUsedAtMillis = clockMillis()
    }

    /**
     * Mirrors the n9i.onTrimMemory thresholds:
     * clear at >=40, at 15, or at 10 only after more than 30 seconds since last use.
     */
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

    /** n9i.onLowMemory() requests the same release path as a critical trim. */
    @Synchronized
    fun onLowMemory() {
        closeAllLocked()
    }

    @Synchronized
    fun sessionCount(): Int = sessions.size

    @Synchronized
    fun isRuntimeUnavailable(): Boolean = runtimeUnavailable

    @Synchronized
    fun nextRetryInMillis(language: AscentOcrModelRegistry.Language, quick: Boolean = false): Long? {
        val descriptor = AscentOcrModelRegistry.recognizer(language) ?: return null
        val quickDescriptor = quick.takeIf {
            it && language == AscentOcrModelRegistry.Language.LATIN
        }?.let { AscentOcrModelRegistry.quick }
        val key = buildString {
            append(descriptor.model.fileName)
            append('+')
            append(descriptor.dictionary.fileName)
            if (quickDescriptor != null) {
                append("+quick:")
                append(quickDescriptor.model.fileName)
                append('+')
                append(quickDescriptor.dictionary.fileName)
            }
            append('|')
            append(runtimeVersion)
        }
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
            // The source makes a best-effort close and proceeds with the remaining sessions.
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
                threads = overrides["threads"]?.toInt() ?: deviceThreads,
            )
        }
    }
}
