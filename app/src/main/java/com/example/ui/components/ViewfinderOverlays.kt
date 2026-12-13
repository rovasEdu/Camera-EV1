package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.hardware.DcgHardwareMode
import com.example.hardware.LoficHardwareStatus
import com.example.model.CameraUiState
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.HudPillBackground
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.abs

@Composable
fun RuleOfThirdsGridOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val color = Color.White.copy(alpha = 0.22f)
        val stroke = 1.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(color, Offset(w / 3f, 0f), Offset(w / 3f, h), stroke)
        drawLine(color, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), stroke)
        drawLine(color, Offset(0f, h / 3f), Offset(w, h / 3f), stroke)
        drawLine(color, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), stroke)
    }
}

@Composable
fun ElectronicLevelMeterOverlay(
    rollDeg: Float,
    modifier: Modifier = Modifier
) {
    val normalizedRoll = ((rollDeg + 180f) % 180f) - 90f
    val isLevel = abs(normalizedRoll) < 1.8f
    val accent = if (isLevel) RootEmerald else Color.White.copy(alpha = 0.7f)

    Canvas(modifier = modifier.size(160.dp, 36.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        // Fixed reference ticks
        drawLine(
            color = Color.White.copy(alpha = 0.35f),
            start = Offset(cx - 58.dp.toPx(), cy),
            end = Offset(cx - 42.dp.toPx(), cy),
            strokeWidth = 1.5.dp.toPx()
        )
        drawLine(
            color = Color.White.copy(alpha = 0.35f),
            start = Offset(cx + 42.dp.toPx(), cy),
            end = Offset(cx + 58.dp.toPx(), cy),
            strokeWidth = 1.5.dp.toPx()
        )
        // Rotating horizon line
        rotate(degrees = (-normalizedRoll).coerceIn(-45f, 45f), pivot = Offset(cx, cy)) {
            drawLine(
                color = accent,
                start = Offset(cx - 34.dp.toPx(), cy),
                end = Offset(cx + 34.dp.toPx(), cy),
                strokeWidth = 2.dp.toPx()
            )
            drawCircle(color = accent, radius = 2.5.dp.toPx(), center = Offset(cx, cy))
        }
    }
}

@Composable
fun LiveRgbHistogramCard(
    red: FloatArray,
    green: FloatArray,
    blue: FloatArray,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .width(124.dp)
            .height(54.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(HudPillBackground)
            .border(1.dp, BorderHairline, RoundedCornerShape(8.dp))
            .padding(4.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            fun drawChannel(bins: FloatArray, strokeColor: Color, fillColor: Color) {
                if (bins.isEmpty()) return
                val stepX = w / (bins.size - 1).coerceAtLeast(1)
                val path = Path().apply {
                    moveTo(0f, h)
                    bins.forEachIndexed { i, v ->
                        lineTo(i * stepX, h - (v.coerceIn(0f, 1f) * h * 0.92f))
                    }
                    lineTo(w, h)
                    close()
                }
                drawPath(path, color = fillColor)
                drawPath(path, color = strokeColor, style = Stroke(width = 1.2.dp.toPx()))
            }
            drawChannel(red, Color(0xFFFF4D5A), Color(0x30FF4D5A))
            drawChannel(green, Color(0xFF42E67C), Color(0x3042E67C))
            drawChannel(blue, Color(0xFF4BA3FF), Color(0x304BA3FF))
        }
        Text(
            text = "RGB",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary.copy(alpha = 0.75f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 2.dp)
        )
    }
}

@Composable
fun StereoAudioVuMeter(
    leftDb: Float,
    rightDb: Float,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(104.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(HudPillBackground)
            .border(1.dp, BorderHairline, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        AudioMeterBar("L", leftDb)
        AudioMeterBar("R", rightDb)
    }
}

@Composable
private fun AudioMeterBar(channel: String, db: Float) {
    val fraction = ((db + 60f) / 60f).coerceIn(0f, 1f)
    val barColor = when {
        db > -3f -> LeicaRed
        db > -12f -> AmberGold
        else -> RootEmerald
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(text = channel, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White.copy(alpha = 0.14f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .background(barColor)
            )
        }
    }
}

@Composable
fun DebugTelemetryStrip(
    state: CameraUiState,
    modifier: Modifier = Modifier
) {
    val profile = state.activeProfile
    val tel = state.telemetry
    val rec = state.recording
    val shutterText = formatShutterSpeed(tel.currentExposureNs)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(HudPillBackground)
            .border(1.dp, BorderHairline, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "ISO ${tel.currentIso}",
                style = MaterialTheme.typography.labelMedium,
                color = TextPrimary
            )
            Text(
                text = shutterText,
                style = MaterialTheme.typography.labelMedium,
                color = TextPrimary
            )
            Text(
                text = "${state.manualWbKelvin}K",
                style = MaterialTheme.typography.labelMedium,
                color = TelemetryCyan
            )
            Text(
                text = "${tel.previewFps.toInt()}fps",
                style = MaterialTheme.typography.labelMedium,
                color = AmberGold
            )
        }

        if (profile != null) {
            val bw = profile.blackWhiteLevels
            val photoBadge = state.selectedPhotoResolution?.let {
                "${it.shortBadge} (${it.binningStrategyBadge})"
            } ?: "${profile.nativeSensorMp}MP"
            val macroTag = if (state.isMacroEnabled) {
                val cm = if (tel.currentFocusDistance > 0.2f) "${(100f / tel.currentFocusDistance).toInt()}cm" else "ON"
                " • MACRO $cm"
            } else ""
            Text(
                text = "ID ${tel.activeCameraHardwareId} • ${profile.sensorModeBadge} • ${state.selectedVideoPreset.shortBadge} • $photoBadge • B:${bw.customBlackLevel.firstOrNull()?.toInt() ?: 0}/W:${bw.customWhiteLevel.toInt()}$macroTag",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }

        val hw = state.sensorHardwareState
        if (hw.hasLiveHardwareMetrics) {
            Row(
                modifier = Modifier.testTag("hud_sensor_hw_state"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = hw.dcgMode.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (hw.dcgMode) {
                        DcgHardwareMode.DUAL_CONVERSION_LOFIC,
                        DcgHardwareMode.DUAL_CONVERSION_HIGH_LOW -> RootEmerald
                        DcgHardwareMode.HIGH_CONVERSION_GAIN,
                        DcgHardwareMode.LOW_CONVERSION_GAIN -> AmberGold
                        else -> TextSecondary
                    },
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = hw.loficStatus.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (hw.loficStatus) {
                        LoficHardwareStatus.ACTIVE -> AmberGold
                        LoficHardwareStatus.STANDBY -> TelemetryCyan
                        else -> TextSecondary
                    },
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "GAIN ${hw.formattedGain}" + (hw.dcgGainRatio?.let { " (R ${"%.1f".format(it)}x)" } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = TelemetryCyan
                )
            }
        }

        if (rec.isRecording) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(LeicaRed)
                )
                Text(
                    text = "REC ${formatElapsedMs(rec.elapsedMs)} • ${rec.activeResolutionLabel} • ${rec.framesCaptured}q (${rec.framesDropped} drop) • ${"%.1f".format(rec.writeSpeedMBps)} MB/s",
                    style = MaterialTheme.typography.labelSmall,
                    color = LeicaRed,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

fun formatShutterSpeed(exposureNs: Long): String {
    if (exposureNs <= 0L) return "AUTO"
    val sec = exposureNs / 1_000_000_000.0
    return if (sec >= 0.5) {
        "${"%.1f".format(sec)}s"
    } else {
        val denom = (1.0 / sec).toInt().coerceAtLeast(1)
        "1/${denom}s"
    }
}

fun formatElapsedMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hrs = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return "%02d:%02d:%02d".format(hrs, mins, secs)
}
