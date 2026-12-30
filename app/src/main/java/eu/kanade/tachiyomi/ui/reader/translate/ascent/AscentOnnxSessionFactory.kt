package eu.kanade.tachiyomi.ui.reader.translate.ascent

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import java.io.File

/**
 * Source-backed ONNX session construction from Ascent b2k.
 *
 * The detector, full recognizer and optional quick recognizer have distinct session options.
 * Tensor preprocessing and inference remain in separate b2k ports.
 */
internal object AscentOnnxSessionFactory {

    enum class Role {
        DETECTOR,
        RECOGNIZER,
        QUICK_RECOGNIZER,
    }

    data class SessionSettings(
        val intraOpThreads: Int,
        val interOpThreads: Int = 1,
        val cpuArena: Boolean,
        val memoryPatternOptimization: Boolean,
        val allowSpinning: Boolean,
    )

    data class Sessions(
        val detector: AscentInferenceSession,
        val recognizer: AscentInferenceSession,
        val quickRecognizer: AscentInferenceSession?,
        val detectorInputName: String,
        val recognizerInputName: String,
        val quickRecognizerInputName: String?,
    ) : AutoCloseable {

        override fun close() {
            runCatching { quickRecognizer?.close() }
            runCatching { recognizer.close() }
            runCatching { detector.close() }
        }
    }

    /**
     * Mirrors b2k.g(file, threads, cpuArena, memoryPattern, spin):
     * detector: CPU arena false, memory-pattern follows i2k.block;
     * recognizers: CPU arena true, memory-pattern false;
     * recognizer intra-op threads are 1 while the independent line-worker pool is enabled.
     */
    fun settings(
        role: Role,
        deviceProfile: AscentPaddleEngineManager.DeviceProfile,
    ): SessionSettings {
        val detector = role == Role.DETECTOR
        val intraOpThreads = if (!detector && deviceProfile.lines > 0) {
            1
        } else {
            deviceProfile.threads.coerceAtLeast(1)
        }

        return SessionSettings(
            intraOpThreads = intraOpThreads,
            cpuArena = !detector,
            memoryPatternOptimization = detector && deviceProfile.block,
            allowSpinning = deviceProfile.spin,
        )
    }

    fun open(
        environment: OrtEnvironment,
        file: File,
        settings: SessionSettings,
    ): OrtSession {
        require(file.isFile && file.length() > 0L) {
            "ONNX model is missing or empty"
        }

        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(settings.intraOpThreads)
            if (!settings.allowSpinning) {
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
            }
            options.addConfigEntry("mlas.disable_kleidiai", "1")
            options.setInterOpNumThreads(settings.interOpThreads)
            options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setCPUArenaAllocator(settings.cpuArena)
            options.setMemoryPatternOptimization(settings.memoryPatternOptimization)
            options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
            return environment.createSession(file.path, options)
        } finally {
            options.close()
        }
    }

    /**
     * Mirrors b2k.<init>: detector and full recognizer are required and constructed
     * transactionally. Quick recognizer initialization is optional and may fail without
     * preventing use of the full recognizer.
     */
    fun openSessions(
        environment: OrtEnvironment,
        detectorFile: File,
        recognizerFile: File,
        threads: Int,
        deviceProfile: AscentPaddleEngineManager.DeviceProfile,
        quickRecognizerFile: File? = null,
    ): Sessions {
        val profile = deviceProfile.copy(threads = threads.coerceAtLeast(1))

        val detectorRaw = open(
            environment,
            detectorFile,
            settings(Role.DETECTOR, profile),
        )

        val recognizerRaw = try {
            open(
                environment,
                recognizerFile,
                settings(Role.RECOGNIZER, profile),
            )
        } catch (error: Throwable) {
            runCatching { detectorRaw.close() }
            throw error
        }

        val quickRaw = quickRecognizerFile?.let { file ->
            runCatching {
                open(
                    environment,
                    file,
                    settings(Role.QUICK_RECOGNIZER, profile),
                )
            }.getOrNull()
        }

        val detector = AscentOrtInferenceSession(environment, detectorRaw)
        val recognizer = AscentOrtInferenceSession(environment, recognizerRaw)
        val quick = quickRaw?.let { AscentOrtInferenceSession(environment, it) }

        return try {
            Sessions(
                detector = detector,
                recognizer = recognizer,
                quickRecognizer = quick,
                detectorInputName = detector.inputNames.first(),
                recognizerInputName = recognizer.inputNames.first(),
                quickRecognizerInputName = quick?.inputNames?.first(),
            )
        } catch (error: Throwable) {
            runCatching { quick?.close() }
            runCatching { recognizer.close() }
            runCatching { detector.close() }
            throw error
        }
    }
}

/** b2k prepends CTC blank and a trailing space to each recognizer dictionary. */
internal object AscentOcrDictionary {
    const val CTC_BLANK = "blank"
    const val TRAILING_SPACE = " "

    fun withSpecialTokens(entries: List<String>): List<String> = buildList(entries.size + 2) {
        add(CTC_BLANK)
        addAll(entries)
        add(TRAILING_SPACE)
    }
}
