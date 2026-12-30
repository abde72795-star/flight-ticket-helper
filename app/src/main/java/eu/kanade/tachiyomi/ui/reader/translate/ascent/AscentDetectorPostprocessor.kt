package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Source-derived input sizing and detector probability-map run grouping from b2k.j().
 *
 * h2k contour extraction and minimum-area rectangle construction are ported separately in
 * AscentMinimumAreaRectangle and AscentH2kContourExtractor.
 */
internal object AscentDetectorPostprocessor {

    const val PROBABILITY_THRESHOLD = 0.2f
    const val MAX_COMPONENTS_TO_TRACE = 3_000
    const val MIN_INPUT_SIDE = 64
    const val MAX_INPUT_SIDE = 4_000
    const val MIN_TENSOR_SIDE = 32
    const val TENSOR_ALIGNMENT = 32

    data class InputShape(
        val sourceWidth: Int,
        val sourceHeight: Int,
        val tensorWidth: Int,
        val tensorHeight: Int,
        val paddedSource: Boolean,
    )

    data class PreparedInput(
        val region: AscentOcrRegion,
        val shape: InputShape,
    )

    data class Run(
        val row: Int,
        val startX: Int,
        val endX: Int,
    ) {
        val width: Int get() = endX - startX + 1
    }

    data class Component(
        val runs: List<Run>,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val width: Int get() = right - left + 1
        val height: Int get() = bottom - top + 1
        val runCount: Int get() = runs.size
    }

    fun prepareInput(
        pixels: IntArray,
        width: Int,
        height: Int,
        maxPixels: Int,
    ): PreparedInput {
        require(width > 0 && height > 0)
        require(maxPixels > 0)
        require(pixels.size.toLong() >= width.toLong() * height)

        var sourceWidth = width
        var sourceHeight = height
        var sourcePixels = pixels
        var padded = false

        if (sourceWidth.toLong() + sourceHeight.toLong() < 64L) {
            val paddedWidth = max(MIN_TENSOR_SIDE, sourceWidth)
            val paddedHeight = max(MIN_TENSOR_SIDE, sourceHeight)
            val copy = IntArray(paddedWidth * paddedHeight)
            for (row in 0 until sourceHeight) {
                System.arraycopy(
                    sourcePixels,
                    row * sourceWidth,
                    copy,
                    row * paddedWidth,
                    sourceWidth,
                )
            }
            sourceWidth = paddedWidth
            sourceHeight = paddedHeight
            sourcePixels = copy
            padded = true
        }

        var scaledWidth = sourceWidth.toDouble()
        var scaledHeight = sourceHeight.toDouble()
        val minimumSide = min(scaledWidth, scaledHeight)
        if (minimumSide < MIN_INPUT_SIDE) {
            val factor = MIN_INPUT_SIDE.toDouble() / minimumSide
            scaledWidth = (scaledWidth * factor).toInt().toDouble()
            scaledHeight = (scaledHeight * factor).toInt().toDouble()
        }

        val maximumSide = max(scaledWidth, scaledHeight)
        if (maximumSide > MAX_INPUT_SIDE) {
            val factor = MAX_INPUT_SIDE.toDouble() / maximumSide
            scaledWidth = (scaledWidth * factor).toInt().toDouble()
            scaledHeight = (scaledHeight * factor).toInt().toDouble()
        }

        val scaledPixels = scaledWidth * scaledHeight
        if (scaledPixels > maxPixels.toDouble()) {
            val factor = sqrt(maxPixels.toDouble() / scaledPixels)
            scaledWidth = (scaledWidth * factor).toInt().toDouble()
            scaledHeight = (scaledHeight * factor).toInt().toDouble()
        }

        val tensorWidth = max(
            MIN_TENSOR_SIDE,
            (Math.rint(scaledWidth / TENSOR_ALIGNMENT).toInt() * TENSOR_ALIGNMENT),
        )
        val tensorHeight = max(
            MIN_TENSOR_SIDE,
            (Math.rint(scaledHeight / TENSOR_ALIGNMENT).toInt() * TENSOR_ALIGNMENT),
        )

        val region = AscentOcrRegion(
            pixels = sourcePixels,
            width = sourceWidth,
            height = sourceHeight,
            quadrilateral = doubleArrayOf(
                0.0,
                0.0,
                sourceWidth.toDouble(),
                0.0,
                sourceWidth.toDouble(),
                sourceHeight.toDouble(),
                0.0,
                sourceHeight.toDouble(),
            ),
            alreadyRotated = false,
        )

        return PreparedInput(
            region = region,
            shape = InputShape(
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                tensorWidth = tensorWidth,
                tensorHeight = tensorHeight,
                paddedSource = padded,
            ),
        )
    }

    /**
     * Extracts each horizontal interval whose probability is strictly greater than 0.2.
     * The interval end coordinate is inclusive, matching b2k's stored run endpoints.
     */
    fun extractRuns(
        probabilities: FloatArray,
        width: Int,
        height: Int,
        threshold: Float = PROBABILITY_THRESHOLD,
    ): List<Run> {
        require(width > 0 && height > 0)
        require(probabilities.size.toLong() >= width.toLong() * height)

        val runs = ArrayList<Run>()
        for (row in 0 until height) {
            val rowOffset = row * width
            var x = 0
            while (x < width) {
                if (probabilities[rowOffset + x] <= threshold ||
                    probabilities[rowOffset + x].isNaN()
                ) {
                    x++
                    continue
                }

                val start = x
                x++
                while (x < width && probabilities[rowOffset + x] > threshold) {
                    x++
                }
                runs += Run(row, start, x - 1)
            }
        }
        return runs
    }

    /**
     * Union-find grouping used by b2k.j(): only runs in adjacent rows can connect, and
     * their inclusive x ranges must overlap or touch. Union roots are always the lower
     * source-run index, preserving the source's deterministic component ordering.
     */
    fun connectedComponents(runs: List<Run>): List<Component> {
        if (runs.isEmpty()) return emptyList()

        val parent = IntArray(runs.size) { it }
        val byRow = java.util.TreeMap<Int, MutableList<Int>>()
        runs.forEachIndexed { index, run ->
            byRow.getOrPut(run.row) { ArrayList() }.add(index)
        }
        // extractRuns already returns this order; sorting also makes the helper safe for callers
        // that construct a run list directly in tests or diagnostics.
        byRow.values.forEach { indices ->
            indices.sortWith(compareBy<Int> { runs[it].startX }.thenBy { runs[it].endX })
        }

        fun root(index: Int): Int {
            var current = index
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }

        fun unite(first: Int, second: Int) {
            val firstRoot = root(first)
            val secondRoot = root(second)
            if (firstRoot == secondRoot) return
            val low = min(firstRoot, secondRoot)
            val high = max(firstRoot, secondRoot)
            parent[high] = low
        }

        // Match b2k's linear two-pointer scan across each pair of adjacent rows. A pointer
        // advances past the interval with the smaller right edge; no repeated List.indexOf().
        val rowEntries = byRow.entries.toList()
        for (rowIndex in 1 until rowEntries.size) {
            val aboveEntry = rowEntries[rowIndex - 1]
            val currentEntry = rowEntries[rowIndex]
            if (currentEntry.key != aboveEntry.key + 1) continue

            val above = aboveEntry.value
            val current = currentEntry.value
            var aboveIndex = 0
            var currentIndex = 0
            while (aboveIndex < above.size && currentIndex < current.size) {
                val aboveRunIndex = above[aboveIndex]
                val currentRunIndex = current[currentIndex]
                val aboveRun = runs[aboveRunIndex]
                val currentRun = runs[currentRunIndex]
                if (
                    aboveRun.endX + 1 >= currentRun.startX &&
                    currentRun.endX + 1 >= aboveRun.startX
                ) {
                    unite(aboveRunIndex, currentRunIndex)
                }

                if (aboveRun.endX < currentRun.endX) {
                    aboveIndex++
                } else {
                    currentIndex++
                }
            }
        }

        val groups = LinkedHashMap<Int, MutableList<Run>>()
        for (index in runs.indices) {
            groups.getOrPut(root(index)) { ArrayList() }.add(runs[index])
        }

        return groups.values
            .take(MAX_COMPONENTS_TO_TRACE)
            .map { componentRuns ->
                Component(
                    runs = componentRuns,
                    left = componentRuns.minOf(Run::startX),
                    top = componentRuns.minOf(Run::row),
                    right = componentRuns.maxOf(Run::endX),
                    bottom = componentRuns.maxOf(Run::row),
                )
            }
    }
}
