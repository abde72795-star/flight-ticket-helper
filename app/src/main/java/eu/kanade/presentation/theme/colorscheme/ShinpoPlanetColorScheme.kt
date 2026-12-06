package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** Light pearl/turquoise and deep-teal neon palette for the Shinpo Planet theme. */
internal object ShinpoPlanetColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFF45E7E7),
        onPrimary = Color(0xFF00363A),
        primaryContainer = Color(0xFF075C63),
        onPrimaryContainer = Color(0xFFB8FFFF),
        inversePrimary = Color(0xFF007C83),
        secondary = Color(0xFF75E9DF),
        onSecondary = Color(0xFF003B39),
        secondaryContainer = Color(0xFF104C50),
        onSecondaryContainer = Color(0xFFB8FFF7),
        tertiary = Color(0xFF91D8F5),
        onTertiary = Color(0xFF003546),
        tertiaryContainer = Color(0xFF164B5D),
        onTertiaryContainer = Color(0xFFC5EEFF),
        background = Color(0xFF031C23),
        onBackground = Color(0xFFE3FAFB),
        surface = Color(0xFF052831),
        onSurface = Color(0xFFE3FAFB),
        surfaceVariant = Color(0xFF123B43),
        onSurfaceVariant = Color(0xFFB3D3D6),
        surfaceTint = Color(0xFF45E7E7),
        inverseSurface = Color(0xFFE3FAFB),
        inverseOnSurface = Color(0xFF06242B),
        outline = Color(0xFF6C9DA2),
        outlineVariant = Color(0xFF315E64),
        surfaceContainerLowest = Color(0xFF02171D),
        surfaceContainerLow = Color(0xFF082D35),
        surfaceContainer = Color(0xFF0B343D),
        surfaceContainerHigh = Color(0xFF10404A),
        surfaceContainerHighest = Color(0xFF164B55),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFF00858D),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFB8F1F1),
        onPrimaryContainer = Color(0xFF00363B),
        inversePrimary = Color(0xFF55D8D8),
        secondary = Color(0xFF087F86),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFD1F2F0),
        onSecondaryContainer = Color(0xFF004449),
        tertiary = Color(0xFF286E89),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFC9EDFA),
        onTertiaryContainer = Color(0xFF073849),
        background = Color(0xFFF2FAFB),
        onBackground = Color(0xFF102F35),
        surface = Color(0xFFFAFFFF),
        onSurface = Color(0xFF102F35),
        surfaceVariant = Color(0xFFE1F0F1),
        onSurfaceVariant = Color(0xFF3E5E63),
        surfaceTint = Color(0xFF00858D),
        inverseSurface = Color(0xFF173A40),
        inverseOnSurface = Color(0xFFEAFBFC),
        outline = Color(0xFF719398),
        outlineVariant = Color(0xFFC2DCDD),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFEDF8F9),
        surfaceContainer = Color(0xFFE5F2F3),
        surfaceContainerHigh = Color(0xFFDCEDEF),
        surfaceContainerHighest = Color(0xFFD1E6E8),
    )
}
