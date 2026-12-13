package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Rect

/** A hand-drawn outline, as x, y pairs of fractions of the page, and the text that lies inside it. */
internal object SelectionShape {
    /** Whether the point (x, y) is inside the outline [shape] (ray casting). */
    fun contains(shape: List<Float>, x: Float, y: Float): Boolean {
        val count = shape.size / 2
        if (count < 3) return true
        var inside = false
        var j = count - 1
        for (i in 0 until count) {
            val xi = shape[i * 2]
            val yi = shape[i * 2 + 1]
            val xj = shape[j * 2]
            val yj = shape[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /**
     * Whether a line of text belongs to the shape: its centre is inside, or at least two of its corners are.
     * [fx] and [fy] turn a coordinate of the line's box into a fraction of the page.
     */
    fun holds(shape: List<Float>, box: Rect, fx: (Float) -> Float, fy: (Float) -> Float): Boolean {
        if (shape.size < 6) return true
        if (contains(shape, fx(box.exactCenterX()), fy(box.exactCenterY()))) return true
        val corners = listOf(
            box.left to box.top,
            box.right to box.top,
            box.right to box.bottom,
            box.left to box.bottom,
        )
        return corners.count { (x, y) -> contains(shape, fx(x.toFloat()), fy(y.toFloat())) } >= 2
    }
}
// KMK <--
