package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.nio.FloatBuffer
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Rebuilds the art under lettering with Hayai Inpaint Nano (1.78M parameters, Apache-2.0), shipped
 * inside the APK. The model always sees the page at its own resolution in 512×512 windows with at
 * least [CONTEXT] pixels of art around the text, never a shrunk page. The rebuilt pixels are softened
 * most in the middle of the hole and less towards its edges, then faded into the untouched art over a
 * few pixels outside it, so the patch blends into the background without a visible seam.
 */
internal object HayaiEraser {

    const val ASSET = "hayai/hayai_inpaint_nano_512.onnx"
    private const val SIZE = 512

    /** Art kept around the text in every window (the model card asks for at least 72 px). */
    private const val CONTEXT = 72

    /** Grows the OCR outline over the antialiased rim of the letters (the card suggests 2-4 px). */
    private const val DILATE = 3
    private const val MIN_FEATHER = 4
    private const val MAX_FEATHER = 10

    /** Softening in the middle of the hole; 0 keeps the raw model output. */
    private const val CENTRE_BLUR = 0.8f
    private const val BLUR_RADIUS = 2

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val application: Application by lazy { Injekt.get<Application>() }

    private var session: OrtSession? = null

    @Volatile
    private var bundled: Boolean? = null

    private val _failed = MutableStateFlow(false)

    /** True when the last run failed, so OpenCV did the work; the popup shows it. */
    val failed = _failed.asStateFlow()

    private val _times = MutableStateFlow<Map<InpaintModel, String>>(emptyMap())

    /** How long each way took on the last page it really worked on. */
    val times = _times.asStateFlow()

    fun recordTime(model: InpaintModel, milliseconds: Long, blocks: Int) {
        if (blocks == 0) return
        val total = milliseconds / 1000f
        val text = String.format(Locale.US, "%.2f ث للصفحة · %d نص · %.2f ث للنص", total, blocks, total / blocks)
        _times.update { it + (model to text) }
    }

    /** The model is built into the APK; false only for a build made without it. */
    fun isAvailable(model: InpaintModel = InpaintModel.HAYAI_NANO): Boolean {
        if (model != InpaintModel.HAYAI_NANO) return true
        bundled?.let { return it }
        val found = runCatching {
            application.assets.list(ASSET.substringBeforeLast('/'))?.contains(ASSET.substringAfterLast('/')) == true
        }.getOrDefault(false)
        bundled = found
        return found
    }

    /** Clears the failure latch when the user selects Hayai again. */
    @Synchronized
    fun retry() {
        _failed.value = false
        session?.close()
        session = null
    }

    /** Frees the model memory when OpenCV is chosen. */
    fun release() {
        scope.launch {
            synchronized(this@HayaiEraser) {
                session?.close()
                session = null
            }
        }
    }

    private fun open(): OrtSession {
        session?.let { return it }
        val bytes = application.assets.open(ASSET).use { it.readBytes() }
        // CPU only: NNAPI crashed its system driver on an SM-G996N running Android 15.
        val created = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(4)
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            OrtEnvironment.getEnvironment().createSession(bytes, options)
        }
        return created.also { session = it }
    }

    /**
     * Rebuilds the text inside [outlines] (exact OCR outlines, 8 floats each, grown by the erase margin)
     * within [area]. False when it could not, so the caller falls back to OpenCV.
     */
    @Synchronized
    fun erase(bitmap: Bitmap, area: Rect, texts: List<Rect>, outlines: List<List<Float>> = emptyList()): Boolean {
        if (_failed.value || area.width() < 4 || area.height() < 4 || !isAvailable()) return false
        val shapes = outlines.filter { it.size == 8 }.ifEmpty {
            (texts + area).map {
                listOf(it.left, it.top, it.right, it.top, it.right, it.bottom, it.left, it.bottom).map(Int::toFloat)
            }
        }
        return try {
            val feather = (min(area.width(), area.height()) * 0.12f).roundToInt().coerceIn(MIN_FEATHER, MAX_FEATHER)
            val reach = DILATE + feather
            val region = Rect(area).apply { inset(-reach, -reach) }
            if (!region.intersect(0, 0, bitmap.width, bitmap.height)) return false
            val model = open()
            for (chunk in chunks(region)) inpaintWindow(model, bitmap, chunk, region, shapes, feather)
            _failed.value = false
            true
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) { "Hayai Nano could not restore a text block; OpenCV will take over" }
            session?.close()
            session = null
            _failed.value = true
            false
        }
    }

    /** Pieces of [region] small enough to keep [CONTEXT] pixels of art on every side in one window. */
    internal fun chunks(region: Rect): List<Rect> {
        val inner = SIZE - 2 * CONTEXT
        val columns = (region.width() + inner - 1) / inner
        val rows = (region.height() + inner - 1) / inner
        val pieceWidth = (region.width() + columns - 1) / columns
        val pieceHeight = (region.height() + rows - 1) / rows
        val out = ArrayList<Rect>()
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                val left = region.left + column * pieceWidth
                val top = region.top + row * pieceHeight
                out += Rect(left, top, min(region.right, left + pieceWidth), min(region.bottom, top + pieceHeight))
            }
        }
        return out
    }

    /** Left and top of the 512 window centred on [chunk], kept on the page where the page is big enough. */
    internal fun windowOrigin(chunk: Rect, pageWidth: Int, pageHeight: Int): IntArray {
        fun origin(centre: Int, page: Int) = if (page >= SIZE) (centre - SIZE / 2).coerceIn(0, page - SIZE) else (page - SIZE) / 2
        return intArrayOf(origin(chunk.centerX(), pageWidth), origin(chunk.centerY(), pageHeight))
    }

    private fun inpaintWindow(
        model: OrtSession,
        bitmap: Bitmap,
        chunk: Rect,
        region: Rect,
        shapes: List<List<Float>>,
        feather: Int,
    ) {
        val (wx, wy) = windowOrigin(chunk, bitmap.width, bitmap.height)
        val plane = SIZE * SIZE

        // Original pixels with reflect padding where the window passes the page edge.
        val visible = Rect(wx, wy, wx + SIZE, wy + SIZE)
        check(visible.intersect(0, 0, bitmap.width, bitmap.height))
        val pagePixels = IntArray(visible.width() * visible.height())
        bitmap.getPixels(pagePixels, 0, visible.width(), visible.left, visible.top, visible.width(), visible.height())
        val original = IntArray(plane)
        for (y in 0 until SIZE) {
            val py = FeatherMath.reflect(wy + y - visible.top, visible.height())
            for (x in 0 until SIZE) {
                val px = FeatherMath.reflect(wx + x - visible.left, visible.width())
                original[y * SIZE + x] = pagePixels[py * visible.width() + px]
            }
        }

        // The OCR outlines, drawn at full resolution in window space.
        val core = BooleanArray(plane)
        val maskBitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ALPHA_8)
        try {
            val canvas = Canvas(maskBitmap)
            canvas.translate(-wx.toFloat(), -wy.toFloat())
            val ink = Paint().apply { color = Color.WHITE }
            shapes.forEach { canvas.drawPath(PageRenderer.outlinePath(it), ink) }
            val alpha = IntArray(plane)
            maskBitmap.getPixels(alpha, 0, SIZE, 0, 0, SIZE, SIZE)
            for (i in 0 until plane) core[i] = (alpha[i] ushr 24) != 0
        } finally {
            maskBitmap.recycle()
        }
        // Only this chunk of the page is rebuilt here; the other chunks get their own window.
        fun inChunk(i: Int): Boolean {
            val x = wx + i % SIZE
            val y = wy + i / SIZE
            return x >= chunk.left && x < chunk.right && y >= chunk.top && y < chunk.bottom
        }
        val hole = FeatherMath.dilate(core, SIZE, SIZE, DILATE)
        val modelHole = FeatherMath.dilate(hole, SIZE, SIZE, feather)
        for (i in 0 until plane) if (!inChunk(i)) modelHole[i] = false
        if (modelHole.none { it }) return

        val image = FloatArray(plane * 3)
        val mask = FloatArray(plane)
        for (i in 0 until plane) {
            val p = original[i]
            image[i] = (p shr 16 and 0xFF) / 255f
            image[plane + i] = (p shr 8 and 0xFF) / 255f
            image[plane * 2 + i] = (p and 0xFF) / 255f
            if (modelHole[i]) mask[i] = 1f
        }

        val rebuilt = FloatArray(plane * 3)
        val environment = OrtEnvironment.getEnvironment()
        val side = SIZE.toLong()
        val maskName = model.inputInfo.entries.first { (it.value.info as TensorInfo).shape[1] == 1L }.key
        val imageName = model.inputNames.first { it != maskName }
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(image), longArrayOf(1, 3, side, side)).use { imageTensor ->
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(mask), longArrayOf(1, 1, side, side)).use { maskTensor ->
                model.run(mapOf(imageName to imageTensor, maskName to maskTensor)).use { result ->
                    (result[0] as OnnxTensor).floatBuffer.get(rebuilt)
                }
            }
        }
        // rgb_comp is 0..1 RGB; scale to 0..255 planes.
        for (i in rebuilt.indices) rebuilt[i] = (rebuilt[i] * 255f).coerceIn(0f, 255f)

        // Soft in the middle, sharp at the rim: the blur weight grows with depth into the hole.
        val blurWeight = FeatherMath.blurWeights(modelHole, SIZE, SIZE, CENTRE_BLUR)
        val paste = FeatherMath.pasteWeights(hole, SIZE, SIZE, feather)
        for (channel in 0 until 3) {
            val from = channel * plane
            val values = rebuilt.copyOfRange(from, from + plane)
            val soft = FeatherMath.blur(values, SIZE, SIZE, BLUR_RADIUS)
            for (i in 0 until plane) {
                val b = blurWeight[i]
                rebuilt[from + i] = values[i] * (1f - b) + soft[i] * b
            }
        }

        // Paste back: full weight in the hole, fading to the untouched art across the feather band.
        val out = pagePixels.copyOf()
        var changed = false
        for (y in visible.top until visible.bottom) {
            for (x in visible.left until visible.right) {
                if (!region.contains(x, y)) continue
                val i = (y - wy) * SIZE + (x - wx)
                if (!modelHole[i]) continue
                val a = paste[i]
                if (a <= 0f) continue
                val o = original[i]
                fun mix(source: Int, shift: Int): Int {
                    val old = (source shr shift and 0xFF).toFloat()
                    val new = rebuilt[(2 - shift / 8) * plane + i]
                    return (old * (1f - a) + new * a).roundToInt().coerceIn(0, 255)
                }
                out[(y - visible.top) * visible.width() + (x - visible.left)] =
                    (o and -0x1000000) or (mix(o, 16) shl 16) or (mix(o, 8) shl 8) or mix(o, 0)
                changed = true
            }
        }
        if (changed) bitmap.setPixels(out, 0, visible.width(), visible.left, visible.top, visible.width(), visible.height())
    }
}
// KMK <--
