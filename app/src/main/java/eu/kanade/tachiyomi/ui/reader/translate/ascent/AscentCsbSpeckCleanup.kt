package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Source-faithful port of trb.invoke(), run by csb.z before Canvas text drawing.
 *
 * The pixel selection, 8-connected components, edge rejection, source size thresholds,
 * wrb/xrb geometry checks, second-ring sampling and alpha-preserving writes follow trb.smali
 * (chromium-ChromePublic.aab-stable-805903978).
 *
 * syo.c(int[], List<Integer>) is not present in either committed DEX extraction. The exact
 * source color-selector is therefore a required dependency; this class never substitutes an
 * invented mean/median/mode implementation.
 */
internal class AscentCsbSpeckCleanup(
    private val selectSourceColor: (pixels: IntArray, candidates: List<Int>) -> Int?,
) {

    data class Request(
        val bitmap: Bitmap,
        val area: Rect,
        val lineScale: Int,
        val backgroundColor: Int,
        val outerRects: List<Rect>,
        val innerRects: List<Rect>,
        val scanlineRects: List<Rect>,
        val scanlineGeometry: AscentCsbScanlineGeometry,
    )

    data class Result(
        val cleanedPixels: Int,
        val acceptedComponents: Int,
    )

    private data class Component(
        val indexes: IntArray,
        val touchesImageEdge: Boolean,
    )

    fun clean(request: Request): Result {
        val bitmap = request.bitmap
        if (bitmap.isRecycled) return Result(0, 0)

        val bounds = Rect(request.area)
        if (!bounds.intersect(0, 0, bitmap.width, bitmap.height)) return Result(0, 0)

        val width = bounds.width()
        val height = bounds.height()
        if (width < MIN_REGION_SIDE || height < MIN_REGION_SIDE) return Result(0, 0)

        val pixelCountLong = width.toLong() * height.toLong()
        if (pixelCountLong > MAX_REGION_PIXELS) return Result(0, 0)
        val pixelCount = pixelCountLong.toInt()

        val pixels = readPixels(bitmap, bounds, width, height)
        val status = ByteArray(pixelCount)
        var candidateCount = 0

        for (index in pixels.indices) {
            if (AscentGbcMaskOps.rgbDistance(pixels[index], request.backgroundColor) > BACKGROUND_CANDIDATE_DISTANCE) {
                status[index] = CANDIDATE
                candidateCount++
            }
        }
        if (candidateCount == 0) return Result(0, 0)

        val wrb = AscentWrbFilter(request.outerRects, request.innerRects)
        val xrb = AscentXrbFilter(request.scanlineGeometry, request.scanlineRects)
        val lowerThreshold = max(
            MIN_COMPONENT_PIXELS,
            (COMPONENT_SCALE_LOWER * request.lineScale.toDouble() * request.lineScale.toDouble()).toInt(),
        )
        val upperThreshold = max(
            lowerThreshold,
            (COMPONENT_SCALE_UPPER * request.lineScale.toDouble() * request.lineScale.toDouble()).toInt(),
        )

        val replacements = ArrayList<Pair<Int, Int>>()
        var acceptedComponents = 0
        val queue = IntArray(pixelCount)

        for (start in status.indices) {
            if (status[start] != CANDIDATE) continue

            val component = collectComponent(
                start = start,
                status = status,
                queue = queue,
                width = width,
                height = height,
            )

            if (component.touchesImageEdge) continue
            if (component.indexes.size > upperThreshold) continue
            if (
                component.indexes.size > lowerThreshold &&
                component.indexes.any { index ->
                    val x = bounds.left + index % width
                    val y = bounds.top + index / width
                    !wrb.allows(x, y)
                }
            ) {
                continue
            }

            val componentMask = component.indexes.toHashSet()
            val firstRing = LinkedHashSet<Int>()
            for (index in component.indexes) {
                forEachNeighbor8(index, width, height) { neighbor ->
                    if (neighbor !in componentMask) firstRing += neighbor
                }
            }
            if (firstRing.isEmpty()) continue

            // xrb is evaluated for every immediate neighbor. One rejected point rejects this
            // component, matching the early exit in trb.invoke().
            var scanlineSafe = true
            for (index in firstRing) {
                val x = bounds.left + index % width
                val y = bounds.top + index / width
                if (!xrb.allows(x, y)) {
                    scanlineSafe = false
                    break
                }
            }
            if (!scanlineSafe) continue

            val hasStrongInkPixel = component.indexes.any { index ->
                AscentGbcMaskOps.rgbDistance(pixels[index], request.backgroundColor) > STRONG_INK_DISTANCE
            }
            if (!hasStrongInkPixel) continue

            val secondRing = LinkedHashSet<Int>()
            for (index in firstRing) {
                forEachNeighbor8(index, width, height) { neighbor ->
                    if (neighbor !in componentMask && neighbor !in firstRing) {
                        secondRing += neighbor
                    }
                }
            }

            val secondRingCandidates = secondRing.filter { index ->
                AscentGbcMaskOps.rgbDistance(pixels[index], request.backgroundColor) <= BACKGROUND_CANDIDATE_DISTANCE
            }
            val opaqueBackground = request.backgroundColor or OPAQUE_ALPHA
            val fillColor = selectSourceColor(pixels, secondRingCandidates)
                ?: selectSourceColor(pixels, firstRing.toList())
                ?: opaqueBackground

            component.indexes.forEach { replacements += it to fillColor }
            for (index in firstRing) {
                if (AscentGbcMaskOps.rgbDistance(pixels[index], fillColor) > NEIGHBOR_REPLACE_DISTANCE) {
                    replacements += index to fillColor
                }
            }

            acceptedComponents++
            // The source abandons the pass after more than twelve candidate components.
            if (acceptedComponents > MAX_COMPONENTS) return Result(0, acceptedComponents)
        }

        if (replacements.isEmpty()) return Result(0, acceptedComponents)

        // As in trb, changes are staged and only applied after the complete pass is accepted.
        for ((index, replacement) in replacements) {
            val original = pixels[index]
            pixels[index] = (original and ALPHA_MASK) or (replacement and RGB_MASK)
        }
        writePixels(bitmap, bounds, pixels, width, height)
        return Result(replacements.size, acceptedComponents)
    }

    private fun collectComponent(
        start: Int,
        status: ByteArray,
        queue: IntArray,
        width: Int,
        height: Int,
    ): Component {
        var head = 0
        var tail = 0
        var touchesEdge = false

        status[start] = VISITED
        queue[tail++] = start

        while (head < tail) {
            val index = queue[head++]
            val x = index % width
            val y = index / width
            if (x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                touchesEdge = true
            }

            forEachNeighbor8(index, width, height) { neighbor ->
                if (status[neighbor] == CANDIDATE) {
                    status[neighbor] = VISITED
                    queue[tail++] = neighbor
                }
            }
        }
        return Component(queue.copyOf(tail), touchesEdge)
    }

    private inline fun forEachNeighbor8(
        index: Int,
        width: Int,
        height: Int,
        action: (Int) -> Unit,
    ) {
        val x = index % width
        val y = index / width
        for (dy in -1..1) {
            val nextY = y + dy
            if (nextY !in 0 until height) continue
            val rowOffset = nextY * width
            for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val nextX = x + dx
                if (nextX in 0 until width) action(rowOffset + nextX)
            }
        }
    }

    private fun readPixels(bitmap: Bitmap, bounds: Rect, width: Int, height: Int): IntArray {
        val pixels = IntArray(width * height)
        val rowsPerChunk = max(1, BITMAP_IO_PIXEL_LIMIT / width)
        var localTop = 0
        while (localTop < height) {
            val rows = min(rowsPerChunk, height - localTop)
            bitmap.getPixels(
                pixels,
                localTop * width,
                width,
                bounds.left,
                bounds.top + localTop,
                width,
                rows,
            )
            localTop += rows
        }
        return pixels
    }

    private fun writePixels(bitmap: Bitmap, bounds: Rect, pixels: IntArray, width: Int, height: Int) {
        val rowsPerChunk = max(1, BITMAP_IO_PIXEL_LIMIT / width)
        var localTop = 0
        while (localTop < height) {
            val rows = min(rowsPerChunk, height - localTop)
            bitmap.setPixels(
                pixels,
                localTop * width,
                width,
                bounds.left,
                bounds.top + localTop,
                width,
                rows,
            )
            localTop += rows
        }
    }

    private companion object {
        private const val MIN_REGION_SIDE = 3
        private const val MAX_REGION_PIXELS = 1_000_000L
        private const val BITMAP_IO_PIXEL_LIMIT = 0x40000
        private const val BACKGROUND_CANDIDATE_DISTANCE = 90
        private const val STRONG_INK_DISTANCE = 200
        private const val NEIGHBOR_REPLACE_DISTANCE = 30
        private const val MIN_COMPONENT_PIXELS = 6
        private const val COMPONENT_SCALE_LOWER = 0.02
        private const val COMPONENT_SCALE_UPPER = 0.08
        private const val MAX_COMPONENTS = 12
        private const val CANDIDATE: Byte = 1
        private const val VISITED: Byte = 2
        private const val ALPHA_MASK = -0x1000000
        private const val RGB_MASK = 0x00FFFFFF
        private const val OPAQUE_ALPHA = -0x1000000
    }
}
