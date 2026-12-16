package eu.kanade.tachiyomi.ui.reader.translate.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ColorLens
import androidx.compose.material.icons.outlined.FontDownload
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.reader.translate.HayaiEraser
import eu.kanade.tachiyomi.ui.reader.translate.InpaintModel
import eu.kanade.tachiyomi.ui.reader.translate.OcrEngineMode
import eu.kanade.tachiyomi.ui.reader.translate.OcrScheduleMode
import eu.kanade.tachiyomi.ui.reader.translate.PageOrder
import eu.kanade.tachiyomi.ui.reader.translate.PageTranslationService
import eu.kanade.tachiyomi.ui.reader.translate.StyleTemplate
import eu.kanade.tachiyomi.ui.reader.translate.TextStylePreferences
import eu.kanade.tachiyomi.ui.reader.translate.TranslationEngine
import eu.kanade.tachiyomi.ui.reader.translate.TranslationLanguages
import eu.kanade.tachiyomi.ui.reader.translate.TranslationPreferences
import eu.kanade.tachiyomi.ui.reader.translate.ui.TranslationWindowState
import kotlinx.coroutines.delay
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.roundToInt

private enum class PopupPage { HOME, APPEARANCE, POWER, API, FONT }
private val PopupAccent: Color
    @Composable get() = MaterialTheme.colorScheme.primary
private val PopupBackground: Brush
    @Composable get() = Brush.horizontalGradient(
        listOf(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.surfaceContainerHigh),
    )
private val PopupAction: Brush
    @Composable get() = Brush.horizontalGradient(
        listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary),
    )

@Composable
fun TranslationExperienceWindow() {
    val expanded by TranslationWindowState.expanded.collectAsState()
    val preferences = remember { Injekt.get<TranslationPreferences>() }
    val appTheme by remember { Injekt.get<UiPreferences>().appTheme() }.collectAsState()
    val isPlanetTheme = appTheme == AppTheme.SHINPO_PLANET
    val target by preferences.targetLanguage().collectAsState()
    val popupWidth by preferences.popupWidthScale().collectAsState()
    val popupRadius by preferences.popupCornerRadius().collectAsState()
    val popupStyle by preferences.popupStyle().collectAsState()
    val popupBorderColor by preferences.popupBorderColor().collectAsState()
    val popupBorderOpacity by preferences.popupBorderOpacity().collectAsState()
    val popupBg by preferences.popupBackgroundColor().collectAsState()
    val popupBgAlpha by preferences.popupBackgroundOpacity().collectAsState()
    var page by remember { mutableStateOf(PopupPage.HOME) }
    var screen by remember { mutableStateOf<Screen?>(null) }
    if (!expanded) return
    val direction = if (target == "ar") LayoutDirection.Rtl else LocalLayoutDirection.current
    androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Dialog(
            onDismissRequest = {
                // Only the root settings panel is dismissible by tapping outside.
                if (page == PopupPage.HOME && screen == null) TranslationWindowState.expanded.value = false
            },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.82f
            Column(
                Modifier.fillMaxWidth(popupWidth.coerceIn(0.72f, 0.99f)).height(maxHeight)
                    .clip(RoundedCornerShape(popupRadius.coerceIn(8f, 40f).dp))
                    .background(
                        brush = if (screen is FontManagerScreen) {
                            Brush.linearGradient(listOf(Color.Transparent, Color.Transparent))
                        } else if (popupStyle == "planet" || popupStyle == "neon" || (isPlanetTheme && popupStyle != "quiet")) {
                            PopupBackground
                        } else {
                            when (popupStyle) {
                                "quiet" -> Brush.linearGradient(listOf(Color(popupBg).copy(alpha = popupBgAlpha.coerceIn(0.12f, 1f)), Color(popupBg).copy(alpha = popupBgAlpha.coerceIn(0.12f, 1f))))
                                else -> Brush.linearGradient(listOf(Color(popupBg).copy(alpha = (popupBgAlpha * 0.72f).coerceIn(0.08f, 0.96f)), Color(popupBg).copy(alpha = (popupBgAlpha * 0.72f).coerceIn(0.08f, 0.96f))))
                            }
                        },
                    )
                    .border(
                        1.5.dp,
                        // KMK -->
                        // The RGB sliders must always change the frame, in every style.
                        Color(popupBorderColor).copy(alpha = popupBorderOpacity.coerceIn(0f, 1f)),
                        // KMK <--
                        RoundedCornerShape(popupRadius.coerceIn(8f, 40f).dp),
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (screen != null) {
                    PopupHeader("الإعدادات", true) {
                        screen = null
                        page = PopupPage.HOME
                    }
                    Box(Modifier.weight(1f)) {
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalScreenClose provides {
                                screen = null
                                page = PopupPage.HOME
                            },
                        ) { Navigator(screen!!) }
                    }
                } else {
                    val title = when (page) {
                        PopupPage.HOME -> stringResource(KMR.strings.translate_window_title)
                        PopupPage.APPEARANCE -> "إعدادات النافذة المنبثقة"
                        PopupPage.POWER -> "قوة الترجمة"
                        PopupPage.API -> "نماذج الترجمة وواجهات API"
                        PopupPage.FONT -> "إعدادات الخط"
                    }
                    PopupHeader(title, page != PopupPage.HOME) {
                        if (page == PopupPage.HOME) {
                            TranslationWindowState.expanded.value = false
                        } else {
                            page = PopupPage.HOME
                        }
                    }
                    when (page) {
                        PopupPage.HOME -> PopupHome(
                            onAppearance = { page = PopupPage.APPEARANCE },
                            onPower = { page = PopupPage.POWER },
                            onApi = { screen = AiModelScreen() },
                            onFont = { screen = FontManagerScreen() },
                        )
                        PopupPage.APPEARANCE -> PopupAppearance()
                        PopupPage.POWER -> PopupPower()
                        else -> Spacer(Modifier.height(1.dp))
                    }
                }
            }
            // The modal owns secondary-page back navigation. Android's edge-swipe
            // back gesture dispatches here just like the system back button.
            BackHandler(enabled = page != PopupPage.HOME || screen != null) {
                screen = null
                page = PopupPage.HOME
            }
        }
    }
}

// KMK -->
@Composable
private fun translationEngineOptions(): Map<String, String> {
    return mapOf(
        TranslationEngine.AI.id to stringResource(KMR.strings.translate_engine_ai),
        TranslationEngine.ONLINE.id to "Google Translate",
        TranslationEngine.MYMEMORY.id to "MyMemory",
        TranslationEngine.YANDEX.id to "Yandex Translate",
        TranslationEngine.REVERSO.id to "Reverso",
        TranslationEngine.MICROSOFT.id to "Microsoft Translator",
        TranslationEngine.DEEPL_WEB.id to "DeepL Web",
        TranslationEngine.CAIYUN.id to "Caiyun Web · للنص الصيني",
        TranslationEngine.GOOGLE_WEB.id to "Google Web · موقع Google",
        TranslationEngine.YANDEX_WEB.id to "Yandex Web · موقع Yandex",
        TranslationEngine.BING_WEB.id to "Bing Web · موقع Microsoft",
        TranslationEngine.DEEPL_SITE_WEB.id to "DeepL Web · موقع DeepL",
    )
}
// KMK <--

@Composable
private fun PopupHeader(title: String, back: Boolean, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 17.sp, modifier = Modifier.weight(1f))
        if (back) {
            Icon(
                Icons.Outlined.ArrowBack,
                "رجوع",
                tint = PopupAccent,
                modifier = Modifier.clip(CircleShape).clickable(onClick = onAction).padding(8.dp),
            )
        } else {
            Text("إغلاق", color = PopupAccent, modifier = Modifier.clickable(onClick = onAction).padding(8.dp))
        }
    }
}

@Composable
private fun PopupHome(onAppearance: () -> Unit, onPower: () -> Unit, onApi: () -> Unit, onFont: () -> Unit) {
    val prefs = remember { Injekt.get<TranslationPreferences>() }
    val source by prefs.sourceLanguage().collectAsState()
    val target by prefs.targetLanguage().collectAsState()
    val ocr by prefs.ocrEngine().collectAsState()
    val ocrLanguage by prefs.ocrRecognitionLanguage().collectAsState()
    val enabled by prefs.enabled().collectAsState()
    val auto = stringResource(KMR.strings.pref_page_translation_auto)
    fun lang(code: String) = if (code == TranslationLanguages.AUTO) auto else TranslationLanguages.displayNameOf(code)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        val retrying by TranslationWindowState.retrying.collectAsState()
        val retryCompleted by TranslationWindowState.retryCompleted.collectAsState()
        PopupButton(
            when {
                retrying -> "جاري إعادة OCR والترجمة..."
                retryCompleted -> "اكتملت إعادة الترجمة"
                else -> "إعادة فحص الصفحة وما يظهر على الشاشة"
            },
        ) {
            PageOrder.selectedPage()?.let { (chapterId, pageIndex) ->
                TranslationWindowState.requestRetry(chapterId, pageIndex, includeVisible = true)
            }
        }
        Text(
            "يعيد قراءة الصفحة الحالية والمناطق الظاهرة على الشاشة، ويحتفظ بالترجمات خارج الإطار المرئي.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                PopupChooser("من", lang(source), listOf(TranslationLanguages.AUTO to auto) + TranslationLanguages.display) { prefs.sourceLanguage().set(it) }
            }
            PopupButton("⇄") {
                if (source != TranslationLanguages.AUTO) {
                    prefs.sourceLanguage().set(target)
                    prefs.targetLanguage().set(source)
                }
            }
            Box(Modifier.weight(1f)) {
                PopupChooser("إلى", lang(target), TranslationLanguages.display) { prefs.targetLanguage().set(it) }
            }
        }
        // KMK -->
        val engineOptions = translationEngineOptions()
        val translationEngine by prefs.engine().collectAsState()
        PopupChooser("محرك الترجمة", engineOptions[translationEngine].orEmpty(), engineOptions.toList()) {
            prefs.engine().set(it)
            prefs.requestRetranslate()
        }
        if (translationEngine == TranslationEngine.CAIYUN.id) {
            Text(
                "Caiyun Web مخصص للنص الصيني فقط. عند اختيار مصدر آخر أو فشل الترجمة/ظهور نص غير مترجم، ينتقل التطبيق تلقائيًا إلى Google.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
            )
        }
        // KMK <--
        // KMK -->
        val advancedOcr by prefs.ocrAdvancedUnlocked().collectAsState()
        if (advancedOcr) {
            // KMK <--
            val ocrItems = listOf(
                OcrEngineMode.PADDLE.id to "PP-OCRv6 · محلي",
                OcrEngineMode.PADDLE_MANGA_V6.id to "PP-OCRv6 Manga · محلي",
                OcrEngineMode.PADDLE_V5.id to "PP-OCRv5 · محلي",
                OcrEngineMode.NCNN.id to "Paddle NCNN · محلي",
                OcrEngineMode.MLKIT.id to stringResource(KMR.strings.translate_ocr_mlkit),
            )
            val selectedOcrIndex = ocrItems.indexOfFirst { it.first == ocr }.coerceAtLeast(0)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                    .border(1.dp, PopupAccent.copy(alpha = 0.5f), RoundedCornerShape(11.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("محرك OCR", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
                    Text(ocrItems[selectedOcrIndex].second, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
                }
                Text(
                    "⌄",
                    color = PopupAccent,
                    fontSize = 20.sp,
                    modifier = Modifier.clip(CircleShape).clickable {
                        prefs.ocrEngine().set(ocrItems[(selectedOcrIndex + 1) % ocrItems.size].first)
                    }.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            Text(
                "اختيار محرك OCR يدوي؛ لا يوجد تبديل تلقائي للمحرك حسب اللغة.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
            )
            if (ocr == OcrEngineMode.PADDLE.id || ocr == OcrEngineMode.PADDLE_V5.id) {
                PopupChooser(
                    "لغة قاموس OCR",
                    lang(ocrLanguage),
                    listOf(TranslationLanguages.AUTO to auto) + TranslationLanguages.display,
                ) {
                    prefs.ocrRecognitionLanguage().set(it)
                    prefs.requestRetranslate()
                }
                Text(
                    "هذا يحدد قاموس التعرف لمحركات Paddle فقط، ولا يحدد اللغات التي يسمح شريط الترجمة بإرسالها.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
            }
            // KMK -->
            val scheduleMode by prefs.ocrScheduleMode().collectAsState()
            val scheduleItems = listOf(
                OcrScheduleMode.SEQUENTIAL.id to "المتتابع: أول صفحتين قادمتين سريع، والصفحة الظاهرة دقيقة دائماً",
                OcrScheduleMode.HYBRID_LOOKAHEAD.id to "النظام الهجين: فحص سريع مسبق وإعادة دقيقة للفائت",
                OcrScheduleMode.FAST_CHAPTER.id to "نظام الفصل السريع: أول صفحتين سريع والباقي دقيق مسبقاً",
            )
            PopupChooser(
                "نظام جدولة الترجمة",
                scheduleItems.firstOrNull { it.first == scheduleMode }?.second ?: scheduleItems.first().second,
                scheduleItems,
            ) {
                prefs.ocrScheduleMode().set(it)
                prefs.requestRetranslate()
            }
            // KMK: pages ahead are translated in pairs to the end of the chapter, so there is no count to pick.
            val scoutLevel by prefs.scoutLevel().collectAsState()
            val scoutLevels = listOf("0" to "سريع", "1" to "متوسط")
            PopupChooser("الفحص الأولي للصفحات التالية", scoutLevels[scoutLevel.coerceIn(0, 1)].second, scoutLevels) {
                prefs.scoutLevel().set(it.toInt())
            }
            // KMK <--
            // KMK -->
        }
        // KMK <--
        // KMK -->
        val circleTiles by prefs.popupCircleTiles().collectAsState()
        val tiles = listOf(
            TileSpec(Icons.Outlined.ColorLens, "إعدادات النافذة المنبثقة", "الألوان والشفافية وحجم النافذة", onAppearance),
            TileSpec(Icons.Outlined.Tune, "قوة الترجمة", "السرعة وكمية النصوص المرسلة", onPower),
            TileSpec(Icons.Outlined.AutoAwesome, "نماذج الترجمة وواجهات API", "المزوّد والنموذج ومفتاح API", onApi),
            TileSpec(Icons.Outlined.FontDownload, "إعدادات الخط", "نوع الخط وتخصيصه", onFont),
        )
        androidx.compose.animation.Crossfade(targetState = circleTiles, label = "popupTiles") { circles ->
            if (circles) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    tiles.chunked(3).forEach { rowTiles ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowTiles.forEach { PopupCircleTile(it, Modifier.weight(1f)) }
                            repeat(3 - rowTiles.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    tiles.forEach { PopupTile(it.icon, it.title, it.detail, it.onClick) }
                }
            }
        }
        // KMK <--
        // KMK -->
        val textStyle = remember { Injekt.get<TextStylePreferences>() }
        val autoOutline by textStyle.autoOutline().collectAsState()
        PopupSwitch("حدود معاكسة للون الخط", autoOutline) { textStyle.autoOutline().set(it) }
        InpaintChooser(textStyle)
        // KMK <--
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            // KMK -->
            Switch(checked = enabled, onCheckedChange = { prefs.enabled().set(it) })
            Text(if (enabled) "الترجمة مفعّلة" else "الترجمة متوقفة", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
            // KMK <--
        }
    }
}

// KMK -->
/** Arrows cycle through the ways of rebuilding the background; the page follows once the arrows rest. */
@Composable
private fun InpaintChooser(textStyle: TextStylePreferences) {
    val preference = remember { textStyle.inpaintModel() }
    val saved by preference.collectAsState()
    val failed by HayaiEraser.failed.collectAsState()
    var shown by remember { mutableStateOf(InpaintModel.fromId(saved)) }
    fun redraw() = textStyle.inpaintRevision().let { it.set(it.get() + 1) }
    fun apply(model: InpaintModel) {
        if (preference.get() != model.id) {
            preference.set(model.id)
            if (model == InpaintModel.HAYAI_NANO) HayaiEraser.retry() else HayaiEraser.release()
            redraw()
        }
    }
    LaunchedEffect(shown) {
        delay(1500)
        apply(shown)
    }
    // Closing the popup keeps the last choice shown.
    DisposableEffect(Unit) { onDispose { apply(shown) } }
    val hayaiFailed = shown == InpaintModel.HAYAI_NANO && (failed || !HayaiEraser.isAvailable())
    var modelMenuExpanded by remember { mutableStateOf(false) }

    Text("محرك ترميم الخلفية", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PopupButton("‹") { shown = shown.next(-1) }
        Box(Modifier.weight(1f)) {
            Text(
                text = shown.label,
                color = if (hayaiFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .clickable { modelMenuExpanded = true }
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            )
            DropdownMenu(
                expanded = modelMenuExpanded,
                onDismissRequest = { modelMenuExpanded = false },
            ) {
                InpaintModel.entries.forEach { model ->
                    DropdownMenuItem(
                        text = { Text(if (model == shown) "✓ ${model.label}" else model.label) },
                        onClick = {
                            shown = model
                            modelMenuExpanded = false
                        },
                    )
                }
            }
        }
        PopupButton("›") { shown = shown.next(1) }
    }
    when {
        shown == InpaintModel.OPENCV ->
            Text("OpenCV · محرك محلي احتياطي بلا نموذج", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
        shown == InpaintModel.ASCENT_UV ->
            Text(
                "Shinpo UV (Ascent) · ترميم محلي يستدل على ألوان الخلفية ويعيد بناء منطقة النص؛ يتحول إلى OpenCV إذا تعذر الإصلاح.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
            )
        !HayaiEraser.isAvailable() ->
            Text("هذه النسخة بُنيت بدون نموذج Hayai؛ يُستعمل OpenCV", color = MaterialTheme.colorScheme.error, fontSize = 10.sp)
        failed ->
            Text("تعذر تشغيل Hayai Nano؛ استُخدم OpenCV تلقائياً لهذه الصفحة", color = MaterialTheme.colorScheme.error, fontSize = 10.sp)
        else ->
            Text("Hayai Nano مدمج في التطبيق، يعمل بلا إنترنت", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
    }
}
// KMK <--

@Composable
private fun PopupAppearance() {
    val prefs = remember { Injekt.get<TranslationPreferences>() }
    val bg by prefs.popupBackgroundColor().collectAsState()
    val bgAlpha by prefs.popupBackgroundOpacity().collectAsState()
    val border by prefs.popupBorderColor().collectAsState()
    val borderAlpha by prefs.popupBorderOpacity().collectAsState()
    val controlScale by prefs.popupControlScale().collectAsState()
    val cornerRadius by prefs.popupCornerRadius().collectAsState()
    val popupWidth by prefs.popupWidthScale().collectAsState()
    val popupStyle by prefs.popupStyle().collectAsState()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PopupSection("الألوان والخلفية والإطار") {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                PopupControl("شفافية الخلفية", (bgAlpha * 100).roundToInt().toString() + "%") {
                    PlanetSlider(bgAlpha.coerceIn(0f, 1f), { prefs.popupBackgroundOpacity().set(it) }, modifier = Modifier.height((44f * controlScale.coerceIn(0.75f, 1.35f)).dp))
                }
                PopupControl("لون الخلفية", "RGB") {
                    PopupColorChannels(bg) {
                        prefs.popupBackgroundColor().set(it)
                        if (popupStyle == "planet" || popupStyle == "neon") prefs.popupStyle().set("quiet")
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                PopupControl("شفافية الإطار", (borderAlpha * 100).roundToInt().toString() + "%") {
                    PlanetSlider(borderAlpha.coerceIn(0f, 1f), { prefs.popupBorderOpacity().set(it) }, modifier = Modifier.height((44f * controlScale.coerceIn(0.75f, 1.35f)).dp))
                }
                PopupControl("لون الإطار", "RGB") { PopupColorChannels(border) { prefs.popupBorderColor().set(it) } }
            }
            Text("ألوان خلفية جاهزة", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            // KMK -->
            // Picking a ready colour means the user wants that colour: the themed styles ignore it, so switch to a plain one.
            val presets = listOf(
                0xFF171020.toInt(), 0xFF241331.toInt(), 0xFF090711.toInt(), 0xFF30203D.toInt(),
                0xFFB8891A.toInt(), 0xFF3D2E08.toInt(), 0xFF0B1B33.toInt(), 0xFF0B2A21.toInt(),
                0xFF3A0D18.toInt(), 0xFF06303A.toInt(), 0xFF1E1F24.toInt(), 0xFF40202F.toInt(),
            )
            presets.chunked(4).forEach { rowColors ->
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    rowColors.forEach { color ->
                        Box(
                            Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(9.dp))
                                .background(Color(color)).border(1.dp, PopupAccent.copy(alpha = 0.6f), RoundedCornerShape(9.dp))
                                .clickable {
                                    prefs.popupBackgroundColor().set(color)
                                    if (popupStyle == "planet" || popupStyle == "neon") prefs.popupStyle().set("quiet")
                                },
                        )
                    }
                }
            }
            // KMK <--
        }
        PopupSection("الحجم والنمط") {
            Text("استدارة الحواف: " + cornerRadius.roundToInt().toString() + "dp", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
            PlanetSlider(cornerRadius.coerceIn(8f, 40f), { prefs.popupCornerRadius().set(it) }, valueRange = 8f..40f)
            Text("حجم النافذة: " + (popupWidth * 100).roundToInt().toString() + "%", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
            PlanetSlider(popupWidth.coerceIn(0.72f, 0.99f), { prefs.popupWidthScale().set(it) }, valueRange = 0.72f..0.99f)
            Text("حجم عناصر التحكم: " + (controlScale * 100).roundToInt().toString() + "%", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
            PlanetSlider(controlScale.coerceIn(0.75f, 1.35f), { prefs.popupControlScale().set(it) }, valueRange = 0.75f..1.35f)
            // KMK -->
            val circleTiles by prefs.popupCircleTiles().collectAsState()
            PopupSwitch("أزرار دائرية في الصفحة الرئيسية", circleTiles) { prefs.popupCircleTiles().set(it) }
            // KMK <--
            PopupChooser("نمط المظهر", popupStyle, listOf("glass" to "زجاجي شفاف", "neon" to "نيون", "quiet" to "زجاجي هادئ", "planet" to "كوكبي · يتبع الثيم")) { prefs.popupStyle().set(it) }
        }
        Text("تُحفظ التغييرات وتظهر معاينتها مباشرة.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
    }
}

@Composable
private fun PopupPower() {
    val prefs = remember { Injekt.get<TranslationPreferences>() }
    val engine by prefs.engine().collectAsState()
    val speed by prefs.translationSpeed().collectAsState()
    val style by prefs.styleTemplate().collectAsState()
    val customStyle by prefs.customStyle().collectAsState()
    val cacheMb by prefs.cacheMaxMb().collectAsState()
    val backgroundSensitivity by prefs.ocrBackgroundSensitivity().collectAsState()
    val confidenceThreshold by prefs.ocrConfidenceThreshold().collectAsState()
    val filtersEnabled by prefs.ocrQualityFiltersEnabled().collectAsState()
    val sourceLanguage by prefs.sourceLanguage().collectAsState()
    val languageStage by prefs.translationLanguageStage().collectAsState()
    val secondaryLanguage by prefs.translationSecondaryLanguage().collectAsState()
    val tertiaryLanguage by prefs.translationTertiaryLanguage().collectAsState()
    val autoLanguage = stringResource(KMR.strings.pref_page_translation_auto)
    fun languageName(code: String) = if (code == TranslationLanguages.AUTO) autoLanguage else TranslationLanguages.displayNameOf(code)
    val languageOptions = listOf(TranslationLanguages.AUTO to "تلقائي حسب كثافة الصفحة") +
        TranslationLanguages.display.filter { it.first != sourceLanguage }
    val styles = mapOf(
        StyleTemplate.PROFESSIONAL.id to stringResource(KMR.strings.page_translation_style_professional),
        StyleTemplate.NATURAL.id to stringResource(KMR.strings.page_translation_style_natural),
        StyleTemplate.LITERAL.id to stringResource(KMR.strings.page_translation_style_literal),
        StyleTemplate.NOVEL.id to stringResource(KMR.strings.page_translation_style_novel),
        StyleTemplate.MANHWA.id to stringResource(KMR.strings.page_translation_style_manhwa),
        StyleTemplate.YOUTH.id to stringResource(KMR.strings.page_translation_style_youth),
        StyleTemplate.CUSTOM.id to stringResource(KMR.strings.page_translation_style_custom),
    )
    // KMK -->
    val speedNames = listOf("الأسرع", "متوازنة", "دقيقة")
    val speedHints = listOf(
        "قراءة سريعة واحدة لكل صفحة؛ قد تفوتها بعض الأسطر.",
        "قراءة سريعة ثم نظرة ثانية لما فاتها، بوقت أطول قليلاً.",
        "أدق قراءة لكل سطر، مع إعادة القراءة بحجم أكبر حيث لا يكون الأمر مؤكداً.",
    )
    // KMK <--
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PopupSection("الأداء وحجم المجموعات") {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                PopupControl("مستوى القراءة", speedNames[speed.coerceIn(0, 2)]) {
                    PlanetSlider(speed.coerceIn(0, 2).toFloat(), {
                        prefs.translationSpeed().set(it.roundToInt().coerceIn(0, 2))
                    }, valueRange = 0f..2f, steps = 1)
                }
            }
            // KMK
            Text(
                "الدفعات: 400 حرف، ثم 700، ثم 1500",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
            )
            Text(speedHints[speed.coerceIn(0, 2)], color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp) // KMK
            Text("الفاصل بين الدفعات: " + listOf("0 ms", "180 ms", "500 ms")[speed.coerceIn(0, 2)], color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
        PopupSection("نطاق اللغات المسموح بترجمتها") {
            Text(
                "يكتشف OCR النصوص أولاً، ثم يرسل التطبيق اللغات المسموح بها فقط إلى المترجم.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
            )
            val stageLabel = when (languageStage.coerceIn(1, 3)) {
                1 -> "المرحلة 1 · اللغة المختارة فقط"
                2 -> "المرحلة 2 · معتدل · لغتان كحد أقصى"
                else -> "المرحلة 3 · موسّع · ثلاث لغات كحد أقصى"
            }
            Text(stageLabel, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
            PlanetSlider(
                languageStage.coerceIn(1, 3).toFloat(),
                {
                    prefs.translationLanguageStage().set(it.roundToInt().coerceIn(1, 3))
                    prefs.requestRetranslate()
                },
                valueRange = 1f..3f,
                steps = 1,
            )
            Text("حرّك المؤشر بين المراحل؛ يتغير عدد اللغات المرسلة فعليًا.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
            if (languageStage >= 2) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("🌐", fontSize = 19.sp)
                    Box(Modifier.weight(1f)) {
                        PopupChooser("اللغة الثانية", languageName(secondaryLanguage), languageOptions) {
                            prefs.translationSecondaryLanguage().set(it)
                            prefs.requestRetranslate()
                        }
                    }
                }
                Text(
                    if (secondaryLanguage == TranslationLanguages.AUTO) {
                        "تُختار اللغة الثانية تلقائيًا حسب كثافة النصوص المكتشفة."
                    } else {
                        "تُترجم اللغة الثانية المحددة فقط عندما يكتشفها OCR في الصفحة."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
            }
            if (languageStage >= 3) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("🌐", fontSize = 19.sp)
                    Box(Modifier.weight(1f)) {
                        PopupChooser(
                            "اللغة الثالثة",
                            languageName(tertiaryLanguage),
                            languageOptions.filter { it.first == TranslationLanguages.AUTO || it.first != secondaryLanguage },
                        ) {
                            prefs.translationTertiaryLanguage().set(it)
                            prefs.requestRetranslate()
                        }
                    }
                }
                Text(
                    if (tertiaryLanguage == TranslationLanguages.AUTO) {
                        "تُختار اللغة الثالثة من أكثر اللغات ظهورًا بعد استبعاد اللغتين السابقتين."
                    } else {
                        "تُترجم اللغة الثالثة المحددة فقط عندما يكتشفها OCR في الصفحة."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
            }
        }
        PopupSection("أسلوب الترجمة") {
            PopupChooser("الأسلوب", styles[style].orEmpty(), styles.toList()) { prefs.styleTemplate().set(it) }
            if (style == StyleTemplate.CUSTOM.id) {
                OutlinedTextField(
                    value = customStyle,
                    onValueChange = { prefs.customStyle().set(it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("تعليمات أسلوب الترجمة المخصص") },
                    minLines = 2,
                )
            }
        }
        PopupSection("حالة الترجمة") {
            // KMK -->
            val diagnostics by prefs.ocrDiagnostics().collectAsState()
            PopupControl("تشخيص OCR (ينسخ التقرير)", if (diagnostics) "مفعّل" else "متوقف") {
                Switch(checked = diagnostics, onCheckedChange = { prefs.ocrDiagnostics().set(it) })
            }
            // KMK <--
            Text("تُرسل جميع النصوص الصالحة التي يكتشفها OCR إلى محرك الترجمة دون تصنيفها إلى حوار أو سرد أو مؤثرات صوتية. عند اختيار PaddleOCR Cloud تُرسل صورة الصفحة إلى خوادم Paddle لتنفيذ OCR؛ أما المحركات المحلية فتعالج الصورة على الهاتف.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
        // KMK -->
        val advancedUnlocked by prefs.ocrAdvancedUnlocked().collectAsState()
        // KMK <--
        if (advancedUnlocked) {
            PopupSection(stringResource(KMR.strings.translate_ocr_filter_title)) {
                // KMK
                PopupSwitch("تفعيل الفلاتر الذكية", filtersEnabled) {
                    prefs.ocrQualityFiltersEnabled().set(it)
                    prefs.requestRetranslate()
                }
                Text(
                    if (filtersEnabled) {
                        "تصنّف النتائج حسب النص واللغة والاتجاه أولاً، ثم تطبّق فحوص الثقة والهندسة والخلفية."
                    } else {
                        "وضع المقارنة: تمر نتائج محرك OCR قبل فلاتر الجودة المشتركة، مع إبقاء سلامة النص والإحداثيات. تظل حدود الكشف الداخلية الخاصة بكل محرك فعّالة."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
                val backgroundLabel = when {
                    backgroundSensitivity <= 0 -> "متوقف"
                    backgroundSensitivity < 25 -> "خفيف"
                    backgroundSensitivity < 50 -> "متوسط"
                    backgroundSensitivity < 75 -> "قوي"
                    else -> "استبعاد قوي جداً"
                }
                Text(
                    "${stringResource(KMR.strings.translate_ocr_background_sensitivity)}: $backgroundLabel · $backgroundSensitivity%",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                )
                PlanetSlider(
                    backgroundSensitivity.coerceIn(0, 100).toFloat(),
                    { prefs.ocrBackgroundSensitivity().set(it.roundToInt().coerceIn(0, 100)) },
                    enabled = filtersEnabled,
                    valueRange = 0f..100f,
                    steps = 99,
                )
                Text(
                    "0% يعطّل فلتر الخلفية؛ 100% هو أقوى استبعاد ممكن. كل درجة صحيحة من 0 إلى 100 فعّالة.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
                Text(
                    "أقل ثقة OCR مقبولة: $confidenceThreshold%" + if (confidenceThreshold == 0) " · قبول كل النتائج النصية الصالحة" else "",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                )
                PlanetSlider(
                    confidenceThreshold.coerceIn(0, 100).toFloat(),
                    { prefs.ocrConfidenceThreshold().set(it.roundToInt().coerceIn(0, 100)) },
                    enabled = filtersEnabled,
                    valueRange = 0f..100f,
                    steps = 99,
                )
                Text(
                    "0% يقبل كل النتائج ذات النص والهندسة الصالحين؛ 100% يشترط ثقة كاملة. المحركات التي لا تعطي درجة ثقة لا تُرفض بسببها.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                )
            }
        }
        // KMK: seven quick taps on this title show or hide the advanced OCR controls.
        PopupSection("ذاكرة التخزين المؤقت", onSecretTaps = { prefs.ocrAdvancedUnlocked().set(!prefs.ocrAdvancedUnlocked().get()) }) {
            Text("الحجم الأقصى: " + cacheMb.toString() + " MB", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
            PlanetSlider(cacheMb.coerceIn(64, 1024).toFloat(), { prefs.cacheMaxMb().set(it.roundToInt().coerceIn(64, 1024)) }, valueRange = 64f..1024f, steps = 14)
        }
    }
}

@Composable
private fun PopupSection(title: String, onSecretTaps: (() -> Unit)? = null, content: @Composable () -> Unit) {
    var expanded by remember(title) { mutableStateOf(true) }
    var taps by remember(title) { mutableStateOf(0) } // KMK
    var lastTap by remember(title) { mutableStateOf(0L) } // KMK
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.055f))
            .border(1.dp, PopupAccent.copy(alpha = 0.25f), RoundedCornerShape(13.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                // KMK -->
                val now = System.currentTimeMillis()
                taps = if (now - lastTap < 700) taps + 1 else 1
                lastTap = now
                if (onSecretTaps != null && taps >= 7) {
                    taps = 0
                    onSecretTaps()
                } else {
                    // KMK <--
                    expanded = !expanded
                }
            }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, color = PopupAccent, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(if (expanded) "−" else "+", color = PopupAccent, fontSize = 18.sp)
        }
        if (expanded) content()
    }
}

// KMK -->
private class TileSpec(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val title: String,
    val detail: String,
    val onClick: () -> Unit,
)

/** The same tile as [PopupTile], shrunk to a circle with its name under it. */
@Composable
private fun PopupCircleTile(tile: TileSpec, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.size(58.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.065f))
                .border(1.dp, PopupAccent.copy(alpha = 0.38f), CircleShape)
                .clickable(onClick = tile.onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(tile.icon, tile.title, tint = PopupAccent, modifier = Modifier.size(26.dp))
        }
        Text(
            tile.title,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 10.sp,
            maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}
// KMK <--

@Composable
private fun PopupTile(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, detail: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.065f))
            .border(1.dp, PopupAccent.copy(alpha = 0.38f), RoundedCornerShape(15.dp)).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = PopupAccent, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
        }
        Text("‹", color = PopupAccent, fontSize = 22.sp)
    }
}

@Composable
private fun PopupControl(title: String, value: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth(0.49f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 10.sp)
        Text(value, color = PopupAccent, fontSize = 10.sp)
        content()
    }
}

@Composable
private fun PopupColorChannels(value: Int, onChange: (Int) -> Unit) {
    val color = Color(value)
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        listOf(color.red, color.green, color.blue).forEachIndexed { index, component ->
            PlanetSlider(component, { next ->
                val updated = when (index) {
                    0 -> Color(next, color.green, color.blue, color.alpha)
                    1 -> Color(color.red, next, color.blue, color.alpha)
                    else -> Color(color.red, color.green, next, color.alpha)
                }
                onChange(updated.toArgb())
            }, modifier = Modifier.height(44.dp))
        }
    }
}

@Composable
private fun PlanetSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier.height(44.dp),
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
) {
    val density = LocalDensity.current
    val inset = with(density) { 14.dp.toPx() }
    val isDark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme

    fun valueAt(x: Float, width: Float): Float {
        val usableWidth = (width - inset * 2f).coerceAtLeast(1f)
        val fraction = ((x - inset) / usableWidth).coerceIn(0f, 1f)
        val span = valueRange.endInclusive - valueRange.start
        val snapped = if (steps > 0) {
            val intervals = steps + 1
            (fraction * intervals).roundToInt().coerceIn(0, intervals) / intervals.toFloat()
        } else {
            fraction
        }
        return (valueRange.start + snapped * span).coerceIn(valueRange.start, valueRange.endInclusive)
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps)
                setProgress { requested ->
                    if (!enabled) {
                        false
                    } else {
                        onValueChange(requested.coerceIn(valueRange.start, valueRange.endInclusive))
                        true
                    }
                }
            }
            .pointerInput(enabled, valueRange, steps, inset) {
                detectTapGestures { offset ->
                    if (enabled) onValueChange(valueAt(offset.x, size.width.toFloat()))
                }
            }
            .pointerInput(enabled, valueRange, steps, inset) {
                detectDragGestures(
                    onDragStart = { offset ->
                        if (enabled) onValueChange(valueAt(offset.x, size.width.toFloat()))
                    },
                    onDrag = { change, _ ->
                        if (enabled) onValueChange(valueAt(change.position.x, size.width.toFloat()))
                        change.consume()
                    },
                )
            },
    ) {
        val start = inset
        val end = (size.width - inset).coerceAtLeast(start)
        val y = size.height / 2f
        val fraction = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)).coerceIn(0f, 1f)
        val thumbX = start + (end - start) * fraction
        val activeTrack = if (isDark) Color(0xFF48E8E8) else Color(0xFF0099A5)
        val inactiveTrack = if (isDark) Color(0xFF24535B) else Color(0xFFB7DCDD)
        val thumbFill = if (isDark) Color(0xFF02090D) else Color.White
        val thumbRim = if (isDark) Color(0xFFF5FFFF) else Color(0xFF006D76)
        val glow = if (isDark) Color.White.copy(alpha = 0.34f) else activeTrack.copy(alpha = 0.24f)
        val alpha = if (enabled) 1f else 0.42f

        drawLine(
            color = inactiveTrack.copy(alpha = alpha),
            start = Offset(start, y),
            end = Offset(end, y),
            strokeWidth = 4.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawLine(
            color = activeTrack.copy(alpha = alpha),
            start = Offset(start, y),
            end = Offset(thumbX, y),
            strokeWidth = 4.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawCircle(glow.copy(alpha = glow.alpha * alpha), radius = 19.dp.toPx(), center = Offset(thumbX, y))
        drawCircle(glow.copy(alpha = glow.alpha * 0.65f * alpha), radius = 13.dp.toPx(), center = Offset(thumbX, y))
        drawCircle(thumbFill.copy(alpha = alpha), radius = 9.dp.toPx(), center = Offset(thumbX, y))
        drawCircle(
            thumbRim.copy(alpha = alpha),
            radius = 9.dp.toPx(),
            center = Offset(thumbX, y),
            style = Stroke(width = 1.5.dp.toPx()),
        )
        drawCircle(
            color = (if (isDark) Color.White else scheme.primaryContainer).copy(alpha = alpha),
            radius = 2.2.dp.toPx(),
            center = Offset(thumbX - 3.dp.toPx(), y - 3.dp.toPx()),
        )
    }
}

@Composable
private fun PopupSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

@Composable
private fun PopupButton(text: String, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(11.dp)).background(PopupAction).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(text, color = MaterialTheme.colorScheme.onPrimary, fontSize = 14.sp)
    }
}

@Composable
private fun PopupChooser(label: String, current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                .border(1.dp, PopupAccent.copy(alpha = 0.5f), RoundedCornerShape(11.dp))
                .clickable { open = true }.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label + ": " + current, color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text("⌄", color = PopupAccent, fontSize = 15.sp)
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    open = false
                    onPick(id)
                })
            }
        }
    }
}
