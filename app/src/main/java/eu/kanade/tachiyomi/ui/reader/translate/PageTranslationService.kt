package eu.kanade.tachiyomi.ui.reader.translate

import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.os.Process
import android.os.SystemClock
import android.widget.Toast
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore
import eu.kanade.tachiyomi.ui.reader.translate.font.FontStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okio.Buffer
import okio.BufferedSource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Entry point of the page translation pipeline:
 * cache lookup, OCR, translation through the selected provider, rendering, cache write.
 * The original page is never modified.
 */
object PageTranslationService {

    sealed interface Status {
        data object Idle : Status
        enum class Stage { OCR, TRANSLATING, RENDERING }
        data class Working(val pages: Int, val stage: Stage = Stage.OCR) : Status
        data class Done(val cached: Boolean) : Status
        data class Failed(val message: String) : Status
    }

    private val application: Application by injectLazy()
    private val preferences: TranslationPreferences by injectLazy()
    private val textStyle: TextStylePreferences by injectLazy()
    private val fonts: FontStore by injectLazy()
    private val profiles: AiProfileStore by injectLazy()
    private val translator: TextTranslator by injectLazy()
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Per-region OCR input budget, following Ascent's 64-bit / total-RAM policy:
     * 700k pixels on 32-bit or devices below 5 GiB RAM; 2M pixels otherwise.
     */
    private val maxOcrRegionPixels: Long by lazy {
        val memory = ActivityManager.MemoryInfo()
        application.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        val lowMemory = !Process.is64Bit() || memory.totalMem < 5L * 1024L * 1024L * 1024L
        if (lowMemory) 700_000L else 2_000_000L
    }

    /** Original and translated text of the page translated last, for the reader window. */
    data class RecentPage(val items: List<Pair<String, String>>, val profileName: String, val usedVision: Boolean)

    /** Rendered result of a hand-selected bubble; null image means the selected region failed. */
    data class RegionResult(val success: Boolean, val failure: String?)

    private val _recent = MutableStateFlow<RecentPage?>(null)
    val recent: StateFlow<RecentPage?> = _recent

    @Serializable
    private class StoredBlock(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val original: String,
        val translated: String,
        val id: String = "",
        val readingOrder: Int = 0,
        val verticalSource: Boolean = false,
        // KMK -->
        val angle: Float = 0f,
        val corners: List<Float> = emptyList(),
        // KMK <--
    )

    /** Recognised text and its translation, kept apart from the drawn image so a new font needs no new request. */
    private val blocksCache: TranslatedPageCache by lazy {
        TranslatedPageCache(File(application.cacheDir, "translated_blocks"), maxBytes = { BLOCKS_CACHE_BYTES })
    }

    private fun titleMemoryFile(seriesId: Long): File =
        File(File(application.cacheDir, "ocr_title_memory").apply { mkdirs() }, "$seriesId.json")

    private fun readTitleMemory(seriesId: Long): MutableList<RepeatedTitleEntry> {
        val file = titleMemoryFile(seriesId)
        if (!file.isFile) return mutableListOf()
        return runCatching {
            json.decodeFromString<List<RepeatedTitleEntry>>(file.readText(Charsets.UTF_8)).toMutableList()
        }.getOrDefault(mutableListOf())
    }

    private fun writeTitleMemory(seriesId: Long, entries: List<RepeatedTitleEntry>) {
        if (entries.isEmpty()) return
        val file = titleMemoryFile(seriesId)
        val temporary = File(file.parentFile, file.name + ".tmp")
        runCatching {
            temporary.writeText(json.encodeToString(entries), Charsets.UTF_8)
            if (!temporary.renameTo(file)) {
                file.delete()
                temporary.renameTo(file)
            }
        }.onFailure {
            temporary.delete()
            logcat(LogPriority.WARN, it) { "Could not persist repeated OCR title memory" }
        }
    }

    // KMK -->
    private val cleanBackground by lazy { CleanBackground(File(application.cacheDir, "translated_clean")) }

    // KMK -->
    /** Runs the page analysis beside OCR. */
    private val analysisScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // KMK -->
    @Volatile private var readerVisible = true
    private var idleRelease: kotlinx.coroutines.Job? = null

    /**
     * Called as the reader goes out of or comes back into sight. Once it has been out of sight and nothing is
     * being read, the OCR and eraser models are released, so the app no longer holds their memory and threads.
     */
    @Synchronized
    fun onReaderVisible(visible: Boolean) {
        readerVisible = visible
        idleRelease?.cancel()
        if (visible) return
        idleRelease = analysisScope.launch {
            repeat(IDLE_RELEASE_TRIES) {
                delay(IDLE_RELEASE_STEP_MS)
                if (readerVisible) return@launch
                if (running.value == 0 && _lookaheadInProgress.value == 0) {
                    PaddleOcrEngine.releaseForMemoryPressure("reader out of sight")
                    HayaiEraser.release()
                    return@launch
                }
            }
        }
    }
    // KMK <--
    // KMK <--

    /** Bubbles the reader circled by hand, kept per page image and target language. */
    private val manualCache by lazy {
        TranslatedPageCache(File(application.cacheDir, "translated_manual"), maxBytes = { 4L * 1024 * 1024 })
    }

    private val manualCacheLock = Mutex()

    private fun manualKey(imageHash: String, target: String) = TranslatedPageCache.sha256("$imageHash|$target")

    private fun manualBlocks(imageHash: String, target: String): List<StoredBlock> =
        manualCache.get(manualKey(imageHash, target))?.let {
            runCatching { json.decodeFromString<List<StoredBlock>>(String(it, Charsets.UTF_8)) }.getOrNull()
        }.orEmpty()

    /** A circled bubble replaces whatever the page reading had put in the same place. */
    private fun withManual(blocks: List<TranslatedBlock>, manual: List<StoredBlock>): List<TranslatedBlock> {
        if (manual.isEmpty()) return blocks
        val added = manual.map {
            TranslatedBlock(Rect(it.left, it.top, it.right, it.bottom), it.original, it.translated, it.id, it.readingOrder, it.verticalSource, it.angle, it.corners) // KMK
        }
        return blocks.filterNot { block -> added.any { Rect.intersects(it.box, block.box) } } + added
    }

    /**
     * Reads and translates only the part of the page inside the given fractions of its size.
     * Returns null on success, otherwise the message to show.
     */
    suspend fun translateRegion(
        bytes: ByteArray,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        shape: List<Float>? = null,
        onTranslationReady: () -> Unit = {},
    ): RegionResult {
        val active = running.updateAndGet { it + 1 }
        _status.value = Status.Working(active, Status.Stage.OCR)
        var success = false
        try {
            val result = withIOContext { readRegion(bytes, left, top, right, bottom, shape, onTranslationReady) }
            success = result.success
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Selection translation failed" }
            return RegionResult(false, e.message ?: e.javaClass.simpleName)
        } finally {
            val leftRunning = running.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (leftRunning == 0) {
                if (success) _status.value = Status.Done(cached = false)
                else if (_status.value is Status.Working) _status.value = Status.Idle
            } else {
                _status.value = Status.Working(leftRunning)
            }
        }
    }

    private suspend fun readRegion(
        bytes: ByteArray,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        shape: List<Float>?,
        onTranslationReady: () -> Unit,
    ): RegionResult {
        val source = preferences.sourceLanguage().get()
        val ocrLanguage = preferences.ocrRecognitionLanguage().get().let { if (it == TranslationLanguages.AUTO) source else it }
        val target = preferences.targetLanguage().get()
        val bitmap = decode(bytes)
        try {
            val x = (left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
            val y = (top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
            val width = ((right - left) * bitmap.width).toInt().coerceIn(1, bitmap.width - x)
            val height = ((bottom - top) * bitmap.height).toInt().coerceIn(1, bitmap.height - y)
            if (width < 16 || height < 16) return RegionResult(false, "التحديد صغير جدا")
            // Read the circled patch with every help that is cheap: a margin so no letter is cut, a larger
            // copy for small lettering, then the plain tight crop. Only lines centred inside the circle count.
            var lines: List<TextBlock> = emptyList()
            var scale = 1f
            var originX = x
            var originY = y
            for ((margin, enlarge) in listOf(0.12f to true, 0f to false)) {
                val padX = (width * margin).toInt()
                val padY = (height * margin).toInt()
                val areaX = (x - padX).coerceAtLeast(0)
                val areaY = (y - padY).coerceAtLeast(0)
                val areaW = (x + width + padX).coerceAtMost(bitmap.width) - areaX
                val areaH = (y + height + padY).coerceAtMost(bitmap.height) - areaY
                val base = Bitmap.createBitmap(bitmap, areaX, areaY, areaW, areaH)
                val targetScale = if (enlarge) (900f / maxOf(areaW, areaH)).coerceIn(1f, 3f) else 1f
                val areaPixels = areaW.toLong() * areaH.toLong()
                val budgetScale = kotlin.math.sqrt(maxOcrRegionPixels.toDouble() / areaPixels).toFloat()
                // The same cap also downscales a huge hand selection; it is not only an enlargement cap.
                val factor = min(targetScale, budgetScale).coerceAtLeast(0.05f)
                val input = if (kotlin.math.abs(factor - 1f) > 0.01f) {
                    Bitmap.createScaledBitmap(
                        base,
                        max(16, (areaW * factor).roundToInt()),
                        max(16, (areaH * factor).roundToInt()),
                        true,
                    )
                } else {
                    base
                }
                gate.acquire { -1 }
                var held = true
                val read = try {
                    recogniseWithRetry(input, ocrLanguage, OCR_LEVEL_ACCURATE) {
                        held = false
                        gate.release()
                        gate.acquire { -1 }
                        held = true
                    }
                } finally {
                    if (held) gate.release()
                    if (input !== base) input.recycle()
                    base.recycle()
                }.filter { it.text.isNotBlank() }
                val circle = Rect(
                    ((x - areaX) * factor).toInt(),
                    ((y - areaY) * factor).toInt(),
                    ((x - areaX + width) * factor).toInt(),
                    ((y - areaY + height) * factor).toInt(),
                ).apply { inset(-(width * factor * 0.04f).toInt(), -(height * factor * 0.04f).toInt()) }
                // KMK -->
                // A drawn shape (a heart, a circle, any outline) keeps only the lines that lie inside it.
                val inside = read.filter { circle.contains(it.box.centerX(), it.box.centerY()) }.filter { line ->
                    shape == null || SelectionShape.holds(
                        shape,
                        line.box,
                        { (areaX + it / factor) / bitmap.width },
                        { (areaY + it / factor) / bitmap.height },
                    )
                }
                // KMK <--
                if (inside.isNotEmpty()) {
                    lines = inside
                    scale = factor
                    originX = areaX
                    originY = areaY
                    break
                }
            }
            if (lines.isEmpty()) return RegionResult(false, "لم يقرأ OCR نصا داخل التحديد")
            val merged = PaddleOcrMath.mergeLines(lines, joinStacked = true, sameSpeechRegion = { _, _ -> true })
            val parts = PaddleOcrMath.orderBlocks(
                if (merged.any { isCjk(it.text) }) PaddleOcrMath.mergeVerticalColumns(merged) { _, _ -> true } else merged,
            )
            val area = Rect(parts.first().box)
            parts.forEach { area.union(it.box) }
            // Back to page pixels: undo the enlargement, then the offset of the patch.
            val box = Rect(
                (area.left / scale).toInt() + originX,
                (area.top / scale).toInt() + originY,
                (area.right / scale).toInt() + originX,
                (area.bottom / scale).toInt() + originY,
            )
            val cjk = parts.all { isCjk(it.text) }
            val text = parts.joinToString(if (cjk) "" else " ") { it.text.replace("\n", " ") }
            val imageHash = TranslatedPageCache.sha256(bytes)
            val (_, blockAngle, cropOutline) = mergedGeometry(parts)
            val pageOutline = cropOutline.mapIndexed { index, value ->
                value / scale + if (index % 2 == 0) originX.toFloat() else originY.toFloat()
            }
            val block = TextBlock(
                box = box,
                text = text,
                verticalSource = parts.any { it.verticalSource },
                angle = blockAngle,
                corners = pageOutline,
            )

            _status.value = Status.Working(running.value, Status.Stage.TRANSLATING)
            val textToTranslate = LookAlikeDigits.fix(LatinOcrFixer.fix(PaddleOcrMath.normalizeForTranslation(text), source))
            val wantsVision = preferences.engine().get() == TranslationEngine.AI.id &&
                preferences.visionEnabled().get()
            val translated = if (!wantsVision) {
                // Text-only providers need no image copy at all.
                translateAll(bitmap, listOf(block), listOf(textToTranslate), source, target)
                    .texts.firstOrNull().orEmpty()
            } else {
                // Vision providers receive only this selected crop, never an unrelated page strip.
                val visionPadX = (width * 0.08f).toInt()
                val visionPadY = (height * 0.08f).toInt()
                val visionLeft = (x - visionPadX).coerceAtLeast(0)
                val visionTop = (y - visionPadY).coerceAtLeast(0)
                val visionRight = (x + width + visionPadX).coerceAtMost(bitmap.width)
                val visionBottom = (y + height + visionPadY).coerceAtMost(bitmap.height)
                val visionWidth = visionRight - visionLeft
                val visionHeight = visionBottom - visionTop
                val visionScale = min(1f, VISION_MAX_SIDE.toFloat() / max(visionWidth, visionHeight))
                val visionBitmap = Bitmap.createBitmap(
                    bitmap,
                    visionLeft,
                    visionTop,
                    visionWidth,
                    visionHeight,
                    Matrix().apply { setScale(visionScale, visionScale) },
                    true,
                )
                val visionBlock = block.copy(
                    box = Rect(
                        ((block.box.left - visionLeft) * visionScale).toInt(),
                        ((block.box.top - visionTop) * visionScale).toInt(),
                        ((block.box.right - visionLeft) * visionScale).toInt(),
                        ((block.box.bottom - visionTop) * visionScale).toInt(),
                    ),
                    corners = block.corners.mapIndexed { index, value ->
                        (value - if (index % 2 == 0) visionLeft.toFloat() else visionTop.toFloat()) * visionScale
                    },
                )
                try {
                    translateAll(
                        visionBitmap,
                        listOf(visionBlock),
                        listOf(textToTranslate),
                        source,
                        target,
                    ).texts.firstOrNull().orEmpty()
                } finally {
                    visionBitmap.recycle()
                }
            }
            if (translated.isBlank()) return RegionResult(false, "المترجم أعاد ردا فارغا")

            // Serialize read/replace/write so two quick manual selections cannot overwrite each other.
            manualCacheLock.withLock {
                val kept = manualBlocks(imageHash, target).filterNot {
                    Rect.intersects(Rect(it.left, it.top, it.right, it.bottom), box)
                }
                val stored = StoredBlock(
                    box.left, box.top, box.right, box.bottom, text, translated,
                    "${imageHash.take(16)}:manual:${box.left}:${box.top}",
                    10_000 + kept.size,
                    block.verticalSource,
                    block.angle,
                    block.corners,
                )
                manualCache.put(
                    manualKey(imageHash, target),
                    json.encodeToString(kept + stored).toByteArray(Charsets.UTF_8),
                )
            }
            // The selected text is translated and cached. The caller asks the normal page pipeline
            // to rebuild the whole page from cached OCR/translation blocks plus this manual override.
            // That pipeline reuses stored blocks and does not force OCR or retranslate known bubbles.
            onTranslationReady()
            return RegionResult(true, null)
        } finally {
            bitmap.recycle()
        }
    }

    /** Forgets drawn pages and rebuilt art, so every way is timed on real work again. */
    fun clearRestorations() {
        cleanBackground.clear()
        cache.clear()
    }

    fun clearCaches() {
        cleanBackground.clear() // KMK
        manualCache.clear() // KMK
        cache.clear()
        blocksCache.clear()
        noTextPages.clear()
    }

    private val mlKitOcr by lazy { MlKitOcrEngine() }
    private val paddleOcr by lazy {
        // Keep user confidence filtering after recognition/classification, not inside box detection.
        PaddleOcrEngine(application, Injekt.get<NetworkHelper>().client, File(application.filesDir, "paddle_ocr_v6"), mlKitOcr, fallbackOnEmpty = false,
            confidenceThresholdPercent = { 0 })
    }
    private val paddleMangaOcr by lazy {
        PaddleOcrEngine(
            application,
            Injekt.get<NetworkHelper>().client,
            File(application.filesDir, "paddle_ocr_v6_manga"),
            mlKitOcr,
            profile = PaddleOcrModelProfile.MANGA_V6,
            fallbackOnEmpty = false,
            confidenceThresholdPercent = { 0 },
        )
    }
    private val paddleTinyQuickOcr by lazy {
        PaddleOcrEngine(application, Injekt.get<NetworkHelper>().client, File(application.filesDir, "paddle_ocr_v6_tiny_quick"), mlKitOcr,
            profile = PaddleOcrModelProfile.V6_TINY_QUICK, fallbackOnEmpty = false, confidenceThresholdPercent = { 0 })
    }
    private val paddleTinyDetectorOcr by lazy {
        PaddleOcrEngine(application, Injekt.get<NetworkHelper>().client, File(application.filesDir, "paddle_ocr_v6_tiny_detector"), mlKitOcr,
            profile = PaddleOcrModelProfile.V6_TINY_DETECTOR, fallbackOnEmpty = false, confidenceThresholdPercent = { 0 })
    }
    private val paddleSmallOcr by lazy {
        PaddleOcrEngine(application, Injekt.get<NetworkHelper>().client, File(application.filesDir, "paddle_ocr_v6_small"), mlKitOcr,
            profile = PaddleOcrModelProfile.V6_SMALL, fallbackOnEmpty = false, confidenceThresholdPercent = { 0 })
    }
    private val paddleOcrV5 by lazy {
        PaddleOcrEngine(application, Injekt.get<NetworkHelper>().client, File(application.filesDir, "paddle_ocr_v5"),
            mlKitOcr, profile = PaddleOcrModelProfile.V5_MOBILE, fallbackOnEmpty = false,
            confidenceThresholdPercent = { 0 })
    }
    private val ascentAutoOcr by lazy { AscentAutoOcrEngine(mlKitOcr, paddleOcrV5, paddleMangaOcr) }
    private val ncnnOcr by lazy {
        // NCNN model weights are downloaded once to app-private storage on first use.
        NcnnPaddleOcrEngine(application, Injekt.get<NetworkHelper>().client) { 0 }
    }
    /** Resolve OCR at page time; changing the selector takes effect without restarting the reader. */
    private val ocr: OcrEngine
        get() = when (OcrEngineMode.fromId(preferences.ocrEngine().get())) {
            // Ascent-style automatic mode: ML Kit first, language/script-routed PP-OCR fallback (FP32 Manga for CJK).
            OcrEngineMode.ASCENT_AUTO -> ascentAutoOcr
            // All remaining selections are strict manual modes: never silently launch another engine.
            OcrEngineMode.PADDLE -> paddleOcr
            OcrEngineMode.PADDLE_V6_TINY_QUICK -> paddleTinyQuickOcr
            OcrEngineMode.PADDLE_V6_TINY_DETECTOR -> paddleTinyDetectorOcr
            OcrEngineMode.PADDLE_V6_SMALL -> paddleSmallOcr
            OcrEngineMode.PADDLE_V5 -> paddleOcrV5
            OcrEngineMode.PADDLE_MANGA_V6 -> paddleMangaOcr
            OcrEngineMode.NCNN -> ncnnOcr
            OcrEngineMode.MLKIT -> mlKitOcr
        }

    // KMK -->
    private fun engineFor(mode: ReadingMode, language: String): OcrEngine = when (mode.engineRoute(language)) {
        ReadingEngineRoute.ML_KIT -> mlKitOcr
        ReadingEngineRoute.ML_PLUS_PP -> ascentAutoOcr
        ReadingEngineRoute.PP_V6_QUICK -> paddleOcr
        ReadingEngineRoute.PP_MANGA_V6 -> paddleMangaOcr
        ReadingEngineRoute.PP_V5_VERTICAL -> paddleOcrV5
        ReadingEngineRoute.PP_V6_SMALL -> paddleSmallOcr
    }
    // KMK <--

    val cache: TranslatedPageCache by lazy {
        TranslatedPageCache(
            directory = File(application.cacheDir, "translated_pages"),
            maxBytes = { preferences.cacheMaxMb().get().toLong() * 1024L * 1024L },
        )
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status

    private val running = MutableStateFlow(0)

    // Counts lookahead page jobs without polluting the visible-page status. The reader toolbar uses
    // this to keep its scanner active while the chapter reserve is being prepared in the background.
    private val _lookaheadInProgress = MutableStateFlow(0)
    val lookaheadInProgress: StateFlow<Int> = _lookaheadInProgress

    private val noTextPages = ConcurrentHashMap.newKeySet<String>()

    // KMK -->
    /** Page images (by hash) found blank: skipped at once, with no OCR, on every later visit. */
    private val blankPages = ConcurrentHashMap.newKeySet<String>()

    /**
     * The drawn page for the same image and settings, whatever OCR pass produced it: a page translated
     * ahead (quick or accurate pass) is shown as is when the reader reaches it, never translated again.
     */
    private val readyPages = ConcurrentHashMap<String, String>()

    // KMK -->
    /** OCR reports of pages read ahead, by image hash, copied once the reader reaches the page. */
    private val aheadReports = ConcurrentHashMap<String, String>()
    // KMK <--
    // KMK <--
    // KMK -->
    /**
     * OCR and drawing have separate bounded queues. This lets OCR for page N+1 overlap Ascent/OpenCV
     * restoration for page N, but each Bitmap is still read or mutated by only one stage at a time.
     * The two-page prefetch permit below keeps this page-level overlap within a safe memory budget.
     */
    private val gate = PriorityGate()
    /** One restoration/render pass at a time; OCR may continue on a different page bitmap. */
    private val renderGate = PriorityGate()
    /** Two pages ahead, so the next one is read while the previous waits for its translation. */
    private val prefetchPermit = Semaphore(2)
    private val pageLocks = ConcurrentHashMap<String, Mutex>()

    /** How a page ahead is read: [level] overrides the chosen strength, [final] remembers an empty page. */
    class Scan(
        val level: Int,
        val final: Boolean,
        val quick: Boolean = false,
        // KMK: called instead of an OCR pass when the page is blank, so it is not read again accurately
        val onBlank: () -> Unit = {},
        val onRecognised: (Boolean) -> Unit,
    )

    /** Translate a page the reader has not reached yet, without touching the reader status. */
    suspend fun pretranslate(bytes: ByteArray, seriesId: Long?, scan: Scan, priority: () -> Int) {
        if (!preferences.enabled().get() || bytes.isEmpty()) return
        _lookaheadInProgress.update { it + 1 }
        try {
            // Diagnostics never stop reading ahead; each report is kept until that page is reached.
            val result = translateBytes(bytes, publishStatus = false, seriesId = seriesId, priority = priority, scan = scan)
            if (result != null) scan.onRecognised(true)
        } finally {
            _lookaheadInProgress.update { (it - 1).coerceAtLeast(0) }
        }
    }
    // KMK <--

    /**
     * Translate existing metadata text without OCR or page rendering.
     * Used by the manga-details translation panel.
     */
    suspend fun translateText(texts: List<String>, source: String, target: String): List<String> {
        if (texts.isEmpty()) return emptyList()
        val result = translator.translate(
            TranslateRequest(
                texts = texts,
                source = source,
                target = target,
                pageJpeg = null,
            ),
        )
        if (result.texts.size != texts.size) {
            throw IllegalStateException("The translation provider returned an unexpected number of texts.")
        }
        return result.texts
    }

    /**
     * Returns the translated image for [source], or null when the page cannot or need not be translated
     * (the reader then shows the original). Failures are reported through [status].
     */
    suspend fun translate(source: BufferedSource): BufferedSource? {
        val bytes = withIOContext { source.peek().readByteArray() }
        return translateBytes(bytes)?.let { Buffer().write(it) }
    }

    suspend fun translateBytes(
        bytes: ByteArray,
        forceRetranslate: Boolean = false,
        seriesId: Long? = null,
        priority: () -> Int = { 0 },
    ): ByteArray? = translateBytes(bytes, publishStatus = true, forceRetranslate = forceRetranslate, seriesId = seriesId, priority = priority)

    private suspend fun translateBytes(
        bytes: ByteArray,
        publishStatus: Boolean,
        forceRetranslate: Boolean = false,
        seriesId: Long? = null,
        priority: () -> Int,
        scan: Scan? = null,
    ): ByteArray? {
        if (publishStatus) {
            running.update { it + 1 }
            _status.value = Status.Working(running.value)
        }
        try {
            return withIOContext { run(bytes, publishStatus, forceRetranslate, seriesId, priority, scan) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PageTranslationException) {
            logcat(LogPriority.WARN, e) { "Page translation failed" }
            if (publishStatus) _status.value = Status.Failed(e.message ?: "Translation failed")
            return null
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Page translation failed" }
            if (publishStatus) _status.value = Status.Failed(e.message ?: e.javaClass.simpleName)
            return null
        } finally {
            if (publishStatus) {
                val left = running.updateAndGet { (it - 1).coerceAtLeast(0) }
                if (left == 0) {
                    if (_status.value is Status.Working) _status.value = Status.Idle
                } else if (_status.value !is Status.Working) {
                    // One page may finish while another page or a manual selection is still scanning.
                    _status.value = Status.Working(left)
                }
            }
        }
    }

    private suspend fun run(
        bytes: ByteArray,
        publishStatus: Boolean,
        forceRetranslate: Boolean,
        seriesId: Long?,
        priority: () -> Int,
        scan: Scan? = null,
    ): ByteArray? {
        // KMK -->
        // Quick → accurate lookahead belongs to Auto only. Manual OCR choices remain authoritative:
        // a manual PP/ML Kit engine is never silently replaced by another model.
        val autoModeSelected = OcrEngineMode.fromId(preferences.ocrEngine().get()) == OcrEngineMode.ASCENT_AUTO
        val quickPage = scan?.quick == true && autoModeSelected
        // KMK <--
        val selectedLevel = scan?.level ?: if (quickPage) OCR_LEVEL_FAST else ocrLevel()
        // KMK -->
        // Each reading level has its own engine chain, as in Ascent. A manual engine choice stays strict.
        val levelSource = preferences.sourceLanguage().get()
        val levelLanguage = preferences.ocrRecognitionLanguage().get().let { if (it == TranslationLanguages.AUTO) levelSource else it }
        val readingMode = if (autoModeSelected) ReadingMode.forLevel(selectedLevel, levelLanguage) else null
        val scanOcr = when {
            quickPage -> paddleTinyQuickOcr
            readingMode == null -> ocr
            else -> engineFor(readingMode, levelLanguage)
        }
        // KMK <--
        // KMK -->
        // The retranslate button: one page (the one the reader is on), read again with the most accurate
        // OCR there is, then translated, erased and drawn again. The cache keys below stay those of the
        // normal pass, so the new result replaces what this page shows.
        val accurateRetranslate = forceRetranslate && scan == null
        // KMK <--
        // Include the actual scan strength in the cache identity. Changing fast/scout quality
        // must not silently reuse pages produced with the previous quick-pass setting.
        val cacheOcrId = if (quickPage) {
            "${scanOcr.id}-level$selectedLevel+accurate-fallback-${ocr.id}"
        } else {
            "${scanOcr.id}-level$selectedLevel"
        }
        val source = preferences.sourceLanguage().get()
        // KMK: an automatic dictionary follows the chosen source language, or Spanish accents are never read.
        val ocrLanguage = preferences.ocrRecognitionLanguage().get().let { if (it == TranslationLanguages.AUTO) source else it }
        val target = preferences.targetLanguage().get()
        val style = textStyle.renderStyle(target, fonts)
        // Vision changes the translation result, so it must invalidate both rendered and text-block caches.
        val signature = listOf(
            translator.signature(),
            "vision=${preferences.engine().get() == TranslationEngine.AI.id && preferences.visionEnabled().get()}",
            "ocr-level=${ocrLevel()}", // KMK
            "ocr-diagnostics=${preferences.ocrDiagnostics().get()}", // KMK: switching it on reads the page again
            "ocr-background=${preferences.ocrBackgroundSensitivity().get()}",
            "ocr-confidence=${preferences.ocrConfidenceThreshold().get()}",
            "ocr-quality-filters=${preferences.ocrQualityFiltersEnabled().get()}",
            "ocr-recognition-language=$ocrLanguage",
            "translation-language-stage=${preferences.translationLanguageStage().get()}",
            "translation-language-secondary=${preferences.translationSecondaryLanguage().get()}",
            "translation-language-tertiary=${preferences.translationTertiaryLanguage().get()}",
            "ocr-pipeline=multiscript-union-post-group-filter-per-row-direction-v6-thin-stroke-confidence-retry",
            // KMK: pages read before 2048 detection, line splitting and letter repair are read again, not redrawn
            // from their stored (incomplete) text.
            "ocr-reading=ascent-levels-v11-cancellable-pairs-script-scoped-quick-review",
        ).joinToString("|")
        val imageHash = TranslatedPageCache.sha256(bytes)
        val manual = manualBlocks(imageHash, target) // KMK
        // KMK: a page read ahead already made its OCR report; hand it over now that the reader is on it.
        if (publishStatus && preferences.ocrDiagnostics().get()) aheadReports.remove(imageHash)?.let { copyDiagnostics(it) }
        val pageKey = TranslatedPageCache.key(imageHash, cacheOcrId, source, target, "$signature|manual=${manual.hashCode()}", PageRenderer.VERSION, style)
        // KMK -->
        val readyKey = TranslatedPageCache.key(imageHash, "any-pass", source, target, "$signature|manual=${manual.hashCode()}", PageRenderer.VERSION, style)
        if (!forceRetranslate && manual.isEmpty() && imageHash in blankPages) {
            scan?.onBlank?.invoke()
            scan?.onRecognised?.invoke(false)
            if (publishStatus) _status.value = Status.Idle
            return null
        }
        if (!forceRetranslate) {
            readyPages[readyKey]?.takeIf { it != pageKey }?.let { cache.get(it) }?.let {
                scan?.onRecognised?.invoke(true)
                if (publishStatus) _status.value = Status.Done(cached = true)
                return it
            }
        }
        // KMK <--
        if (!forceRetranslate) {
            cache.get(pageKey)?.let {
                // A cached pretranslation still counts as a successful lookahead result.
                scan?.onRecognised?.invoke(true)
                if (publishStatus) _status.value = Status.Done(cached = true)
                return it
            }
        }
        // Same text, new font/colour: redraw from the stored translation without asking the provider again.
        // Bump this marker whenever OCR grouping/reading-order logic changes, so stale block layouts are never reused.
        val blockCacheSuffix = "|$source|$target|$signature|series=$seriesId|ocr-layout-v16-deskewed-region-ocr-v1-tight-columns-unified-text-region-consensus-v3-title-memory-v1"
        val blocksKey = TranslatedPageCache.sha256("$imageHash|$cacheOcrId$blockCacheSuffix")
        // A page can reach the reader from Ascent's quick lookahead pass. Its OCR and translated blocks
        // are still valid for the same image/settings, even when the visible-page OCR level differs.
        // Search the compatible quick/accurate cache identities before deciding to OCR the page again.
        val blockCacheKeys = buildList {
            add(blocksKey)
            if (scan == null) {
                for (level in 0..2) {
                    add(TranslatedPageCache.sha256("$imageHash|${ocr.id}-level$level$blockCacheSuffix"))
                }
                if (autoModeSelected) {
                    for (level in 0..1) {
                        val quickId = "${paddleTinyQuickOcr.id}-level$level+accurate-fallback-${ocr.id}"
                        add(TranslatedPageCache.sha256("$imageHash|$quickId$blockCacheSuffix"))
                    }
                }
            }
        }.distinct()
        // A manual retry should also retry OCR for pages previously classified as having no text.
        if (forceRetranslate) noTextPages.remove(blocksKey)
        // Pages without detected text are normal reader content, not translation failures.
        if (!forceRetranslate && manual.isEmpty() && noTextPages.contains(blocksKey)) {
            scan?.onRecognised?.invoke(false)
            return null
        }

        // KMK -->
        // Two background pages at most, so prefetching cannot pile up decoded bitmaps.
        // Taken before the page lock: a visible page never waits for a queued prefetch.
        if (!publishStatus) prefetchPermit.acquire()
        // Use the stable OCR/translation identity: manual overlay changes must join the existing
        // page job rather than launching a second OCR pass for the same image and settings.
        val pageLock = pageLocks.getOrPut(blocksKey) { Mutex() }
        // KMK <--
        return try {
            pageLock.withLock {
            // Another request for this page may have finished while this one waited for the gate.
            if (!forceRetranslate) {
                cache.get(pageKey)?.let {
                    // Another worker may have populated this page while we waited for the page lock.
                    scan?.onRecognised?.invoke(true)
                    if (publishStatus) _status.value = Status.Done(cached = true)
                    return@withLock it
                }
            }
            // KMK -->
            // The gate covers only the memory and CPU heavy steps, not the wait for the translator.
            // A page whose text is already known only needs drawing, not the OCR queue.
            var storedCacheKey = blocksKey
            val stored = if (forceRetranslate) {
                null
            } else {
                blockCacheKeys.firstNotNullOfOrNull { candidateKey ->
                    blocksCache.get(candidateKey)?.let { bytes ->
                        runCatching {
                            json.decodeFromString<List<StoredBlock>>(String(bytes, Charsets.UTF_8))
                        }.getOrNull()?.also { storedCacheKey = candidateKey }
                    }
                }
            }
            // Promote the already-translated lookahead result to the visible-page cache identity. Later
            // redraws and manual bubble overrides can now reuse it without revisiting OCR or the provider.
            if (stored != null && storedCacheKey != blocksKey) {
                blocksCache.put(blocksKey, json.encodeToString(stored).toByteArray(Charsets.UTF_8))
            }
            var gateHeld = false
            var renderHeld = false
            if (stored == null) {
                gate.acquire(priority)
                gateHeld = true
            }
            var decoded: Bitmap? = null
            var pageAnalysis: Deferred<CaptionRegion.Page>? = null
            // KMK <--
            try {
                val bitmap = decode(bytes).also { decoded = it }
                // KMK -->
                // A blank page is skipped straight away: no OCR, no translation, no drawing.
                if (stored == null && !forceRetranslate && manual.isEmpty() && BlankPageDetector.isBlank(bitmap)) {
                    blankPages.add(imageHash)
                    noTextPages.add(blocksKey)
                    scan?.onBlank?.invoke()
                    scan?.onRecognised?.invoke(false)
                    if (publishStatus) _status.value = Status.Idle
                    return@withLock null
                }
                // KMK -->
                // OpenCV-side page analysis runs beside OCR instead of after it; the renderer matches
                // every OCR outline to its bubble from this map, so nothing is analysed twice.
                // Keep this CPU analysis as a child of the page job: navigation cancels it with OCR/translation.
                pageAnalysis = CoroutineScope(currentCoroutineContext()).async(Dispatchers.Default) {
                    CaptionRegion.page(bitmap)
                }
                // KMK <--
                var complete = true
                val translatedBlocks: List<TranslatedBlock>
                var usedVision = false
                var profileName = ""
                if (stored != null) {
                    translatedBlocks = stored.map {
                        TranslatedBlock(Rect(it.left, it.top, it.right, it.bottom), it.original, it.translated, it.id, it.readingOrder, it.verticalSource, it.angle, it.corners) // KMK
                    }
                } else {
                    if (publishStatus) _status.value = Status.Working(running.value, Status.Stage.OCR)
                    // OCR uses its own recognition dictionary setting; translation source is a separate gate.
                    // KMK -->
                    val diagnose = preferences.ocrDiagnostics().get()
                    // The orientation log lives on the shared engine: only the page on screen fills it.
                    val paddle = (scanOcr as? PaddleOcrEngine)?.takeIf { diagnose && publishStatus }
                    paddle?.orientationLog = StringBuilder()
                    val diagnosticStarted = SystemClock.elapsedRealtime()
                    // KMK <--
                    var quickAccurateAttempted = false
                    var accurateFullPageRetryAttempted = false
                    var closerLookReport: List<String> = emptyList() // KMK
                    // KMK: the retranslate button reads with the full engine at the most accurate level, exhaustively.
                    // KMK -->
                    val readLevel = if (accurateRetranslate) OCR_LEVEL_ACCURATE else scan?.level ?: if (quickPage) OCR_LEVEL_FAST else ocrLevel()
                    val readEngine = if (accurateRetranslate) ocr else scanOcr
                    val yieldGate: suspend () -> Unit = {
                        // Between the strips or regions of a long page, a page nearer to the reader may go first.
                        gateHeld = false
                        gate.release()
                        gate.acquire(priority)
                        gateHeld = true
                    }
                    // Each page owns its diagnostics collector. OCR may yield between regions while
                    // another prefetched page runs, so counters must not live on the shared engine.
                    val autoDiagnostics = AscentAutoOcrEngine.DiagnosticCollector()
                    val modelDiagnostics = OcrRunDiagnosticsCollector()
                    var regionCount = 0
                    val recognisedLines = withContext(
                        autoDiagnostics + modelDiagnostics + DetectionLevel(readLevel) +
                            OcrScriptScope(seriesId ?: PageOrder.selectedSeriesId() ?: PageOrder.selectedChapterId()),
                    ) { // KMK
                        // Region-first: a quick detector finds where lettering is, then each region is cropped,
                        // enlarged and read alone, as a hand-drawn selection is. The whole-page pass is kept for
                        // the exhaustive retranslate button and for when the locator finds nothing.
                        // KMK: every engine reads by regions, not only Auto. The locator is a detector, never a
                        // second recogniser; the chosen engine still does all the reading. If the locator model
                        // is unavailable the page is read whole, as before.
                        // KMK: the quick levels read the page in strips (one detection pass); regions are for the
                        // careful level and manual engines, where the locator's extra pass is worth its time.
                        // KMK: like a hand-drawn selection, careful and balanced (when PP-OCR does the first reading) and the
                        // retranslate button read by regions; only the fastest level, and balanced behind ML Kit, skip them.
                        val ppFirstRead = readEngine === paddleOcr || readEngine === paddleMangaOcr ||
                            readEngine === paddleOcrV5 || readEngine === paddleSmallOcr
                        val skipRegions = !accurateRetranslate && readingMode != null &&
                            (readLevel < 1 || (readLevel < OCR_LEVEL_ACCURATE && !ppFirstRead))
                        val byRegions = if (skipRegions) {
                            null
                        } else {
                            recogniseByRegions(bitmap, ocrLanguage, readLevel, readEngine, yieldGate)
                                ?.also { regionCount = it.second }
                                ?.first
                        }
                        // KMK -->
                        // Closer look: only the doubtful lines are cut from the original page and read again by
                        // an independent engine; the better reading is kept. Off at the fastest level.
                        var lines = byRegions ?: recogniseWithRetry(
                            bitmap,
                            ocrLanguage,
                            readLevel,
                            readEngine,
                            exhaustive = accurateRetranslate,
                            betweenStrips = yieldGate,
                        )
                        // Windows: at the careful level and for the retranslate button, bands of the page are also read
                        // enlarged, each alone; lines the first reading missed are added.
                        if (accurateRetranslate || (readLevel >= OCR_LEVEL_ACCURATE && ocrLevel() >= OCR_LEVEL_ACCURATE)) {
                            val windowed = recogniseByWindows(bitmap, ocrLanguage, readLevel, readEngine, yieldGate)
                            lines = PageWindows.addMissed(lines, windowed)
                        }
                        // The closer look: Japanese, Korean and Chinese lines the first reading is unsure of are read
                        // again, larger, by PP-OCR. Balanced does it on ML Kit's readings; careful also on PP-OCR's own
                        // ("read again at a larger size where it is not sure"). The fastest level never does.
                        val quickScout = !accurateRetranslate && quickPage && readEngine === paddleTinyQuickOcr
                        val closerEngine = accurateRetranslate || readEngine === mlKitOcr || readEngine === ascentAutoOcr ||
                            (readLevel >= 1 && (readEngine === paddleOcr || readEngine === paddleMangaOcr || readEngine === paddleOcrV5))
                        if (quickScout || (readLevel >= 1 && preferences.ocrCloserLook().get() && closerEngine)) {
                            val secondary = when {
                                OcrLanguageProfiles.prefersManga(ocrLanguage, lines) -> paddleMangaOcr
                                OcrLanguageProfiles.prefersKorean(ocrLanguage, lines) -> paddleOcrV5
                                quickScout -> paddleOcr
                                else -> paddleSmallOcr
                            }
                            val closer = CloserLook(
                                primaryId = readEngine.id,
                                secondary = secondary,
                                language = ocrLanguage,
                                maxPixels = maxOcrRegionPixels,
                                confidenceFloorOverride = if (quickScout) PaddleOcrMath.quickKeepThreshold(readLevel) else null,
                            )
                            lines = closer.refine(bitmap, lines, yieldGate)
                            closerLookReport = closer.entries.map { it.asReportLine() }
                        }
                        // KMK <--
                        if (!accurateRetranslate && quickPage) {
                            // Ascent-style quick → accurate recovery: retain Tiny Quick's good boxes,
                            // then let the larger recogniser read only the regions it did not cover.
                            quickAccurateAttempted = true
                            val quickAccurateEngine = when {
                                OcrLanguageProfiles.prefersManga(ocrLanguage, lines) -> paddleMangaOcr
                                OcrLanguageProfiles.prefersKorean(ocrLanguage, lines) -> paddleOcrV5
                                else -> paddleSmallOcr
                            }
                            val accurateMisses = quickAccurateEngine.recogniseUncovered(bitmap, ocrLanguage, lines)
                            if (accurateMisses != null) {
                                lines = PaddleOcrMath.orderBlocks(lines + accurateMisses)
                            } else {
                                // A missing/corrupt Small model must not turn a quick partial read into a
                                // silently incomplete page. Retry the selected Auto engine on the whole page.
                                accurateFullPageRetryAttempted = true
                                lines = recogniseWithRetry(bitmap, ocrLanguage, OCR_LEVEL_ACCURATE, ocr) {}
                            }
                            if (filterOcr(bitmap, lines).isEmpty()) {
                                accurateFullPageRetryAttempted = true
                                lines = recogniseWithRetry(bitmap, ocrLanguage, OCR_LEVEL_ACCURATE, ocr) {}
                            }
                        }
                        lines
                    }
                    // KMK <--
                    // KMK -->
                    val diagnosticMs = SystemClock.elapsedRealtime() - diagnosticStarted
                    val orientations = paddle?.orientationLog?.toString().orEmpty()
                    paddle?.orientationLog = null
                    val autoDecision = autoDiagnostics.summary()
                    val autoReport = autoDecision?.let {
                        "\n== AUTO ROUTE ==\nengine=${it.engineId} calls=${it.calls} elapsed=${it.elapsedMs}ms " +
                            "mlkit_blocks=${it.mlKitBlocks} ppocr_blocks=${it.ppOcrBlocks} " +
                            "reason=${it.reason}\nfailures=${it.failures.joinToString(" | ")}"
                    }.orEmpty()
                    val modelReports = modelDiagnostics.snapshot()
                        .map { it.asReportLine() }
                        .distinct()
                    val modelReport = if (modelReports.isEmpty()) "" else {
                        "\n== OCR MODEL DETAILS ==\n" + modelReports.joinToString("\n")
                    }
                    val retryReport = buildString {
                        if (quickAccurateAttempted) append("\nquick_to_accurate=performed")
                        if (accurateFullPageRetryAttempted) append("\naccurate_full_page_retry=performed")
                        if (closerLookReport.isNotEmpty()) append("\n== CLOSER LOOK ==\n" + closerLookReport.joinToString("\n"))
                    }
                    // The report is made before grouping, which may change the blocks it is given.
                    val rawReport = if (diagnose) {
                        "engine=${scanOcr.id} lang=$ocrLanguage level=${ocrLevel()} regions=$regionCount ${bitmap.width}x${bitmap.height} " +
                            "${diagnosticMs}ms region_pixel_budget=$maxOcrRegionPixels\n== RAW (${recognisedLines.size}) ==\n" + describeBlocks(recognisedLines) +
                            autoReport + modelReport + retryReport +
                            if (orientations.isEmpty()) "" else "\n== ORIENTATIONS ==\n$orientations"
                    } else {
                        ""
                    }
                    // KMK <--
                    // Reading order follows the OCR content, never the selected translation language.
                    val regionCache = HashMap<String, Rect>()
                    fun speechRegion(block: TextBlock): Rect {
                        val key = "${block.box.left}:${block.box.top}:${block.box.right}:${block.box.bottom}"
                        return regionCache.getOrPut(key) { BubbleRegionDetector.detect(bitmap, block.box) }
                    }
                    val mergedLines = PaddleOcrMath.mergeLines(recognisedLines, joinStacked = true, sameSpeechRegion = { first, second ->
                        val a = speechRegion(first)
                        val b = speechRegion(second)
                        val overlapWidth = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0)
                        val overlapHeight = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
                        val intersection = overlapWidth.toLong() * overlapHeight.toLong()
                        val smaller = min(
                            a.width().coerceAtLeast(1).toLong() * a.height().coerceAtLeast(1),
                            b.width().coerceAtLeast(1).toLong() * b.height().coerceAtLeast(1),
                        )
                        intersection.toDouble() / smaller >= 0.65
                    })
                    // Keep vertical Japanese/Chinese text together so Arabic is laid out
                    // as a natural sentence instead of one narrow translated box per column.
                    val groupedLines = if (mergedLines.any { isCjk(it.text) }) {
                        PaddleOcrMath.mergeVerticalColumns(mergedLines) { first, second ->
                            // Merge columns only when image analysis finds a shared balloon/caption
                            // interior. If no reliable boundary is found, keep the blocks separate.
                            val firstRegion = speechRegion(first)
                            val secondRegion = speechRegion(second)
                            val overlapWidth = (min(firstRegion.right, secondRegion.right) -
                                max(firstRegion.left, secondRegion.left)).coerceAtLeast(0)
                            val overlapHeight = (min(firstRegion.bottom, secondRegion.bottom) -
                                max(firstRegion.top, secondRegion.top)).coerceAtLeast(0)
                            val intersectionArea = overlapWidth.toLong() * overlapHeight.toLong()
                            val smallerArea = min(
                                firstRegion.width().coerceAtLeast(1).toLong() * firstRegion.height().coerceAtLeast(1),
                                secondRegion.width().coerceAtLeast(1).toLong() * secondRegion.height().coerceAtLeast(1),
                            )
                            intersectionArea.toDouble() / smallerArea >= 0.65
                        }
                    } else {
                        mergedLines
                    }
                    val sentenceBlocks = PaddleOcrMath.orderBlocks(groupedLines)
                    // KMK -->
                    if (diagnose) {
                        val report = "$rawReport== GROUPED (${sentenceBlocks.size}) ==\n${describeBlocks(sentenceBlocks)}"
                        if (publishStatus) {
                            copyDiagnostics(report)
                        } else {
                            aheadReports[imageHash] = report
                            // A long chapter must not pile up reports in memory.
                            while (aheadReports.size > MAX_AHEAD_REPORTS) aheadReports.keys.firstOrNull()?.let(aheadReports::remove)
                        }
                    }
                    // KMK <--
                    // Apply shared quality heuristics only after OCR candidates have been grouped.
                    // This lets short/narrow/vertical fragments contribute to their final text block.
                    val selectedBlocks = joinCaptionColumns(bitmap, joinTightColumns(filterOcr(bitmap, sentenceBlocks))) // KMK
                    val candidateBlocks = selectedBlocks.mapIndexed { index, block ->
                        val box = block.box
                        block.copy(
                            id = "${imageHash.take(16)}:$index:${box.left}:${box.top}:${box.right}:${box.bottom}",
                            readingOrder = index,
                        )
                    }
                    val languageAssignments = TranslationLanguageGate.assign(
                        blocks = candidateBlocks,
                        primaryLanguage = source,
                        stage = preferences.translationLanguageStage().get(),
                        secondaryLanguage = preferences.translationSecondaryLanguage().get(),
                        tertiaryLanguage = preferences.translationTertiaryLanguage().get(),
                    )
                    // Non-selected languages remain in the OCR candidate set, but are not sent to
                    // any translation provider and therefore are not painted over the source page.
                    val allowedIndexes = languageAssignments.keys.sorted()
                    val blocks = allowedIndexes.map { candidateBlocks[it] }
                    val blockSources = allowedIndexes.map { languageAssignments.getValue(it) }
                    if (blocks.isEmpty() && manual.isEmpty()) {
                        // Report a confirmed empty page immediately. A positive result is reported
                        // only after translation and rendering finish in pretranslate(); reporting
                        // it here would hide provider/render failures from the lookahead retry path.
                        scan?.onRecognised?.invoke(false)
                        // A quick look ahead may miss text: only a full reading marks the page as empty.
                        if ((!quickPage && scan == null) || scan?.final == true || (scan == null && accurateFullPageRetryAttempted)) {
                            noTextPages.add(blocksKey)
                        }
                        if (publishStatus) _status.value = Status.Idle
                        return@withLock null
                    }
                    // Reuse recurring short headings only inside the same manga and page region.
                    // The cached translation remains visible; only the provider request is skipped.
                    val titleMemory = if (seriesId != null) readTitleMemory(seriesId) else null
                    val translatedTexts = MutableList(blocks.size) { "" }
                    val reusedTitleIndexes = mutableSetOf<Int>()
                    if (titleMemory != null && !forceRetranslate) {
                        blocks.forEachIndexed { index, block ->
                            val centerX = block.box.exactCenterX() / bitmap.width.toFloat()
                            val centerY = block.box.exactCenterY() / bitmap.height.toFloat()
                            if (RepeatedTitleMemory.isCandidate(block.text, centerX, centerY)) {
                                val match = RepeatedTitleMemory.find(
                                    entries = titleMemory, text = block.text, centerX = centerX, centerY = centerY,
                                    source = blockSources[index], target = target, translatorSignature = signature, pageHash = imageHash,
                                )
                                if (match != null) {
                                    translatedTexts[index] = match.translated
                                    reusedTitleIndexes.add(index)
                                }
                            }
                        }
                    }
                    val pendingIndexes = blocks.indices.filterNot { it in reusedTitleIndexes }
                    // KMK -->
                    gate.release()
                    gateHeld = false
                    // KMK <--
                    // Once asked for, a translation is kept even if the reader scrolls the page away.
                    lateinit var translatedBlocksResult: List<TranslatedBlock>
                    // A user-requested exhaustive retry may finish; ordinary visible and lookahead pages are
                    // cancellable when navigation makes them obsolete.
                    val translationContext = if (forceRetranslate) NonCancellable else currentCoroutineContext()
                    withContext(translationContext) {
                        if (pendingIndexes.isNotEmpty()) {
                            if (publishStatus) _status.value = Status.Working(running.value, Status.Stage.TRANSLATING)
                            // Each language is sent with its own provider source code. Batch order is
                            // preserved when results are written back to the original block indexes.
                            pendingIndexes.groupBy { blockSources[it] }.forEach { (blockSource, indexes) ->
                                val pendingBlocks = indexes.map { blocks[it] }
                                val pendingTexts = pendingBlocks.map { LookAlikeDigits.fix(LatinOcrFixer.fix(PaddleOcrMath.normalizeForTranslation(it.text), blockSource)) } // KMK: look-alike letters repaired
                                val outcome = translateAll(bitmap, pendingBlocks, pendingTexts, blockSource, target)
                                usedVision = usedVision || outcome.usedVision
                                if (outcome.profileName.isNotBlank()) profileName = outcome.profileName
                                indexes.forEachIndexed { translatedIndex, blockIndex ->
                                    translatedTexts[blockIndex] = outcome.texts[translatedIndex]
                                }
                            }
                        }
                        // An empty answer would leave its bubble untranslated: ask once more for those alone.
                        pendingIndexes.filter { translatedTexts[it].isBlank() }.groupBy { blockSources[it] }.forEach { (blockSource, indexes) ->
                            val again = indexes.map { blocks[it] }
                            try {
                                val outcome = translateAll(bitmap, again, again.map { LookAlikeDigits.fix(LatinOcrFixer.fix(PaddleOcrMath.normalizeForTranslation(it.text), blockSource)) }, blockSource, target)
                                indexes.forEachIndexed { n, blockIndex -> translatedTexts[blockIndex] = outcome.texts[n] }
                            } catch (e: Exception) {
                                // The rest of the page is still worth drawing.
                                logcat(LogPriority.WARN, e) { "Could not fill an empty translation" }
                            }
                        }
                        complete = translatedTexts.none { it.isBlank() }
                        if (titleMemory != null) {
                            blocks.forEachIndexed { index, block ->
                                val centerX = block.box.exactCenterX() / bitmap.width.toFloat()
                                val centerY = block.box.exactCenterY() / bitmap.height.toFloat()
                                if (index !in reusedTitleIndexes &&
                                    RepeatedTitleMemory.isCandidate(block.text, centerX, centerY) &&
                                    translatedTexts[index].isNotBlank()
                                ) {
                                    RepeatedTitleMemory.remember(
                                        entries = titleMemory, text = block.text, translated = translatedTexts[index],
                                        centerX = centerX, centerY = centerY,
                                        source = blockSources[index], target = target, translatorSignature = signature, pageHash = imageHash,
                                    )
                                }
                            }
                            writeTitleMemory(seriesId!!, titleMemory)
                        }
                        translatedBlocksResult = PageTranslationMapping.associate(blocks, translatedTexts)
                        val toStore = translatedBlocksResult.map {
                            StoredBlock(it.box.left, it.box.top, it.box.right, it.box.bottom, it.original, it.translated, it.id, it.readingOrder, it.verticalSource, it.angle, it.outline()) // KMK
                        }
                        // A page with a missing translation is not kept, so it is asked for again.
                        if (complete) blocksCache.put(blocksKey, json.encodeToString(toStore).toByteArray(Charsets.UTF_8))
                    }
                    translatedBlocks = translatedBlocksResult
                }
                if (publishStatus) {
                    _recent.value = RecentPage(
                        translatedBlocks.map { it.original to it.translated },
                        profileName.ifBlank { profiles.defaultProfile()?.name.orEmpty() },
                        usedVision,
                    )
                }
                if (publishStatus) _status.value = Status.Working(running.value, Status.Stage.RENDERING)
                // KMK -->
                if (gateHeld) {
                    gateHeld = false
                    gate.release()
                }
                renderGate.acquire(priority)
                renderHeld = true
                // KMK <--
                // KMK: a page that fell back to OpenCV is not kept as a model result.
                var modelFailed = false
                val inpaint = InpaintModel.fromId(style.inpaint)
                // KMK -->
                // Erasing follows the OCR outlines now, so older rectangle patches are never reused, and the
                // retranslate button erases this page again from scratch.
                val modelPatches = "$imageHash-${inpaint.id}-$CLEAN_PATCH_VERSION"
                val openCvPatches = "$imageHash-opencv-$CLEAN_PATCH_VERSION"
                if (forceRetranslate) {
                    cleanBackground.forget(modelPatches)
                    cleanBackground.forget(openCvPatches)
                }
                // KMK <--
                var restoreNanos = 0L
                var restored = 0
                var openCvNanos = 0L
                var openCvRestored = 0
                val analysedPage = pageAnalysis?.let { runCatching { it.await() }.getOrNull() } // KMK
                val rendered = PageRenderer.render(
                    bitmap,
                    withManual(translatedBlocks, manual),
                    style,
                    targetLanguage = target,
                    analysedPage = analysedPage, // KMK
                    modelErase = { page, area, texts, outlines -> // KMK: exact OCR outlines
                        val modelRestored = if (inpaint == InpaintModel.OPENCV) {
                            false
                        } else {
                            cleanBackground.erase(modelPatches, page, area) { missing -> // KMK
                                runBlocking { renderGate.yieldTo(priority) }
                                val started = System.nanoTime()
                                when (inpaint) {
                                    InpaintModel.HAYAI_NANO -> HayaiEraser.erase(page, missing, texts, outlines)
                                    InpaintModel.ASCENT_UV -> AscentEraser.erase(page, missing, texts, outlines)
                                    InpaintModel.OPENCV -> false
                                }.also { // KMK
                                    if (it) {
                                        restoreNanos += System.nanoTime() - started
                                        restored++
                                    }
                                }
                            }
                        }
                        if (modelRestored) {
                            true
                        } else {
                            if (inpaint != InpaintModel.OPENCV) modelFailed = true
                            // OpenCV results are also persisted, so font/OCR/retranslation changes
                            // reuse the cleaned artwork and never rerun the inpaint pass unnecessarily.
                            cleanBackground.erase(openCvPatches, page, area) { missing -> // KMK
                                runBlocking { renderGate.yieldTo(priority) }
                                val started = System.nanoTime()
                                TextEraser.erase(page, missing, texts, outlines).also { // KMK
                                    if (it) {
                                        openCvNanos += System.nanoTime() - started
                                        openCvRestored++
                                    }
                                }
                            }
                        }
                    },
                    onOpenCv = {
                        openCvNanos += it
                        openCvRestored++
                    },
                    onModelFailed = { modelFailed = true },
                )
                HayaiEraser.recordTime(inpaint, restoreNanos / 1_000_000, restored)
                if (inpaint != InpaintModel.OPENCV) {
                    HayaiEraser.recordTime(InpaintModel.OPENCV, openCvNanos / 1_000_000, openCvRestored)
                }
                val out = encode(rendered)
                if (complete && !modelFailed) {
                    cache.put(pageKey, out)
                    readyPages[readyKey] = pageKey // KMK
                }
                if (publishStatus) _status.value = Status.Done(cached = false)
                out
            } finally {
                // KMK: the page analysis reads the bitmap, so it must finish before the bitmap is freed.
                pageAnalysis?.let { job -> withContext(NonCancellable) { runCatching { job.await() } } }
                decoded?.recycle()
                if (gateHeld) gate.release()
                if (renderHeld) renderGate.release()
            }
            }
        } finally {
            if (!publishStatus) prefetchPermit.release()
        }
    }

    // KMK -->
    private fun joinTightColumns(blocks: List<TextBlock>): List<TextBlock> {
        val boxes = blocks.map { PageRenderer.Area(it.box.left, it.box.top, it.box.right, it.box.bottom) }
        val columns = blocks.map { isCjk(it.text) && (it.verticalSource || it.box.height() > it.box.width() * 1.3f) }
        return PaddleOcrMath.orderBlocks(
            CaptionRegion.tightColumns(boxes, columns).map { group -> joinColumns(group.map { blocks[it] }) },
        )
    }

    private fun joinColumns(members: List<TextBlock>): TextBlock {
        if (members.size == 1) return members.single()
        // KMK -->
        val (bounds, angle, outline) = mergedGeometry(members)
        return TextBlock(
            bounds,
            members.joinToString("") { it.text.replace("\n", "") },
            verticalSource = true,
            confidence = members.mapNotNull { it.confidence }.minOrNull(),
            angle = angle,
            corners = outline,
        )
        // KMK <--
    }

    /** All vertical CJK columns of one caption become a single sentence. */
    private fun joinCaptionColumns(bitmap: Bitmap, blocks: List<TextBlock>): List<TextBlock> {
        if (blocks.none { it.verticalSource }) return blocks
        val page = CaptionRegion.page(bitmap)
        val boxes = blocks.map { PageRenderer.Area(it.box.left, it.box.top, it.box.right, it.box.bottom) }
        val regions = blocks.mapIndexed { index, block ->
            if (block.verticalSource || isCjk(block.text)) {
                CaptionRegion.find(page, boxes[index], PageRenderer.sampleBackground(bitmap, block.box))
            } else {
                null
            }
        }
        val joined = CaptionRegion.group(boxes, regions).flatMap { group ->
            val members = group.map { blocks[it] }
            if (members.size == 1 || members.none { it.verticalSource }) return@flatMap members
            listOf(joinColumns(members))
        }
        return PaddleOcrMath.orderBlocks(joined)
    }

    private fun describeBlocks(blocks: List<TextBlock>): String = blocks.joinToString("") {
        val confidence = it.confidence?.let { value -> String.format(Locale.US, "%.2f", value) } ?: "-"
        "[${it.box.left},${it.box.top},${it.box.right},${it.box.bottom}] c=$confidence ${it.text.replace("\n", " / ")}\n"
    }

    private suspend fun copyDiagnostics(report: String) {
        withUIContext {
            val clipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("OCR", report.take(60_000)))
            Toast.makeText(application, "تم نسخ تقرير OCR", Toast.LENGTH_SHORT).show()
        }
    }
    // KMK <--

    private class Outcome(val texts: List<String>, val usedVision: Boolean, val profileName: String)

    /** Sends the texts in batches; with vision, each batch carries the part of the page it belongs to. */
    private suspend fun translateAll(
        bitmap: Bitmap,
        blocks: List<TextBlock>,
        texts: List<String>,
        source: String,
        target: String,
    ): Outcome {
        // Vision is an explicit user preference. Attach the relevant page band only when enabled;
        // providers without vision support may still safely fall back to their text-only path.
        val wantsVision = preferences.engine().get() == TranslationEngine.AI.id && preferences.visionEnabled().get()
        // Groups of indexes sent together, with the vertical band of the page they live in (vision only).
        val batchLimit = preferences.batchSize().get().coerceIn(MIN_BATCH, MAX_BATCH)
        val groupedIndexes: List<Pair<List<Int>, IntRange?>> = if (wantsVision) {
            val bandHeight = max(bitmap.width * 2, MIN_BAND_PX)
            val bands: List<Pair<List<Int>, IntRange>> = if (bitmap.height <= bandHeight * 13 / 10) {
                listOf(texts.indices.toList() to (0 until bitmap.height))
            } else {
                blocks.indices.groupBy { blocks[it].box.centerY() / bandHeight }.toSortedMap().map { (bandIndex, indexes) ->
                    indexes to (bandIndex * bandHeight until min(bitmap.height, (bandIndex + 1) * bandHeight))
                }
            }
            bands.flatMap { (indexes, range) -> indexes.chunked(batchLimit).map { it to range } }
        } else {
            texts.indices.chunked(batchLimit).map { it to null }
        }

        val speed = preferences.translationSpeed().get().coerceIn(0, 2)
        val delayBetweenBatches = when (speed) {
            0 -> 0L
            1 -> MEDIUM_BATCH_DELAY_MS
            else -> SLOW_BATCH_DELAY_MS
        }
        // Fast overlaps up to three provider batches; balanced overlaps two; slow is sequential.
        // Batch size controls the number of OCR blocks per request independently.
        val maxParallelBatches = when (speed) {
            0 -> 3
            1 -> 2
            else -> 1
        }
        val limiter = Semaphore(maxParallelBatches)
        val replies = coroutineScope {
            groupedIndexes.mapIndexed { batchIndex, (indexes, band) ->
                async {
                    if (batchIndex > 0 && delayBetweenBatches > 0L) {
                        delay(delayBetweenBatches * batchIndex)
                    }
                    limiter.withPermit {
                        val jpeg = band?.let { jpegOf(bitmap, it.first, it.last + 1) }
                        indexes to translator.translate(TranslateRequest(indexes.map { texts[it] }, source, target, jpeg))
                    }
                }
            }.awaitAll()
        }
        val result = arrayOfNulls<String>(texts.size)
        replies.forEach { (indexes, reply) ->
            indexes.forEachIndexed { n, i -> result[i] = reply.texts.getOrNull(n) }
        }
        if (result.any { it == null }) {
            throw PageTranslationException("The translation engine returned an incomplete batch; the page was not rendered")
        }
        val usedVision = replies.any { it.second.usedVision }
        val name = replies.lastOrNull()?.second?.profileName.orEmpty()
        return Outcome(result.map { it.orEmpty() }, usedVision, name)
    }

    /** A page band as JPEG, downscaled so the longest side stays within what vision models accept. */
    private fun jpegOf(bitmap: Bitmap, top: Int, bottom: Int): ByteArray {
        val band = Bitmap.createBitmap(bitmap, 0, top, bitmap.width, bottom - top)
        val longest = max(band.width, band.height)
        val scaled = if (longest > VISION_MAX_SIDE) {
            val ratio = VISION_MAX_SIDE.toFloat() / longest
            Bitmap.createScaledBitmap(band, max(1, (band.width * ratio).toInt()), max(1, (band.height * ratio).toInt()), true)
        } else {
            band
        }
        try {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            return out.toByteArray()
        } finally {
            if (scaled !== band) scaled.recycle()
            band.recycle()
        }
    }

    private fun isCjk(text: String) = ScriptDetector.detect(text).let {
        it == Script.JAPANESE || it == Script.CHINESE
    }

    private fun decode(bytes: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw PageTranslationException("Unsupported image format")
        }
        if (bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS) {
            throw PageTranslationException("This image is too large to translate")
        }
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: throw PageTranslationException("Could not decode the image")
    }

    private fun filterOcr(bitmap: Bitmap, items: List<TextBlock>): List<TextBlock> =
        OcrPostProcessor.filterOcr(
            bitmap = bitmap,
            items = items,
            confidenceThresholdPercent = if (preferences.ocrQualityFiltersEnabled().get()) preferences.ocrConfidenceThreshold().get() else 0,
            backgroundSensitivity = if (preferences.ocrQualityFiltersEnabled().get()) preferences.ocrBackgroundSensitivity().get() else 0,
            qualityFiltersEnabled = preferences.ocrQualityFiltersEnabled().get(),
        )

    // MangaTextDetector is deliberately not part of the automatic OCR pipeline.
    // Keep its model/class available for isolated Diagnostics experiments only.

    /**
     * Bounded OCR recovery: original image, contrast-enhanced image, then one scale-adjusted retry.
     * Confidence-guided alternate passes recover uncertain lettering without slowing normal pages.
     */
    private suspend fun recogniseWithRetry(
        bitmap: Bitmap,
        source: String,
        level: Int,
        engine: OcrEngine = ocr,
        // KMK -->
        exhaustive: Boolean = false,
        // KMK <--
        betweenStrips: suspend () -> Unit,
    ): List<TextBlock> {
        // KMK -->
        if (exhaustive) return recogniseExhaustive(bitmap, source, engine)
        // KMK <--
        val firstRaw = recogniseTall(bitmap, source, engine, betweenStrips)
        val first = filterOcr(bitmap, firstRaw)
        // KMK -->
        // Fast: one pass. Medium: retry only an empty result. Accurate: also retry uncertain text,
        // but never repeat a cloud request just because of its confidence.
        if (level == OCR_LEVEL_FAST) return firstRaw
        val retryUncertain = level == OCR_LEVEL_ACCURATE
        val needsConfidenceRetry = retryUncertain && needsConfidenceRetry(firstRaw)
        // KMK <--
        if (first.isNotEmpty() && !needsConfidenceRetry) return firstRaw
        var bestRaw = firstRaw
        var bestFiltered = first
        var bestScore = ocrQualityScore(first)

        // A weak result from any engine gets one bounded contrast retry. Engines without
        // confidence metadata retry only when they return no text; manual engine selection stays authoritative.
        val shouldTryEnhanced = first.isEmpty() || needsConfidenceRetry
        if (shouldTryEnhanced) {
            val enhanced = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            try {
                val contrast = ColorMatrix(
                    floatArrayOf(
                        1.18f, 0f, 0f, 0f, -18f,
                        0f, 1.18f, 0f, 0f, -18f,
                        0f, 0f, 1.18f, 0f, -18f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
                val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(contrast) }
                Canvas(enhanced).drawBitmap(bitmap, 0f, 0f, paint)
                val raw = recogniseTall(enhanced, source, engine)
                val filtered = filterOcr(bitmap, raw)
                val score = ocrQualityScore(filtered)
                if (score > bestScore + 0.015f) {
                    bestRaw = raw
                    bestFiltered = filtered
                    bestScore = score
                }
            } finally {
                enhanced.recycle()
            }
        }

        // Never downscale text as a recovery strategy. Upscale only manageable non-webtoon pages.
        val pixelCount = bitmap.width.toLong() * bitmap.height.toLong()
        if (bitmap.height <= STRIP_HEIGHT && pixelCount < MAX_RETRY_PIXELS) {
            val desiredFactor = if (bitmap.width < 900 || bitmap.height < 900) 1.5f else 1.2f
            val safeFactor = kotlin.math.sqrt(MAX_RETRY_PIXELS.toDouble() / pixelCount.toDouble()).toFloat()
            val factor = min(desiredFactor, safeFactor)
            if (factor > 1.03f && (bestFiltered.isEmpty() || (retryUncertain && needsConfidenceRetry(bestRaw)))) {
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * factor).toInt().coerceAtLeast(32),
                    (bitmap.height * factor).toInt().coerceAtLeast(32),
                    true,
                )
                try {
                    val raw = recogniseTall(scaled, source, engine).map { block ->
                        val b = block.box
                        TextBlock(
                            Rect((b.left / factor).toInt(), (b.top / factor).toInt(),
                                (b.right / factor).toInt(), (b.bottom / factor).toInt()),
                            block.text,
                            confidence = block.confidence,
                            // KMK -->
                            angle = block.angle,
                            corners = if (block.corners.size == 8) TextGeometry.scale(block.corners, 1f / factor) else emptyList(),
                            // KMK <--
                        )
                    }
                    val filtered = filterOcr(bitmap, raw)
                    val score = ocrQualityScore(filtered)
                    if (score > bestScore + 0.015f) {
                        bestRaw = raw
                        bestFiltered = filtered
                    }
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
            }
        }
        return bestRaw
    }

    // KMK -->
    /**
     * The most accurate reading of one page, for the retranslate button: the chosen engine and the bundled
     * ML Kit recognisers each read the page as is, with raised contrast and enlarged; the best reading wins.
     */
    private suspend fun recogniseExhaustive(bitmap: Bitmap, source: String, engine: OcrEngine): List<TextBlock> {
        val engines = if (engine === mlKitOcr) listOf(engine) else listOf(engine, mlKitOcr)
        var bestRaw = emptyList<TextBlock>()
        var bestScore = -Float.MAX_VALUE
        fun consider(raw: List<TextBlock>) {
            val score = ocrQualityScore(filterOcr(bitmap, raw))
            if (score > bestScore) {
                bestScore = score
                bestRaw = raw
            }
        }
        for (reader in engines) {
            runCatching { consider(recogniseTall(bitmap, source, reader)) }
                .onFailure { if (it is CancellationException) throw it }
            val enhanced = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            try {
                val contrast = ColorMatrix(
                    floatArrayOf(
                        1.18f, 0f, 0f, 0f, -18f,
                        0f, 1.18f, 0f, 0f, -18f,
                        0f, 0f, 1.18f, 0f, -18f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
                val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(contrast) }
                Canvas(enhanced).drawBitmap(bitmap, 0f, 0f, paint)
                runCatching { consider(recogniseTall(enhanced, source, reader)) }
                    .onFailure { if (it is CancellationException) throw it }
            } finally {
                enhanced.recycle()
            }
            val pixelCount = bitmap.width.toLong() * bitmap.height.toLong()
            val factor = min(EXHAUSTIVE_SCALE, kotlin.math.sqrt(MAX_RETRY_PIXELS.toDouble() / pixelCount.toDouble()).toFloat())
            if (factor > 1.03f) {
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * factor).toInt().coerceAtLeast(32),
                    (bitmap.height * factor).toInt().coerceAtLeast(32),
                    true,
                )
                try {
                    val sx = bitmap.width.toFloat() / scaled.width
                    val sy = bitmap.height.toFloat() / scaled.height
                    runCatching {
                        consider(
                            recogniseTall(scaled, source, reader).map { block ->
                                val b = block.box
                                block.copy(
                                    box = Rect((b.left * sx).toInt(), (b.top * sy).toInt(), (b.right * sx).toInt(), (b.bottom * sy).toInt()),
                                    angle = TextGeometry.scaleAngle(block.angle, sx, sy),
                                    corners = block.corners.mapIndexed { i, v -> if (i % 2 == 0) v * sx else v * sy },
                                )
                            },
                        )
                    }.onFailure { if (it is CancellationException) throw it }
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
            }
        }
        return bestRaw
    }

    private fun ocrLevel(): Int = preferences.translationSpeed().get().coerceIn(0, 2)

    // KMK <--

    private fun needsConfidenceRetry(blocks: List<TextBlock>): Boolean {
        if (blocks.isEmpty()) return true
        val confidences = blocks.mapNotNull { it.confidence?.takeIf(Float::isFinite) }
        if (confidences.isEmpty()) return false
        val average = confidences.average()
        val lowConfidenceRatio = confidences.count { it < 0.68f }.toFloat() / confidences.size
        return average < 0.73 || lowConfidenceRatio >= 0.30f
    }

    private fun ocrQualityScore(blocks: List<TextBlock>): Float {
        if (blocks.isEmpty()) return -1f
        val text = blocks.joinToString(" ") { it.text }
        val letters = text.count(Char::isLetter)
        val visible = text.count { !it.isWhitespace() }
        val lexicalRatio = if (visible == 0) 0f else letters.toFloat() / visible
        val confidence = blocks.mapNotNull { it.confidence?.takeIf(Float::isFinite) }
            .takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0.55f
        return confidence * 0.70f + lexicalRatio * 0.20f + min(1f, letters / 80f) * 0.10f
    }

    /** OCR in vertical strips so very long webtoon pages stay within ML Kit and memory limits. */
    // KMK -->
    // Region-first reading. Auto's PP detector locates lines across the page in native-resolution strips.
    // RegionPlanner joins them into regions; each region is cropped with a margin, enlarged for small
    // lettering and read by the selected engine. Keep lines only when their centre is inside the region,
    // so overlapping crops never read a line twice. If the locator cannot run or finds nothing, the
    // caller reads the whole page instead. Returns the recognised lines and region count.
    private suspend fun recogniseByRegions(
        bitmap: Bitmap,
        source: String,
        level: Int,
        engine: OcrEngine,
        betweenRegions: suspend () -> Unit,
    ): Pair<List<TextBlock>, Int>? {
        val located = ArrayList<Rect>()
        val locator = when {
            engine === paddleMangaOcr -> paddleMangaOcr
            engine === paddleOcrV5 -> paddleOcrV5
            engine === paddleSmallOcr -> paddleSmallOcr
            else -> paddleOcr
        }
        var y = 0
        while (y < bitmap.height) {
            val last = y + STRIP_HEIGHT + STRIP_OVERLAP >= bitmap.height
            val h = if (last) bitmap.height - y else STRIP_HEIGHT + STRIP_OVERLAP
            val strip = if (y == 0 && last) bitmap else Bitmap.createBitmap(bitmap, 0, y, bitmap.width, h)
            try {
                val boxes = locator.locate(strip, source) ?: return null
                val keepFrom = if (y > 0) STRIP_OVERLAP / 2 else 0
                val keepTo = if (last) h else h - STRIP_OVERLAP / 2
                boxes.filter { it.centerY() in keepFrom until keepTo }.forEach { located.add(Rect(it).apply { offset(0, y) }) }
            } finally {
                if (strip !== bitmap) strip.recycle()
            }
            if (last) break
            y += STRIP_HEIGHT
        }
        val regions = RegionPlanner.regions(located, bitmap.width, bitmap.height)
        if (regions.isEmpty() || regions.size > MAX_READ_REGIONS) return null
        val lines = ArrayList<TextBlock>()
        for ((index, region) in regions.withIndex()) {
            if (index > 0) betweenRegions()
            val base = Bitmap.createBitmap(bitmap, region.left, region.top, region.width(), region.height())
            val longest = max(region.width(), region.height()).toFloat()
            // Small lettering is enlarged up to 3x, never past the pixel budget of one region.
            val budget = kotlin.math.sqrt(maxOcrRegionPixels.toDouble() / (region.width().toLong() * region.height())).toFloat()
            val factor = min(min(REGION_TARGET_SIDE / longest, REGION_MAX_ENLARGE), budget).coerceAtLeast(0.05f)
            val input = if (kotlin.math.abs(factor - 1f) > 0.01f) {
                Bitmap.createScaledBitmap(
                    base,
                    max(16, (region.width() * factor).roundToInt()),
                    max(16, (region.height() * factor).roundToInt()),
                    true,
                )
            } else {
                base
            }
            try {
                val read = recogniseWithRetry(input, source, level, engine) {}
                for (line in read) {
                    if (line.text.isBlank()) continue
                    val back = line.fromCrop(factor, region.left, region.top)
                    if (region.contains(back.box.centerX(), back.box.centerY())) lines.add(back)
                }
            } finally {
                if (input !== base) input.recycle()
                base.recycle()
            }
        }
        return PaddleOcrMath.orderBlocks(lines) to regions.size
    }

    /**
     * Reads the page in bands (see [PageWindows]), each enlarged and read alone like a hand-drawn selection.
     * It only adds to a first reading, so a failure here leaves that reading as it was.
     */
    private suspend fun recogniseByWindows(
        bitmap: Bitmap,
        source: String,
        level: Int,
        engine: OcrEngine,
        betweenWindows: suspend () -> Unit,
    ): List<TextBlock> {
        val windows = PageWindows.plan(bitmap.width, bitmap.height)
        if (windows.isEmpty() || windows.size > PageWindows.MAX_WINDOWS) return emptyList()
        val first = windows.first().area
        if (PageWindows.factor(first.width(), first.height(), maxOcrRegionPixels) < PageWindows.MIN_ENLARGE) return emptyList()
        val lines = ArrayList<TextBlock>()
        try {
            for ((index, window) in windows.withIndex()) {
                if (index > 0) betweenWindows()
                val area = window.area
                val factor = PageWindows.factor(area.width(), area.height(), maxOcrRegionPixels)
                val base = Bitmap.createBitmap(bitmap, area.left, area.top, area.width(), area.height())
                val input = if (kotlin.math.abs(factor - 1f) > 0.01f) {
                    Bitmap.createScaledBitmap(
                        base,
                        max(16, (area.width() * factor).roundToInt()),
                        max(16, (area.height() * factor).roundToInt()),
                        true,
                    )
                } else {
                    base
                }
                try {
                    for (line in recogniseWithRetry(input, source, level, engine) {}) {
                        if (line.text.isBlank()) continue
                        val back = line.fromCrop(factor, area.left, area.top)
                        if (window.core.contains(back.box.centerX(), back.box.centerY())) lines.add(back)
                    }
                } finally {
                    if (input !== base) input.recycle()
                    base.recycle()
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logcat(LogPriority.WARN, error) { "Window reading stopped; the first reading is kept" }
        }
        return lines
    }

    /** A line read in an enlarged crop, mapped back to original-page pixels. */
    private fun TextBlock.fromCrop(factor: Float, x: Int, y: Int): TextBlock {
        val transform = OcrCoordinateTransform.cropToOriginalPage(factor, x, y)
        val bounds = transform.mapBounds(box.left, box.top, box.right, box.bottom)
        val mappedCorners = if (corners.size == 8) transform.mapCorners(corners) else corners
        return copy(
            box = Rect(bounds[0], bounds[1], bounds[2], bounds[3]),
            corners = mappedCorners,
            angle = if (mappedCorners.size == 8) TextGeometry.angleOf(mappedCorners) else transform.mapAngle(angle),
        )
    }
    // KMK <--

    private suspend fun recogniseTall(
        bitmap: Bitmap,
        source: String,
        engine: OcrEngine = ocr,
        betweenStrips: suspend () -> Unit = {},
    ): List<TextBlock> {
        if (bitmap.height <= STRIP_HEIGHT + STRIP_OVERLAP) return engine.recognise(bitmap, source)
        val all = ArrayList<TextBlock>()
        var y = 0
        while (y < bitmap.height) {
            val last = y + STRIP_HEIGHT + STRIP_OVERLAP >= bitmap.height
            val h = if (last) bitmap.height - y else STRIP_HEIGHT + STRIP_OVERLAP
            val strip = Bitmap.createBitmap(bitmap, 0, y, bitmap.width, h)
            try {
                for (block in engine.recognise(strip, source)) {
                    val centre = block.box.centerY()
                    val keepFrom = if (y > 0) STRIP_OVERLAP / 2 else 0
                    val keepTo = if (last) h else h - STRIP_OVERLAP / 2
                    if (centre in keepFrom until keepTo) {
                        all.add(block.offsetBy(0, y)) // KMK: the outline moves with the box
                    }
                }
            } finally {
                strip.recycle()
            }
            if (last) break
            betweenStrips()
            y += STRIP_HEIGHT
        }
        return all
    }

    private fun encode(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream(bitmap.byteCount / 8)
        // KMK -->
        // Lossless for normal pages: JPEG's colour subsampling blurred coloured lettering and made it look faded.
        // Very large pages keep high-quality JPEG, which is far faster and has no size limit.
        val lossless = bitmap.width.toLong() * bitmap.height <= LOSSLESS_MAX_PIXELS
        val ok = if (lossless) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        } else {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 98, out)
        }
        // KMK <--
        if (!ok) throw PageTranslationException("Could not encode the translated page")
        return out.toByteArray()
    }

    private const val LOSSLESS_MAX_PIXELS = 12_000_000L // KMK

    private const val OCR_LEVEL_FAST = 0 // KMK
    private const val OCR_LEVEL_ACCURATE = 2 // KMK
    private const val IDLE_RELEASE_STEP_MS = 10_000L // KMK
    private const val IDLE_RELEASE_TRIES = 12 // KMK
    private const val MAX_PIXELS = 40_000_000L
    private const val BLOCKS_CACHE_BYTES = 32L * 1024 * 1024
    private const val MAX_RETRY_PIXELS = 12_000_000L
    private const val MIN_BATCH = 4
    private const val MAX_BATCH = 90
    private const val MEDIUM_BATCH_DELAY_MS = 180L
    private const val SLOW_BATCH_DELAY_MS = 500L
    private const val MIN_BAND_PX = 1200
    private const val VISION_MAX_SIDE = 1568
    private const val STRIP_HEIGHT = 1500
    private const val STRIP_OVERLAP = 200
    private const val DETECTOR_CROP_MARGIN = 0.28f
    private const val OCR_DESKEW_MIN_DEGREES = 1.5f
    private const val EXHAUSTIVE_SCALE = 1.6f // KMK
    private const val MAX_AHEAD_REPORTS = 12 // KMK
    // KMK -->
    private const val MAX_READ_REGIONS = 90
    private const val REGION_TARGET_SIDE = 900f
    private const val REGION_MAX_ENLARGE = 3f
    // KMK <--
    private const val CLEAN_PATCH_VERSION = "hayai-v2" // KMK: OpenCV threshold fix, dominant-colour flat fill
}
