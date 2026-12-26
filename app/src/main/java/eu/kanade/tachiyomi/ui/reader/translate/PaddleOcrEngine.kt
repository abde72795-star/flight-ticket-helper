package eu.kanade.tachiyomi.ui.reader.translate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.nio.FloatBuffer
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Optional OCR with the open source PaddleOCR models (PP-OCR, Apache-2.0) run by ONNX Runtime.
 * Models are downloaded once from Hugging Face into app storage. Any failure (no network, bad model,
 * vertical text) falls back to [fallback] so the page is still read.
 */
class PaddleOcrEngine(
    private val context: Context,
    private val client: OkHttpClient,
    private val directory: File,
    private val fallback: OcrEngine,
    private val profile: PaddleOcrModelProfile = PaddleOcrModelProfile.V6,
    private val fallbackOnEmpty: Boolean = true,
    private val confidenceThresholdPercent: () -> Int = { 0 },
) : UncoveredOcrEngine {

    init {
        // One application-level callback mirrors Ascent's ComponentCallbacks2 listener.
        if (memoryCallbacksRegistered.compareAndSet(false, true)) {
            context.applicationContext.registerComponentCallbacks(PaddleOcrMemoryCallbacks)
        }
    }

    // KMK -->
    private val preferences: TranslationPreferences by injectLazy()

    /** A provider trial keeps its own cache entries, so its results can be compared with the CPU's. */
    override val id: String
        get() {
            val chosen = PaddleExecutionBackend.fromId(preferences.ocrOnnxBackend().get())
            return if (chosen == PaddleExecutionBackend.CPU) baseId else "$baseId+${chosen.id}"
        }

    private val baseId = when (profile) {
        PaddleOcrModelProfile.V5_MOBILE -> "pp-ocrv5-mobile-onnx-r3"
        PaddleOcrModelProfile.MANGA_V6 -> "pp-ocrv6-manga-v0.3-onnx-r1"
        PaddleOcrModelProfile.V6_TINY_QUICK -> "pp-ocrv6-tiny-quick-onnx-r1"
        PaddleOcrModelProfile.V6_TINY_DETECTOR -> "pp-ocrv6-tiny-det-small-rec-onnx-r1"
        PaddleOcrModelProfile.V6_SMALL -> "pp-ocrv6-small-onnx-r1"
        PaddleOcrModelProfile.V6 -> "paddle-v6-ort1.32.0-r3"
    }
    // KMK <--

    @Volatile
    private var latestOcrDiagnostics: OcrRunDiagnostics? = null

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val maxInputPixels: Long by lazy {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        if (!Process.is64Bit() || memory.totalMem < 5L * 1024L * 1024L * 1024L) 700_000L else 2_000_000L
    }

    // KMK -->
    private val manga get() = profile == PaddleOcrModelProfile.MANGA_V6
    private val detectorFile get() = if (manga) "det/manga_det.onnx" else "inference.onnx"
    private val recogniserFile get() = if (manga) "rec/manga_rec.onnx" else "inference.onnx"
    private val dictionaryFile get() = if (manga) "ppocrv6_dict.txt" else "inference.yml"

    private fun detectorRepository() = when (profile) {
        PaddleOcrModelProfile.V5_MOBILE -> PaddleOcrMath.V5_DET_REPO
        PaddleOcrModelProfile.MANGA_V6 -> PaddleOcrMath.MANGA_REPO
        PaddleOcrModelProfile.V6_SMALL -> PaddleOcrMath.V6_SMALL_DET_REPO
        else -> PaddleOcrMath.DET_REPO
    }

    private fun recogniserRepository(language: String) = when (profile) {
        PaddleOcrModelProfile.MANGA_V6 -> PaddleOcrMath.MANGA_REPO
        PaddleOcrModelProfile.V6_SMALL -> PaddleOcrMath.V6_SMALL_REC_REPO
        PaddleOcrModelProfile.V6_TINY_DETECTOR -> PaddleOcrMath.DEFAULT_REC_REPO.replace("tiny", "small")
        else -> PaddleOcrMath.recognitionRepo(language, mobileV5 = profile == PaddleOcrModelProfile.V5_MOBILE)
    }

    override suspend fun prefetchModels(sourceLanguage: String) = withIOContext {
        file(detectorRepository(), detectorFile)
        val recogniser = recogniserRepository(sourceLanguage)
        file(recogniser, recogniserFile)
        file(recogniser, dictionaryFile)
        Unit
    }

    override suspend fun warm(sourceLanguage: String) {
        withMemoryRecovery {
            lock.withLock {
                withIOContext {
                    val recogniser = recogniserRepository(sourceLanguage)
                    val wanted = listOf(
                        sessionKey(detectorRepository(), detectorFile),
                        sessionKey(recogniser, recogniserFile),
                    )
                    // A warm-up never pushes out a session another page is using.
                    if (sessions.size + wanted.count { it !in sessions.keys } <= MAX_SESSIONS) {
                        session(detectorRepository(), detectorFile)
                        session(recogniser, recogniserFile)
                        dictionary(recogniser, manga)
                    }
                }
            }
        }
        markSessionUse()
    }
    // KMK <--

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val sensitivity = currentCoroutineContext()[DetectionLevel]?.level ?: 0 // KMK
        try {
            val blocks = try {
                withMemoryRecovery {
                    withBackendFallback { // KMK
                        lock.withLock {
                            latestOcrDiagnostics = null
                            withIOContext {
                                run(bitmap, sourceLanguage, sensitivity).also {
                                    // KMK
                                    latestOcrDiagnostics?.let { diagnostics ->
                                        currentCoroutineContext()[OcrRunDiagnosticsCollector]?.add(diagnostics)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PageTranslationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "PaddleOCR failed" }
                if (fallbackOnEmpty) return fallback.recognise(bitmap, sourceLanguage)
                throw PageTranslationException("PaddleOCR could not recognise this page: ${e.message ?: e.javaClass.simpleName}", e)
            }
            return if (blocks.isEmpty() && fallbackOnEmpty) fallback.recognise(bitmap, sourceLanguage) else blocks
        } finally {
            markSessionUse()
        }
    }

    /**
     * Mirrors Ascent's low-memory recovery: release every resident recogniser, request GC,
     * and retry the same page once. The lock is acquired inside [operation], so it is released
     * before cached sessions are closed and cannot deadlock recovery.
     */
    private suspend fun <T> withMemoryRecovery(operation: suspend () -> T): T {
        try {
            return operation()
        } catch (first: OutOfMemoryError) {
            logcat(LogPriority.WARN, first) { "PaddleOCR ran out of memory; releasing sessions and retrying once" }
            releaseSessions()
            runCatching { Runtime.getRuntime().gc() }
            return try {
                operation()
            } catch (second: OutOfMemoryError) {
                throw PageTranslationException(
                    "OCR memory is insufficient after releasing cached recognisers; retry with a smaller image or later.",
                    second,
                )
            }
        }
    }

    // KMK -->
    /** A provider that fails while running is switched off and the page is read once more on the CPU. */
    private suspend fun <T> withBackendFallback(operation: suspend () -> T): T =
        try {
            operation()
        } catch (error: OrtException) {
            val released = lock.withLock {
                val accelerated = sessions.keys.any { !it.endsWith("/${PaddleExecutionBackend.CPU.name}") }
                if (accelerated) {
                    acceleratorsFailed = true
                    closeCachedSessions()
                }
                accelerated
            }
            if (!released) throw error
            logcat(LogPriority.WARN, error) { "ONNX provider failed while running; reading the page on the CPU" }
            currentCoroutineContext().ensureActive()
            operation()
        }
    // KMK <--

    private fun run(bitmap: Bitmap, language: String, sensitivity: Int = 0): List<TextBlock> { // KMK
        val detectorRepository = detectorRepository()
        val recogniserRepository = recogniserRepository(language)
        val modelStarted = SystemClock.elapsedRealtime()
        val det = session(detectorRepository, if (manga) "det/manga_det.onnx" else "inference.onnx")
        var modelLoadMs = SystemClock.elapsedRealtime() - modelStarted

        val detectorStarted = SystemClock.elapsedRealtime()
        val boxes = detect(det, bitmap, confidenceThresholdPercent().coerceIn(0, 100) / 100f, sensitivity) // KMK
        val detectorMs = SystemClock.elapsedRealtime() - detectorStarted
        if (boxes.isEmpty()) {
            latestOcrDiagnostics = OcrRunDiagnostics(
                engineId = id,
                profile = profile.name,
                language = language,
                detectorRepository = detectorRepository,
                recogniserRepository = "not-run",
                imageWidth = bitmap.width,
                imageHeight = bitmap.height,
                modelLoadMs = modelLoadMs,
                detectorMs = detectorMs,
                recogniserMs = 0L,
                detectedBoxes = 0,
                recogniserBoxes = 0,
                recognisedBlocks = 0,
                partialPass = false,
            )
            return emptyList()
        }
        // The manga-specialised PP-OCRv6 detector/recogniser is trained for Japanese and
        // Chinese manga, including vertical columns; it stays a manually selected engine.
        if (profile == PaddleOcrModelProfile.V6 && PaddleOcrMath.shouldFallbackForVerticalText(boxes)) {
            error("This PP-OCRv6 model is horizontal-only; choose PP-OCRv6 Manga for vertical Japanese/Chinese pages.")
        }

        // Load recognition weights only after detection proves there is text to read.
        val recogniserLoadStarted = SystemClock.elapsedRealtime()
        val rec = session(recogniserRepository, if (manga) "rec/manga_rec.onnx" else "inference.onnx")
        val dictionary = dictionary(recogniserRepository, manga)
        modelLoadMs += SystemClock.elapsedRealtime() - recogniserLoadStarted

        // KMK: diagnosis only, shows each tall column read upright and turned both ways.
        orientationLog?.let { log -> boxes.take(MAX_LINES).forEach { logOrientations(log, rec, bitmap, it, dictionary) } }

        val recogniserStarted = SystemClock.elapsedRealtime()
        val lines = ArrayList<TextBlock>()
        // KMK -->
        // Quick pass first, full recogniser only for lines the quick one is unsure about (Ascent's `sure`).
        val cascade = profile == PaddleOcrModelProfile.V6 && recogniserRepository == PaddleOcrMath.DEFAULT_REC_REPO
        val quickFirst = cascade && PaddleOcrMath.quickKeepThreshold(sensitivity) <= 1f
        val full: Pair<OrtSession, List<String>>? by lazy {
            if (!cascade) {
                null
            } else {
                try {
                    session(PaddleOcrMath.V6_SMALL_REC_REPO) to dictionary(PaddleOcrMath.V6_SMALL_REC_REPO, false)
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "Full recogniser unavailable, keeping quick readings" }
                    null
                }
            }
        }
        var quickKept = 0
        var rereads = 0
        // KMK <--
        // KMK -->
        // The cache holds two sessions, so loading the full recogniser closes the quick one:
        // every quick reading is taken before any line is read again.
        val readings = boxes.map { box ->
            if (cascade && !quickFirst) {
                full?.let { recognise(it.first, bitmap, box, it.second) } ?: recognise(rec, bitmap, box, dictionary)
            } else {
                recognise(rec, bitmap, box, dictionary)
            }
        }.toMutableList()
        if (quickFirst) {
            val unsure = readings.indices.filterNot {
                PaddleOcrMath.keepQuickReading(readings[it].first, readings[it].second, sensitivity)
            }
            quickKept = readings.size - unsure.size
            if (unsure.isNotEmpty()) {
                full?.let { better ->
                    for (index in unsure) {
                        readings[index] = recognise(better.first, bitmap, boxes[index], better.second)
                        rereads++
                    }
                }
            }
        }
        for ((index, box) in boxes.withIndex()) {
            val (text, confidence) = readings[index]
        // KMK <--
            val clean = text.trim()
            if (clean.isEmpty() || clean.none { it.isLetterOrDigit() }) continue
            // KMK -->
            // The detector's slope and the rotated outline travel with the text to every later stage.
            val outline = TextGeometry.cornersFromBounds(
                box.left.toFloat(),
                box.top.toFloat(),
                box.right.toFloat(),
                box.bottom.toFloat(),
                box.angle,
            )
            lines.add(
                TextBlock(
                    Rect(box.left, box.top, box.right, box.bottom),
                    clean,
                    confidence = confidence,
                    angle = TextGeometry.angleOf(outline),
                    corners = outline,
                ),
            )
            // KMK <--
        }
        val ordered = PaddleOcrMath.orderBlocks(lines)
        if (quickFirst) logcat(LogPriority.INFO) { "OCR quick pass: kept $quickKept, read again $rereads, level $sensitivity" } // KMK
        // KMK -->
        logcat(LogPriority.INFO) {
            "ONNX page: backend=${effectiveBackend(recogniserRepository, recogniserFile).name} detector=${detectorMs}ms " +
                "recogniser=${SystemClock.elapsedRealtime() - recogniserStarted}ms"
        }
        // KMK <--
        latestOcrDiagnostics = OcrRunDiagnostics(
            engineId = id,
            profile = profile.name,
            language = language,
            detectorRepository = detectorRepository,
            recogniserRepository = recogniserRepository,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            modelLoadMs = modelLoadMs,
            detectorMs = detectorMs,
            recogniserMs = SystemClock.elapsedRealtime() - recogniserStarted,
            detectedBoxes = boxes.size,
            recogniserBoxes = boxes.size,
            recognisedBlocks = ordered.size,
            partialPass = false,
        )
        return ordered
    }

    /**
     * Reads only detector regions that ML Kit (or an earlier OCR pass) did not already cover.
     *
     * Ascent's mixed-engine path keeps ML Kit's successful blocks and invokes its PP recogniser
     * only for remaining detected boxes. This avoids re-reading the whole page and avoids duplicate
     * translations for text that ML Kit already found.
     *
     * Returns null when the detector/model could not run; an empty list means the detector ran
     * successfully and found no uncovered regions.
     */
    override suspend fun recogniseUncovered(
        bitmap: Bitmap,
        sourceLanguage: String,
        alreadyRead: List<TextBlock>,
    ): List<TextBlock>? = try {
        withMemoryRecovery {
            val sensitivity = currentCoroutineContext()[DetectionLevel]?.level ?: 0 // KMK
            withBackendFallback { // KMK
                lock.withLock {
                    latestOcrDiagnostics = null
                    withIOContext {
                        val detRepo = detectorRepository()
                        val recRepo = recogniserRepository(sourceLanguage)
                        val modelStarted = SystemClock.elapsedRealtime()
                        val det = session(detRepo, if (manga) "det/manga_det.onnx" else "inference.onnx")
                        var modelLoadMs = SystemClock.elapsedRealtime() - modelStarted
                        val detectorStarted = SystemClock.elapsedRealtime()
                        val regionTrace = currentCoroutineContext()[OcrRegionDiagnosticsCollector]
                        val detectedPageBoxes = ArrayList<PaddleOcrMath.Box>()
                        var stripTop = 0
                        var stripIndex = 0
                        while (stripTop < bitmap.height) {
                            val lastStrip = stripTop + AUTO_DETECT_STRIP_HEIGHT + AUTO_DETECT_STRIP_OVERLAP >= bitmap.height
                            val stripHeight = if (lastStrip) bitmap.height - stripTop else AUTO_DETECT_STRIP_HEIGHT + AUTO_DETECT_STRIP_OVERLAP
                            val strip = if (stripTop == 0 && lastStrip) {
                                bitmap
                            } else {
                                Bitmap.createBitmap(bitmap, 0, stripTop, bitmap.width, stripHeight)
                            }
                            try {
                                val stripBoxes = try {
                                    detect(
                                        det,
                                        strip,
                                        confidenceThresholdPercent().coerceIn(0, 100) / 100f,
                                        sensitivity, // KMK
                                    )
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Throwable) {
                                    regionTrace?.add(
                                        "auto_strip=$stripIndex top=$stripTop height=$stripHeight outcome=detector-error " +
                                            "type=${error.javaClass.simpleName} fallback=full-page",
                                    )
                                    throw error
                                }
                                regionTrace?.add(
                                    "auto_strip=$stripIndex top=$stripTop height=$stripHeight detector_boxes=${stripBoxes.size}",
                                )
                                stripBoxes.filter { it.width > 0 && it.height > 0 }.forEach { box ->
                                    detectedPageBoxes += PaddleOcrMath.Box(
                                        box.left,
                                        box.top + stripTop,
                                        box.right,
                                        box.bottom + stripTop,
                                        box.angle,
                                    )
                                }
                            } finally {
                                if (strip !== bitmap) strip.recycle()
                            }
                            if (lastStrip) break
                            stripTop += AUTO_DETECT_STRIP_HEIGHT
                            stripIndex++
                        }
                        // Adjacent strips overlap deliberately. Merge only near-identical boxes from that overlap,
                        // retaining the detector angle from the best-matching original box.
                        val uniqueRects = RegionPlanner.deduplicateBoxes(
                            detectedPageBoxes.map { Rect(it.left, it.top, it.right, it.bottom) },
                        )
                        val candidates = uniqueRects.map { rect ->
                            val best = detectedPageBoxes.maxByOrNull { box ->
                                val width = (min(rect.right, box.right) - max(rect.left, box.left)).coerceAtLeast(0)
                                val height = (min(rect.bottom, box.bottom) - max(rect.top, box.top)).coerceAtLeast(0)
                                val shared = width.toLong() * height
                                val smaller = min(
                                    rect.width().toLong() * rect.height(),
                                    box.width.toLong() * box.height,
                                )
                                if (smaller <= 0L) 0f else shared.toFloat() / smaller.toFloat()
                            }
                            PaddleOcrMath.Box(rect.left, rect.top, rect.right, rect.bottom, best?.angle ?: 0f)
                        }
                        val detectorMs = SystemClock.elapsedRealtime() - detectorStarted
                        val uncovered = ArrayList<Pair<Int, PaddleOcrMath.Box>>()
                        var coveredByMlKit = 0
                        candidates.forEachIndexed { candidateIndex, candidate ->
                            if (isCoveredByExisting(candidate, alreadyRead)) {
                                coveredByMlKit++
                                regionTrace?.add(
                                    "auto_candidate=${candidateIndex + 1} box=[${candidate.left},${candidate.top},${candidate.right},${candidate.bottom}] outcome=already-covered-by-mlkit",
                                )
                            } else {
                                uncovered += candidateIndex to candidate
                            }
                        }
                        regionTrace?.add(
                            "auto_detection detected=${candidates.size} covered_by_mlkit=$coveredByMlKit uncovered=${uncovered.size} mlkit_lines=${alreadyRead.size}",
                        )
                        if (uncovered.isEmpty()) {
                            latestOcrDiagnostics = OcrRunDiagnostics(
                                engineId = id,
                                profile = profile.name,
                                language = sourceLanguage,
                                detectorRepository = detRepo,
                                recogniserRepository = "not-run",
                                imageWidth = bitmap.width,
                                imageHeight = bitmap.height,
                                modelLoadMs = modelLoadMs,
                                detectorMs = detectorMs,
                                recogniserMs = 0L,
                                detectedBoxes = candidates.size,
                                recogniserBoxes = 0,
                                recognisedBlocks = 0,
                                partialPass = true,
                            )
                            latestOcrDiagnostics?.let { diagnostics ->
                                currentCoroutineContext()[OcrRunDiagnosticsCollector]?.add(diagnostics)
                            }
                            markSessionUse()
                            return@withIOContext emptyList()
                        }
                        val recogniserLoadStarted = SystemClock.elapsedRealtime()
                        val rec = session(recRepo, if (manga) "rec/manga_rec.onnx" else "inference.onnx")
                        val dictionary = dictionary(recRepo, manga)
                        modelLoadMs += SystemClock.elapsedRealtime() - recogniserLoadStarted
                        val recogniserStarted = SystemClock.elapsedRealtime()
                        val lines = ArrayList<TextBlock>(uncovered.size)
                        var emptyRecognitions = 0
                        var invalidRecognitions = 0
                        var fallbackCrops = 0
                        var fallbackBlocks = 0
                        for ((ordinal, candidate) in uncovered.withIndex()) {
                            val (candidateIndex, box) = candidate
                            regionTrace?.add(
                                "auto_candidate=${candidateIndex + 1} box=[${box.left},${box.top},${box.right},${box.bottom}] state=sent-to-pp-recognizer",
                            )
                            val (text, confidence) = try {
                                recognise(rec, bitmap, box, dictionary)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Throwable) {
                                regionTrace?.add(
                                    "auto_candidate=${candidateIndex + 1} box=[${box.left},${box.top},${box.right},${box.bottom}] " +
                                        "outcome=recognizer-error remaining_unprocessed=${uncovered.size - ordinal} type=${error.javaClass.simpleName}",
                                )
                                throw error
                            }
                            val clean = text.trim()
                            if (clean.isEmpty() || clean.none { it.isLetterOrDigit() }) {
                                if (clean.isEmpty()) emptyRecognitions++ else invalidRecognitions++
                                regionTrace?.add(
                                    "auto_candidate=${candidateIndex + 1} box=[${box.left},${box.top},${box.right},${box.bottom}] " +
                                        "outcome=${if (clean.isEmpty()) "recognizer-empty" else "recognizer-symbol-only"} fallback=mlkit-roi",
                                )
                                // Keep PP-OCR's detected geometry as a guide, but let the configured
                                // local fallback engine read this exact expanded ROI before discarding it.
                                val recovered = recogniseFallbackCrop(bitmap, box, sourceLanguage)
                                fallbackCrops++
                                fallbackBlocks += recovered.size
                                lines += recovered
                                regionTrace?.add(
                                    "auto_candidate=${candidateIndex + 1} fallback=mlkit-roi blocks=${recovered.size}",
                                )
                                continue
                            }
                            val outline = TextGeometry.cornersFromBounds(
                                box.left.toFloat(),
                                box.top.toFloat(),
                                box.right.toFloat(),
                                box.bottom.toFloat(),
                                box.angle,
                            )
                            lines += TextBlock(
                                Rect(box.left, box.top, box.right, box.bottom),
                                clean,
                                confidence = confidence,
                                angle = TextGeometry.angleOf(outline),
                                corners = outline,
                            )
                            regionTrace?.add(
                                "auto_candidate=${candidateIndex + 1} box=[${box.left},${box.top},${box.right},${box.bottom}] " +
                                    "outcome=recognized chars=${clean.length} confidence=${confidence ?: -1f}",
                            )
                        }
                        val ordered = PaddleOcrMath.orderBlocks(lines)
                        regionTrace?.add(
                            "auto_recognition_summary detected=${candidates.size} covered=${coveredByMlKit} sent=${uncovered.size} " +
                                "empty=$emptyRecognitions symbol_only=$invalidRecognitions fallback_crops=$fallbackCrops " +
                                "fallback_blocks=$fallbackBlocks final_blocks=${ordered.size}",
                        )
                        latestOcrDiagnostics = OcrRunDiagnostics(
                            engineId = id,
                            profile = profile.name,
                            language = sourceLanguage,
                            detectorRepository = detRepo,
                            recogniserRepository = recRepo,
                            imageWidth = bitmap.width,
                            imageHeight = bitmap.height,
                            modelLoadMs = modelLoadMs,
                            detectorMs = detectorMs,
                            recogniserMs = SystemClock.elapsedRealtime() - recogniserStarted,
                            detectedBoxes = candidates.size,
                            recogniserBoxes = uncovered.size,
                            recognisedBlocks = ordered.size,
                            partialPass = true,
                        )
                        latestOcrDiagnostics?.let { diagnostics ->
                            currentCoroutineContext()[OcrRunDiagnosticsCollector]?.add(diagnostics)
                        }
                        markSessionUse()
                        ordered
                    }
                }
            } // KMK
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logcat(LogPriority.WARN, e) { "PP-OCR could not read the regions missed by ML Kit" }
        null
    }

    /**
     * Read one PP-detected ROI with the configured local fallback (ML Kit in Auto).
     * Expand its edges to restore letters clipped by the PP detector, and apply the pixel budget
     * during the crop operation so a full-resolution intermediate never spikes native memory.
     */
    private suspend fun recogniseFallbackCrop(
        bitmap: Bitmap,
        box: PaddleOcrMath.Box,
        sourceLanguage: String,
    ): List<TextBlock> {
        val padX = max(6, (box.width * 0.20f).roundToInt())
        val padY = max(6, (box.height * 0.25f).roundToInt())
        val left = (box.left - padX).coerceAtLeast(0)
        val top = (box.top - padY).coerceAtLeast(0)
        val right = (box.right + padX).coerceAtMost(bitmap.width)
        val bottom = (box.bottom + padY).coerceAtMost(bitmap.height)
        val cropWidth = right - left
        val cropHeight = bottom - top
        if (cropWidth < 4 || cropHeight < 4) return emptyList()

        val factor = RegionPlanner.scaleFactor(
            cropWidth,
            cropHeight,
            maxInputPixels,
            targetMaxSide = 5000f,
            maxEnlarge = 2f,
        )
        val crop = if (kotlin.math.abs(factor - 1f) > 0.01f) {
            Bitmap.createBitmap(
                bitmap,
                left,
                top,
                cropWidth,
                cropHeight,
                android.graphics.Matrix().apply { setScale(factor, factor) },
                true,
            )
        } else {
            Bitmap.createBitmap(bitmap, left, top, cropWidth, cropHeight)
        }
        try {
            val recognised = try {
                fallback.recognise(crop, sourceLanguage)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logcat(LogPriority.WARN, error) { "ML Kit ROI fallback failed for a PP-OCR detector box" }
                emptyList()
            } catch (error: LinkageError) {
                logcat(LogPriority.WARN, error) { "ML Kit ROI fallback linkage failed for a PP-OCR detector box" }
                emptyList()
            }
            return recognised.mapNotNull { block ->
                val mapped = Rect(
                    (block.box.left / factor).roundToInt() + left,
                    (block.box.top / factor).roundToInt() + top,
                    (block.box.right / factor).roundToInt() + left,
                    (block.box.bottom / factor).roundToInt() + top,
                )
                if (mapped.width() <= 0 || mapped.height() <= 0 ||
                    mapped.left < 0 || mapped.top < 0 || mapped.right > bitmap.width || mapped.bottom > bitmap.height
                ) {
                    null
                } else {
                    block.copy(
                        box = mapped,
                        corners = if (block.corners.size == 8) {
                            TextGeometry.offset(
                                TextGeometry.scale(block.corners, 1f / factor),
                                left.toFloat(),
                                top.toFloat(),
                            )
                        } else {
                            emptyList()
                        },
                    )
                }
            }
        } finally {
            if (!crop.isRecycled) crop.recycle()
        }
    }

    private fun isCoveredByExisting(
        candidate: PaddleOcrMath.Box,
        existing: List<TextBlock>,
    ): Boolean {
        if (existing.isEmpty()) return false
        // Estimate the union of all previous line boxes over this PP box. Several ML Kit lines
        // can cover one larger detector box; checking only the largest single intersection would
        // re-read an entire multi-line bubble and create duplicated translations.
        val grid = 8
        var covered = 0
        for (row in 0 until grid) {
            val y = candidate.top + ((row + 0.5f) / grid * candidate.height).toInt()
            for (column in 0 until grid) {
                val x = candidate.left + ((column + 0.5f) / grid * candidate.width).toInt()
                if (existing.any { it.box.contains(x, y) }) covered++
            }
        }
        return covered.toFloat() / (grid * grid) >= 0.90f
    }

    // KMK -->
    /**
     * Where lettering is, from the downloaded PP-OCRv6 detector alone (no recognition).
     * This helper is used only by Auto's region-first flow; a manual engine never calls it.
     */
    suspend fun locate(
        bitmap: Bitmap,
        sourceLanguage: String = TranslationLanguages.AUTO,
    ): List<Rect>? = try {
        withMemoryRecovery {
            val sensitivity = currentCoroutineContext()[DetectionLevel]?.level ?: 0 // KMK
            withBackendFallback { // KMK
                lock.withLock {
                    latestOcrDiagnostics = null
                    withIOContext {
                        val modelStarted = SystemClock.elapsedRealtime()
                        val detector = session(PaddleOcrMath.DET_REPO, "inference.onnx")
                        val modelLoadMs = SystemClock.elapsedRealtime() - modelStarted
                        val detectorStarted = SystemClock.elapsedRealtime()
                        val boxes = detect(detector, bitmap, 0f, sensitivity) // KMK
                        val detectorMs = SystemClock.elapsedRealtime() - detectorStarted
                        latestOcrDiagnostics = OcrRunDiagnostics(
                            engineId = id,
                            profile = profile.name,
                            language = sourceLanguage,
                            detectorRepository = PaddleOcrMath.DET_REPO,
                            recogniserRepository = "not-run",
                            imageWidth = bitmap.width,
                            imageHeight = bitmap.height,
                            modelLoadMs = modelLoadMs,
                            detectorMs = detectorMs,
                            recogniserMs = 0L,
                            detectedBoxes = boxes.size,
                            recogniserBoxes = 0,
                            recognisedBlocks = 0,
                            partialPass = true,
                        )
                        latestOcrDiagnostics?.let { diagnostics ->
                            currentCoroutineContext()[OcrRunDiagnosticsCollector]?.add(diagnostics)
                        }
                        boxes.map { Rect(it.left, it.top, it.right, it.bottom) }
                    }
                }
            } // KMK
        }.also { markSessionUse() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logcat(LogPriority.WARN, e) { "Text locator failed" }
        null
    }

    @Volatile
    var orientationLog: StringBuilder? = null

    private fun logOrientations(
        log: StringBuilder,
        session: OrtSession,
        bitmap: Bitmap,
        box: PaddleOcrMath.Box,
        dictionary: List<String>,
    ) {
        if (box.height <= box.width * 1.3f) return
        val crop = Bitmap.createBitmap(bitmap, box.left, box.top, box.width, box.height)
        try {
            val results = listOf(
                "0" to recogniseCrop(session, crop, dictionary),
                "90" to recogniseRotated(session, crop, 90f, dictionary),
                "270" to recogniseRotated(session, crop, 270f, dictionary),
            )
            log.append("[${box.left},${box.top},${box.right},${box.bottom}]")
            results.forEach { (degrees, result) ->
                log.append(" | $degrees: ${result.first} (${(result.second * 100).toInt()})")
            }
            log.append('\n')
        } finally {
            if (!crop.isRecycled) crop.recycle()
        }
    }
    // KMK <--

    private fun detect(session: OrtSession, bitmap: Bitmap, detectorConfidenceThreshold: Float, level: Int = 0): List<PaddleOcrMath.Box> {
        // Preserve the page aspect ratio. Pad only the tensor to a multiple of 32; never
        // stretch the source page to independent rounded width/height dimensions.
        // KMK -->
        // Pages arrive as strips of at most ~1700 px, so they are read at their own resolution: shrinking a
        // strip to 1280 px made the lines of dense paragraphs touch and most of them were never found.
        val profileSide = if (profile == PaddleOcrModelProfile.MANGA_V6) MANGA_DET_MAX_SIDE else DET_MAX_SIDE
        val maxSide = max(DET_NATIVE_MAX_SIDE, profileSide)
        // KMK <--
        val sourcePixels = bitmap.width.toLong() * bitmap.height.toLong()
        val pixelBudgetScale = if (sourcePixels > maxInputPixels) {
            kotlin.math.sqrt(maxInputPixels.toDouble() / sourcePixels).toFloat()
        } else {
            1f
        }
        val scale = min(1f, min(maxSide.toFloat() / max(bitmap.width, bitmap.height), pixelBudgetScale))
        val resizedWidth = max(32, (bitmap.width * scale).roundToInt())
        val resizedHeight = max(32, (bitmap.height * scale).roundToInt())
        val inputWidth = ceil(resizedWidth / 32f).toInt() * 32
        val inputHeight = ceil(resizedHeight / 32f).toInt() * 32
        val resized = Bitmap.createScaledBitmap(bitmap, resizedWidth, resizedHeight, true)
        val data = try {
            toTensorDataPadded(resized, inputWidth, inputHeight, DET_MEAN, DET_STD)
        } finally {
            if (resized !== bitmap) resized.recycle()
        }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 3, inputHeight.toLong(), inputWidth.toLong())).use { input ->
            session.run(mapOf(session.inputNames.first() to input)).use { out ->
                @Suppress("UNCHECKED_CAST")
                val map = (out[0].value as Array<Array<Array<FloatArray>>>)[0][0]
                // Remove padded rows/columns before connected-component post-processing.
                val prob = FloatArray(resizedWidth * resizedHeight)
                for (y in 0 until resizedHeight) {
                    System.arraycopy(map[y], 0, prob, y * resizedWidth, resizedWidth)
                }
                val sx = bitmap.width.toFloat() / resizedWidth
                val sy = bitmap.height.toFloat() / resizedHeight
                val manga = profile == PaddleOcrModelProfile.MANGA_V6
                val threshold = PaddleOcrMath.detectionThreshold(level, manga) // KMK
                // KMK: the level sets the floor; a confidence filter set by hand can only raise it.
                val levelFloor = PaddleOcrMath.detectionBoxScoreFloor(level)
                val minimumBoxScore = if (manga) max(0.25f, max(levelFloor, detectorConfidenceThreshold)) else max(levelFloor, detectorConfidenceThreshold)
                return PaddleOcrMath.detectBoxes(
                    prob = prob,
                    w = resizedWidth,
                    h = resizedHeight,
                    threshold = threshold,
                    minScore = minimumBoxScore,
                    unclip = if (manga) 1.5f else 1.3f,
                    minDensity = if (manga) 0.006f else 0.0065f,
                ).map {
                    PaddleOcrMath.Box(
                        (it.left * sx).roundToInt().coerceIn(0, bitmap.width),
                        (it.top * sy).roundToInt().coerceIn(0, bitmap.height),
                        (it.right * sx).roundToInt().coerceIn(0, bitmap.width),
                        (it.bottom * sy).roundToInt().coerceIn(0, bitmap.height),
                        TextGeometry.scaleAngle(it.angle, sx, sy), // KMK
                    )
                }.filter { it.width > 2 && it.height > 2 }
            }
        }
    }

    /** Normalise real pixels into the top-left of a zero-padded CHW tensor. */
    private fun toTensorDataPadded(bitmap: Bitmap, inputWidth: Int, inputHeight: Int, mean: FloatArray, std: FloatArray): FloatArray {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val plane = inputWidth * inputHeight
        val out = FloatArray(3 * plane)
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val p = pixels[y * bitmap.width + x]
                val i = y * inputWidth + x
                val b = (p and 0xFF) / 255f
                val g = ((p shr 8) and 0xFF) / 255f
                val r = ((p shr 16) and 0xFF) / 255f
                out[i] = (b - mean[0]) / std[0]
                out[plane + i] = (g - mean[1]) / std[1]
                out[2 * plane + i] = (r - mean[2]) / std[2]
            }
        }
        return out
    }

    private fun recognise(
        session: OrtSession,
        bitmap: Bitmap,
        box: PaddleOcrMath.Box,
        dictionary: List<String>,
    ): Pair<String, Float> {
        val vertical = box.height > box.width * 1.3f
        // KMK -->
        val grown = if (vertical) 0 else leadingGrowth(bitmap, box)
        val sourceCrop = Bitmap.createBitmap(bitmap, box.left - grown, box.top, box.width + grown, box.height)
        // KMK <--
        if (vertical && profile != PaddleOcrModelProfile.V6) {
            return try {
                val clockwise = recogniseRotated(session, sourceCrop, 270f, dictionary)
                val counterClockwise = recogniseRotated(session, sourceCrop, 90f, dictionary)
                if (clockwise.second >= counterClockwise.second) clockwise else counterClockwise
            } finally {
                sourceCrop.recycle()
            }
        }
        return try {
            recogniseCrop(session, sourceCrop, dictionary)
        } finally {
            sourceCrop.recycle()
        }
    }

    // KMK -->
    /** Columns to add on the left of a horizontal [box] so a cut first letter is read whole. */
    private fun leadingGrowth(bitmap: Bitmap, box: PaddleOcrMath.Box): Int {
        val stripWidth = minOf((box.height * 0.7f).roundToInt(), box.left)
        val margin = (box.height * 0.2f).roundToInt()
        val top = box.top + margin
        val height = box.height - 2 * margin
        if (stripWidth < 2 || height < 2) return 0
        val argb = IntArray(stripWidth * height)
        bitmap.getPixels(argb, 0, stripWidth, box.left - stripWidth, top, stripWidth, height)
        val gray = IntArray(argb.size) {
            val p = argb[it]
            ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
        }
        return PaddleOcrMath.leadingStrokeExtension(gray, stripWidth, height)
    }
    // KMK <--

    /** Evaluate both reading orientations only for vertical crops; keep the higher-confidence decode. */
    private fun recogniseRotated(
        session: OrtSession,
        source: Bitmap,
        degrees: Float,
        dictionary: List<String>,
    ): Pair<String, Float> {
        val matrix = android.graphics.Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        return try {
            recogniseCrop(session, rotated, dictionary)
        } finally {
            if (rotated !== source && !rotated.isRecycled) rotated.recycle()
        }
    }

    private fun recogniseCrop(session: OrtSession, crop: Bitmap, dictionary: List<String>): Pair<String, Float> {
        val maxWidth = if (profile == PaddleOcrModelProfile.V5_MOBILE || profile == PaddleOcrModelProfile.MANGA_V6) 3200 else REC_MAX_WIDTH
        val w = (REC_HEIGHT * crop.width.toFloat() / crop.height).roundToInt().coerceIn(16, maxWidth)
        val resized = Bitmap.createScaledBitmap(crop, w, REC_HEIGHT, true)
        val data = try {
            toTensorData(resized, w, REC_HEIGHT, REC_MEAN, REC_STD)
        } finally {
            if (resized !== crop) resized.recycle()
        }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 3, REC_HEIGHT.toLong(), w.toLong()))
            .use { input ->
                session.run(mapOf(session.inputNames.first() to input)).use { out ->
                    @Suppress("UNCHECKED_CAST")
                    val scores = (out[0].value as Array<Array<FloatArray>>)[0]
                    return PaddleOcrMath.ctcDecode(scores, dictionary)
                }
            }
    }

    /** CHW float data in BGR order (the channel order PaddleOCR was trained with), normalised with [mean]/[std]. */
    private fun toTensorData(bitmap: Bitmap, w: Int, h: Int, mean: FloatArray, std: FloatArray): FloatArray {
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val plane = w * h
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = pixels[i]
            val b = (p and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val r = ((p shr 16) and 0xFF) / 255f
            out[i] = (b - mean[0]) / std[0]
            out[plane + i] = (g - mean[1]) / std[1]
            out[2 * plane + i] = (r - mean[2]) / std[2]
        }
        return out
    }

    /**
     * Parse and validate the model's CTC dictionary before caching it. A truncated YAML/text
     * dictionary otherwise creates a persistent false OCR failure even though the ONNX file
     * itself loaded correctly. Corrupt dictionaries are removed and use the same bounded retry
     * policy as a corrupt model file.
     */
    private fun dictionary(repo: String, manga: Boolean): List<String> =
        dictionaries.getOrPut(repo) {
            val fileName = if (manga) "ppocrv6_dict.txt" else "inference.yml"
            val dictionaryFile = file(repo, fileName)
            try {
                val entries = if (manga) {
                    dictionaryFile.readLines().filter(String::isNotBlank)
                } else {
                    PaddleOcrMath.parseDictionary(dictionaryFile.readText())
                }
                check(entries.size >= MIN_DICTIONARY_ENTRIES) {
                    "OCR dictionary $repo/$fileName has only ${entries.size} entries."
                }
                entries
            } catch (error: Exception) {
                dictionaryFile.delete()
                val key = "$repo/$fileName"
                val now = SystemClock.elapsedRealtime()
                val previous = failedModelDownloads[key]
                val delay = if (previous == null) 30_000L else (previous.retryDelayMs * 2L).coerceAtMost(600_000L)
                failedModelDownloads[key] = ModelFailure(now + delay, delay)
                throw IllegalStateException(
                    "Could not load a valid OCR dictionary for $repo/$fileName; retry in ${delay / 1000L}s.",
                    error,
                )
            }
        }

    // KMK -->
    private fun effectiveBackend(repo: String, modelPath: String): PaddleExecutionBackend {
        val chosen = PaddleExecutionBackend.fromId(preferences.ocrOnnxBackend().get())
        val unusable = acceleratorsFailed || "$repo/$modelPath/${chosen.name}" in unusableSessions
        return if (unusable) PaddleExecutionBackend.CPU else chosen
    }

    private fun sessionKey(repo: String, modelPath: String) =
        "$repo/$modelPath/${effectiveBackend(repo, modelPath).name}"

    private fun configure(options: OrtSession.SessionOptions, backend: PaddleExecutionBackend) {
        options.setInterOpNumThreads(1)
        options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        val cores = Runtime.getRuntime().availableProcessors()
        when (backend) {
            PaddleExecutionBackend.CPU -> options.setIntraOpNumThreads(cores.coerceIn(2, 4))
            PaddleExecutionBackend.XNNPACK -> {
                // XNNPACK has its own thread pool; ORT's must not compete with it.
                options.setIntraOpNumThreads(1)
                options.addXnnpack(mapOf("intra_op_num_threads" to cores.coerceIn(1, 4).toString()))
            }
            PaddleExecutionBackend.NNAPI -> {
                options.setIntraOpNumThreads(cores.coerceIn(2, 4)) // for the nodes left on the CPU
                options.addNnapi() // no flags: no FP16, CPU fallback inside NNAPI stays allowed
            }
        }
    }

    /** Null when the provider cannot build this model; the caller then uses the CPU. */
    private fun createAcceleratedSession(model: File, backend: PaddleExecutionBackend): OrtSession? {
        val started = SystemClock.elapsedRealtime()
        return try {
            val provider = if (backend == PaddleExecutionBackend.XNNPACK) OrtProvider.XNNPACK else OrtProvider.NNAPI
            check(provider in OrtEnvironment.getAvailableProviders()) { "$provider is not in this ONNX Runtime build" }
            OrtSession.SessionOptions().use { options ->
                configure(options, backend)
                env.createSession(model.absolutePath, options)
            }.also {
                logcat(LogPriority.INFO) {
                    "ONNX session ${model.parentFile?.name}/${model.name}: ${backend.name} created in " +
                        "${SystemClock.elapsedRealtime() - started}ms"
                }
            }
        } catch (error: LinkageError) {
            logcat(LogPriority.WARN, error) { "ONNX ${backend.name} unavailable for ${model.name}; using the CPU" }
            null
        } catch (error: Exception) {
            logcat(LogPriority.WARN, error) { "ONNX ${backend.name} unavailable for ${model.name}; using the CPU" }
            null
        }
    }
    // KMK <--

    private fun session(repo: String, modelPath: String = "inference.onnx"): OrtSession {
        runtimeUnavailableReason?.let { error("ONNX Runtime is unavailable in this app build: $it") }
        // KMK -->
        val backend = effectiveBackend(repo, modelPath)
        val key = "$repo/$modelPath/${backend.name}"
        sessions[key]?.let { return it }
        if (backend != PaddleExecutionBackend.CPU) {
            // Downloaded outside the attempt: a download failure says nothing about the provider.
            val accelerated = createAcceleratedSession(file(repo, modelPath), backend)
            if (accelerated != null) return cache(repo, modelPath, key, accelerated)
            unusableSessions.add(key)
            return session(repo, modelPath) // now resolves to the CPU, under the CPU key
        }
        val started = SystemClock.elapsedRealtime()
        // KMK <--
        val created = try {
            OrtSession.SessionOptions().use { options ->
                configure(options, PaddleExecutionBackend.CPU) // KMK
                env.createSession(file(repo, modelPath).absolutePath, options)
            }
        } catch (error: LinkageError) {
            runtimeUnavailableReason = error.message ?: error.javaClass.simpleName
            closeCachedSessions()
            throw error
        } catch (error: Exception) {
            // A non-empty but invalid ONNX file must be removed before the next download attempt.
            val modelFile = File(directory, "${repo.substringAfter('/')}/$modelPath")
            if (modelFile.isFile) {
                modelFile.delete()
                val failureKey = "$repo/$modelPath"
                val now = SystemClock.elapsedRealtime()
                val previous = failedModelDownloads[failureKey]
                if (previous == null) {
                    failedModelDownloads[failureKey] = ModelFailure(now + 30_000L, 30_000L)
                }
            }
            // Ascent releases cached recognisers after a model load failure before backing off.
            closeCachedSessions()
            throw error
        }
        // KMK -->
        logcat(LogPriority.INFO) {
            "ONNX session $repo/$modelPath: CPU created in ${SystemClock.elapsedRealtime() - started}ms"
        }
        return cache(repo, modelPath, key, created)
    }

    private fun cache(repo: String, modelPath: String, key: String, created: OrtSession): OrtSession {
        // KMK <--
        val detectorRepo = detectorRepository()
        val isDetector = PaddleOcrMath.isDetectorSession(repo, detectorRepo, modelPath)
        if (isDetector) detectorSessionKey = key
        sessions[key] = created
        while (sessions.size > MAX_SESSIONS) {
            val victim = sessions.keys.firstOrNull { it != detectorSessionKey && it != key }
                ?: sessions.keys.firstOrNull { it != detectorSessionKey }
                ?: break
            sessions.remove(victim)?.close()
            // The dictionaries are small, but retain one per language profile otherwise.
            // Ascent releases the recogniser objects as well; rebuild a dictionary lazily
            // when that language family becomes active again.
            dictionaries.clear()
        }
        return created
    }

    /** Release ONNX sessions after severe memory pressure or when this engine is retired. */
    suspend fun releaseSessions() {
        releaseSharedSessions()
    }

    /**
     * Uses a verified private model copy when available; otherwise downloads to a temporary file.
     * Failures use Ascent's bounded exponential delay (30s, 60s, ... capped at 10 minutes),
     * avoiding repeated expensive network/model initialisation attempts on every page.
     */
    private fun file(repo: String, name: String): File {
        val target = File(directory, "${repo.substringAfter('/')}/$name")
        // KMK --> One download per file at a time: warm-up fetches outside the OCR lock.
        return synchronized(fileLocks.getOrPut(target.absolutePath) { Any() }) { prepareFile(repo, name, target) }
    }

    private fun prepareFile(repo: String, name: String, target: File): File {
        val model = OcrModelManifest.get(context).require(repo, name)
        if (target.length() > MIN_MODEL_BYTES && OcrModelIntegrity.isTrusted(target, model.sha256)) return target
        // KMK <--
        check(target.parentFile?.exists() == true || target.parentFile?.mkdirs() == true) {
            "Could not create model directory for $repo"
        }
        val key = "$repo/$name"
        val now = SystemClock.elapsedRealtime()
        failedModelDownloads[key]?.let { failure ->
            if (now < failure.retryAtMs) {
                val waitSeconds = ((failure.retryAtMs - now) / 1000L).coerceAtLeast(1L)
                error("Model $repo/$name is temporarily unavailable; retry in ${waitSeconds}s.")
            }
        }

        val temporary = File(target.parentFile, "${target.name}.part")

        try {
            // OCR weights are deliberately never loaded from APK assets; the app downloads
            // each model into app-private files on first use, as Ascent does.
            temporary.delete()
            val request = Request.Builder().url(model.url).build()
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Model download failed: HTTP ${response.code} ($repo)" }
                val body = response.body ?: error("Empty model download response ($repo/$name)")
                temporary.outputStream().use { output ->
                    body.byteStream().use { input -> input.copyTo(output) }
                }
            }

            check(temporary.isFile && temporary.length() > MIN_MODEL_BYTES) {
                "Downloaded model $repo/$name is empty or truncated."
            }
            OcrModelIntegrity.publish(temporary, target, model.sha256) // KMK
            failedModelDownloads.remove(key)
            return target
        } catch (error: Exception) {
            temporary.delete()
            val previous = failedModelDownloads[key]
            val delay = if (previous == null) 30_000L else (previous.retryDelayMs * 2L).coerceAtMost(600_000L)
            failedModelDownloads[key] = ModelFailure(now + delay, delay)
            throw IllegalStateException(
                "Could not prepare OCR model $repo/$name; retry in ${delay / 1000L}s: ${error.message}",
                error,
            )
        }
    }

    companion object {
        // One process-wide registry, as in Ascent: at most the current detector and one recogniser
        // are retained across every Paddle profile (Auto, Tiny Quick, Small, V5 and Manga).
        private val sessions = LinkedHashMap<String, OrtSession>(4, 0.75f, true)
        private var detectorSessionKey: String? = null
        private val dictionaries = HashMap<String, List<String>>()
        private data class ModelFailure(val retryAtMs: Long, val retryDelayMs: Long)
        private val failedModelDownloads = ConcurrentHashMap<String, ModelFailure>()
        private val fileLocks = ConcurrentHashMap<String, Any>()

        @Volatile private var runtimeUnavailableReason: String? = null

        // KMK -->
        /** Session keys a provider could not build, and whether one failed while running. Not retried. */
        private val unusableSessions: MutableSet<String> = ConcurrentHashMap.newKeySet()

        @Volatile private var acceleratorsFailed = false
        // KMK <--
        private val lock = Mutex()
        private val memoryCallbacksRegistered = AtomicBoolean(false)
        private val memoryReleaseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile private var lastSessionUseAtMs = SystemClock.elapsedRealtime()

        private fun markSessionUse() {
            lastSessionUseAtMs = SystemClock.elapsedRealtime()
        }

        internal fun releaseForMemoryPressure(reason: String) {
            memoryReleaseScope.launch {
                runCatching { releaseSharedSessions() }
                    .onFailure { logcat(LogPriority.WARN, it) { "Could not release Paddle OCR sessions after $reason" } }
            }
        }

        private fun closeCachedSessions() {
            sessions.values.forEach { session -> runCatching { session.close() } }
            sessions.clear()
            dictionaries.clear()
            detectorSessionKey = null
        }

        private suspend fun releaseSharedSessions() {
            lock.withLock {
                closeCachedSessions()
            }
        }

        internal fun shouldReleaseForTrimMemory(): Boolean =
            SystemClock.elapsedRealtime() - lastSessionUseAtMs > 30_000L

        const val MIN_MODEL_BYTES = 1_024L
        const val MAX_SESSIONS = 2
        const val MIN_DICTIONARY_ENTRIES = 16
        const val DET_MAX_SIDE = 1280
        const val MANGA_DET_MAX_SIDE = 960

        // KMK: longest side read without shrinking; one tall-page strip (1500 + 200 overlap) fits.
        const val DET_NATIVE_MAX_SIDE = 2048
        const val REC_HEIGHT = 48
        const val REC_MAX_WIDTH = 1600
        const val AUTO_DETECT_STRIP_HEIGHT = 1500
        const val AUTO_DETECT_STRIP_OVERLAP = 100
        const val MAX_LINES = 160 // Bounds optional orientation diagnostics only, never recognised candidates.
        val DET_MEAN = floatArrayOf(0.406f, 0.456f, 0.485f)
        val DET_STD = floatArrayOf(0.225f, 0.224f, 0.229f)
        val REC_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
        val REC_STD = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}

private object PaddleOcrMemoryCallbacks : ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    override fun onLowMemory() {
        PaddleOcrEngine.releaseForMemoryPressure("onLowMemory")
    }

    override fun onTrimMemory(level: Int) {
        if (
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && PaddleOcrEngine.shouldReleaseForTrimMemory())
        ) {
            PaddleOcrEngine.releaseForMemoryPressure("onTrimMemory($level)")
        }
    }
}

// KMK -->
/** ONNX Runtime execution provider of the Paddle sessions. One per session, never combined. */
private enum class PaddleExecutionBackend(val id: String) {
    CPU("cpu"),
    XNNPACK("xnnpack"),
    NNAPI("nnapi"),
    ;

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id } ?: CPU
    }
}
// KMK <--

enum class PaddleOcrModelProfile { V6, V5_MOBILE, MANGA_V6, V6_TINY_QUICK, V6_TINY_DETECTOR, V6_SMALL }

// KMK -->
/** The reading level (0 fast, 1 medium, 2 accurate) of the page being read, carried to the detector. */
internal class DetectionLevel(val level: Int) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<DetectionLevel>
}
// KMK <--
