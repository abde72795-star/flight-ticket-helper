package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Rebuilds the art under lettering with the selected on-device [InpaintModel].
 * Hayai Nano is downloaded only after the user taps its in-app download button.
 * Only one inference session is held in memory at a time.
 */
internal object LamaEraser {

    private const val SIZE = 512

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val application: Application by lazy { Injekt.get<Application>() }

    init {
        // Remove only the obsolete LaMa model payload left by the previous backend.
        // User translation data, OCR caches and all other app files are untouched.
        scope.launch {
            runCatching {
                val legacy = File(application.filesDir, "lama")
                File(legacy, "lama-manga.onnx").delete()
                File(legacy, "lama-manga.onnx.sha256").delete()
                legacy.delete()
            }.onFailure { logcat(LogPriority.DEBUG, it) { "Could not remove obsolete LaMa model payload" } }
        }
    }
    private fun fileOf(model: InpaintModel) = File(application.filesDir, "hayai/${model.file}")

    private var session: Pair<InpaintModel, OrtSession>? = null

    private val downloading = Collections.synchronizedSet(mutableSetOf<InpaintModel>())
    private val verified = Collections.synchronizedSet(mutableSetOf<InpaintModel>())

    private val _status = MutableStateFlow<Map<InpaintModel, String>>(emptyMap())

    /** Download progress or the last failure of each model; shown in the popup. */
    val status = _status.asStateFlow()

    private val _failed = MutableStateFlow<Set<InpaintModel>>(emptySet())

    /** Models whose last run failed, so OpenCV did their work; the popup shows it by name only. */
    val failed = _failed.asStateFlow()

    private val _times = MutableStateFlow<Map<InpaintModel, String>>(emptyMap())

    /** How long each way took on the last page it really worked on. */
    val times = _times.asStateFlow()

    private fun report(model: InpaintModel, text: String) = _status.update { it + (model to text) }

    fun recordTime(model: InpaintModel, milliseconds: Long, blocks: Int) {
        if (blocks == 0) return
        val total = milliseconds / 1000f
        val text = String.format(Locale.US, "%.2f ث للصفحة · %d نص · %.2f ث للنص", total, blocks, total / blocks)
        _times.update { it + (model to text) }
    }

    private fun expectedSha256(model: InpaintModel): String {
        if (model.sha256.isNotBlank()) return model.sha256
        val sidecar = File(fileOf(model).parentFile, fileOf(model).name + ".sha256")
        return sidecar.takeIf { it.isFile }?.readText()?.trim()?.substringBefore(' ')
            ?.takeIf { it.matches(Regex("[a-fA-F0-9]{64}")) }.orEmpty()
    }

    fun isDownloaded(model: InpaintModel): Boolean {
        if (model == InpaintModel.OPENCV) return true
        val file = fileOf(model)
        if (!file.isFile || file.length() <= 0L) return false
        if (model in verified) return true
        val expected = expectedSha256(model)
        if (expected.isBlank()) return false
        val marker = File(file.parentFile, file.name + ".sha256")
        val saved = runCatching { marker.readText().trim().split(Regex("\\s+")) }.getOrNull()
        if (saved != null && saved.firstOrNull() == expected && saved.getOrNull(1) == file.length().toString()) {
            verified.add(model)
            return true
        }
        val valid = runCatching { sha256(file) == expected }.getOrDefault(false)
        if (valid) {
            marker.writeText("$expected ${file.length()}")
            verified.add(model)
        } else {
            file.delete()
            marker.delete()
        }
        return valid
    }

    /** Downloads the model once; [onReady] runs when it is on disk and its hash matches. */
    fun prepare(model: InpaintModel, onReady: () -> Unit) {
        if (isDownloaded(model)) {
            onReady()
            return
        }
        if (!downloading.add(model)) return
        scope.launch {
            val target = fileOf(model)
            val part = File(target.parentFile, "${target.name}.part")
            try {
                target.parentFile?.mkdirs()
                report(model, "جار تنزيل النموذج...")
                val expected = if (model.sha256.isNotBlank()) model.sha256 else downloadExpectedHash(model, target)
                download(model, part, expected)
                check(part.renameTo(target)) { "تعذر حفظ النموذج" }
                File(target.parentFile, target.name + ".sha256").writeText("$expected ${target.length()}")
                verified.add(model)
                report(model, "")
                onReady()
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Inpainting model download failed" }
                part.delete()
                target.delete()
                verified.remove(model)
                report(model, "فشل التنزيل: ${e.message}")
            } finally {
                downloading.remove(model)
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun downloadExpectedHash(model: InpaintModel, target: File): String {
        val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
        // Hugging Face exposes the immutable LFS object digest on the resolved model response.
        val value = client.newCall(Request.Builder().url(model.url).head().build()).execute().use { response ->
            check(response.isSuccessful) { "تعذر التحقق من نموذج Hayai: HTTP ${response.code}" }
            val etag = response.header("X-Linked-ETag") ?: response.header("ETag")
                ?: error("لم يقدم مستضيف Hayai بصمة SHA-256")
            etag.trim().trim('"').let { it.substringAfter("sha256:", it).substringBefore('-') }
        }
        check(value.matches(Regex("[a-fA-F0-9]{64}"))) { "بصمة نموذج Hayai غير صالحة" }
        return value.lowercase(Locale.ROOT)
    }

    private fun download(model: InpaintModel, target: File, expectedHash: String) {
        val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
        val digest = MessageDigest.getInstance("SHA-256")
        client.newCall(Request.Builder().url(model.url).build()).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val body = checkNotNull(response.body) { "رد فارغ" }
            var done = 0L
            var shown = -1L
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        done += read
                        val megabytes = done shr 20
                        if (megabytes != shown) {
                            shown = megabytes
                            report(model, "تنزيل: $megabytes MB من نحو ${model.megabytes}")
                        }
                    }
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        check(hash == expectedHash) { "بصمة الملف مختلفة: ${hash.take(12)}" }
    }

    /** Clears a failed-model latch when the user deliberately selects that engine again. */
    @Synchronized
    fun retry(model: InpaintModel) {
        _failed.update { it - model }
        session?.takeIf { it.first == model }?.second?.close()
        if (session?.first == model) session = null
    }

    /** Frees the model memory when OpenCV is chosen again. */
    fun release() {
        scope.launch {
            synchronized(this@LamaEraser) {
                session?.second?.close()
                session = null
            }
        }
    }

    private fun open(model: InpaintModel): OrtSession {
        session?.let { (loaded, open) ->
            if (loaded == model) return open
            open.close()
            session = null
        }
        // CPU only: NNAPI crashed its system driver (DEAD_OBJECT) and failed on GATHER
        // with a negative index on an SM-G996N running Android 15.
        val created = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(4)
            options.setInterOpNumThreads(1)
            OrtEnvironment.getEnvironment().createSession(fileOf(model).absolutePath, options)
        }
        return created.also { session = model to it }
    }

    /**
     * Square piece of the page around [area] with room for context, kept inside the page.
     * Returned as left, top, right, bottom.
     */
    fun cropFor(left: Int, top: Int, right: Int, bottom: Int, width: Int, height: Int): IntArray {
        val side = max(SIZE, max(right - left, bottom - top) * 2)
        val cropWidth = min(side, width)
        val cropHeight = min(side, height)
        val x = ((left + right - cropWidth) / 2).coerceIn(0, width - cropWidth)
        val y = ((top + bottom - cropHeight) / 2).coerceIn(0, height - cropHeight)
        return intArrayOf(x, y, x + cropWidth, y + cropHeight)
    }

    /**
     * Rebuilds [area] of [bitmap]. Every rectangle in [texts] is hidden from the model so it cannot
     * copy neighbouring lettering. False when it could not, so the caller falls back.
     */
    @Synchronized
    // KMK: [outlines] are the exact OCR outlines (8 floats, grown by the erase margin); when given, the
    // model rebuilds only what lies inside them instead of whole rectangles.
    fun erase(model: InpaintModel, bitmap: Bitmap, area: Rect, texts: List<Rect>, outlines: List<List<Float>> = emptyList()): Boolean {
        if (model == InpaintModel.OPENCV || model in _failed.value ||
            area.width() < 4 || area.height() < 4 || !isDownloaded(model)
        ) return false
        return try {
            inpaint(model, open(model), bitmap, area, texts, outlines.filter { it.size == 8 })
            _failed.update { it - model }
            true
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) { "Hayai Nano could not restore a text block; OpenCV will take over" }
            session?.takeIf { it.first == model }?.second?.close()
            if (session?.first == model) session = null
            _failed.update { it + model }
            false
        }
    }

    private fun inpaint(
        model: InpaintModel,
        session: OrtSession,
        bitmap: Bitmap,
        area: Rect,
        texts: List<Rect>,
        outlines: List<List<Float>> = emptyList(),
    ) {
        val c = cropFor(area.left, area.top, area.right, area.bottom, bitmap.width, bitmap.height)
        val crop = Rect(c[0], c[1], c[2], c[3])
        val small = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        try {
            Canvas(small).drawBitmap(bitmap, crop, Rect(0, 0, SIZE, SIZE), Paint(Paint.FILTER_BITMAP_FLAG))
            val pixels = IntArray(SIZE * SIZE)
            small.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
            val originalPixels = pixels.clone()

            val plane = SIZE * SIZE
            val image = FloatArray(plane * 3)
            val mask = FloatArray(plane)
            // KMK -->
            if (outlines.isNotEmpty()) {
                // Mask exactly the OCR outlines (turned with the text), drawn at model resolution.
                val maskBitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
                try {
                    val maskCanvas = Canvas(maskBitmap)
                    maskCanvas.scale(SIZE.toFloat() / crop.width(), SIZE.toFloat() / crop.height())
                    maskCanvas.translate(-crop.left.toFloat(), -crop.top.toFloat())
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                        style = Paint.Style.FILL
                    }
                    // A 3 px model-space halo removes anti-aliased outlines without expanding to the bubble.
                    val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                        style = Paint.Style.STROKE
                        strokeWidth = 6f
                        strokeJoin = Paint.Join.ROUND
                        strokeCap = Paint.Cap.ROUND
                    }
                    outlines.forEach {
                        val path = PageRenderer.outlinePath(it)
                        maskCanvas.drawPath(path, fill)
                        maskCanvas.drawPath(path, halo)
                    }
                    val maskPixels = IntArray(plane)
                    maskBitmap.getPixels(maskPixels, 0, SIZE, 0, 0, SIZE, SIZE)
                    for (i in 0 until plane) if ((maskPixels[i] ushr 24) > 8) mask[i] = 1f
                } finally {
                    maskBitmap.recycle()
                }
            } else {
                // KMK <--
                for (text in texts + area) {
                    val left = ((text.left - crop.left) * SIZE / crop.width()).coerceIn(0, SIZE)
                    val right = (((text.right - crop.left) * SIZE + crop.width() - 1) / crop.width()).coerceIn(0, SIZE)
                    val top = ((text.top - crop.top) * SIZE / crop.height()).coerceIn(0, SIZE)
                    val bottom = (((text.bottom - crop.top) * SIZE + crop.height() - 1) / crop.height()).coerceIn(0, SIZE)
                    val halo = 3
                    for (y in (top - halo).coerceAtLeast(0) until (bottom + halo).coerceAtMost(SIZE)) {
                        val l = (left - halo).coerceAtLeast(0)
                        val r = (right + halo).coerceAtMost(SIZE)
                        if (r > l) mask.fill(1f, y * SIZE + l, y * SIZE + r)
                    }
                }
                // KMK -->
            }
            // KMK <--
            val feather = featherAlpha(mask, (min(area.width(), area.height()) * 0.08f).coerceIn(2f, 6f))
            for (i in 0 until plane) {
                val p = pixels[i]
                val red = (p shr 16 and 0xFF) / 255f
                val green = (p shr 8 and 0xFF) / 255f
                val blue = (p and 0xFF) / 255f
                // Hayai Nano expects the original RGB image in [0,1]; it applies the binary hole mask internally.
                image[i] = red
                image[plane + i] = green
                image[plane * 2 + i] = blue
            }

            val environment = OrtEnvironment.getEnvironment()
            val size = SIZE.toLong()
            fun tensor(data: FloatArray, channels: Long) =
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), longArrayOf(1, channels, size, size))

            // Hayai Nano's documented ONNX contract is exactly (img, hole_mask).
            val tensors = mapOf(
                "img" to tensor(image, 3),
                "hole_mask" to tensor(mask, 1),
            )
            try {
                session.run(tensors).use { result ->
                    val buffer = (result[0] as OnnxTensor).floatBuffer
                    val out = FloatArray(plane * 3)
                    buffer.get(out)
                    // Exports differ: some answer in 0..1, others in 0..255.
                    val outputMin = out.minOrNull() ?: 0f
                    val outputMax = out.maxOrNull() ?: 0f
                    val tanhOutput = outputMin >= -1.05f && outputMax <= 1.05f && outputMin < -0.02f
                    val normalizedOutput = !tanhOutput && outputMin >= -1e-3f && outputMax <= 1.01f
                    fun channel(i: Int): Int {
                        val value = when {
                            tanhOutput -> (out[i] + 1f) * 127.5f
                            normalizedOutput -> out[i] * 255f
                            else -> out[i]
                        }
                        return value.toInt().coerceIn(0, 255)
                    }
                    for (i in 0 until plane) {
                        pixels[i] = -0x1000000 or (channel(i) shl 16) or (channel(plane + i) shl 8) or channel(plane * 2 + i)
                    }
                }
            } finally {
                tensors.values.forEach { it.close() }
            }
            // Blend with a smoothstep alpha that rises from the OCR-outline edge toward its centre.
            // Pixels outside the feathered text mask remain bit-identical to the source artwork.
            for (i in 0 until plane) {
                val a = feather[i]
                if (a <= 0f) continue
                val inv = 1f - a
                val src = originalPixels[i]
                val gen = pixels[i]
                val r = (((src shr 16) and 0xFF) * inv + ((gen shr 16) and 0xFF) * a).toInt().coerceIn(0, 255)
                val g = (((src shr 8) and 0xFF) * inv + ((gen shr 8) and 0xFF) * a).toInt().coerceIn(0, 255)
                val b = ((src and 0xFF) * inv + (gen and 0xFF) * a).toInt().coerceIn(0, 255)
                pixels[i] = -0x1000000 or (r shl 16) or (g shl 8) or b
            }
            small.setPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)

            // The generated patch is still clipped to the renderer's OCR block bounds.
            // Its own per-pixel alpha prevents a rectangular blur or hard-edged fill.
            val canvas = Canvas(bitmap)
            canvas.save()
            canvas.clipRect(area)
            canvas.drawBitmap(small, null, crop, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            canvas.restore()
        } finally {
            if (!small.isRecycled) small.recycle()
        }
    }

    /**
     * Creates a feathered alpha ramp inside the binary OCR outline. The centre is fully restored;
     * the last few pixels fade smoothly to the original artwork instead of producing a foggy box.
     */
    internal fun featherAlpha(mask: FloatArray, radius: Float): FloatArray {
        val width = SIZE
        val height = SIZE
        require(mask.size == width * height)
        val distance = FloatArray(mask.size) { i -> if (mask[i] > 0f) 1.0e6f else 0f }
        val diagonal = 1.41421356f
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                if (distance[i] == 0f) continue
                var d = distance[i]
                if (x > 0) d = min(d, distance[i - 1] + 1f)
                if (y > 0) d = min(d, distance[i - width] + 1f)
                if (x > 0 && y > 0) d = min(d, distance[i - width - 1] + diagonal)
                if (x + 1 < width && y > 0) d = min(d, distance[i - width + 1] + diagonal)
                distance[i] = d
            }
        }
        for (y in height - 1 downTo 0) {
            for (x in width - 1 downTo 0) {
                val i = y * width + x
                if (distance[i] == 0f) continue
                var d = distance[i]
                if (x + 1 < width) d = min(d, distance[i + 1] + 1f)
                if (y + 1 < height) d = min(d, distance[i + width] + 1f)
                if (x + 1 < width && y + 1 < height) d = min(d, distance[i + width + 1] + diagonal)
                if (x > 0 && y + 1 < height) d = min(d, distance[i + width - 1] + diagonal)
                distance[i] = d
            }
        }
        val safeRadius = radius.coerceAtLeast(1f)
        return FloatArray(mask.size) { i ->
            if (mask[i] <= 0f) 0f else {
                val t = ((distance[i] - 0.5f) / safeRadius).coerceIn(0f, 1f)
                t * t * (3f - 2f * t)
            }
        }
    }
}
 // KMK <--
