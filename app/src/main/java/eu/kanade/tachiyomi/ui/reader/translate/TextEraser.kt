package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import logcat.LogPriority
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import tachiyomi.core.common.util.system.logcat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Removes lettering drawn over artwork: only the pixels of the strokes are masked, then rebuilt from
 * their surroundings. Flat bubbles are left to the faster plain fill.
 */
internal object TextEraser {

    private val available by lazy {
        runCatching { OpenCVLoader.initLocal() }
            .onFailure { logcat(LogPriority.WARN, it) { "OpenCV is not available" } }
            .getOrDefault(false)
    }

    /** True when most of the ring around [area] has the colour [background]. */
    fun isFlat(bitmap: Bitmap, area: Rect, background: Int): Boolean {
        var total = 0
        var close = 0
        fun take(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= bitmap.width || y >= bitmap.height) return
            val c = bitmap.getPixel(x, y)
            total++
            val difference = abs(Color.red(c) - Color.red(background)) +
                abs(Color.green(c) - Color.green(background)) + abs(Color.blue(c) - Color.blue(background))
            if (difference <= FLAT_DIFFERENCE) close++
        }
        val step = max(1, max(area.width(), area.height()) / 80)
        for (x in area.left until area.right step step) {
            take(x, area.top - 2)
            take(x, area.bottom + 1)
        }
        for (y in area.top until area.bottom step step) {
            take(area.left - 2, y)
            take(area.right + 1, y)
        }
        return total > 0 && close >= total * FLAT_SHARE
    }

    /** Rebuilds the art under the text in [area]. False when it could not, so the caller fills instead. */
    fun erase(bitmap: Bitmap, area: Rect): Boolean {
        if (area.width() < 4 || area.height() < 4 || !available) return false
        return runCatching { inpaint(bitmap, area) }
            .onFailure { logcat(LogPriority.WARN, it) { "Could not restore the background under a text block" } }
            .getOrDefault(false)
    }

    /**
     * Estimates the dominant text-line angle inside an OCR-provided box.
     * The OCR box remains the hard spatial boundary: OpenCV may inspect only those pixels,
     * so nearby artwork and neighbouring dialogue cannot pull the angle estimate elsewhere.
     * Returns zero for vertical columns, weak masks, outlines, or uncertain geometry.
     */
    fun estimateRotation(bitmap: Bitmap, area: Rect): Float {
        if (!available || area.width() < 12 || area.height() < 8) return 0f
        val box = Rect(area)
        if (!box.intersect(0, 0, bitmap.width, bitmap.height)) return 0f
        return runCatching {
            val crop = Bitmap.createBitmap(bitmap, box.left, box.top, box.width(), box.height())
            val mats = ArrayList<Mat>()
            fun mat() = Mat().also { mats.add(it) }
            try {
                val rgba = mat()
                Utils.bitmapToMat(crop, rgba)
                val gray = mat()
                Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                val side = (min(box.width(), box.height()) / 3).coerceIn(9, 41) or 1
                val kernel = Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE,
                    Size(side.toDouble(), side.toDouble()),
                ).also { mats.add(it) }
                val light = mat()
                val dark = mat()
                Imgproc.morphologyEx(gray, light, Imgproc.MORPH_TOPHAT, kernel)
                Imgproc.morphologyEx(gray, dark, Imgproc.MORPH_BLACKHAT, kernel)
                val strokes = mat()
                Core.max(light, dark, strokes)
                val mask = mat()
                val threshold = Imgproc.threshold(
                    strokes, mask, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU,
                )
                if (threshold < MIN_CONTRAST) {
                    Imgproc.threshold(strokes, mask, MIN_CONTRAST, 255.0, Imgproc.THRESH_BINARY)
                }
                dropOutline(mask, mats)
                val points = MatOfPoint().also { mats.add(it) }
                Core.findNonZero(mask, points)
                val coordinates = points.toArray()
                if (coordinates.size < MIN_ANGLE_POINTS) return@runCatching 0f
                val points2f = MatOfPoint2f().also { mats.add(it) }
                points2f.fromArray(*coordinates)
                val rotated = Imgproc.minAreaRect(points2f)
                normaliseRotation(rotated.angle, rotated.size.width.toFloat(), rotated.size.height.toFloat())
            } finally {
                mats.forEach { it.release() }
                if (!crop.isRecycled) crop.recycle()
            }
        }.getOrDefault(0f)
    }

    /** Pure geometry normalisation, independently testable without loading native OpenCV. */
    internal fun normaliseRotation(rawAngle: Float, width: Float, height: Float): Float {
        if (!rawAngle.isFinite() || width <= 0f || height <= 0f) return 0f
        var angle = rawAngle
        if (width < height) angle += 90f
        while (angle > 45f) angle -= 90f
        while (angle < -45f) angle += 90f
        return angle.takeIf { kotlin.math.abs(it) in 2f..38f } ?: 0f
    }

    private fun inpaint(bitmap: Bitmap, area: Rect): Boolean {
        val outer = Rect(area).apply { inset(-CONTEXT_PX, -CONTEXT_PX) }
        if (!outer.intersect(0, 0, bitmap.width, bitmap.height)) return false
        val inside = org.opencv.core.Rect(
            max(0, area.left - outer.left),
            max(0, area.top - outer.top),
            min(area.width(), outer.right - area.left),
            min(area.height(), outer.bottom - area.top),
        )
        val patch = Bitmap.createBitmap(outer.width(), outer.height(), Bitmap.Config.ARGB_8888)
        val pixels = IntArray(outer.width() * outer.height())
        bitmap.getPixels(pixels, 0, outer.width(), outer.left, outer.top, outer.width(), outer.height())
        patch.setPixels(pixels, 0, outer.width(), 0, 0, outer.width(), outer.height())

        val mats = ArrayList<Mat>()
        fun mat() = Mat().also { mats.add(it) }
        try {
            val rgba = mat()
            Utils.bitmapToMat(patch, rgba)
            val rgb = mat()
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            val gray = mat()
            Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY)

            // Letters are thin compared with the block: top-hat finds light strokes, black-hat dark ones.
            val side = (min(area.width(), area.height()) / 3).coerceIn(9, 41) or 1
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(side.toDouble(), side.toDouble()))
                .also { mats.add(it) }
            val light = mat()
            val dark = mat()
            Imgproc.morphologyEx(gray, light, Imgproc.MORPH_TOPHAT, kernel)
            Imgproc.morphologyEx(gray, dark, Imgproc.MORPH_BLACKHAT, kernel)
            val strokes = mat()
            Core.max(light, dark, strokes)
            val found = mat()
            val threshold = Imgproc.threshold(strokes, found, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            if (threshold < MIN_CONTRAST) Imgproc.threshold(strokes, found, MIN_CONTRAST, 255.0, Imgproc.THRESH_BINARY)

            // Only strokes inside the text block are masked; pieces of the bubble outline that run into the
            // block's edge are left alone, and the grown mask never reaches past the block, so nothing is
            // smeared outside a small bubble.
            val region = found.submat(inside).also { mats.add(it) }
            val kept = mat()
            region.copyTo(kept)
            dropOutline(kept, mats)
            val mask = Mat.zeros(found.size(), found.type()).also { mats.add(it) }
            val target = mask.submat(inside).also { mats.add(it) }
            kept.copyTo(target)
            if (Core.countNonZero(mask) == 0) return false
            // Take in the soft edges around each letter; small blocks use a gentler grow and radius.
            val small = min(area.width(), area.height()) < SMALL_BLOCK_PX
            val growSide = if (small) SMALL_GROW else GROW
            val grow = Imgproc.getStructuringElement(
                Imgproc.MORPH_ELLIPSE,
                Size(growSide.toDouble(), growSide.toDouble()),
            ).also { mats.add(it) }
            Imgproc.dilate(mask, mask, grow)
            val limit = Mat.zeros(mask.size(), mask.type()).also { mats.add(it) }
            val roomLeft = max(0, inside.x - LIMIT_MARGIN)
            val roomTop = max(0, inside.y - LIMIT_MARGIN)
            val room = org.opencv.core.Rect(
                roomLeft,
                roomTop,
                min(mask.cols(), inside.x + inside.width + LIMIT_MARGIN) - roomLeft,
                min(mask.rows(), inside.y + inside.height + LIMIT_MARGIN) - roomTop,
            )
            limit.submat(room).also { mats.add(it) }.setTo(Scalar(255.0))
            Core.bitwise_and(mask, limit, mask)

            val restored = mat()
            Photo.inpaint(rgb, mask, restored, if (small) SMALL_INPAINT_RADIUS else INPAINT_RADIUS, Photo.INPAINT_TELEA)
            Imgproc.cvtColor(restored, rgba, Imgproc.COLOR_RGB2RGBA)
            Utils.matToBitmap(rgba, patch)
            patch.getPixels(pixels, 0, outer.width(), 0, 0, outer.width(), outer.height())
            bitmap.setPixels(pixels, 0, outer.width(), outer.left, outer.top, outer.width(), outer.height())
            return true
        } finally {
            mats.forEach { it.release() }
            patch.recycle()
        }
    }

    /**
     * Clears the long strokes that touch the block's edge in [strokes]: they are the bubble outline,
     * not lettering, and rebuilding them is what smeared dark patches outside small bubbles.
     */
    private fun dropOutline(strokes: Mat, mats: MutableList<Mat>) {
        val labels = Mat().also { mats.add(it) }
        val stats = Mat().also { mats.add(it) }
        val centroids = Mat().also { mats.add(it) }
        val count = Imgproc.connectedComponentsWithStats(strokes, labels, stats, centroids, 8, CvType.CV_32S)
        val width = strokes.cols()
        val height = strokes.rows()
        val piece = Mat().also { mats.add(it) }
        val box = IntArray(4)
        for (label in 1 until count) {
            stats.get(label, 0, box)
            val (left, top, w, h) = box
            val touchesEdge = left <= 0 || top <= 0 || left + w >= width || top + h >= height
            val long = w >= width * OUTLINE_SPAN || h >= height * OUTLINE_SPAN
            if (touchesEdge && long) {
                Core.compare(labels, Scalar(label.toDouble()), piece, Core.CMP_EQ)
                strokes.setTo(Scalar(0.0), piece)
            }
        }
    }

    private const val FLAT_DIFFERENCE = 36
    private const val FLAT_SHARE = 0.85
    private const val CONTEXT_PX = 12
    private const val MIN_CONTRAST = 24.0
    private const val INPAINT_RADIUS = 4.0
    private const val SMALL_INPAINT_RADIUS = 3.0
    private const val GROW = 7
    private const val SMALL_GROW = 3
    private const val SMALL_BLOCK_PX = 56
    private const val LIMIT_MARGIN = 2
    private const val OUTLINE_SPAN = 0.55
    private const val MIN_ANGLE_POINTS = 18
}
// KMK <--
