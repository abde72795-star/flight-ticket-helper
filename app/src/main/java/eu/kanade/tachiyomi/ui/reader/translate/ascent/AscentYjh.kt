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
    val n: List<Any>?,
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

    data class LayoutRectOverride(
        val region: AscentZrb,
        val rect: Rect,
    )

    data class Result(
        val region: AscentZrb,
        /** One entry for every recursive zrb whose source yjh.s was non-null. */
        val layoutRectOverrides: List<LayoutRectOverride>,
    ) {
        /** Root convenience property matching the first woh.a1 result. */
        val layoutRectOverride: Rect?
            get() = layoutRectOverrides.firstOrNull { it.region === region }?.let { Rect(it.rect) }

        /** woh.V2(zrb): q1 override when present, otherwise zrb.e. */
        fun layoutRect(target: AscentZrb): Rect =
            Rect(layoutRectOverrides.firstOrNull { it.region === target }?.rect ?: target.e)

        fun layoutRect(): Rect = layoutRect(region)
    }

    fun create(
        source: AscentYjh,
        name: String,
        scale: Float,
    ): Result {
        val overrides = ArrayList<LayoutRectOverride>()
        val root = createRegion(source, name, scale, overrides)
        return Result(root, overrides)
    }

    private fun createRegion(
        source: AscentYjh,
        name: String,
        scale: Float,
        overrides: MutableList<LayoutRectOverride>,
    ): AscentZrb {
        val children = source.r.map { child ->
            createRegion(child, name = "", scale = 1.0f, overrides = overrides)
        }
        val zrb = AscentZrb(
            a = name,
            b = source.c.map { it.copyOf() },
            c = Rect(source.d),
            d = Rect(source.e),
            e = Rect(source.s ?: source.b),
            f = source.h,
            g = source.i,
            h = source.f,
            i = source.g,
            j = source.j,
            k = source.k,
            l = source.l.map { Rect(it) },
            m = source.m,
            n = scale,
            o = null,
            p = children,
        )
        source.s?.let { overrides += LayoutRectOverride(zrb, Rect(source.b)) }
        return zrb
    }
}
