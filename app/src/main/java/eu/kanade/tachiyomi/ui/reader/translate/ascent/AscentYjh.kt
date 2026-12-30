package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Rect

/**
 * Complete input shape consumed by woh.a1(Lyjh, name, scale).
 *
 * The field names retain the original yjh identity so the conversion remains auditable against
 * the DEX. The a/n/o/p/q/t fields are carried for payload completeness; woh.a1 does not read them.
 */
internal data class AscentYjh(
    val a: String,
    val b: Rect,
    val c: List<IntArray>,
    val d: Rect,
    val e: Rect,
    val f: Int,
    val g: Int,
    val h: Int,
    val i: Boolean,
    val j: Boolean,
    val k: Int,
    val l: List<Rect>,
    val m: Float,
    val n: List<Any>,
    val o: Float,
    val p: Boolean,
    val q: Int,
    val r: List<AscentYjh>,
    val s: Rect?,
    val t: Boolean,
)

/**
 * Exact constructor adapter for woh.a1(Lyjh, String, float).
 *
 * zrb.e uses yjh.s when present, otherwise yjh.b. zrb.o is null in the source constructor.
 * When yjh.s exists, woh stores a separate q1 entry mapping the resulting zrb to a copy of yjh.b;
 * [layoutRectOverride] represents that optional mapping. Child yjh regions are recursively
 * converted with an empty name and scale 1.0f.
 */
internal object AscentZrbFactory {

    data class Result(
        val region: AscentZrb,
        val layoutRectOverride: Rect?,
    ) {
        /** woh.V2(zrb): q1 override when present, otherwise zrb.e. */
        fun layoutRect(): Rect = Rect(layoutRectOverride ?: region.e)
    }

    fun create(
        source: AscentYjh,
        name: String,
        scale: Float,
    ): Result {
        val children = source.r.map { child ->
            create(child, name = "", scale = 1.0f).region
        }
        val zrb = AscentZrb(
            a = name,
            b = source.c.map(IntArray::copyOf),
            c = Rect(source.d),
            d = Rect(source.e),
            e = Rect(source.s ?: source.b),
            f = source.h,
            g = source.i,
            h = source.f,
            i = source.g,
            j = source.j,
            k = source.k,
            l = source.l.map(::Rect),
            m = source.m,
            n = scale,
            o = null,
            p = children,
        )
        val layoutRectOverride = source.s?.let { Rect(source.b) }
        return Result(zrb, layoutRectOverride)
    }
}
