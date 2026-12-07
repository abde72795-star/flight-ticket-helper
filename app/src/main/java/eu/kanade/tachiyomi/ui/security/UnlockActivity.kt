package eu.kanade.tachiyomi.ui.security

import android.os.Build
import android.os.Bundle
import android.widget.ImageView
import androidx.biometric.BiometricPrompt
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import eu.kanade.tachiyomi.ui.main.AppIcons
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.startAuthentication
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR

/**
 * Blank activity with a BiometricPrompt.
 */
class UnlockActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // KMK -->
        // The startup artwork waits behind the prompt instead of an empty themed screen.
        // Edge to edge like the main window, so the picture does not shift when this one closes.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(
            ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                // The same picture the start-up effect uses: this start's background and the chosen icon.
                setImageBitmap(AppIcons.splashPicture(context))
            },
        )
        // KMK <--
        startAuthentication(
            stringResource(MR.strings.unlock_app_title, stringResource(MR.strings.app_name)),
            confirmationRequired = false,
            callback = object : AuthenticatorUtil.AuthenticationCallback() {
                override fun onAuthenticationError(
                    activity: FragmentActivity?,
                    errorCode: Int,
                    errString: CharSequence,
                ) {
                    super.onAuthenticationError(activity, errorCode, errString)
                    logcat(LogPriority.ERROR) { errString.toString() }
                    finishAffinity()
                }

                override fun onAuthenticationSucceeded(
                    activity: FragmentActivity?,
                    result: BiometricPrompt.AuthenticationResult,
                ) {
                    super.onAuthenticationSucceeded(activity, result)
                    SecureActivityDelegate.unlock()
                    finish()
                    // KMK: no slide, so the artwork behind appears to be the same picture.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
                    } else {
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    }
                }
            },
        )
    }
}
