package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Faithful Kotlin implementation of gbc.m21274f and its pixel-restoration pipeline.
 *
 * This is deliberately a bitmap primitive. CSB remains responsible for constructing the
 * qrb/ebc/srb predicates from each original zrb region and for invoking this function before
 * drawing text. No neural inpainting or generic image library is substituted.
 */
internal object AscentGbcBackgroundRestorer {

    data class Request(
        val bitmap: Bitmap,
        val area: Rect,
        val lineScale: Int,
        val regionFilter: AscentGbcRegionFilter?,
        val sampleFilter: AscentGbcRegionFilter,
        val secondarySampleFilter: AscentGbcRegionFilter?,
        val overrideBackground: Int? = null,
        /**
         * The CSB call site must select this explicitly from its original gbc.f default mask:
         * 1.0f when bit 0x80 is set, 0.55f for the per-rectangle fallback call.
         */
        val maximumStrokeShare: Float,
    )

    private data class PaletteEntry(
        val color: Int,
        val count: Int,
    )

    private data class PyramidLevel(
        val width: Int,
        val height: Int,
        val red: FloatArray,
        val green: FloatArray,
        val blue: FloatArray,
        val coverage: FloatArray,
    )

    /**
     * Returns the number of source repair-mask pixels written, or zero when source safety checks
     * reject the repair. Pixels are only changed after the complete push-pull reconstruction
     * succeeds.
     */
    fun restore(request: Request): Int {
        val bitmap = request.bitmap
        if (bitmap.isRecycled || request.maximumStrokeShare !in 0f..1f) return 0

        val bounds = Rect(request.area)
        if (!bounds.intersect(0, 0, bitmap.width, bitmap.height)) return 0

        val width = bounds.width()
        val height = bounds.height()
        if (width < 2 || height < 2) return 0

        val areaLong = width.toLong() * height.toLong()
        if (areaLong > MAX_REGION_PIXELS) return 0
        val area = areaLong.toInt()

        val pixels = readPixels(bitmap, bounds, width, height)
        val allowed = BooleanArray(area)
        val letteringZone = BooleanArray(area)

        for (y in 0 until height) {
            val pageY = bounds.top + y
            val offset = y * width
            for (x in 0 until width) {
                val pageX = bounds.left + x
                val index = offset + x
                val inRegion = request.regionFilter?.allows(pageX, pageY) ?: true
                allowed[index] = inRegion
                // gbc.f stores qrb.a(x,y) in zArr1 and only invokes ebc.a(x,y)
                // when that result is true; zArr2 is therefore qrb(x,y) && ebc(x,y).
                letteringZone[index] = inRegion && request.sampleFilter.allows(pageX, pageY)
            }
        }

        val backgrounds = findBackgroundPalette(
            bitmap = bitmap,
            bounds = bounds,
            pixels = pixels,
            width = width,
            height = height,
            letteringZone = letteringZone,
            ebc = request.sampleFilter,
            secondaryFilter = request.secondarySampleFilter,
            overrideColor = request.overrideBackground,
        ) ?: return 0

        val candidateThreshold = if (request.overrideBackground != null) {
            OVERRIDE_BACKGROUND_DISTANCE
        } else {
            BACKGROUND_DISTANCE
        }

        val candidateIndexes = sourceCandidateIndexes(
            pixels = pixels,
            letteringZone = letteringZone,
            backgroundColors = backgrounds.map(PaletteEntry::color).toIntArray(),
            minimumBackgroundDistance = candidateThreshold,
        )
        if (candidateIndexes.isEmpty()) return 0

        val candidateStep = max(1, candidateIndexes.size / MAX_COLOR_SAMPLES)
        val candidateColors = ArrayList<Int>((candidateIndexes.size / candidateStep) + 1)
        var candidatePosition = 0
        while (candidatePosition < candidateIndexes.size) {
            candidateColors += pixels[candidateIndexes[candidatePosition]]
            candidatePosition += candidateStep
        }

        val letterPalette = AscentGbcMaskOps.clusterColors(
            candidateColors,
            COLOR_CLUSTER_DISTANCE,
        ).asSequence()
            .filter { it.count >= max(MIN_LETTER_CLUSTER_SAMPLES, (candidateColors.size * LETTER_CLUSTER_SHARE).toInt()) }
            .take(MAX_LETTER_COLORS)
            .map { PaletteEntry(it.color, it.count) }
            .toList()
        if (letterPalette.isEmpty()) return 0

        val letterColors = letterPalette.map(PaletteEntry::color).toIntArray()
        val backgroundColors = backgrounds.map(PaletteEntry::color).toIntArray()
        val strokes = BooleanArray(area)
        var strokeCount = 0
        for (index in candidateIndexes) {
            if (isSourceLetterStrokeCandidate(pixels[index], letterColors, backgroundColors)) {
                strokes[index] = true
                strokeCount++
            }
        }
        if (strokeCount == 0) return 0

        val letteringSamples = letteringZone.count { it }
        if (
            request.maximumStrokeShare < 1f &&
            strokeCount > letteringSamples * request.maximumStrokeShare
        ) {
            return 0
        }

        val exterior = floodExterior(strokes, letteringZone, width, height)
        applySourceEnclosedInteriorFill(
            strokes = strokes,
            letteringZone = letteringZone,
            exterior = exterior,
            maximumEnclosedShare = ENCLOSED_LETTERING_LIMIT,
        )

        val scale = request.lineScale
        val firstRadius = (scale * FIRST_DILATION_FACTOR).toInt().coerceIn(FIRST_DILATION_MIN, FIRST_DILATION_MAX)
        val firstDilated = AscentGbcMaskOps.dilateWithinMask(
            seeds = strokes,
            allowed = letteringZone,
            width = width,
            height = height,
            radius = firstRadius,
        )

        for (index in 0 until area) {
            if (
                shouldAddSourceAntialiasStroke(
                    inFirstDilation = firstDilated[index],
                    alreadyStroke = strokes[index],
                    backgroundDistance = nearestDistance(pixels[index], backgrounds),
                )
            ) {
                strokes[index] = true
            }
        }

        val secondRadius = (scale * SECOND_DILATION_FACTOR).toInt()
            .coerceIn(SECOND_DILATION_MIN, SECOND_DILATION_MAX)
        val innerDilation = AscentGbcMaskOps.dilateWithinMask(
            seeds = strokes,
            allowed = letteringZone,
            width = width,
            height = height,
            radius = secondRadius,
        )
        val outerDilation = AscentGbcMaskOps.dilateWithinMask(
            seeds = innerDilation,
            allowed = allowed,
            width = width,
            height = height,
            radius = SECOND_DILATION_MIN,
        )

        val restorationMask = BooleanArray(area)
        var restorationCount = 0
        for (index in 0 until area) {
            val toLetter = nearestDistance(pixels[index], letterPalette)
            val toBackground = nearestDistance(pixels[index], backgrounds)
            if (
                isSourceBackgroundRepairPixel(
                    inRegion = allowed[index],
                    inOuterDilation = outerDilation[index],
                    letterDistance = toLetter,
                    backgroundDistance = toBackground,
                )
            ) {
                restorationMask[index] = true
                restorationCount++
            }
        }
        if (restorationCount == 0) return 0

        val reconstructed = pushPull(pixels, restorationMask, width, height)
        smoothReconstruction(
            red = reconstructed.red,
            green = reconstructed.green,
            blue = reconstructed.blue,
            smoothMask = innerDilation,
            neighborMask = allowed,
            width = width,
            height = height,
        )

        val resultPixels = pixels.copyOf()
        var written = 0
        for (index in 0 until area) {
            if (!innerDilation[index]) continue
            val original = pixels[index]
            resultPixels[index] = Color.argb(
                Color.alpha(original),
                reconstructed.red[index].toInt().coerceIn(0, 255),
                reconstructed.green[index].toInt().coerceIn(0, 255),
                reconstructed.blue[index].toInt().coerceIn(0, 255),
            )
            written++
        }
        if (written == 0) return 0

        writePixels(bitmap, bounds, resultPixels, width, height)
        return written
    }

    /**
     * Counts the source's still-unfilled enclosed pixels: inside zArr2, not reached by the
     * exterior flood fill, and not already part of the stroke mask.
     */
    internal fun sourceEnclosedLetterPixelCount(
        strokes: BooleanArray,
        letteringZone: BooleanArray,
        exterior: BooleanArray,
    ): Int {
        require(strokes.size == letteringZone.size && letteringZone.size == exterior.size)
        var count = 0
        for (index in strokes.indices) {
            // The queue marks exterior-reachable pixels. The source count is the inverse:
            // unfilled, non-exterior pixels still enclosed inside zArr2.
            if (letteringZone[index] && !exterior[index] && !strokes[index]) count++
        }
        return count
    }

    /**
     * Source enclosed-area repair: when the enclosed unfilled share is at most 50%,
     * mark every non-exterior pixel inside the lettering zone as a stroke.
     */
    internal fun applySourceEnclosedInteriorFill(
        strokes: BooleanArray,
        letteringZone: BooleanArray,
        exterior: BooleanArray,
        maximumEnclosedShare: Float,
    ): Int {
        val enclosed = sourceEnclosedLetterPixelCount(strokes, letteringZone, exterior)
        val samples = letteringZone.count { it }
        if (enclosed > 0 && enclosed <= samples * maximumEnclosedShare) {
            for (index in strokes.indices) {
                if (letteringZone[index] && !exterior[index]) strokes[index] = true
            }
        }
        return enclosed
    }

    /**
     * Source gbc.f builds the push-pull repair mask only where QRB is true and the
     * second (outer) dilation covers the pixel. Inside that intersection, pixels are
     * repair targets when they are not classified as a letter stroke.
     */
    internal fun isSourceBackgroundRepairPixel(
        inRegion: Boolean,
        inOuterDilation: Boolean,
        letterDistance: Int,
        backgroundDistance: Int,
    ): Boolean =
        inRegion &&
            inOuterDilation &&
            (letterDistance > LETTER_DISTANCE || letterDistance >= backgroundDistance)

    /**
     * The source only expands the original stroke mask inside the first dilation result,
     * and only when its background colour remains farther than 36 RGB-Manhattan units.
     */
    internal fun shouldAddSourceAntialiasStroke(
        inFirstDilation: Boolean,
        alreadyStroke: Boolean,
        backgroundDistance: Int,
    ): Boolean = inFirstDilation && !alreadyStroke &&
        backgroundDistance > ANTIALIAS_BACKGROUND_DISTANCE

    /**
     * Source gbc.f candidate selection: a pixel must be inside zArr2, where
     * zArr2 = qrb(x,y) && ebc(x,y). The source then requires its RGB distance from
     * the selected background palette to be strictly greater than 45 (override)
     * or 84 (ordinary background).
     */
    internal fun sourceCandidateIndexes(
        pixels: IntArray,
        letteringZone: BooleanArray,
        backgroundColors: IntArray,
        minimumBackgroundDistance: Int,
    ): IntArray {
        require(pixels.size == letteringZone.size)
        return pixels.indices.filter { index ->
            letteringZone[index] &&
                nearestRgbDistance(pixels[index], backgroundColors) > minimumBackgroundDistance
        }.toIntArray()
    }

    /**
     * Source gbc.f stroke test: distance to the nearest letter palette must be <=120
     * and strictly less than distance to the nearest background palette colour.
     * Smali branches to rejection only when letterDistance > 0x78 or >= backgroundDistance.
     */
    internal fun isSourceLetterStrokeCandidate(
        pixel: Int,
        letterColors: IntArray,
        backgroundColors: IntArray,
    ): Boolean {
        val letterDistance = nearestRgbDistance(pixel, letterColors)
        return letterDistance <= LETTER_DISTANCE &&
            letterDistance < nearestRgbDistance(pixel, backgroundColors)
    }

    private fun nearestRgbDistance(pixel: Int, colors: IntArray): Int {
        if (colors.isEmpty()) return Int.MAX_VALUE
        var nearest = Int.MAX_VALUE
        for (color in colors) {
            nearest = min(nearest, AscentGbcMaskOps.rgbDistance(pixel, color))
        }
        return nearest
    }

    private fun findBackgroundPalette(
        bitmap: Bitmap,
        bounds: Rect,
        pixels: IntArray,
        width: Int,
        height: Int,
        letteringZone: BooleanArray,
        ebc: AscentGbcRegionFilter,
        secondaryFilter: AscentGbcRegionFilter?,
        overrideColor: Int?,
    ): List<PaletteEntry>? {
        if (overrideColor != null) return listOf(PaletteEntry(overrideColor, 1))

        // gbc.a(Bitmap, ebc, samples, x, y) uses only the EBC predicate for border pixels;
        // qrb is used earlier to form zArr1/zArr2, not for these background samples.
        val borderSamples = collectBorderSamples(bitmap, bounds, ebc).let { samples ->
            if (samples.size >= MIN_BORDER_SAMPLES) {
                samples
            } else {
                collectFallbackGridSamples(bitmap, bounds, ebc, secondaryFilter)
            }
        }

        val borderPalette = AscentGbcMaskOps.clusterColors(
            borderSamples,
            BORDER_CLUSTER_DISTANCE,
        )
        if (borderPalette.isEmpty()) return null

        val selectedPixels = ArrayList<Int>()
        val selectedStep = max(1, pixels.size / MAX_COLOR_SAMPLES)
        var selectedIndex = 0
        while (selectedIndex < pixels.size) {
            if (letteringZone[selectedIndex]) selectedPixels += pixels[selectedIndex]
            selectedIndex += selectedStep
        }

        // gbc.f calls hac.f only when srb is null. The full helper body was recovered from
        // the matching Chromium DEX extraction (hac.smali, source chromium-ChromePublic.aab-stable-805903978).
        // Hac consumes raw RGB pixels and the exact zArr2=qrb&&ebc selection mask.
        val histogramPair = if (secondaryFilter == null) {
            AscentGbcBackgroundHistogram.splitBackgroundClasses(
                pixels = pixels,
                width = width,
                selected = letteringZone,
            )
        } else {
            null
        }

        if (histogramPair != null) {
            val palette = ArrayList<PaletteEntry>()
            borderPalette.forEach { cluster ->
                if (!AscentGbcBackgroundHistogram.belongsToFirst(
                        histogramPair,
                        cluster.color,
                        COLOR_CLUSTER_DISTANCE,
                    )
                ) {
                    palette += PaletteEntry(cluster.color, cluster.count)
                }
            }
            palette += PaletteEntry(histogramPair.second or OPAQUE_ALPHA, 1)
            return palette.takeIf { it.isNotEmpty() }
        }

        val targetPalette = AscentGbcMaskOps.clusterColors(
            selectedPixels,
            COLOR_CLUSTER_DISTANCE,
        ).filter { it.count >= selectedPixels.size * MIN_BACKGROUND_CLUSTER_SHARE }

        val backgroundCandidates = ArrayList<PaletteEntry>()
        for (border in borderPalette) {
            // m21272d over the border palette measures the share of border samples that
            // belong to this nearby colour family; the target palette is a separate
            // exclusion check and must not be used as the share numerator.
            val nearbyBorderCount = borderPalette.asSequence()
                .filter { AscentGbcMaskOps.rgbDistance(it.color, border.color) <= COLOR_CLUSTER_DISTANCE }
                .fold(0) { total, cluster -> total + cluster.count }
            val hasNearbyTarget = targetPalette.any {
                AscentGbcMaskOps.rgbDistance(it.color, border.color) <= COLOR_CLUSTER_DISTANCE
            }
            val borderShare = nearbyBorderCount.toFloat() /
                borderSamples.size.coerceAtLeast(1).toFloat()
            if (
                borderShare >= BACKGROUND_TARGET_SHARE ||
                targetPalette.isEmpty() ||
                !hasNearbyTarget
            ) {
                backgroundCandidates += PaletteEntry(border.color, border.count)
            }
        }

        if (secondaryFilter != null) {
            val accepted = backgroundCandidates.filter {
                it.count >= borderSamples.size * MIN_SECONDARY_BACKGROUND_SHARE
            }
            if (accepted.isNotEmpty()) {
                backgroundCandidates.clear()
                backgroundCandidates += accepted
            } else if (backgroundCandidates.isNotEmpty()) {
                val first = backgroundCandidates.first()
                backgroundCandidates.clear()
                backgroundCandidates += first
            }
        }
        return backgroundCandidates.takeIf { it.isNotEmpty() }
    }

    internal fun collectBorderSamples(
        bitmap: Bitmap,
        bounds: Rect,
        ebc: AscentGbcRegionFilter,
    ): ArrayList<Int> {
        val samples = ArrayList<Int>(256)
        val stepX = max(1, bounds.width() / BORDER_STEP_X_DIVISOR)
        val stepY = max(1, bounds.height() / BORDER_STEP_Y_DIVISOR)

        for (ring in 1..BORDER_RING_COUNT) {
            var x = bounds.left - ring
            val right = bounds.right + ring
            while (x <= right) {
                addSample(bitmap, ebc, null, samples, x, bounds.top - ring)
                addSample(bitmap, ebc, null, samples, x, bounds.bottom - 1 + ring)
                x += stepX
            }

            var y = bounds.top - ring
            val bottom = bounds.bottom + ring
            while (y <= bottom) {
                addSample(bitmap, ebc, null, samples, bounds.left - ring, y)
                addSample(bitmap, ebc, null, samples, bounds.right - 1 + ring, y)
                y += stepY
            }
        }
        return samples
    }

    internal fun collectFallbackGridSamples(
        bitmap: Bitmap,
        bounds: Rect,
        ebc: AscentGbcRegionFilter,
        secondaryFilter: AscentGbcRegionFilter?,
    ): ArrayList<Int> {
        val samples = ArrayList<Int>()
        val stepX = max(1, bounds.width() / FALLBACK_GRID_DIVISOR)
        val stepY = max(1, bounds.height() / FALLBACK_GRID_DIVISOR)

        if (secondaryFilter != null) {
            sampleGrid(bitmap, bounds, ebc, secondaryFilter, stepX, stepY, samples)
            if (samples.size < MIN_BORDER_SAMPLES) {
                samples.clear()
                sampleGrid(bitmap, bounds, ebc, null, stepX, stepY, samples)
                if (samples.size < MIN_BORDER_SAMPLES) samples.clear()
            }
        } else {
            sampleGrid(bitmap, bounds, ebc, null, stepX, stepY, samples)
            if (samples.size < MIN_BORDER_SAMPLES) samples.clear()
        }
        return samples
    }

    private fun sampleGrid(
        bitmap: Bitmap,
        bounds: Rect,
        ebc: AscentGbcRegionFilter,
        secondaryFilter: AscentGbcRegionFilter?,
        stepX: Int,
        stepY: Int,
        output: MutableList<Int>,
    ) {
        var y = bounds.top
        while (y < bounds.bottom) {
            var x = bounds.left
            while (x < bounds.right) {
                addSample(bitmap, ebc, secondaryFilter, output, x, y)
                x += stepX
            }
            y += stepY
        }
    }

    private fun addSample(
        bitmap: Bitmap,
        ebc: AscentGbcRegionFilter,
        secondaryFilter: AscentGbcRegionFilter?,
        output: MutableList<Int>,
        x: Int,
        y: Int,
    ) {
        if (secondaryFilter != null && !secondaryFilter.allows(x, y)) return
        AscentGbcMaskOps.collectSample(bitmap, x, y, output, ebc::allows)
    }

    private fun nearestDistance(color: Int, palette: List<PaletteEntry>): Int {
        var nearest = Int.MAX_VALUE
        for (entry in palette) {
            nearest = min(nearest, AscentGbcMaskOps.rgbDistance(color, entry.color))
        }
        return nearest
    }

    private fun floodExterior(
        blocked: BooleanArray,
        letteringZone: BooleanArray,
        width: Int,
        height: Int,
    ): BooleanArray {
        val area = blocked.size
        val visited = BooleanArray(area)
        val queue = IntArray(area)
        var tail = 0

        fun enqueue(index: Int) {
            tail = AscentGbcMaskOps.enqueueIfAvailable(
                visited = visited,
                blocked = blocked,
                queue = queue,
                tail = tail,
                index = index,
            )
        }

        for (x in 0 until width) {
            enqueue(x)
            enqueue((height - 1) * width + x)
        }
        for (y in 0 until height) {
            val row = y * width
            enqueue(row)
            enqueue(row + width - 1)
        }
        for (index in 0 until area) {
            if (!letteringZone[index]) enqueue(index)
        }

        var head = 0
        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            if (x > 0) enqueue(index - 1)
            if (x < width - 1) enqueue(index + 1)
            if (index >= width) enqueue(index - width)
            if (index < area - width) enqueue(index + width)
        }
        return visited
    }

    internal fun sourcePushPullNeedsAnotherLevel(width: Int, height: Int): Boolean =
        width > 1 || height > 1

    private fun pushPull(
        originalPixels: IntArray,
        restorationMask: BooleanArray,
        width: Int,
        height: Int,
    ): PyramidLevel {
        val baseRed = FloatArray(originalPixels.size)
        val baseGreen = FloatArray(originalPixels.size)
        val baseBlue = FloatArray(originalPixels.size)
        val baseCoverage = FloatArray(originalPixels.size)

        for (index in originalPixels.indices) {
            if (!restorationMask[index]) continue
            val color = originalPixels[index]
            baseRed[index] = Color.red(color).toFloat()
            baseGreen[index] = Color.green(color).toFloat()
            baseBlue[index] = Color.blue(color).toFloat()
            baseCoverage[index] = 1f
        }

        val levels = ArrayList<PyramidLevel>()
        levels += PyramidLevel(width, height, baseRed, baseGreen, baseBlue, baseCoverage)

        while (sourcePushPullNeedsAnotherLevel(levels.last().width, levels.last().height)) {
            val child = levels.last()
            val parentWidth = (child.width + 1) / 2
            val parentHeight = (child.height + 1) / 2
            val parentSize = parentWidth * parentHeight
            val parentRed = FloatArray(parentSize)
            val parentGreen = FloatArray(parentSize)
            val parentBlue = FloatArray(parentSize)
            val parentCoverage = FloatArray(parentSize)

            for (y in 0 until child.height) {
                val parentY = y / 2
                val childRow = y * child.width
                val parentRow = parentY * parentWidth
                for (x in 0 until child.width) {
                    val childIndex = childRow + x
                    val coverage = child.coverage[childIndex]
                    if (coverage <= 0f) continue
                    val parentIndex = parentRow + (x / 2)
                    parentRed[parentIndex] += child.red[childIndex]
                    parentGreen[parentIndex] += child.green[childIndex]
                    parentBlue[parentIndex] += child.blue[childIndex]
                    parentCoverage[parentIndex] += coverage
                }
            }

            for (index in 0 until parentSize) {
                val coverage = parentCoverage[index]
                if (coverage <= 0f) continue
                val cappedCoverage = min(1f, coverage)
                val normalization = cappedCoverage / coverage
                parentRed[index] *= normalization
                parentGreen[index] *= normalization
                parentBlue[index] *= normalization
                parentCoverage[index] = cappedCoverage
            }

            levels += PyramidLevel(
                parentWidth,
                parentHeight,
                parentRed,
                parentGreen,
                parentBlue,
                parentCoverage,
            )
        }

        for (levelIndex in levels.size - 2 downTo 0) {
            val fine = levels[levelIndex]
            val coarse = levels[levelIndex + 1]
            for (y in 0 until fine.height) {
                val mappedY = (((y + 0.5f) / 2f) - 0.5f).coerceIn(0f, (coarse.height - 1).toFloat())
                val y0 = mappedY.toInt()
                val y1 = min(coarse.height - 1, y0 + 1)
                val fy = mappedY - y0

                for (x in 0 until fine.width) {
                    val fineIndex = y * fine.width + x
                    val existingCoverage = fine.coverage[fineIndex]
                    if (existingCoverage >= 1f) continue

                    val mappedX = (((x + 0.5f) / 2f) - 0.5f).coerceIn(0f, (coarse.width - 1).toFloat())
                    val x0 = mappedX.toInt()
                    val x1 = min(coarse.width - 1, x0 + 1)
                    val fx = mappedX - x0
                    var red = 0f
                    var green = 0f
                    var blue = 0f
                    var weight = 0f

                    fun accumulate(parentX: Int, parentY: Int, interpolation: Float) {
                        if (interpolation <= 0f) return
                        val parentIndex = parentY * coarse.width + parentX
                        val coverage = coarse.coverage[parentIndex]
                        if (coverage <= 0f) return
                        red += (coarse.red[parentIndex] / coverage) * interpolation
                        green += (coarse.green[parentIndex] / coverage) * interpolation
                        blue += (coarse.blue[parentIndex] / coverage) * interpolation
                        weight += interpolation
                    }

                    accumulate(x0, y0, (1f - fx) * (1f - fy))
                    accumulate(x1, y0, fx * (1f - fy))
                    accumulate(x0, y1, (1f - fx) * fy)
                    accumulate(x1, y1, fx * fy)
                    if (weight <= 0f) continue

                    val fillCoverage = 1f - existingCoverage
                    fine.red[fineIndex] += (red / weight) * fillCoverage
                    fine.green[fineIndex] += (green / weight) * fillCoverage
                    fine.blue[fineIndex] += (blue / weight) * fillCoverage
                    fine.coverage[fineIndex] = 1f
                }
            }
        }

        return levels.first()
    }

    internal fun smoothReconstruction(
        red: FloatArray,
        green: FloatArray,
        blue: FloatArray,
        smoothMask: BooleanArray,
        neighborMask: BooleanArray,
        width: Int,
        height: Int,
    ) {
        require(width > 0 && height > 0)
        val area = Math.multiplyExact(width, height)
        require(
            red.size == area && green.size == area && blue.size == area &&
                smoothMask.size == area && neighborMask.size == area
        )

        repeat(SMOOTHING_PASSES) {
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    val index = row + x
                    // Source gbc.f smooths only pixels selected by the inner-dilation mask.
                    if (!smoothMask[index]) continue

                    var redSum = 0f
                    var greenSum = 0f
                    var blueSum = 0f
                    var count = 0

                    // Source accumulation adds zero to the left-neighbour channels.
                    if (x > 0 && neighborMask[index - 1]) {
                        redSum += red[index - 1]
                        greenSum += green[index - 1]
                        blueSum += blue[index - 1]
                        count++
                    }
                    if (x < width - 1 && neighborMask[index + 1]) {
                        redSum += red[index + 1]
                        greenSum += green[index + 1]
                        blueSum += blue[index + 1]
                        count++
                    }
                    if (y > 0 && neighborMask[index - width]) {
                        redSum += red[index - width]
                        greenSum += green[index - width]
                        blueSum += blue[index - width]
                        count++
                    }
                    if (y < height - 1 && neighborMask[index + width]) {
                        redSum += red[index + width]
                        greenSum += green[index + width]
                        blueSum += blue[index + width]
                        count++
                    }

                    if (count > 0) {
                        red[index] = redSum / count.toFloat()
                        green[index] = greenSum / count.toFloat()
                        blue[index] = blueSum / count.toFloat()
                    }
                }
            }
        }
    }

    private fun readPixels(bitmap: Bitmap, bounds: Rect, width: Int, height: Int): IntArray {
        val pixels = IntArray(width * height)
        val rowsPerChunk = max(1, MAX_BITMAP_IO_PIXELS / width)
        var top = bounds.top
        var localTop = 0
        while (localTop < height) {
            val count = min(rowsPerChunk, height - localTop)
            bitmap.getPixels(
                pixels,
                localTop * width,
                width,
                bounds.left,
                top,
                width,
                count,
            )
            top += count
            localTop += count
        }
        return pixels
    }

    private fun writePixels(bitmap: Bitmap, bounds: Rect, pixels: IntArray, width: Int, height: Int) {
        val rowsPerChunk = max(1, MAX_BITMAP_IO_PIXELS / width)
        var top = bounds.top
        var localTop = 0
        while (localTop < height) {
            val count = min(rowsPerChunk, height - localTop)
            bitmap.setPixels(
                pixels,
                localTop * width,
                width,
                bounds.left,
                top,
                width,
                count,
            )
            top += count
            localTop += count
        }
    }

    private const val MAX_REGION_PIXELS = 3_000_000L
    private const val MAX_BITMAP_IO_PIXELS = 262_144
    private const val MAX_COLOR_SAMPLES = 6_000
    private const val BORDER_RING_COUNT = 3
    private const val BORDER_STEP_X_DIVISOR = 64
    private const val BORDER_STEP_Y_DIVISOR = 32
    private const val FALLBACK_GRID_DIVISOR = 40
    private const val MIN_BORDER_SAMPLES = 12
    private const val BORDER_CLUSTER_DISTANCE = 40
    private const val COLOR_CLUSTER_DISTANCE = 110
    private const val MIN_BACKGROUND_CLUSTER_SHARE = 0.1f
    private const val BACKGROUND_TARGET_SHARE = 0.3f
    private const val MIN_SECONDARY_BACKGROUND_SHARE = 0.04f
    private const val MAX_LETTER_COLORS = 3
    private const val MIN_LETTER_CLUSTER_SAMPLES = 3
    private const val LETTER_CLUSTER_SHARE = 0.1f
    private const val OVERRIDE_BACKGROUND_DISTANCE = 45
    private const val BACKGROUND_DISTANCE = 84
    private const val LETTER_DISTANCE = 120
    private const val ANTIALIAS_BACKGROUND_DISTANCE = 36
    private const val ENCLOSED_LETTERING_LIMIT = 0.5f
    private const val FIRST_DILATION_FACTOR = 0.1f
    private const val FIRST_DILATION_MIN = 2
    private const val FIRST_DILATION_MAX = 8
    private const val SECOND_DILATION_FACTOR = 0.06f
    private const val SECOND_DILATION_MIN = 2
    private const val SECOND_DILATION_MAX = 5
    const val CSB_DEFAULT_MAXIMUM_STROKE_SHARE = 1f
    const val CSB_RECT_FALLBACK_MAXIMUM_STROKE_SHARE = 0.55f
    private const val SMOOTHING_PASSES = 4

    private const val OPAQUE_ALPHA = -0x1000000
}
