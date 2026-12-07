package eu.kanade.presentation.theme.kotori

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/*
 * Kotori-style accent system for Komikku (adapted from https://github.com/tailolicon/kotori, Apache-2.0).
 * Color is chosen by POSITION (0,1,2...) and repeats: category #1 pink, #2 violet, #3 teal, ...
 */

private fun accent(start: Long, end: Long, light: Long, on: Long = 0xFFFFFFFF) = KotoriAccent(
    start = Color(start),
    end = Color(end),
    light = Color(light),
    ctaStart = Color(start),
    ctaEnd = Color(end),
    onAccent = Color(on),
)

// Pink / violet / teal are Kotori's originals (MangaAccent, AnimeAccent, NovelAccent).
private val PositionAccents = listOf(
    MangaAccent, // 1 pink
    AnimeAccent, // 2 violet
    NovelAccent, // 3 teal
    accent(0xFF3B82F6, 0xFF60A5FA, 0xFF93C5FD), // 4 blue
    accent(0xFFF97316, 0xFFFBBF24, 0xFFFDBA74, 0xFF1A1205), // 5 orange
    accent(0xFF22C55E, 0xFF86EFAC, 0xFF86EFAC, 0xFF06180C), // 6 green
    accent(0xFFEF4444, 0xFFF97316, 0xFFFCA5A5), // 7 red
    accent(0xFFD946EF, 0xFFF0ABFC, 0xFFF0ABFC), // 8 fuchsia
    accent(0xFF06B6D4, 0xFF67E8F9, 0xFF67E8F9, 0xFF04171A), // 9 cyan
    accent(0xFFEAB308, 0xFFFDE047, 0xFFFDE68A, 0xFF1A1205), // 10 yellow
    accent(0xFF6366F1, 0xFFA5B4FC, 0xFFA5B4FC), // 11 indigo
    accent(0xFFBE123C, 0xFFFB7185, 0xFFFDA4AF), // 12 crimson
)

/** Accent for a 0-based position. Wraps around, so position 12 is pink again. */
fun positionAccent(index: Int): KotoriAccent = PositionAccents[index.mod(PositionAccents.size)]

/** Crossfades every accent color (~300 ms) when [target] changes. */
@Composable
fun animateKotoriAccent(target: KotoriAccent): KotoriAccent {
    val spec = tween<Color>(300)
    val start by animateColorAsState(target.start, spec, label = "accStart")
    val end by animateColorAsState(target.end, spec, label = "accEnd")
    val light by animateColorAsState(target.light, spec, label = "accLight")
    val ctaStart by animateColorAsState(target.ctaStart, spec, label = "accCtaStart")
    val ctaEnd by animateColorAsState(target.ctaEnd, spec, label = "accCtaEnd")
    val onAccent by animateColorAsState(target.onAccent, spec, label = "accOn")
    return KotoriAccent(start, end, light, ctaStart, ctaEnd, onAccent)
}

/**
 * Material primary/secondary (unread dots, badges, refresh indicator, switches, icon tiles...)
 * follow [accent] with a smooth crossfade. Wrap any screen/section with it.
 */
@Composable
fun KotoriAccentTheme(
    accent: KotoriAccent,
    // KMK -->
    /** False when [accent] is already moving smoothly (like a blend that follows a swipe). */
    animate: Boolean = true,
    // KMK <--
    content: @Composable () -> Unit,
) {
    // KMK -->
    val animated = if (animate) animateKotoriAccent(accent) else accent
    // KMK <--
    val base = MaterialTheme.colorScheme
    val scheme = remember(base, animated) {
        base.copy(
            primary = animated.start,
            onPrimary = animated.onAccent,
            inversePrimary = animated.end,
            secondary = animated.start,
            onSecondary = animated.onAccent,
            onSecondaryContainer = animated.light,
            onPrimaryContainer = animated.light,
            surfaceTint = animated.start,
        )
    }
    CompositionLocalProvider(LocalKotoriAccent provides animated) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            shapes = MaterialTheme.shapes,
            typography = MaterialTheme.typography,
            content = content,
        )
    }
}

/** Soft accent glow at the top of a screen (Kotori "aurora" feel). */
@Composable
fun Modifier.kotoriAccentGlow(alpha: Float = 0.20f): Modifier = kotoriAccentGlow(LocalKotoriAccent.current, alpha)

// KMK -->
/** Same glow for an accent passed in directly, so it can sit outside any accent theme. */
fun Modifier.kotoriAccentGlow(accent: KotoriAccent, alpha: Float = 0.20f): Modifier {
    return drawBehind {
        val radius = size.width * 0.9f
        val center = Offset(size.width * 0.85f, 0f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.start.copy(alpha = alpha), Color.Transparent),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
        )
    }
}
// KMK <--

/** Frosted-glass surface that adapts to light/dark Komikku themes. */
@Composable
fun Modifier.kotoriGlass(shape: Shape, elevated: Boolean = false): Modifier {
    val onSurface = MaterialTheme.colorScheme.onSurface
    return this
        .clip(shape)
        .background(onSurface.copy(alpha = if (elevated) 0.08f else 0.05f))
        .border(1.dp, onSurface.copy(alpha = if (elevated) 0.14f else 0.09f), shape)
}
