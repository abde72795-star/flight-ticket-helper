package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/**
 * Direct Kotlin port of the b2k.f perspective crop and tall-region rotation path.
 *
 * Input corners use h2k's [top-left, top-right, bottom-right, bottom-left] order. The
 * output grid follows the source's integer-truncated maximum edge lengths and samples
 * the quadrilateral with bilinear interpolation in the original page bitmap.
 */
internal object AscentPerspectiveCropper : AscentOcrRegionCropper {

    override fun crop(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        quadrilateral: IntArray,
    ): AscentOcrRegion? {
        if (
            sourceWidth <= 0 ||
            sourceHeight <= 0 ||
            sourcePixels.size.toLong() < sourceWidth.toLong() * sourceHeight ||
            quadrilateral.size != 8
        ) {
            return null
        }

        val corners = DoubleArray(8) { quadrilateral[it].toDouble() }
        if (corners.any { !it.isFinite() }) return null

        // b2k takes the larger of the top/bottom edges and left/right edges, then truncates.
        val outputWidth = max(
            hypot(corners[0] - corners[2], corners[1] - corners[3]),
            hypot(corners[4] - corners[6], corners[5] - corners[7]),
        ).toInt()
        val outputHeight = max(
            hypot(corners[0] - corners[6], corners[1] - corners[7]),
            hypot(corners[2] - corners[4], corners[3] - corners[5]),
        ).toInt()
        if (outputWidth < 1 || outputHeight < 1) return null

        val outputSize = outputWidth.toLong() * outputHeight.toLong()
        if (outputSize > Int.MAX_VALUE) return null

        val horizontalX = (corners[2] - corners[0]) / outputWidth.toDouble()
        val horizontalY = (corners[3] - corners[1]) / outputWidth.toDouble()
        val verticalX = (corners[6] - corners[0]) / outputHeight.toDouble()
        val verticalY = (corners[7] - corners[1]) / outputHeight.toDouble()

        val output = IntArray(outputSize.toInt())
        for (row in 0 until outputHeight) {
            for (column in 0 until outputWidth) {
                val sourceX = (
                    corners[0] +
                        column.toDouble() * horizontalX +
                        row.toDouble() * verticalX
                    ).coerceIn(0.0, (sourceWidth - 1).toDouble())
                val sourceY = (
                    corners[1] +
                        column.toDouble() * horizontalY +
                        row.toDouble() * verticalY
                    ).coerceIn(0.0, (sourceHeight - 1).toDouble())

                val left = floor(sourceX).toInt()
                val top = floor(sourceY).toInt()
                val right = minOf(left + 1, sourceWidth - 1)
                val bottom = minOf(top + 1, sourceHeight - 1)
                val weightX = sourceX - left.toDouble()
                val weightY = sourceY - top.toDouble()

                val topLeft = sourcePixels[top * sourceWidth + left]
                val topRight = sourcePixels[top * sourceWidth + right]
                val bottomLeft = sourcePixels[bottom * sourceWidth + left]
                val bottomRight = sourcePixels[bottom * sourceWidth + right]

                var pixel = 0
                for (channel in 0 until AscentOcrTensorFormat.CHANNEL_COUNT) {
                    val shift = AscentOcrTensorFormat.channelBitOffsets[channel]
                    val topValue = interpolate(
                        topLeft = (topLeft ushr shift) and 0xff,
                        topRight = (topRight ushr shift) and 0xff,
                        weight = weightX,
                    )
                    val bottomValue = interpolate(
                        topLeft = (bottomLeft ushr shift) and 0xff,
                        topRight = (bottomRight ushr shift) and 0xff,
                        weight = weightX,
                    )
                    val value = Math.rint(
                        topValue * (1.0 - weightY) + bottomValue * weightY,
                    ).toInt().coerceIn(0, 255)
                    pixel = pixel or (value shl shift)
                }
                output[row * outputWidth + column] = pixel
            }
        }

        val verticalRatio = outputHeight.toDouble() / outputWidth.toDouble()
        if (verticalRatio < VERTICAL_ROTATION_THRESHOLD) {
            return AscentOcrRegion(
                pixels = output,
                width = outputWidth,
                height = outputHeight,
                quadrilateral = corners,
                alreadyRotated = false,
            )
        }

        // Source rotation: transpose the grid and reverse its original X axis.
        val rotated = IntArray(output.size)
        for (x in 0 until outputWidth) {
            for (y in 0 until outputHeight) {
                rotated[x * outputHeight + y] =
                    output[(outputWidth - 1 - x) + y * outputWidth]
            }
        }
        return AscentOcrRegion(
            pixels = rotated,
            width = outputHeight,
            height = outputWidth,
            quadrilateral = corners,
            alreadyRotated = true,
        )
    }

    private fun interpolate(
        topLeft: Int,
        topRight: Int,
        weight: Double,
    ): Double = topLeft.toDouble() * (1.0 - weight) + topRight.toDouble() * weight

    const val VERTICAL_ROTATION_THRESHOLD = 1.5
}
