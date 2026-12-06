package eu.kanade.tachiyomi.ui.reader.translate.ui

// KMK -->
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Covers the reader while the user draws a circle around an untranslated bubble. */
@Composable
fun SelectionOverlay() {
    val selecting by TranslationWindowState.selecting.collectAsState()
    if (!selecting) return
    val points = remember { mutableStateListOf<Offset>() }
    val origin = remember { floatArrayOf(0f, 0f) }
    BackHandler { TranslationWindowState.selecting.value = false }
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned {
                val position = it.positionInWindow()
                origin[0] = position.x
                origin[1] = position.y
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = {
                        points.clear()
                        points.add(it)
                    },
                    onDragCancel = { points.clear() },
                    onDragEnd = {
                        if (points.size > 2) {
                            val bounds = RectF(
                                points.minOf { it.x } + origin[0],
                                points.minOf { it.y } + origin[1],
                                points.maxOf { it.x } + origin[0],
                                points.maxOf { it.y } + origin[1],
                            )
                            TranslationWindowState.selections.tryEmit(bounds)
                            TranslationWindowState.selecting.value = false
                        }
                        points.clear()
                    },
                ) { change, _ ->
                    change.consume()
                    points.add(change.position)
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (points.size > 1) {
                val path = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    points.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(path, Color(0xFF00E5FF), style = Stroke(width = 4.dp.toPx()))
            }
        }
        Text(
            "ارسم دائرة حول الفقاعة · اضغط هنا للإلغاء",
            color = Color.White,
            fontSize = 13.sp,
            modifier = Modifier.align(Alignment.TopCenter)
                .padding(top = 72.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xCC000000))
                .clickable { TranslationWindowState.selecting.value = false }
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}
// KMK <--
