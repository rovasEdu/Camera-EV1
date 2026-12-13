package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.CameraUiState
import com.example.model.RingControlMode
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HudGlassSurface
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.abs

/**
 * Hardware-only Priority Adjustment Dial for the physical Leitzphone camera ring.
 * Rendered ONLY when a real hardware ring daemon (/dev/input/event*) or hardware rotary
 * encoder is actively functioning. Prioritizes the precision adjustment dial readout and
 * hardware haptic detent feedback.
 */
@Composable
fun LeitzHardwareRingDialPanel(
    state: CameraUiState,
    onSelectRingMode: (RingControlMode) -> Unit,
    onToggleAutoForActiveMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current

    val activeValueText = when (state.ringMode) {
        RingControlMode.FOCUS -> if (state.isManualFocus) {
            if (state.manualFocusDistance <= 0.05f) {
                "∞ INF"
            } else {
                val cm = (100f / state.manualFocusDistance).toInt().coerceAtLeast(1)
                "${"%.2f".format(state.manualFocusDistance)}D (${cm}cm)"
            }
        } else if (state.isMacroEnabled) "AF-MACRO" else "AF-C"
        RingControlMode.ZOOM_ISZ -> "${"%.2f".format(state.zoomRatio)}× (${((state.activeProfile?.focalLengthMm ?: 23) * state.zoomRatio).toInt()}mm)"
        RingControlMode.ISO -> if (state.isManualExposure) "ISO ${state.manualIso}" else "AUTO (${state.telemetry.currentIso})"
        RingControlMode.SHUTTER -> if (state.isManualExposure) formatShutterSpeed(state.manualExposureNs) else "AUTO (${formatShutterSpeed(state.telemetry.currentExposureNs)})"
        RingControlMode.EV -> {
            val evFloat = state.evCompensation / 10f
            "${if (evFloat > 0f) "+" else ""}${"%.1f".format(evFloat)} EV"
        }
        RingControlMode.WB -> if (state.isManualWb) "${state.manualWbKelvin}K" else "AWB"
    }

    val isManualActive = when (state.ringMode) {
        RingControlMode.FOCUS -> state.isManualFocus
        RingControlMode.ISO, RingControlMode.SHUTTER -> state.isManualExposure
        RingControlMode.WB -> state.isManualWb
        else -> true
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HudGlassSurface)
            .border(1.dp, RootEmerald.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Hardware Ring Function Assignment + Live Readout
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RingControlMode.entries.forEach { mode ->
                    val selected = mode == state.ringMode
                    Box(
                        modifier = Modifier
                            .testTag("ring_mode_${mode.name.lowercase()}")
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (selected) LeicaRed else ElevatedSlate.copy(alpha = 0.85f))
                            .clickable {
                                if (state.overlays.hapticFeedback) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                onSelectRingMode(mode)
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when (mode) {
                                RingControlMode.ZOOM_ISZ -> "ZOOM"
                                RingControlMode.SHUTTER -> "VEL"
                                else -> mode.label
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) TextPrimary else TextSecondary,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (state.ringMode in listOf(RingControlMode.FOCUS, RingControlMode.ISO, RingControlMode.SHUTTER, RingControlMode.WB)) {
                    Box(
                        modifier = Modifier
                            .testTag("ring_auto_manual_toggle")
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isManualActive) AmberGold.copy(alpha = 0.2f) else ElevatedSlate)
                            .border(1.dp, if (isManualActive) AmberGold else BorderHairline, RoundedCornerShape(6.dp))
                            .clickable { onToggleAutoForActiveMode() }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (isManualActive) "MAN" else "AUTO",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isManualActive) AmberGold else TextSecondary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(
                    text = activeValueText,
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Priority Hardware Dial Scale Display (mirrors physical Leitz ring rotation + haptic ticks)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .testTag("leitz_hardware_ring_dial")
                .clip(RoundedCornerShape(8.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(Color(0xFF0A0B0D), Color(0xFF1A1D23), Color(0xFF0A0B0D))
                    )
                )
                .border(1.dp, BorderActive, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(30.dp)) {
                val w = size.width
                val h = size.height
                val centerX = w / 2f
                val spacing = 10.dp.toPx()
                val offsetPx = ((state.ringVisualAngleDeg % 36f) / 36f) * spacing * 4f

                val totalTicks = (w / spacing).toInt() + 6
                for (i in -3..totalTicks) {
                    val x = (i * spacing + offsetPx) % (w + spacing * 4f) - spacing * 2f
                    if (x < 0f || x > w) continue
                    val distRatio = (1f - (abs(x - centerX) / (w * 0.52f))).coerceIn(0.15f, 1f)
                    val isMajor = i % 5 == 0
                    val tickHeight = if (isMajor) h * 0.58f else h * 0.32f
                    val topY = (h - tickHeight) / 2f
                    drawLine(
                        color = if (isMajor) TextPrimary.copy(alpha = 0.85f * distRatio) else TextMuted.copy(alpha = 0.65f * distRatio),
                        start = Offset(x, topY),
                        end = Offset(x, topY + tickHeight),
                        strokeWidth = if (isMajor) 1.8.dp.toPx() else 1.dp.toPx()
                    )
                }

                // Precision Leica Red Center Index Needle
                drawLine(
                    color = LeicaRed,
                    start = Offset(centerX, 2.dp.toPx()),
                    end = Offset(centerX, h - 2.dp.toPx()),
                    strokeWidth = 2.4.dp.toPx()
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(RootEmerald)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "ANEL HW",
                    style = MaterialTheme.typography.labelSmall,
                    color = RootEmerald,
                    fontWeight = FontWeight.Bold
                )
            }

            if (state.overlays.hapticFeedback) {
                Text(
                    text = "TÁTIL ON",
                    style = MaterialTheme.typography.labelSmall,
                    color = TelemetryCyan.copy(alpha = 0.9f),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 8.dp)
                )
            }
        }
    }
}
