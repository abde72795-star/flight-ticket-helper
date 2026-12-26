package eu.kanade.tachiyomi.ui.reader.translate

import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.LruCache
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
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

    /** Partial region reads survive a whole-page fallback so already translated bubbles are not dispatched twice. */
    private data class RegionReadResult(
        val lines: List<TextBlock>,
        val regionCount: Int,
        val complete: Boolean,
    )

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
        TranslatedPageCache(
            File(application.cacheDir, "translated_blocks"),
            maxBytes = { BLOCKS_CACHE_BYTES },
            maxAgeMs = CACHE_MAX_AGE_MS, // KMK
        )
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
        // KMK -->
        val job = frontJobs.start({ 0 }, Status.Working(active, Status.Stage.OCR))
        manualJob = job
        refreshFront()
        // KMK <--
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
            // KMK -->
            running.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (manualJob === job) manualJob = null
            frontJobs.finish(job, if (success) Status.Done(cached = false) else Status.Idle)
            refreshFront()
            // KMK <--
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
            // KMK: the last try reads the patch with inverted colours, for light lettering on a dark balloon.
            for ((margin, enlarge, inverted) in listOf(Triple(0.12f, true, false), Triple(0f, false, false), Triple(0.12f, true, true))) {
                val padX = (width * margin).toInt()
                val padY = (height * margin).toInt()
                val areaX = (x - padX).coerceAtLeast(0)
                val areaY = (y - padY).coerceAtLeast(0)
                val areaW = (x + width + padX).coerceAtMost(bitmap.width) - areaX
                val areaH = (y + height + padY).coerceAtMost(bitmap.height) - areaY
                val cut = Bitmap.createBitmap(bitmap, areaX, areaY, areaW, areaH)
                // KMK -->
                if (inverted && !Inversion.worthTrying(Inversion.darkShare(cut))) {
                    cut.recycle()
                    continue
                }
                val base = if (inverted) Inversion.invertedCopy(cut).also { cut.recycle() } else cut
                // KMK <--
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

            report(manualJob, Status.Working(running.value, Status.Stage.TRANSLATING)) // KMK
            val textToTranslate = prepareTranslationText(text, source)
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
        cleanBackground.clear()
        manualCache.clear()
        cache.clear()
        blocksCache.clear()
        translatedImageMemory.evictAll()
        partialImageMemory.evictAll()
        noTextPages.clear()
        blankPages.clear()
        readyPages.clear()
        logoMemory.clear()
    }

    private val mlKitOcr by lazy { MlKitOcrEngine() }
    private val paddleOcr by lazy {
        // Keep user confidence filtering after recognition/classification, not inside box detection.
        PaddleOcrEngine(
            application,
            Injekt.get<NetworkHelper>().client,
            File(application.filesDir, "paddle_ocr_v6"),
            mlKitOcr,
            fallbackOnEmpty = false,
            confidenceThresholdPercent = { 0 },
        )
    }
    private val paddleTinyQuickOcr by lazy {
        PaddleOcrEngine(
            application,
            Injekt.get<NetworkHelper>().client,
            File(application.filesDir, "paddle_ocr_v6_tiny_quick"),
            mlKitOcr,
            profile = PaddleOcrModelProfile.V6_TINY_QUICK,
            fallbackOnEmpty = false,
            confidenceThresholdPercent = { 0 },
        )
    }
    private val paddleTinyDetectorOcr by lazy {
        PaddleOcrEngine(
            application,
            Injekt.get<NetworkHelper>().client,
            File(application.filesDir, "paddle_ocr_v6_tiny_detector"),
            mlKitOcr,
            profile = PaddleOcrModelProfile.V6_TINY_DETECTOR,
            fallbackOnEmpty = false,
            confidenceThresholdPercent = { 0 },
        )
    }
    private val paddleSmallOcr by lazy {
        PaddleOcrEngine(
            application,
            Injekt.get<NetworkHelper>().client,
            File(application.filesDir, "paddle_ocr_v6_small"),
            mlKitOcr,
            profile = PaddleOcrModelProfile.V6_SMALL,
            fallbackOnEmpty = false,
            confidenceThresholdPercent = { 0 },
        )
    }
    private val paddleOcrV5 by lazy {
        PaddleOcrEngine(
            application,
            Injekt.get<NetworkHelper>().client,
            File(application.filesDir, "paddle_ocr_v5"),
            mlKitOcr,
            profile = PaddleOcrModelProfile.V5_MOBILE,
            fallbackOnEmpty = false,
            confidenceThresholdPercent = { 0 },
        )
    }
    private val ascentAutoOcr by lazy { AscentAutoOcrEngine(mlKitOcr, paddleOcr) }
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
            OcrEngineMode.PADDLE_MANGA_V6 -> paddleOcr
            OcrEngineMode.NCNN -> ncnnOcr
            OcrEngineMode.MLKIT -> mlKitOcr
        }

    // KMK -->
    private fun engineFor(mode: ReadingMode, language: String): OcrEngine = when (mode) {
        ReadingMode.ML_KIT -> mlKitOcr
        ReadingMode.ML_PLUS_PP -> ascentAutoOcr
        ReadingMode.PP_TINY -> paddleTinyQuickOcr
        ReadingMode.PP_FAST -> paddleTinyQuickOcr
        ReadingMode.PP_FULL -> paddleSmallOcr
    }
    // KMK <--

    val cache: TranslatedPageCache by lazy {
        TranslatedPageCache(
            directory = File(application.cacheDir, "translated_pages"),
            maxBytes = { preferences.cacheMaxMb().get().toLong() * 1024L * 1024L },
            maxAgeMs = CACHE_MAX_AGE_MS,
        )
    }

    // Ascent PageTranslation: separate byte-weighted LRU caches for final and partial page images.
    private val translatedImageMemory = object : LruCache<String, ByteArray>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    private val partialImageMemory = object : LruCache<String, ByteArray>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    private fun getTranslatedPageImage(key: String): ByteArray? {
        translatedImageMemory.get(key)?.let { return it }
        val bytes = cache.get(key) ?: return null
        translatedImageMemory.put(key, bytes)
        return bytes
    }

    private fun putTranslatedPageImage(key: String, bytes: ByteArray) {
        cache.put(key, bytes)
        translatedImageMemory.put(key, bytes)
        partialImageMemory.remove(key)
    }

    private suspend fun publishPartialPageImage(
        key: String,
        bytes: ByteArray,
        publish: suspend (ByteArray) -> Unit,
    ) {
        partialImageMemory.put(key, bytes)
        publish(bytes)
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)

    /**
     * What the toolbar shows: the state of the page in front of the reader only. Pages read ahead in the
     * background never turn it on, and a page already finished there shows as finished when the reader arrives.
     */
    val status: StateFlow<Status> = _status

    // KMK -->
    private val frontJobs = FrontPageStatus<Status>(Status.Idle) { it is Status.Working }

    /** The hand-selection being read, if any; it always belongs to the page in front. */
    @Volatile private var manualJob: FrontPageStatus.Job<Status>? = null

    init {
        // Turning to another page changes which job is the front one, with no job having moved on.
        PageOrder.listener = { refreshFront() }
    }

    /** Publishes the state of the front page's job. */
    fun refreshFront() {
        _status.value = frontJobs.current()
    }

    private fun report(job: FrontPageStatus.Job<Status>?, status: Status) {
        if (job == null) return
        frontJobs.update(job, status)
        refreshFront()
    }
    // KMK <--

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
    /** Translation calls are serialised and priority-ordered so an old chapter cannot flood providers. */
    // KMK -->
    // Background pages share one permit, as before; a second one is kept for the page in front of the reader
    // (priority 0), so it never waits behind a slow request made for a page ahead.
    private val translationGate = PriorityGate(permits = 2, urgentUpTo = 0)

    /** Spellings of a site's logo seen so far, dropped before translation. */
    private val logoMemory = LogoNoise.Memory()
    // KMK <--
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
    suspend fun pretranslate(bytes: ByteArray, seriesId: Long?, scan: Scan, pageRef: PageRef? = null, priority: () -> Int) {
        if (!preferences.enabled().get() || bytes.isEmpty()) return
        _lookaheadInProgress.update { it + 1 }
        try {
            // Diagnostics never stop reading ahead; each report is kept until that page is reached.
            val result = translateBytes(bytes, publishStatus = false, seriesId = seriesId, priority = priority, scan = scan, pageRef = pageRef)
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
        onPartialImage: suspend (ByteArray) -> Unit = {},
        // KMK: on a retranslate, the part of the page on screen as fractions of the image; null means all of it.
        visibleArea: RectF? = null,
        pageRef: PageRef? = null, // KMK
        // KMK: where the reader is looking, as fractions of the image; a tall page is read from there first.
        focus: (suspend () -> RectF?)? = null,
        priority: () -> Int = { 0 },
    ): ByteArray? = translateBytes(
        bytes,
        publishStatus = true,
        pageRef = pageRef, // KMK
        focus = focus, // KMK
        forceRetranslate = forceRetranslate,
        seriesId = seriesId,
        onPartialImage = onPartialImage,
        priority = priority,
        visibleArea = visibleArea,
    )

    private suspend fun translateBytes(
        bytes: ByteArray,
        publishStatus: Boolean,
        forceRetranslate: Boolean = false,
        seriesId: Long? = null,
        onPartialImage: suspend (ByteArray) -> Unit = {},
        priority: () -> Int,
        scan: Scan? = null,
        visibleArea: RectF? = null,
        pageRef: PageRef? = null, // KMK
        focus: (suspend () -> RectF?)? = null, // KMK
    ): ByteArray? {
        // KMK -->
        val job = if (publishStatus) {
            running.update { it + 1 }
            frontJobs.start(priority, Status.Working(running.value)).also { refreshFront() }
        } else {
            null
        }
        // KMK <--
        try {
            // KMK: the page's identity travels in the coroutine context so translation can keep chapter context.
            val pageContext = (pageRef ?: kotlin.coroutines.EmptyCoroutineContext) +
                (focus?.let { PageFocus(it) } ?: kotlin.coroutines.EmptyCoroutineContext)
            return withContext(pageContext) {
                withIOContext {
                    run(bytes, publishStatus, forceRetranslate, seriesId, priority, scan, onPartialImage, visibleArea, job)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PageTranslationException) {
            logcat(LogPriority.WARN, e) { "Page translation failed" }
            report(job, Status.Failed(e.message ?: "Translation failed")) // KMK
            if (publishStatus) reportOutcome("failed", e) // KMK
            return null
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Page translation failed" }
            report(job, Status.Failed(e.message ?: e.javaClass.simpleName)) // KMK
            if (publishStatus) reportOutcome("failed", e) // KMK
            return null
        } finally {
            // KMK -->
            if (job != null) {
                running.updateAndGet { (it - 1).coerceAtLeast(0) }
                // A job stopped half way (a newer page won, the reader left) shows nothing, not a scanner.
                frontJobs.finish(job, job.status.let { if (it is Status.Working) Status.Idle else it })
                refreshFront()
            }
            // KMK <--
        }
    }

    private suspend fun run(
        bytes: ByteArray,
        publishStatus: Boolean,
        forceRetranslate: Boolean,
        seriesId: Long?,
        priority: () -> Int,
        scan: Scan? = null,
        onPartialImage: suspend (ByteArray) -> Unit = {},
        visibleArea: RectF? = null,
        job: FrontPageStatus.Job<Status>? = null, // KMK
    ): ByteArray? {
        val metrics = PageMetrics(SystemClock::elapsedRealtime) // KMK
        TranslationBatchPlanner.configure(preferences.batchChars().get()) // KMK: the batch-size slider
        ensureVisiblePage(publishStatus, priority)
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
            "ocr-reading=ascent-levels-v16-chinese-stock-recovery-merge",
            "translation-quality=arabic-script-gate-v3-refusal-phonetic",
            "translation-scheduling=progressive-400-700-700-context-v4",
        ).joinToString("|")
        val imageHash = TranslatedPageCache.sha256(bytes)
        val manual = manualBlocks(imageHash, target) // KMK
        // KMK: a page read ahead already made its OCR report; hand it over now that the reader is on it.
        if (publishStatus && preferences.ocrDiagnostics().get()) aheadReports.remove(imageHash)?.let { copyDiagnostics(it) }
        val pageKey = TranslatedPageCache.key(imageHash, cacheOcrId, source, target, "$signature|manual=${manual.hashCode()}", PageRenderer.VERSION, style)
        // KMK -->
        val readyKey = TranslatedPageCache.key(imageHash, "any-pass", source, target, "$signature|manual=${manual.hashCode()}", PageRenderer.VERSION, style)
        val publishPartial: suspend (ByteArray) -> Unit = { partial ->
            publishPartialPageImage(pageKey, partial, onPartialImage)
        }
        if (!forceRetranslate && manual.isEmpty() && imageHash in blankPages) {
            scan?.onBlank?.invoke()
            scan?.onRecognised?.invoke(false)
            report(job, Status.Idle) // KMK
            if (publishStatus) reportOutcome("skipped: page is blank") // KMK
            return null
        }
        if (!forceRetranslate) {
            readyPages[readyKey]?.takeIf { it != pageKey }?.let { getTranslatedPageImage(it) }?.let {
                scan?.onRecognised?.invoke(true)
                report(job, Status.Done(cached = true)) // KMK
                return it
            }
        }
        // KMK <--
        if (!forceRetranslate) {
            getTranslatedPageImage(pageKey)?.let {
                // A cached pretranslation still counts as a successful lookahead result.
                scan?.onRecognised?.invoke(true)
                report(job, Status.Done(cached = true)) // KMK
                return it
            }
        }
        // Same text, new font/colour: redraw from the stored translation without asking the provider again.
        // Bump this marker whenever OCR grouping/reading-order logic changes, so stale block layouts are never reused.
        val blockCacheSuffix = "|$source|$target|$signature|series=$seriesId|ocr-layout-v19-slice-streaming-sanitized-v2-deskewed-region-ocr-v1-tight-columns-unified-text-region-consensus-v3-title-memory-v1"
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
            // KMK: an earlier reading found nothing to translate; say so instead of staying silent.
            if (publishStatus) reportOutcome("skipped: no text to translate on an earlier reading")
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
                metrics.mark("lock") // KMK
                // Another request for this page may have finished while this one waited for the gate.
                if (!forceRetranslate) {
                    getTranslatedPageImage(pageKey)?.let {
                        // Another worker may have populated this page while we waited for the page lock.
                        scan?.onRecognised?.invoke(true)
                        report(job, Status.Done(cached = true)) // KMK
                        return@withLock it
                    }
                }
                // KMK -->
                // The gate covers only the memory and CPU heavy steps, not the wait for the translator.
                // A page whose text is already known only needs drawing, not the OCR queue.
                var storedCacheKey = blocksKey
                val storedCandidate = if (forceRetranslate) {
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
                // Complete pages redraw without OCR. Partial pages are OCR-read again, but their
                // validated translations are reused by stable bubble ID instead of being sent twice.
                val cachedPartial = storedCandidate?.takeIf { cached ->
                    cached.any { it.translated.isBlank() } && cached.any { it.translated.isNotBlank() }
                }
                val stored = storedCandidate?.takeIf { cached -> cached.all { it.translated.isNotBlank() } }
                if (stored != null && storedCacheKey != blocksKey) {
                    blocksCache.put(blocksKey, json.encodeToString(stored).toByteArray(Charsets.UTF_8))
                }
                // The retranslate button keeps the saved translation of every batch that is not on screen.
                val previous: List<StoredBlock> = if (accurateRetranslate) {
                    blockCacheKeys.firstNotNullOfOrNull { candidateKey ->
                        blocksCache.get(candidateKey)?.let { saved ->
                            runCatching {
                                json.decodeFromString<List<StoredBlock>>(String(saved, Charsets.UTF_8))
                            }.getOrNull()
                        }
                    }.orEmpty()
                } else {
                    emptyList()
                }
                val diagnose = preferences.ocrDiagnostics().get()
                var pageReport = ""
                var batchesSent = 0
                var gateHeld = false
                var decoded: Bitmap? = null
                var pageAnalysis: Deferred<CaptionRegion.Page>? = null
                var analysedPage: CaptionRegion.Page? = null
                var analysisResolved = false
                val renderedBlockIds = HashSet<String>()
                var restorationCacheCleared = false
                var renderSuccessful = true
                // KMK: what was translated and drawn while the page was still being read.
                val early = EarlyDraw()
                var surface: Bitmap? = null
                if (stored == null) {
                    gate.acquire(priority)
                    gateHeld = true
                }
                metrics.mark("gate") // KMK
                // KMK <--
                try {
                    val bitmap = decode(bytes).also { decoded = it }
                    metrics.mark("decode") // KMK
                    surface = bitmap // KMK
                    ensureVisiblePage(publishStatus, priority)
                    // KMK -->
                    // A blank page is skipped straight away: no OCR, no translation, no drawing.
                    if (stored == null && !forceRetranslate && manual.isEmpty() && BlankPageDetector.isBlank(bitmap)) {
                        blankPages.add(imageHash)
                        noTextPages.add(blocksKey)
                        scan?.onBlank?.invoke()
                        scan?.onRecognised?.invoke(false)
                        report(job, Status.Idle) // KMK
                        return@withLock null
                    }
                    // KMK -->
                    // OpenCV-side page analysis runs beside OCR instead of after it; the renderer matches
                    // every OCR outline to its bubble from this map, so nothing is analysed twice.
                    pageAnalysis = analysisScope.async { CaptionRegion.page(bitmap) }
                    // KMK <--
                    var complete = true
                    val translatedBlocks: List<TranslatedBlock>
                    var usedVision = false
                    var profileName = ""
                    if (stored != null) {
                        translatedBlocks = stored.map {
                            TranslatedBlock(Rect(it.left, it.top, it.right, it.bottom), it.original, it.translated, it.id, it.readingOrder, it.verticalSource, it.angle, it.corners) // KMK
                        }
                        complete = translatedBlocks.all { it.translated.isNotBlank() }
                    } else {
                        // KMK -->
                        // A page saved half-translated shows what it already has at once, on a throwaway copy:
                        // the full reading below still redraws everything, but the reader is not left waiting for it.
                        if (cachedPartial != null && publishStatus && !accurateRetranslate && !forceRetranslate) {
                            val saved = cachedPartial.filter { it.translated.isNotBlank() }.map {
                                TranslatedBlock(Rect(it.left, it.top, it.right, it.bottom), it.original, it.translated, it.id, it.readingOrder, it.verticalSource, it.angle, it.corners)
                            }
                            if (saved.isNotEmpty()) {
                                report(job, Status.Working(running.value, Status.Stage.RENDERING))
                                val early = bitmap.copy(Bitmap.Config.ARGB_8888, true)
                                try {
                                    val ready = pageAnalysis?.takeIf { it.isCompleted }?.let { runCatching { it.getCompleted() }.getOrNull() }
                                    renderBlocksInto(early, saved, style, target, imageHash, priority, ready, publishStatus)
                                    ensureVisiblePage(publishStatus, priority)
                                    metrics.mark("saved_drawn")
                                    publishPartial(encode(early))
                                } finally {
                                    early.recycle()
                                }
                            }
                        }
                        // KMK <--
                        report(job, Status.Working(running.value, Status.Stage.OCR)) // KMK
                        // OCR uses its own recognition dictionary setting; translation source is a separate gate.
                        // KMK -->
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
                            // Stop obsolete visible-page work at every natural OCR yield point.
                            ensureVisiblePage(publishStatus, priority)
                            // KMK: hand the permit over only to a page nearer to the reader; a page that is on screen
                            // keeps reading instead of alternating strip by strip with a prefetched one.
                            val yieldedAt = SystemClock.elapsedRealtime()
                            gate.yieldToNearer(priority) { gateHeld = false }
                            val waited = SystemClock.elapsedRealtime() - yieldedAt
                            if (waited >= HANDOVER_MIN_MS) metrics.handedOver(waited)
                            ensureVisiblePage(publishStatus, priority)
                        }
                        // Each page owns its diagnostics collector. OCR may yield between regions while
                        // another prefetched page runs, so counters must not live on the shared engine.
                        val autoDiagnostics = AscentAutoOcrEngine.DiagnosticCollector()
                        val modelDiagnostics = OcrRunDiagnosticsCollector()
                        val regionDiagnostics = OcrRegionDiagnosticsCollector(enabled = diagnose)
                        var regionCount = 0
                        // KMK --> Progressive reading: a long page, or one read by regions, is translated as it is read.
                        val progressive = publishStatus && !forceRetranslate && !quickPage && cachedPartial == null &&
                            bitmap.width.toLong() * bitmap.height <= MAX_EARLY_PIXELS
                        val readings = Channel<Reading>(Channel.CONFLATED)
                        val onSliceCompleted: (List<TextBlock>, Int, Boolean, Boolean) -> Unit = { read, readDownTo, cleanCut, finalPage ->
                            metrics.sliceCompleted()
                            if (progressive) {
                                val lines = read.map { it.copy(box = Rect(it.box)) }
                                readings.trySend(Reading(lines, readDownTo, cleanCut, finalPage))
                            }
                        }
                        val recognisedLines = coroutineScope {
                            val translating = if (progressive) {
                                launch {
                                    translateWhileReading(
                                        early, readings, bitmap, source, target, style, imageHash, manual,
                                        priority, pageAnalysis, metrics, publishPartial,
                                    )
                                }
                            } else {
                                null
                            }
                            val voteScope = ScriptVoteScope(seriesId) // KMK
                            val read = withContext(autoDiagnostics + modelDiagnostics + regionDiagnostics + DetectionLevel(readLevel) + voteScope) {
                                // KMK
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
                                // Fastest keeps the single-pass path. Balanced ML+PP and Careful
                                // use the PP detector to locate ROIs; the selected engine (including
                                // ML Kit inside Auto) performs recognition on those crops.
                                val sureThreshold = if (accurateRetranslate) {
                                    2.0f
                                } else {
                                    readingMode?.sure ?: if (readLevel >= OCR_LEVEL_ACCURATE) 0.97f else 0.85f
                                }

                                // Ascent a5p reads full-width page slices through its OCR controller.
                                // Do not run Shinpo's separate detector-window / recovery pipeline first.
                                val lines = recogniseWithRetry(
                                    bitmap = bitmap,
                                    source = ocrLanguage,
                                    level = readLevel,
                                    engine = readEngine,
                                    exhaustive = accurateRetranslate,
                                    sureThreshold = sureThreshold,
                                    betweenStrips = yieldGate,
                                    sourceBytes = bytes,
                                    onSliceCompleted = onSliceCompleted,
                                )
                                lines
                            }
                            // Final cumulative snapshot after window and closer-look recovery too.
                            onSliceCompleted(read, bitmap.height, false, true)
                            // The page is read: finish the batch in flight, start no other early one.
                            early.readingDone = true
                            readings.close()
                            // KMK: the reading is over, so the next page may be read while this one's translations
                            // finish; waiting for them with the permit held kept every other page waiting.
                            if (gateHeld) {
                                gateHeld = false
                                gate.release()
                            }
                            metrics.mark("read_closed") // KMK: until ocr_done the page waits for early translations
                            translating?.join()
                            metrics.read()
                            // KMK: which ML Kit packs were asked, how often and for how long (the vote loads CJK packs)
                            voteScope.summary().takeIf { it.isNotEmpty() }?.let { metrics.note("mlkit_script", it) }
                            read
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
                        val modelReport = if (modelReports.isEmpty()) {
                            ""
                        } else {
                            "\n== OCR MODEL DETAILS ==\n" + modelReports.joinToString("\n")
                        }
                        val regionTrace = regionDiagnostics.report()
                        val regionReport = if (regionTrace.isEmpty()) "" else "\n== OCR REGION FLOW ==\n$regionTrace"
                        val retryReport = buildString {
                            if (quickAccurateAttempted) append("\nquick_to_accurate=performed")
                            if (accurateFullPageRetryAttempted) append("\naccurate_full_page_retry=performed")
                            if (closerLookReport.isNotEmpty()) append("\n== CLOSER LOOK ==\n" + closerLookReport.joinToString("\n"))
                        }
                        // The report is made before grouping, which may change the blocks it is given.
                        val rawReport = if (diagnose) {
                            "engine=${scanOcr.id} lang=$ocrLanguage level=${ocrLevel()} regions=$regionCount ${bitmap.width}x${bitmap.height} " +
                                "${diagnosticMs}ms region_pixel_budget=$maxOcrRegionPixels\n== RAW (${recognisedLines.size}) ==\n" + describeBlocks(recognisedLines) +
                                autoReport + modelReport + regionReport + retryReport +
                                if (orientations.isEmpty()) "" else "\n== ORIENTATIONS ==\n$orientations"
                        } else {
                            ""
                        }
                        // KMK <--
                        val sentenceBlocks = groupLines(bitmap, recognisedLines) // KMK
                        metrics.mark("grouped") // KMK
                        // KMK -->
                        if (diagnose) {
                            val report = "$rawReport== GROUPED (${sentenceBlocks.size}) ==\n${describeBlocks(sentenceBlocks)}"
                            pageReport = report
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
                        val selectedBlocks = selectBlocks(bitmap, sentenceBlocks) // KMK
                        if (diagnose) {
                            pageReport += "\n== SELECTED OCR (${selectedBlocks.size}) ==\n" +
                                describeBlocks(selectedBlocks)
                        }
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
                        if (diagnose) {
                            pageReport += "\n== TRANSLATION INPUT (${blocks.size}) ==\n" +
                                blocks.mapIndexed { index, block ->
                                    val sourceForBlock = blockSources[index]
                                    val normalizedText = PaddleOcrMath.normalizeForTranslation(block.text)
                                    val requestText = prepareTranslationText(block.text, sourceForBlock)
                                    "[$index] source=$sourceForBlock chars=${requestText.length} " +
                                        "source_repaired=${requestText != normalizedText} " +
                                        "text=${requestText.replace("\n", " / ").take(1200)}\n"
                                }.joinToString("")
                        }
                        if (blocks.isEmpty() && manual.isEmpty()) {
                            // Report a confirmed empty page immediately. A positive result is reported
                            // only after translation and rendering finish in pretranslate(); reporting
                            // it here would hide provider/render failures from the lookahead retry path.
                            scan?.onRecognised?.invoke(false)
                            // A quick look ahead may miss text: only a full reading marks the page as empty.
                            if ((!quickPage && scan == null) || scan?.final == true || (scan == null && accurateFullPageRetryAttempted)) {
                                noTextPages.add(blocksKey)
                            }
                            // KMK -->
                            val wrongLanguage = source != TranslationLanguages.AUTO && candidateBlocks.isNotEmpty()
                            report(job, if (wrongLanguage) Status.Failed(NO_SOURCE_LANGUAGE_TEXT) else Status.Idle)
                            // KMK <--
                            if (diagnose) {
                                pageReport += "\n== TRANSLATION OUTPUT ==\nno blocks reached translation input\n"
                                if (publishStatus) copyDiagnostics(pageReport) else aheadReports[imageHash] = pageReport
                            }
                            return@withLock null
                        }
                        // Reuse recurring short headings only inside the same manga and page region.
                        // The cached translation remains visible; only the provider request is skipped.
                        val titleMemory = if (seriesId != null) readTitleMemory(seriesId) else null
                        val translatedTexts = MutableList(blocks.size) { "" }
                        val reusedTitleIndexes = mutableSetOf<Int>()
                        if (!forceRetranslate && cachedPartial != null) {
                            val savedById = cachedPartial.associateBy { it.id }
                            blocks.forEachIndexed { index, block ->
                                val saved = savedById[block.id]
                                if (
                                    saved != null &&
                                    saved.original == block.text &&
                                    saved.translated.isNotBlank() &&
                                    TranslationQualityGate.inspect(block.text, saved.translated, target, blockSources[index]).accepted
                                ) {
                                    translatedTexts[index] = saved.translated
                                    reusedTitleIndexes.add(index)
                                }
                            }
                        }
                        if (titleMemory != null && !forceRetranslate) {
                            blocks.forEachIndexed { index, block ->
                                val centerX = block.box.exactCenterX() / bitmap.width.toFloat()
                                val centerY = block.box.exactCenterY() / bitmap.height.toFloat()
                                if (RepeatedTitleMemory.isCandidate(block.text, centerX, centerY)) {
                                    val match = RepeatedTitleMemory.find(
                                        entries = titleMemory,
                                        text = block.text,
                                        centerX = centerX,
                                        centerY = centerY,
                                        source = blockSources[index],
                                        target = target,
                                        translatorSignature = signature,
                                        pageHash = imageHash,
                                    )
                                    if (match != null) {
                                        translatedTexts[index] = match.translated
                                        reusedTitleIndexes.add(index)
                                    }
                                }
                            }
                        }
                        // KMK -->
                        val fallbackTexts = MutableList(blocks.size) { "" }
                        if (previous.isNotEmpty()) {
                            val boxes = blocks.map { it.box.toScopeBox() }
                            val selected = visibleArea?.let { area ->
                                RetranslateScope.selected(
                                    texts = blocks.map { it.text },
                                    boxes = boxes,
                                    visible = RetranslateScope.Box(
                                        (area.left * bitmap.width).toInt(),
                                        (area.top * bitmap.height).toInt(),
                                        (area.right * bitmap.width).toInt(),
                                        (area.bottom * bitmap.height).toInt(),
                                    ),
                                )
                            } ?: blocks.indices.toSet()
                            val matches = RetranslateScope.match(
                                boxes,
                                previous.map { RetranslateScope.Box(it.left, it.top, it.right, it.bottom) },
                            )
                            matches.forEachIndexed { index, savedIndex ->
                                val saved = previous.getOrNull(savedIndex) ?: return@forEachIndexed
                                val verdict = TranslationQualityGate
                                    .inspect(saved.original, saved.translated, target, blockSources[index])
                                if (!verdict.accepted) return@forEachIndexed
                                fallbackTexts[index] = saved.translated
                                if (index !in selected) {
                                    translatedTexts[index] = saved.translated
                                    reusedTitleIndexes.add(index)
                                }
                            }
                        }
                        // KMK <--
                        // KMK --> Early translations are kept. Their drawing is kept too when the full reading agrees
                        // with every one of them; otherwise the page is drawn again from the untouched original.
                        val earlyIndexes = HashSet<Int>()
                        if (early.texts.isNotEmpty()) {
                            val matches = RetranslateScope.match(blocks.map { it.box.toScopeBox() }, early.boxes())
                            matches.forEachIndexed { index, earlyIndex ->
                                val saved = early.texts.getOrNull(earlyIndex) ?: return@forEachIndexed
                                if (saved.original != blocks[index].text) return@forEachIndexed
                                translatedTexts[index] = saved.translated
                                reusedTitleIndexes.add(index)
                                earlyIndexes.add(index)
                            }
                            batchesSent = early.batches
                            usedVision = early.usedVision
                            profileName = early.profileName
                            // KMK: blocks of the final grouping that the early translation already covered
                            metrics.note("early_matched", "${earlyIndexes.size}/${blocks.size}_of_${early.texts.size}")
                            val drawing = early.surface
                            if (drawing != null && earlyIndexes.size == early.texts.size) {
                                surface = drawing
                                earlyIndexes.forEach { renderedBlockIds += blocks[it].id }
                                if (early.renderFailed) renderSuccessful = false
                            }
                        }
                        val page = surface ?: bitmap
                        // KMK <--
                        val pendingIndexes = blocks.indices.filterNot { it in reusedTitleIndexes }
                        // KMK -->
                        gate.release()
                        gateHeld = false
                        // KMK <--
                        // Redraw validated bubbles restored from a partial-page cache immediately; only missing
                        // bubbles should wait for provider responses after the user returns to this page.
                        if (reusedTitleIndexes.isNotEmpty()) {
                            val reusedBlocks = reusedTitleIndexes.mapNotNull { index ->
                                val block = blocks.getOrNull(index) ?: return@mapNotNull null
                                val translated = translatedTexts.getOrNull(index).orEmpty()
                                if (
                                    translated.isBlank() ||
                                    block.id in renderedBlockIds || // KMK: drawn while reading
                                    manual.any { Rect.intersects(Rect(it.left, it.top, it.right, it.bottom), block.box) }
                                ) {
                                    null
                                } else {
                                    PageTranslationMapping.associate(listOf(block), listOf(translated)).firstOrNull()
                                }
                            }
                            if (reusedBlocks.isNotEmpty()) {
                                ensureVisiblePage(publishStatus, priority)
                                report(job, Status.Working(running.value, Status.Stage.RENDERING)) // KMK
                                if (!analysisResolved) {
                                    analysedPage = pageAnalysis?.let { runCatching { it.await() }.getOrNull() }
                                    analysisResolved = true
                                }
                                val restored = renderBlocksInto(
                                    bitmap = page,
                                    blocks = reusedBlocks,
                                    style = style,
                                    targetLanguage = target,
                                    imageHash = imageHash,
                                    priority = priority,
                                    analysedPage = analysedPage,
                                    publishStatus = publishStatus,
                                )
                                renderSuccessful = restored && renderSuccessful
                                renderedBlockIds += reusedBlocks.map { it.id }
                                ensureVisiblePage(publishStatus, priority)
                                // A retranslate keeps the old page on screen until the new one is complete.
                                if (publishStatus && !accurateRetranslate) {
                                    metrics.drawn()
                                    publishPartial(encode(page))
                                }
                            }
                        }
                        // Once asked for, a translation is kept even if the reader scrolls the page away.
                        if (pendingIndexes.isNotEmpty()) {
                            report(job, Status.Working(running.value, Status.Stage.TRANSLATING)) // KMK
                            // Each source language is planned independently; callbacks map local batch indexes
                            // back to their stable page bubble indexes before any drawing takes place.
                            // Keep contiguous reading-order runs by language. A later language must not
                            // jump ahead of earlier bubbles merely because its blocks share a source tag.
                            val sourceRuns = ArrayList<Pair<String, MutableList<Int>>>()
                            pendingIndexes.forEach { index ->
                                val blockSource = blockSources[index]
                                val last = sourceRuns.lastOrNull()
                                if (last?.first == blockSource) {
                                    last.second += index
                                } else {
                                    sourceRuns += blockSource to mutableListOf(index)
                                }
                            }
                            sourceRuns.forEach { (blockSource, indexes) ->
                                ensureVisiblePage(publishStatus, priority)
                                val pendingBlocks = indexes.map { blocks[it] }
                                val pendingTexts = pendingBlocks.map {
                                    prepareTranslationText(it.text, blockSource)
                                }
                                val outcome = translateAll(
                                    bitmap = page,
                                    blocks = pendingBlocks,
                                    texts = pendingTexts,
                                    source = blockSource,
                                    target = target,
                                    priority = priority,
                                    checkCurrentPage = { ensureVisiblePage(publishStatus, priority) },
                                    startBatch = batchesSent,
                                    metrics = metrics,
                                ) { completed ->
                                    ensureVisiblePage(publishStatus, priority)
                                    val newlyTranslated = LinkedHashMap<Int, String>()
                                    completed.forEach { (localIndex, translated) ->
                                        val pageIndex = indexes.getOrNull(localIndex) ?: return@forEach
                                        translatedTexts[pageIndex] = translated
                                        newlyTranslated[pageIndex] = translated
                                    }
                                    if (newlyTranslated.isNotEmpty()) {
                                        // Cache each validated bubble immediately. A cancelled/off-screen page
                                        // can resume after OCR without sending already-completed bubbles again.
                                        val partialStore = blocks.mapIndexed { index, block ->
                                            StoredBlock(
                                                block.box.left, block.box.top, block.box.right, block.box.bottom,
                                                block.text,
                                                translatedTexts[index].ifBlank { fallbackTexts[index] },
                                                block.id,
                                                block.readingOrder,
                                                block.verticalSource, block.angle, block.corners,
                                            )
                                        }
                                        blocksCache.put(
                                            blocksKey,
                                            json.encodeToString(partialStore).toByteArray(Charsets.UTF_8),
                                        )
                                    }
                                    if (newlyTranslated.isNotEmpty() && publishStatus) {
                                        val partialBlocks = newlyTranslated.mapNotNull { (pageIndex, translated) ->
                                            val block = blocks.getOrNull(pageIndex) ?: return@mapNotNull null
                                            if (translated.isBlank() || manual.any {
                                                    Rect.intersects(Rect(it.left, it.top, it.right, it.bottom), block.box)
                                                }
                                            ) {
                                                null
                                            } else {
                                                PageTranslationMapping.associate(listOf(block), listOf(translated)).firstOrNull()
                                            }
                                        }
                                        if (partialBlocks.isNotEmpty()) {
                                            report(job, Status.Working(running.value, Status.Stage.RENDERING)) // KMK
                                            if (!analysisResolved) {
                                                analysedPage = pageAnalysis?.let { runCatching { it.await() }.getOrNull() }
                                                analysisResolved = true
                                            }
                                            if (forceRetranslate && !restorationCacheCleared) {
                                                val inpaint = InpaintModel.fromId(style.inpaint)
                                                cleanBackground.forget("$imageHash-${inpaint.id}-$CLEAN_PATCH_VERSION")
                                                restorationCacheCleared = true
                                            }
                                            ensureVisiblePage(publishStatus, priority)
                                            val restored = renderBlocksInto(
                                                bitmap = page,
                                                blocks = partialBlocks,
                                                style = style,
                                                targetLanguage = target,
                                                imageHash = imageHash,
                                                priority = priority,
                                                analysedPage = analysedPage,
                                                publishStatus = publishStatus,
                                            )
                                            if (!restored) renderSuccessful = false
                                            renderedBlockIds += partialBlocks.map { it.id }
                                            ensureVisiblePage(publishStatus, priority)
                                            if (!accurateRetranslate) {
                                                metrics.drawn()
                                                publishPartial(encode(page))
                                            }
                                        }
                                    }
                                }
                                batchesSent += outcome.batches
                                usedVision = usedVision || outcome.usedVision
                                if (outcome.profileName.isNotBlank()) profileName = outcome.profileName
                                indexes.forEachIndexed { localIndex, pageIndex ->
                                    translatedTexts[pageIndex] = outcome.texts.getOrNull(localIndex).orEmpty()
                                }
                            }
                        }
                        // A text whose new request failed keeps the translation it had before the retranslate.
                        translatedTexts.indices.forEach { index ->
                            if (translatedTexts[index].isBlank()) translatedTexts[index] = fallbackTexts[index]
                        }
                        // Invalid or untranslated blocks remain empty and are deliberately not painted over the source.
                        complete = translatedTexts.indices.all { index ->
                            translatedTexts[index].isNotBlank() &&
                                TranslationQualityGate.inspect(blocks[index].text, translatedTexts[index], target, blockSources[index]).accepted
                        }
                        if (titleMemory != null) {
                            blocks.forEachIndexed { index, block ->
                                val centerX = block.box.exactCenterX() / bitmap.width.toFloat()
                                val centerY = block.box.exactCenterY() / bitmap.height.toFloat()
                                if ((index !in reusedTitleIndexes || index in earlyIndexes) && translatedTexts[index].isNotBlank() &&
                                    TranslationQualityGate.inspect(block.text, translatedTexts[index], target, blockSources[index]).accepted &&
                                    RepeatedTitleMemory.isCandidate(block.text, centerX, centerY)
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
                        val translatedBlocksResult = PageTranslationMapping.associate(blocks, translatedTexts)
                        if (diagnose) {
                            pageReport += "\n== TRANSLATION OUTPUT (${translatedBlocksResult.size}) ==\n" +
                                translatedBlocksResult.mapIndexed { index, block ->
                                    "[${index}] source_chars=${block.original.length} output_chars=${block.translated.length} " +
                                        "source=${block.original.replace("\n", " / ").take(1200)} => " +
                                        "output=${block.translated.replace("\n", " / ").take(1200)}\n"
                                }.joinToString("")
                        }
                        val toStore = translatedBlocksResult.map {
                            StoredBlock(it.box.left, it.box.top, it.box.right, it.box.bottom, it.original, it.translated, it.id, it.readingOrder, it.verticalSource, it.angle, it.outline()) // KMK
                        }
                        // Cache only complete, script-validated pages; failed bubbles can be retried on this page.
                        if (complete) blocksCache.put(blocksKey, json.encodeToString(toStore).toByteArray(Charsets.UTF_8))
                        translatedBlocks = translatedBlocksResult
                    }
                    if (publishStatus) {
                        _recent.value = RecentPage(
                            translatedBlocks.map { it.original to it.translated },
                            profileName.ifBlank { profiles.defaultProfile()?.name.orEmpty() },
                            usedVision,
                        )
                    }
                    report(job, Status.Working(running.value, Status.Stage.RENDERING)) // KMK
                    metrics.mark("final_render_start") // KMK: translations are in; what follows is drawing and encoding
                    if (gateHeld) {
                        gateHeld = false
                        gate.release()
                    }
                    ensureVisiblePage(publishStatus, priority)
                    if (!analysisResolved) {
                        analysedPage = pageAnalysis?.let { runCatching { it.await() }.getOrNull() }
                        analysisResolved = true
                    }
                    if (forceRetranslate && !restorationCacheCleared) {
                        val inpaint = InpaintModel.fromId(style.inpaint)
                        cleanBackground.forget("$imageHash-${inpaint.id}-$CLEAN_PATCH_VERSION")
                        restorationCacheCleared = true
                    }
                    val manualTranslated = withManual(emptyList(), manual)
                    val unrendered = translatedBlocks.filter { block ->
                        block.translated.isNotBlank() &&
                            block.id !in renderedBlockIds &&
                            manualTranslated.none { Rect.intersects(it.box, block.box) }
                    }
                    val finalBlocks = unrendered + manualTranslated
                    if (diagnose) {
                        val finalDrawIds = finalBlocks.mapTo(HashSet()) { it.id }
                        pageReport += "\n== FINAL OVERLAY PLAN (${translatedBlocks.size}) ==\n" +
                            translatedBlocks.mapIndexed { index, block ->
                                "[${index}] box=${block.box.flattenToString()} source_chars=${block.original.length} " +
                                    "translated_chars=${block.translated.length} already_drawn=${block.id in renderedBlockIds} " +
                                    "draw_now=${block.id in finalDrawIds} text=${block.translated.replace("\n", " / ").take(1200)}\n"
                            }.joinToString("")
                        pageReport += "overlay_draw_now=${finalBlocks.size} already_drawn=${renderedBlockIds.size}\n"
                    }
                    if (renderedBlockIds.isEmpty() && finalBlocks.isEmpty()) {
                        if (diagnose) {
                            pageReport += "== FINAL RENDER == success=false reason=no-translated-blocks\n"
                            if (publishStatus) copyDiagnostics(pageReport)
                        }
                        scan?.onRecognised?.invoke(false)
                        return@withLock null
                    }
                    if (finalBlocks.isNotEmpty()) {
                        renderSuccessful = renderBlocksInto(
                            bitmap = surface ?: bitmap,
                            blocks = finalBlocks,
                            style = style,
                            targetLanguage = target,
                            imageHash = imageHash,
                            priority = priority,
                            analysedPage = analysedPage,
                            publishStatus = publishStatus,
                            metrics = metrics, // KMK
                        ) && renderSuccessful
                    }
                    ensureVisiblePage(publishStatus, priority)
                    metrics.mark("final_rendered") // KMK
                    if (diagnose) {
                        pageReport += "\n== FINAL RENDER == success=$renderSuccessful " +
                            "drawn_now=${finalBlocks.size} drawn_earlier=${renderedBlockIds.size}\n"
                    }
                    val out = encode(surface ?: bitmap)
                    metrics.mark("encoded") // KMK
                    if (complete && renderSuccessful) {
                        putTranslatedPageImage(pageKey, out)
                        readyPages[readyKey] = pageKey
                    }
                    report(job, Status.Done(cached = false)) // KMK
                    // KMK -->
                    metrics.finalBlocks(
                        translatedBlocks.mapIndexed { index, block ->
                            "#$index [${block.box.left},${block.box.top},${block.box.right},${block.box.bottom}] " +
                                "\"${block.original.take(40).replace('\n', ' ')}\" => \"${block.translated.take(40).replace('\n', ' ')}\""
                        },
                    )
                    val timing = metrics.report(
                        translated = translatedBlocks.count { it.translated.isNotBlank() },
                        total = translatedBlocks.size,
                        usedMemoryMb = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) shr 20 },
                        nativeMemoryMb = Debug.getNativeHeapAllocatedSize() shr 20,
                    )
                    logcat(LogPriority.INFO) { timing }
                    if (diagnose) {
                        val finalReport = "$pageReport\n$timing"
                        if (publishStatus) {
                            copyDiagnostics(finalReport)
                        } else {
                            aheadReports[imageHash] = finalReport
                            while (aheadReports.size > MAX_AHEAD_REPORTS) {
                                aheadReports.keys.firstOrNull()?.let(aheadReports::remove)
                            }
                        }
                    }
                    // KMK <--
                    out
                } finally {
                    // KMK: the page analysis reads the bitmap, so it must finish before the bitmap is freed.
                    pageAnalysis?.let { job -> withContext(NonCancellable) { runCatching { job.await() } } }
                    early.surface?.recycle() // KMK
                    decoded?.recycle()
                    if (gateHeld) gate.release()
                }
            }
        } finally {
            if (!publishStatus) prefetchPermit.release()
        }
    }

    /** Draws only newly completed bubbles into the existing mutable page bitmap. */
    private suspend fun renderBlocksInto(
        bitmap: Bitmap,
        blocks: List<TranslatedBlock>,
        style: RenderStyle,
        targetLanguage: String,
        imageHash: String,
        priority: () -> Int,
        analysedPage: CaptionRegion.Page?,
        publishStatus: Boolean,
        metrics: PageMetrics? = null, // KMK
    ): Boolean {
        if (blocks.isEmpty()) return true
        ensureVisiblePage(publishStatus, priority)
        renderGate.acquire(priority)
        try {
            ensureVisiblePage(publishStatus, priority)
            var modelFailed = false
            val modelPatches = "$imageHash-${InpaintModel.ASCENT_UV.id}-$CLEAN_PATCH_VERSION"

            PageRenderer.render(
                bitmap,
                blocks,
                style,
                targetLanguage = targetLanguage,
                analysedPage = analysedPage,
                modelErase = { page, area, texts, outlines ->
                    cleanBackground.erase(modelPatches, page, area) { missing ->
                        runBlocking { renderGate.yieldTo(priority) }
                        ensureVisiblePage(publishStatus, priority)
                        AscentEraser.erase(page, missing, texts, outlines) { metrics?.eraser(it) } // KMK
                    }
                },
                onModelFailed = { modelFailed = true },
                onLayout = { order, note -> metrics?.layout(order, note) }, // KMK
            )
            return !modelFailed
        } finally {
            renderGate.release()
        }
    }

    /** Visible work is cancelled at OCR, provider-batch and render boundaries as soon as a newer page wins. */
    private fun ensureVisiblePage(publishStatus: Boolean, priority: () -> Int) {
        // Keep only the selected page and one page ahead. Previous pages and farther
        // lookahead holders must yield to the visible page and are resumed from block cache if revisited.
        if (publishStatus && priority() > PageOrder.VISIBLE_WINDOW) {
            throw CancellationException("Page translation was superseded by a newer reader page")
        }
    }

    // KMK -->
    /** Joins OCR lines into texts, in reading order. */
    private fun groupLines(bitmap: Bitmap, readLines: List<TextBlock>): List<TextBlock> {
        // Unsure letters-and-digits noise ("HESAEADG3") never becomes a block of its own or joins the dialogue,
        // and a site's watermark ("QIMANHWL.COM") is neither translated nor painted over.
        val lines = readLines.filterNot {
            OcrResultResolver.isUnsureDigitNoise(it) || OcrResultResolver.isWebAddress(it.text) || isSpeck(it)
        }.let { kept ->
            // The stamped logo of a scan site ("ELFTOON", ".com") would cost a translation request per spelling.
            // Only in the page margin: a logo is never in the middle of the art.
            val logo = LogoNoise.noise(
                kept.map { it.text to it.confidence },
                logoMemory,
                domainTails = true,
            ) { index ->
                val box = kept[index].box
                LogoNoise.inMargin(box.left, box.top, box.right, box.bottom, bitmap.width, bitmap.height)
            }
            if (logo.isEmpty()) kept else kept.filterIndexed { index, _ -> index !in logo }
        }
        // Reading order follows the OCR content, never the selected translation language.
        val pageBubbleSession = BubbleRegionDetector.session(bitmap, maxOcrRegionPixels)
        val detectionCache = HashMap<String, BubbleRegionDetector.Detection>()
        fun speechDetection(block: TextBlock): BubbleRegionDetector.Detection {
            val key = "${block.box.left}:${block.box.top}:${block.box.right}:${block.box.bottom}"
            return detectionCache.getOrPut(key) { pageBubbleSession.detectDetailed(block.box) }
        }
        fun speechRegion(block: TextBlock): Rect {
            val inner = speechDetection(block).inscribed
            return Rect(inner.left, inner.top, inner.right, inner.bottom)
        }
        // Ascent groups lines by ownership: lines that resolve to one balloon belong together, lines in
        // different balloons never do. Null (no balloon found) falls back to the region-overlap rule below.
        fun sameBalloon(first: TextBlock, second: TextBlock): Boolean? {
            val a = speechDetection(first)
            val b = speechDetection(second)
            if (a.rejection != null || b.rejection != null || a.balloonId == 0 || b.balloonId == 0) return null
            return a.balloonId == b.balloonId
        }
        val mergedLines = PaddleOcrMath.mergeLines(
            lines,
            joinStacked = true,
            sameSpeechRegion = g@{ first, second ->
                sameBalloon(first, second)?.let { return@g it }
                val a = speechRegion(first)
                val b = speechRegion(second)
                val overlapWidth = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0)
                val overlapHeight = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
                val intersection = overlapWidth.toLong() * overlapHeight.toLong()
                val smaller = min(
                    a.width().coerceAtLeast(1).toLong() * a.height().coerceAtLeast(1),
                    b.width().coerceAtLeast(1).toLong() * b.height().coerceAtLeast(1),
                )
                if (intersection.toDouble() / smaller >= 0.65) true else null
            },
        )
        // Keep vertical Japanese/Chinese text together so Arabic is laid out
        // as a natural sentence instead of one narrow translated box per column.
        val groupedLines = if (mergedLines.any { isCjk(it.text) }) {
            PaddleOcrMath.mergeVerticalColumns(mergedLines) columns@{ first, second ->
                // Merge columns only when image analysis finds a shared balloon/caption
                // interior. If no reliable boundary is found, keep the blocks separate.
                sameBalloon(first, second)?.let { return@columns it }
                val firstRegion = speechRegion(first)
                val secondRegion = speechRegion(second)
                val overlapWidth = (
                    min(firstRegion.right, secondRegion.right) -
                        max(firstRegion.left, secondRegion.left)
                    ).coerceAtLeast(0)
                val overlapHeight = (
                    min(firstRegion.bottom, secondRegion.bottom) -
                        max(firstRegion.top, secondRegion.top)
                    ).coerceAtLeast(0)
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
        return PaddleOcrMath.orderBlocks(groupedLines)
    }

    /** Applies the shared quality heuristics to grouped texts. */
    private fun selectBlocks(bitmap: Bitmap, grouped: List<TextBlock>): List<TextBlock> =
        OcrTextSanitizer.filter(joinCaptionColumns(bitmap, joinTightColumns(filterOcr(bitmap, grouped))))

    /** One source-text preparation path shared by diagnostics, early reads and final provider requests. */
    private fun prepareTranslationText(text: String, sourceLanguage: String): String =
        LatinOcrFixer.fix(PaddleOcrMath.normalizeForTranslation(text), sourceLanguage)

    /**
     * Translates and draws full batches from the part of the page already read, while OCR reads the rest.
     * The drawing goes on a copy, so OCR keeps reading the untouched page. Any failure only ends the early
     * pass: the normal pass after reading then does the work.
     */
    private suspend fun translateWhileReading(
        early: EarlyDraw,
        readings: ReceiveChannel<Reading>,
        bitmap: Bitmap,
        source: String,
        target: String,
        style: RenderStyle,
        imageHash: String,
        manual: List<StoredBlock>,
        priority: () -> Int,
        pageAnalysis: Deferred<CaptionRegion.Page>?,
        metrics: PageMetrics,
        onPartialImage: suspend (ByteArray) -> Unit,
    ) {
        try {
            for (incoming in readings) {
                var reading = incoming
                val firstDispatch = early.texts.isEmpty()
                if (!reading.cleanCut && !reading.finalPage) {
                    delay(if (firstDispatch) EARLY_FIRST_SETTLE_MS else EARLY_NEXT_SETTLE_MS)
                    while (true) {
                        val newer = readings.tryReceive().getOrNull() ?: break
                        reading = newer
                    }
                }

                val lineSizes = reading.lines.map { min(it.box.width(), it.box.height()) }
                val safeCut = if (reading.finalPage) {
                    bitmap.height
                } else {
                    ProgressiveReading.settledAbove(reading.readDownTo, lineSizes, reading.cleanCut)
                }
                val settled = selectBlocks(bitmap, groupLines(bitmap, reading.lines)).filter { block ->
                    block.box.bottom <= safeCut &&
                        manual.none { Rect.intersects(Rect(it.left, it.top, it.right, it.bottom), block.box) }
                }

                while (true) {
                    val waiting = settled.filter { block ->
                        RetranslateScope.match(listOf(block.box.toScopeBox()), early.boxes()).single() < 0
                    }
                    val assignments = TranslationLanguageGate.assign(
                        blocks = waiting,
                        primaryLanguage = source,
                        stage = preferences.translationLanguageStage().get(),
                        secondaryLanguage = preferences.translationSecondaryLanguage().get(),
                        tertiaryLanguage = preferences.translationTertiaryLanguage().get(),
                    )
                    val allowed = assignments.keys.sorted()
                    if (allowed.isEmpty()) break

                    metrics.mark("first_ready") // KMK
                    val blockSource = assignments.getValue(allowed.first())
                    val run = allowed.takeWhile { assignments.getValue(it) == blockSource }
                        .map { waiting[it] }
                    val texts = run.map {
                        prepareTranslationText(it.text, blockSource)
                    }
                    val count = ProgressiveReading.readyCount(
                        texts,
                        early.batches,
                        flushPartial = true,
                    )
                    if (count == 0) break

                    val blocks = run.take(count).mapIndexed { index, block ->
                        block.copy(
                            id = "early:" + (early.texts.size + index),
                            readingOrder = early.texts.size + index,
                        )
                    }
                    var newlyRendered = 0
                    val outcome = translateAll(
                        bitmap = bitmap,
                        blocks = blocks,
                        texts = texts.take(count),
                        source = blockSource,
                        target = target,
                        priority = priority,
                        checkCurrentPage = { ensureVisiblePage(true, priority) },
                        startBatch = early.batches,
                        metrics = metrics,
                    ) { completed ->
                        val translatedBlocks = ArrayList<TextBlock>()
                        val translatedTexts = ArrayList<String>()
                        completed.toSortedMap().forEach { (localIndex, translated) ->
                            val block = blocks.getOrNull(localIndex) ?: return@forEach
                            if (translated.isBlank()) return@forEach
                            translatedBlocks += block
                            translatedTexts += translated
                        }
                        if (translatedBlocks.isNotEmpty()) {
                            val surface = early.surface
                                ?: bitmap.copy(Bitmap.Config.ARGB_8888, true)?.also { early.surface = it }
                                ?: return@translateAll
                            val analysed = pageAnalysis?.let { runCatching { it.await() }.getOrNull() }
                            ensureVisiblePage(true, priority)
                            val drawable = PageTranslationMapping.associate(translatedBlocks, translatedTexts)
                            val restored = renderBlocksInto(
                                bitmap = surface,
                                blocks = drawable,
                                style = style,
                                targetLanguage = target,
                                imageHash = imageHash,
                                priority = priority,
                                analysedPage = analysed,
                                publishStatus = true,
                            )
                            if (!restored) early.renderFailed = true
                            translatedBlocks.forEachIndexed { index, block ->
                                early.texts += EarlyText(
                                    block.box.toScopeBox(),
                                    block.text,
                                    translatedTexts[index],
                                )
                            }
                            newlyRendered += translatedBlocks.size
                            ensureVisiblePage(true, priority)
                            metrics.drawn()
                            onPartialImage(encode(surface))
                        }
                    }
                    early.batches += outcome.batches
                    early.usedVision = early.usedVision || outcome.usedVision
                    if (outcome.profileName.isNotBlank()) early.profileName = outcome.profileName
                    if (newlyRendered == 0) break
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logcat(LogPriority.WARN, error) { "Early translation stopped; the page is finished after reading" }
        } catch (error: OutOfMemoryError) {
            logcat(LogPriority.WARN, error) { "Early translation stopped; the page is finished after reading" }
        }
    }

    // KMK <--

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
            confidence = PaddleOcrMath.aggregateConfidence(members),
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

    /** Why a visible page was left untranslated, so a diagnostics run is never silent. */
    private suspend fun reportOutcome(outcome: String, error: Throwable? = null) {
        if (!preferences.ocrDiagnostics().get()) return
        copyDiagnostics(
            buildString {
                append("== PAGE OUTCOME ==\n").append(outcome)
                append("\nsource=").append(preferences.sourceLanguage().get())
                append(" ocr_language=").append(preferences.ocrRecognitionLanguage().get())
                append(" ocr_engine=").append(preferences.ocrEngine().get())
                append(" level=").append(ocrLevel())
                error?.let { append('\n').append(it.stackTraceToString().take(2_000)) }
            },
        )
    }

    private suspend fun copyDiagnostics(report: String) {
        withUIContext {
            val clipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            // Keep both the detection beginning and final translation/overlay tail. The old
            // take(60_000) clipped only the beginning and hid the very stages needed to trace loss.
            val maxChars = 60_000
            val clipped = if (report.length <= maxChars) {
                report
            } else {
                val headChars = 30_000
                val tailChars = maxChars - headChars - 96
                report.take(headChars) +
                    "\n... OCR DIAGNOSTICS TRUNCATED: ${report.length - headChars - tailChars} characters omitted ...\n" +
                    report.takeLast(tailChars)
            }
            clipboard.setPrimaryClip(ClipData.newPlainText("OCR", clipped))
            Toast.makeText(application, "تم نسخ تقرير OCR", Toast.LENGTH_SHORT).show()
        }
    }
    // KMK <--

    // KMK -->
    /** A snapshot of the lines read so far; nothing below [readDownTo] is in it. */
    private class Reading(val lines: List<TextBlock>, val readDownTo: Int, val cleanCut: Boolean, val finalPage: Boolean)

    private class EarlyText(val box: RetranslateScope.Box, val original: String, val translated: String)

    /** Progress of the early pass of one page. */
    private class EarlyDraw {
        val texts = ArrayList<EarlyText>()
        var surface: Bitmap? = null
        var batches = 0
        var usedVision = false
        var profileName = ""
        var renderFailed = false

        @Volatile var readingDone = false

        fun boxes(): List<RetranslateScope.Box> = texts.map { it.box }
    }
    // KMK <--

    private class Outcome(
        val texts: List<String>,
        val usedVision: Boolean,
        val profileName: String,
        val batches: Int = 0,
    )

    private fun Rect.toScopeBox() = RetranslateScope.Box(left, top, right, bottom) // KMK

    /** Sends the texts in batches; with vision, each batch carries the part of the page it belongs to. */
    private suspend fun translateAll(
        bitmap: Bitmap,
        blocks: List<TextBlock>,
        texts: List<String>,
        source: String,
        target: String,
        priority: () -> Int = { 0 },
        checkCurrentPage: () -> Unit = {},
        startBatch: Int = 0,
        metrics: PageMetrics? = null,
        onBatchTranslated: suspend (Map<Int, String>) -> Unit = {},
    ): Outcome {
        if (texts.isEmpty()) return Outcome(emptyList(), false, "")
        val wantsVision = preferences.engine().get() == TranslationEngine.AI.id && preferences.visionEnabled().get()

        data class Planned(val batch: TranslationBatch, val band: IntRange?)
        val planned = ArrayList<Planned>()
        if (wantsVision) {
            val bandHeight = max(bitmap.width * 2, MIN_BAND_PX)
            val bands = if (bitmap.height <= bandHeight * 13 / 10) {
                listOf(texts.indices.toList() to (0 until bitmap.height))
            } else {
                blocks.indices.groupBy { blocks[it].box.centerY() / bandHeight }.toSortedMap().map { (bandIndex, indexes) ->
                    indexes to (bandIndex * bandHeight until min(bitmap.height, (bandIndex + 1) * bandHeight))
                }
            }
            bands.forEach { (pageIndexes, range) ->
                TranslationBatchPlanner.plan(pageIndexes.map { texts[it] }, startBatch + planned.size)
                    .forEach { local ->
                        planned += Planned(
                            local.copy(parts = local.parts.map { part -> part.copy(blockIndex = pageIndexes[part.blockIndex]) }),
                            range,
                        )
                    }
            }
        } else {
            TranslationBatchPlanner.plan(texts, startBatch)
                .forEach { planned += Planned(it, null) }
        }

        val partCounts = IntArray(texts.size)
        planned.flatMap { it.batch.parts }.forEach { part ->
            partCounts[part.blockIndex] = max(partCounts[part.blockIndex], part.partCount)
        }
        val assembled = Array(texts.size) { index -> arrayOfNulls<String>(partCounts[index]) }
        val emitted = BooleanArray(texts.size)
        var usedVision = false
        var profileName = ""
        val delayBetweenBatches = when (preferences.translationSpeed().get().coerceIn(0, 2)) {
            0 -> 0L
            1 -> MEDIUM_BATCH_DELAY_MS
            else -> SLOW_BATCH_DELAY_MS
        }

        planned.forEachIndexed { batchIndex, plannedBatch ->
            checkCurrentPage()
            if (delayBetweenBatches > 0L && batchIndex > 0) delay(delayBetweenBatches)
            val parts = plannedBatch.batch.parts
            val requestTexts = parts.map { it.text }
            var locked = false
            var acceptedTexts = List(parts.size) { "" }
            try {
                translationGate.acquire(priority)
                locked = true
                checkCurrentPage()
                val image = plannedBatch.band?.let { jpegOf(bitmap, it.first, it.last + 1) }
                metrics?.request()
                // KMK -->
                // Context never delays a page: it is whatever the chapter already holds, none at its start.
                val pageRef = kotlin.coroutines.coroutineContext[PageRef]
                val context = pageRef?.let { PageContext.shared.select(it, requestTexts) }.orEmpty()
                // KMK <--
                val askedAt = SystemClock.elapsedRealtime() // KMK
                val first = translator.translate(TranslateRequest(requestTexts, source, target, image, context = context)) // KMK
                val askedMs = SystemClock.elapsedRealtime() - askedAt // KMK
                usedVision = usedVision || first.usedVision
                if (first.profileName.isNotBlank()) profileName = first.profileName
                acceptedTexts = List(parts.size) { index -> first.texts.getOrNull(index).orEmpty() }
                // KMK -->
                metrics?.exchange(
                    batchIndex,
                    requestTexts,
                    first.texts,
                    image != null,
                    context.map { "${it.source} => ${it.translation}" },
                    engine = first.profileName,
                    elapsedMs = askedMs,
                )
                // KMK <--

                val failed = parts.indices.filter { index ->
                    !TranslationQualityGate.inspect(parts[index].text, acceptedTexts[index], target, source).accepted
                }
                if (failed.isNotEmpty()) {
                    try {
                        metrics?.request()
                        val retryAt = SystemClock.elapsedRealtime() // KMK
                        val retry = translator.retryLowQuality(
                            TranslateRequest(
                                texts = failed.map { requestTexts[it] },
                                source = source,
                                target = target,
                                pageJpeg = null,
                                qualityRetry = true,
                            ),
                        )
                        metrics?.qualityRetry(retry.profileName, SystemClock.elapsedRealtime() - retryAt, failed.size) // KMK
                        if (retry.profileName.isNotBlank()) profileName = retry.profileName
                        failed.forEachIndexed { retryIndex, localIndex ->
                            val original = acceptedTexts[localIndex]
                            val alternative = retry.texts.getOrNull(retryIndex).orEmpty()
                            acceptedTexts = acceptedTexts.toMutableList().also { values ->
                                val chosen = TranslationQualityGate.choose(
                                    requestTexts[localIndex],
                                    original,
                                    alternative,
                                    target,
                                    source,
                                )
                                values[localIndex] = if (
                                    TranslationQualityGate.usable(requestTexts[localIndex], chosen, target, source) // KMK
                                ) {
                                    chosen
                                } else {
                                    // KMK -->
                                    metrics?.rejected(
                                        requestTexts[localIndex],
                                        chosen,
                                        TranslationQualityGate.inspect(requestTexts[localIndex], chosen, target, source).reason,
                                    )
                                    // KMK <--
                                    ""
                                }
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        logcat(LogPriority.WARN, error) { "Arabic-script quality retry failed for one translation batch" }
                        acceptedTexts = acceptedTexts.toMutableList().also { values ->
                            failed.forEach { index ->
                                if (!TranslationQualityGate.usable(requestTexts[index], values[index], target, source)) { // KMK
                                    values[index] = ""
                                }
                            }
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logcat(LogPriority.WARN, error) { "Translation batch failed; trying one bounded alternate-provider retry" }
                acceptedTexts = try {
                    metrics?.request()
                    val retry = translator.retryLowQuality(
                        TranslateRequest(
                            texts = requestTexts,
                            source = source,
                            target = target,
                            pageJpeg = null,
                            qualityRetry = true,
                        ),
                    )
                    List(parts.size) { index ->
                        retry.texts.getOrNull(index).orEmpty().takeIf { text ->
                            TranslationQualityGate.inspect(requestTexts[index], text, target, source).accepted
                        }.orEmpty()
                    }
                } catch (retryError: CancellationException) {
                    throw retryError
                } catch (retryError: Exception) {
                    logcat(LogPriority.WARN, retryError) { "Alternate provider retry failed for this batch; continuing with later bubbles" }
                    List(parts.size) { "" }
                }
            } finally {
                if (locked) translationGate.release()
            }

            parts.forEachIndexed { localIndex, part ->
                val translated = acceptedTexts.getOrNull(localIndex).orEmpty()
                if (translated.isNotBlank()) {
                    assembled[part.blockIndex][part.partIndex] = translated
                }
            }
            // KMK -->
            // What was translated stays as context for the next pages of this chapter.
            kotlin.coroutines.coroutineContext[PageRef]?.let { ref ->
                PageContext.shared.record(ref, parts.indices.map { requestTexts[it] to acceptedTexts.getOrNull(it).orEmpty() })
            }
            // KMK <--

            val newlyCompleted = LinkedHashMap<Int, String>()
            parts.map { it.blockIndex }.distinct().forEach { blockIndex ->
                if (emitted[blockIndex]) return@forEach
                val values = assembled[blockIndex]
                if (values.isNotEmpty() && values.all { !it.isNullOrBlank() }) {
                    val joined = TranslationBatchPlanner.join(values.map { it.orEmpty() }, target)
                    if (TranslationQualityGate.inspect(texts[blockIndex], joined, target, source).accepted) {
                        emitted[blockIndex] = true
                        newlyCompleted[blockIndex] = joined
                    }
                }
            }
            if (newlyCompleted.isNotEmpty()) {
                metrics?.translated()
                checkCurrentPage()
                onBatchTranslated(newlyCompleted)
            }
        }

        val result = texts.indices.map { index ->
            val values = assembled[index]
            if (values.isNotEmpty() && values.all { !it.isNullOrBlank() }) {
                val joined = TranslationBatchPlanner.join(values.map { it.orEmpty() }, target)
                if (TranslationQualityGate.inspect(texts[index], joined, target, source).accepted) joined else ""
            } else {
                ""
            }
        }
        return Outcome(result, usedVision, profileName, planned.size)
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

    /**
     * Ascent a5p.m264z(): sample to a 20,000,000-pixel budget and retry
     * allocation failures with progressively larger power-of-two sampling.
     */
    private fun decode(bytes: ByteArray): Bitmap =
        AscentPageBitmapDecoder.decode(bytes)

    // KMK -->
    private fun isSpeck(block: TextBlock) =
        OcrTextSanitizer.isSpeck(block.text, block.box.width(), block.box.height(), block.confidence)
    // KMK <--

    private fun filterOcr(bitmap: Bitmap, items: List<TextBlock>): List<TextBlock> =
        OcrPostProcessor.filterOcr(
            bitmap = bitmap,
            items = GlyphShapeReader.fix(bitmap, items), // KMK: 0/O, 5/S and 1/I/T settled by the glyph shapes
            confidenceThresholdPercent = if (preferences.ocrQualityFiltersEnabled().get()) preferences.ocrConfidenceThreshold().get() else 0,
            backgroundSensitivity = if (preferences.ocrQualityFiltersEnabled().get()) preferences.ocrBackgroundSensitivity().get() else 0,
            qualityFiltersEnabled = preferences.ocrQualityFiltersEnabled().get(),
        )

    // MangaTextDetector is deliberately not part of the automatic OCR pipeline.
    // Keep its model/class available for isolated Diagnostics experiments only.

    private fun ocrLevel(): Int =
        preferences.translationSpeed().get().coerceIn(0, 2)

    /**
     * Ascent's page OCR is a single page-controller pass. The controller owns
     * script selection and the slice/read state. Shinpo's old contrast,
     * confidence-score and scale-retry ladder is intentionally not run here.
     */
    @Suppress("UNUSED_PARAMETER")
    private suspend fun recogniseWithRetry(
        bitmap: Bitmap,
        source: String,
        level: Int,
        engine: OcrEngine = ocr,
        exhaustive: Boolean = false,
        sureThreshold: Float = if (level >= OCR_LEVEL_ACCURATE) 0.97f else 0.85f,
        onSliceCompleted: (List<TextBlock>, Int, Boolean, Boolean) -> Unit = { _, _, _, _ -> },
        coverageGap: ((List<TextBlock>) -> Int)? = null,
        betweenStrips: suspend () -> Unit,
        sourceBytes: ByteArray? = null,
    ): List<TextBlock> = recogniseTall(
        bitmap = bitmap,
        source = source,
        engine = engine,
        betweenStrips = betweenStrips,
        onSliceCompleted = onSliceCompleted,
        sourceBytes = sourceBytes,
    )

    /**
     * Ascent a5p.m238d()/m242k() geometry for tall-page slices.
     *
     * Original bytes use p4p-equivalent region decoding at source resolution.
     * OCR results are transformed into the page bitmap coordinates consumed by
     * Shinpo's renderer. If original-byte decoding is unavailable, use the
     * already decoded bitmap and map only its local Y offset.
     */
    private suspend fun recogniseTall(
        bitmap: Bitmap,
        source: String,
        engine: OcrEngine = ocr,
        betweenStrips: suspend () -> Unit = {},
        onSliceCompleted: (List<TextBlock>, Int, Boolean, Boolean) -> Unit = { _, _, _, _ -> },
        sourceBytes: ByteArray? = null,
    ): List<TextBlock> {
        val candidateSource = sourceBytes?.let { runCatching { AscentRegionBitmapSource(it) }.getOrNull() }
        // Ascent a5p.m263r() rejects the original-resolution region path above
        // 20 MP; m264z()'s sampled bitmap is then the page-processing input.
        val regionSource = candidateSource?.takeIf {
            it.width > 0 && it.height > 0 &&
                it.width.toLong() * it.height.toLong() <= 20_000_000L
        } ?: run {
            candidateSource?.close()
            null
        }
        val sourceWidth = regionSource?.width ?: bitmap.width
        val sourceHeight = regionSource?.height ?: bitmap.height
        val slices = AscentTallPagePlanner.plan(sourceWidth, sourceHeight)
        if (slices.isEmpty()) {
            regionSource?.close()
            return emptyList()
        }

        if (slices.size == 1) {
            regionSource?.close()
            val lines = engine.recognise(bitmap, source)
            onSliceCompleted(lines, bitmap.height, false, false)
            return lines
        }

        val scaleX = bitmap.width.toFloat() / sourceWidth
        val scaleY = bitmap.height.toFloat() / sourceHeight
        val all = ArrayList<TextBlock>()

        try {
            slices.forEachIndexed { index, slice ->
                currentCoroutineContext().ensureActive()

                val originalRegion = regionSource?.decode(
                    top = slice.top,
                    bottom = slice.bottom,
                    requestedWidth = sourceWidth,
                )
                val fromOriginal = originalRegion != null
                val targetTop = (slice.top * scaleY).toInt().coerceIn(0, bitmap.height - 1)
                val targetBottom = (slice.bottom * scaleY).toInt().coerceIn(targetTop + 1, bitmap.height)
                val crop = originalRegion ?: Bitmap.createBitmap(
                    bitmap,
                    0,
                    targetTop,
                    bitmap.width,
                    targetBottom - targetTop,
                )

                try {
                    val recognised = engine.recognise(crop, source)
                    recognised.forEach { block ->
                        if (fromOriginal) {
                            val box = block.box
                            val mappedCorners = if (block.corners.size == 8) {
                                block.corners.mapIndexed { coordinate, value ->
                                    if (coordinate % 2 == 0) value * scaleX
                                    else (slice.top + value) * scaleY
                                }
                            } else {
                                emptyList()
                            }
                            all += block.copy(
                                box = Rect(
                                    (box.left * scaleX).toInt(),
                                    ((slice.top + box.top) * scaleY).toInt(),
                                    (box.right * scaleX).toInt(),
                                    ((slice.top + box.bottom) * scaleY).toInt(),
                                ),
                                angle = if (mappedCorners.size == 8) {
                                    TextGeometry.scaleAngle(block.angle, scaleX, scaleY)
                                } else {
                                    block.angle
                                },
                                corners = mappedCorners,
                            )
                        } else {
                            all += block.offsetBy(0, targetTop)
                        }
                    }
                } finally {
                    if (crop !== bitmap && !crop.isRecycled) crop.recycle()
                }

                val finalSlice = index == slices.lastIndex
                onSliceCompleted(
                    PaddleOcrMath.orderBlocks(all),
                    targetBottom,
                    false,
                    false,
                )
                if (!finalSlice) betweenStrips()
            }
        } finally {
            regionSource?.close()
        }

        return PaddleOcrMath.orderBlocks(all)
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
    private const val FAST_SHORT_CLOSER_LOOK_MS = 900L
    private val CLOSER_LOOK_MS = longArrayOf(0L, 1_500L, 2_500L) // KMK: balanced and careful, per page
    private const val MAX_EARLY_PIXELS = 16_000_000L // KMK: a second page bitmap of at most 64 MiB
    private const val OCR_LEVEL_ACCURATE = 2 // KMK
    private const val IDLE_RELEASE_STEP_MS = 10_000L // KMK
    private const val IDLE_RELEASE_TRIES = 12 // KMK
    private const val MAX_PIXELS = 40_000_000L
    private const val BLOCKS_CACHE_BYTES = 32L * 1024 * 1024
    private const val CACHE_MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000 // KMK
    private const val MAX_RETRY_PIXELS = 12_000_000L
    private const val MIN_BATCH = 1
    private const val MAX_BATCH = 8
    private const val MEDIUM_BATCH_DELAY_MS = 180L
    private const val SLOW_BATCH_DELAY_MS = 500L
    private const val MIN_BAND_PX = 1200
    private const val VISION_MAX_SIDE = 1568
    private const val STRIP_HEIGHT = 1500
    private const val STRIP_OVERLAP = 100
    private const val RECOVERY_DOUBT = 0.8f // KMK
    private const val DETECTOR_CROP_MARGIN = 0.28f
    private const val OCR_DESKEW_MIN_DEGREES = 1.5f
    private const val EXHAUSTIVE_SCALE = 1.6f // KMK
    private const val MAX_AHEAD_REPORTS = 12 // KMK
    private const val NO_SOURCE_LANGUAGE_TEXT = "لا يوجد نص باللغة المصدر المختارة في هذه الصفحة" // KMK
    // KMK -->
    private const val MAX_READ_REGIONS = 90
    private const val REGION_SETTLE_GUARD = 300
    private const val HANDOVER_MIN_MS = 20L // KMK: a wait this short is not a real handover
    private const val EARLY_FIRST_SETTLE_MS = 200L
    private const val EARLY_NEXT_SETTLE_MS = 150L
    private const val REGION_TARGET_SIDE = 5000f
    private const val REGION_MAX_ENLARGE = 3f
    // KMK <--
    private const val CLEAN_PATCH_VERSION = "hayai-v5-feather" // KMK: Shinpo UV rewritten, older patches are stale
}
