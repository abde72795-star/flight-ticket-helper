package eu.kanade.presentation.browse.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.kotori.LocalKotoriAccent
import eu.kanade.presentation.theme.kotori.kotoriOutlineGlow
import eu.kanade.presentation.theme.kotori.kotoriRim
import kotlin.math.min

// KMK -->
/**
 * A speech-balloon: rounded on one side, drawn out to a point on the other.
 * [tailAtEnd] puts the point on the end side (right in left-to-right, left in right-to-left).
 */
private class BubbleShape(private val tailAtEnd: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val flip = (layoutDirection == LayoutDirection.Ltr) != tailAtEnd
        return Outline.Generic(bubblePath(size.width, size.height, flip))
    }
}

private fun bubblePath(w: Float, h: Float, flip: Boolean): Path {
    val r = min(h * 0.3f, w * 0.2f)

    fun x(v: Float) = if (flip) w - v else v
    return Path().apply {
        moveTo(x(r), 0f)
        lineTo(x(w * 0.55f), 0f)
        cubicTo(x(w * 0.82f), 0f, x(w * 0.93f), h * 0.38f, x(w), h * 0.58f)
        cubicTo(x(w * 0.94f), h * 0.82f, x(w * 0.8f), h, x(w * 0.55f), h)
        lineTo(x(r), h)
        quadraticTo(x(0f), h, x(0f), h - r)
        lineTo(x(0f), r)
        quadraticTo(x(0f), 0f, x(r), 0f)
        close()
    }
}

private val BubblePalette = listOf(
    Color(0xFFFF8A3D),
    Color(0xFF3DDC84),
    Color(0xFFA66BFF),
    Color(0xFF4DA3FF),
    Color(0xFFFFB02E),
    Color(0xFFFF4D5E),
)

/** The glow colour of the [index]th card of a list. */
internal fun bubbleColour(index: Int): Color = BubblePalette[index.mod(BubblePalette.size)]

/** A glass balloon with a coloured rim and glow, holding [content] beside its tail. */
@Composable
internal fun SearchBubbleCard(
    colour: Color,
    tailAtEnd: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = remember(tailAtEnd) { BubbleShape(tailAtEnd) }
    val base = MaterialTheme.colorScheme.surface
    val tail = 28.dp
    val side = 12.dp
    Row(
        modifier = modifier
            .kotoriOutlineGlow(shape, colour)
            .clip(shape)
            .background(base.copy(alpha = 0.7f))
            .background(Brush.verticalGradient(listOf(colour.copy(alpha = 0.22f), colour.copy(alpha = 0.06f))))
            .kotoriRim(shape, colour, 1.6.dp)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                        start = Offset.Zero,
                        end = Offset(size.width * 0.5f, size.height * 0.6f),
                    ),
                )
            }
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(
                PaddingValues(
                    start = if (tailAtEnd) side else tail,
                    end = if (tailAtEnd) tail else side,
                    top = 10.dp,
                    bottom = 10.dp,
                ),
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/** Replaces the Material chip in the search screens: a glass pill with a glowing rim, filled when [selected]. */
@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val accent = LocalKotoriAccent.current.start
    val shape = RoundedCornerShape(percent = 50)
    val content = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .then(if (selected) Modifier.kotoriOutlineGlow(shape, accent) else Modifier)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        accent.copy(alpha = if (selected) 0.6f else 0.16f),
                        accent.copy(alpha = if (selected) 0.28f else 0.06f),
                    ),
                ),
            )
            .kotoriRim(shape, accent.copy(alpha = if (selected) 1f else 0.6f), 1.2.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides content) {
            leadingIcon?.invoke()
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { label() }
        }
    }
}
// KMK <--
