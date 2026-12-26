package app.guitarlooper.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.guitarlooper.domain.LoopMath
import app.guitarlooper.session.TakeUi
import kotlin.math.abs

/**
 * Single backing waveform with the A–B selection, the playhead and the span
 * of each take. Tap to seek; drag the A or B handle (bottom) to move it. The
 * same actions are available as buttons, so no gesture is required.
 */
@Composable
fun WaveformView(
    peaks: FloatArray?,
    timeline: Long,
    sampleRate: Int,
    loopStart: Long,
    loopEnd: Long,
    playhead: Long,
    takes: List<TakeUi>,
    locked: Boolean,
    onSeek: (Long) -> Unit,
    onRangeChange: (Long, Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val handleRadiusPx = with(LocalDensity.current) { 16.dp.toPx() }
    val grabPx = with(LocalDensity.current) { 40.dp.toPx() }
    val inset = handleRadiusPx
    // Scale to the loudest peak so quiet phone recordings are still visible.
    val norm = remember(peaks) { peaks?.maxOrNull()?.takeIf { it > 1e-6f }?.let { 1f / it } ?: 1f }
    var dragA by remember { mutableStateOf<Long?>(null) }
    var dragB by remember { mutableStateOf<Long?>(null) }
    val shownA = dragA ?: loopStart
    val shownB = dragB ?: loopEnd
    val cur by rememberUpdatedState(Triple(loopStart, loopEnd, timeline))
    val lockedNow by rememberUpdatedState(locked)
    val seek by rememberUpdatedState(onSeek)
    val change by rememberUpdatedState(onRangeChange)
    val minLoop = LoopMath.minLoopFrames(sampleRate)
    val lanes = takes.size.coerceAtMost(8)
    val laneHeight = 6.dp
    val height = 140.dp + laneHeight * lanes

    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics {
                contentDescription = "Backing waveform. Loop from ${LoopMath.formatTime(loopStart, sampleRate)} " +
                    "to ${LoopMath.formatTime(loopEnd, sampleRate)}, playhead at ${LoopMath.formatTime(playhead, sampleRate)}."
            }
            .pointerInput(Unit) {
                detectTapGestures { pos ->
                    val (_, _, t) = cur
                    if (!lockedNow && t > 0) seek(((pos.x - inset) / (size.width - 2 * inset) * t).toLong())
                }
            }
            .pointerInput(Unit) {
                var which = 0
                detectHorizontalDragGestures(
                    onDragStart = { pos ->
                        val (a, b, t) = cur
                        which = 0
                        if (lockedNow || t <= 0) return@detectHorizontalDragGestures
                        val ax = inset + a.toFloat() / t * (size.width - 2 * inset)
                        val bx = inset + b.toFloat() / t * (size.width - 2 * inset)
                        val da = abs(pos.x - ax)
                        val db = abs(pos.x - bx)
                        which = when {
                            da <= grabPx && da <= db -> 1
                            db <= grabPx -> 2
                            else -> 0
                        }
                        if (which == 1) dragA = a
                        if (which == 2) dragB = b
                    },
                    onDragEnd = {
                        val (a, b, _) = cur
                        val na = dragA ?: a
                        val nb = dragB ?: b
                        dragA = null
                        dragB = null
                        if (which != 0 && (na != a || nb != b)) change(na, nb)
                        which = 0
                    },
                    onDragCancel = {
                        dragA = null
                        dragB = null
                        which = 0
                    },
                    onHorizontalDrag = { ch, _ ->
                        val (a, b, t) = cur
                        if (which == 0 || t <= 0) return@detectHorizontalDragGestures
                        ch.consume()
                        val f = ((ch.position.x - inset) / (size.width - 2 * inset) * t).toLong().coerceIn(0, t)
                        if (which == 1) dragA = f.coerceAtMost((dragB ?: b) - minLoop).coerceAtLeast(0)
                        if (which == 2) dragB = f.coerceAtLeast((dragA ?: a) + minLoop).coerceAtMost(t)
                    },
                )
            },
    ) {
        val w = size.width - 2 * inset
        val waveH = 140.dp.toPx() - handleRadiusPx * 2
        val mid = waveH / 2
        drawRoundRect(colors.surfaceVariant, size = Size(size.width, waveH), cornerRadius = CornerRadius(8f, 8f))
        if (timeline <= 0) return@Canvas
        fun x(f: Long) = inset + f.toFloat() / timeline * w
        // Selection.
        drawRect(colors.primary.copy(alpha = 0.16f), topLeft = Offset(x(shownA), 0f), size = Size(x(shownB) - x(shownA), waveH))
        // Waveform.
        peaks?.let { p ->
            val n = p.size
            val barW = w / n
            for (i in 0 until n) {
                val h = ((p[i] * norm).coerceIn(0f, 1f) * (mid - 2)).coerceAtLeast(0.5f)
                val cx = inset + i * barW
                val inside = cx >= x(shownA) && cx < x(shownB)
                drawRect(
                    if (inside) colors.primary else colors.outline,
                    topLeft = Offset(cx, mid - h),
                    size = Size(barW.coerceAtLeast(1f), h * 2),
                )
            }
        }
        // Take spans, one lane each, below the waveform.
        val laneTop = waveH + handleRadiusPx * 2
        takes.take(8).forEachIndexed { i, t ->
            val y = laneTop + i * laneHeight.toPx()
            drawRect(
                if (t.enabled) colors.tertiary else colors.outlineVariant,
                topLeft = Offset(x(t.startFrame), y + 1f),
                size = Size((x(t.startFrame + t.frameCount) - x(t.startFrame)).coerceAtLeast(2f), laneHeight.toPx() - 2f),
            )
        }
        marker(x(shownA), waveH, handleRadiusPx, "A", colors.secondary, colors.onSecondary, measurer, locked)
        marker(x(shownB), waveH, handleRadiusPx, "B", colors.secondary, colors.onSecondary, measurer, locked)
        // Playhead.
        drawLine(colors.error, Offset(x(playhead), 0f), Offset(x(playhead), waveH), strokeWidth = 3f)
    }
}

private fun DrawScope.marker(
    x: Float,
    waveH: Float,
    r: Float,
    label: String,
    color: androidx.compose.ui.graphics.Color,
    onColor: androidx.compose.ui.graphics.Color,
    measurer: TextMeasurer,
    locked: Boolean,
) {
    val c = if (locked) color.copy(alpha = 0.4f) else color
    drawLine(c, Offset(x, 0f), Offset(x, waveH), strokeWidth = 4f)
    drawCircle(c, radius = r, center = Offset(x, waveH + r))
    val text = measurer.measure(label, TextStyle(color = onColor, fontSize = 14.sp))
    drawText(text, topLeft = Offset(x - text.size.width / 2f, waveH + r - text.size.height / 2f))
}
