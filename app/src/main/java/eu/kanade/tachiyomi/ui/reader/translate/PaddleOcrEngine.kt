package eu.kanade.tachiyomi.ui.reader.translate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.nio.FloatBuffer
import java.util.LinkedHashMap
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

    override val id = when (profile) {
        PaddleOcrModelProfile.V5_MOBILE -> "pp-ocrv5-mobile-onnx-r3"
        PaddleOcrModelProfile.MANGA_V6 -> "pp-ocrv6-manga-v0.3-onnx-r1"
        PaddleOcrModelProfile.V6_TINY_QUICK -> "pp-ocrv6-tiny-quick-onnx-r1"
        PaddleOcrModelProfile.V6_TINY_DETECTOR -> "pp-ocrv6-tiny-det-small-rec-onnx-r1"
        PaddleOcrModelProfile.V6_SMALL -> "pp-ocrv6-small-onnx-r1"
        PaddleOcrModelProfile.V6 -> "paddle-v6-ort1.32.0-r3"
    }

    @Volatile
    private var latestOcrDiagnostics: OcrRunDiagnostics? = null

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    // KMK --> Ascent's weak-device rule (n9i).
    private val weakDevice: Boolean by lazy {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        !Process.is64Bit() || memory.totalMem < 5L * 1024L * 1024L * 1024L
    }
    private val maxInputPixels: Long by lazy { if (weakDevice) 700_000L else 2_000_000L }
    // KMK <--

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val sensitivity = currentCoroutineContext()[DetectionLevel]?.level ?: 0 // KMK
        try {
            val blocks = try {
                withMemoryRecovery {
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

    private fun run(bitmap: Bitmap, language: String, sensitivity: Int = 0): List<TextBlock> { // KMK
        val detectorRepository = detectorRepository()
        val recogniserRepository = when (profile) {
            PaddleOcrModelProfile.MANGA_V6 -> PaddleOcrMath.MANGA_REPO
            PaddleOcrModelProfile.V6_SMALL -> PaddleOcrMath.V6_SMALL_REC_REPO
            PaddleOcrModelProfile.V6_TINY_DETECTOR -> PaddleOcrMath.DEFAULT_REC_REPO.replace("tiny", "small")
            else -> PaddleOcrMath.recognitionRepo(language, mobileV5 = profile == PaddleOcrModelProfile.V5_MOBILE)
        }
        val manga = profile == PaddleOcrModelProfile.MANGA_V6
        val modelStarted = SystemClock.elapsedRealtime()
        val det = session(detectorRepository, if (manga) "det/manga_det.onnx" else "inference.onnx")
        val rec = session(recogniserRepository, if (manga) "rec/manga_rec.onnx" else "inference.onnx")
        val dictionary = dictionary(recogniserRepository, manga)
        val modelLoadMs = SystemClock.elapsedRealtime() - modelStarted

        val detectorStarted = SystemClock.elapsedRealtime()
        val boxes = detect(det, bitmap, confidenceThresholdPercent().coerceIn(0, 100) / 100f, sensitivity) // KMK
        val detectorMs = SystemClock.elapsedRealtime() - detectorStarted
        if (boxes.isEmpty()) {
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
        // Lines are read side by side, as Ascent reads them; the full recogniser is loaded only between passes.
        val picked = boxes.take(MAX_LINES)
        val readings: List<Pair<String, Float>> = if (cascade && !quickFirst) {
            val best = full
            AscentLinePool.map(picked) { recognise(best?.first ?: rec, bitmap, it, best?.second ?: dictionary) }
        } else {
            val quick = AscentLinePool.map(picked) { recognise(rec, bitmap, it, dictionary) }
            val unsure = if (quickFirst) {
                picked.indices.filterNot {
                    PaddleOcrMath.keepQuickReading(quick[it].first, quick[it].second, sensitivity)
                }
            } else {
                emptyList()
            }
            if (quickFirst) quickKept = picked.size - unsure.size
            val better = if (unsure.isEmpty()) null else full
            if (better == null) {
                quick
            } else {
                rereads = unsure.size
                val again = AscentLinePool.map(unsure) { recognise(better.first, bitmap, picked[it], better.second) }
                quick.toMutableList().also { merged -> unsure.forEachIndexed { i, at -> merged[at] = again[i] } }
            }
        }
        // KMK <--
        for ((box, reading) in picked.zip(readings)) {
            val (text, confidence) = reading // KMK
            val clean = text.trim()
            if (clean.isEmpty() || clean.none { it.isLetterOrDigit() }) continue
            // KMK -->
            // The detector's slope and the rotated outline travel with the text to every later stage.
            val outline = outlineOf(box)
            lines.add(
                TextBlock(
                    Rect(box.left, box.top, box.right, box.bottom),
                    readingOrder(clean, recogniserRepository),
                    confidence = confidence,
                    angle = TextGeometry.angleOf(outline),
                    corners = outline,
                ),
            )
            // KMK <--
        }
        val ordered = PaddleOcrMath.orderBlocks(lines)
        if (quickFirst) logcat(LogPriority.INFO) { "OCR quick pass: kept $quickKept, read again $rereads, level $sensitivity" } // KMK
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
            recogniserBoxes = boxes.take(MAX_LINES).size,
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
            lock.withLock {
                latestOcrDiagnostics = null
                withIOContext {
                    val detRepo = when (profile) {
                        PaddleOcrModelProfile.V5_MOBILE -> PaddleOcrMath.V5_DET_REPO
                        PaddleOcrModelProfile.MANGA_V6 -> PaddleOcrMath.MANGA_REPO
                        PaddleOcrModelProfile.V6_SMALL -> PaddleOcrMath.V6_SMALL_DET_REPO
                        else -> PaddleOcrMath.DET_REPO
                    }
                    val recRepo = when (profile) {
                        PaddleOcrModelProfile.MANGA_V6 -> PaddleOcrMath.MANGA_REPO
                        PaddleOcrModelProfile.V6_SMALL -> PaddleOcrMath.V6_SMALL_REC_REPO
                        PaddleOcrModelProfile.V6_TINY_DETECTOR -> PaddleOcrMath.DEFAULT_REC_REPO.replace("tiny", "small")
                        else -> PaddleOcrMath.recognitionRepo(
                            sourceLanguage,
                            mobileV5 = profile == PaddleOcrModelProfile.V5_MOBILE,
                        )
                    }
                    val manga = profile == PaddleOcrModelProfile.MANGA_V6
                    val modelStarted = SystemClock.elapsedRealtime()
                    val det = session(detRepo, if (manga) "det/manga_det.onnx" else "inference.onnx")
                    val rec = session(recRepo, if (manga) "rec/manga_rec.onnx" else "inference.onnx")
                    val dictionary = dictionary(recRepo, manga)
                    val modelLoadMs = SystemClock.elapsedRealtime() - modelStarted
                    val detectorStarted = SystemClock.elapsedRealtime()
                    val candidates = detect(
                        det,
                        bitmap,
                        confidenceThresholdPercent().coerceIn(0, 100) / 100f,
                        sensitivity, // KMK
                    )
                    val detectorMs = SystemClock.elapsedRealtime() - detectorStarted
                    val uncovered = candidates.asSequence()
                        .filterNot { isCoveredByExisting(it, alreadyRead) }
                        .take(MAX_LINES)
                        .toList()
                    val recogniserStarted = SystemClock.elapsedRealtime()
                    val lines = ArrayList<TextBlock>(uncovered.size)
                    // KMK -->
                    val readings = AscentLinePool.map(uncovered) { recognise(rec, bitmap, it, dictionary) }
                    for ((box, reading) in uncovered.zip(readings)) {
                        val (text, confidence) = reading
                        // KMK <--
                        val clean = text.trim()
                        if (clean.isEmpty() || clean.none { it.isLetterOrDigit() }) continue
                        val outline = outlineOf(box) // KMK
                        lines += TextBlock(
                            Rect(box.left, box.top, box.right, box.bottom),
                            readingOrder(clean, recRepo), // KMK
                            confidence = confidence,
                            angle = TextGeometry.angleOf(outline),
                            corners = outline,
                        )
                    }
                    val ordered = PaddleOcrMath.orderBlocks(lines)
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
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logcat(LogPriority.WARN, e) { "PP-OCR could not read the regions missed by ML Kit" }
        null
    }

    // KMK -->
    /** Reads each of [areas] as one line, without looking for lines first; null when the models cannot run. */
    suspend fun readAreas(bitmap: Bitmap, sourceLanguage: String, areas: List<Rect>): List<Pair<String, Float>>? = try {
        withMemoryRecovery {
            lock.withLock {
                withIOContext {
                    val manga = profile == PaddleOcrModelProfile.MANGA_V6
                    val recRepo = when (profile) {
                        PaddleOcrModelProfile.MANGA_V6 -> PaddleOcrMath.MANGA_REPO
                        PaddleOcrModelProfile.V6_SMALL -> PaddleOcrMath.V6_SMALL_REC_REPO
                        PaddleOcrModelProfile.V6_TINY_DETECTOR -> PaddleOcrMath.DEFAULT_REC_REPO.replace("tiny", "small")
                        else -> PaddleOcrMath.recognitionRepo(
                            sourceLanguage,
                            mobileV5 = profile == PaddleOcrModelProfile.V5_MOBILE,
                        )
                    }
                    val rec = session(recRepo, if (manga) "rec/manga_rec.onnx" else "inference.onnx")
                    val dictionary = dictionary(recRepo, manga)
                    val readings = areas.map { area ->
                        val quad = with(area) { intArrayOf(left, top, right, top, right, bottom, left, bottom) }
                        val box = PaddleOcrMath.Box(area.left, area.top, area.right, area.bottom, quad = quad)
                        recognise(rec, bitmap, box, dictionary)
                    }
                    markSessionUse()
                    readings
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        logcat(LogPriority.WARN, e) { "PP-OCR could not read the places past the balloons' edges" }
        null
    }
    // KMK <--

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
        // KMK -->
        // Every PP-OCR profile reads as Ascent does; the Manga model keeps its own post-processing.
        if (profile != PaddleOcrModelProfile.MANGA_V6) return detectLines(session, bitmap, detectorConfidenceThreshold, level)
        // KMK <--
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

    // KMK -->
    /** Ascent's detector (`b2k`): tilted lines as quadrilaterals. A careful reading lowers both floors. */
    private fun detectLines(session: OrtSession, bitmap: Bitmap, userFloor: Float, level: Int): List<PaddleOcrMath.Box> {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val input = AscentDetection.input(pixels, bitmap.width, bitmap.height, maxInputPixels.toInt())
        val shape = longArrayOf(1, 3, input.height.toLong(), input.width.toLong())
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(input.data), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { out ->
                val result = out[0] as OnnxTensor
                val size = result.info.shape
                val mapHeight = size[2].toInt()
                val mapWidth = size[3].toInt()
                val buffer = result.floatBuffer
                val map = FloatArray(buffer.remaining()).also { buffer.get(it) }
                AscentDetection.lines(
                    map = map,
                    mapWidth = mapWidth,
                    mapHeight = mapHeight,
                    width = input.sourceWidth,
                    height = input.sourceHeight,
                    textPixel = if (level >= 2) CAREFUL_TEXT_PIXEL else AscentDetection.TEXT_PIXEL,
                    boxScore = max(
                        if (level >= 2) CAREFUL_BOX_SCORE else AscentDetection.BOX_SCORE,
                        userFloor.toDouble(),
                    ),
                ).map { quad ->
                    val xs = IntArray(4) { quad[it * 2] }
                    val ys = IntArray(4) { quad[it * 2 + 1] }
                    PaddleOcrMath.Box(
                        xs.min().coerceIn(0, bitmap.width),
                        ys.min().coerceIn(0, bitmap.height),
                        xs.max().coerceIn(0, bitmap.width),
                        ys.max().coerceIn(0, bitmap.height),
                        TextGeometry.angleOf(quad.map(Int::toFloat)),
                        quad,
                    )
                }.filter { it.width > 2 && it.height > 2 }
            }
        }
    }

    /** Straightens a tilted line, turns a column flat and reads it, as Ascent does. */
    private fun recogniseLine(
        session: OrtSession,
        bitmap: Bitmap,
        box: PaddleOcrMath.Box,
        quad: IntArray,
        dictionary: List<String>,
    ): Pair<String, Float> {
        val pixels = IntArray(box.width * box.height)
        bitmap.getPixels(pixels, 0, box.width, box.left, box.top, box.width, box.height)
        val local = IntArray(8) { quad[it] - if (it % 2 == 0) box.left else box.top }
        val line = AscentLineCrop.cut(pixels, box.width, box.height, local) ?: return "" to 0f
        val first = recogniseInput(session, AscentLineCrop.input(line), dictionary)
        if (!line.turned || first.second >= UPRIGHT_ENOUGH) return first
        // A column may be turned the wrong way round: keep the reading the model is surer of.
        val second = recogniseInput(session, AscentLineCrop.input(line.upsideDown()), dictionary)
        return if (second.second > first.second) second else first
    }

    private fun recogniseInput(session: OrtSession, input: AscentLineCrop.Input, dictionary: List<String>): Pair<String, Float> {
        val shape = longArrayOf(1, 3, AscentLineCrop.HEIGHT.toLong(), input.width.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input.data), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { out ->
                @Suppress("UNCHECKED_CAST")
                val scores = (out[0].value as Array<Array<FloatArray>>)[0]
                return PaddleOcrMath.ctcDecode(scores, dictionary)
            }
        }
    }

    private fun outlineOf(box: PaddleOcrMath.Box): List<Float> =
        box.quad?.map(Int::toFloat) ?: TextGeometry.cornersFromBounds(
            box.left.toFloat(),
            box.top.toFloat(),
            box.right.toFloat(),
            box.bottom.toFloat(),
            box.angle,
        )
    // KMK <--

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
        // KMK -->
        box.quad?.let { return recogniseLine(session, bitmap, box, it, dictionary) }
        // KMK <--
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

    // KMK -->
    private fun isCached(repo: String, name: String): Boolean {
        val target = File(directory, "${repo.substringAfter('/')}/$name")
        val pinned = if (profile == PaddleOcrModelProfile.MANGA_V6) null else AscentModelRegistry.find(repo, name)
        val complete = if (pinned == null) target.length() > MIN_MODEL_BYTES else target.length() == pinned.size
        return target.isFile && complete
    }

    /** The detector, recogniser and dictionary this profile needs for [language], as (repository, file). */
    private fun modelFiles(language: String): List<Pair<String, String>> {
        require(profile == PaddleOcrModelProfile.V6_TINY_QUICK || profile == PaddleOcrModelProfile.V6_TINY_DETECTOR)
        val recogniser = if (profile == PaddleOcrModelProfile.V6_TINY_DETECTOR) {
            PaddleOcrMath.DEFAULT_REC_REPO.replace("tiny", "small")
        } else {
            PaddleOcrMath.recognitionRepo(language, mobileV5 = false)
        }
        return listOf(
            detectorRepository() to "inference.onnx",
            recogniser to "inference.onnx",
            recogniser to "inference.yml",
        )
    }

    /** True when nothing has to be downloaded before reading [language]. */
    fun modelsReady(language: String): Boolean = modelFiles(language).all { (repo, name) -> isCached(repo, name) }

    /** Downloads what is missing for [language]. */
    suspend fun downloadModels(language: String) {
        lock.withLock {
            withIOContext { modelFiles(language).forEach { (repo, name) -> file(repo, name) } }
        }
    }
    // KMK <--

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
    /** The Arabic-script model reads left to right: put its text back in reading order. */
    private fun readingOrder(text: String, repository: String): String =
        if (repository.contains("arabic_")) AscentRightToLeft.reorder(text) else text
    // KMK <--

    private fun detectorRepository(): String = when (profile) {
        PaddleOcrModelProfile.V5_MOBILE -> PaddleOcrMath.V5_DET_REPO
        PaddleOcrModelProfile.MANGA_V6 -> PaddleOcrMath.MANGA_REPO
        PaddleOcrModelProfile.V6_SMALL -> PaddleOcrMath.V6_SMALL_DET_REPO
        else -> PaddleOcrMath.DET_REPO
    }

    private fun session(repo: String, modelPath: String = "inference.onnx"): OrtSession {
        runtimeUnavailableReason?.let { error("ONNX Runtime is unavailable in this app build: $it") }
        val key = "$repo/$modelPath"
        sessions[key]?.let { return it }
        val created = try {
            OrtSession.SessionOptions().use { options ->
                val cpuThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                // KMK --> Lines are read side by side, so a recogniser run takes one thread (Ascent's b2k).
                val detector = PaddleOcrMath.isDetectorSession(repo, detectorRepository(), modelPath)
                options.setIntraOpNumThreads(if (detector) cpuThreads else 1)
                // KMK <--
                options.setInterOpNumThreads(1)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                // KMK --> Ascent's session settings (b2k).
                options.addConfigEntry("mlas.disable_kleidiai", "1")
                options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
                options.setCPUArenaAllocator(!detector)
                options.setMemoryPatternOptimization(detector && !weakDevice)
                // KMK <--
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
        val isDetector = PaddleOcrMath.isDetectorSession(repo, detectorRepository(), modelPath)
        if (isDetector) detectorSessionKey = key
        sessions[key] = created
        // KMK: the detector, the quick recogniser and the full one stay together; with two, loading the full
        // one closed the quick one and the next page had to load it again.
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
        // The manga profile has its own repository and pin; every other file follows Ascent's registry.
        val pinned = if (profile == PaddleOcrModelProfile.MANGA_V6) null else AscentModelRegistry.find(repo, name)
        if (isCached(repo, name)) return target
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
            val url = when {
                pinned != null -> pinned.url
                profile == PaddleOcrModelProfile.MANGA_V6 -> PaddleOcrMath.mangaModelUrl(name)
                else -> PaddleOcrMath.modelUrl(repo, name)
            }
            val request = Request.Builder().url(url).build()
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
            if (pinned != null) {
                check(pinned.matches(temporary)) { "Downloaded model $repo/$name does not match its SHA-256." }
            }
            if (target.exists()) check(target.delete()) { "Could not replace damaged model $repo/$name" }
            check(temporary.renameTo(target)) { "Could not publish model $repo/$name" }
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
        private val failedModelDownloads = HashMap<String, ModelFailure>()

        @Volatile private var runtimeUnavailableReason: String? = null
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

        private const val MAX_SESSIONS = 3 // KMK
        const val MIN_MODEL_BYTES = 1_024L
        const val MIN_DICTIONARY_ENTRIES = 16
        const val DET_MAX_SIDE = 1280
        const val MANGA_DET_MAX_SIDE = 960

        // KMK: longest side read without shrinking; one tall-page strip (1500 + 200 overlap) fits.
        const val DET_NATIVE_MAX_SIDE = 2048
        const val REC_HEIGHT = 48
        // KMK -->
        private const val UPRIGHT_ENOUGH = 0.9f
        private const val CAREFUL_TEXT_PIXEL = 0.18f
        private const val CAREFUL_BOX_SCORE = 0.3
        // KMK <--
        const val REC_MAX_WIDTH = 1600
        const val MAX_LINES = 160 // KMK: a strip of a dense notice page holds well over 80 lines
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

enum class PaddleOcrModelProfile { V6, V5_MOBILE, MANGA_V6, V6_TINY_QUICK, V6_TINY_DETECTOR, V6_SMALL }

// KMK -->
/** The reading level (0 fast, 1 medium, 2 accurate) of the page being read, carried to the detector. */
internal class DetectionLevel(val level: Int) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<DetectionLevel>
}
// KMK <--
