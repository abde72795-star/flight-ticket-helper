package eu.kanade.presentation.theme.kotori

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.random.Random
import tachiyomi.presentation.core.components.BadgeGroup

// KMK -->
/**
 * One look for everything drawn around covers, chips and menus on a source's browse screen.
 * A different one is picked each time the screen is entered, with no setting and no button.
 */
enum class KotoriVariant {
    /** Glass drop, pointed at the top. */
    Droplet,

    /** Cut gem with chamfered corners. */
    Gem,

    /** Arched portal. */
    Arch,

    /** Diagonal clipped corners. */
    Cyber,

    /** Soft glass card. */
    Glass,
    ;

    internal fun framePath(width: Float, height: Float): Path = Path().apply {
        when (this@KotoriVariant) {
            Droplet -> {
                moveTo(width * 0.5f, 0f)
                cubicTo(width * 0.5f, height * 0.12f, width, height * 0.36f, width, height * 0.68f)
                cubicTo(width, height * 0.88f, width * 0.78f, height, width * 0.5f, height)
                cubicTo(width * 0.22f, height, 0f, height * 0.88f, 0f, height * 0.68f)
                cubicTo(0f, height * 0.36f, width * 0.5f, height * 0.12f, width * 0.5f, 0f)
                close()
            }
            Gem -> chamfered(width, height, minOf(width * 0.2f, height * 0.14f), diagonal = false)
            Cyber -> chamfered(width, height, minOf(width * 0.22f, height * 0.16f), diagonal = true)
            Arch -> addRoundRect(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = width,
                    bottom = height,
                    topLeftCornerRadius = CornerRadius(width / 2f),
                    topRightCornerRadius = CornerRadius(width / 2f),
                    bottomRightCornerRadius = CornerRadius(width * 0.14f),
                    bottomLeftCornerRadius = CornerRadius(width * 0.14f),
                ),
            )
            Glass -> addRoundRect(RoundRect(0f, 0f, width, height, CornerRadius(width * 0.12f)))
        }
    }

    /** Chips and buttons that sit above the grid. */
    fun chipShape(): Shape = when (this) {
        Droplet, Arch -> RoundedCornerShape(percent = 50)
        Gem -> ChamferShape(8.dp, diagonal = false)
        Cyber -> ChamferShape(8.dp, diagonal = true)
        Glass -> KotoriShapes.pill
    }

    /** Overflow and display-mode popups. */
    fun menuShape(): Shape = when (this) {
        Droplet -> RoundedCornerShape(26.dp)
        Arch -> RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomEnd = 12.dp, bottomStart = 12.dp)
        Gem -> ChamferShape(14.dp, diagonal = false)
        Cyber -> ChamferShape(14.dp, diagonal = true)
        Glass -> KotoriShapes.menu
    }

    internal val frameShape: Shape get() = shapes.getValue(this)

    private companion object {
        val shapes: Map<KotoriVariant, Shape> = entries.associateWith { FrameShape(it) }
    }
}

private fun Path.chamfered(width: Float, height: Float, cut: Float, diagonal: Boolean) {
    if (diagonal) {
        moveTo(cut, 0f)
        lineTo(width, 0f)
        lineTo(width, height - cut)
        lineTo(width - cut, height)
        lineTo(0f, height)
        lineTo(0f, cut)
    } else {
        moveTo(cut, 0f)
        lineTo(width - cut, 0f)
        lineTo(width, cut)
        lineTo(width, height - cut)
        lineTo(width - cut, height)
        lineTo(cut, height)
        lineTo(0f, height - cut)
        lineTo(0f, cut)
    }
    close()
}

private class FrameShape(private val variant: KotoriVariant) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(variant.framePath(size.width, size.height))
}

/** A rectangle with its corners cut off: all four, or only top-start and bottom-end when [diagonal]. */
private class ChamferShape(private val cut: Dp, private val diagonal: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val px = with(density) { cut.toPx() }.coerceAtMost(minOf(size.width, size.height) / 2f)
        return Outline.Generic(Path().apply { chamfered(size.width, size.height, px, diagonal) })
    }
}

/** The variant of the screen being drawn; null everywhere else, so other screens keep the standard look. */
val LocalKotoriVariant = staticCompositionLocalOf<KotoriVariant?> { null }

/**
 * A random variant that lasts as long as this screen does (rotation keeps it); entering the screen again picks anew.
 */
@Composable
fun rememberRandomKotoriVariant(): KotoriVariant = rememberSaveable { KotoriVariant.entries.random() }

/** The element a cover's glow belongs to; each one draws its own flourish around the frame. */
private enum class Aura { Electric, Flame, Wisp, Sparkle, Bubbles, Ice }

private class Neon(val colour: Color, val aura: Aura)

/** Neon colours handed out to covers by their id, so the same cover always glows the same colour. */
private val GlowPalette = listOf(
    Neon(Color(0xFF38BDF8), Aura.Electric),
    Neon(Color(0xFFF472B6), Aura.Sparkle),
    Neon(Color(0xFFA78BFA), Aura.Wisp),
    Neon(Color(0xFFFB923C), Aura.Flame),
    Neon(Color(0xFF4ADE80), Aura.Bubbles),
    Neon(Color(0xFFF87171), Aura.Flame),
    Neon(Color(0xFFFACC15), Aura.Sparkle),
    Neon(Color(0xFF2DD4BF), Aura.Ice),
    Neon(Color(0xFF60A5FA), Aura.Electric),
    Neon(Color(0xFFC084FC), Aura.Wisp),
    Neon(Color(0xFF22D3EE), Aura.Ice),
    Neon(Color(0xFFA3E635), Aura.Bubbles),
)

private fun neonFor(seed: Long): Neon = GlowPalette[(seed xor (seed ushr 32)).toInt().mod(GlowPalette.size)]

fun kotoriGlowColour(seed: Long): Color = neonFor(seed).colour

/** The colour next to [colour] on the wheel, so a rim can shift from one hue into a neighbour. */
private fun neighbour(colour: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(colour.toArgb(), hsv)
    hsv[0] = (hsv[0] + 40f) % 360f
    return Color(android.graphics.Color.HSVToColor(hsv))
}

private val GlowLayers = listOf(16f to 0.07f, 10f to 0.12f, 5f to 0.22f)

/** A soft coloured halo drawn outside the outline of [shape]. */
fun Modifier.kotoriOutlineGlow(shape: Shape, colour: Color): Modifier = drawBehind {
    val outline = shape.createOutline(size, layoutDirection, this)
    GlowLayers.forEach { (width, alpha) ->
        drawOutline(outline, colour.copy(alpha = alpha), style = Stroke(width = width.dp.toPx()))
    }
}

/** A gradient hairline in [colour], bright at the corners and softer between. */
fun Modifier.kotoriRim(shape: Shape, colour: Color, width: Dp = 1.5.dp): Modifier = border(
    width = width,
    brush = Brush.linearGradient(listOf(colour, colour.copy(alpha = 0.4f), colour)),
    shape = shape,
)

private fun DrawScope.sparkle(centre: Offset, radius: Float, colour: Color) {
    val waist = radius * 0.28f
    val path = Path().apply {
        moveTo(centre.x, centre.y - radius)
        lineTo(centre.x + waist, centre.y - waist)
        lineTo(centre.x + radius, centre.y)
        lineTo(centre.x + waist, centre.y + waist)
        lineTo(centre.x, centre.y + radius)
        lineTo(centre.x - waist, centre.y + waist)
        lineTo(centre.x - radius, centre.y)
        lineTo(centre.x - waist, centre.y - waist)
        close()
    }
    drawPath(path, colour)
}

/** Flourishes just outside the frame, placed by [seed] so a cover always looks the same. */
private fun DrawScope.drawAura(aura: Aura, colour: Color, seed: Long) {
    val random = Random(seed)
    val w = size.width
    val h = size.height
    val unit = 1.dp.toPx()
    val bright = lerp(colour, Color.White, 0.55f)
    when (aura) {
        Aura.Electric -> repeat(3) { i ->
            val left = random.nextBoolean()
            val dir = if (left) -1f else 1f
            var x = if (left) 0f else w
            var y = h * (0.12f + 0.28f * i + random.nextFloat() * 0.08f)
            val bolt = Path().apply {
                moveTo(x, y)
                repeat(4) { step ->
                    x += dir * (3f + random.nextFloat() * 4f) * unit
                    y += (4f + random.nextFloat() * 6f) * unit * (if (step % 2 == 0) 1f else -0.4f)
                    lineTo(x, y)
                }
            }
            drawPath(bolt, colour.copy(alpha = 0.35f), style = Stroke(width = 5f * unit, join = StrokeJoin.Round))
            drawPath(bolt, bright, style = Stroke(width = 1.5f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Aura.Flame -> repeat(6) { i ->
            val left = i % 2 == 0
            val d = if (left) -1f else 1f
            val x = if (left) 0f else w
            val y = h * (0.4f + 0.12f * (i / 2) + random.nextFloat() * 0.05f)
            val tip = (9f + random.nextFloat() * 8f) * unit
            val flame = Path().apply {
                moveTo(x, y)
                cubicTo(
                    x + d * tip * 0.2f,
                    y - tip * 0.3f,
                    x + d * tip * 0.9f,
                    y - tip * 0.5f,
                    x + d * tip * 0.5f,
                    y - tip * 1.3f,
                )
                cubicTo(x + d * tip * 0.1f, y - tip * 0.7f, x - d * tip * 0.1f, y - tip * 0.4f, x, y + tip * 0.2f)
                close()
            }
            drawPath(flame, colour.copy(alpha = 0.55f))
            drawPath(flame, bright.copy(alpha = 0.7f), style = Stroke(width = unit))
        }
        Aura.Wisp -> repeat(3) { i ->
            val left = i % 2 == 0
            val d = if (left) -1f else 1f
            val x = if (left) 0f else w
            val y = h * (0.18f + 0.26f * i)
            val wisp = Path().apply {
                moveTo(x, y)
                cubicTo(
                    x + d * 10f * unit,
                    y + h * 0.08f,
                    x - d * 2f * unit,
                    y + h * 0.16f,
                    x + d * 8f * unit,
                    y + h * 0.26f,
                )
            }
            drawPath(wisp, colour.copy(alpha = 0.5f), style = Stroke(width = 2.5f * unit, cap = StrokeCap.Round))
            drawPath(wisp, bright.copy(alpha = 0.8f), style = Stroke(width = 0.8f * unit, cap = StrokeCap.Round))
        }
        Aura.Sparkle -> repeat(4) { i ->
            val x = if (i % 2 == 0) -2f * unit else w + 2f * unit
            val y = h * (0.1f + 0.26f * i + random.nextFloat() * 0.1f)
            sparkle(Offset(x, y), (3f + random.nextFloat() * 3f) * unit, bright)
        }
        Aura.Bubbles -> repeat(5) { i ->
            val jitter = random.nextFloat() * 6f * unit
            val x = if (i % 2 == 0) jitter - 4f * unit else w + jitter - 2f * unit
            val y = h * (0.1f + 0.18f * i + random.nextFloat() * 0.08f)
            val radius = (2f + random.nextFloat() * 2.5f) * unit
            drawCircle(bright.copy(alpha = 0.75f), radius, Offset(x, y), style = Stroke(width = unit))
        }
        Aura.Ice -> repeat(4) { i ->
            val x = if (i % 2 == 0) -2f * unit else w + 2f * unit
            val y = h * (0.15f + 0.22f * i + random.nextFloat() * 0.06f)
            val r = (3f + random.nextFloat() * 3f) * unit
            val shard = Path().apply {
                moveTo(x, y - r * 1.6f)
                lineTo(x + r, y)
                lineTo(x, y + r * 1.6f)
                lineTo(x - r, y)
                close()
            }
            drawPath(shard, colour.copy(alpha = 0.5f))
            drawPath(shard, bright, style = Stroke(width = unit))
        }
    }
}

/**
 * Frames a cover in the shape of [variant]: a two-hue neon rim, an inner bevel, a halo with the flourishes of its
 * colour's element, a glossy highlight, and the touches that belong to the variant itself.
 */
fun Modifier.kotoriCoverFrame(variant: KotoriVariant, colour: Color, seed: Long = 0L): Modifier {
    val shape = variant.frameShape
    val neon = GlowPalette.firstOrNull { it.colour == colour }
    val second = neighbour(colour)
    return this
        .drawBehind {
            if (neon != null) drawAura(neon.aura, colour, seed)
            val unit = 1.dp.toPx()
            if (variant == KotoriVariant.Droplet || variant == KotoriVariant.Gem) {
                rotate(-16f) {
                    drawOval(
                        color = second.copy(alpha = 0.75f),
                        topLeft = Offset(-size.width * 0.05f, size.height * 0.41f),
                        size = Size(size.width * 1.1f, size.height * 0.18f),
                        style = Stroke(width = 1.4f * unit),
                    )
                }
            }
            if (variant == KotoriVariant.Arch) {
                val radius = size.width * 0.06f
                val medallion = Offset(size.width / 2f, radius + 2f * unit)
                drawCircle(second, radius, medallion)
                drawCircle(Color.White.copy(alpha = 0.85f), radius, medallion, style = Stroke(width = unit))
            }
        }
        .kotoriOutlineGlow(shape, colour)
        .clip(shape)
        .border(
            width = 2.dp,
            brush = Brush.linearGradient(listOf(colour, second, colour)),
            shape = shape,
        )
        .drawWithCache {
            val frame = variant.framePath(size.width, size.height)
            val unit = 1.dp.toPx()
            val gloss = Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.24f), Color.Transparent),
                start = Offset.Zero,
                end = Offset(size.width * 0.6f, size.height * 0.45f),
            )
            onDrawWithContent {
                drawContent()
                drawRect(brush = gloss)
                scale(0.92f) {
                    drawPath(frame, colour.copy(alpha = 0.55f), style = Stroke(width = unit))
                }
                when (variant) {
                    KotoriVariant.Glass -> {
                        val ring = Stroke(width = unit)
                        val big = Offset(size.width * 0.14f, size.height * 0.9f)
                        val small = Offset(size.width * 0.24f, size.height * 0.95f)
                        drawCircle(Color.White.copy(alpha = 0.55f), size.width * 0.04f, big, style = ring)
                        drawCircle(Color.White.copy(alpha = 0.45f), size.width * 0.025f, small, style = ring)
                    }
                    KotoriVariant.Gem, KotoriVariant.Arch -> {
                        val spot = Offset(size.width * 0.82f, size.height * 0.1f)
                        sparkle(spot, 4f * unit, Color.White.copy(alpha = 0.9f))
                    }
                    else -> Unit
                }
            }
        }
}

/** How the number on a cover is held: its container shape, set by [KotoriVariant]. */
internal fun KotoriVariant.badgeShape(): Shape = when (this) {
    KotoriVariant.Droplet -> RoundedCornerShape(9.dp)
    KotoriVariant.Gem -> ChamferShape(5.dp, diagonal = false)
    KotoriVariant.Arch -> RoundedCornerShape(percent = 50)
    KotoriVariant.Cyber -> ChamferShape(5.dp, diagonal = true)
    KotoriVariant.Glass -> RoundedCornerShape(6.dp)
}

/**
 * The cover badges (chapter count, in library) in the look of the screen's variant: solid pastel with dark numbers on
 * Droplet and Glass, dark glass with white numbers and a coloured rim on the others. Plain [BadgeGroup] elsewhere.
 */
@Composable
fun KotoriBadgeGroup(colour: Color, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val variant = LocalKotoriVariant.current
    if (variant == null) {
        BadgeGroup(modifier = modifier, content = content)
        return
    }
    val shape = variant.badgeShape()
    val solid = variant == KotoriVariant.Droplet || variant == KotoriVariant.Glass
    val text = if (solid) Color(0xFF241447) else Color.White
    val container = if (solid) {
        Brush.verticalGradient(listOf(lerp(colour, Color.White, 0.75f), lerp(colour, Color.White, 0.45f)))
    } else {
        Brush.verticalGradient(listOf(colour.copy(alpha = 0.6f), Color(0xDD0B0816)))
    }
    val scheme = MaterialTheme.colorScheme
    MaterialTheme(
        colorScheme = scheme.copy(
            secondary = Color.Transparent,
            onSecondary = text,
            tertiary = Color.Transparent,
            onTertiary = text,
        ),
    ) {
        Row(
            modifier = modifier
                .kotoriOutlineGlow(shape, colour)
                .clip(shape)
                .background(container)
                .kotoriRim(shape, if (solid) Color.White.copy(alpha = 0.8f) else colour, 1.dp)
                .height(20.dp)
                .padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** [this] with a small pointer above its left edge, like a speech balloon; [tail] is the room it takes on top. */
fun Shape.withTopTail(tail: Dp = 10.dp): Shape = TailedShape(this, tail)

private class TailedShape(private val base: Shape, private val tail: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val tailPx = with(density) { tail.toPx() }
        val bodySize = Size(size.width, (size.height - tailPx).coerceAtLeast(1f))
        val body = base.createOutline(bodySize, layoutDirection, density).toPath()
        body.translate(Offset(0f, tailPx))
        val left = with(density) { 22.dp.toPx() }
        val pointer = Path().apply {
            moveTo(left, tailPx + 2f)
            lineTo(left + with(density) { 6.dp.toPx() }, 0f)
            lineTo(left + with(density) { 22.dp.toPx() }, tailPx + 2f)
            close()
        }
        return Outline.Generic(Path.combine(PathOperation.Union, body, pointer))
    }
}

private fun Outline.toPath(): Path = when (this) {
    is Outline.Generic -> path
    is Outline.Rounded -> Path().apply { addRoundRect(roundRect) }
    is Outline.Rectangle -> Path().apply { addRect(rect) }
}

/** A source's name in a rainbow gradient. */
@Composable
fun KotoriGradientTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.titleLarge.copy(
            fontWeight = FontWeight.Bold,
            brush = Brush.linearGradient(
                listOf(
                    Color(0xFFF472B6),
                    Color(0xFFA78BFA),
                    Color(0xFF38BDF8),
                    Color(0xFF4ADE80),
                    Color(0xFFFACC15),
                ),
            ),
        ),
    )
}

private class Star(val x: Float, val y: Float, val radius: Float, val alpha: Float)

private val Stars = Random(7).let { random ->
    List(80) {
        Star(
            x = random.nextFloat(),
            y = random.nextFloat(),
            radius = 0.6f + random.nextFloat() * 1.1f,
            alpha = 0.25f + random.nextFloat() * 0.65f,
        )
    }
}

/** A night sky behind a dark screen: two soft nebulae and scattered stars. Does nothing on a light theme. */
@Composable
fun Modifier.kotoriStarfield(): Modifier {
    if (MaterialTheme.colorScheme.background.luminance() >= 0.5f) return this
    val accent = LocalKotoriAccent.current
    return drawBehind {
        drawRect(Color(0xFF0B0816))
        drawRect(
            Brush.radialGradient(
                listOf(accent.start.copy(alpha = 0.22f), Color.Transparent),
                center = Offset(size.width * 0.15f, size.height * 0.12f),
                radius = size.width * 0.9f,
            ),
        )
        drawRect(
            Brush.radialGradient(
                listOf(Color(0xFF38BDF8).copy(alpha = 0.14f), Color.Transparent),
                center = Offset(size.width * 0.9f, size.height * 0.62f),
                radius = size.width * 0.8f,
            ),
        )
        Stars.forEach {
            val centre = Offset(it.x * size.width, it.y * size.height)
            drawCircle(Color.White.copy(alpha = it.alpha), it.radius.dp.toPx(), centre)
        }
    }
}
// KMK <--
