package eu.kanade.tachiyomi.ui.reader.translate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Supplemental manga-region OCR is expensive: it runs a detector over every tall-page tile
 * and then OCRs each candidate crop. Run it only when the primary OCR pass is weak or sparse.
 * A dense, high-confidence baseline already provides reliable geometry for the page.
 */
internal fun shouldRunSupplementalMangaOcr(baseline: List<TextBlock>): Boolean {
    if (baseline.size < 12) return true
    val confidences = baseline.mapNotNull { it.confidence?.takeIf(Float::isFinite) }
    if (confidences.size < baseline.size * 0.70f) return true
    val average = confidences.average()
    val lowConfidenceRatio = confidences.count { it < 0.75f }.toFloat() / confidences.size
    return average < 0.82 || lowConfidenceRatio >= 0.15f
}

/**
 * Shared manga text-region detector. It locates candidate text regions only; the user's selected
 * OCR engine remains responsible for reading every crop. A missing/broken model returns null so
 * the caller can safely run the original full-page OCR path.
 *
 * The ONNX checkpoint is fetched on demand and verified before it is opened.
 */
internal class MangaTextDetector(
    private val application: Application,
    private val client: OkHttpClient,
) {
    private val modelFile get() = File(application.filesDir, "manga_text_detector/comic-text-detector.onnx")
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private val mutex = Mutex()

    @Volatile private var session: OrtSession? = null

    @Volatile private var modelVerified = false

    suspend fun detect(bitmap: Bitmap): List<Rect>? = mutex.withLock {
        try {
            ensureModel()
            val active = session ?: openSession().also { session = it }
            val regions = ArrayList<Rect>()
            // Very tall webtoon pages are tiled at approximately native width. This prevents
            // letterbox-resizing an entire scroll page until its lettering becomes unreadable.
            val tileHeight = max(TILE_MIN_HEIGHT, bitmap.width)
            if (bitmap.height > bitmap.width * TALL_PAGE_RATIO) {
                var top = 0
                while (top < bitmap.height) {
                    val bottom = min(bitmap.height, top + tileHeight)
                    val tile = Bitmap.createBitmap(bitmap, 0, top, bitmap.width, bottom - top)
                    try {
                        detectTile(active, tile).forEach {
                            it.offset(0, top)
                            regions.add(it)
                        }
                    } finally {
                        tile.recycle()
                    }
                    if (bottom == bitmap.height) break
                    top = bottom - TILE_OVERLAP
                }
            } else {
                regions.addAll(detectTile(active, bitmap))
            }
            suppressOverlaps(regions).take(MAX_REGIONS)
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Manga text detector unavailable; using full-page OCR" }
            null
        }
    }

    private fun ensureModel() {
        if (modelFile.isFile && modelFile.length() > MIN_MODEL_BYTES) {
            if (!modelVerified) {
                val actual = sha256(modelFile)
                check(actual == MODEL_SHA256) { "Manga Text Detector model checksum mismatch" }
                modelVerified = true
            }
            return
        }
        modelFile.parentFile?.mkdirs()
        val partial = File(modelFile.parentFile, modelFile.name + ".part")
        partial.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        client.newCall(Request.Builder().url(OcrModelManifest.get(application).require(MODEL_REPO, MODEL_FILE).url).build()).execute().use { response ->
            check(response.isSuccessful) { "Manga Text Detector download failed: HTTP \${response.code}" }
            val body = checkNotNull(response.body) { "Manga Text Detector returned an empty response" }
            body.byteStream().use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == MODEL_SHA256) { "Manga Text Detector checksum mismatch: \${actual.take(12)}" }
        check(partial.renameTo(modelFile)) { "Could not save Manga Text Detector model" }
        modelVerified = true
    }

    private fun openSession(): OrtSession =
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(3)
            options.setInterOpNumThreads(1)
            environment.createSession(modelFile.absolutePath, options)
        }

    private fun detectTile(model: OrtSession, bitmap: Bitmap): List<Rect> {
        val scale = min(INPUT_SIZE.toFloat() / bitmap.width, INPUT_SIZE.toFloat() / bitmap.height)
        val resizedWidth = (bitmap.width * scale).roundToInt().coerceIn(1, INPUT_SIZE)
        val resizedHeight = (bitmap.height * scale).roundToInt().coerceIn(1, INPUT_SIZE)
        val padLeft = (INPUT_SIZE - resizedWidth) / 2
        val padTop = (INPUT_SIZE - resizedHeight) / 2
        val resized = Bitmap.createScaledBitmap(bitmap, resizedWidth, resizedHeight, true)
        val letterboxed = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        try {
            Canvas(letterboxed).apply {
                drawColor(LETTERBOX_COLOR)
                drawBitmap(resized, padLeft.toFloat(), padTop.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
            letterboxed.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
            val plane = INPUT_SIZE * INPUT_SIZE
            val tensorData = FloatArray(3 * plane)
            for (i in pixels.indices) {
                val color = pixels[i]
                tensorData[i] = Color.red(color) / 255f
                tensorData[plane + i] = Color.green(color) / 255f
                tensorData[2 * plane + i] = Color.blue(color) / 255f
            }
            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(tensorData),
                longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()),
            ).use { input ->
                model.run(mapOf(model.inputNames.first() to input)).use { result ->
                    @Suppress("UNCHECKED_CAST")
                    val rows = (result.get("blk").orElseThrow().value as Array<Array<FloatArray>>)[0]
                    val candidates = ArrayList<Candidate>()
                    for (row in rows) {
                        if (row.size < 7) continue
                        val objectness = row[4]
                        val classScore = max(row[5], row[6])
                        val confidence = objectness * classScore
                        if (!confidence.isFinite() || confidence < CONFIDENCE_THRESHOLD) continue
                        val left = ((row[0] - row[2] / 2f - padLeft) / scale).roundToInt()
                        val top = ((row[1] - row[3] / 2f - padTop) / scale).roundToInt()
                        val right = ((row[0] + row[2] / 2f - padLeft) / scale).roundToInt()
                        val bottom = ((row[1] + row[3] / 2f - padTop) / scale).roundToInt()
                        val rect = Rect(
                            left.coerceIn(0, bitmap.width),
                            top.coerceIn(0, bitmap.height),
                            right.coerceIn(0, bitmap.width),
                            bottom.coerceIn(0, bitmap.height),
                        )
                        if (rect.width() >= MIN_BOX_SIDE && rect.height() >= MIN_BOX_SIDE) {
                            candidates.add(Candidate(rect, confidence))
                        }
                    }
                    return suppressCandidates(candidates).map { it.box }
                }
            }
        } finally {
            if (resized !== bitmap) resized.recycle()
            letterboxed.recycle()
        }
    }

    private data class Candidate(val box: Rect, val score: Float)

    private fun suppressCandidates(input: List<Candidate>): List<Candidate> {
        val sorted = input.sortedByDescending { it.score }
        val kept = ArrayList<Candidate>()
        for (candidate in sorted) {
            if (kept.none { intersectionOverUnion(it.box, candidate.box) > NMS_IOU }) {
                kept.add(candidate)
                if (kept.size >= MAX_REGIONS) break
            }
        }
        return kept
    }

    private fun suppressOverlaps(input: List<Rect>): List<Rect> =
        suppressCandidates(input.map { Candidate(Rect(it), 1f) }).map { it.box }

    private fun intersectionOverUnion(a: Rect, b: Rect): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        val intersection = (right - left).coerceAtLeast(0).toLong() *
            (bottom - top).coerceAtLeast(0).toLong()
        if (intersection == 0L) return 0f
        val union = a.width().toLong() * a.height() + b.width().toLong() * b.height() - intersection
        return if (union <= 0L) 0f else intersection.toFloat() / union
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MODEL_REPO = "mayocream/comic-text-detector-onnx" // KMK
        private const val MODEL_FILE = "comic-text-detector.onnx"
        private const val MODEL_SHA256 = "1a86ace74961413cbd650002e7bb4dcec4980ffa21b2f19b86933372071d718f"
        private const val MIN_MODEL_BYTES = 50_000_000L
        private const val INPUT_SIZE = 1024
        private const val TILE_MIN_HEIGHT = 1024
        private const val TILE_OVERLAP = 180
        private const val TALL_PAGE_RATIO = 1.8f
        private const val LETTERBOX_COLOR = 0xFF727272.toInt()
        private const val CONFIDENCE_THRESHOLD = 0.25f
        private const val NMS_IOU = 0.45f
        private const val MIN_BOX_SIDE = 8
        private const val MAX_REGIONS = 120
    }
}
