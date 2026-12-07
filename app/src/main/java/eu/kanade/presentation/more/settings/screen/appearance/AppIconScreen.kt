package eu.kanade.presentation.more.settings.screen.appearance

// KMK -->
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.main.AppIconOption
import eu.kanade.tachiyomi.ui.main.AppIcons
import eu.kanade.tachiyomi.ui.main.MainActivity
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Grid of every app icon. Picking one asks to restart, then changes the launcher icon and the start-up picture. */
class AppIconScreen : Screen() {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val selected by uiPreferences.appIcon().collectAsState()
        var pending by remember { mutableStateOf<AppIconOption?>(null) }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(KMR.strings.pref_app_icon_settings),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 96.dp),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = contentPadding.calculateTopPadding() + 8.dp,
                    bottom = contentPadding.calculateBottomPadding() + 16.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(AppIcons.options, key = { it.id }) { option ->
                    IconCell(
                        option = option,
                        isSelected = option.id == selected,
                        onClick = { if (option.id != selected) pending = option },
                    )
                }
            }
        }

        pending?.let { option ->
            AlertDialog(
                onDismissRequest = { pending = null },
                title = { Text(text = stringResource(KMR.strings.app_icon_restart_title)) },
                text = { Text(text = stringResource(KMR.strings.app_icon_restart_message)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pending = null
                            uiPreferences.appIcon().set(option.id)
                            applyLauncherIcon(context, option.id)
                            restartApp(context)
                        },
                    ) {
                        Text(text = stringResource(KMR.strings.app_icon_restart_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pending = null }) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
    }

    @Composable
    private fun IconCell(
        option: AppIconOption,
        isSelected: Boolean,
        onClick: () -> Unit,
    ) {
        val shape = RoundedCornerShape(22.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(shape)
                    .then(
                        if (isSelected) {
                            Modifier.border(BorderStroke(3.dp, MaterialTheme.colorScheme.primary), shape)
                        } else {
                            Modifier
                        },
                    )
                    .clickable(onClick = onClick)
                    .padding(6.dp),
            ) {
                Image(
                    painter = painterResource(option.thumbRes),
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isSelected) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(24.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.padding(4.dp),
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }
            Text(
                text = if (option.id == 0) {
                    stringResource(KMR.strings.app_icon_original)
                } else {
                    stringResource(KMR.strings.app_icon_item, option.id)
                },
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }

    /** Enables the chosen launcher alias first, then switches every other one off. */
    private fun applyLauncherIcon(context: Context, id: Int) {
        val pm = context.packageManager
        pm.setComponentEnabledSetting(
            ComponentName(context.packageName, AppIcons.aliasName(id)),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
        )
        AppIcons.options.filter { it.id != id }.forEach {
            pm.setComponentEnabledSetting(
                ComponentName(context.packageName, AppIcons.aliasName(it.id)),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    private fun restartApp(context: Context) {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        (context as? Activity)?.finishAffinity()
        Runtime.getRuntime().exit(0)
    }
}
// KMK <--
