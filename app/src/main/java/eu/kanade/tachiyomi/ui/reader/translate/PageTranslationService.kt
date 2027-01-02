package eu.kanade.tachiyomi.ui.reader.translate

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.Debug
import android.os.SystemClock
import android.util.LruCache
import android.widget.Toast
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiException
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore
import eu.kanade.tachiyomi.ui.reader.translate.font.FontStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
    private class StoredWordBox(
        val text: String,
        val separator: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val angle: Float = 0f,
        val corners: List<Float> = emptyList(),
    )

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
        /** Defaults empty so caches created by older Shinpo versions remain readable. */
        val wordBoxes: List<StoredWordBox> = emptyList(),
    )

    private fun OcrWordBox.toStoredWordBox() = StoredWordBox(
        text, separator, box.left, box.top, box.right, box.bottom, angle, corners,
    )

    private fun StoredWordBox.toOcrWordBox() = OcrWordBox(
        text, separator, Rect(left, top, right, bottom), angle, corners,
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
                    imageMemory.evictAll()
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
            TranslatedBlock(
                Rect(it.left, it.top, it.right, it.bottom),
                it.original,
                it.translated,
                it.id,
                it.readingOrder,
                it.verticalSource,
                it.angle,
                it.corners,
                it.wordBoxes.map { word -> word.toOcrWordBox() },
            ) // KMK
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
        val ocrLanguage = preferences.ocrRecognitionLanguage().get().let {
            if (it == TranslationLanguages.AUTO) source else it
        }
        val target = preferences.targetLanguage().get()
        val bitmap = decode(bytes)
        try {
            val x = (left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
            val y = (top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
            val width = ((right - left) * bitmap.width).toInt().coerceIn(1, bitmap.width - x)
            val height = ((bottom - top) * bitmap.height).toInt().coerceIn(1, bitmap.height - y)
            if (width < 16 || height < 16) return RegionResult(false, "التحديد صغير جدا")

            val padX = (width * 0.12f).toInt()
            val padY = (height * 0.12f).toInt()
            val areaX = (x - padX).coerceAtLeast(0)
            val areaY = (y - padY).coerceAtLeast(0)
            val areaW = (x + width + padX).coerceAtMost(bitmap.width) - areaX
            val areaH = (y + height + padY).coerceAtMost(bitmap.height) - areaY
            val base = Bitmap.createBitmap(bitmap, areaX, areaY, areaW, areaH)
            val scale = (900f / maxOf(areaW, areaH)).coerceIn(1f, 2f)
            val input = if (scale > 1.01f) {
                Bitmap.createScaledBitmap(
                    base,
                    max(16, (areaW * scale).roundToInt()),
                    max(16, (areaH * scale).roundToInt()),
                    true,
                )
            } else {
                base
            }
            val read = try {
                gate.acquire { -1 }
                try {
                    ocr.recognise(input, ocrLanguage).filter { it.text.isNotBlank() }
                } finally {
                    gate.release()
                }
            } finally {
                if (input !== base) input.recycle()
                base.recycle()
            }
            val circle = Rect(
                ((x - areaX) * scale).toInt(),
                ((y - areaY) * scale).toInt(),
                ((x - areaX + width) * scale).toInt(),
                ((y - areaY + height) * scale).toInt(),
            ).apply {
                inset(-(width * scale * 0.04f).toInt(), -(height * scale * 0.04f).toInt())
            }
            val inside = read.filter { circle.contains(it.box.centerX(), it.box.centerY()) }.filter { line ->
                shape == null || SelectionShape.holds(
                    shape,
                    line.box,
                    { (areaX + it / scale) / bitmap.width },
                    { (areaY + it / scale) / bitmap.height },
                )
            }
            if (inside.isEmpty()) return RegionResult(false, "لم يقرأ Google Lens نصا داخل التحديد")

            val merged = TextLayout.mergeLines(inside, joinStacked = true, sameSpeechRegion = { _, _ -> true })
            val parts = TextLayout.orderBlocks(
                if (merged.any { isCjk(it.text) }) TextLayout.mergeVerticalColumns(merged) { _, _ -> true } else merged,
            )
            val area = Rect(parts.first().box)
            parts.forEach { area.union(it.box) }
            val box = Rect(
                (area.left / scale).toInt() + areaX,
                (area.top / scale).toInt() + areaY,
                (area.right / scale).toInt() + areaX,
                (area.bottom / scale).toInt() + areaY,
            )
            val cjk = parts.all { isCjk(it.text) }
            val text = parts.joinToString(if (cjk) "" else " ") { it.text.replace("\n", " ") }
            val imageHash = TranslatedPageCache.sha256(bytes)
            val (_, blockAngle, cropOutline) = mergedGeometry(parts)
            val pageOutline = cropOutline.mapIndexed { index, value ->
                value / scale + if (index % 2 == 0) areaX.toFloat() else areaY.toFloat()
            }
            val block = TextBlock(
                box = box,
                text = text,
                verticalSource = parts.any { it.verticalSource },
                angle = blockAngle,
                corners = pageOutline,
            )

            report(manualJob, Status.Working(running.value, Status.Stage.TRANSLATING))
            val textToTranslate = prepareTranslationText(text, source)
            val wantsVision = preferences.engine().get() == TranslationEngine.AI.id &&
                preferences.visionEnabled().get()
            val translated = if (!wantsVision) {
                translateAll(bitmap, listOf(block), listOf(textToTranslate), source, target)
                    .texts.firstOrNull().orEmpty()
            } else {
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

            manualCacheLock.withLock {
                val kept = manualBlocks(imageHash, target).filterNot {
                    Rect.intersects(Rect(it.left, it.top, it.right, it.bottom), box)
                }
                val stored = StoredBlock(
                    box.left,
                    box.top,
                    box.right,
                    box.bottom,
                    text,
                    translated,
                    "${imageHash.take(16)}:manual:${box.left}:${box.top}",
                    10_000 + kept.size,
                    block.verticalSource,
                    block.angle,
                    block.corners,
                    block.wordBoxes.map { it.toStoredWordBox() },
                )
                manualCache.put(
                    manualKey(imageHash, target),
                    json.encodeToString(kept + stored).toByteArray(Charsets.UTF_8),
                )
            }
            onTranslationReady()
            return RegionResult(true, null)
        } finally {
            bitmap.recycle()
        }
    }

    fun clearRestorations() {
        cleanBackground.clear()
        cache.clear()
        imageMemory.evictAll() // KMK
    }

    fun clearCaches() {
        cleanBackground.clear() // KMK
        manualCache.clear() // KMK
        cache.clear()
        blocksCache.clear()
        noTextPages.clear()
        // KMK -->
        readyPages.clear()
        aheadReports.clear()
        imageMemory.evictAll()
        // KMK <--
        logoMemory.clear() // KMK
    }

    private val chromiumLensOcr by lazy {
        ChromiumLensOcrEngine(Injekt.get<NetworkHelper>().client)
    }

    private val ocr: OcrEngine
        get() = chromiumLensOcr

    val cache: TranslatedPageCache by lazy {
        TranslatedPageCache(
            directory = File(application.cacheDir, "translated_pages"),
            maxBytes = { preferences.cacheMaxMb().get().toLong() * 1024L * 1024L },
            maxAgeMs = CACHE_MAX_AGE_MS, // KMK
        )
    }

    // KMK -->
    /** Compressed pages of the last visits, so turning back does not read the disk. The disk stays the truth. */
    private val imageMemory: LruCache<String, ByteArray> by lazy {
        application.registerComponentCallbacks(
            object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                override fun onLowMemory() = imageMemory.evictAll()

                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) imageMemory.evictAll()
                }
            },
        )
        object : LruCache<String, ByteArray>(IMAGE_MEMORY_BYTES) {
            override fun sizeOf(key: String, value: ByteArray): Int = value.size
        }
    }

    private fun getPageImage(key: String): ByteArray? =
        imageMemory.get(key) ?: cache.get(key)?.also { imageMemory.put(key, it) }

    private fun putPageImage(key: String, bytes: ByteArray) {
        cache.put(key, bytes)
        imageMemory.put(key, bytes)
    }
    // KMK <--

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

    /** Page images (by hash) found without readable text are skipped on later visits. */
    private val noTextPages = BoundedLruSet<String>(MAX_PAGE_MARKS) // KMK

    // KMK -->
    /**
     * The translated page for the same image and settings, including Lens lookahead, is reused
     * when the reader reaches it.
     */
    private val readyPages = BoundedLruMap<String, String>(MAX_READY_PAGES)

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
    private val pageLocks = KeyedMutex<String>() // KMK

    /** Result callback for a page read ahead through Chromium Lens. */
    class Scan(val onRecognised: (Boolean) -> Unit)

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

    // KMK -->
    /**
     * Prepares the recogniser the next pages ahead are likely to need, behind every real page. Model files are
     * fetched without holding the OCR permit, so a slow download never keeps the page on screen waiting.
     */
    suspend fun warmOcrForLookahead() {
        if (!preferences.enabled().get()) return
        val source = preferences.sourceLanguage().get()
        val language = preferences.ocrRecognitionLanguage().get().let {
            if (it == TranslationLanguages.AUTO) source else it
        }
        chromiumLensOcr.warm(language)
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
        val accurateRetranslate = forceRetranslate && scan == null
        val cacheOcrId = "${ocr.id}-full-page"
        val source = preferences.sourceLanguage().get()
        // KMK: an automatic dictionary follows the chosen source language, or Spanish accents are never read.
        val ocrLanguage = preferences.ocrRecognitionLanguage().get().let { if (it == TranslationLanguages.AUTO) source else it }
        val target = preferences.targetLanguage().get()
        val style = textStyle.renderStyle(target, fonts)
        // Vision changes the translation result, so it must invalidate both rendered and text-block caches.
        val signature = listOf(
            translator.signature(),
            "vision=${preferences.engine().get() == TranslationEngine.AI.id && preferences.visionEnabled().get()}",
            "ocr-diagnostics=${preferences.ocrDiagnostics().get()}",
            "ocr-recognition-language=$ocrLanguage",
            "translation-language-stage=${preferences.translationLanguageStage().get()}",
            "translation-language-secondary=${preferences.translationSecondaryLanguage().get()}",
            "translation-language-tertiary=${preferences.translationTertiaryLanguage().get()}",
            "ocr-pipeline=chromium-lens-crupload-protobuf-full-page-v3",
            "ocr-reading=chromium-lens-only-v1",
            "translation-quality=arabic-script-gate-v4-indexed-comic-accuracy",
            "translation-scheduling=progressive-400-700-700-context-v4",
        ).joinToString("|")
        val imageHash = TranslatedPageCache.sha256(bytes)
        val manual = manualBlocks(imageHash, target) // KMK
        // KMK: a page read ahead already made its OCR report; hand it over now that the reader is on it.
        if (publishStatus && preferences.ocrDiagnostics().get()) aheadReports.remove(imageHash)?.let { copyDiagnostics(it) }
        val pageKey = TranslatedPageCache.key(imageHash, cacheOcrId, source, target, "$signature|manual=${manual.hashCode()}", PageRenderer.VERSION, style)
        // KMK -->
        // Reuse quick/accurate passes of the same engine, never a page produced by a different OCR choice.
        val readyKey = TranslatedPageCache.key(
            imageHash,
            ocr.id,
            source,
            target,
            "$signature|manual=${manual.hashCode()}",
            PageRenderer.VERSION,
            style,
        )
        if (!forceRetranslate) {
            readyPages[readyKey]?.takeIf { it != pageKey }?.let { getPageImage(it) }?.let {
                scan?.onRecognised?.invoke(true)
                report(job, Status.Done(cached = true)) // KMK
                return it
            }
        }
        // KMK <--
        if (!forceRetranslate) {
            getPageImage(pageKey)?.let {
                // A cached pretranslation still counts as a successful lookahead result.
                scan?.onRecognised?.invoke(true)
                report(job, Status.Done(cached = true)) // KMK
                return it
            }
        }
        // Same text, new font/colour: redraw from the stored translation without asking the provider again.
        // Bump this marker whenever OCR grouping/reading-order logic changes, so stale block layouts are never reused.
        val blockCacheSuffix = "|$source|$target|$signature|series=$seriesId|chromium-lens-protobuf-v2-text-layout-v1-title-memory-v1"
        val blocksKey = TranslatedPageCache.sha256("$imageHash|$cacheOcrId$blockCacheSuffix")
        // A page can reach the reader from Ascent's quick lookahead pass. Its OCR and translated blocks
        // are still valid for the same image/settings, even when the visible-page OCR level differs.
        // Search the compatible quick/accurate cache identities before deciding to OCR the page again.
        val blockCacheKeys = listOf(blocksKey)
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
        // KMK <--
        return try {
            pageLocks.withLock(blocksKey) {
                metrics.mark("lock") // KMK
                // Another request for this page may have finished while this one waited for the gate.
                if (!forceRetranslate) {
                    getPageImage(pageKey)?.let {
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

                if (stored == null) {
                    gate.acquire(priority)
                    gateHeld = true
                }
                metrics.mark("gate") // KMK
                // KMK <--
                try {
                    val bitmap = decode(bytes).also { decoded = it }
                    metrics.mark("decode") // KMK
                    ensureVisiblePage(publishStatus, priority)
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
                            TranslatedBlock(
                Rect(it.left, it.top, it.right, it.bottom),
                it.original,
                it.translated,
                it.id,
                it.readingOrder,
                it.verticalSource,
                it.angle,
                it.corners,
                it.wordBoxes.map { word -> word.toOcrWordBox() },
            ) // KMK
                        }
                        complete = translatedBlocks.all { it.translated.isNotBlank() }
                    } else {
                        // KMK -->
                        // A page saved half-translated shows what it already has at once, on a throwaway copy:
                        // the full reading below still redraws everything, but the reader is not left waiting for it.
                        if (cachedPartial != null && publishStatus && !accurateRetranslate && !forceRetranslate) {
                            val saved = cachedPartial.filter { it.translated.isNotBlank() }.map {
                                TranslatedBlock(
                Rect(it.left, it.top, it.right, it.bottom),
                it.original,
                it.translated,
                it.id,
                it.readingOrder,
                it.verticalSource,
                it.angle,
                it.corners,
                it.wordBoxes.map { word -> word.toOcrWordBox() },
            )
                            }
                            if (saved.isNotEmpty()) {
                                report(job, Status.Working(running.value, Status.Stage.RENDERING))
                                val early = bitmap.copy(Bitmap.Config.ARGB_8888, true)
                                try {
                                    val ready = pageAnalysis?.takeIf { it.isCompleted }?.let { runCatching { it.getCompleted() }.getOrNull() }
                                    renderBlocksInto(early, saved, style, target, imageHash, priority, ready, publishStatus)
                                    ensureVisiblePage(publishStatus, priority)
                                    metrics.mark("saved_drawn")
                                    onPartialImage(encode(early))
                                } finally {
                                    early.recycle()
                                }
                            }
                        }
                        // KMK <--
                        report(job, Status.Working(running.value, Status.Stage.OCR)) // KMK
                        val diagnosticStarted = SystemClock.elapsedRealtime()
                        val recognisedLines = try {
                            ocr.recognise(bitmap, ocrLanguage).filter { it.text.isNotBlank() }
                        } finally {
                            metrics.mark("read_closed")
                            metrics.read()
                        }
                        metrics.mark("grouped")
                        val sentenceBlocks = recognisedLines
                        val selectedBlocks = sentenceBlocks
                        if (diagnose) {
                            pageReport = buildString {
                                append("engine=").append(ocr.id)
                                append(" lang=").append(ocrLanguage)
                                append(" mode=full-page ")
                                append(bitmap.width).append('x').append(bitmap.height)
                                append(' ').append(SystemClock.elapsedRealtime() - diagnosticStarted).append("ms\n")
                                append("== RAW (").append(recognisedLines.size).append(") ==\n")
                                append(describeBlocks(recognisedLines))
                                append("== GROUPED (").append(sentenceBlocks.size).append(") ==\n")
                                append(describeBlocks(sentenceBlocks))
                                append("== SELECTED OCR (").append(selectedBlocks.size).append(") ==\n")
                                append(describeBlocks(selectedBlocks))
                            }
                            if (publishStatus) {
                                copyDiagnostics(pageReport)
                            } else {
                                aheadReports[imageHash] = pageReport
                                while (aheadReports.size > MAX_AHEAD_REPORTS) {
                                    aheadReports.keys.firstOrNull()?.let(aheadReports::remove)
                                }
                            }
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
                                    val normalizedText = TextLayout.normalizeForTranslation(block.text)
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
                            noTextPages.add(blocksKey)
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
                                    TranslationQualityGate.usable(block.text, saved.translated, target, blockSources[index]) // KMK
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
                                // KMK -->
                                val drawable = TranslationQualityGate
                                    .usable(saved.original, saved.translated, target, blockSources[index])
                                if (!drawable) return@forEachIndexed
                                // KMK <--
                                fallbackTexts[index] = saved.translated
                                if (index !in selected) {
                                    translatedTexts[index] = saved.translated
                                    reusedTitleIndexes.add(index)
                                }
                            }
                        }
                        // KMK <--
                        val page = bitmap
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
                                    neighbours = blocks.map { it.box },
                                )
                                renderSuccessful = restored && renderSuccessful
                                renderedBlockIds += reusedBlocks.map { it.id }
                                ensureVisiblePage(publishStatus, priority)
                                // A retranslate keeps the old page on screen until the new one is complete.
                                if (publishStatus && !accurateRetranslate) {
                                    metrics.drawn()
                                    onPartialImage(encode(page))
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
                                                block.wordBoxes.map { word -> word.toStoredWordBox() },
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
                                                neighbours = blocks.map { it.box },
                                            )
                                            if (!restored) renderSuccessful = false
                                            renderedBlockIds += partialBlocks.map { it.id }
                                            ensureVisiblePage(publishStatus, priority)
                                            if (!accurateRetranslate) {
                                                metrics.drawn()
                                                onPartialImage(encode(page))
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
                                TranslationQualityGate.usable(blocks[index].text, translatedTexts[index], target, blockSources[index]) // KMK
                        }
                        if (titleMemory != null) {
                            blocks.forEachIndexed { index, block ->
                                val centerX = block.box.exactCenterX() / bitmap.width.toFloat()
                                val centerY = block.box.exactCenterY() / bitmap.height.toFloat()
                                if (index !in reusedTitleIndexes && translatedTexts[index].isNotBlank() &&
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
                            StoredBlock(
                                it.box.left, it.box.top, it.box.right, it.box.bottom,
                                it.original, it.translated, it.id, it.readingOrder, it.verticalSource, it.angle,
                                it.outline(), it.wordBoxes.map { word -> word.toStoredWordBox() },
                            ) // KMK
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
                            bitmap = bitmap,
                            blocks = finalBlocks,
                            style = style,
                            targetLanguage = target,
                            imageHash = imageHash,
                            priority = priority,
                            analysedPage = analysedPage,
                            publishStatus = publishStatus,
                            metrics = metrics, // KMK
                            neighbours = translatedBlocks.map { it.box },
                        ) && renderSuccessful
                    }
                    ensureVisiblePage(publishStatus, priority)
                    metrics.mark("final_rendered") // KMK
                    if (diagnose) {
                        pageReport += "\n== FINAL RENDER == success=$renderSuccessful " +
                            "drawn_now=${finalBlocks.size} drawn_earlier=${renderedBlockIds.size}\n"
                    }
                    val out = encode(bitmap)
                    metrics.mark("encoded") // KMK
                    if (complete && renderSuccessful) {
                        putPageImage(pageKey, out)
                        readyPages[readyKey] = pageKey // KMK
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
        neighbours: List<Rect> = emptyList(),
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
                neighbours = neighbours,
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

    /** One source-text preparation path shared by diagnostics, early reads and final provider requests. */
    private fun prepareTranslationText(text: String, sourceLanguage: String): String =
        ComicSfxGlossary.normalizeSource(LatinOcrFixer.fix(TextLayout.normalizeForTranslation(text), sourceLanguage))

    private fun describeBlocks(blocks: List<TextBlock>): String = blocks.joinToString("") {
        val confidence = it.confidence?.let { value -> String.format(Locale.US, "%.2f", value) } ?: "-"
        val words = it.wordBoxes.take(80).joinToString(" | ") { word ->
            "${word.text}@[${word.box.left},${word.box.top},${word.box.right},${word.box.bottom}]"
        }
        "[${it.box.left},${it.box.top},${it.box.right},${it.box.bottom}] c=$confidence " +
            "${it.text.replace("\n", " / ")}" +
            if (words.isEmpty()) "\n" else "\n  WORDS: $words\n"
    }

    /** Why a visible page was left untranslated, so a diagnostics run is never silent. */
    private suspend fun reportOutcome(outcome: String, error: Throwable? = null) {
        if (!preferences.ocrDiagnostics().get()) return
        copyDiagnostics(
            buildString {
                append("== PAGE OUTCOME ==\n").append(outcome)
                append("\nsource=").append(preferences.sourceLanguage().get())
                append(" ocr_language=").append(preferences.ocrRecognitionLanguage().get())
                append(" ocr_engine=").append(ocr.id)
                append(" mode=full-page")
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
        // Resolve exact comic SFX locally in 0ms before hitting any cloud translator so common
        // sound effects sound natural in Arabic and never waste network requests.
        val instant = texts.map { ComicSfxGlossary.lookup(it, target) }
        val remoteIndexes = texts.indices.filter { instant[it] == null }
        if (remoteIndexes.isEmpty()) {
            val resolved = instant.map { it.orEmpty() }
            onBatchTranslated(resolved.indices.associateWith { resolved[it] })
            return Outcome(resolved, false, "SFX Glossary")
        }
        if (remoteIndexes.size < texts.size) {
            val instantMap = texts.indices.filter { instant[it] != null }.associateWith { instant[it].orEmpty() }
            if (instantMap.isNotEmpty()) onBatchTranslated(instantMap)
            val remotePosition = remoteIndexes.withIndex().associate { (pos, index) -> index to pos }
            val subOutcome = translateAll(
                bitmap = bitmap,
                blocks = remoteIndexes.map { blocks[it] },
                texts = remoteIndexes.map { texts[it] },
                source = source,
                target = target,
                priority = priority,
                checkCurrentPage = checkCurrentPage,
                startBatch = startBatch,
                metrics = metrics,
            ) { completed ->
                val mapped = LinkedHashMap<Int, String>()
                completed.forEach { (localIndex, value) -> mapped[remoteIndexes[localIndex]] = value }
                onBatchTranslated(mapped)
            }
            val merged = texts.indices.map { index ->
                instant[index] ?: remotePosition[index]?.let { subOutcome.texts.getOrNull(it) }.orEmpty()
            }
            return Outcome(merged, subOutcome.usedVision, subOutcome.profileName, subOutcome.batches)
        }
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
                    TranslationQualityGate.worthRetry(parts[index].text, acceptedTexts[index], target, source) // KMK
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
                // KMK: the AI retry asks the same providers, which already retried or refused: don't wait twice.
                val pointless = (error.cause as? AiException)?.type in POINTLESS_AI_RETRY
                acceptedTexts = if (pointless) {
                    List(parts.size) { "" }
                } else {
                    try {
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
                                TranslationQualityGate.usable(requestTexts[index], text, target, source) // KMK
                            }.orEmpty()
                        }
                    } catch (retryError: CancellationException) {
                        throw retryError
                    } catch (retryError: Exception) {
                        logcat(LogPriority.WARN, retryError) { "Alternate provider retry failed for this batch; continuing with later bubbles" }
                        List(parts.size) { "" }
                    }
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
                    if (TranslationQualityGate.usable(texts[blockIndex], joined, target, source)) { // KMK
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
                if (TranslationQualityGate.usable(texts[index], joined, target, source)) joined else "" // KMK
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

    private const val IDLE_RELEASE_STEP_MS = 10_000L // KMK
    private const val IDLE_RELEASE_TRIES = 12 // KMK
    private const val MAX_PIXELS = 40_000_000L
    // KMK -->
    private const val MAX_PAGE_MARKS = 4096
    private const val MAX_READY_PAGES = 1024
    private const val IMAGE_MEMORY_BYTES = 16 * 1024 * 1024
    // KMK <--
    private const val BLOCKS_CACHE_BYTES = 32L * 1024 * 1024
    private const val CACHE_MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000 // KMK
    private const val MIN_BATCH = 1
    private const val MAX_BATCH = 8
    private const val MEDIUM_BATCH_DELAY_MS = 180L
    private const val SLOW_BATCH_DELAY_MS = 500L
    private const val MIN_BAND_PX = 1200 // Minimum context band for cloud vision requests.
    private const val VISION_MAX_SIDE = 1568
    // KMK -->
    private val POINTLESS_AI_RETRY = setOf(
        AiException.Type.AUTH,
        AiException.Type.CONFIG,
        AiException.Type.RATE_LIMIT,
        AiException.Type.SERVER,
    )
    // KMK <--

    private const val MAX_AHEAD_REPORTS = 12 // KMK
    private const val NO_SOURCE_LANGUAGE_TEXT = "لا يوجد نص باللغة المصدر المختارة في هذه الصفحة" // KMK
    // KMK -->
    // KMK <--
    private const val CLEAN_PATCH_VERSION = "ascent-plan-v7" // KMK: round glyph-aware erase & wider context, older patches are stale
}
