package eu.kanade.tachiyomi.ui.reader.translate.ui

// KMK -->
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/** How long one turn of every frame animation takes; each motion repeats a whole number of times per turn. */
internal const val FRAME_LOOP_MS = 6000

private const val TAU = 6.2831855f

/** The three looks of a selection frame: working (mana), translated (seal) and failed (embers). */
internal enum class FrameStyle { MANA, SEAL, EMBERS }

/**
 * The outline a user drew, tidied into a closed loop of evenly spaced points, so that every effect can run along
 * it whatever its shape is: a circle, a heart, a rectangle or a scribble.
 */
internal class FrameShape private constructor(val points: List<Offset>) {
    private val count = points.size
    val centre: Offset
    val radius: Float
    private val outward: List<Offset>
    private val insets = HashMap<Int, FrameShape>()

    init {
        var sumX = 0f
        var sumY = 0f
        points.forEach {
            sumX += it.x
            sumY += it.y
        }
        centre = Offset(sumX / count, sumY / count)
        radius = points.maxOf { (it - centre).getDistance() }
        var area = 0f
        for (i in 0 until count) {
            val a = points[i]
            val b = points[(i + 1) % count]
            area += a.x * b.y - b.x * a.y
        }
        val sign = if (area >= 0f) 1f else -1f
        outward = List(count) { i ->
            val tangent = points[(i + 1) % count] - points[(i + count - 1) % count]
            val length = tangent.getDistance()
            if (length <= 0f) Offset(0f, -1f) else Offset(tangent.y / length * sign, -tangent.x / length * sign)
        }
    }

    /** The closed outline as a path. */
    val outline: Path by lazy {
        Path().apply {
            moveTo(points[0].x, points[0].y)
            for (i in 1 until count) lineTo(points[i].x, points[i].y)
            close()
        }
    }

    /** Where the left-, right-, top- and bottom-most points lie, as positions along the outline. */
    val extremes: List<Float> by lazy {
        listOf(
            points.indices.minByOrNull { points[it].y },
            points.indices.maxByOrNull { points[it].x },
            points.indices.maxByOrNull { points[it].y },
            points.indices.minByOrNull { points[it].x },
        ).map { (it ?: 0).toFloat() / count }
    }

    /** The point at [position], a fraction of the way round the outline; any number wraps round. */
    fun at(position: Float): Offset {
        val scaled = (position - floor(position)) * count
        val index = scaled.toInt().coerceAtMost(count - 1)
        return lerp(points[index], points[(index + 1) % count], scaled - index)
    }

    /** The direction pointing away from the inside of the shape at [position]. */
    fun outwardAt(position: Float): Offset {
        val scaled = (position - floor(position)) * count
        return outward[scaled.toInt().coerceAtMost(count - 1)]
    }

    /** The stretch of the outline of the given fraction of its length, starting at [start]. */
    fun segment(start: Float, length: Float, steps: Int = 28): Path = Path().apply {
        val first = at(start)
        moveTo(first.x, first.y)
        for (step in 1..steps) {
            val next = at(start + length * step / steps)
            lineTo(next.x, next.y)
        }
    }

    /** The same shape drawn [distance] pixels further inside. */
    fun inset(distance: Float): FrameShape = insets.getOrPut((distance * 4f).toInt()) {
        FrameShape(List(count) { points[it] - outward[it] * distance })
    }

    companion object {
        private const val SAMPLES = 160

        /** Tidies the drawn [outline] (x, y pairs); without one the frame follows the rectangle [bounds]. */
        fun of(outline: List<Float>, bounds: RectF, padding: Float): FrameShape {
            val drawn = outline.size >= 6
            val raw = if (drawn) {
                List(outline.size / 2) { Offset(outline[it * 2], outline[it * 2 + 1]) }
            } else {
                rectangle(bounds, padding)
            }
            val tidied = resample(raw, SAMPLES)
            val usable = if (tidied.size >= 3) tidied else resample(rectangle(bounds, padding), SAMPLES)
            return FrameShape(smooth(usable, if (drawn) 4 else 7))
        }

        private fun rectangle(bounds: RectF, padding: Float) = listOf(
            Offset(bounds.left - padding, bounds.top - padding),
            Offset(bounds.right + padding, bounds.top - padding),
            Offset(bounds.right + padding, bounds.bottom + padding),
            Offset(bounds.left - padding, bounds.bottom + padding),
        )

        /** [count] points spaced evenly along the closed polyline through [source]. */
        fun resample(source: List<Offset>, count: Int): List<Offset> {
            if (source.size < 2) return source
            val closed = source + source.first()
            val cumulative = FloatArray(closed.size)
            for (i in 1 until closed.size) {
                cumulative[i] = cumulative[i - 1] + (closed[i] - closed[i - 1]).getDistance()
            }
            val total = cumulative.last()
            if (total <= 0f) return source
            val result = ArrayList<Offset>(count)
            var segment = 1
            for (k in 0 until count) {
                val target = total * k / count
                while (segment < closed.size - 1 && cumulative[segment] < target) segment++
                val start = cumulative[segment - 1]
                val span = cumulative[segment] - start
                val fraction = if (span > 0f) (target - start) / span else 0f
                result.add(lerp(closed[segment - 1], closed[segment], fraction))
            }
            return result
        }

        /** Rounds off the jitter of a hand-drawn loop. */
        fun smooth(points: List<Offset>, passes: Int): List<Offset> {
            var current = points
            repeat(passes) {
                val previous = current
                val size = previous.size
                current = List(size) { i ->
                    (previous[(i + size - 1) % size] + previous[i] * 2f + previous[(i + 1) % size]) / 4f
                }
            }
            return current
        }
    }
}

/** Draws the frame of [style] along [shape]; [time] runs from 0 to 1 and then starts again without a jump. */
internal fun DrawScope.drawFrame(style: FrameStyle, shape: FrameShape, time: Float) {
    when (style) {
        FrameStyle.MANA -> drawMana(shape, time)
        FrameStyle.SEAL -> drawSeal(shape, time)
        FrameStyle.EMBERS -> drawEmbers(shape, time)
    }
}

/** The glowing trace shown while the user is still drawing. */
internal fun DrawScope.drawLiveTrace(path: Path, head: Offset?) {
    glow(path, MANA_DEEP, listOf(14f to 0.10f, 8f to 0.18f, 5f to 0.30f))
    drawPath(path, MANA_CORE, style = roundStroke(3f))
    drawPath(path, MANA_PALE, style = roundStroke(1.2f))
    if (head != null) orb(head, px(3.5f), MANA_CORE, MANA_PALE, 1f)
}

private val MANA_CORE = Color(0xFFB88AFF)
private val MANA_DEEP = Color(0xFF7B3FF2)
private val MANA_PALE = Color(0xFFEBDDFF)
private val MANA_SPARK = Color(0xFF8FE9FF)

private val SEAL_GOLD = Color(0xFFFFC94D)
private val SEAL_DEEP = Color(0xFFD9A62E)
private val SEAL_PALE = Color(0xFFFFF1B8)

private val EMBER_RED = Color(0xFFFF4D5A)
private val EMBER_DEEP = Color(0xFFB3202E)
private val EMBER_FIRE = Color(0xFFFF9A5A)

/** A vortex of mana: a beaded rune line, comets circling it, motes drawn inwards and a slowly turning mist. */
private fun DrawScope.drawMana(shape: FrameShape, time: Float) {
    val path = shape.outline
    clipPath(path) {
        rotate(degrees = 360f * time, pivot = shape.centre) {
            drawCircle(
                brush = Brush.sweepGradient(
                    0f to MANA_DEEP.copy(alpha = 0f),
                    0.18f to MANA_CORE.copy(alpha = 0.26f),
                    0.5f to MANA_DEEP.copy(alpha = 0f),
                    0.72f to MANA_SPARK.copy(alpha = 0.14f),
                    1f to MANA_DEEP.copy(alpha = 0f),
                    center = shape.centre,
                ),
                radius = shape.radius + px(6f),
                center = shape.centre,
            )
        }
    }
    glow(path, MANA_DEEP, listOf(16f to 0.10f, 10f to 0.16f, 6f to 0.26f))
    drawPath(path, MANA_CORE, style = roundStroke(3f))
    drawPath(path, MANA_PALE, alpha = 0.95f, style = roundStroke(1.2f))

    val period = px(13f)
    drawPath(
        path,
        MANA_SPARK,
        style = Stroke(
            width = px(3.4f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(px(0.1f), period - px(0.1f)), -time * period * 8f),
        ),
    )

    val comets = listOf(Triple(0f, 1f, MANA_PALE), Triple(0.34f, 1f, MANA_SPARK), Triple(0.67f, -1f, MANA_PALE))
    comets.forEach { (offset, direction, colour) ->
        val head = time * 2f * direction + offset
        for (step in 14 downTo 0) {
            val fade = 1f - step / 15f
            orb(shape.at(head - step * 0.006f * direction), px(0.8f + 3.2f * fade), MANA_CORE, colour, fade * fade)
        }
    }

    for (i in 0 until 16) {
        val phase = time * 3f + noise(i * 7 + 1)
        val life = phase - floor(phase)
        val base = noise(i * 13 + 5 + (floor(phase).toInt() % 3) * 31)
        val inward = shape.outwardAt(base) * -1f
        val at = shape.at(base) + inward * (life * px(26f))
        val strength = sin(TAU / 2f * life)
        drawCircle(MANA_PALE.copy(alpha = strength * 0.85f), px(0.9f + 1.4f * noise(i * 3 + 9)), at)
    }

    for (i in 0 until 5) {
        val twinkle = max(0f, sin(TAU * (time * 3f + noise(i + 40))))
        val strength = twinkle * twinkle * twinkle
        glint(shape.at(noise(i * 17 + 3)), px(3f + 5f * strength), MANA_PALE, strength)
    }
}

/** A steady gold seal: a gleam sweeping round it, a ring of runes inside and sparks floating away. */
private fun DrawScope.drawSeal(shape: FrameShape, time: Float) {
    val path = shape.outline
    drawPath(path, SEAL_GOLD.copy(alpha = 0.08f))
    glow(path, SEAL_DEEP, listOf(14f to 0.10f, 8f to 0.16f, 5f to 0.24f))
    drawPath(path, SEAL_GOLD, style = roundStroke(3f))
    drawPath(path, SEAL_PALE, alpha = 0.9f, style = roundStroke(1.1f))

    val period = px(8f)
    drawPath(
        shape.inset(px(7f)).outline,
        SEAL_PALE.copy(alpha = 0.75f),
        style = Stroke(
            width = px(2f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(px(0.1f), period - px(0.1f)), time * period * 6f),
        ),
    )

    val gleams = listOf(time to 0.14f, time + 0.5f to 0.07f)
    gleams.forEach { (start, length) ->
        val gleam = shape.segment(start, length)
        glow(gleam, SEAL_PALE, listOf(9f to 0.18f, 5f to 0.30f))
        drawPath(gleam, SEAL_PALE, style = roundStroke(2.4f))
    }

    for (i in 0 until 12) {
        val phase = time * 3f + noise(i * 5 + 2)
        val life = phase - floor(phase)
        val base = noise(i * 11 + 7 + (floor(phase).toInt() % 3) * 29)
        val at = shape.at(base) + shape.outwardAt(base) * (life * px(18f))
        orb(at, px(0.8f + 1.2f * noise(i + 70)), SEAL_GOLD, SEAL_PALE, (1f - life) * 0.9f)
    }

    shape.extremes.forEachIndexed { index, position ->
        val twinkle = max(0f, sin(TAU * (time * 3f + index * 0.25f)))
        val strength = twinkle * twinkle
        glint(shape.at(position), px(3f + 6f * strength), SEAL_PALE, 0.35f + 0.65f * strength)
    }
}

/** A frame that did not hold: a flickering, broken line, cracks running inwards and embers falling off it. */
private fun DrawScope.drawEmbers(shape: FrameShape, time: Float) {
    val path = shape.outline
    val flicker = 0.8f + 0.12f * sin(TAU * time * 17f) + 0.08f * sin(TAU * time * 29f)
    drawPath(path, EMBER_RED.copy(alpha = 0.07f))
    glow(path, EMBER_DEEP, listOf(12f to 0.10f * flicker, 6f to 0.20f * flicker))

    val pattern = floatArrayOf(22f, 5f, 8f, 4f, 30f, 7f).map { px(it) }.toFloatArray()
    val patternLength = pattern.sum()
    drawPath(
        path,
        EMBER_RED.copy(alpha = flicker),
        style = Stroke(
            width = px(3f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = PathEffect.dashPathEffect(pattern, time * patternLength),
        ),
    )
    drawPath(
        path,
        EMBER_FIRE.copy(alpha = 0.8f),
        style = Stroke(
            width = px(1.1f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = PathEffect.dashPathEffect(pattern, time * patternLength + patternLength / 2f),
        ),
    )

    for (i in 0 until 5) {
        val position = noise(i * 23 + 4)
        val start = shape.at(position)
        val inward = shape.outwardAt(position) * -1f
        val side = Offset(-inward.y, inward.x)
        val length = px(12f + 10f * noise(i * 5 + 2))
        val crack = Path().apply {
            moveTo(start.x, start.y)
            for (step in 1..4) {
                val along = length * step / 4f
                val jitter = px(4f) * (if (step % 2 == 0) 1f else -1f) * (0.6f + noise(i * 11 + step))
                lineTo(start.x + inward.x * along + side.x * jitter, start.y + inward.y * along + side.y * jitter)
            }
        }
        val blink = max(0f, sin(TAU * (time * 5f + noise(i + 90))))
        drawPath(crack, EMBER_FIRE.copy(alpha = 0.35f + 0.55f * blink), style = roundStroke(1.3f))
    }

    for (i in 0 until 12) {
        val phase = time * 3f + noise(i * 7 + 1)
        val life = phase - floor(phase)
        val base = noise(i * 13 + 5 + (floor(phase).toInt() % 3) * 31)
        val sway = sin(TAU * (life * 1.5f + noise(i + 50))) * px(5f)
        val at = shape.at(base) + Offset(sway, life * px(30f))
        orb(at, px(1.2f + 0.8f * noise(i + 60)) * (1f - 0.4f * life), EMBER_RED, EMBER_FIRE, 1f - life)
    }
}

private fun DrawScope.px(value: Float): Float = value.dp.toPx()

private fun DrawScope.roundStroke(width: Float) =
    Stroke(width = px(width), cap = StrokeCap.Round, join = StrokeJoin.Round)

/** Soft layered strokes, widest and faintest first; each pair is the width in dp and the opacity. */
private fun DrawScope.glow(path: Path, colour: Color, layers: List<Pair<Float, Float>>) {
    layers.forEach { (width, alpha) -> drawPath(path, colour.copy(alpha = alpha), style = roundStroke(width)) }
}

/** A small glowing ball. */
private fun DrawScope.orb(at: Offset, radius: Float, glowColour: Color, coreColour: Color, strength: Float) {
    if (strength <= 0.01f) return
    drawCircle(glowColour.copy(alpha = 0.18f * strength), radius * 2.6f, at)
    drawCircle(glowColour.copy(alpha = 0.45f * strength), radius * 1.6f, at)
    drawCircle(coreColour.copy(alpha = strength), radius, at)
}

/** A four-pointed twinkle. */
private fun DrawScope.glint(at: Offset, size: Float, colour: Color, strength: Float) {
    if (strength <= 0.02f) return
    val line = colour.copy(alpha = strength.coerceAtMost(1f))
    drawLine(line, at - Offset(size, 0f), at + Offset(size, 0f), px(1.4f), StrokeCap.Round)
    drawLine(line, at - Offset(0f, size), at + Offset(0f, size), px(1.4f), StrokeCap.Round)
    drawCircle(colour.copy(alpha = 0.35f * strength.coerceAtMost(1f)), size * 0.5f, at)
}

/** A repeatable pseudo-random number in [0, 1) for [seed], so that effects keep their places between frames. */
internal fun noise(seed: Int): Float {
    var h = seed * 374761393 + 668265263
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0xFFFFFF) / 16777216f
}
// KMK <--
