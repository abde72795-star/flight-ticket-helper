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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import eu.kanade.tachiyomi.R
import kotlin.math.roundToInt
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shows the original manga marker artwork in purple, red, or gold. */
@Composable
private fun SelectionGlow() {
    val marks by TranslationWindowState.pending.collectAsState()
    if (marks.isEmpty()) return

    val purpleMarker = ImageBitmap.imageResource(R.drawable.ocr_marker_purple)
    val redMarker = ImageBitmap.imageResource(R.drawable.ocr_marker_red)
    val goldMarker = ImageBitmap.imageResource(R.drawable.ocr_marker_gold)
    val origin = remember { floatArrayOf(0f, 0f) }
    val pulse by rememberInfiniteTransition(label = "selectionGlow").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "selectionPulse",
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

            // A few faint copies create a soft neon halo without replacing the supplied artwork.
            for (ring in 3 downTo 1) {
                val grow = ring * 5.dp.toPx()
                drawImage(
                    image = marker,
                    dstOffset = IntOffset(
                        (left - grow).roundToInt(),
                        (top - grow).roundToInt(),
                    ),
                    dstSize = IntSize(
                        (width + grow * 2).roundToInt().coerceAtLeast(1),
                        (height + grow * 2).roundToInt().coerceAtLeast(1),
                    ),
                    alpha = 0.10f * pulse,
                )
            }
            drawImage(
                image = marker,
                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                dstSize = IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1)),
                alpha = pulse,
            )
        }
    }
}

/** Covers the reader while the user draws a circle around an untranslated bubble. */
@Composable
fun SelectionOverlay() {
    SelectionGlow()
    val selecting by TranslationWindowState.selecting.collectAsState()
    if (!selecting) return
    val points = remember { mutableStateListOf<Offset>() }
    val origin = remember { floatArrayOf(0f, 0f) }
    val drawPulse by rememberInfiniteTransition(label = "selectionDrawGlow").animateFloat(
        initialValue = 0.62f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(780), RepeatMode.Reverse),
        label = "selectionDrawPulse",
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
        val purpleMarker = ImageBitmap.imageResource(R.drawable.ocr_marker_purple)
        Canvas(Modifier.fillMaxSize()) {
            if (points.size > 1) {
                // The same freehand selection bounds expand with the user's finger;
                // only the visual marker is replaced by the supplied purple artwork.
                val left = points.minOf { it.x }
                val top = points.minOf { it.y }
                val right = points.maxOf { it.x }
                val bottom = points.maxOf { it.y }
                val width = (right - left).coerceAtLeast(1f)
                val height = (bottom - top).coerceAtLeast(1f)

                for (ring in 2 downTo 1) {
                    val grow = ring * 5.dp.toPx()
                    drawImage(
                        image = purpleMarker,
                        dstOffset = IntOffset(
                            (left - grow).roundToInt(),
                            (top - grow).roundToInt(),
                        ),
                        dstSize = IntSize(
                            (width + grow * 2).roundToInt().coerceAtLeast(1),
                            (height + grow * 2).roundToInt().coerceAtLeast(1),
                        ),
                        alpha = 0.12f * drawPulse,
                    )
                }
                drawImage(
                    image = purpleMarker,
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1)),
                    alpha = drawPulse,
                )
            }
        }
        Text(
            "ارسم حول الفقاعة لتحديدها · اضغط هنا للإلغاء",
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
