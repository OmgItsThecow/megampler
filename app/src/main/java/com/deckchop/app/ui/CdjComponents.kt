package com.deckchop.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deckchop.app.audio.ChopSlice
import com.deckchop.app.audio.WaveformData
import kotlinx.coroutines.flow.StateFlow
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

private val UnplayedWaveColor = Color(0xFF3A435E)
private val PlatterFillColor = Color(0xFF161A28)
private val GrooveColor = Color(0xFF23293D).copy(alpha = 0.7f)
private val CenterCapColor = Color(0xFF0B0D14)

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

private val GrooveRadii = floatArrayOf(0.84f, 0.72f, 0.60f, 0.48f)
private const val RIM_TICK_COUNT = 24
private val RimTickCos = FloatArray(RIM_TICK_COUNT) { i ->
    cos(Math.toRadians(i * (360.0 / RIM_TICK_COUNT))).toFloat()
}
private val RimTickSin = FloatArray(RIM_TICK_COUNT) { i ->
    sin(Math.toRadians(i * (360.0 / RIM_TICK_COUNT))).toFloat()
}

@Composable
fun WaveformDisplay(
    waveform: WaveformData,
    positionSamplesFlow: StateFlow<Int>,
    totalSamples: Int,
    chops: List<ChopSlice>,
    loopEnabled: Boolean,
    loopStart: Int,
    loopEnd: Int,
    accentColor: Color = CdjCyan,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    // Collected as State<Int> and read ONLY inside onDrawBehind -> zero recompositions during playback.
    val positionState = positionSamplesFlow.collectAsState()
    val currentOnSeek by rememberUpdatedState(onSeekFraction)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF07090E))
            .border(1.dp, CdjBorder, RoundedCornerShape(8.dp))
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width).coerceIn(0f, 1f)
                        currentOnSeek(frac)
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val frac = (change.position.x / size.width).coerceIn(0f, 1f)
                        currentOnSeek(frac)
                    }
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val midY = h * 0.5f
                    val peaks = waveform.peaks

                    // Build a single Path for all waveform bars once per track/resize
                    val wavePath = Path()
                    val barStrokeWidth = if (peaks.isNotEmpty()) {
                        ((w / peaks.size) * 0.75f).coerceAtLeast(1.5f)
                    } else {
                        2f
                    }
                    val waveStroke = Stroke(width = barStrokeWidth, cap = StrokeCap.Round)

                    if (peaks.isNotEmpty()) {
                        val barWidth = w / peaks.size
                        val halfBar = barWidth * 0.5f
                        val ampScale = h * 0.44f
                        for (i in peaks.indices) {
                            val x = i * barWidth + halfBar
                            val amp = (peaks[i] * ampScale).coerceAtLeast(2f)
                            wavePath.moveTo(x, midY - amp)
                            wavePath.lineTo(x, midY + amp)
                        }
                    }

                    val centerLineColor = CdjBorder.copy(alpha = 0.6f)
                    val loopFillColor = CdjGreen.copy(alpha = 0.16f)
                    val playheadGlowColor = accentColor.copy(alpha = 0.35f)
                    val invTotal = if (totalSamples > 0) 1f / totalSamples.toFloat() else 0f

                    onDrawBehind {
                        val pos = positionState.value
                        val progress = if (totalSamples > 0) (pos * invTotal).coerceIn(0f, 1f) else 0f
                        val px = progress * w

                        // Subtle center reference line
                        drawLine(
                            color = centerLineColor,
                            start = Offset(0f, midY),
                            end = Offset(w, midY),
                            strokeWidth = 1f
                        )

                        // Loop region highlight
                        if (loopEnabled && totalSamples > 0 && loopEnd > loopStart) {
                            val lx1 = (loopStart * invTotal) * w
                            val lx2 = (loopEnd * invTotal) * w
                            drawRect(
                                color = loopFillColor,
                                topLeft = Offset(lx1, 0f),
                                size = Size(lx2 - lx1, h)
                            )
                            drawLine(color = CdjGreen, start = Offset(lx1, 0f), end = Offset(lx1, h), strokeWidth = 2f)
                            drawLine(color = CdjGreen, start = Offset(lx2, 0f), end = Offset(lx2, h), strokeWidth = 2f)
                        }

                        // Cached waveform rendered in 2 path calls instead of 240 drawLine calls/frame
                        if (peaks.isNotEmpty()) {
                            drawPath(path = wavePath, color = UnplayedWaveColor, style = waveStroke)
                            if (px > 0f) {
                                clipRect(left = 0f, top = 0f, right = px, bottom = h) {
                                    drawPath(path = wavePath, color = accentColor, style = waveStroke)
                                }
                            }
                        }

                        // Chop markers
                        if (totalSamples > 0) {
                            for (idx in chops.indices) {
                                val cx = (chops[idx].startSample * invTotal) * w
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
                        drawLine(
                            color = playheadGlowColor,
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
                }
        )

        if (waveform.isEmpty) {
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
    positionSamplesFlow: StateFlow<Int>,
    sampleRate: Int,
    accentColor: Color = CdjCyan,
    onJogScratch: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    // Read ONLY inside onDrawBehind so spinning the platter causes zero recompositions.
    val positionState = positionSamplesFlow.collectAsState()
    val currentSampleRate by rememberUpdatedState(sampleRate)
    val currentOnJogScratch by rememberUpdatedState(onJogScratch)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(190.dp)
            .pointerInput(Unit) {
                var lastAngle = 0f
                detectDragGestures(
                    onDragStart = { offset ->
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        lastAngle = atan2(offset.y - cy, offset.x - cx)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val newAngle = atan2(change.position.y - cy, change.position.x - cx)
                        var delta = newAngle - lastAngle
                        if (delta > Math.PI) delta -= (2.0 * Math.PI).toFloat()
                        if (delta < -Math.PI) delta += (2.0 * Math.PI).toFloat()
                        lastAngle = newAngle
                        val deltaSamples = (delta * (currentSampleRate * 0.25f)).toInt()
                        currentOnJogScratch(deltaSamples)
                    }
                )
            }
            .drawWithCache {
                val radius = size.minDimension * 0.5f
                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                val grooveStroke = Stroke(width = 1.dp.toPx())
                val outerStroke = Stroke(width = 3.dp.toPx())
                val tickStroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
                val innerStroke = Stroke(width = 2.dp.toPx())
                val outerRimRadius = radius - 3.dp.toPx()
                val innerRadius = radius * 0.36f
                val markerLength = radius * 0.78f
                val markerStrokeWidth = 4.dp.toPx()
                val tipRadius = 3.5.dp.toPx()

                // Cache all 24 rim ticks into a single Path (zero trig/loop per frame)
                val ticksPath = Path()
                val r1 = radius * 0.90f
                val r2 = radius * 0.94f
                for (i in 0 until RIM_TICK_COUNT) {
                    val c = RimTickCos[i]
                    val s = RimTickSin[i]
                    ticksPath.moveTo(center.x + r1 * c, center.y + r1 * s)
                    ticksPath.lineTo(center.x + r2 * c, center.y + r2 * s)
                }

                val rimColor = if (isPlaying) accentColor else CdjBorder
                val tickColor = if (isPlaying) accentColor.copy(alpha = 0.45f) else CdjBorder
                val innerRingColor = if (isPlaying) accentColor.copy(alpha = 0.6f) else CdjBorder
                val radPerSample = if (sampleRate > 0) Math.PI / sampleRate.toDouble() else 0.0

                onDrawBehind {
                    // Outer platter base
                    drawCircle(color = PlatterFillColor, radius = radius, center = center)

                    // Subtle concentric vinyl grooves
                    for (idx in GrooveRadii.indices) {
                        drawCircle(
                            color = GrooveColor,
                            radius = radius * GrooveRadii[idx],
                            center = center,
                            style = grooveStroke
                        )
                    }

                    // Outer LED rim ring & ticks
                    drawCircle(
                        color = rimColor,
                        radius = outerRimRadius,
                        center = center,
                        style = outerStroke
                    )
                    drawPath(path = ticksPath, color = tickColor, style = tickStroke)

                    // Rotating vinyl marker (180 deg/sec = PI rad/sec)
                    val rad = positionState.value * radPerSample
                    val markerX = center.x + markerLength * cos(rad).toFloat()
                    val markerY = center.y + markerLength * sin(rad).toFloat()
                    val tip = Offset(markerX, markerY)
                    drawLine(
                        color = accentColor,
                        start = center,
                        end = tip,
                        strokeWidth = markerStrokeWidth,
                        cap = StrokeCap.Round
                    )
                    drawCircle(color = Color.White, radius = tipRadius, center = tip)

                    // Inner center cap
                    drawCircle(color = CenterCapColor, radius = innerRadius, center = center)
                    drawCircle(
                        color = innerRingColor,
                        radius = innerRadius,
                        center = center,
                        style = innerStroke
                    )
                }
            }
    ) {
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
