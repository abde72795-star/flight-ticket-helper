package eu.kanade.presentation.components

// KMK -->
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Slim pill laid over the bottom of a library cover: a dark track with a white fill for what has been read. */
@Composable
fun ReadProgressPill(progress: Float, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(7.dp)
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.50f)),
    ) {
        if (progress > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(progress.coerceIn(0.06f, 1f))
                    .clip(shape)
                    .background(Color.White),
            )
        }
    }
}

/** Progress line whose finished part is a gently moving wave and whose remainder is a straight, faint track. */
@Composable
fun WavyProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
    height: Dp = 22.dp,
) {
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    val transition = rememberInfiniteTransition(label = "wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(durationMillis = 3200, easing = LinearEasing), RepeatMode.Restart),
        label = "wavePhase",
    )
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val stroke = 7.dp.toPx()
        val amplitude = 4.5.dp.toPx()
        val wavelength = 32.dp.toPx()
        val gap = 8.dp.toPx()
        val mid = size.height / 2f
        val edge = stroke / 2f
        val width = size.width
        val end = edge + (width - 2 * edge) * progress.coerceIn(0f, 1f)
        fun x(value: Float) = if (mirrored) width - value else value

        if (end + gap < width - edge) {
            drawLine(
                color = trackColor,
                start = Offset(x(end + gap), mid),
                end = Offset(x(width - edge), mid),
                strokeWidth = 5.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        if (end > edge) {
            val path = Path()
            var px = edge
            path.moveTo(x(px), mid + amplitude * sin(-phase))
            while (px < end) {
                px = (px + 2f).coerceAtMost(end)
                // The wave grows in over the first stretch so the rounded start stays tidy.
                val grow = ((px - edge) / wavelength).coerceIn(0f, 1f)
                path.lineTo(x(px), mid + amplitude * grow * sin((2 * PI * (px - edge) / wavelength).toFloat() - phase))
            }
            drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Card on the manga page: chapters read out of the total with the wavy bar. */
@Composable
fun MangaReadProgressCard(read: Int, total: Int, modifier: Modifier = Modifier) {
    if (total <= 0) return
    val progress by animateFloatAsState(
        targetValue = (read.toFloat() / total).coerceIn(0f, 1f),
        animationSpec = tween(700),
        label = "manga-read-progress",
    )
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = stringResource(KMR.strings.manga_reading_progress),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "$read",
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = " / $total",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            WavyProgressBar(progress = progress)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${(progress * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
// KMK <--
