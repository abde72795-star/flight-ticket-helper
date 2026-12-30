package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect

/**
 * Kotlin representation of the complete original zrb constructor.
 *
 * The letters a..p intentionally preserve the source field identity until each field's
 * rendering/layout role has been independently traced. This avoids assigning guessed
 * semantics to obfuscated fields while keeping the complete source payload available.
 *
 * Source: zrb.java, chromium-ChromePublic.aab-stable-805903978,
 * blob 651f937cb549f9edd760dbc93b082b365a95b1bf.
 */
internal data class AscentZrb(
    val a: String,
    val b: List<IntArray>,
    val c: Rect,
    val d: Rect,
    val e: Rect,
    val f: Int,
    val g: Boolean,
    val h: Int,
    val i: Int,
    val j: Boolean,
    val k: Int,
    val l: List<Rect>,
    val m: Float,
    val n: Float,
    val o: Rect?,
    /** csb.z casts every zrb.p entry back to zrb; this is not an arbitrary metadata list. */
    val p: List<AscentZrb>,
) {
    /** Maps the background fields read by csb.m17416l, including every child in zrb.p. */
    fun toBackgroundState(pageOffset: Int): AscentCsbBackgroundState =
        AscentCsbBackgroundState(
            mainArea = Rect(e),
            sourceRects = l.map { Rect(it) },
            scanlineBounds = Rect(d),
            scanlineRuns = b.map { it.copyOf() },
            lineScale = f,
            pageOffset = pageOffset,
            isArt = j,
            buildRunRectangles = g,
            optionalClip = o?.let(::Rect),
            backgroundOverride = h,
            nestedRegions = p.map { it.toBackgroundState(pageOffset) },
        )
}
