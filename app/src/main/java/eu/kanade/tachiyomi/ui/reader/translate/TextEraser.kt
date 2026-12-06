package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import logcat.LogPriority
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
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

            // Close tiny gaps in antialiased glyph strokes before expanding their mask.
            val joined = mat()
            val joinKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0)).also { mats.add(it) }
            Imgproc.morphologyEx(found, joined, Imgproc.MORPH_CLOSE, joinKernel)

            val mask = Mat.zeros(joined.size(), joined.type()).also { mats.add(it) }
            val textOnly = joined.submat(inside).also { mats.add(it) }
            val target = mask.submat(inside).also { mats.add(it) }
            textOnly.copyTo(target)
            if (Core.countNonZero(mask) == 0) return false
            // Take in the outline and soft edges around each letter.
            val growSide = (min(area.width(), area.height()) / 28).coerceIn(5, 11) or 1
            val grow = Imgproc.getStructuringElement(
                Imgproc.MORPH_ELLIPSE,
                Size(growSide.toDouble(), growSide.toDouble()),
            ).also { mats.add(it) }
            Imgproc.dilate(mask, mask, grow)

            val restored = mat()
            Photo.inpaint(rgb, mask, restored, INPAINT_RADIUS, Photo.INPAINT_TELEA)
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

    private const val FLAT_DIFFERENCE = 36
    private const val FLAT_SHARE = 0.85
    private const val CONTEXT_PX = 16
    private const val MIN_CONTRAST = 24.0
    private const val INPAINT_RADIUS = 5.0
}
// KMK <--
