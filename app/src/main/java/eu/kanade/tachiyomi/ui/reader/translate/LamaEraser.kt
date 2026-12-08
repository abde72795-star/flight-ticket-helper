package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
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
 * The full LaMa ONNX model is downloaded only after the user taps its in-app download button.
 * Only one inference session is held in memory at a time.
 */
internal object LamaEraser {

    private const val SIZE = 512

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val application: Application by lazy { Injekt.get<Application>() }
    private fun fileOf(model: InpaintModel) = File(application.filesDir, "lama/${model.file}")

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
        val sidecarUrl = model.url + ".sha256"
        val value = client.newCall(Request.Builder().url(sidecarUrl).build()).execute().use { response ->
            check(response.isSuccessful) { "تعذر جلب بصمة MAT: HTTP ${response.code}" }
            checkNotNull(response.body).string().trim().substringBefore(' ')
        }
        check(value.matches(Regex("[a-fA-F0-9]{64}"))) { "بصمة MAT غير صالحة" }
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
        val modelPath = fileOf(model).absolutePath
        // Prefer NNAPI on supported phones; retain a CPU fallback for unsupported graph operators.
        val accelerated = runCatching {
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(4)
                options.setInterOpNumThreads(1)
                options.addNnapi()
                OrtEnvironment.getEnvironment().createSession(modelPath, options)
            }
        }.onFailure {
            logcat(LogPriority.INFO, it) { "NNAPI LaMa session unavailable; using CPU execution" }
        }.getOrNull()
        val created = accelerated ?: OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(4)
            options.setInterOpNumThreads(1)
            OrtEnvironment.getEnvironment().createSession(modelPath, options)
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
    fun erase(model: InpaintModel, bitmap: Bitmap, area: Rect, texts: List<Rect>): Boolean {
        if (model == InpaintModel.OPENCV || model in _failed.value ||
            area.width() < 4 || area.height() < 4 || !isDownloaded(model)
        ) return false
        return try {
            inpaint(model, open(model), bitmap, area, texts)
            _failed.update { it - model }
            true
        } catch (acceleratedError: Throwable) {
            // Some ONNX operators create a session on NNAPI but fail only at inference time.
            // Retry those on CPU once; genuine memory-allocation failures go straight to OpenCV
            // instead of risking a second, even larger allocation.
            val message = acceleratedError.message.orEmpty()
            val memoryFailure = acceleratedError is OutOfMemoryError ||
                message.contains("allocate", ignoreCase = true) ||
                message.contains("out of memory", ignoreCase = true)
            val cpuRecovered = if (memoryFailure) {
                false
            } else {
                runCatching {
                    session?.takeIf { it.first == model }?.second?.close()
                    session = null
                    val cpu = OrtSession.SessionOptions().use { options ->
                        options.setIntraOpNumThreads(4)
                        options.setInterOpNumThreads(1)
                        OrtEnvironment.getEnvironment().createSession(fileOf(model).absolutePath, options)
                    }
                    session = model to cpu
                    inpaint(model, cpu, bitmap, area, texts)
                    true
                }.onFailure {
                    logcat(LogPriority.WARN, it) { "CPU fallback could not restore the text block" }
                }.getOrDefault(false)
            }
            if (cpuRecovered) {
                _failed.update { it - model }
                true
            } else {
                logcat(LogPriority.WARN, acceleratedError) { "The model could not restore a text block; OpenCV will take over" }
                session?.takeIf { it.first == model }?.second?.close()
                if (session?.first == model) session = null
                _failed.update { it + model }
                false
            }
        }
    }

    private fun inpaint(model: InpaintModel, session: OrtSession, bitmap: Bitmap, area: Rect, texts: List<Rect>) {
        val c = cropFor(area.left, area.top, area.right, area.bottom, bitmap.width, bitmap.height)
        val crop = Rect(c[0], c[1], c[2], c[3])
        val small = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(small).drawBitmap(bitmap, crop, Rect(0, 0, SIZE, SIZE), Paint(Paint.FILTER_BITMAP_FLAG))
        val pixels = IntArray(SIZE * SIZE)
        small.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)

        val plane = SIZE * SIZE
        val image = FloatArray(plane * 3)
        val mask = FloatArray(plane)
        for (text in texts + area) {
            val left = ((text.left - crop.left) * SIZE / crop.width()).coerceIn(0, SIZE)
            val right = (((text.right - crop.left) * SIZE + crop.width() - 1) / crop.width()).coerceIn(0, SIZE)
            val top = ((text.top - crop.top) * SIZE / crop.height()).coerceIn(0, SIZE)
            val bottom = (((text.bottom - crop.top) * SIZE + crop.height() - 1) / crop.height()).coerceIn(0, SIZE)
            for (y in top until bottom) mask.fill(1f, y * SIZE + left, y * SIZE + right.coerceAtLeast(left))
        }
        for (i in 0 until plane) {
            val p = pixels[i]
            val red = (p shr 16 and 0xFF) / 255f
            val green = (p shr 8 and 0xFF) / 255f
            val blue = (p and 0xFF) / 255f
            if (model == InpaintModel.MAT) {
                image[i] = red * 2f - 1f
                image[plane + i] = green * 2f - 1f
                image[plane * 2 + i] = blue * 2f - 1f
            } else if (model == InpaintModel.AOT_GAN) {
                // Official AOT-GAN inference uses image*(1-mask)+mask, with holes set to +1.
                val hole = mask[i] > 0f
                image[i] = if (hole) 1f else red * 2f - 1f
                image[plane + i] = if (hole) 1f else green * 2f - 1f
                image[plane * 2 + i] = if (hole) 1f else blue * 2f - 1f
            } else if (mask[i] == 0f) {
                image[i] = red
                image[plane + i] = green
                image[plane * 2 + i] = blue
            }
        }

        val environment = OrtEnvironment.getEnvironment()
        val size = SIZE.toLong()
        fun tensor(data: FloatArray, channels: Long) =
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), longArrayOf(1, channels, size, size))

        // The int8 export takes one tensor of colour and mask together; the others take them apart.
        val tensors = if (session.inputNames.size == 1) {
            mapOf(session.inputNames.first() to tensor(image + mask, 4))
        } else {
            val maskName = session.inputInfo.entries.first { (it.value.info as TensorInfo).shape[1] == 1L }.key
            val imageName = session.inputNames.first { it != maskName }
            mapOf(imageName to tensor(image, 3), maskName to tensor(mask, 1))
        }
        try {
            session.run(tensors).use { result ->
                val buffer = (result[0] as OnnxTensor).floatBuffer
                val out = FloatArray(plane * 3)
                buffer.get(out)
                // Exports differ: some answer in 0..1, others in 0..255.
                val outputMin = out.minOrNull() ?: 0f
                val outputMax = out.maxOrNull() ?: 0f
                val tanhOutput = model == InpaintModel.MAT || model == InpaintModel.AOT_GAN ||
                    (outputMin >= -1.05f && outputMax <= 1.05f && outputMin < -0.02f)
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
        small.setPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)

        // Only the text area is pasted back; the art around it keeps its original sharpness.
        val canvas = Canvas(bitmap)
        canvas.save()
        canvas.clipRect(area)
        canvas.drawBitmap(small, null, crop, Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.restore()
        small.recycle()
    }
}
// KMK <--
