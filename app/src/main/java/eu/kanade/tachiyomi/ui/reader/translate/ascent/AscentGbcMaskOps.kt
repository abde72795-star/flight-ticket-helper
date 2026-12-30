package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap

/**
 * Faithful Kotlin ports of the small bitmap/mask primitives used by gbc.m21269a..m21273e.
 *
 * These helpers are deliberately independent of csb's full region-restoration policy so their
 * pixel-level behavior can be regression-tested before the larger flood-fill port is integrated.
 */
internal object AscentGbcMaskOps {

    data class ColorCluster(
        val color: Int,
        val count: Int,
    )

    /**
     * gbc.m21269a: add one in-bounds page pixel only when the optional qrb sample filter allows it.
     */
    fun collectSample(
        bitmap: Bitmap,
        x: Int,
        y: Int,
        samples: MutableList<Int>,
        allowSample: ((x: Int, y: Int) -> Boolean)? = null,
    ) {
        if (x < 0 || y < 0 || x >= bitmap.width || y >= bitmap.height) return
        if (allowSample == null || allowSample(x, y)) {
            samples += bitmap.getPixel(x, y)
        }
    }

    /**
     * gbc.m21270b: online RGB Manhattan-distance clustering.
     *
     * Cluster means use integer division exactly as the source does. The nearest cluster is
     * chosen only when its distance is <= [maximumDistance]; equal-distance ties keep the first
     * cluster. Results are sorted by descending sample count with stable tie order.
     */
    fun clusterColors(
        samples: List<Int>,
        maximumDistance: Int,
    ): List<ColorCluster> {
        require(maximumDistance >= 0) { "Color clustering threshold cannot be negative" }
        if (samples.isEmpty()) return emptyList()

        data class Accumulator(
            var redSum: Int,
            var greenSum: Int,
            var blueSum: Int,
            var count: Int,
        )

        val clusters = ArrayList<Accumulator>()
        for (color in samples) {
            val red = redChannel(color)
            val green = greenChannel(color)
            val blue = blueChannel(color)
            var nearest: Accumulator? = null
            var nearestDistance = Int.MAX_VALUE

            for (cluster in clusters) {
                val meanRed = cluster.redSum / cluster.count
                val meanGreen = cluster.greenSum / cluster.count
                val meanBlue = cluster.blueSum / cluster.count
                val distance = kotlin.math.abs(meanRed - red) +
                    kotlin.math.abs(meanGreen - green) +
                    kotlin.math.abs(meanBlue - blue)
                if (distance < nearestDistance) {
                    nearest = cluster
                    nearestDistance = distance
                }
            }

            val target = nearest?.takeIf { nearestDistance <= maximumDistance }
            if (target == null) {
                clusters += Accumulator(red, green, blue, 1)
            } else {
                target.redSum += red
                target.greenSum += green
                target.blueSum += blue
                target.count++
            }
        }

        return clusters.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<Accumulator>> { it.value.count }
                    .thenBy { it.index },
            )
            .map { (_, cluster) ->
                ColorCluster(
                    color = rgb(
                        cluster.redSum / cluster.count,
                        cluster.greenSum / cluster.count,
                        cluster.blueSum / cluster.count,
                    ),
                    count = cluster.count,
                )
            }
    }

    /** gbc.m21271c: horizontal then vertical radius dilation, finally intersected with a mask. */
    fun dilateWithinMask(
        seeds: BooleanArray,
        allowed: BooleanArray,
        width: Int,
        height: Int,
        radius: Int,
    ): BooleanArray {
        require(width > 0 && height > 0) { "Mask dimensions must be positive" }
        val area = Math.multiplyExact(width, height)
        require(seeds.size == area && allowed.size == area) {
            "Mask buffers must match width × height"
        }
        require(radius >= 0) { "Dilation radius cannot be negative" }

        val horizontal = BooleanArray(area)
        for (row in 0 until height) {
            var lastSeed = -radius - 1
            val rowOffset = row * width
            for (column in 0 until width) {
                val index = rowOffset + column
                if (seeds[index]) lastSeed = column
                if (column - lastSeed <= radius) horizontal[index] = true
            }

            var nextSeed = width + radius + 1
            for (column in width - 1 downTo 0) {
                val index = rowOffset + column
                if (seeds[index]) nextSeed = column
                if (nextSeed - column <= radius) horizontal[index] = true
            }
        }

        val expanded = BooleanArray(area)
        for (column in 0 until width) {
            var lastSeed = -radius - 1
            for (row in 0 until height) {
                val index = row * width + column
                if (horizontal[index]) lastSeed = row
                if (row - lastSeed <= radius) expanded[index] = true
            }

            var nextSeed = height + radius + 1
            for (row in height - 1 downTo 0) {
                val index = row * width + column
                if (horizontal[index]) nextSeed = row
                if (nextSeed - row <= radius) expanded[index] = true
            }
        }

        for (index in expanded.indices) {
            if (!allowed[index]) expanded[index] = false
        }
        return expanded
    }

    /** gbc.m21272d: absolute per-channel RGB difference, ignoring alpha. */
    fun rgbDistance(first: Int, second: Int): Int =
        kotlin.math.abs(redChannel(first) - redChannel(second)) +
            kotlin.math.abs(greenChannel(first) - greenChannel(second)) +
            kotlin.math.abs(blueChannel(first) - blueChannel(second))

    /** gbc.m21273e: queue a flattened pixel index once unless another mask blocks it. */
    fun enqueueIfAvailable(
        visited: BooleanArray,
        blocked: BooleanArray,
        queue: IntArray,
        tail: Int,
        index: Int,
    ): Int {
        require(visited.size == blocked.size) { "Visited and blocked masks must have equal sizes" }
        require(index in visited.indices) { "Pixel index is outside the mask" }
        require(tail in queue.indices) { "Queue tail is outside the queue buffer" }
        if (visited[index] || blocked[index]) return tail

        visited[index] = true
        queue[tail] = index
        return tail + 1
    }
    private fun redChannel(color: Int): Int = (color ushr 16) and 0xff
    private fun greenChannel(color: Int): Int = (color ushr 8) and 0xff
    private fun blueChannel(color: Int): Int = color and 0xff

    private fun rgb(red: Int, green: Int, blue: Int): Int =
        0xff000000.toInt() or (red shl 16) or (green shl 8) or blue
}
