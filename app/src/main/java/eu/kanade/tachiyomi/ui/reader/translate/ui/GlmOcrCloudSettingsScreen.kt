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

/** Stores the Z.AI GLM-OCR API key separately in the Android Keystore-backed vault. */
class GlmOcrCloudSettingsScreen : Screen() {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val close = LocalScreenClose.current
        val store = remember { Injekt.get<AiProfileStore>() }
        val preferences = remember { Injekt.get<TranslationPreferences>() }
        var apiKey by remember { mutableStateOf("") }
        var message by remember { mutableStateOf<String?>(null) }
        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(title = "GLM-OCR Cloud · Z.AI", navigateUp = { close?.invoke() ?: navigator.pop() }, scrollBehavior = scrollBehavior)
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier.padding(contentPadding).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (store.hasGlmOcrCloudToken()) "يوجد مفتاح GLM-OCR محفوظ ومشفّر على هذا الهاتف."
                    else "أدخل API Key من منصة Z.AI لتفعيل GLM-OCR السحابي.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; message = null },
                    label = { Text("Z.AI API Key") },
                    placeholder = { Text("ألصق المفتاح هنا") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = apiKey.isNotBlank(),
                    onClick = {
                        store.saveGlmOcrCloudToken(apiKey.trim())
                        preferences.requestGlmOcrCloudCredentialReload()
                        apiKey = ""
                        message = "تم حفظ المفتاح مشفّراً في Android Keystore. يمكنك استبداله بهذا الحقل في أي وقت."
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("حفظ / استبدال المفتاح بأمان") }
                OutlinedButton(
                    enabled = store.hasGlmOcrCloudToken(),
                    onClick = {
                        store.clearGlmOcrCloudToken()
                        preferences.requestGlmOcrCloudCredentialReload()
                        apiKey = ""
                        message = "تم مسح مفتاح GLM-OCR من هذا الهاتف."
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("مسح المفتاح") }
                message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                Text(
                    "احصل على المفتاح من منصة Z.AI الرسمية: https://open.bigmodel.cn. عند اختيار GLM-OCR Cloud، تُرسل صورة الصفحة إلى خدمة Z.AI عبر HTTPS لاستعادة النصوص ومربعات مواقعها. لا يُضمّن المفتاح في GitHub أو APK، ولا يتغير توكن PaddleOCR المحفوظ.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}