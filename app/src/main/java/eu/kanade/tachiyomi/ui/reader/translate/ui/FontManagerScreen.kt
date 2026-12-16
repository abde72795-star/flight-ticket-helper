package eu.kanade.tachiyomi.ui.reader.translate.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.reader.translate.TextAlign
import eu.kanade.tachiyomi.ui.reader.translate.TextColorMode
import eu.kanade.tachiyomi.ui.reader.translate.TextStylePreferences
import eu.kanade.tachiyomi.ui.reader.translate.TranslationPreferences
import eu.kanade.tachiyomi.ui.reader.translate.font.FontCatalog
import eu.kanade.tachiyomi.ui.reader.translate.font.FontCatalogEntry
import eu.kanade.tachiyomi.ui.reader.translate.font.FontImportResult
import eu.kanade.tachiyomi.ui.reader.translate.font.FontStore
import eu.kanade.tachiyomi.ui.reader.translate.font.ImportedFont
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
private val PALETTE = listOf(
    0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFD32F2F.toInt(), 0xFFE91E63.toInt(), 0xFF9C27B0.toInt(),
    0xFF3F51B5.toInt(), 0xFF1976D2.toInt(), 0xFF00897B.toInt(), 0xFF388E3C.toInt(), 0xFFFBC02D.toInt(),
    0xFFF57C00.toInt(),
)

/** Import fonts from the phone and style the translated text, with a live preview. */
class FontManagerScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val close = LocalScreenClose.current
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val fonts = remember { Injekt.get<FontStore>() }
        val style = remember { Injekt.get<TextStylePreferences>() }
        val fontList by fonts.fontsFlow().collectAsState(fonts.fonts())
        val defaultId by style.defaultFontId().collectAsState()
        var renaming by remember { mutableStateOf<ImportedFont?>(null) }
        var catalogExpanded by remember { mutableStateOf(false) }
        var catalogQuery by remember { mutableStateOf("") }
        var styleExpanded by remember { mutableStateOf(false) }
        var downloadingFontId by remember { mutableStateOf("") }

        val msgAdded = stringResource(KMR.strings.fonts_added)
        val msgUnreadable = stringResource(KMR.strings.fonts_invalid_unreadable)
        val msgSmall = stringResource(KMR.strings.fonts_invalid_small)
        val msgLarge = stringResource(KMR.strings.fonts_invalid_large)
        val msgNotFont = stringResource(KMR.strings.fonts_invalid_not_font)
        val msgWoff2 = stringResource(KMR.strings.fonts_invalid_woff2)
        val msgCorrupt = stringResource(KMR.strings.fonts_invalid_corrupt)
        val msgDuplicate = stringResource(KMR.strings.fonts_duplicate, "{name}")

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val result = withIOContext { fonts.import(uri) }
                val message = when (result) {
                    is FontImportResult.Success -> msgAdded
                    is FontImportResult.Duplicate -> msgDuplicate.replace("{name}", result.existing.name)
                    is FontImportResult.Invalid -> when (result.reason) {
                        FontImportResult.Reason.UNREADABLE -> msgUnreadable
                        FontImportResult.Reason.TOO_SMALL -> msgSmall
                        FontImportResult.Reason.TOO_LARGE -> msgLarge
                        FontImportResult.Reason.NOT_A_FONT -> msgNotFont
                        FontImportResult.Reason.WOFF2_UNSUPPORTED -> msgWoff2
                        FontImportResult.Reason.CORRUPTED -> msgCorrupt
                    }
                }
                context.toast(message)
            }
        }

        Scaffold(
            containerColor = Color.Transparent,
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(KMR.strings.fonts_title),
                    navigateUp = { close?.invoke() ?: navigator.pop() },
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            LazyColumn(
                contentPadding = contentPadding,
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Button(
                            onClick = {
                                picker.launch(
                                    arrayOf(
                                        "font/ttf",
                                        "font/otf",
                                        "font/collection",
                                        "font/woff",
                                        "font/woff2",
                                        "application/x-font-ttf",
                                        "application/x-font-otf",
                                        "application/font-sfnt",
                                        "application/font-woff",
                                        "application/octet-stream",
                                    ),
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(KMR.strings.fonts_add)) }
                        Text(
                            stringResource(KMR.strings.fonts_supported),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("مكتبة الخطوط العربية", style = MaterialTheme.typography.titleSmall)
                                Text("خطوط جاهزة للتنزيل والاستخدام دون اتصال", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { catalogExpanded = !catalogExpanded }) {
                                Text(if (catalogExpanded) "إخفاء المكتبة" else "استعراض ${FontCatalog.entries.size} خطاً")
                            }
                        }
                        if (catalogExpanded) {
                            OutlinedTextField(
                                value = catalogQuery,
                                onValueChange = { catalogQuery = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("ابحث عن خط") },
                                placeholder = { Text("Cairo، Amiri، Tajawal...") },
                            )
                            FontCatalog.entries.filter {
                                catalogQuery.isBlank() ||
                                    it.name.contains(catalogQuery, ignoreCase = true) ||
                                    it.family.contains(catalogQuery, ignoreCase = true)
                            }.forEach { entry ->
                                val installed = fontList.firstOrNull { it.catalogId == entry.id }
                                CatalogFontRow(
                                    entry = entry,
                                    typeface = installed?.let { fonts.typeface(it.id) },
                                    installed = installed != null,
                                    downloading = downloadingFontId == entry.id,
                                    onDownload = {
                                        if (installed != null) {
                                            style.defaultFontId().set(installed.id)
                                        } else if (downloadingFontId.isBlank()) {
                                            downloadingFontId = entry.id
                                            scope.launch {
                                                val result = withIOContext { fonts.download(entry) }
                                                downloadingFontId = ""
                                                val message = when (result) {
                                                    is FontImportResult.Success -> "تم تنزيل ${entry.name} وتثبيته"
                                                    is FontImportResult.Duplicate -> "الخط مثبت مسبقاً: ${result.existing.name}"
                                                    is FontImportResult.Invalid -> when (result.reason) {
                                                        FontImportResult.Reason.UNREADABLE -> "تعذر تنزيل الخط. تحقق من الاتصال."
                                                        FontImportResult.Reason.TOO_LARGE -> "حجم الخط أكبر من الحد المسموح"
                                                        FontImportResult.Reason.TOO_SMALL,
                                                        FontImportResult.Reason.NOT_A_FONT,
                                                        FontImportResult.Reason.WOFF2_UNSUPPORTED,
                                                        FontImportResult.Reason.CORRUPTED,
                                                        -> "ملف الخط غير صالح أو غير مدعوم"
                                                    }
                                                }
                                                context.toast(message)
                                            }
                                        }
                                    },
                                )
                            }
                            Text(
                                "المكتبة من Google Fonts؛ الخطوط المفتوحة مرخصة وفق SIL Open Font License.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                // Live preview of the text style, using the font of the previewed language.
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(KMR.strings.fonts_preview_label), style = MaterialTheme.typography.titleSmall)
                        StylePreview(fonts = fonts, style = style, fontId = defaultId.takeIf { it.isNotBlank() })
                    }
                }

                item {
                    Text(stringResource(KMR.strings.fonts_default), style = MaterialTheme.typography.titleSmall)
                }
                item {
                    FontRow(
                        name = stringResource(KMR.strings.fonts_system),
                        typeface = null,
                        selected = defaultId.isBlank(),
                        onSelect = { style.defaultFontId().set("") },
                        menu = null,
                    )
                }
                if (fontList.isEmpty()) {
                    item { Text(stringResource(KMR.strings.fonts_empty), style = MaterialTheme.typography.bodySmall) }
                }
                items(fontList, key = { it.id }) { font ->
                    var menu by remember { mutableStateOf(false) }
                    FontRow(
                        name = font.name,
                        typeface = remember(font.id) { fonts.typeface(font.id) },
                        selected = defaultId == font.id,
                        onSelect = { style.defaultFontId().set(font.id) },
                        menu = {
                            TextButton(onClick = { menu = true }) { Text("⋮") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(KMR.strings.fonts_set_default)) },
                                    onClick = {
                                        menu = false
                                        style.defaultFontId().set(font.id)
                                    },
                                )
                                if (!font.builtIn) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(KMR.strings.fonts_rename)) },
                                        onClick = {
                                            menu = false
                                            renaming = font
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(KMR.strings.fonts_delete)) },
                                        onClick = {
                                            menu = false
                                            style.forgetFont(font.id)
                                            fonts.delete(font.id)
                                        },
                                    )
                                }
                            }
                        },
                    )
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("تخصيص مظهر النص", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Button(onClick = { styleExpanded = !styleExpanded }) {
                                Icon(
                                    imageVector = Icons.Outlined.FormatSize,
                                    contentDescription = null,
                                    modifier = Modifier.size(26.dp),
                                )
                                Text(if (styleExpanded) "طي إعدادات المظهر" else "إعدادات حجم وارتفاع الخط")
                            }
                        }
                        if (styleExpanded) StyleControls(style)
                    }
                }

                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                        OutlinedButton(onClick = {
                            style.defaultFontId().set("")
                        }) { Text(stringResource(KMR.strings.fonts_restore_default)) }
                        OutlinedButton(onClick = { style.resetToDefaults() }) {
                            Text(stringResource(KMR.strings.fonts_reset_style))
                        }
                    }
                }
            }
        }

        renaming?.let { font ->
            var value by remember(font.id) { mutableStateOf(font.name) }
            AlertDialog(
                onDismissRequest = { renaming = null },
                title = { Text(stringResource(KMR.strings.fonts_rename)) },
                text = {
                    OutlinedTextField(value = value, onValueChange = { value = it }, singleLine = true)
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (value.isNotBlank()) fonts.rename(font.id, value.trim())
                            renaming = null
                        },
                    ) { Text(stringResource(KMR.strings.ai_model_save)) }
                },
                dismissButton = {
                    TextButton(onClick = { renaming = null }) { Text(stringResource(KMR.strings.ai_model_cancel)) }
                },
            )
        }
    }

    @Composable
    private fun CatalogFontRow(
        entry: FontCatalogEntry,
        typeface: android.graphics.Typeface?,
        installed: Boolean,
        downloading: Boolean,
        onDownload: () -> Unit,
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(entry.name, style = MaterialTheme.typography.bodyMedium)
                    Text("${entry.family} · ${entry.style} · SIL OFL", style = MaterialTheme.typography.bodySmall)
                    Text(
                        if (installed) "مرحباً بالعالم — كيف حالك؟" else "نزّل الخط لمعاينة شكله",
                        style = TextStyle(
                            fontFamily = typeface?.let { FontFamily(it) } ?: FontFamily.Default,
                            fontSize = 16.sp,
                        ),
                    )
                }
                TextButton(onClick = onDownload, enabled = !downloading) {
                    Text(
                        when {
                            downloading -> "جارٍ..."
                            installed -> "اختيار"
                            else -> "تنزيل"
                        },
                    )
                }
            }
        }
    }

    @Composable
    private fun FontRow(
        name: String,
        typeface: android.graphics.Typeface?,
        selected: Boolean,
        onSelect: () -> Unit,
        menu: (@Composable () -> Unit)?,
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect),
            border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = stringResource(KMR.strings.fonts_preview_text),
                        style = TextStyle(
                            fontFamily = typeface?.let { FontFamily(it) } ?: FontFamily.Default,
                            fontSize = 18.sp,
                        ),
                    )
                }
                menu?.invoke()
            }
        }
    }

    @Composable
    private fun StylePreview(fonts: FontStore, style: TextStylePreferences, fontId: String?) {
        val scale by style.fontScale().collectAsState()
        val weight by style.weight().collectAsState()
        val colorMode by style.textColorMode().collectAsState()
        val customColor by style.customColor().collectAsState()
        val strokeOn by style.strokeEnabled().collectAsState()
        val strokeCustom by style.strokeCustomColor().collectAsState()
        val strokeColor by style.strokeColor().collectAsState()
        val shadowOn by style.shadowEnabled().collectAsState()
        val lineSpacing by style.lineSpacing().collectAsState()
        val lineExtra by style.lineHeightExtra().collectAsState()
        val align by style.alignment().collectAsState()
        val opacity by style.opacity().collectAsState()

        val typeface = remember(fontId) { fonts.typeface(fontId) }
        val mode = TextColorMode.fromId(colorMode)
        val fill = when (mode) {
            TextColorMode.WHITE -> Color.White
            TextColorMode.CUSTOM -> Color(customColor)
            else -> Color.Black
        }
        val outline = when {
            strokeCustom -> Color(strokeColor)
            fill == Color.White -> Color.Black
            else -> Color.White
        }
        val textAlign = when (TextAlign.fromId(align)) {
            TextAlign.START -> androidx.compose.ui.text.style.TextAlign.Start
            TextAlign.END -> androidx.compose.ui.text.style.TextAlign.End
            else -> androidx.compose.ui.text.style.TextAlign.Center
        }
        val size = 22.sp * scale
        val base = TextStyle(
            fontFamily = typeface?.let { FontFamily(it) } ?: FontFamily.Default,
            fontSize = size,
            fontWeight = FontWeight(weight.coerceIn(1, 1000)),
            lineHeight = size * (lineSpacing + lineExtra + 0.25f),
            textAlign = textAlign,
        )
        val text = stringResource(KMR.strings.fonts_preview_text)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFFEDEDED))
                .padding(16.dp)
                .alpha(opacity),
            contentAlignment = Alignment.Center,
        ) {
            if (strokeOn) {
                Text(
                    text = text,
                    style = base.copy(
                        color = outline,
                        drawStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = 6f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = text,
                style = base.copy(
                    color = fill,
                    shadow = if (shadowOn) {
                        androidx.compose.ui.graphics.Shadow(Color(0xA0000000), blurRadius = 6f)
                    } else {
                        null
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    @Composable
    private fun StyleControls(style: TextStylePreferences) {
        val scale by style.fontScale().collectAsState()
        val weight by style.weight().collectAsState()
        val colorMode by style.textColorMode().collectAsState()
        val customColor by style.customColor().collectAsState()
        val strokeOn by style.strokeEnabled().collectAsState()
        val strokeCustom by style.strokeCustomColor().collectAsState()
        val strokeColor by style.strokeColor().collectAsState()
        val shadowOn by style.shadowEnabled().collectAsState()
        val lineSpacing by style.lineSpacing().collectAsState()
        val lineExtra by style.lineHeightExtra().collectAsState()
        val align by style.alignment().collectAsState()
        val opacity by style.opacity().collectAsState()
        val constrainText by style.constrainTextToBubble().collectAsState()

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(KMR.strings.fonts_style), style = MaterialTheme.typography.titleSmall)
            LabeledSlider(KMR.strings.fonts_size, scale, 0.6f..3f) { style.fontScale().set(it) }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("تقييد النص داخل الفقاعة")
                Switch(checked = constrainText, onCheckedChange = { style.constrainTextToBubble().set(it) })
            }
            Text(if (constrainText) "مفعّل: النص يلتزم بمحيط الفقاعة المكتشف." else "متوقف: تبقى حرية حجم النص كما في الوضع الحالي.", style = MaterialTheme.typography.bodySmall)
            LabeledSlider(KMR.strings.fonts_weight, weight / 100f, 1f..9f, steps = 7) {
                style.weight().set((it.toInt() * 100).coerceIn(100, 900))
            }
            LabeledSlider(KMR.strings.fonts_line_spacing, lineSpacing, 0.7f..1.5f) { style.lineSpacing().set(it) }
            LabeledSlider(KMR.strings.fonts_line_height, lineExtra, 0f..0.6f) { style.lineHeightExtra().set(it) }
            LabeledSlider(KMR.strings.fonts_opacity, opacity, 0.3f..1f) { style.opacity().set(it) }

            Text(stringResource(KMR.strings.fonts_color), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = colorMode == TextColorMode.AUTO.id,
                    onClick = { style.textColorMode().set(TextColorMode.AUTO.id) },
                    label = { Text(stringResource(KMR.strings.page_translation_color_auto)) },
                )
            }
            ColorRow(
                selected = customColor.takeIf { colorMode == TextColorMode.CUSTOM.id },
                onPick = {
                    style.customColor().set(it)
                    style.textColorMode().set(TextColorMode.CUSTOM.id)
                },
            )

            SwitchRow(KMR.strings.fonts_stroke, strokeOn) { style.strokeEnabled().set(it) }
            if (strokeOn) {
                Text(stringResource(KMR.strings.fonts_stroke_color), style = MaterialTheme.typography.bodyMedium)
                ColorRow(
                    selected = strokeColor.takeIf { strokeCustom },
                    onPick = {
                        style.strokeColor().set(it)
                        style.strokeCustomColor().set(true)
                    },
                )
            }
            SwitchRow(KMR.strings.fonts_shadow, shadowOn) { style.shadowEnabled().set(it) }

            Text(stringResource(KMR.strings.fonts_alignment), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    TextAlign.START to KMR.strings.fonts_align_start,
                    TextAlign.CENTER to KMR.strings.fonts_align_center,
                    TextAlign.END to KMR.strings.fonts_align_end,
                ).forEach { (option, label) ->
                    FilterChip(
                        selected = align == option.id,
                        onClick = { style.alignment().set(option.id) },
                        label = { Text(stringResource(label)) },
                    )
                }
            }
        }
    }

    @Composable
    private fun LabeledSlider(
        label: dev.icerock.moko.resources.StringResource,
        value: Float,
        range: ClosedFloatingPointRange<Float>,
        steps: Int = 0,
        onChange: (Float) -> Unit,
    ) {
        Column {
            Text(
                text = stringResource(label) + ": " + String.format("%.2f", value),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                Slider(
                    value = value.coerceIn(range.start, range.endInclusive),
                    onValueChange = onChange,
                    valueRange = range,
                    steps = steps,
                    modifier = Modifier.width((LocalConfiguration.current.screenWidthDp.dp * 0.48f).coerceAtMost(220.dp)).height(22.dp),
                )
            }
        }
    }

    @Composable
    private fun SwitchRow(label: dev.icerock.moko.resources.StringResource, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(label))
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }

    @Composable
    private fun ColorRow(selected: Int?, onPick: (Int) -> Unit) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PALETTE.forEach { argb ->
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .background(Color(argb), CircleShape)
                        .border(
                            width = if (selected == argb) 3.dp else 1.dp,
                            color = if (selected == argb) MaterialTheme.colorScheme.primary else Color.Gray,
                            shape = CircleShape,
                        )
                        .clickable { onPick(argb) },
                )
            }
        }
    }
}
// KMK <--
