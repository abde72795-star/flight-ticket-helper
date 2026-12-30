package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect

/**
 * Predicate adapters supplied to gbc.f(Bitmap, Rect, int, qrb, ebc, srb, Integer, int).
 *
 * qrb, rrb and srb are ported from their available Smali method bodies. urb/vrb are provisional
 * call-site reconstructions only: their class bodies are absent from the diagnostic DEX tree.
 * These adapters do not yet construct the original zrb/CSB state and are not production-wired.
 */
internal fun interface AscentGbcRegionFilter {
    fun allows(x: Int, y: Int): Boolean
}

/**
 * Source csb.m17417m + csb.m17418n scanline lookup state.
 *
 * [rowXSegments] is keyed by y + [pageOffset]. Each source int[] segment stores its inclusive
 * left/right x limits at indexes 1 and 2. [topByX]/[bottomByX] are indexed by x - bounds.left.
 * The source uses strict x comparisons for the per-row min/max envelope.
 */
internal class AscentCsbScanlineGeometry(
    private val bounds: Rect,
    private val pageOffset: Int,
    private val topByX: IntArray,
    private val bottomByX: IntArray,
    private val minXByRow: Map<Int, Int>,
    private val maxXByRow: Map<Int, Int>,
    private val rowXSegments: Map<Int, List<IntArray>>,
) {
    init {
        require(topByX.size == bounds.width() && bottomByX.size == bounds.width()) {
            "Scanline edge arrays must match the source region width"
        }
        require(bounds.width() >= 0) { "Scanline bounds cannot have a negative width" }
    }

    /** Literal port of csb.m17417m: find a row's inclusive x segment. */
    fun inRowSegments(x: Int, y: Int): Boolean {
        val segments = rowXSegments[y + pageOffset] ?: return false
        return segments.any { segment ->
            segment.size > 2 && x >= segment[1] && x <= segment[2]
        }
    }

    /** Literal port of csb.m17418n: vertical per-column range plus strict row envelope. */
    fun inColumnAndRowEnvelope(x: Int, y: Int): Boolean {
        val column = x - bounds.left
        if (column !in topByX.indices) return false
        if (y < topByX[column] || y > bottomByX[column]) return false

        val minX = minXByRow[y] ?: Int.MAX_VALUE
        val maxX = maxXByRow[y] ?: Int.MIN_VALUE
        return x > minX && x < maxX
    }
}

/**
 * qrb.a(II)Z: true when the point belongs to either source geometry list or the CSB scanline
 * envelope. This is the first optional mask supplied to gbc.f.
 */
internal class AscentQrbFilter(
    private val primaryRects: List<Rect>,
    private val scanlines: AscentCsbScanlineGeometry,
    private val secondaryRects: List<Rect>,
) : AscentGbcRegionFilter {
    override fun allows(x: Int, y: Int): Boolean =
        primaryRects.any { it.contains(x, y) } ||
            scanlines.inColumnAndRowEnvelope(x, y) ||
            secondaryRects.any { it.contains(x, y) }
}

/**
 * rrb.a(II)Z, directly following rrb.smali:
 * accept either rectangle list immediately; otherwise, if the source row-scanline matches,
 * accept when the point is inside the anchor Rect OR outside every additional run Rect.
 * The alternate branch requires the optional clip Rect and the csb.m17418n column envelope.
 */
internal class AscentRrbFilter(
    private val primaryRects: List<Rect>,
    private val secondaryRects: List<Rect>,
    private val rowSegments: AscentCsbScanlineGeometry,
    private val anchorRect: Rect,
    private val additionalRects: List<Rect>,
    private val optionalClip: Rect?,
    private val columnEnvelope: AscentCsbScanlineGeometry,
) : AscentGbcRegionFilter {
    override fun allows(x: Int, y: Int): Boolean {
        if (primaryRects.any { it.contains(x, y) }) return true
        if (secondaryRects.any { it.contains(x, y) }) return true

        if (rowSegments.inRowSegments(x, y) &&
            (anchorRect.contains(x, y) || additionalRects.none { it.contains(x, y) })
        ) {
            return true
        }

        return optionalClip?.contains(x, y) == true &&
            columnEnvelope.inColumnAndRowEnvelope(x, y)
    }
}

/** srb.a(II)Z: source row-segment acceptance, excluding any listed Rect. */
internal class AscentSrbFilter(
    private val scanlines: AscentCsbScanlineGeometry,
    private val excludedRects: List<Rect>,
) : AscentGbcRegionFilter {
    override fun allows(x: Int, y: Int): Boolean =
        scanlines.inRowSegments(x, y) && excludedRects.none { it.contains(x, y) }
}

/**
 * Provisional urb predicate inferred from its CSB constructor fields and gbc call site.
 * The urb.smali body is absent from the diagnostic DEX tree; this is not accepted as a literal port.
 */
internal class AscentUrbFilter(
    private val paddedRects: List<Rect>,
    private val optionalRect: Rect?,
) : AscentGbcRegionFilter {
    override fun allows(x: Int, y: Int): Boolean =
        paddedRects.any { it.contains(x, y) } || optionalRect?.contains(x, y) == true
}

/**
 * Provisional vrb predicate inferred from its stored Rect and CSB call site.
 * The vrb.smali body is absent from the diagnostic DEX tree; verify before production wiring.
 */
internal class AscentVrbFilter(
    private val rect: Rect,
) : AscentGbcRegionFilter {
    override fun allows(x: Int, y: Int): Boolean = rect.contains(x, y)
}
