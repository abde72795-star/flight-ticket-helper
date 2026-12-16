package eu.kanade.presentation.theme.kotori

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeDefaults
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/** Kotori floating glass bottom navigation pill (adapted from tailolicon/kotori, Apache-2.0). */
@Composable
fun KotoriNavBar(
    modifier: Modifier = Modifier,
    // KMK -->
    /** When set, the bar blurs what is drawn behind it (real glass) instead of a flat fill. */
    hazeState: HazeState? = null,
    /** Clear glass look: lighter tint, stronger blur, bright rim (needs [hazeState] to blur anything). */
    clearGlass: Boolean = false,
    // KMK <--
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 14.dp)
            .fillMaxWidth()
            .shadow(
                elevation = 17.dp,
                shape = KotoriShapes.nav,
                ambientColor = Color.Black.copy(alpha = 0.45f),
                spotColor = Color.Black.copy(alpha = 0.45f),
            )
            .clip(KotoriShapes.nav)
            // KMK -->
            .then(
                if (hazeState != null) {
                    Modifier
                        .hazeEffect(
                            state = hazeState,
                            style = if (clearGlass) {
                                HazeStyle(
                                    backgroundColor = colors.surface,
                                    tint = HazeTint(Color.White.copy(alpha = 0.07f)),
                                    blurRadius = 32.dp,
                                )
                            } else {
                                HazeStyle(
                                    backgroundColor = colors.surface,
                                    tint = HazeDefaults.tint(colors.surfaceContainer),
                                    blurRadius = 24.dp,
                                )
                            },
                        )
                        .border(
                            1.dp,
                            if (clearGlass) {
                                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.10f)))
                            } else {
                                SolidColor(Color.White.copy(alpha = 0.28f))
                            },
                            KotoriShapes.nav,
                        )
                } else {
                    Modifier
                        .background(colors.surfaceContainer.copy(alpha = 0.94f))
                        .border(1.dp, colors.onSurface.copy(alpha = 0.10f), KotoriShapes.nav)
                },
            )
            // KMK <--
            .padding(horizontal = 10.dp, vertical = 9.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * One tab of [KotoriNavBar]. Selected: this tab's own [accent] gradient pill (so every tab has its color).
 * [icon] is composed with the right content color, so a plain `Icon(painter, ...)` works.
 */
@Composable
fun RowScope.KotoriNavBarItem(
    selected: Boolean,
    onClick: () -> Unit,
    accent: KotoriAccent,
    label: String,
    showLabel: Boolean,
    // KMK -->
    /** Clear glass bar: the selected tab sits in a glass bubble instead of a solid colour pill. */
    clearGlass: Boolean = false,
    // KMK <--
    icon: @Composable () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            if (clearGlass) accent.light else accent.onAccent
        } else {
            muted
        },
        animationSpec = tween(250),
        label = "navItemColor",
    )
    val background: Brush = when {
        !selected -> SolidColor(Color.Transparent)
        clearGlass -> SolidColor(Color.White.copy(alpha = 0.14f))
        else -> accent.gradient
    }
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(background)
            // KMK -->
            .then(
                if (clearGlass && selected) {
                    Modifier.border(
                        1.dp,
                        Brush.verticalGradient(listOf(accent.light.copy(alpha = 0.75f), Color.White.copy(alpha = 0.12f))),
                        RoundedCornerShape(20.dp),
                    )
                } else {
                    Modifier
                },
            )
            // KMK <--
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            icon()
            if (showLabel || selected) {
                Text(
                    text = label,
                    color = contentColor,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
