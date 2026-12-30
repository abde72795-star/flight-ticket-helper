package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * b2k.o(): resize recognizer crops to 48 pixels high, preserving aspect ratio and
 * the source's 320-pixel minimum width for pre-rotated/vertical text.
 *
 * This is separate from detector preprocessing: recognizer pixels are scaled to [-1, 1],
 * not normalized using the e2k detector mean/std arrays.
 */
internal object AscentRecognizerTensorPreprocessor {
    const val TARGET_HEIGHT = 48
    const val ROTATED_MIN_WIDTH = 320
    const val MIN_TENSOR_WIDTH = 8
    const val MAX_TENSOR_WIDTH = 3_200

    data class Shape(
        val contentWidth: Int,
        val tensorWidth: Int,
        val height: Int = TARGET_HEIGHT,
    )

    fun targetShape(region: AscentOcrRegion): Shape {
        require(region.width > 0 && region.height > 0)
        val rotatedRatio = if (region.alreadyRotated) {
            ROTATED_MIN_WIDTH.toDouble() / TARGET_HEIGHT.toDouble()
        } else {
            0.0
        }
        val aspectRatio = region.width.toDouble() / region.height.toDouble()
        val requestedWidth = max(rotatedRatio, aspectRatio) * TARGET_HEIGHT
        val tensorWidth = max(MIN_TENSOR_WIDTH, requestedWidth.toInt())

        if (tensorWidth > MAX_TENSOR_WIDTH) {
            return Shape(MAX_TENSOR_WIDTH, MAX_TENSOR_WIDTH)
        }

        val contentWidth = min(
            tensorWidth,
            ceil(region.width.toDouble() * TARGET_HEIGHT / region.height.toDouble()).toInt(),
        )
        return Shape(contentWidth, tensorWidth)
    }

    /** Produces planar NCHW data; unused right-hand tensor cells stay zero-filled. */
    fun toPlanarNchw(region: AscentOcrRegion): FloatArray {
        require(region.pixels.size.toLong() >= region.width.toLong() * region.height)
        val shape = targetShape(region)
        val planeSize = shape.height * shape.tensorWidth
        val output = FloatArray(planeSize * AscentOcrTensorFormat.CHANNEL_COUNT)
        val xAxis = AscentBilinearAxis(shape.contentWidth, region.width)
        val yAxis = AscentBilinearAxis(shape.height, region.height)

        for (targetY in 0 until shape.height) {
            val topY = yAxis.lowerIndices[targetY]
            val bottomY = yAxis.upperIndices[targetY]
            val weightY = yAxis.upperWeights[targetY]
            val inverseY = 1f - weightY
            for (targetX in 0 until shape.contentWidth) {
                val leftX = xAxis.lowerIndices[targetX]
                val rightX = xAxis.upperIndices[targetX]
                val weightX = xAxis.upperWeights[targetX]
                val inverseX = 1f - weightX
                val topLeft = region.pixels[topY * region.width + leftX]
                val topRight = region.pixels[topY * region.width + rightX]
                val bottomLeft = region.pixels[bottomY * region.width + leftX]
                val bottomRight = region.pixels[bottomY * region.width + rightX]
                val outputIndex = targetY * shape.tensorWidth + targetX

                for (channel in 0 until AscentOcrTensorFormat.CHANNEL_COUNT) {
                    val shift = AscentOcrTensorFormat.channelBitOffsets[channel]
                    val tl = ((topLeft ushr shift) and 0xff).toFloat()
                    val tr = ((topRight ushr shift) and 0xff).toFloat()
                    val bl = ((bottomLeft ushr shift) and 0xff).toFloat()
                    val br = ((bottomRight ushr shift) and 0xff).toFloat()
                    val topValue = tl * inverseX + tr * weightX
                    val bottomValue = bl * inverseX + br * weightX
                    val resized = topValue * inverseY + bottomValue * weightY
                    val normalized = ((resized / 255f) - 0.5f) / 0.5f
                    output[channel * planeSize + outputIndex] = normalized
                }
            }
        }
        return output
    }
}
