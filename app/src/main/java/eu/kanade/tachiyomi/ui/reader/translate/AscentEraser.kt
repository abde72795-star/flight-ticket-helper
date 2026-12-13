package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Local colour-propagation inpainter rebuilt from the Ascent diagnostic implementation.
 *
 * It deliberately has no model/runtime dependency. OCR geometry limits the editable zone; background
 * and ink palettes are inferred from the pixels; a four-connected flood fill distinguishes enclosed
 * lettering from the connected background; and a confidence-weighted image pyramid propagates colour
 * into the resulting mask. The source bitmap is changed only after the complete reconstruction succeeds.
 */
internal object AscentEraser {

    private const val MAX_REGION_PIXELS = 2_000_000
    private const val MAX_READ_PIXELS = 500_000
    private const val BACKGROUND_CLUSTER_DISTANCE = 40
    private const val INK_CLUSTER_DISTANCE = 110
    private const val BACKGROUND_CANDIDATE_DISTANCE = 84
    private const val ANTIALIAS_DISTANCE = 36
    private const val PALETTE_SEPARATION = 120
    private const val RESIDUAL_INK_DISTANCE = 160
    private const val MIN_BORDER_SAMPLES = 12
    private const val MAX_BACKGROUND_COLOURS = 7
    private const val MAX_CONTEXT_SAMPLES = 6_000
    private const val MAX_LOCAL_RECONSTRUCTION_PIXELS = 350_000
    private const val LOCAL_BLUR_PASSES = 3
    private const val MAX_INK_COLOURS = 3
    private const val MIN_MASK_PIXELS = 3
    private const val MAX_MASK_SHARE = 0.72f
    private const val PYRAMID_SMOOTH_PASSES = 4

    private data class ColourCluster(
        var red: Long,
        var green: Long,
        var blue: Long,
        var count: Int,
    ) {
        fun colour(): Int = Color.rgb(
            (red / count).toInt().coerceIn(0, 255),
            (green / count).toInt().coerceIn(0, 255),
            (blue / count).toInt().coerceIn(0, 255),
        )

        fun add(colour: Int) {
            red += Color.red(colour)
            green += Color.green(colour)
            blue += Color.blue(colour)
            count++
        }
    }

    internal data class PaletteColour(val colour: Int, val count: Int)

    private data class PyramidLevel(
        val width: Int,
        val height: Int,
        val colours: IntArray,
        val confidence: ByteArray,
    )

    /**
     * Attempts to remove lettering inside the original OCR geometry.
     *
     * [area] is the renderer's page-space block. [texts] and [outlines] are original OCR geometry,
     * not the fitted translation rectangles. A false result leaves [bitmap] untouched so the caller
     * can safely use its existing OpenCV fallback.
     */
    fun erase(
        bitmap: Bitmap,
        area: Rect,
        texts: List<Rect>,
        outlines: List<List<Float>>,
    ): Boolean {
        if (bitmap.isRecycled || area.width() < 3 || area.height() < 3) return false
        val bounds = Rect(area)
        if (!bounds.intersect(0, 0, bitmap.width, bitmap.height)) return false
        if (bounds.width().toLong() * bounds.height() > MAX_REGION_PIXELS) {
            logSkip(bounds, "region exceeds 2,000,000 pixels")
            return false
        }

        val scale = textScale(bounds, texts)
        // The scan-line geometry path in Ascent expands the work patch by about 1.6 text heights.
        val context = (scale * 1.6f).roundToInt().coerceIn(12, 96)
        val work = Rect(bounds).apply {
            inset(-context, -context)
            intersect(0, 0, bitmap.width, bitmap.height)
        }
        val pixelCount = work.width().toLong() * work.height()
        if (pixelCount <= 0L || pixelCount > MAX_REGION_PIXELS) {
            logSkip(bounds, "working patch exceeds the memory guard")
            return false
        }

        return runCatching {
            val width = work.width()
            val height = work.height()
            val count = width * height
            val original = readPixels(bitmap, work)
            val geometry = buildGeometryMask(work, bounds, texts, outlines)
            if (geometry.count { it } < MIN_MASK_PIXELS) {
                logSkip(bounds, "OCR geometry is empty")
                return false
            }

            // Ascent works in a bounded region around the scan-line/text geometry, not the whole page.
            val zoneRadius = (scale * 0.30f).roundToInt().coerceIn(4, 18)
            val zone = dilateMask(geometry, width, height, zoneRadius)
            val zoneCount = zone.count { it }
            if (zoneCount < MIN_MASK_PIXELS) {
                logSkip(bounds, "OCR geometry produced no usable zone")
                return false
            }

            // Sample a ring around the actual OCR geometry, not only the outside edge of its crop.
            // This avoids borrowing ink/near-letter pixels and captures the bubble's local colour field.
            val contextRadius = (scale * 1.05f).roundToInt().coerceIn(zoneRadius + 2, 48)
            val contextSamples = collectGeometryRingSamples(
                original,
                width,
                height,
                geometry,
                zone,
                contextRadius,
            )
            val borderSamples = if (contextSamples.size >= MIN_BORDER_SAMPLES) {
                contextSamples
            } else {
                collectBorderSamples(original, width, height).also { fallback ->
                    if (fallback.size < MIN_BORDER_SAMPLES) {
                        collectInteriorSamples(original, width, height, zone, fallback)
                    }
                }
            }
            val backgroundPalette = clusterColours(borderSamples, BACKGROUND_CLUSTER_DISTANCE)
                .take(MAX_BACKGROUND_COLOURS)
                .map { it.colour }

            // The Ascent helper uses an Otsu split of the sampled luminance and connectivity ratios
            // when perimeter colours alone cannot distinguish the two sides of the artwork.
            val otsuColour = estimateConnectedBackground(original, zone, width, height)
            val backgrounds = backgroundPalette.toMutableList()
            if (otsuColour != null && backgrounds.none { colourDistance(it, otsuColour) <= 36 }) {
                backgrounds.add(otsuColour)
            }
            if (backgrounds.isEmpty()) {
                logSkip(bounds, "no background palette")
                return false
            }

            // Keep palette sampling bounded; Ascent also downsamples candidate pixels to about 6,000.
            var candidateTotal = 0
            for (index in 0 until count) {
                if (zone[index] && nearestDistance(original[index], backgrounds) > BACKGROUND_CANDIDATE_DISTANCE) {
                    candidateTotal++
                }
            }
            val candidateStride = max(1, candidateTotal / 6_000)
            val candidateColours = ArrayList<Int>(min(6_000, candidateTotal))
            var candidateIndex = 0
            for (index in 0 until count) {
                if (zone[index] && nearestDistance(original[index], backgrounds) > BACKGROUND_CANDIDATE_DISTANCE) {
                    if (candidateIndex % candidateStride == 0) candidateColours.add(original[index])
                    candidateIndex++
                }
            }
            if (candidateColours.size < MIN_MASK_PIXELS) {
                logSkip(bounds, "no lettering candidates")
                return false
            }

            // Foreground colours are clustered independently: up to three dominant ink colours survive.
            val inkPalette = clusterColours(candidateColours, INK_CLUSTER_DISTANCE)
                .filter { it.count >= max(3, (candidateColours.size * 0.04f).roundToInt()) }
                .take(MAX_INK_COLOURS)
                .map { it.colour }
                .ifEmpty {
                    clusterColours(candidateColours, INK_CLUSTER_DISTANCE).take(1).map { it.colour }
                }
            if (inkPalette.isEmpty()) {
                logSkip(bounds, "no lettering colour")
                return false
            }

            val possibleInk = BooleanArray(count)
            var possibleInkCount = 0
            for (index in 0 until count) {
                if (!zone[index]) continue
                val backgroundDistance = nearestDistance(original[index], backgrounds)
                val inkDistance = nearestDistance(original[index], inkPalette)
                // Keep ink-coloured pixels that are clearly unlike the inferred background.
                if (backgroundDistance > BACKGROUND_CANDIDATE_DISTANCE &&
                    inkDistance <= PALETTE_SEPARATION &&
                    inkDistance < backgroundDistance
                ) {
                    possibleInk[index] = true
                    possibleInkCount++
                }
            }
            if (possibleInkCount == 0) {
                logSkip(bounds, "no strokes")
                return false
            }

            // Pixels connected to the patch edge or to the area outside the OCR zone are background.
            // The flood fill is four-connected, matching Ascent's edge-connectivity test.
            val connectedBackground = floodConnectedBackground(possibleInk, zone, width, height)
            val strokes = BooleanArray(count)
            var strokeCount = 0
            for (index in 0 until count) {
                if (zone[index] && possibleInk[index] && !connectedBackground[index]) {
                    strokes[index] = true
                    strokeCount++
                }
            }
            if (strokeCount == 0) {
                logSkip(bounds, "stroke candidates connect to the background")
                return false
            }

            val firstRadius = (scale * 0.10f).roundToInt().coerceIn(2, 8)
            val secondRadius = (scale * 0.06f).roundToInt().coerceIn(2, 5)
            val firstGrowth = dilateMask(strokes, width, height, firstRadius, zone)

            // Extend the mask to anti-aliased pixels that sit between the ink and background palettes.
            val antiAliased = firstGrowth.copyOf()
            for (index in 0 until count) {
                if (zone[index] && !antiAliased[index] &&
                    nearestDistance(original[index], backgrounds) > ANTIALIAS_DISTANCE &&
                    nearestDistance(original[index], inkPalette) <= RESIDUAL_INK_DISTANCE
                ) {
                    antiAliased[index] = true
                }
            }
            val secondGrowth = dilateMask(antiAliased, width, height, secondRadius, zone)
            val repairMask = dilateMask(secondGrowth, width, height, 2, zone)
            val repairCount = repairMask.count { it }
            if (repairCount < MIN_MASK_PIXELS || repairCount > zoneCount * MAX_MASK_SHARE) {
                logSkip(bounds, "repair mask is empty or too broad")
                return false
            }

            val pyramid = reconstructPyramid(original, repairMask, width, height)
            if (pyramid == null) {
                logSkip(bounds, "multiscale propagation had no trusted colour seeds")
                return false
            }
            // Preserve horizontal/vertical colour transitions from the safe pixels around the OCR mask.
            // This repairs flat white bubbles and blue-white gradients without copying an adjacent glyph edge.
            val localField = if (repairCount <= MAX_LOCAL_RECONSTRUCTION_PIXELS) {
                reconstructLocalBackground(original, pyramid, repairMask, backgrounds, width, height, scale)
            } else {
                // Large paragraph-sized masks use the multiscale fallback to keep CPU and memory bounded.
                pyramid
            }
            // Larger masks get fewer blur passes; small speech bubbles receive the full soft reconstruction.
            val blurPasses = when {
                repairCount <= 100_000 -> LOCAL_BLUR_PASSES
                repairCount <= MAX_LOCAL_RECONSTRUCTION_PIXELS -> 2
                else -> 1
            }
            val smoothed = blurReconstruction(localField, repairMask, width, height, blurPasses)
            // Feather only the outer edge inside OCR's bounded context zone, so repairs blend into artwork.
            val reconstructed = featherRepairBoundary(original, smoothed, repairMask, zone, width, height)

            // Ascent also has a post-pass for tiny residual connected specks. Keep it tightly bounded
            // to the OCR zone and only accept components matching the detected ink palette.
            repairResidualSpecks(
                original,
                reconstructed,
                zone,
                repairMask,
                inkPalette,
                backgrounds,
                width,
                height,
                scale,
            )

            // Alpha belongs to the source artwork; only the RGB colour is reconstructed.
            for (index in reconstructed.indices) {
                reconstructed[index] = (original[index] and -0x1000000) or (reconstructed[index] and 0x00FFFFFF)
            }

            // Commit atomically: no partial pixels are written when any earlier stage fails.
            bitmap.setPixels(reconstructed, 0, width, work.left, work.top, width, height)
            true
        }.onFailure { error ->
            logcat(LogPriority.WARN, error) { "Ascent Inpainter failed; OpenCV fallback will take over" }
        }.getOrDefault(false)
    }

    private fun textScale(area: Rect, texts: List<Rect>): Int {
        val heights = texts.asSequence()
            .filter { Rect.intersects(it, area) }
            .map { min(it.height(), area.height()) }
            .filter { it >= 3 }
            .sorted()
            .toList()
        return (heights.getOrNull(heights.size / 2) ?: min(area.width(), area.height()))
            .coerceIn(3, 256)
    }

    private fun readPixels(bitmap: Bitmap, area: Rect): IntArray {
        val width = area.width()
        val height = area.height()
        val result = IntArray(width * height)
        val stripHeight = max(1, MAX_READ_PIXELS / width)
        var y = 0
        while (y < height) {
            val rows = min(stripHeight, height - y)
            bitmap.getPixels(result, y * width, width, area.left, area.top + y, width, rows)
            y += rows
        }
        return result
    }

    private fun buildGeometryMask(
        work: Rect,
        requestedArea: Rect,
        texts: List<Rect>,
        outlines: List<List<Float>>,
    ): BooleanArray {
        val width = work.width()
        val height = work.height()
        val result = BooleanArray(width * height)
        val relevantOutlines = outlines.filter { polygon ->
            if (polygon.size != 8) {
                false
            } else {
                val bounds = polygonBounds(polygon)
                bounds != null && Rect.intersects(bounds, requestedArea)
            }
        }
        if (relevantOutlines.isNotEmpty()) {
            relevantOutlines.forEach { fillPolygon(result, width, height, work, it) }
        } else {
            val relevantBoxes = texts.filter { Rect.intersects(it, requestedArea) }
            if (relevantBoxes.isNotEmpty()) {
                relevantBoxes.forEach { fillRectangle(result, width, height, work, it) }
            } else {
                fillRectangle(result, width, height, work, requestedArea)
            }
        }
        return result
    }

    private fun polygonBounds(points: List<Float>): Rect? {
        if (points.size != 8) return null
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (index in 0 until 4) {
            left = min(left, points[index * 2])
            right = max(right, points[index * 2])
            top = min(top, points[index * 2 + 1])
            bottom = max(bottom, points[index * 2 + 1])
        }
        return Rect(
            floor(left).toInt(),
            floor(top).toInt(),
            ceil(right).toInt(),
            ceil(bottom).toInt(),
        )
    }

    /** Scan-line polygon fill in original page coordinates, translated into the working patch. */
    private fun fillPolygon(
        mask: BooleanArray,
        width: Int,
        height: Int,
        work: Rect,
        points: List<Float>,
    ) {
        val intersections = DoubleArray(4)
        for (y in 0 until height) {
            val scanY = work.top + y + 0.5
            var found = 0
            for (edge in 0 until 4) {
                val next = (edge + 1) % 4
                val x1 = points[edge * 2].toDouble()
                val y1 = points[edge * 2 + 1].toDouble()
                val x2 = points[next * 2].toDouble()
                val y2 = points[next * 2 + 1].toDouble()
                if ((y1 <= scanY && y2 > scanY) || (y2 <= scanY && y1 > scanY)) {
                    intersections[found++] = x1 + (scanY - y1) * (x2 - x1) / (y2 - y1)
                }
            }
            if (found < 2) continue
            intersections.sort(0, found)
            var pair = 0
            while (pair + 1 < found) {
                val left = ceil(intersections[pair] - work.left - 0.5).toInt().coerceIn(0, width)
                val right = ceil(intersections[pair + 1] - work.left - 0.5).toInt().coerceIn(0, width)
                for (x in left until right) mask[y * width + x] = true
                pair += 2
            }
        }
    }

    private fun fillRectangle(mask: BooleanArray, width: Int, height: Int, work: Rect, rect: Rect) {
        val left = (rect.left - work.left).coerceIn(0, width)
        val top = (rect.top - work.top).coerceIn(0, height)
        val right = (rect.right - work.left).coerceIn(0, width)
        val bottom = (rect.bottom - work.top).coerceIn(0, height)
        for (y in top until bottom) {
            java.util.Arrays.fill(mask, y * width + left, y * width + right, true)
        }
    }

    private fun collectBorderSamples(pixels: IntArray, width: Int, height: Int): MutableList<Int> {
        val samples = ArrayList<Int>(256)
        val stepX = max(1, width / 64)
        val stepY = max(1, height / 32)
        for (radius in 1..3) {
            val top = radius.coerceAtMost(height - 1)
            val bottom = (height - 1 - radius).coerceAtLeast(0)
            val left = radius.coerceAtMost(width - 1)
            val right = (width - 1 - radius).coerceAtLeast(0)
            for (x in 0 until width step stepX) {
                samples.add(pixels[top * width + x])
                samples.add(pixels[bottom * width + x])
            }
            for (y in 0 until height step stepY) {
                samples.add(pixels[y * width + left])
                samples.add(pixels[y * width + right])
            }
        }
        return samples
    }


    /**
     * Collects background samples from a ring surrounding OCR geometry.
     * The inner exclusion zone removes glyph edges and antialiasing; the outer limit avoids bubble borders
     * and unrelated artwork. Samples are evenly capped to keep the operation inexpensive on phones.
     */
    private fun collectGeometryRingSamples(
        pixels: IntArray,
        width: Int,
        height: Int,
        geometry: BooleanArray,
        innerZone: BooleanArray,
        outerRadius: Int,
    ): MutableList<Int> {
        val outer = dilateMask(geometry, width, height, outerRadius)
        var ringCount = 0
        for (index in outer.indices) if (outer[index] && !innerZone[index]) ringCount++
        if (ringCount == 0) return mutableListOf()

        val stride = max(1, ringCount / MAX_CONTEXT_SAMPLES)
        val samples = ArrayList<Int>(min(MAX_CONTEXT_SAMPLES, ringCount))
        var seen = 0
        for (index in outer.indices) {
            if (!outer[index] || innerZone[index]) continue
            if (seen % stride == 0) samples.add(pixels[index])
            seen++
        }
        return samples
    }

    private fun collectInteriorSamples(
        pixels: IntArray,
        width: Int,
        height: Int,
        zone: BooleanArray,
        output: MutableList<Int>,
    ) {
        output.clear()
        val stepX = max(1, width / 40)
        val stepY = max(1, height / 40)
        for (y in stepY / 2 until height step stepY) {
            for (x in stepX / 2 until width step stepX) {
                val index = y * width + x
                if (!zone[index]) output.add(pixels[index])
            }
        }
    }

    internal fun clusterColours(colours: List<Int>, tolerance: Int): List<PaletteColour> {
        if (colours.isEmpty()) return emptyList()
        val clusters = ArrayList<ColourCluster>()
        for (colour in colours) {
            var best: ColourCluster? = null
            var bestDistance = Int.MAX_VALUE
            for (cluster in clusters) {
                val distance = colourDistance(colour, cluster.colour())
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = cluster
                }
            }
            if (best == null || bestDistance > tolerance) {
                clusters.add(
                    ColourCluster(
                        Color.red(colour).toLong(),
                        Color.green(colour).toLong(),
                        Color.blue(colour).toLong(),
                        1,
                    ),
                )
            } else {
                best.add(colour)
            }
        }
        return clusters
            .map { PaletteColour(it.colour(), it.count) }
            .sortedByDescending { it.count }
    }

    internal fun colourDistance(first: Int, second: Int): Int =
        abs(Color.red(first) - Color.red(second)) +
            abs(Color.green(first) - Color.green(second)) +
            abs(Color.blue(first) - Color.blue(second))

    private fun nearestDistance(colour: Int, palette: List<Int>): Int {
        var best = Int.MAX_VALUE
        for (candidate in palette) best = min(best, colourDistance(colour, candidate))
        return best
    }

    private fun estimateConnectedBackground(
        pixels: IntArray,
        zone: BooleanArray,
        width: Int,
        height: Int,
    ): Int? {
        val histogram = IntArray(256)
        var total = 0
        for (index in pixels.indices) {
            if (zone[index]) {
                histogram[luminance(pixels[index])]++
                total++
            }
        }
        if (total < 24) return null
        val threshold = otsuThreshold(histogram)
        if (threshold < 0) return null

        val low = BooleanArray(pixels.size)
        val high = BooleanArray(pixels.size)
        var lowRed = 0L
        var lowGreen = 0L
        var lowBlue = 0L
        var highRed = 0L
        var highGreen = 0L
        var highBlue = 0L
        var lowCount = 0
        var highCount = 0
        for (index in pixels.indices) {
            if (!zone[index]) continue
            val colour = pixels[index]
            if (luminance(colour) <= threshold) {
                low[index] = true
                lowRed += Color.red(colour)
                lowGreen += Color.green(colour)
                lowBlue += Color.blue(colour)
                lowCount++
            } else {
                high[index] = true
                highRed += Color.red(colour)
                highGreen += Color.green(colour)
                highBlue += Color.blue(colour)
                highCount++
            }
        }
        if (lowCount == 0 || highCount == 0) return null
        val lowColour = Color.rgb(
            (lowRed / lowCount).toInt(),
            (lowGreen / lowCount).toInt(),
            (lowBlue / lowCount).toInt(),
        )
        val highColour = Color.rgb(
            (highRed / highCount).toInt(),
            (highGreen / highCount).toInt(),
            (highBlue / highCount).toInt(),
        )
        if (colourDistance(lowColour, highColour) < PALETTE_SEPARATION) return null
        val lowConnectivity = largestComponentRatio(low, width, height)
        val highConnectivity = largestComponentRatio(high, width, height)

        return when {
            highCount > lowCount * 1.5f -> highColour
            lowCount > highCount * 1.5f -> lowColour
            highConnectivity >= 0.75f && highConnectivity > lowConnectivity - 0.15f -> highColour
            lowConnectivity >= 0.75f && lowConnectivity > highConnectivity - 0.15f -> lowColour
            highConnectivity > lowConnectivity + 0.15f -> highColour
            lowConnectivity > highConnectivity + 0.15f -> lowColour
            else -> null
        }
    }

    private fun luminance(colour: Int): Int =
        (Color.red(colour) * 299 + Color.green(colour) * 587 + Color.blue(colour) * 114) / 1000

    internal fun otsuThreshold(histogram: IntArray): Int {
        if (histogram.size != 256) return -1
        val total = histogram.sum()
        if (total < 2) return -1
        var weightedTotal = 0.0
        for (value in 0..255) weightedTotal += value.toDouble() * histogram[value]
        var backgroundWeight = 0
        var backgroundSum = 0.0
        var bestVariance = -1.0
        var threshold = -1
        for (value in 0 until 255) {
            backgroundWeight += histogram[value]
            if (backgroundWeight == 0) continue
            val foregroundWeight = total - backgroundWeight
            if (foregroundWeight == 0) break
            backgroundSum += value.toDouble() * histogram[value]
            val backgroundMean = backgroundSum / backgroundWeight
            val foregroundMean = (weightedTotal - backgroundSum) / foregroundWeight
            val difference = backgroundMean - foregroundMean
            val variance = backgroundWeight.toDouble() * foregroundWeight * difference * difference
            if (variance > bestVariance) {
                bestVariance = variance
                threshold = value
            }
        }
        return threshold
    }

    private fun largestComponentRatio(mask: BooleanArray, width: Int, height: Int): Float {
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var total = 0
        var largest = 0
        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                total++
                if (x > 0) tail = enqueue(mask, visited, queue, tail, index - 1)
                if (x + 1 < width) tail = enqueue(mask, visited, queue, tail, index + 1)
                if (y > 0) tail = enqueue(mask, visited, queue, tail, index - width)
                if (y + 1 < height) tail = enqueue(mask, visited, queue, tail, index + width)
            }
            largest = max(largest, tail)
        }
        return if (total == 0) 0f else largest.toFloat() / total
    }

    private fun enqueue(
        mask: BooleanArray,
        visited: BooleanArray,
        queue: IntArray,
        tail: Int,
        index: Int,
    ): Int {
        if (!mask[index] || visited[index]) return tail
        visited[index] = true
        queue[tail] = index
        return tail + 1
    }

    private fun floodConnectedBackground(
        possibleInk: BooleanArray,
        zone: BooleanArray,
        width: Int,
        height: Int,
    ): BooleanArray {
        val connected = BooleanArray(possibleInk.size)
        val queue = IntArray(possibleInk.size)
        var head = 0
        var tail = 0

        fun seed(index: Int) {
            if (!possibleInk[index] && !connected[index]) {
                connected[index] = true
                queue[tail++] = index
            }
        }

        for (x in 0 until width) {
            seed(x)
            seed((height - 1) * width + x)
        }
        for (y in 0 until height) {
            seed(y * width)
            seed(y * width + width - 1)
        }
        // All pixels outside the OCR zone are known background/context seeds.
        for (index in zone.indices) if (!zone[index]) seed(index)

        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            if (x > 0) tail = floodEnqueue(possibleInk, connected, queue, tail, index - 1)
            if (x + 1 < width) tail = floodEnqueue(possibleInk, connected, queue, tail, index + 1)
            if (y > 0) tail = floodEnqueue(possibleInk, connected, queue, tail, index - width)
            if (y + 1 < height) tail = floodEnqueue(possibleInk, connected, queue, tail, index + width)
        }
        return connected
    }

    private fun floodEnqueue(
        possibleInk: BooleanArray,
        connected: BooleanArray,
        queue: IntArray,
        tail: Int,
        index: Int,
    ): Int {
        if (possibleInk[index] || connected[index]) return tail
        connected[index] = true
        queue[tail] = index
        return tail + 1
    }

    /** Horizontal then vertical dilation, constrained by the supplied geometry mask when present. */
    internal fun dilateMask(
        source: BooleanArray,
        width: Int,
        height: Int,
        radius: Int,
        allowed: BooleanArray? = null,
    ): BooleanArray {
        require(source.size == width * height)
        require(allowed == null || allowed.size == source.size)
        if (radius <= 0) return source.copyOf()
        val horizontal = BooleanArray(source.size)
        val result = BooleanArray(source.size)
        for (y in 0 until height) {
            val row = y * width
            var active = 0
            for (initial in 0..min(radius, width - 1)) if (source[row + initial]) active++
            for (x in 0 until width) {
                if (x > 0) {
                    val add = x + radius
                    val remove = x - radius - 1
                    if (add < width && source[row + add]) active++
                    if (remove >= 0 && source[row + remove]) active--
                }
                horizontal[row + x] = active > 0
            }
        }
        for (x in 0 until width) {
            var active = 0
            for (initial in 0..min(radius, height - 1)) if (horizontal[initial * width + x]) active++
            for (y in 0 until height) {
                if (y > 0) {
                    val add = y + radius
                    val remove = y - radius - 1
                    if (add < height && horizontal[add * width + x]) active++
                    if (remove >= 0 && horizontal[remove * width + x]) active--
                }
                val index = y * width + x
                result[index] = active > 0 && (allowed == null || allowed[index])
            }
        }
        return result
    }

    private fun reconstructPyramid(
        original: IntArray,
        repairMask: BooleanArray,
        width: Int,
        height: Int,
    ): IntArray? {
        val firstConfidence = ByteArray(original.size)
        for (index in original.indices) {
            if (!repairMask[index]) firstConfidence[index] = 0xFF.toByte()
        }
        val levels = ArrayList<PyramidLevel>()
        levels.add(PyramidLevel(width, height, original.copyOf(), firstConfidence))
        while (levels.last().width > 1 || levels.last().height > 1) {
            levels.add(downsample(levels.last()))
        }

        // Coarse-to-fine weighted bilinear propagation fills unknown pixels from progressively
        // finer trusted neighbours, as in Ascent's image pyramid.
        for (levelIndex in levels.size - 2 downTo 0) {
            val fine = levels[levelIndex]
            val coarse = levels[levelIndex + 1]
            for (y in 0 until fine.height) {
                val cy = (y + 0.5f) * 0.5f - 0.5f
                for (x in 0 until fine.width) {
                    val index = y * fine.width + x
                    if ((fine.confidence[index].toInt() and 0xFF) == 0xFF) continue
                    val sample = interpolate(coarse, (x + 0.5f) * 0.5f - 0.5f, cy)
                    if (sample.second > 0f) {
                        fine.colours[index] = sample.first
                        fine.confidence[index] = 0xFF.toByte()
                    }
                }
            }
            if (levelIndex == 0) smoothRepair(fine, repairMask, PYRAMID_SMOOTH_PASSES)
        }
        val output = levels.first()
        if (repairMask.indices.any { repairMask[it] && (output.confidence[it].toInt() and 0xFF) == 0 }) {
            return null
        }
        return output.colours
    }

    private fun downsample(source: PyramidLevel): PyramidLevel {
        val width = max(1, (source.width + 1) / 2)
        val height = max(1, (source.height + 1) / 2)
        val colours = IntArray(width * height)
        val confidence = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var red = 0L
                var green = 0L
                var blue = 0L
                var weight = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val sx = x * 2 + dx
                    val sy = y * 2 + dy
                    if (sx >= source.width || sy >= source.height) continue
                    val index = sy * source.width + sx
                    val w = source.confidence[index].toInt() and 0xFF
                    if (w == 0) continue
                    val colour = source.colours[index]
                    red += Color.red(colour).toLong() * w
                    green += Color.green(colour).toLong() * w
                    blue += Color.blue(colour).toLong() * w
                    weight += w
                }
                val target = y * width + x
                if (weight > 0) {
                    colours[target] = Color.rgb(
                        (red / weight).toInt(),
                        (green / weight).toInt(),
                        (blue / weight).toInt(),
                    )
                    confidence[target] = min(255, weight / 4).toByte()
                }
            }
        }
        return PyramidLevel(width, height, colours, confidence)
    }

    /** Returns a packed colour and its interpolated confidence. */
    private fun interpolate(level: PyramidLevel, x: Float, y: Float): Pair<Int, Float> {
        val px = x.coerceIn(0f, (level.width - 1).toFloat())
        val py = y.coerceIn(0f, (level.height - 1).toFloat())
        val x0 = floor(px).toInt()
        val y0 = floor(py).toInt()
        val x1 = min(level.width - 1, x0 + 1)
        val y1 = min(level.height - 1, y0 + 1)
        val fx = px - x0
        val fy = py - y0
        val indices = intArrayOf(
            y0 * level.width + x0,
            y0 * level.width + x1,
            y1 * level.width + x0,
            y1 * level.width + x1,
        )
        val weights = floatArrayOf(
            (1f - fx) * (1f - fy),
            fx * (1f - fy),
            (1f - fx) * fy,
            fx * fy,
        )
        var total = 0f
        var red = 0f
        var green = 0f
        var blue = 0f
        for (slot in indices.indices) {
            val confidence = (level.confidence[indices[slot]].toInt() and 0xFF) / 255f
            val weight = weights[slot] * confidence
            if (weight <= 0f) continue
            val colour = level.colours[indices[slot]]
            red += Color.red(colour) * weight
            green += Color.green(colour) * weight
            blue += Color.blue(colour) * weight
            total += weight
        }
        if (total <= 0f) return Color.BLACK to 0f
        return Color.rgb(
            (red / total).roundToInt().coerceIn(0, 255),
            (green / total).roundToInt().coerceIn(0, 255),
            (blue / total).roundToInt().coerceIn(0, 255),
        ) to total.coerceIn(0f, 1f)
    }

    private fun smoothRepair(level: PyramidLevel, repairMask: BooleanArray, passes: Int) {
        val width = level.width
        val height = level.height
        repeat(passes) {
            val next = level.colours.copyOf()
            for (index in repairMask.indices) {
                if (!repairMask[index]) continue
                val x = index % width
                val y = index / width
                var red = 0
                var green = 0
                var blue = 0
                var neighbours = 0
                fun add(neighbour: Int) {
                    if ((level.confidence[neighbour].toInt() and 0xFF) == 0) return
                    val colour = level.colours[neighbour]
                    red += Color.red(colour)
                    green += Color.green(colour)
                    blue += Color.blue(colour)
                    neighbours++
                }
                if (x > 0) add(index - 1)
                if (x + 1 < width) add(index + 1)
                if (y > 0) add(index - width)
                if (y + 1 < height) add(index + width)
                if (neighbours > 0) {
                    val current = level.colours[index]
                    val average = Color.rgb(red / neighbours, green / neighbours, blue / neighbours)
                    // A restrained neighbour pass smooths seams without flattening the full patch.
                    next[index] = mixColour(current, average, 0.25f)
                }
            }
            for (index in repairMask.indices) if (repairMask[index]) level.colours[index] = next[index]
        }
    }


    /**
     * Reconstructs masked pixels from opposing samples outside the glyph mask.
     *
     * Four directional rays estimate the local colour field. Opposing samples are interpolated by
     * their distances, which retains horizontal and vertical gradients (for example blue fading to white).
     * The multiscale pyramid is the fallback where a side is clipped or no clean sample exists.
     */
    internal fun reconstructLocalBackground(
        original: IntArray,
        pyramid: IntArray,
        repairMask: BooleanArray,
        backgroundPalette: List<Int>,
        width: Int,
        height: Int,
        textScale: Int,
    ): IntArray {
        require(original.size == width * height)
        require(pyramid.size == original.size)
        require(repairMask.size == original.size)
        require(backgroundPalette.isNotEmpty())

        // The pyramid output is private to this render pass, so refine it in place and avoid
        // allocating another full-size ARGB buffer on memory-constrained phones.
        val output = pyramid
        val minimumGap = (textScale * 0.12f).roundToInt().coerceIn(2, 6)
        val maximumSearch = (textScale * 1.0f).roundToInt().coerceIn(10, 28)

        for (index in repairMask.indices) {
            if (!repairMask[index]) continue
            val x = index % width
            val y = index / width
            val left = sampleRay(original, repairMask, backgroundPalette, width, height, x, y, -1, 0, minimumGap, maximumSearch)
            val right = sampleRay(original, repairMask, backgroundPalette, width, height, x, y, 1, 0, minimumGap, maximumSearch)
            val up = sampleRay(original, repairMask, backgroundPalette, width, height, x, y, 0, -1, minimumGap, maximumSearch)
            val down = sampleRay(original, repairMask, backgroundPalette, width, height, x, y, 0, 1, minimumGap, maximumSearch)

            val horizontal = interpolateSamples(left, right)
            val vertical = interpolateSamples(up, down)
            val local = when {
                horizontal != null && vertical != null -> mixColour(horizontal, vertical, 0.5f)
                horizontal != null -> horizontal
                vertical != null -> vertical
                else -> null
            } ?: continue

            val support = (if (left != NO_SAMPLE) 1 else 0) +
                (if (right != NO_SAMPLE) 1 else 0) +
                (if (up != NO_SAMPLE) 1 else 0) +
                (if (down != NO_SAMPLE) 1 else 0)
            val localWeight = when (support) {
                4 -> 0.88f
                3 -> 0.84f
                2 -> 0.78f
                else -> 0.62f
            }
            output[index] = mixColour(pyramid[index], local, localWeight)
        }
        return output
    }

    /** A packed directional sample: distance in the high 32 bits, ARGB in the low 32 bits. */
    private const val NO_SAMPLE = 0L

    private fun sampleRay(
        pixels: IntArray,
        repairMask: BooleanArray,
        backgroundPalette: List<Int>,
        width: Int,
        height: Int,
        startX: Int,
        startY: Int,
        directionX: Int,
        directionY: Int,
        minimumGap: Int,
        maximumSearch: Int,
    ): Long {
        val tangentX = -directionY
        val tangentY = directionX
        for (distance in minimumGap..maximumSearch) {
            val x = startX + directionX * distance
            val y = startY + directionY * distance
            if (x !in 0 until width || y !in 0 until height) return NO_SAMPLE
            val centreIndex = y * width + x
            if (repairMask[centreIndex]) continue

            // The centre sample has double weight; two tangent samples suppress isolated dots/halftone specks.
            val centre = pixels[centreIndex]
            // Ignore nearby ink or border pixels even if they fall just outside the OCR dilation.
            if (nearestDistance(centre, backgroundPalette) > 170) continue
            var red = Color.red(centre) * 2
            var green = Color.green(centre) * 2
            var blue = Color.blue(centre) * 2
            var totalWeight = 2
            for (side in -1..1 step 2) {
                val sx = x + tangentX * side
                val sy = y + tangentY * side
                if (sx !in 0 until width || sy !in 0 until height) continue
                val sideIndex = sy * width + sx
                if (repairMask[sideIndex]) continue
                val colour = pixels[sideIndex]
                if (nearestDistance(colour, backgroundPalette) > 190) continue
                red += Color.red(colour)
                green += Color.green(colour)
                blue += Color.blue(colour)
                totalWeight++
            }
            val sampled = Color.rgb(red / totalWeight, green / totalWeight, blue / totalWeight)
            return (distance.toLong() shl 32) or (sampled.toLong() and 0xFFFFFFFFL)
        }
        return NO_SAMPLE
    }

    private fun interpolateSamples(first: Long, second: Long): Int? {
        if (first == NO_SAMPLE && second == NO_SAMPLE) return null
        if (first == NO_SAMPLE) return second.toInt()
        if (second == NO_SAMPLE) return first.toInt()
        val firstDistance = (first ushr 32).toInt().coerceAtLeast(1)
        val secondDistance = (second ushr 32).toInt().coerceAtLeast(1)
        val fraction = firstDistance.toFloat() / (firstDistance + secondDistance)
        return mixColour(first.toInt(), second.toInt(), fraction)
    }

    /**
     * Applies a short Gaussian-like blur only inside the repair mask.
     * Interior pixels receive a stronger blend; the outer mask row is left nearly sharp to protect edges.
     */
    internal fun blurReconstruction(
        source: IntArray,
        repairMask: BooleanArray,
        width: Int,
        height: Int,
        passes: Int,
    ): IntArray {
        require(source.size == width * height)
        require(repairMask.size == source.size)
        var current = source
        var next = source.copyOf()
        val weights = intArrayOf(1, 2, 3, 2, 1)

        repeat(passes.coerceIn(0, 5)) {
            // Pixels outside the mask remain unchanged in both buffers.
            for (index in repairMask.indices) {
                if (!repairMask[index]) continue
                val x = index % width
                val y = index / width
                var red = 0L
                var green = 0L
                var blue = 0L
                var total = 0L
                var edge = false
                for (dy in -2..2) {
                    val ny = y + dy
                    if (ny !in 0 until height) {
                        edge = true
                        continue
                    }
                    for (dx in -2..2) {
                        val nx = x + dx
                        if (nx !in 0 until width) {
                            edge = true
                            continue
                        }
                        val neighbour = ny * width + nx
                        if (!repairMask[neighbour]) {
                            edge = true
                            continue
                        }
                        val weight = (weights[dx + 2] * weights[dy + 2]).toLong()
                        val colour = current[neighbour]
                        red += Color.red(colour).toLong() * weight
                        green += Color.green(colour).toLong() * weight
                        blue += Color.blue(colour).toLong() * weight
                        total += weight
                    }
                }
                if (total == 0L) continue
                val blurred = Color.rgb(
                    (red / total).toInt(),
                    (green / total).toInt(),
                    (blue / total).toInt(),
                )
                val amount = if (edge) 0.16f else 0.34f
                next[index] = mixColour(current[index], blurred, amount)
            }
            val previous = current
            current = next
            next = previous
        }
        return current
    }

    /**
     * Fades reconstructed pixels into nearby unmasked artwork over two pixels, constrained to OCR's zone.
     * The blend is intentionally small: it softens a seam without repainting a bubble outline or nearby ink.
     */
    private fun featherRepairBoundary(
        original: IntArray,
        reconstructed: IntArray,
        repairMask: BooleanArray,
        allowed: BooleanArray,
        width: Int,
        height: Int,
    ): IntArray {
        val expanded = dilateMask(repairMask, width, height, 2, allowed)
        // Outside-mask pixels only read from the immutable repair mask, so writing this buffer
        // in place is safe and avoids a second page-patch allocation.
        val output = reconstructed
        for (index in expanded.indices) {
            if (!expanded[index] || repairMask[index]) continue
            val x = index % width
            val y = index / width
            var red = 0L
            var green = 0L
            var blue = 0L
            var total = 0L
            var nearestDistance = 3
            for (dy in -2..2) for (dx in -2..2) {
                val nx = x + dx
                val ny = y + dy
                if (nx !in 0 until width || ny !in 0 until height) continue
                val neighbour = ny * width + nx
                if (!repairMask[neighbour]) continue
                val distance = max(abs(dx), abs(dy))
                if (distance > 2) continue
                nearestDistance = min(nearestDistance, distance)
                val weight = (3 - distance).toLong()
                val colour = reconstructed[neighbour]
                red += Color.red(colour).toLong() * weight
                green += Color.green(colour).toLong() * weight
                blue += Color.blue(colour).toLong() * weight
                total += weight
            }
            if (total == 0L) continue
            val local = Color.rgb(
                (red / total).toInt(),
                (green / total).toInt(),
                (blue / total).toInt(),
            )
            val amount = if (nearestDistance <= 1) 0.18f else 0.08f
            output[index] = mixColour(original[index], local, amount)
        }
        return output
    }

    private fun mixColour(first: Int, second: Int, amount: Float): Int = Color.rgb(
        (Color.red(first) * (1f - amount) + Color.red(second) * amount).roundToInt(),
        (Color.green(first) * (1f - amount) + Color.green(second) * amount).roundToInt(),
        (Color.blue(first) * (1f - amount) + Color.blue(second) * amount).roundToInt(),
    )

    private fun repairResidualSpecks(
        original: IntArray,
        output: IntArray,
        zone: BooleanArray,
        repairMask: BooleanArray,
        inkPalette: List<Int>,
        backgroundPalette: List<Int>,
        width: Int,
        height: Int,
        scale: Int,
    ) {
        val candidates = BooleanArray(original.size)
        for (index in original.indices) {
            if (zone[index] && !repairMask[index] &&
                nearestDistance(original[index], inkPalette) <= PALETTE_SEPARATION &&
                nearestDistance(original[index], backgroundPalette) > BACKGROUND_CANDIDATE_DISTANCE
            ) {
                candidates[index] = true
            }
        }
        val visited = BooleanArray(original.size)
        val queue = IntArray(original.size)
        val member = BooleanArray(original.size)
        val maxSpeck = (scale / 3).coerceIn(2, 12)
        for (start in candidates.indices) {
            if (!candidates[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                if (x > 0) tail = componentEnqueue(candidates, visited, queue, tail, index - 1)
                if (x + 1 < width) tail = componentEnqueue(candidates, visited, queue, tail, index + 1)
                if (y > 0) tail = componentEnqueue(candidates, visited, queue, tail, index - width)
                if (y + 1 < height) tail = componentEnqueue(candidates, visited, queue, tail, index + width)
            }
            if (tail > maxSpeck || tail == 0) continue
            val component = queue.copyOfRange(0, tail)
            component.forEach { member[it] = true }
            var red = 0
            var green = 0
            var blue = 0
            var samples = 0
            for (index in component) {
                val x = index % width
                val y = index / width
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val neighbour = ny * width + nx
                    if (member[neighbour]) continue
                    val colour = output[neighbour]
                    red += Color.red(colour)
                    green += Color.green(colour)
                    blue += Color.blue(colour)
                    samples++
                }
            }
            if (samples > 0) {
                val fill = Color.rgb(red / samples, green / samples, blue / samples)
                component.forEach { output[it] = (output[it] and -0x1000000) or (fill and 0x00FFFFFF) }
            }
            component.forEach { member[it] = false }
        }
    }

    private fun componentEnqueue(
        candidates: BooleanArray,
        visited: BooleanArray,
        queue: IntArray,
        tail: Int,
        index: Int,
    ): Int {
        if (!candidates[index] || visited[index]) return tail
        visited[index] = true
        queue[tail] = index
        return tail + 1
    }

    private fun logSkip(area: Rect, reason: String) {
        logcat(LogPriority.DEBUG) { "Ascent Inpainter skipped " + area.toShortString() + ": " + reason }
    }
}
// KMK <--
