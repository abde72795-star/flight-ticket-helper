package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LocalPolice
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.theme.kotori.KotoriAccent
import eu.kanade.presentation.theme.kotori.KotoriAccentTheme
import eu.kanade.presentation.theme.kotori.KotoriShapes
import eu.kanade.presentation.theme.kotori.positionAccent
import tachiyomi.domain.category.model.Category

/*
 * Per-category theming (adapted from Kotori, Apache-2.0, https://github.com/tailolicon/kotori).
 * COLOR = category POSITION (1st pink, 2nd violet, 3rd teal... then repeats), so moving a category
 * to another position changes its color. ICON = picked from keywords in the category name (any name works,
 * unknown names get a bookmark icon).
 */

data class CategoryStyle(val accent: KotoriAccent, val icon: ImageVector)

private class IconRule(val keywords: List<String>, val icon: ImageVector)

private val iconRules = listOf(
    IconRule(listOf("حريم", "harem"), Icons.Filled.Groups),
    IconRule(listOf("ايسيكاي", "isekai", "تناسخ", "reincarn", "عالم اخر"), Icons.Filled.AutoAwesome),
    IconRule(listOf("رومانس", "رمنس", "romance", "romantic", "love", "حب"), Icons.Filled.Favorite),
    IconRule(listOf("قتال", "اكشن", "action", "fight", "martial", "فنون", "combat"), Icons.Filled.Bolt),
    IconRule(
        listOf("بوليس", "شرطه", "جريمه", "crime", "police", "detective", "تحقيق", "غموض", "mystery", "thriller"),
        Icons.Filled.LocalPolice,
    ),
    IconRule(listOf("كوميد", "ضحك", "comedy", "funny", "humor"), Icons.Filled.EmojiEmotions),
    IconRule(listOf("رعب", "horror", "scary"), Icons.Filled.Warning),
    IconRule(listOf("فانتازيا", "خيال", "fantasy", "سحر", "magic"), Icons.Filled.AutoFixHigh),
    IconRule(listOf("رياض", "sport"), Icons.Filled.SportsSoccer),
    IconRule(listOf("مدرس", "school", "slice", "شريحه"), Icons.Filled.School),
    IconRule(listOf("دراما", "drama"), Icons.Filled.Theaters),
    IconRule(listOf("علمي", "sci", "mecha", "فضاء"), Icons.Filled.Memory),
    IconRule(listOf("مغامر", "adventure"), Icons.Filled.Explore),
)

private val arabicMarks = Regex("[\\u064B-\\u065F\\u0670\\u0640]")

private fun String.normalized(): String = lowercase()
    .replace(arabicMarks, "")
    .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
    .replace('ى', 'ي').replace('ة', 'ه')

fun categoryStyle(category: Category, index: Int): CategoryStyle {
    val name = category.name.normalized()
    val icon = iconRules.firstOrNull { rule -> rule.keywords.any { name.contains(it) } }?.icon
        ?: Icons.Filled.CollectionsBookmark
    return CategoryStyle(accent = positionAccent(index), icon = icon)
}

/** Wraps the library: Material primary/secondary + glow follow the current category's color. */
@Composable
fun KotoriCategoryTheme(
    style: CategoryStyle,
    // KMK -->
    animate: Boolean = true,
    // KMK <--
    content: @Composable () -> Unit,
) = KotoriAccentTheme(style.accent, animate, content)

// KMK -->
/** Colour halfway between two categories: [fraction] 0 is [from], 1 is [to]. */
fun blendAccent(from: KotoriAccent, to: KotoriAccent, fraction: Float): KotoriAccent = KotoriAccent(
    start = lerp(from.start, to.start, fraction),
    end = lerp(from.end, to.end, fraction),
    light = lerp(from.light, to.light, fraction),
    ctaStart = lerp(from.ctaStart, to.ctaStart, fraction),
    ctaEnd = lerp(from.ctaEnd, to.ctaEnd, fraction),
    onAccent = lerp(from.onAccent, to.onAccent, fraction),
)
// KMK <--

/**
 * Category chip. Selected: this category's gradient + glow + Kotori corner. Unselected: soft glass
 * with the icon in its color. Works on light and dark Komikku themes.
 */
@Composable
internal fun KotoriCategoryChip(
    text: String,
    style: CategoryStyle,
    selected: Boolean,
    count: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = style.accent
    val onSurface = MaterialTheme.colorScheme.onSurface
    val shape = if (selected) KotoriShapes.segmentActive else KotoriShapes.segment
    Row(
        modifier = modifier
            .then(
                if (selected) {
                    Modifier
                        .shadow(
                            elevation = 6.dp,
                            shape = shape,
                            ambientColor = accent.start.copy(alpha = 0.45f),
                            spotColor = accent.start.copy(alpha = 0.45f),
                        )
                        .clip(shape)
                        .background(accent.gradient)
                } else {
                    Modifier
                        .clip(shape)
                        .background(onSurface.copy(alpha = 0.06f))
                        .border(1.dp, onSurface.copy(alpha = 0.12f), shape)
                },
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = style.icon,
            contentDescription = null,
            tint = if (selected) accent.onAccent else accent.light,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text,
            color = if (selected) accent.onAccent else onSurface.copy(alpha = 0.75f),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count != null) {
            Text(
                text = "$count",
                color = if (selected) accent.onAccent else onSurface.copy(alpha = 0.75f),
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (selected) Color(0x33FFFFFF) else onSurface.copy(alpha = 0.10f))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}
