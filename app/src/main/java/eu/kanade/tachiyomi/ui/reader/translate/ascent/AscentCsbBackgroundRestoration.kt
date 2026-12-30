package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Source zrb fields consumed by csb.l(Bitmap, zrb, pageOffset).
 *
 * scanlineRuns are the original int[] triples [absoluteY, leftInclusive, rightInclusive].
 * Rectangles are supplied in page coordinates; the adapter applies pageOffset exactly where
 * csb.l shifts their vertical coordinates.
 */
internal data class AscentCsbBackgroundState(
    val mainArea: Rect,
    val sourceRects: List<Rect>,
    val scanlineBounds: Rect?,
    val scanlineRuns: List<IntArray>,
    val lineScale: Int,
    val pageOffset: Int,
    val isArt: Boolean,
    val buildRunRectangles: Boolean,
    val optionalClip: Rect?,
    val backgroundOverride: Int,
    /** zrb.p: child zrb regions processed after this region by csb.z. */
    val nestedRegions: List<AscentCsbBackgroundState> = emptyList(),
)

/**
 * csb.m17416l adapter for all three original GBC routes:
 * scanline/balloon (qrb+rrb+srb), flat (urb + fixed background) and Art (vrb per region).
 *
 * The default speck cleanup is the original trb closure with syo.c's recovered RGB-mean selector.
 * Callers can explicitly pass null only when reproducing a source path that omits trb.
 */
internal class AscentGbcCsbBackgroundRestorer(
    private val gbc: AscentGbcBackgroundRestorer = AscentGbcBackgroundRestorer,
    private val speckCleanup: AscentCsbSpeckCleanup? = AscentCsbSpeckCleanup(),
) : AscentBackgroundRestorer {

    private data class RestoreAttempt(
        val restored: Boolean,
        val deferredCleanup: AscentCsbSpeckCleanup.Request? = null,
    )

    override fun restore(bitmap: Bitmap, region: AscentRenderRegion): Boolean =
        restoreAll(bitmap, listOf(region)) > 0

    /**
     * csb.z first invokes csb.l for every parent zrb and its child zrb.p entries, collecting
     * returned trb closures. Only after every GBC operation has run does it invoke those closures.
     */
    override fun restoreAll(bitmap: Bitmap, regions: List<AscentRenderRegion>): Int {
        val deferredCleanups = ArrayList<AscentCsbSpeckCleanup.Request>()
        var restoredRegionCount = 0

        for (region in regions) {
            val parent = region.backgroundRepair ?: continue
            var regionRestored = false
            for (state in listOf(parent) + parent.nestedRegions) {
                val attempt = restoreState(bitmap, state)
                if (attempt.restored) regionRestored = true
                attempt.deferredCleanup?.let(deferredCleanups::add)
            }
            if (regionRestored) restoredRegionCount++
        }

        // Preserve csb.z's second phase: cleanups run only after all region GBC passes finish.
        deferredCleanups.forEach { request -> speckCleanup?.clean(request) }
        return restoredRegionCount
    }

    private fun restoreState(
        bitmap: Bitmap,
        state: AscentCsbBackgroundState,
    ): RestoreAttempt {
        val base = buildBaseBounds(state) ?: return RestoreAttempt(restored = false)

        if (state.scanlineRuns.isEmpty()) {
            return RestoreAttempt(
                restored = restoreFlatOrArt(bitmap, state, base),
            )
        }

        val plan = buildScanlinePlan(state) ?: return RestoreAttempt(restored = false)
        val restored = gbc.restore(
            AscentGbcBackgroundRestorer.Request(
                bitmap = bitmap,
                area = plan.repairBounds,
                lineScale = state.lineScale,
                regionFilter = plan.qrb,
                sampleFilter = plan.rrb,
                secondarySampleFilter = plan.srb,
                overrideBackground = null,
                maximumStrokeShare = 1f,
            ),
        )
        if (restored <= 0) return RestoreAttempt(restored = false)

        // csb.l returns the trb closure only after a successful scanline GBC pass.
        val outerRects = plan.shiftedSourceRects.map { rect ->
            Rect(rect.left - 3, rect.top - 3, rect.right + 3, rect.bottom + 3)
        }
        val innerRects = plan.shiftedSourceRects.map { rect ->
            Rect(rect.left + 3, rect.top + 3, rect.right - 3, rect.bottom - 3)
        }
        val scanlineRects = plan.shiftedSourceRects.map { rect ->
            Rect(
                rect.left - state.lineScale,
                rect.top - state.lineScale,
                rect.right + state.lineScale,
                rect.bottom + state.lineScale,
            )
        }
        val cleanup = AscentCsbSpeckCleanup.Request(
            bitmap = bitmap,
            area = Rect(plan.repairBounds),
            lineScale = state.lineScale,
            backgroundColor = state.backgroundOverride,
            outerRects = outerRects,
            innerRects = innerRects,
            scanlineRects = scanlineRects,
            scanlineGeometry = plan.geometry,
        )
        return RestoreAttempt(restored = true, deferredCleanup = cleanup)
    }

    private fun restoreFlatOrArt(
        bitmap: Bitmap,
        state: AscentCsbBackgroundState,
        baseBounds: Rect,
    ): Boolean {
        val sourceRects = state.sourceRects.ifEmpty { listOf(state.mainArea) }
        val shifted = sourceRects.map { rect ->
            Rect(rect.left, rect.top - state.pageOffset, rect.right, rect.bottom - state.pageOffset)
        }
        val padding = max(
            2,
            ((if (state.isArt) ART_RECT_PADDING else FLAT_RECT_PADDING) * state.lineScale).toInt(),
        )
        val padded = shifted.map { rect ->
            Rect(
                rect.left - padding,
                rect.top - padding,
                rect.right + padding,
                rect.bottom + padding,
            )
        }

        if (!state.isArt) {
            val changed = gbc.restore(
                AscentGbcBackgroundRestorer.Request(
                    bitmap = bitmap,
                    area = baseBounds,
                    lineScale = state.lineScale,
                    regionFilter = null,
                    sampleFilter = AscentUrbFilter(padded, state.optionalClip?.let { clip ->
                        Rect(clip.left, clip.top - state.pageOffset, clip.right, clip.bottom - state.pageOffset)
                    }),
                    secondarySampleFilter = null,
                    overrideBackground = state.backgroundOverride,
                    maximumStrokeShare = 1f,
                ),
            )
            return changed > 0
        }

        var changedPixels = 0
        for (index in padded.indices) {
            val sourceRect = padded[index]
            val workRect = Rect(
                sourceRect.left - ART_WORK_MARGIN,
                sourceRect.top - ART_WORK_MARGIN,
                sourceRect.right + ART_WORK_MARGIN,
                sourceRect.bottom + ART_WORK_MARGIN,
            )
            changedPixels += gbc.restore(
                AscentGbcBackgroundRestorer.Request(
                    bitmap = bitmap,
                    area = workRect,
                    lineScale = state.lineScale,
                    regionFilter = null,
                    sampleFilter = AscentVrbFilter(sourceRect),
                    secondarySampleFilter = null,
                    overrideBackground = null,
                    maximumStrokeShare = ART_MAXIMUM_STROKE_SHARE,
                ),
            )
        }
        return changedPixels > 0
    }

    private fun buildBaseBounds(state: AscentCsbBackgroundState): Rect? {
        val sourceRects = state.sourceRects.ifEmpty { listOf(state.mainArea) }
        val shifted = sourceRects.map { rect ->
            Rect(rect.left, rect.top - state.pageOffset, rect.right, rect.bottom - state.pageOffset)
        }
        val padding = max(
            2,
            ((if (state.isArt) ART_RECT_PADDING else FLAT_RECT_PADDING) * state.lineScale).toInt(),
        )
        val padded = shifted.map { rect ->
            Rect(
                rect.left - padding,
                rect.top - padding,
                rect.right + padding,
                rect.bottom + padding,
            )
        }
        val expansionFactor = when {
            state.isArt -> ART_AREA_EXPANSION
            state.scanlineRuns.isNotEmpty() -> BALLOON_AREA_EXPANSION
            else -> FLAT_AREA_EXPANSION
        }
        val expansion = max(MIN_AREA_EXPANSION, (state.lineScale * expansionFactor).toInt())
        val bounds = Rect(
            state.mainArea.left - expansion,
            state.mainArea.top - expansion - state.pageOffset,
            state.mainArea.right + expansion,
            state.mainArea.bottom + expansion - state.pageOffset,
        )
        padded.forEach(bounds::union)

        val optionalClip = state.optionalClip?.let { clip ->
            Rect(clip.left, clip.top - state.pageOffset, clip.right, clip.bottom - state.pageOffset)
        }
        if (optionalClip != null && !state.isArt) bounds.union(optionalClip)
        return bounds.takeIf { !it.isEmpty }
    }

    internal data class ScanlinePlan(
        val repairBounds: Rect,
        val shiftedSourceRects: List<Rect>,
        val paddedRects: List<Rect>,
        val selectedRects: List<Rect>,
        val runRects: List<Rect>,
        val geometry: AscentCsbScanlineGeometry,
        val qrb: AscentQrbFilter,
        val rrb: AscentRrbFilter,
        val srb: AscentSrbFilter,
    )

    /**
     * Port of the scanline branch of csb.m17416l:
     * rectangle padding, page-offset maps, qrb/rrb/srb construction and the 3-of-8
     * failed-point selection rule.
     */
    internal fun buildScanlinePlan(state: AscentCsbBackgroundState): ScanlinePlan? {
        val scanBounds = state.scanlineBounds ?: return null
        val sourceRects = state.sourceRects.ifEmpty { listOf(state.mainArea) }
        val shiftedRects = sourceRects.map { rect ->
            Rect(rect.left, rect.top - state.pageOffset, rect.right, rect.bottom - state.pageOffset)
        }

        val padding = max(
            2,
            ((if (state.isArt) ART_RECT_PADDING else FLAT_RECT_PADDING) * state.lineScale).toInt(),
        )
        val paddedRects = shiftedRects.map { rect ->
            Rect(
                rect.left - padding,
                rect.top - padding,
                rect.right + padding,
                rect.bottom + padding,
            )
        }

        val expansionFactor = when {
            state.isArt -> ART_AREA_EXPANSION
            state.scanlineRuns.isNotEmpty() -> BALLOON_AREA_EXPANSION
            else -> FLAT_AREA_EXPANSION
        }
        val expansion = max(MIN_AREA_EXPANSION, (state.lineScale * expansionFactor).toInt())
        val repairBounds = Rect(
            state.mainArea.left - expansion,
            state.mainArea.top - expansion - state.pageOffset,
            state.mainArea.right + expansion,
            state.mainArea.bottom + expansion - state.pageOffset,
        )
        paddedRects.forEach(repairBounds::union)

        val optionalClip = state.optionalClip?.let { rect ->
            Rect(rect.left, rect.top - state.pageOffset, rect.right, rect.bottom - state.pageOffset)
        }
        if (optionalClip != null && !state.isArt) repairBounds.union(optionalClip)

        val inset = max(
            2,
            (min(scanBounds.width(), scanBounds.height()) * SCANLINE_INSET_SHARE).toInt(),
        )
        val insetBounds = Rect(
            scanBounds.left + inset,
            scanBounds.top + inset - state.pageOffset,
            scanBounds.right - inset,
            scanBounds.bottom - inset - state.pageOffset,
        )
        if (!repairBounds.intersect(
                insetBounds.left,
                insetBounds.top,
                insetBounds.right,
                insetBounds.bottom,
            )
        ) {
            return null
        }

        val rowSegments = LinkedHashMap<Int, MutableList<IntArray>>()
        val minXByRow = HashMap<Int, Int>()
        val maxXByRow = HashMap<Int, Int>()
        val topByX = IntArray(scanBounds.width()) { Int.MAX_VALUE }
        val bottomByX = IntArray(scanBounds.width()) { Int.MIN_VALUE }

        for (run in state.scanlineRuns) {
            if (run.size < 3) continue
            val absoluteY = run[0]
            val left = run[1]
            val right = run[2]
            val localY = absoluteY - state.pageOffset

            rowSegments.getOrPut(absoluteY) { ArrayList(2) }.add(run.copyOf())
            minXByRow[localY] = min(minXByRow[localY] ?: Int.MAX_VALUE, left)
            maxXByRow[localY] = max(maxXByRow[localY] ?: Int.MIN_VALUE, right)

            val clippedLeft = max(left, scanBounds.left)
            val clippedRight = min(right, scanBounds.right - 1)
            if (clippedLeft <= clippedRight) {
                for (x in clippedLeft..clippedRight) {
                    val column = x - scanBounds.left
                    topByX[column] = min(topByX[column], localY)
                    bottomByX[column] = max(bottomByX[column], localY)
                }
            }
        }

        val geometry = AscentCsbScanlineGeometry(
            bounds = Rect(scanBounds),
            pageOffset = state.pageOffset,
            topByX = topByX,
            bottomByX = bottomByX,
            minXByRow = minXByRow,
            maxXByRow = maxXByRow,
            rowXSegments = rowSegments,
        )

        val originalRepairBounds = Rect(repairBounds)
        val runExpansion = state.lineScale * RUN_RECT_EXPANSION
        val runRects = if (state.buildRunRectangles) {
            // csb.l iterates the page-offset-adjusted source Rect list (v11), not
            // the separately padded Rect list (v6). Padding is used by qrb/srb later.
            shiftedRects.map { rect ->
                var top = rect.top
                var bottom = rect.bottom
                val left = max(rect.left, scanBounds.left)
                val right = min(rect.right, scanBounds.right)
                for (x in left until right) {
                    val column = x - scanBounds.left
                    if (topByX[column] <= bottomByX[column]) {
                        top = min(top, topByX[column])
                        bottom = max(bottom, bottomByX[column] + 1)
                    }
                }
                Rect(
                    rect.left,
                    max(top, rect.top - runExpansion),
                    rect.right,
                    min(bottom, rect.bottom + runExpansion),
                )
            }
        } else {
            emptyList()
        }

        if (runRects.isNotEmpty()) {
            runRects.forEach(repairBounds::union)
            if (repairBounds.intersect(
                    insetBounds.left,
                    insetBounds.top,
                    insetBounds.right,
                    insetBounds.bottom,
                )
            ) {
                // Rect.intersect has already committed the intersection.
            }
        }

        val selectedRects = ArrayList<Rect>()
        for (index in shiftedRects.indices) {
            val sourceRect = shiftedRects[index]
            var failedPoints = 0
            for (gridY in 0..2) {
                for (gridX in 0..2) {
                    if (gridX == 1 && gridY == 1) continue
                    val x = sourceRect.left + ((sourceRect.width() - 1) * gridX) / 2
                    val y = sourceRect.top + ((sourceRect.height() - 1) * gridY) / 2
                    if (!geometry.inColumnAndRowEnvelope(x, y)) failedPoints++
                }
            }
            if (failedPoints >= MIN_FAILED_SAMPLE_POINTS) {
                selectedRects += paddedRects[index]
            }
        }

        // csb.l unions every selected padded rectangle into the final repair bounds
        // after the run-rectangle union/intersection phase.
        selectedRects.forEach(repairBounds::union)

        val qrb = AscentQrbFilter(
            primaryRects = shiftedRects,
            scanlines = geometry,
            secondaryRects = selectedRects,
        )
        val rrb = AscentRrbFilter(
            primaryRects = shiftedRects,
            secondaryRects = selectedRects,
            rowSegments = geometry,
            anchorRect = originalRepairBounds,
            additionalRects = runRects,
            optionalClip = optionalClip,
            columnEnvelope = geometry,
        )
        val srb = AscentSrbFilter(
            scanlines = geometry,
            excludedRects = paddedRects,
        )

        return ScanlinePlan(
            repairBounds = repairBounds,
            shiftedSourceRects = shiftedRects,
            paddedRects = paddedRects,
            selectedRects = selectedRects,
            runRects = runRects,
            geometry = geometry,
            qrb = qrb,
            rrb = rrb,
            srb = srb,
        )
    }

    companion object {
        private const val ART_RECT_PADDING = 0.12f
        private const val FLAT_RECT_PADDING = 0.3f
        private const val ART_AREA_EXPANSION = 0.25f
        private const val BALLOON_AREA_EXPANSION = 1.6f
        private const val FLAT_AREA_EXPANSION = 0.45f
        private const val MIN_AREA_EXPANSION = 3
        private const val SCANLINE_INSET_SHARE = 0.03f
        private const val RUN_RECT_EXPANSION = 4
        private const val MIN_FAILED_SAMPLE_POINTS = 3
        private const val ART_WORK_MARGIN = 4
        private const val ART_MAXIMUM_STROKE_SHARE = 0.55f
    }
}
