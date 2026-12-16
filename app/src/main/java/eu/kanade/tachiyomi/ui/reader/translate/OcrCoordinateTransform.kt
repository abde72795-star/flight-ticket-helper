package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Explicit affine mapping between OCR image coordinate spaces.
 *
 * Points are mapped with:
 *   x' = a*x + c*y + tx
 *   y' = b*x + d*y + ty
 *
 * This keeps crop/resize coordinates separate from original-page coordinates and lets later
 * stages compose transforms rather than repeating ad-hoc division and offsets.
 */
internal data class OcrCoordinateTransform(
    val sourceSpace: OcrCoordinateSpace,
    val targetSpace: OcrCoordinateSpace,
    val a: Double = 1.0,
    val b: Double = 0.0,
    val c: Double = 0.0,
    val d: Double = 1.0,
    val tx: Double = 0.0,
    val ty: Double = 0.0,
) {
    init {
        require(listOf(a, b, c, d, tx, ty).all { it.isFinite() }) {
            "Coordinate transform values must be finite"
        }
        require(kotlin.math.abs(a * d - b * c) > 1e-10) {
            "Coordinate transform must be invertible"
        }
    }

    fun mapPoint(x: Float, y: Float): Pair<Float, Float> =
        (a * x + c * y + tx).toFloat() to (b * x + d * y + ty).toFloat()

    /** Maps x/y pairs without changing their order (TL, TR, BR, BL for OCR outlines). */
    fun mapCorners(points: List<Float>): List<Float> {
        require(points.size % 2 == 0) { "Coordinates must be x/y pairs" }
        return buildList(points.size) {
            for (i in points.indices step 2) {
                val (x, y) = mapPoint(points[i], points[i + 1])
                add(x)
                add(y)
            }
        }
    }

    /**
     * Maps an axis-aligned source rectangle to the smallest integer axis-aligned destination box.
     * All four corners are transformed, so rotation and non-uniform scaling are handled correctly.
     */
    fun mapBounds(left: Int, top: Int, right: Int, bottom: Int): IntArray {
        require(right >= left && bottom >= top) { "Rectangle bounds must be ordered" }
        val points = mapCorners(
            listOf(
                left.toFloat(),
                top.toFloat(),
                right.toFloat(),
                top.toFloat(),
                right.toFloat(),
                bottom.toFloat(),
                left.toFloat(),
                bottom.toFloat(),
            ),
        )
        val xs = points.filterIndexed { index, _ -> index % 2 == 0 }
        val ys = points.filterIndexed { index, _ -> index % 2 == 1 }
        return intArrayOf(
            floor(xs.minOrNull()!!.toDouble()).toInt(),
            floor(ys.minOrNull()!!.toDouble()).toInt(),
            ceil(xs.maxOrNull()!!.toDouble()).toInt(),
            ceil(ys.maxOrNull()!!.toDouble()).toInt(),
        )
    }

    /** Maps the line direction independently of its rectangle bounds. */
    fun mapAngle(degrees: Float): Float {
        if (!degrees.isFinite()) return 0f
        val radians = Math.toRadians(degrees.toDouble())
        val x = cos(radians)
        val y = sin(radians)
        val mappedX = a * x + c * y
        val mappedY = b * x + d * y
        return TextGeometry.normaliseAngle(Math.toDegrees(atan2(mappedY, mappedX)))
    }

    /** Apply this mapping, then [next]. Coordinate-space labels must line up. */
    fun then(next: OcrCoordinateTransform): OcrCoordinateTransform {
        require(targetSpace == next.sourceSpace) {
            "Cannot compose $sourceSpace->$targetSpace with ${next.sourceSpace}->${next.targetSpace}"
        }
        return OcrCoordinateTransform(
            sourceSpace = sourceSpace,
            targetSpace = next.targetSpace,
            a = next.a * a + next.c * b,
            b = next.b * a + next.d * b,
            c = next.a * c + next.c * d,
            d = next.b * c + next.d * d,
            tx = next.a * tx + next.c * ty + next.tx,
            ty = next.b * tx + next.d * ty + next.ty,
        )
    }

    fun inverse(): OcrCoordinateTransform {
        val determinant = a * d - b * c
        val ia = d / determinant
        val ib = -b / determinant
        val ic = -c / determinant
        val id = a / determinant
        return OcrCoordinateTransform(
            sourceSpace = targetSpace,
            targetSpace = sourceSpace,
            a = ia,
            b = ib,
            c = ic,
            d = id,
            tx = -(ia * tx + ic * ty),
            ty = -(ib * tx + id * ty),
        )
    }

    companion object {
        /** Maps a resized page back to its original pixel coordinates. */
        fun resizedPageToOriginal(scaleX: Float, scaleY: Float) = scaleTranslate(
            sourceSpace = OcrCoordinateSpace.RESIZED_PAGE,
            targetSpace = OcrCoordinateSpace.ORIGINAL_PAGE,
            scaleX = scaleX,
            scaleY = scaleY,
        )

        /** Maps coordinates in an enlarged region crop back onto the original page. */
        fun cropToOriginalPage(factor: Float, left: Int, top: Int): OcrCoordinateTransform {
            require(factor.isFinite() && factor > 0f) { "Crop scale must be positive and finite" }
            return scaleTranslate(
                sourceSpace = OcrCoordinateSpace.REGION_CROP,
                targetSpace = OcrCoordinateSpace.ORIGINAL_PAGE,
                scaleX = 1f / factor,
                scaleY = 1f / factor,
                translateX = left.toFloat(),
                translateY = top.toFloat(),
            )
        }

        fun scaleTranslate(
            sourceSpace: OcrCoordinateSpace,
            targetSpace: OcrCoordinateSpace,
            scaleX: Float = 1f,
            scaleY: Float = 1f,
            translateX: Float = 0f,
            translateY: Float = 0f,
        ) = OcrCoordinateTransform(
            sourceSpace = sourceSpace,
            targetSpace = targetSpace,
            a = scaleX.toDouble(),
            d = scaleY.toDouble(),
            tx = translateX.toDouble(),
            ty = translateY.toDouble(),
        )
    }
}

internal enum class OcrCoordinateSpace {
    ORIGINAL_PAGE,
    RESIZED_PAGE,
    REGION_CROP,
    CLEANED_PAGE,
    RENDER_TARGET,
}
