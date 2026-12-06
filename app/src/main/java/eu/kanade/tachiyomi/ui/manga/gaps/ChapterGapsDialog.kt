package eu.kanade.tachiyomi.ui.manga.gaps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
/** Set by the manga toolbar; the manga screen shows the dialog while this is true. */
object ChapterGapsRequest {
    val visible = MutableStateFlow(false)
}

/** Lists the chapters that look missing and can search the other linked sources for them. */
@Composable
fun ChapterGapsDialog(
    title: String,
    ownSourceId: Long,
    chapters: List<GapChapter>,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var gaps by remember { mutableStateOf(ChapterGapDetector.detect(chapters)) }
    var searching by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(KMR.strings.gaps_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (gaps.isEmpty()) {
                        stringResource(KMR.strings.gaps_none)
                    } else {
                        stringResource(KMR.strings.gaps_found, gaps.size)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp).fillMaxWidth()) {
                    items(gaps, key = { it.number }) { gap ->
                        val status = when (gap.status) {
                            GapStatus.PROBABLE_MISSING -> stringResource(KMR.strings.gaps_status_probable)
                            GapStatus.IN_OTHER_SOURCE -> stringResource(KMR.strings.gaps_status_other_source)
                            GapStatus.UNCERTAIN -> stringResource(KMR.strings.gaps_status_uncertain)
                            GapStatus.VERIFIED -> stringResource(KMR.strings.gaps_status_verified)
                        }
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text("#${gap.number} · $status", style = MaterialTheme.typography.bodyLarge)
                            if (gap.foundIn.isNotEmpty()) {
                                Text(gap.foundIn.joinToString(), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if (gaps.isNotEmpty()) {
                    OutlinedButton(
                        enabled = !searching,
                        onClick = {
                            searching = true
                            scope.launch {
                                val others = ChapterGapSearch.search(title, ownSourceId)
                                gaps = ChapterGapDetector.resolve(gaps, others)
                                searching = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                if (searching) KMR.strings.ai_model_testing else KMR.strings.gaps_search_other,
                            ),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(KMR.strings.ai_model_cancel)) }
        },
    )
}
// KMK <--
