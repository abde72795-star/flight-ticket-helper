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
)

/** Only the scanline/balloon path is enabled until the missing urb/vrb bodies are recovered. */
internal class AscentGbcCsbBackgroundRestorer(
    private val gbc: AscentGbcBackgroundRestorer = AscentGbcBackgroundRestorer,
) : AscentBackgroundRestorer {

    override fun restore(bitmap: Bitmap, region: AscentRenderRegion): Boolean {
        val state = region.backgroundRepair ?: return false
        if (state.scanlineRuns.isEmpty()) {
            // csb.l uses urb for flat regions and vrb for Art regions. Their class bodies
            // are absent from the available source snapshot; do not substitute a guessed mask.
            return false
        }

        val plan = buildScanlinePlan(state) ?: return false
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
        // csb.w() only emits a diagnostic when gbc reports zero; it does not perform another
        // restoration algorithm. A zero result therefore remains a skipped text region.
        return restored > 0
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
    }
}
