package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Color

/**
 * Source-backed Kotlin port of hac.smali from
 * Ascent-Baksmali/DEX_7_apk1_Ascent-Diagnostic__dex3_classes4/hac.smali
 * (blob 83cc234139ce2853b40d9441e19255f91cfa4d6c).
 *
 * The source DEX identifies the same Chromium build string as gbc.smali:
 * chromium-ChromePublic.aab-stable-805903978. gbc.f invokes hac.f only when the
 * optional srb predicate is absent; this implementation is wired into that branch.
 */
internal object AscentGbcBackgroundHistogram {

    data class ColorPair(
        val first: Int,
        val second: Int,
    )

    /** hac.m22092a: absolute RGB Manhattan distance, with alpha ignored. */
    fun rgbDistance(first: Int, second: Int): Int =
        kotlin.math.abs(Color.red(first) - Color.red(second)) +
            kotlin.math.abs(Color.green(first) - Color.green(second)) +
            kotlin.math.abs(Color.blue(first) - Color.blue(second))

    /** hac.m22093b: colour is near the first class and strictly nearer to it than the second. */
    fun belongsToFirst(pair: ColorPair, color: Int, maximumDistance: Int): Boolean {
        val firstDistance = rgbDistance(color, pair.first)
        return firstDistance <= maximumDistance &&
            firstDistance < rgbDistance(color, pair.second)
    }

    /** hac.m22095d: integer luma weighting used by the Ascent histogram. */
    fun weightedGray(color: Int): Int =
        (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000

    /**
     * hac.m22097f: Otsu split over the selected source pixels, followed by class-mean separation
     * and the source's largest-four-connected-component checks.
     */
    fun splitBackgroundClasses(
        pixels: IntArray,
        width: Int,
        selected: BooleanArray,
    ): ColorPair? {
        if (width <= 0 || pixels.size % width != 0 || selected.size != pixels.size) return null

        val histogram = IntArray(256)
        var selectedCount = 0
        var weightedTotal = 0.0
        for (index in pixels.indices) {
            if (!selected[index]) continue
            val gray = weightedGray(pixels[index])
            histogram[gray]++
            selectedCount++
            weightedTotal += gray.toDouble()
        }
        if (selectedCount < MIN_HISTOGRAM_SAMPLES) return null

        var backgroundWeight = 0
        var backgroundSum = 0.0
        var bestVariance = -1.0
        var threshold = 0

        // Source iterates thresholds 0..254 and retains the first threshold on equal variance.
        for (candidate in 0 until 255) {
            val count = histogram[candidate]
            backgroundWeight += count
            if (backgroundWeight == 0) continue

            val foregroundWeight = selectedCount - backgroundWeight
            if (foregroundWeight == 0) break

            backgroundSum += candidate.toDouble() * count.toDouble()
            val backgroundMean = backgroundSum / backgroundWeight.toDouble()
            val foregroundMean = (weightedTotal - backgroundSum) / foregroundWeight.toDouble()
            val difference = backgroundMean - foregroundMean
            val variance = backgroundWeight.toDouble() *
                foregroundWeight.toDouble() * difference * difference

            if (variance > bestVariance) {
                bestVariance = variance
                threshold = candidate
            }
        }

        val firstSums = LongArray(3)
        val secondSums = LongArray(3)
        var firstCount = 0
        var secondCount = 0

        for (index in pixels.indices) {
            if (!selected[index]) continue
            val color = pixels[index]
            if (weightedGray(color) <= threshold) {
                firstCount++
                firstSums[0] += Color.red(color).toLong()
                firstSums[1] += Color.green(color).toLong()
                firstSums[2] += Color.blue(color).toLong()
            } else {
                secondCount++
                secondSums[0] += Color.red(color).toLong()
                secondSums[1] += Color.green(color).toLong()
                secondSums[2] += Color.blue(color).toLong()
            }
        }
        if (firstCount == 0 || secondCount == 0) return null

        val firstColor = meanColor(firstSums, firstCount)
        val secondColor = meanColor(secondSums, secondCount)
        if (rgbDistance(firstColor, secondColor) < MIN_CLASS_DISTANCE) return null

        // The source computes connected-component shares over the complete binary image, not
        // just the sampled pixels in the selected mask.
        val firstClass = BooleanArray(pixels.size) { weightedGray(pixels[it]) <= threshold }
        val firstComponentShare = largestComponentShare(firstClass, width, true)
        val secondComponentShare = largestComponentShare(firstClass, width, false)

        // gac(a,b) always stores the likely lettering class first and the background class
        // second. Prefer the class whose four-connected component dominates by at least 15%;
        // otherwise accept only a class occupying at most 35% of the selected samples.
        if (
            secondComponentShare >= MIN_CONNECTED_SHARE &&
            firstComponentShare <= secondComponentShare - COMPONENT_SHARE_GAP
        ) {
            return ColorPair(firstColor, secondColor)
        }

        if (
            firstComponentShare >= MIN_CONNECTED_SHARE &&
            secondComponentShare <= firstComponentShare - COMPONENT_SHARE_GAP
        ) {
            return ColorPair(secondColor, firstColor)
        }

        val minorityLimit = selectedCount * MAX_CLASS_SHARE
        return when {
            firstCount <= minorityLimit -> ColorPair(firstColor, secondColor)
            secondCount <= minorityLimit -> ColorPair(secondColor, firstColor)
            else -> null
        }
    }

    /**
     * hac.m22094c: largest 4-connected component divided by the total pixels matching [target].
     * The connectivity check never crosses a row boundary.
     */
    private fun largestComponentShare(
        values: BooleanArray,
        width: Int,
        target: Boolean,
    ): Float {
        if (width <= 0) return 0f
        val visited = BooleanArray(values.size)
        val queue = IntArray(values.size)
        var total = 0
        var largest = 0

        for (start in values.indices) {
            if (values[start] != target || visited[start]) continue

            var head = 0
            var tail = 1
            queue[0] = start
            visited[start] = true

            while (head < tail) {
                val index = queue[head++]
                val column = index % width

                if (column > 0) {
                    tail = enqueue(values, visited, queue, tail, index - 1, target)
                }
                if (column < width - 1) {
                    tail = enqueue(values, visited, queue, tail, index + 1, target)
                }
                if (index >= width) {
                    tail = enqueue(values, visited, queue, tail, index - width, target)
                }
                if (index < values.size - width) {
                    tail = enqueue(values, visited, queue, tail, index + width, target)
                }
            }

            val componentSize = tail
            total += componentSize
            if (componentSize > largest) largest = componentSize
        }

        return if (total == 0) 0f else largest.toFloat() / total.toFloat()
    }

    private fun enqueue(
        values: BooleanArray,
        visited: BooleanArray,
        queue: IntArray,
        tail: Int,
        index: Int,
        target: Boolean,
    ): Int {
        if (visited[index] || values[index] != target) return tail
        visited[index] = true
        queue[tail] = index
        return tail + 1
    }

    private fun meanColor(sums: LongArray, count: Int): Int =
        ((sums[0] / count).toInt() shl 16) or
            ((sums[1] / count).toInt() shl 8) or
            (sums[2] / count).toInt()

    private const val MIN_HISTOGRAM_SAMPLES = 24
    private const val MIN_CLASS_DISTANCE = 120
    private const val MIN_CONNECTED_SHARE = 0.75f
    private const val COMPONENT_SHARE_GAP = 0.15f
    private const val MAX_CLASS_SHARE = 0.35f
}
