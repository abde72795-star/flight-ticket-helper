package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlin.math.max
import kotlin.math.min

/**
 * Pure mask helpers of the Hayai Nano eraser (no Android), so the blend can be unit tested.
 * Masks are row-major BooleanArrays; distances are chamfer distances in pixels (3-4 metric / 3).
 */
internal object FeatherMath {

    /** Grows [mask] by [radius] pixels with a round brush. */
    fun dilate(mask: BooleanArray, width: Int, height: Int, radius: Int): BooleanArray {
        if (radius <= 0) return mask.copyOf()
        val distance = distanceTo(mask, width, height, inside = true)
        return BooleanArray(mask.size) { distance[it] <= radius }
    }

    /**
     * Distance of every pixel to the nearest pixel where `mask == inside`.
     * With inside = true: 0 on the mask, growing outwards. With inside = false: 0 off the mask,
     * growing towards the middle of the mask (how deep a pixel lies in the hole).
     */
    fun distanceTo(mask: BooleanArray, width: Int, height: Int, inside: Boolean): FloatArray {
        val far = (width + height) * 3
        val d = IntArray(width * height) { if (mask[it] == inside) 0 else far }
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                var v = d[i]
                if (x > 0) v = min(v, d[i - 1] + 3)
                if (y > 0) {
                    v = min(v, d[i - width] + 3)
                    if (x > 0) v = min(v, d[i - width - 1] + 4)
                    if (x < width - 1) v = min(v, d[i - width + 1] + 4)
                }
                d[i] = v
            }
        }
        for (y in height - 1 downTo 0) {
            for (x in width - 1 downTo 0) {
                val i = y * width + x
                var v = d[i]
                if (x < width - 1) v = min(v, d[i + 1] + 3)
                if (y < height - 1) {
                    v = min(v, d[i + width] + 3)
                    if (x < width - 1) v = min(v, d[i + width + 1] + 4)
                    if (x > 0) v = min(v, d[i + width - 1] + 4)
                }
                d[i] = v
            }
        }
        return FloatArray(d.size) { d[it] / 3f }
    }

    fun smoothstep(edge0: Float, edge1: Float, value: Float): Float {
        if (edge1 <= edge0) return if (value >= edge1) 1f else 0f
        val t = ((value - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * How much of the rebuilt picture replaces the original: fully inside the hole, then fading
     * smoothly to nothing across [feather] pixels outside it, so no seam is left at the edge.
     */
    fun pasteWeights(hole: BooleanArray, width: Int, height: Int, feather: Int): FloatArray {
        val outside = distanceTo(hole, width, height, inside = true)
        return FloatArray(hole.size) {
            if (hole[it]) 1f else 1f - smoothstep(0f, feather.toFloat().coerceAtLeast(1f), outside[it])
        }
    }

    /**
     * Softening of the rebuilt picture: strongest in the middle of the hole and fading out towards
     * its edges, where the rebuilt pixels must keep matching the untouched art around them.
     */
    fun blurWeights(hole: BooleanArray, width: Int, height: Int, strength: Float): FloatArray {
        val depth = distanceTo(hole, width, height, inside = false)
        var deepest = 0f
        for (i in hole.indices) if (hole[i] && depth[i] > deepest) deepest = depth[i]
        if (deepest <= 0f) return FloatArray(hole.size)
        return FloatArray(hole.size) {
            if (!hole[it]) 0f else strength * smoothstep(0f, max(1f, deepest), depth[it])
        }
    }

    /** Box blur of one 0..255 channel plane, [passes] times (three passes look Gaussian). */
    fun blur(plane: FloatArray, width: Int, height: Int, radius: Int, passes: Int = 3): FloatArray {
        if (radius <= 0) return plane.copyOf()
        var source = plane.copyOf()
        val temp = FloatArray(plane.size)
        repeat(passes) {
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    var sum = 0f
                    var count = 0
                    for (k in max(0, x - radius)..min(width - 1, x + radius)) {
                        sum += source[row + k]
                        count++
                    }
                    temp[row + x] = sum / count
                }
            }
            val next = FloatArray(plane.size)
            for (x in 0 until width) {
                for (y in 0 until height) {
                    var sum = 0f
                    var count = 0
                    for (k in max(0, y - radius)..min(height - 1, y + radius)) {
                        sum += temp[k * width + x]
                        count++
                    }
                    next[y * width + x] = sum / count
                }
            }
            source = next
        }
        return source
    }

    /** Index into a padded window: positions outside [0, size) mirror back inside (reflect padding). */
    fun reflect(position: Int, size: Int): Int {
        if (size <= 1) return 0
        var p = position
        val period = 2 * (size - 1)
        p = ((p % period) + period) % period
        return if (p < size) p else period - p
    }
}
// KMK <--
