package eu.kanade.tachiyomi.ui.main

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import eu.kanade.tachiyomi.R

// KMK -->
/** One selectable app icon: the launcher image, the picture used by the start-up effect and a grid thumbnail. */
class AppIconOption(
    val id: Int,
    val launcherRes: Int,
    val splashRes: Int,
    val thumbRes: Int,
)

object AppIcons {
    /** Id 0 is the original icon the app shipped with. */
    val options = listOf(
        AppIconOption(0, R.drawable.shinpo_icon, R.drawable.shinpo_splash_icon, R.drawable.shinpo_splash_icon),
        AppIconOption(1, R.drawable.shinpo_launcher_01, R.drawable.shinpo_splash_icon_01, R.drawable.shinpo_thumb_01),
        AppIconOption(2, R.drawable.shinpo_launcher_02, R.drawable.shinpo_splash_icon_02, R.drawable.shinpo_thumb_02),
        AppIconOption(3, R.drawable.shinpo_launcher_03, R.drawable.shinpo_splash_icon_03, R.drawable.shinpo_thumb_03),
        AppIconOption(4, R.drawable.shinpo_launcher_04, R.drawable.shinpo_splash_icon_04, R.drawable.shinpo_thumb_04),
        AppIconOption(5, R.drawable.shinpo_launcher_05, R.drawable.shinpo_splash_icon_05, R.drawable.shinpo_thumb_05),
        AppIconOption(6, R.drawable.shinpo_launcher_06, R.drawable.shinpo_splash_icon_06, R.drawable.shinpo_thumb_06),
        AppIconOption(7, R.drawable.shinpo_launcher_07, R.drawable.shinpo_splash_icon_07, R.drawable.shinpo_thumb_07),
        AppIconOption(8, R.drawable.shinpo_launcher_08, R.drawable.shinpo_splash_icon_08, R.drawable.shinpo_thumb_08),
        AppIconOption(9, R.drawable.shinpo_launcher_09, R.drawable.shinpo_splash_icon_09, R.drawable.shinpo_thumb_09),
        AppIconOption(10, R.drawable.shinpo_launcher_10, R.drawable.shinpo_splash_icon_10, R.drawable.shinpo_thumb_10),
        AppIconOption(11, R.drawable.shinpo_launcher_11, R.drawable.shinpo_splash_icon_11, R.drawable.shinpo_thumb_11),
        AppIconOption(12, R.drawable.shinpo_launcher_12, R.drawable.shinpo_splash_icon_12, R.drawable.shinpo_thumb_12),
        AppIconOption(13, R.drawable.shinpo_launcher_13, R.drawable.shinpo_splash_icon_13, R.drawable.shinpo_thumb_13),
        AppIconOption(14, R.drawable.shinpo_launcher_14, R.drawable.shinpo_splash_icon_14, R.drawable.shinpo_thumb_14),
        AppIconOption(15, R.drawable.shinpo_launcher_15, R.drawable.shinpo_splash_icon_15, R.drawable.shinpo_thumb_15),
        AppIconOption(16, R.drawable.shinpo_launcher_16, R.drawable.shinpo_splash_icon_16, R.drawable.shinpo_thumb_16),
        AppIconOption(17, R.drawable.shinpo_launcher_17, R.drawable.shinpo_splash_icon_17, R.drawable.shinpo_thumb_17),
        AppIconOption(18, R.drawable.shinpo_launcher_18, R.drawable.shinpo_splash_icon_18, R.drawable.shinpo_thumb_18),
        AppIconOption(19, R.drawable.shinpo_launcher_19, R.drawable.shinpo_splash_icon_19, R.drawable.shinpo_thumb_19),
        AppIconOption(20, R.drawable.shinpo_launcher_20, R.drawable.shinpo_splash_icon_20, R.drawable.shinpo_thumb_20),
        AppIconOption(21, R.drawable.shinpo_launcher_21, R.drawable.shinpo_splash_icon_21, R.drawable.shinpo_thumb_21),
        AppIconOption(22, R.drawable.shinpo_launcher_22, R.drawable.shinpo_splash_icon_22, R.drawable.shinpo_thumb_22),
        AppIconOption(23, R.drawable.shinpo_launcher_23, R.drawable.shinpo_splash_icon_23, R.drawable.shinpo_thumb_23),
        AppIconOption(24, R.drawable.shinpo_launcher_24, R.drawable.shinpo_splash_icon_24, R.drawable.shinpo_thumb_24),
        AppIconOption(25, R.drawable.shinpo_launcher_25, R.drawable.shinpo_splash_icon_25, R.drawable.shinpo_thumb_25),
        AppIconOption(26, R.drawable.shinpo_launcher_26, R.drawable.shinpo_splash_icon_26, R.drawable.shinpo_thumb_26),
        AppIconOption(27, R.drawable.shinpo_launcher_27, R.drawable.shinpo_splash_icon_27, R.drawable.shinpo_thumb_27),
        AppIconOption(28, R.drawable.shinpo_launcher_28, R.drawable.shinpo_splash_icon_28, R.drawable.shinpo_thumb_28),
    )

    /** Start-up backgrounds, shown one after the other on each cold start. */
    val backgrounds = listOf(
        R.drawable.shinpo_splash_bg_01,
        R.drawable.shinpo_splash_bg_02,
        R.drawable.shinpo_splash_bg_03,
        R.drawable.shinpo_splash_bg_04,
        R.drawable.shinpo_splash_bg_05,
        R.drawable.shinpo_splash_bg_06,
        R.drawable.shinpo_splash_bg_07,
        R.drawable.shinpo_splash_bg_08,
        R.drawable.shinpo_splash_bg_09,
        R.drawable.shinpo_splash_bg_10,
        R.drawable.shinpo_splash_bg_11,
        R.drawable.shinpo_splash_bg_12,
        R.drawable.shinpo_splash_bg_13,
    )

    fun byId(id: Int): AppIconOption = options.firstOrNull { it.id == id } ?: options.first()

    /**
     * The icon whose launcher alias is enabled right now. The system keeps that setting, so it is always
     * what the home screen shows, and it cannot be lost when the app restarts straight after a change.
     */
    fun currentId(context: Context): Int {
        val pm = context.packageManager
        fun state(id: Int) = runCatching {
            pm.getComponentEnabledSetting(ComponentName(context.packageName, aliasName(id)))
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        options.firstOrNull { it.id != 0 && state(it.id) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED }
            ?.let { return it.id }
        return 0
    }

    /** Launcher alias for an icon id; alias 0 is the one that is enabled in the manifest. */
    fun aliasName(id: Int) = "eu.kanade.tachiyomi.ui.main.MainActivityIcon$id"
}
// KMK <--
