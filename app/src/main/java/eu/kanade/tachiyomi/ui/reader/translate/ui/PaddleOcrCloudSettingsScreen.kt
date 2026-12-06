package eu.kanade.tachiyomi.ui.reader.translate.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.reader.translate.TranslationPreferences
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore
import tachiyomi.presentation.core.components.material.Scaffold
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Stores the PaddleOCR AI Studio access token only in the Android Keystore-backed vault. */
class PaddleOcrCloudSettingsScreen : Screen() {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val close = LocalScreenClose.current
        val store = remember { Injekt.get<AiProfileStore>() }
        val preferences = remember { Injekt.get<TranslationPreferences>() }
        var token by remember { mutableStateOf("") }
        var message by remember { mutableStateOf<String?>(null) }
        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(title = "PaddleOCR Cloud", navigateUp = { close?.invoke() ?: navigator.pop() }, scrollBehavior = scrollBehavior)
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier.padding(contentPadding).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (store.hasPaddleOcrCloudToken()) "يوجد توكن محفوظ ومشفّر على هذا الهاتف."
                    else "لم يتم حفظ توكن PaddleOCR Cloud بعد.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it; message = null },
                    label = { Text("AI Studio Access Token") },
                    placeholder = { Text("ألصق التوكن هنا") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = token.isNotBlank(),
                    onClick = {
                        store.savePaddleOcrCloudToken(token.trim())
                        preferences.requestOcrCloudCredentialReload()
                        token = ""
                        message = "تم حفظ التوكن مشفّراً. لن يظهر في GitHub أو APK."
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("حفظ التوكن بأمان") }
                OutlinedButton(
                    enabled = store.hasPaddleOcrCloudToken(),
                    onClick = {
                        store.clearPaddleOcrCloudToken()
                        preferences.requestOcrCloudCredentialReload()
                        token = ""
                        message = "تم مسح التوكن المحفوظ من هذا الهاتف."
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("مسح التوكن") }
                message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                Text(
                    "عند اختيار PaddleOCR Cloud كمحرك OCR، تُرسل صورة الصفحة إلى خوادم Paddle الرسمية لاستعادة النصوص وإحداثياتها. تبقى الترجمة والرسم داخل Shinpo، وتظل محركات OCR المحلية متاحة.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
