package eu.kanade.tachiyomi.ui.reader.translate.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiClient
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiException
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfile
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProviderKind
import eu.kanade.tachiyomi.ui.reader.translate.ai.ChatMessage
import eu.kanade.tachiyomi.ui.reader.translate.ai.UsageTotals
import kotlinx.coroutines.launch
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
/** Lists the saved AI providers and lets the user add, edit, test and choose default / fallback. */
class AiModelScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val close = LocalScreenClose.current
        val store = remember { Injekt.get<AiProfileStore>() }
        val profiles by store.profilesFlow().collectAsState(store.profiles())
        val defaultId by store.defaultIdFlow().collectAsState("")
        val fallbackId by store.fallbackIdFlow().collectAsState("")
        val usage by store.usageFlow().collectAsState(emptyMap())
        var editing by remember { mutableStateOf<AiProfile?>(null) }
        var isNew by remember { mutableStateOf(false) }
        var deleting by remember { mutableStateOf<AiProfile?>(null) }
        val effectiveDefault = store.defaultProfile()?.id

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(KMR.strings.ai_model_title),
                    navigateUp = { close?.invoke() ?: navigator.pop() },
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            LazyColumn(
                contentPadding = contentPadding,
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Button(
                            onClick = {
                                isNew = true
                                editing = AiProfile(id = store.newId(), name = "")
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(KMR.strings.ai_model_add)) }
                        Text(
                            text = stringResource(KMR.strings.ai_model_key_note),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (profiles.isEmpty()) {
                            Text(stringResource(KMR.strings.ai_model_empty))
                        }
                    }
                }
                items(profiles, key = { it.id }) { profile ->
                    ProfileCard(
                        profile = profile,
                        store = store,
                        isDefault = profile.id == effectiveDefault,
                        isFallback = profile.id == fallbackId && profile.id != effectiveDefault,
                        usage = usage[profile.id] ?: UsageTotals(),
                        onEdit = {
                            isNew = false
                            editing = profile
                        },
                        onDefault = { store.setDefault(profile.id) },
                        onFallback = { store.setFallback(profile.id) },
                        onDelete = { deleting = profile },
                    )
                }
                item {
                    if (usage.isNotEmpty()) {
                        TextButton(onClick = { store.resetUsage() }) {
                            Text(stringResource(KMR.strings.ai_model_reset_usage))
                        }
                    }
                }
            }
        }

        editing?.let { profile ->
            ProfileDialog(
                initial = profile,
                isNew = isNew,
                store = store,
                onDismiss = { editing = null },
            )
        }
        deleting?.let { profile ->
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text(profile.name) },
                text = { Text(stringResource(KMR.strings.ai_model_delete_confirm)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            store.delete(profile.id)
                            deleting = null
                        },
                    ) { Text(stringResource(KMR.strings.ai_model_delete)) }
                },
                dismissButton = {
                    TextButton(onClick = { deleting = null }) { Text(stringResource(KMR.strings.ai_model_cancel)) }
                },
            )
        }
    }

    @Composable
    private fun ProfileCard(
        profile: AiProfile,
        store: AiProfileStore,
        isDefault: Boolean,
        isFallback: Boolean,
        usage: UsageTotals,
        onEdit: () -> Unit,
        onDefault: () -> Unit,
        onFallback: () -> Unit,
        onDelete: () -> Unit,
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(profile.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${profile.providerKind.label} · ${profile.effectiveModel}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (store.hasKey(profile.id)) {
                        stringResource(KMR.strings.ai_model_key_saved, store.maskedKey(profile.id))
                    } else {
                        stringResource(KMR.strings.ai_model_no_key)
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (isDefault) {
                    Text(stringResource(KMR.strings.ai_model_default), color = MaterialTheme.colorScheme.primary)
                }
                if (isFallback) {
                    Text(stringResource(KMR.strings.ai_model_fallback), color = MaterialTheme.colorScheme.tertiary)
                }
                if (usage.requests > 0) {
                    Text(
                        text = stringResource(
                            KMR.strings.ai_model_usage,
                            usage.requests.toInt(),
                            usage.inputTokens.toInt(),
                            usage.outputTokens.toInt(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val cost = AiProfileStore.estimateCost(profile, usage)
                    Text(
                        text = if (cost != null) {
                            stringResource(KMR.strings.ai_model_cost, "$" + String.format("%.4f", cost))
                        } else {
                            stringResource(KMR.strings.ai_model_cost_unknown)
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onEdit) { Text(stringResource(KMR.strings.ai_model_edit)) }
                    TextButton(onClick = onDelete) { Text(stringResource(KMR.strings.ai_model_delete)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!isDefault) {
                        OutlinedButton(onClick = onDefault) { Text(stringResource(KMR.strings.ai_model_set_default)) }
                    }
                    if (!isFallback && !isDefault) {
                        OutlinedButton(onClick = onFallback) { Text(stringResource(KMR.strings.ai_model_set_fallback)) }
                    }
                }
            }
        }
    }

    @Composable
    private fun ProfileDialog(
        initial: AiProfile,
        isNew: Boolean,
        store: AiProfileStore,
        onDismiss: () -> Unit,
    ) {
        val scope = rememberCoroutineScope()
        val client = remember { Injekt.get<AiClient>() }
        var kind by remember { mutableStateOf(initial.providerKind.takeIf { !isNew } ?: AiProviderKind.OPENAI) }
        var name by remember { mutableStateOf(initial.name) }
        var key by remember { mutableStateOf("") }
        var model by remember { mutableStateOf(initial.model) }
        var visionModel by remember { mutableStateOf(initial.visionModel) }
        var baseUrl by remember { mutableStateOf(initial.baseUrl) }
        var prompt by remember { mutableStateOf(initial.systemPrompt) }
        var priceIn by remember { mutableStateOf(initial.priceInPerMillion?.toString().orEmpty()) }
        var priceOut by remember { mutableStateOf(initial.priceOutPerMillion?.toString().orEmpty()) }
        var kindMenu by remember { mutableStateOf(false) }
        var testing by remember { mutableStateOf(false) }
        var testResult by remember { mutableStateOf<String?>(null) }
        var testSuccess by remember { mutableStateOf<Boolean?>(null) }

        fun invalidateTest() {
            testSuccess = null
            testResult = null
        }
        val okText = stringResource(KMR.strings.ai_model_test_ok)
        val fieldColors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Color(0xFFB67CFF),
            unfocusedBorderColor = Color(0xFF55466A),
            focusedLabelColor = Color(0xFFD0A8FF),
            cursorColor = Color(0xFFD0A8FF),
        )

        fun build() = initial.copy(
            name = name.trim().ifBlank { kind.label },
            kind = kind.id,
            baseUrl = baseUrl.trim(),
            model = model.trim(),
            visionModel = visionModel.trim(),
            systemPrompt = prompt.trim(),
            priceInPerMillion = priceIn.trim().toDoubleOrNull(),
            priceOutPerMillion = priceOut.trim().toDoubleOrNull(),
        )

        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = Color(0xFF120D1D),
            titleContentColor = Color(0xFFF4EFFF),
            textContentColor = Color(0xFFD8CDE8),
            title = { Text(stringResource(if (isNew) KMR.strings.ai_model_add else KMR.strings.ai_model_edit)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        colors = fieldColors,
                        shape = RoundedCornerShape(16.dp),
                        value = name,
                        onValueChange = {
                            name = it
                            invalidateTest()
                        },
                        label = { Text(stringResource(KMR.strings.ai_model_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(onClick = { kindMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(KMR.strings.ai_model_provider) + ": " + kind.label)
                    }
                    DropdownMenu(expanded = kindMenu, onDismissRequest = { kindMenu = false }) {
                        AiProviderKind.entries.filter { it.selectable }.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                onClick = {
                                    kind = option
                                    kindMenu = false
                                    invalidateTest()
                                },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = key,
                        onValueChange = {
                            key = it
                            invalidateTest()
                        },
                        label = { Text(stringResource(KMR.strings.ai_model_api_key)) },
                        supportingText = {
                            if (store.hasKey(initial.id)) Text(stringResource(KMR.strings.ai_model_api_key_keep))
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = {
                            model = it
                            invalidateTest()
                        },
                        label = { Text(stringResource(KMR.strings.ai_model_model_id)) },
                        placeholder = { Text(kind.defaultModel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = visionModel,
                        onValueChange = {
                            visionModel = it
                            invalidateTest()
                        },
                        label = { Text(stringResource(KMR.strings.ai_model_vision_model_id)) },
                        placeholder = { Text(kind.defaultVisionModel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = {
                            baseUrl = it
                            invalidateTest()
                        },
                        label = { Text(stringResource(KMR.strings.ai_model_base_url)) },
                        placeholder = { Text(kind.defaultBaseUrl) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = {
                            prompt = it
                            invalidateTest()
                        },
                        label = { Text(stringResource(KMR.strings.ai_model_system_prompt)) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = priceIn,
                        onValueChange = {
                            priceIn = it
                            invalidateTest()
                        },
                        label = { Text(stringResource(KMR.strings.ai_model_price_in)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = priceOut,
                        onValueChange = {
                            priceOut = it
                            invalidateTest()
                        },
                        label = { Text(stringResource(KMR.strings.ai_model_price_out)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        enabled = !testing,
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = when (testSuccess) {
                                true -> Color(0xFF176B3A)
                                false -> Color(0xFF8B2525)
                                null -> if (testing) Color(0xFF503078) else Color.Transparent
                            },
                            contentColor = Color.White,
                        ),
                        onClick = {
                            testing = true
                            testSuccess = null
                            testResult = null
                            val profile = build()
                            val apiKey = key.trim().ifBlank { store.apiKey(initial.id).orEmpty() }
                            scope.launch {
                                try {
                                    client.chat(
                                        profile = profile,
                                        apiKey = apiKey,
                                        message = ChatMessage(
                                            system = "Reply with the single word OK.",
                                            user = "ping",
                                        ),
                                        useVision = false,
                                    )
                                    testSuccess = true
                                    testResult = okText
                                } catch (e: AiException) {
                                    testSuccess = false
                                    testResult = e.message ?: e.type.name
                                } catch (e: Exception) {
                                    testSuccess = false
                                    testResult = e.message ?: e.javaClass.simpleName
                                } finally {
                                    testing = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                if (testing) KMR.strings.ai_model_testing else KMR.strings.ai_model_test,
                            ),
                        )
                    }
                    testResult?.let {
                        Text(
                            it,
                            color = if (testSuccess == true) Color(0xFF69F0AE) else Color(0xFFFF7777),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        store.save(build(), apiKey = key.trim().takeIf { it.isNotEmpty() })
                        onDismiss()
                    },
                ) { Text(stringResource(KMR.strings.ai_model_save)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(KMR.strings.ai_model_cancel)) }
            },
        )
    }
}
// KMK <--
