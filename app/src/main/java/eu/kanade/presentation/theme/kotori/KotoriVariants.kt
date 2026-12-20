package eu.kanade.presentation.theme.kotori

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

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

/** Neon colours handed out to covers by their id, so the same cover always glows the same colour. */
private val GlowPalette = listOf(
    Color(0xFF38BDF8),
    Color(0xFFF472B6),
    Color(0xFFA78BFA),
    Color(0xFFFB923C),
    Color(0xFF4ADE80),
    Color(0xFFF87171),
    Color(0xFFFACC15),
    Color(0xFF2DD4BF),
)

fun kotoriGlowColour(seed: Long): Color = GlowPalette[(seed xor (seed ushr 32)).toInt().mod(GlowPalette.size)]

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

/** Frames a cover in the shape of [variant] with a neon rim, a halo and a glossy highlight. */
fun Modifier.kotoriCoverFrame(variant: KotoriVariant, colour: Color): Modifier {
    val shape = variant.frameShape
    return this
        .kotoriOutlineGlow(shape, colour)
        .clip(shape)
        .kotoriRim(shape, colour, 2.dp)
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color.White.copy(alpha = 0.22f), Color.Transparent),
                    start = Offset.Zero,
                    end = Offset(size.width * 0.6f, size.height * 0.45f),
                ),
            )
        }
}
// KMK <--
