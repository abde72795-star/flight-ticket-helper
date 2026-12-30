package eu.kanade.tachiyomi.ui.reader.translate.ascent

import java.nio.FloatBuffer
import kotlin.math.floor

/** c2k: packed source pixels, dimensions, four-point quadrilateral and rotation state. */
internal data class AscentOcrRegion(
    val pixels: IntArray,
    val width: Int,
    val height: Int,
    val quadrilateral: DoubleArray,
    val alreadyRotated: Boolean,
)

/** d2k: half-pixel center mapping for bilinear interpolation. */
internal class AscentBilinearAxis(
    val outputSize: Int,
    val inputSize: Int,
) {
    val lowerIndices = IntArray(outputSize)
    val upperIndices = IntArray(outputSize)
    val upperWeights = FloatArray(outputSize)

    init {
        require(outputSize > 0 && inputSize > 0)
        val scale = inputSize.toDouble() / outputSize.toDouble()
        for (index in 0 until outputSize) {
            val coordinate = ((index + 0.5) * scale - 0.5)
                .coerceIn(0.0, (inputSize - 1).toDouble())
            val lower = floor(coordinate).toInt()
            lowerIndices[index] = lower
            upperIndices[index] = minOf(lower + 1, inputSize - 1)
            upperWeights[index] = (coordinate - lower).toFloat()
        }
    }
}

/** e2k: channel-wise normalization constants and channel-major buffer writer. */
internal object AscentOcrTensorFormat {
    val means = floatArrayOf(0.485f, 0.456f, 0.406f)
    val standardDeviations = floatArrayOf(0.229f, 0.224f, 0.225f)
    val channelBitOffsets = intArrayOf(0, 8, 16)
    const val CHANNEL_COUNT = 3
    const val BYTE_SCALE = 1f / 255f

    fun normalizedValue(channel: Int, value: Int): Float =
        (value * BYTE_SCALE - means[channel]) / standardDeviations[channel]

    fun lookupTables(): Array<FloatArray> =
        Array(CHANNEL_COUNT) { channel ->
            FloatArray(256) { value -> normalizedValue(channel, value) }
        }

    /** e2k.a: writes the three row arrays into separate contiguous channel planes. */
    fun writePlanarRow(
        buffer: FloatBuffer,
        rowStart: Int,
        rowWidth: Int,
        planeStride: Int,
        plane0: FloatArray,
        plane1: FloatArray,
        plane2: FloatArray,
        rowIndex: Int,
    ) {
        require(plane0.size == rowWidth && plane1.size == rowWidth && plane2.size == rowWidth)
        val base = rowIndex * rowWidth + rowStart
        buffer.position(base)
        buffer.put(plane0)
        buffer.position(base + planeStride)
        buffer.put(plane1)
        buffer.position(base + planeStride * 2)
        buffer.put(plane2)
    }
}

/**
 * b2k.j preprocessing: channel order [0,8,16], fast lookup when dimensions match,
 * otherwise bilinear interpolation followed by ImageNet-style channel normalization.
 */
internal object AscentDetectorTensorPreprocessor {

    fun toPlanarNchw(region: AscentOcrRegion, targetWidth: Int, targetHeight: Int): FloatArray {
        require(region.width > 0 && region.height > 0)
        require(region.pixels.size.toLong() >= region.width.toLong() * region.height)
        require(targetWidth > 0 && targetHeight > 0)

        val planeSize = targetWidth * targetHeight
        val output = FloatArray(planeSize * AscentOcrTensorFormat.CHANNEL_COUNT)

        if (targetWidth == region.width && targetHeight == region.height) {
            val lookup = AscentOcrTensorFormat.lookupTables()
            for (pixelIndex in 0 until planeSize) {
                val pixel = region.pixels[pixelIndex]
                for (channel in 0 until AscentOcrTensorFormat.CHANNEL_COUNT) {
                    val value = (pixel ushr AscentOcrTensorFormat.channelBitOffsets[channel]) and 0xff
                    output[channel * planeSize + pixelIndex] = lookup[channel][value]
                }
            }
            return output
        }

        val xAxis = AscentBilinearAxis(targetWidth, region.width)
        val yAxis = AscentBilinearAxis(targetHeight, region.height)

        for (targetY in 0 until targetHeight) {
            val topY = yAxis.lowerIndices[targetY]
            val bottomY = yAxis.upperIndices[targetY]
            val weightY = yAxis.upperWeights[targetY]
            val inverseY = 1f - weightY

            for (targetX in 0 until targetWidth) {
                val leftX = xAxis.lowerIndices[targetX]
                val rightX = xAxis.upperIndices[targetX]
                val weightX = xAxis.upperWeights[targetX]
                val inverseX = 1f - weightX

                val topLeft = region.pixels[topY * region.width + leftX]
                val topRight = region.pixels[topY * region.width + rightX]
                val bottomLeft = region.pixels[bottomY * region.width + leftX]
                val bottomRight = region.pixels[bottomY * region.width + rightX]
                val outputIndex = targetY * targetWidth + targetX

                for (channel in 0 until AscentOcrTensorFormat.CHANNEL_COUNT) {
                    val shift = AscentOcrTensorFormat.channelBitOffsets[channel]
                    val tl = ((topLeft ushr shift) and 0xff).toFloat()
                    val tr = ((topRight ushr shift) and 0xff).toFloat()
                    val bl = ((bottomLeft ushr shift) and 0xff).toFloat()
                    val br = ((bottomRight ushr shift) and 0xff).toFloat()

                    val topValue = tl * inverseX + tr * weightX
                    val bottomValue = bl * inverseX + br * weightX
                    val interpolated = topValue * inverseY + bottomValue * weightY
                    val normalized = (interpolated * AscentOcrTensorFormat.BYTE_SCALE -
                        AscentOcrTensorFormat.means[channel]) /
                        AscentOcrTensorFormat.standardDeviations[channel]
                    output[channel * planeSize + outputIndex] = normalized
                }
            }
        }
        return output
    }
}
