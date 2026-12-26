package com.deckchop.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deckchop.app.audio.ChopSlice
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

val CdjBg = Color(0xFF0A0B10)
val CdjPanel = Color(0xFF141722)
val CdjBorder = Color(0xFF262B3D)
val CdjCyan = Color(0xFF00E5FF)
val CdjOrange = Color(0xFFFF6D00)
val CdjGreen = Color(0xFF00E676)
val CdjPink = Color(0xFFFF2A85)

val PadColors = listOf(
    Color(0xFF00E5FF),
    Color(0xFF00E676),
    Color(0xFFFFEA00),
    Color(0xFFFF6D00),
    Color(0xFFFF2A85),
    Color(0xFFD500F9),
    Color(0xFF2979FF),
    Color(0xFF1DE9B6)
)

@Composable
fun WaveformDisplay(
    peaks: FloatArray,
    positionSamples: Int,
    totalSamples: Int,
    chops: List<ChopSlice>,
    loopEnabled: Boolean,
    loopStart: Int,
    loopEnd: Int,
    accentColor: Color = CdjCyan,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val progress = if (totalSamples > 0) positionSamples.toFloat() / totalSamples else 0f

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF07090E))
            .border(1.dp, CdjBorder, RoundedCornerShape(8.dp))
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(totalSamples) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width).coerceIn(0f, 1f)
                        onSeekFraction(frac)
                    }
                }
                .pointerInput(totalSamples) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val frac = (change.position.x / size.width).coerceIn(0f, 1f)
                        onSeekFraction(frac)
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val midY = h / 2f

            // Subtle center reference line
            drawLine(
                color = CdjBorder.copy(alpha = 0.6f),
                start = Offset(0f, midY),
                end = Offset(w, midY),
                strokeWidth = 1f
            )

            // Loop region highlight
            if (loopEnabled && totalSamples > 0 && loopEnd > loopStart) {
                val lx1 = (loopStart.toFloat() / totalSamples) * w
                val lx2 = (loopEnd.toFloat() / totalSamples) * w
                drawRect(
                    color = CdjGreen.copy(alpha = 0.16f),
                    topLeft = Offset(lx1, 0f),
                    size = Size(lx2 - lx1, h)
                )
                drawLine(color = CdjGreen, start = Offset(lx1, 0f), end = Offset(lx1, h), strokeWidth = 2f)
                drawLine(color = CdjGreen, start = Offset(lx2, 0f), end = Offset(lx2, h), strokeWidth = 2f)
            }

            // Waveform bars
            if (peaks.isNotEmpty()) {
                val barWidth = w / peaks.size
                for (i in peaks.indices) {
                    val x = i * barWidth + barWidth / 2f
                    val amp = (peaks[i] * (h * 0.44f)).coerceAtLeast(2f)
                    val barFrac = i.toFloat() / peaks.size
                    val color = if (barFrac <= progress) accentColor else Color(0xFF3A435E)
                    drawLine(
                        color = color,
                        start = Offset(x, midY - amp),
                        end = Offset(x, midY + amp),
                        strokeWidth = (barWidth * 0.75f).coerceAtLeast(1.5f),
                        cap = StrokeCap.Round
                    )
                }
            }

            // Chop markers
            if (totalSamples > 0) {
                chops.forEachIndexed { idx, chop ->
                    val cx = (chop.startSample.toFloat() / totalSamples) * w
                    val padColor = PadColors[idx % PadColors.size]
                    drawLine(
                        color = padColor.copy(alpha = 0.85f),
                        start = Offset(cx, 0f),
                        end = Offset(cx, h),
                        strokeWidth = 2f
                    )
                }
            }

            // Playhead with subtle glow
            val px = progress * w
            drawLine(
                color = accentColor.copy(alpha = 0.35f),
                start = Offset(px, 0f),
                end = Offset(px, h),
                strokeWidth = 7f
            )
            drawLine(
                color = Color.White,
                start = Offset(px, 0f),
                end = Offset(px, h),
                strokeWidth = 2.5f
            )
        }

        if (peaks.isEmpty()) {
            Text(
                text = "CARGA UN AUDIO",
                color = Color(0xFF4A5370),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
fun JogWheel(
    isPlaying: Boolean,
    positionSamples: Int,
    sampleRate: Int,
    accentColor: Color = CdjCyan,
    onJogScratch: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var lastAngle by remember { mutableFloatStateOf(0f) }
    val rotationDeg = if (sampleRate > 0) {
        ((positionSamples.toDouble() / sampleRate) * 180.0 % 360.0).toFloat()
    } else 0f

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(190.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        lastAngle = atan2(offset.y - cy, offset.x - cx)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val newAngle = atan2(change.position.y - cy, change.position.x - cx)
                        var delta = newAngle - lastAngle
                        if (delta > Math.PI) delta -= (2 * Math.PI).toFloat()
                        if (delta < -Math.PI) delta += (2 * Math.PI).toFloat()
                        lastAngle = newAngle
                        val deltaSamples = (delta * (sampleRate * 0.25f)).toInt()
                        onJogScratch(deltaSamples)
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)

            // Outer platter ring
            drawCircle(
                color = Color(0xFF161A28),
                radius = radius,
                center = center
            )

            // Subtle concentric vinyl grooves
            for (r in listOf(0.84f, 0.72f, 0.60f, 0.48f)) {
                drawCircle(
                    color = Color(0xFF23293D).copy(alpha = 0.7f),
                    radius = radius * r,
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )
            }

            // Outer LED rim ring
            drawCircle(
                color = if (isPlaying) accentColor else CdjBorder,
                radius = radius - 3.dp.toPx(),
                center = center,
                style = Stroke(width = 3.dp.toPx())
            )

            // Subtle rim tick marks
            val tickCount = 24
            for (i in 0 until tickCount) {
                val a = Math.toRadians((i * (360.0 / tickCount)))
                val r1 = radius * 0.90f
                val r2 = radius * 0.94f
                drawLine(
                    color = if (isPlaying) accentColor.copy(alpha = 0.45f) else CdjBorder,
                    start = Offset(center.x + r1 * cos(a).toFloat(), center.y + r1 * sin(a).toFloat()),
                    end = Offset(center.x + r2 * cos(a).toFloat(), center.y + r2 * sin(a).toFloat()),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Rotating vinyl marker
            val rad = Math.toRadians(rotationDeg.toDouble())
            val markerX = center.x + (radius * 0.78f) * cos(rad).toFloat()
            val markerY = center.y + (radius * 0.78f) * sin(rad).toFloat()
            drawLine(
                color = accentColor,
                start = center,
                end = Offset(markerX, markerY),
                strokeWidth = 4.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawCircle(
                color = Color.White,
                radius = 3.5.dp.toPx(),
                center = Offset(markerX, markerY)
            )

            // Inner center cap
            drawCircle(
                color = Color(0xFF0B0D14),
                radius = radius * 0.36f,
                center = center
            )
            drawCircle(
                color = if (isPlaying) accentColor.copy(alpha = 0.6f) else CdjBorder,
                radius = radius * 0.36f,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (isPlaying) "PLAY" else "CUE",
                color = if (isPlaying) accentColor else CdjOrange,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = "JOG",
                color = Color(0xFF6B7390),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
fun StemBandControl(
    label: String,
    gain: Float,
    isKilled: Boolean,
    accentColor: Color = CdjCyan,
    onGainChange: (Float) -> Unit,
    onToggleKill: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeColor = if (isKilled) CdjPink else accentColor
    val gainPct = (gain * 100f).toInt()
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .background(Color(0xFF10131D), RoundedCornerShape(8.dp))
            .border(1.dp, if (isKilled) CdjPink.copy(alpha = 0.65f) else CdjBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            color = if (isKilled) CdjPink else Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = if (isKilled) "MUTE" else "$gainPct%",
            color = activeColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace
        )
        Slider(
            value = gain,
            onValueChange = onGainChange,
            valueRange = 0f..1.5f,
            colors = SliderDefaults.colors(
                thumbColor = activeColor,
                activeTrackColor = activeColor
            ),
            modifier = Modifier.height(28.dp)
        )
        Button(
            onClick = onToggleKill,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isKilled) CdjPink else Color(0xFF23283B),
                contentColor = Color.White
            ),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
        ) {
            Text(
                text = if (isKilled) "KILLED" else "KILL",
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
