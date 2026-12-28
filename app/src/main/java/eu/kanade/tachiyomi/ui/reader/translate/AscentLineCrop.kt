package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

// KMK -->
/**
 * How Ascent's recogniser (`b2k`) sees one line: the tilted rectangle straightened, a tall column
 * turned on its side, then scaled to 48 rows. No Android types, so it can be unit tested.
 */
internal object AscentLineCrop {
    const val HEIGHT = 48
    private const val COLUMN_WIDTH = 320
    private const val MAX_WIDTH = 3200
    private const val COLUMN_SHAPE = 1.5

    /** [turned] is true for a column that was rotated to lie flat. */
    class Line(val pixels: IntArray, val width: Int, val height: Int, val turned: Boolean) {
        fun upsideDown() = Line(IntArray(pixels.size) { pixels[pixels.size - 1 - it] }, width, height, turned)
    }

    class Input(val data: FloatArray, val width: Int)

    /**
     * Cuts the [quad] (corners as in [AscentDetection]) out of an ARGB picture of
     * [width] x [height], or null when it is thinner than a pixel.
     */
    fun cut(argb: IntArray, width: Int, height: Int, quad: IntArray): Line? {
        val q = AscentDetection.ordered(DoubleArray(8) { quad[it].toDouble() })
        val lineWidth = max(hypot(q[0] - q[2], q[1] - q[3]), hypot(q[4] - q[6], q[5] - q[7])).toInt()
        val lineHeight = max(hypot(q[0] - q[6], q[1] - q[7]), hypot(q[2] - q[4], q[3] - q[5])).toInt()
        if (lineWidth < 1 || lineHeight < 1) return null
        val acrossX = (q[2] - q[0]) / lineWidth
        val acrossY = (q[3] - q[1]) / lineWidth
        val downX = (q[6] - q[0]) / lineHeight
        val downY = (q[7] - q[1]) / lineHeight
        val out = IntArray(lineWidth * lineHeight)
        for (row in 0 until lineHeight) {
            for (column in 0 until lineWidth) {
                val x = (column * acrossX + q[0] + row * downX).coerceIn(0.0, width - 1.0)
                val y = (column * acrossY + q[1] + row * downY).coerceIn(0.0, height - 1.0)
                out[row * lineWidth + column] = sample(argb, width, height, x, y)
            }
        }
        if (lineHeight.toDouble() / lineWidth < COLUMN_SHAPE) return Line(out, lineWidth, lineHeight, false)
        val turned = IntArray(out.size)
        for (x in 0 until lineWidth) {
            for (y in 0 until lineHeight) {
                turned[x * lineHeight + y] = out[(lineWidth - 1 - x) + y * lineWidth]
            }
        }
        return Line(turned, lineHeight, lineWidth, true)
    }

    private fun sample(argb: IntArray, width: Int, height: Int, x: Double, y: Double): Int {
        val left = floor(x).toInt()
        val top = floor(y).toInt()
        val right = min(left + 1, width - 1)
        val bottom = min(top + 1, height - 1)
        val fx = x - left
        val fy = y - top
        val a = argb[top * width + left]
        val b = argb[top * width + right]
        val c = argb[bottom * width + left]
        val d = argb[bottom * width + right]
        var pixel = 0
        for (shift in 0..16 step 8) {
            val upper = (b ushr shift and 0xFF) * fx + (a ushr shift and 0xFF) * (1.0 - fx)
            val lower = (d ushr shift and 0xFF) * fx + (c ushr shift and 0xFF) * (1.0 - fx)
            pixel = pixel or (round(lower * fy + (1.0 - fy) * upper).toInt().coerceIn(0, 255) shl shift)
        }
        return pixel
    }

    /** The recogniser's tensor (planes blue, green, red), zero past the end of the line. */
    fun input(line: Line): Input {
        val floor = if (line.turned) COLUMN_WIDTH else 0
        val wanted = max(8, (max(floor / HEIGHT.toDouble(), line.width.toDouble() / line.height) * HEIGHT).toInt())
        val width = min(wanted, MAX_WIDTH)
        val content = if (wanted > MAX_WIDTH) MAX_WIDTH else min(width, kotlin.math.ceil(line.width * 48.0 / line.height).toInt())
        val columns = AscentDetection.Resize(content, line.width)
        val rows = AscentDetection.Resize(HEIGHT, line.height)
        val plane = width * HEIGHT
        val out = FloatArray(3 * plane)
        val pixels = line.pixels
        for (y in 0 until HEIGHT) {
            val top = rows.low[y] * line.width
            val bottom = rows.high[y] * line.width
            val fy = rows.fraction[y]
            for (x in 0 until content) {
                val left = columns.low[x]
                val right = columns.high[x]
                val fx = columns.fraction[x]
                for (channel in 0 until 3) {
                    val shift = channel * 8
                    val a = (pixels[top + left] ushr shift and 0xFF) * (1f - fx) + (pixels[top + right] ushr shift and 0xFF) * fx
                    val b = (pixels[bottom + left] ushr shift and 0xFF) * (1f - fx) + (pixels[bottom + right] ushr shift and 0xFF) * fx
                    out[channel * plane + y * width + x] = ((a * (1f - fy) + b * fy) / 255f - 0.5f) / 0.5f
                }
            }
        }
        return Input(out, width)
    }
}
// KMK <--
