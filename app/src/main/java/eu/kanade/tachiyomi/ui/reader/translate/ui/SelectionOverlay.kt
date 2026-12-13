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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A pulsing glow over each circled area while it is read and translated (red and silent if it fails). */
@Composable
private fun SelectionGlow() {
    val marks by TranslationWindowState.pending.collectAsState()
    if (marks.isEmpty()) return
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
            val (first, second) = when {
                mark.failed -> Color(0xFFFF3D4F) to Color(0xFFFF8A80)
                mark.succeeded -> Color(0xFFFFC533) to Color(0xFFFFF1A8)
                else -> Color(0xFF8B4DFF) to Color(0xFFD39BFF)
            }
            val topLeft = Offset(mark.bounds.left - origin[0], mark.bounds.top - origin[1])
            val area = Size(mark.bounds.width(), mark.bounds.height())
            val markCorner = CornerRadius(minOf(area.width, area.height).coerceAtLeast(0f) * 0.10f)
            for (ring in 3 downTo 1) {
                val grow = ring * 5.dp.toPx()
                drawRoundRect(
                    color = first.copy(alpha = 0.12f * pulse),
                    topLeft = topLeft - Offset(grow, grow),
                    size = Size(area.width + 2 * grow, area.height + 2 * grow),
                    cornerRadius = markCorner,
                )
            }
            drawRoundRect(
                color = first.copy(alpha = 0.30f * pulse),
                topLeft = topLeft,
                size = area,
                cornerRadius = markCorner,
                style = Stroke(width = 8.dp.toPx()),
            )
            drawRoundRect(
                brush = Brush.linearGradient(listOf(first, second)),
                topLeft = topLeft,
                size = area,
                cornerRadius = markCorner,
                alpha = pulse,
                style = Stroke(width = 3.dp.toPx()),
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
        Canvas(Modifier.fillMaxSize()) {
            if (points.size > 1) {
                // Quadratic mid-point smoothing removes sharp corners from raw finger samples.
                val path = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    if (points.size == 2) {
                        lineTo(points.last().x, points.last().y)
                    } else {
                        for (index in 1 until points.lastIndex) {
                            val current = points[index]
                            val next = points[index + 1]
                            val midpoint = Offset(
                                (current.x + next.x) * 0.5f,
                                (current.y + next.y) * 0.5f,
                            )
                            quadraticTo(current.x, current.y, midpoint.x, midpoint.y)
                        }
                        lineTo(points.last().x, points.last().y)
                    }
                }
                val gold = Brush.linearGradient(
                    colors = listOf(Color(0xFFFFE69A), Color(0xFFFFB800), Color(0xFFFFF4C2)),
                    start = points.first(),
                    end = points.last(),
                )
                drawPath(
                    path,
                    color = Color(0xFFFFC43D).copy(alpha = 0.27f * drawPulse),
                    style = Stroke(
                        width = 14.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        join = androidx.compose.ui.graphics.StrokeJoin.Round,
                    ),
                )
                drawPath(
                    path,
                    brush = gold,
                    alpha = drawPulse,
                    style = Stroke(
                        width = 4.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        join = androidx.compose.ui.graphics.StrokeJoin.Round,
                    ),
                )
                drawPath(
                    path,
                    color = Color.White.copy(alpha = 0.68f * drawPulse),
                    style = Stroke(
                        width = 1.1.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        join = androidx.compose.ui.graphics.StrokeJoin.Round,
                    ),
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
