package eu.kanade.tachiyomi.ui.reader.translate.ui

// KMK -->
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import eu.kanade.tachiyomi.R
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shows the supplied marker artwork with a pulsing aura; the artwork itself stays still. */
@Composable
private fun SelectionGlow() {
    val marks by TranslationWindowState.pending.collectAsState()
    if (marks.isEmpty()) return

    val purpleMarker = ImageBitmap.imageResource(R.drawable.ocr_marker_purple)
    val redMarker = ImageBitmap.imageResource(R.drawable.ocr_marker_red)
    val goldMarker = ImageBitmap.imageResource(R.drawable.ocr_marker_gold)
    val origin = remember { floatArrayOf(0f, 0f) }
    val pulse by rememberInfiniteTransition(label = "selectionGlow").animateFloat(
        initialValue = 0.30f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "selectionAuraPulse",
    )

    Canvas(
        Modifier.fillMaxSize().onGloballyPositioned {
            val position = it.positionInWindow()
            origin[0] = position.x
            origin[1] = position.y
        },
    ) {
        marks.forEach { mark ->
            val marker = when {
                mark.failed -> redMarker
                mark.succeeded -> goldMarker
                else -> purpleMarker
            }
            val left = mark.bounds.left - origin[0]
            val top = mark.bounds.top - origin[1]
            val width = mark.bounds.width().coerceAtLeast(1f)
            val height = mark.bounds.height().coerceAtLeast(1f)

            // Keep the supplied magic circle round, sized to the larger dimension of the freehand shape.
            val diameter = max(width, height) * 1.12f
            val centerX = left + width / 2f
            val centerY = top + height / 2f
            val baseLeft = centerX - diameter / 2f
            val baseTop = centerY - diameter / 2f

            // Only the surrounding aura breathes; the original marker image stays at full opacity.
            for (ring in 3 downTo 1) {
                val grow = ring * 7.dp.toPx()
                drawImage(
                    image = marker,
                    dstOffset = IntOffset(
                        (baseLeft - grow).roundToInt(),
                        (baseTop - grow).roundToInt(),
                    ),
                    dstSize = IntSize(
                        (diameter + grow * 2).roundToInt().coerceAtLeast(1),
                        (diameter + grow * 2).roundToInt().coerceAtLeast(1),
                    ),
                    alpha = 0.045f * ring * pulse,
                )
            }
            drawImage(
                image = marker,
                dstOffset = IntOffset(baseLeft.roundToInt(), baseTop.roundToInt()),
                dstSize = IntSize(diameter.roundToInt().coerceAtLeast(1), diameter.roundToInt().coerceAtLeast(1)),
                alpha = 1f,
            )
        }
    }
}

/** Lets the user trace any shape with a golden magical stroke before the selected bubble is processed. */
@Composable
fun SelectionOverlay() {
    SelectionGlow()
    val selecting by TranslationWindowState.selecting.collectAsState()
    if (!selecting) return
    val points = remember { mutableStateListOf<Offset>() }
    val origin = remember { floatArrayOf(0f, 0f) }
    val drawPulse by rememberInfiniteTransition(label = "selectionDrawGlow").animateFloat(
        initialValue = 0.42f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(780), RepeatMode.Reverse),
        label = "selectionStrokeAura",
    )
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
                // The golden trace follows the exact freehand path, rather than filling its bounding box.
                val path = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    for (index in 1 until points.size) {
                        lineTo(points[index].x, points[index].y)
                    }
                }
                drawPath(
                    path = path,
                    color = Color(0xFFFFB52E).copy(alpha = 0.18f + 0.16f * drawPulse),
                    style = Stroke(width = 22.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawPath(
                    path = path,
                    color = Color(0xFFFFD45E).copy(alpha = 0.48f + 0.20f * drawPulse),
                    style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawPath(
                    path = path,
                    color = Color(0xFFFFF0B0),
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
        Text(
            "ارسم بالشكل الذي تريده حول الفقاعة · اضغط هنا للإلغاء",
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
