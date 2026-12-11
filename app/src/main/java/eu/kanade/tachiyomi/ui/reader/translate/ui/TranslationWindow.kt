package eu.kanade.tachiyomi.ui.reader.translate.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.reader.translate.OcrEngineMode
import eu.kanade.tachiyomi.ui.reader.translate.OcrLanguageProfiles
import eu.kanade.tachiyomi.ui.reader.translate.OcrScheduleMode
import eu.kanade.tachiyomi.ui.reader.translate.PageOrder
import eu.kanade.tachiyomi.ui.reader.translate.PageTranslationService
import eu.kanade.tachiyomi.ui.reader.translate.StyleTemplate
import eu.kanade.tachiyomi.ui.reader.translate.TextStylePreferences
import eu.kanade.tachiyomi.ui.reader.translate.TranslationEngine
import eu.kanade.tachiyomi.ui.reader.translate.TranslationLanguages
import eu.kanade.tachiyomi.ui.reader.translate.TranslationPreferences
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore
import eu.kanade.tachiyomi.ui.reader.translate.font.FontStore
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.roundToInt

// KMK -->
private val Purple = Color(0xFF9C27B0)
private val Pink = Color(0xFFE91E8C)
private val GradientBrush = Brush.horizontalGradient(listOf(Pink, Color(0xFF7B1FA2)))

/**
 * The reader toolbar owns the translation button. This composable only hosts its modal settings
 * dialog; it never draws a floating button over the page.
 */
@Composable
fun TranslationWindow() = TranslationExperienceWindow()

/**
 * The translation controls. It is a modal dialog in the middle of the screen: while it is open the reader
 * and its menus are behind it, and a tap outside or the back gesture closes it.
 */
@Composable
private fun TranslationPanel(onOpenScreen: (Screen) -> Unit) {
    val prefs = remember { Injekt.get<TranslationPreferences>() }
    val style = remember { Injekt.get<TextStylePreferences>() }
    val store = remember { Injekt.get<AiProfileStore>() }
    val fonts = remember { Injekt.get<FontStore>() }
    val enabled by prefs.enabled().collectAsState()
    val template by prefs.styleTemplate().collectAsState()
    val source by prefs.sourceLanguage().collectAsState()
    val ocrRecognitionLanguage by prefs.ocrRecognitionLanguage().collectAsState()
    val target by prefs.targetLanguage().collectAsState()
    val engine by prefs.engine().collectAsState()
    val ocrEngine by prefs.ocrEngine().collectAsState()
    val autoQuickFirst by prefs.ocrAutoQuickFirst().collectAsState()
    val ocrScheduleMode by prefs.ocrScheduleMode().collectAsState()
    val popupBackgroundColor by prefs.popupBackgroundColor().collectAsState()
    val popupBackgroundOpacity by prefs.popupBackgroundOpacity().collectAsState()
    val popupBorderColor by prefs.popupBorderColor().collectAsState()
    val popupBorderOpacity by prefs.popupBorderOpacity().collectAsState()
    val batchSize by prefs.batchSize().collectAsState()
    val speed by prefs.translationSpeed().collectAsState()
    val vision by prefs.visionEnabled().collectAsState()
    val defaultFont by style.defaultFontId().collectAsState()
    val profiles by store.profilesFlow().collectAsState(store.profiles())
    val defaultId by store.defaultIdFlow().collectAsState("")
    val fontList by fonts.fontsFlow().collectAsState(fonts.fonts())
    val status by PageTranslationService.status.collectAsState()
    val recent by PageTranslationService.recent.collectAsState()
    val autoOcrDecision by PageTranslationService.autoOcrDecisions.collectAsState()
    val active = profiles.firstOrNull { it.id == defaultId } ?: profiles.firstOrNull()
    val autoLabel = stringResource(KMR.strings.pref_page_translation_auto)
    fun languageName(code: String) =
        if (code == TranslationLanguages.AUTO) autoLabel else TranslationLanguages.displayNameOf(code)

    Dialog(
        onDismissRequest = { TranslationWindowState.expanded.value = false },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val maxPanelHeight = LocalConfiguration.current.screenHeightDp.dp * 0.82f
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = maxPanelHeight)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(popupBackgroundColor).copy(alpha = popupBackgroundOpacity.coerceIn(0f, 1f)))
                .border(2.dp, Color(popupBorderColor).copy(alpha = popupBorderOpacity.coerceIn(0f, 1f)), RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(KMR.strings.translate_window_title),
                    color = Color.White,
                    fontSize = 18.sp,
                    modifier = Modifier.weight(1f),
                )
                GradientButton(stringResource(KMR.strings.translate_window_collapse)) {
                    TranslationWindowState.expanded.value = false
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f)) {
                    Chooser(
                        label = stringResource(KMR.strings.translate_window_from),
                        current = languageName(source),
                        options = listOf(TranslationLanguages.AUTO to autoLabel) + TranslationLanguages.display,
                        onPick = { prefs.sourceLanguage().set(it) },
                    )
                }
                GradientButton("⇄") {
                    if (source != TranslationLanguages.AUTO) {
                        prefs.sourceLanguage().set(target)
                        prefs.targetLanguage().set(source)
                    }
                }
                Box(modifier = Modifier.weight(1f)) {
                    Chooser(
                        label = stringResource(KMR.strings.translate_window_to),
                        current = languageName(target),
                        options = TranslationLanguages.display,
                        onPick = { prefs.targetLanguage().set(it) },
                    )
                }
            }

            val ocrLanguageOptions = remember(autoLabel) {
                OcrLanguageProfiles.supportedLanguageCodes.map {
                    it to if (it == TranslationLanguages.AUTO) autoLabel else OcrLanguageProfiles.displayName(it)
                }
            }
            Chooser(
                label = "لغة التعرّف على الكتابة (OCR)",
                current = if (ocrRecognitionLanguage == TranslationLanguages.AUTO) autoLabel else OcrLanguageProfiles.displayName(ocrRecognitionLanguage),
                options = ocrLanguageOptions,
                onPick = {
                    prefs.ocrRecognitionLanguage().set(it)
                    prefs.requestRetranslate()
                },
            )
            Text(
                if (ocrRecognitionLanguage == TranslationLanguages.AUTO) {
                    "تلقائي: يستفيد OCR من نص ML Kit لتحديد عائلة الخط. إذا تعذّر تحديدها، سيطلب اختيار لغة OCR بدلاً من تشغيل نموذج غير مناسب."
                } else {
                    "سيستخدم OCR نموذج التعرّف الموافق للغة/الكتابة المحددة، دون تغيير لغة الترجمة."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
            )

            val ocrNames = listOf(
                OcrEngineMode.ASCENT_AUTO.id to "تلقائي · ML Kit ثم PP-OCR عند الحاجة",
                OcrEngineMode.PADDLE.id to "PP-OCRv6 Tiny · محلي",
                OcrEngineMode.PADDLE_V6_TINY_QUICK.id to "PP-OCRv6 Tiny Quick · الأسرع",
                OcrEngineMode.PADDLE_V6_TINY_DETECTOR.id to "PP-OCRv6 Tiny Detector · محلي",
                OcrEngineMode.PADDLE_V6_SMALL.id to "PP-OCRv6 Small · توازن السرعة والدقة",
                OcrEngineMode.PADDLE_MANGA_V6.id to "PP-OCRv6 Manga · محلي",
                OcrEngineMode.PADDLE_V5.id to "PP-OCRv5 · محلي",
                OcrEngineMode.NCNN.id to "Paddle NCNN · محلي",
                OcrEngineMode.MLKIT.id to "Google ML Kit · محلي",
            )
            Chooser(
                label = stringResource(KMR.strings.translate_ocr_engine),
                current = ocrNames.firstOrNull { it.first == ocrEngine }?.second
                    ?: ocrNames.first().second,
                options = ocrNames,
                onPick = { prefs.ocrEngine().set(it) },
            )
            if (ocrEngine == OcrEngineMode.ASCENT_AUTO.id) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("التعرّف السريع أولاً", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                        Text(
                            "يستخدم كاشف PP-OCRv5 نفسه مع Recognizer Tiny للإنجليزية أولاً، ثم يكمل بالـRecognizer الرئيسي للمناطق المتبقية.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp,
                        )
                    }
                    Switch(
                        checked = autoQuickFirst,
                        onCheckedChange = {
                            prefs.ocrAutoQuickFirst().set(it)
                            prefs.requestRetranslate()
                        },
                    )
                }
                Text(
                    autoOcrDecision?.diagnostic()
                        ?: "سيظهر المحرك والنموذج الفعليان وسبب الاختيار بعد أول عملية OCR.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
            }

            val scheduleNames = listOf(
                OcrScheduleMode.SEQUENTIAL.id to "النظام المتتابع · القادمتان سريع، الظاهرة دقيقة",
                OcrScheduleMode.HYBRID_LOOKAHEAD.id to "النظام الهجين · الصفحة الحالية دقيقة + ترجمة استباقية سريعة",
            )
            Chooser(
                label = "نمط تشغيل OCR والترجمة",
                current = scheduleNames.firstOrNull { it.first == ocrScheduleMode }?.second
                    ?: scheduleNames.first().second,
                options = scheduleNames,
                onPick = { prefs.ocrScheduleMode().set(it) },
            )
            Text(
                if (ocrScheduleMode == OcrScheduleMode.HYBRID_LOOKAHEAD.id)
                    "الصفحة الحالية تُقرأ بالمحرك الدقيق. الصفحات القادمة تُفحص سريعاً في الخلفية، وأي صفحة لا يظهر فيها نص تُعاد قراءتها بالدقيق."
                else
                    "أول صفحتين من كل فصل تستخدمان القراءة السريعة، وبقية الصفحات تستخدم محرك OCR الدقيق.",
                color = Color.LightGray,
                fontSize = 12.sp,
            )

            Text("Popup appearance", color = Color.White, fontSize = 15.sp)
            ColorPreferenceControl("Background color", popupBackgroundColor) {
                prefs.popupBackgroundColor().set(it)
            }
            Text("Background opacity: ${(popupBackgroundOpacity * 100).roundToInt()}%", color = Color.White, fontSize = 12.sp)
            Slider(value = popupBackgroundOpacity.coerceIn(0f, 1f), onValueChange = { prefs.popupBackgroundOpacity().set(it) }, valueRange = 0f..1f)
            ColorPreferenceControl("Border color", popupBorderColor) {
                prefs.popupBorderColor().set(it)
            }
            Text("Border opacity: ${(popupBorderOpacity * 100).roundToInt()}%", color = Color.White, fontSize = 12.sp)
            Slider(value = popupBorderOpacity.coerceIn(0f, 1f), onValueChange = { prefs.popupBorderOpacity().set(it) }, valueRange = 0f..1f)

            val engineNames = mapOf(
                TranslationEngine.AI.id to stringResource(KMR.strings.translate_engine_ai),
                TranslationEngine.ONLINE.id to "Google Translate · free",
                TranslationEngine.MYMEMORY.id to "MyMemory · free quota",
                TranslationEngine.YANDEX.id to "Yandex Translate · free web",
                TranslationEngine.REVERSO.id to "Reverso · free web",
                TranslationEngine.MICROSOFT.id to "Microsoft Translator · free web",
                TranslationEngine.DEEPL_WEB.id to "DeepL Web · free unofficial",
                TranslationEngine.GOOGLE_WEB.id to "Google Web · website",
                TranslationEngine.YANDEX_WEB.id to "Yandex Web · website",
                TranslationEngine.BING_WEB.id to "Bing Web · website",
                TranslationEngine.DEEPL_SITE_WEB.id to "DeepL Web · website",
            )
            Chooser(
                label = stringResource(KMR.strings.translate_window_engine),
                current = engineNames[engine].orEmpty(),
                options = engineNames.toList(),
                onPick = { prefs.engine().set(it) },
            )
            val onlineNotice = when (engine) {
                TranslationEngine.MYMEMORY.id ->
                    "MyMemory has a small free daily quota and requires an explicit source language. Google is used automatically if it cannot translate."
                TranslationEngine.YANDEX.id ->
                    "Yandex uses its public web endpoint. It may be rate-limited or changed; Google is used automatically if it fails."
                TranslationEngine.REVERSO.id ->
                    "Reverso supports a smaller set of language pairs. Google is used automatically when the selected pair is unsupported or the service fails."
                TranslationEngine.MICROSOFT.id ->
                    "Microsoft uses its public Bing web endpoint, not Azure. The endpoint is unofficial and may be blocked or changed; Google is used automatically if it fails."
                TranslationEngine.DEEPL_WEB.id ->
                    "DeepL's public web endpoint is unofficial and can rate-limit requests. Google is used automatically if it fails."
                TranslationEngine.GOOGLE_WEB.id ->
                    "Google Web uses the text-translation route behind the Google Translate website; it sends OCR text only."
                TranslationEngine.YANDEX_WEB.id ->
                    "Yandex Web follows the public website route and auto-detects the source language; this route does not accept the app's explicit source-language value."
                TranslationEngine.BING_WEB.id ->
                    "Bing Web uses the current website session token and may be rate-limited or change when Microsoft updates its page."
                TranslationEngine.DEEPL_SITE_WEB.id ->
                    "DeepL Web sends OCR text segments in one website-style batch; its no-key endpoint is unofficial and may rate-limit."
                else -> null
            }
            onlineNotice?.let {
                Text(it, color = Color.LightGray, fontSize = 12.sp)
            }

            val online = engine != TranslationEngine.AI.id

            val batchLevel = when {
                batchSize <= 8 -> 0
                batchSize <= 20 -> 1
                else -> 2
            }
            val batchLabels = listOf("Small · 8 text blocks", "Medium · 20 text blocks", "Large · 60 text blocks")
            Text("Batch grouping: ${batchLabels[batchLevel]}", color = Color.White, fontSize = 13.sp)
            Slider(
                value = batchLevel.toFloat(),
                onValueChange = { value ->
                    prefs.batchSize().set(listOf(8, 20, 60)[value.roundToInt().coerceIn(0, 2)])
                },
                valueRange = 0f..2f,
                steps = 1,
            )
            val speedLevel = speed.coerceIn(0, 2)
            val speedLabels = listOf("Fast · single OCR pass", "Medium · retries empty pages", "Accurate · rechecks uncertain text") // KMK
            Text("Reading level: ${speedLabels[speedLevel]}", color = Color.White, fontSize = 13.sp)
            Slider(
                value = speedLevel.toFloat(),
                onValueChange = { prefs.translationSpeed().set(it.roundToInt().coerceIn(0, 2)) },
                valueRange = 0f..2f,
                steps = 1,
            )

            if (!online) {
                SettingSwitch("Use page image as visual context", vision) { prefs.visionEnabled().set(it) }
            }
            val statusText = when {
                !online && active == null -> stringResource(KMR.strings.translate_window_no_provider)
                !online && active != null && !store.hasKey(active.id) -> stringResource(KMR.strings.ai_model_no_key)
                else -> when (val s = status) {
                    is PageTranslationService.Status.Working -> when (s.stage) {
                        PageTranslationService.Status.Stage.OCR -> "Recognizing text (OCR)…"
                        PageTranslationService.Status.Stage.TRANSLATING -> "Translating grouped text…"
                        PageTranslationService.Status.Stage.RENDERING -> "Rendering translated page…"
                    }
                    is PageTranslationService.Status.Done -> stringResource(KMR.strings.translate_window_status_done)
                    is PageTranslationService.Status.Failed ->
                        stringResource(KMR.strings.translate_window_status_failed, s.message)
                    else -> stringResource(KMR.strings.translate_window_status_idle)
                }
            }
            Text(statusText, color = Color(0xFFD1B3E0), fontSize = 13.sp)

            if (!online && profiles.isNotEmpty()) {
                Chooser(
                    label = stringResource(KMR.strings.ai_model_provider),
                    current = active?.name.orEmpty(),
                    options = profiles.map { it.id to it.name },
                    onPick = { store.setDefault(it) },
                )
                active?.let { profile ->
                    val models = listOf(
                        profile.effectiveModel,
                        profile.providerKind.defaultModel,
                        profile.effectiveVisionModel,
                    ).filter { it.isNotBlank() }.distinct()
                    Chooser(
                        label = stringResource(KMR.strings.ai_model_model_id),
                        current = profile.effectiveModel,
                        options = models.map { it to it },
                        onPick = { store.save(profile.copy(model = it)) },
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (enabled) {
                    GradientButton(stringResource(KMR.strings.pref_page_translation_retranslate)) {
                        // KMK: only the page the reader is on, with the most accurate OCR; never the chapter.
                        PageOrder.selectedIndex()?.let { TranslationWindowState.requestRetry(it) }
                    }
                    GradientButton(stringResource(KMR.strings.translate_window_show_original)) {
                        prefs.enabled().set(false)
                    }
                } else {
                    GradientButton(stringResource(KMR.strings.translate_window_start)) {
                        prefs.enabled().set(true)
                    }
                }
            }

            val templateNames = mapOf(
                StyleTemplate.PROFESSIONAL.id to stringResource(KMR.strings.page_translation_style_professional),
                StyleTemplate.NATURAL.id to stringResource(KMR.strings.page_translation_style_natural),
                StyleTemplate.LITERAL.id to stringResource(KMR.strings.page_translation_style_literal),
                StyleTemplate.NOVEL.id to stringResource(KMR.strings.page_translation_style_novel),
                StyleTemplate.MANHWA.id to stringResource(KMR.strings.page_translation_style_manhwa),
                StyleTemplate.YOUTH.id to stringResource(KMR.strings.page_translation_style_youth),
                StyleTemplate.CUSTOM.id to stringResource(KMR.strings.page_translation_style_custom),
            )
            Chooser(
                label = stringResource(KMR.strings.pref_page_translation_style),
                current = templateNames[template].orEmpty(),
                options = templateNames.toList(),
                onPick = { prefs.styleTemplate().set(it) },
            )
            val systemFont = stringResource(KMR.strings.fonts_system)
            Chooser(
                label = stringResource(KMR.strings.fonts_default),
                current = fontList.firstOrNull { it.id == defaultFont }?.name ?: systemFont,
                options = listOf("" to systemFont) + fontList.map { it.id to it.name },
                onPick = { style.defaultFontId().set(it) },
            )

            recent?.let { page ->
                Text(
                    stringResource(KMR.strings.translate_window_original) + " → " +
                        stringResource(KMR.strings.translate_window_translated) +
                        if (page.usedVision) " · " + stringResource(KMR.strings.translate_window_vision_used) else "",
                    color = Color(0xFFD1B3E0),
                    fontSize = 12.sp,
                )
                page.items.take(MAX_LISTED).forEach { (original, translated) ->
                    Column {
                        Text(original, color = Color(0xFF9E9E9E), fontSize = 12.sp)
                        Text(translated, color = Color.White, fontSize = 14.sp)
                    }
                }
            } ?: Text(
                stringResource(KMR.strings.translate_window_nothing),
                color = Color(0xFF9E9E9E),
                fontSize = 12.sp,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton(stringResource(KMR.strings.translate_window_api_settings)) {
                    onOpenScreen(AiModelScreen())
                }
                GradientButton(stringResource(KMR.strings.translate_window_font_settings)) {
                    onOpenScreen(FontManagerScreen())
                }
            }
        }
    }
}

private const val MAX_LISTED = 30

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun GradientButton(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(GradientBrush)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White, fontSize = 13.sp)
    }
}

@Composable
private fun Chooser(label: String, current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, Purple, RoundedCornerShape(12.dp))
                .clickable { open = true }
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            // The marks keep "Label: value" in reading order when the window is right-to-left.
            Text("\u202A$label: $current\u202C", color = Color.White, fontSize = 13.sp)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (id, name) ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = {
                        open = false
                        onPick(id)
                    },
                )
            }
        }
    }
}
// KMK <--

@Composable
private fun ColorPreferenceControl(label: String, colorValue: Int, onColorChange: (Int) -> Unit) {
    val selected = Color(colorValue)
    Text(label, color = Color.White, fontSize = 12.sp)
    listOf("R" to selected.red, "G" to selected.green, "B" to selected.blue).forEach { (channel, value) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(channel, color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp))
            Slider(value = value, onValueChange = { next ->
                val updated = when (channel) {
                    "R" -> Color(next, selected.green, selected.blue)
                    "G" -> Color(selected.red, next, selected.blue)
                    else -> Color(selected.red, selected.green, next)
                }
                onColorChange(updated.toArgb())
            }, valueRange = 0f..1f)
        }
    }
}
