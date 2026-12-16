package eu.kanade.tachiyomi.ui.reader.translate.ui

// KMK -->
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Draws a living frame along every selection being processed: a vortex of mana while it is read, a gold seal once
 * it is translated and cracked embers when it failed. The frame follows whatever outline was drawn.
 */
@Composable
private fun SelectionGlow() {
    val marks by TranslationWindowState.pending.collectAsState()
    if (marks.isEmpty()) return

    val density = LocalDensity.current.density
    val shapes = remember(marks) {
        marks.associate { it.id to FrameShape.of(it.outline, it.bounds, 6f * density) }
    }
    val origin = remember { floatArrayOf(0f, 0f) }
    val loop by rememberInfiniteTransition(label = "selectionFrames").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(FRAME_LOOP_MS, easing = LinearEasing)),
        label = "selectionFrameTime",
    )

    Canvas(
        Modifier.fillMaxSize().onGloballyPositioned {
            val position = it.positionInWindow()
            origin[0] = position.x
            origin[1] = position.y
        },
    ) {
        val time = loop
        translate(left = -origin[0], top = -origin[1]) {
            marks.forEach { mark ->
                val shape = shapes[mark.id] ?: return@forEach
                val style = when {
                    mark.failed -> FrameStyle.EMBERS
                    mark.succeeded -> FrameStyle.SEAL
                    else -> FrameStyle.MANA
                }
                drawFrame(style, shape, time)
            }
        }
    }
}

/** The most points of a drawn outline that are kept; more add nothing to the shape. */
private const val MAX_OUTLINE_POINTS = 96

/** Lets the user trace a freehand region of any shape; only what lies inside it is read and translated. */
@Composable
fun SelectionOverlay() {
    SelectionGlow()
    val selecting by TranslationWindowState.selecting.collectAsState()
    if (!selecting) return
    val points = remember { mutableStateListOf<Offset>() }
    val origin = remember { floatArrayOf(0f, 0f) }
    BackHandler { TranslationWindowState.stopSelectionAndWakeOcr() }
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned {
                val position = it.positionInWindow()
                origin[0] = position.x
                origin[1] = position.y
            }
            // This layer sits above the toolbar, so a tap on the free-selection button is passed on by hand:
            // pressing the button again leaves the drawing mode even when nothing was drawn.
            .pointerInput(Unit) {
                detectTapGestures { tap ->
                    val button = TranslationWindowState.selectButtonBounds
                    if (button != null && button.contains(tap.x + origin[0], tap.y + origin[1])) {
                        TranslationWindowState.stopSelectionAndWakeOcr()
                    }
                }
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
                            TranslationWindowState.selections.tryEmit(
                                TranslationWindowState.Selection(bounds, outlineOf(points, origin)),
                            )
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
                // The trace follows the exact freehand path, rather than filling its bounding box.
                val path = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    for (index in 1 until points.size) {
                        lineTo(points[index].x, points[index].y)
                    }
                }
                drawLiveTrace(path, points.last())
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
                .clickable { TranslationWindowState.stopSelectionAndWakeOcr() }
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

/**
 * The drawn trace as x, y pairs in window pixels, thinned to a few dozen points. A trace that encloses next to
 * nothing (a stroke, a scribble) gives no outline, so the whole box around it is read instead.
 */
private fun outlineOf(points: List<Offset>, origin: FloatArray): List<Float> {
    var area = 0f
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % points.size]
        area += a.x * b.y - b.x * a.y
    }
    val width = points.maxOf { it.x } - points.minOf { it.x }
    val height = points.maxOf { it.y } - points.minOf { it.y }
    if (abs(area) / 2f < 0.08f * width * height) return emptyList()
    val step = ceil(points.size / MAX_OUTLINE_POINTS.toFloat()).toInt().coerceAtLeast(1)
    val outline = ArrayList<Float>()
    for (i in points.indices step step) {
        outline.add(points[i].x + origin[0])
        outline.add(points[i].y + origin[1])
    }
    return outline
}
// KMK <--
