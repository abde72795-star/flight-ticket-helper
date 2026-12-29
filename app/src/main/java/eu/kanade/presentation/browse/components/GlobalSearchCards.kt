package eu.kanade.presentation.browse.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.ConfigurationCompat
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.GroupEntry
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.LastChapterEntry
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.LastChapterTracker
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.plus
import java.util.Locale

@Composable
fun GlobalSearchResultsGrid(
    entries: List<GroupEntry>,
    contentPadding: PaddingValues,
    onClick: (Manga) -> Unit,
    onLongClick: (Manga) -> Unit,
) {
    val latestEntries by LastChapterTracker.entries.collectAsState()
    val context = LocalContext.current
    val displayLocale = ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: Locale.getDefault()

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier
            .fillMaxSize()
            .background(resultsBackground()),
        contentPadding = contentPadding + PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(
            items = entries,
            key = { "${it.source.id}:${it.manga.url}" },
        ) { entry ->
            GlassMangaCard(
                entry = entry,
                latest = latestEntries[LastChapterTracker.key(entry.source.id, entry.manga.url)],
                displayLocale = displayLocale,
                onClick = { onClick(entry.manga) },
                onLongClick = { onLongClick(entry.manga) },
            )
        }
    }
}

@Composable
fun GlobalSearchResultsList(
    entries: List<GroupEntry>,
    contentPadding: PaddingValues,
    onClick: (Manga) -> Unit,
    onLongClick: (Manga) -> Unit,
) {
    val latestEntries by LastChapterTracker.entries.collectAsState()
    val context = LocalContext.current
    val displayLocale = ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: Locale.getDefault()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(resultsBackground()),
        contentPadding = contentPadding + PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(
            items = entries,
            key = { "${it.source.id}:${it.manga.url}" },
        ) { entry ->
            GlassMangaListCard(
                entry = entry,
                latest = latestEntries[LastChapterTracker.key(entry.source.id, entry.manga.url)],
                displayLocale = displayLocale,
                onClick = { onClick(entry.manga) },
                onLongClick = { onLongClick(entry.manga) },
            )
        }
    }
}

@Composable
private fun GlassMangaCard(
    entry: GroupEntry,
    latest: LastChapterEntry?,
    displayLocale: Locale,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val shape = RoundedCornerShape(19.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(10.dp, shape)
            .clip(shape)
            .background(glassCardBrush())
            .border(1.dp, Color.White.copy(alpha = 0.29f), shape)
            .padding(4.dp)
            .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        SourceGlassLabel(
            sourceName = entry.source.name,
            language = localizedLanguageName(entry.source.lang, displayLocale),
            modifier = Modifier.fillMaxWidth(),
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            MangaCover.Book(
                data = entry.manga.asMangaCover(),
                modifier = Modifier.fillMaxWidth().aspectRatio(0.55f),
                shape = RoundedCornerShape(13.dp),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 5.dp, vertical = 6.dp)
                    .height(82.dp)
                    .clip(MangaTitleGlassShape),
            ) {
                // Reuse the cover image, softly blurred behind a translucent glass tint.
                AsyncImage(
                    model = entry.manga.asMangaCover(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .matchParentSize()
                        .blur(15.dp),
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color(0xA84A5B78),
                                    Color(0xC52B3A56),
                                ),
                            ),
                        )
                        .border(
                            1.dp,
                            Color.White.copy(alpha = 0.42f),
                            MangaTitleGlassShape,
                        ),
                )
                Text(
                    text = entry.manga.title,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    color = Color(0xFFFFF7E9),
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LatestChapterGlassLabel(
            entry = latest,
            isFavorite = entry.manga.favorite,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun GlassMangaListCard(
    entry: GroupEntry,
    latest: LastChapterEntry?,
    displayLocale: Locale,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val shape = RoundedCornerShape(19.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, shape)
            .clip(shape)
            .background(glassCardBrush())
            .border(1.dp, Color.White.copy(alpha = 0.25f), shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(9.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCover.Book(
            data = entry.manga.asMangaCover(),
            modifier = Modifier.width(88.dp),
            shape = RoundedCornerShape(13.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SourceGlassLabel(
                sourceName = entry.source.name,
                language = localizedLanguageName(entry.source.lang, displayLocale),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = entry.manga.title,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color.White.copy(alpha = 0.15f))
                    .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(11.dp))
                    .padding(horizontal = 9.dp, vertical = 9.dp),
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            LatestChapterGlassLabel(
                entry = latest,
                isFavorite = entry.manga.favorite,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SourceGlassLabel(
    sourceName: String,
    language: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // The reference has the language first, then one source-name capsule.
        // Do not repeat the extension/package name as a second heading.
        Text(
            text = language,
            color = Color(0xFFE9DCC6),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.14f))
                .border(1.dp, Color.White.copy(alpha = 0.27f), RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 5.dp)
                .widthIn(max = 138.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                contentDescription = null,
                tint = Color(0xFFE9DCC6),
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = sourceName,
                modifier = Modifier.weight(1f),
                color = Color(0xFFF0E4D0),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LatestChapterGlassLabel(
    entry: LastChapterEntry?,
    isFavorite: Boolean,
    modifier: Modifier = Modifier,
) {
    val chapter = entry?.chapter
    val label = when {
        entry == null -> stringResource(KMR.strings.kmk_latest_chapter_loading)
        chapter == null -> stringResource(KMR.strings.kmk_latest_chapter_unknown)
        chapter.number != null -> stringResource(KMR.strings.kmk_latest_chapter, chapter.label)
        else -> chapter.label
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.13f))
            .border(1.dp, Color.White.copy(alpha = 0.27f), RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isFavorite) {
            Icon(
                imageVector = Icons.Outlined.Bookmark,
                contentDescription = null,
                tint = Color(0xFFE7C98E),
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
        }
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            color = Color(0xFFF3EBDD),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val MangaTitleGlassShape: Shape = GenericShape { size, _ ->
    val width = size.width
    val height = size.height
    moveTo(0f, height * 0.24f)
    cubicTo(
        width * 0.18f, height * 0.10f,
        width * 0.48f, height * 0.02f,
        width * 0.70f, height * 0.09f,
    )
    cubicTo(
        width * 0.84f, height * 0.14f,
        width * 0.91f, height * 0.10f,
        width, height * 0.03f,
    )
    lineTo(width, height * 0.86f)
    quadraticTo(width, height, width * 0.88f, height)
    lineTo(width * 0.12f, height)
    quadraticTo(0f, height, 0f, height * 0.84f)
    close()
}

private fun localizedLanguageName(languageCode: String, displayLocale: Locale): String {
    val normalizedTag = when (languageCode) {
        "zh-CN" -> "zh-Hans"
        "zh-TW" -> "zh-Hant"
        else -> languageCode
    }
    val sourceLanguage = Locale.forLanguageTag(normalizedTag).language
    if (displayLocale.language == "ar") {
        return when (sourceLanguage) {
            "ar" -> "عربي"
            "en" -> "إنجليزي"
            else -> Locale.forLanguageTag(normalizedTag)
                .getDisplayLanguage(displayLocale)
                .replaceFirstChar { it.titlecase(displayLocale) }
        }
    }
    return when (sourceLanguage) {
        "ar" -> "Arabic"
        "en" -> "English"
        else -> Locale.forLanguageTag(normalizedTag)
            .getDisplayLanguage(displayLocale)
            .replaceFirstChar { it.titlecase(displayLocale) }
    }
}

private fun resultsBackground(): Brush = Brush.verticalGradient(
    listOf(Color(0xFF101D3D), Color(0xFF0A142D)),
)

private fun glassCardBrush(): Brush = Brush.linearGradient(
    listOf(Color(0xFFBDCAE4).copy(alpha = 0.21f), Color(0xFF7E91B8).copy(alpha = 0.12f)),
)
