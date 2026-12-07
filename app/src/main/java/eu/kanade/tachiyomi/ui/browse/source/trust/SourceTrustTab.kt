package eu.kanade.tachiyomi.ui.browse.source.trust

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import cafe.adriel.voyager.core.model.rememberScreenModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import kotlinx.collections.immutable.persistentListOf
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
/** The "Source trust" tab of the browse screen (it takes the place of the feed tab). */
@Composable
fun sourceTrustTab(): TabContent {
    val screenModel = rememberScreenModel { SourceTrustScreenModel() }
    val state by screenModel.state.collectAsState()

    return TabContent(
        titleRes = KMR.strings.source_trust_title,
        actions = persistentListOf(
            AppBar.OverflowAction(
                title = stringResource(KMR.strings.source_trust_select_10),
                onClick = { screenModel.selectFirst(10) },
            ),
            AppBar.OverflowAction(
                title = stringResource(KMR.strings.source_trust_select_30),
                onClick = { screenModel.selectFirst(30) },
            ),
            AppBar.OverflowAction(
                title = stringResource(KMR.strings.source_trust_select_all),
                onClick = screenModel::selectAll,
            ),
            AppBar.OverflowAction(
                title = stringResource(KMR.strings.source_trust_clear_selection),
                onClick = screenModel::clearSelection,
            ),
            AppBar.OverflowAction(
                title = stringResource(KMR.strings.source_trust_extensions_action),
                onClick = { screenModel.setTrustExtensionsDialog(true) },
            ),
            AppBar.OverflowAction(
                title = stringResource(KMR.strings.source_trust_reset),
                onClick = screenModel::resetToDefaults,
            ),
        ),
        content = { contentPadding, _ ->
            SourceTrustBody(screenModel, state, contentPadding)
        },
    )
}
// KMK <--
