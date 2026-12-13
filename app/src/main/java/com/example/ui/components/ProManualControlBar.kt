package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.CameraUiState
import com.example.model.ProManualParameter
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HudGlassSurface
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.MachinedSurface
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.viewmodel.CameraViewModel
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

private val TRADITIONAL_LEICA_FOCALS_MM = listOf(
    14, 16, 20, 23, 24, 28, 35, 50, 75, 85, 90, 100, 135, 200, 300, 400
)

/**
 * Complete 6-parameter Virtual Manual Control Strip (FOCO, ZOOM, ISO, VEL, EV, WB).
 * Always available in virtual mode, with a free-sliding continuous Zoom focal-length ruler
 * highlighting traditional Leica focal length targets along the track.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ProManualControlBar(
    state: CameraUiState,
    onToggleParameter: (ProManualParameter) -> Unit,
    onLongPressParameter: (ProManualParameter) -> Unit = {},
    onToggleAutoFocus: () -> Unit,
    onSetFocusDistance: (Float) -> Unit,
    onJumpClosestMacro: () -> Unit,
    onSetZoomRatio: (Float) -> Unit,
    onToggleAutoExposure: () -> Unit,
    onSetIso: (Int) -> Unit,
    onSetShutterNs: (Long) -> Unit,
    onSetEvCompensation: (Int) -> Unit,
    onToggleAutoWb: () -> Unit,
    onSetWhiteBalance: (kelvin: Int, tint: Int) -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val activeParam = state.activeProParameter
    val isRingActive = state.rootStatus.isPhysicalHardwareRingActive

    fun tick() {
        if (state.overlays.hapticFeedback) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)
    ) {
        // Expandable Precision Virtual Adjustment Tray (suppressed automatically when physical ring is active!)
        AnimatedVisibility(
            visible = activeParam != null && state.isVirtualTrayExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            if (activeParam != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HudGlassSurface)
                        .border(1.dp, BorderActive, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = if (compact) 6.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)
                ) {
                    when (activeParam) {
                        ProManualParameter.FOCUS -> FocusProTray(
                            state = state,
                            onToggleAutoFocus = { tick(); onToggleAutoFocus() },
                            onSetFocusDistance = { d -> onSetFocusDistance(d) },
                            onJumpInfinity = { tick(); onSetFocusDistance(0f) },
                            onJumpClosestMacro = { tick(); onJumpClosestMacro() }
                        )

                        ProManualParameter.ZOOM -> ZoomFocalRulerTray(
                            state = state,
                            onSetZoomRatio = onSetZoomRatio,
                            onHapticTargetCross = { tick() }
                        )

                        ProManualParameter.ISO -> IsoProTray(
                            state = state,
                            onToggleAuto = { tick(); onToggleAutoExposure() },
                            onSelectIso = { iso -> tick(); onSetIso(iso) }
                        )

                        ProManualParameter.SHUTTER -> ShutterSpeedProTray(
                            state = state,
                            onToggleAuto = { tick(); onToggleAutoExposure() },
                            onSelectShutterNs = { ns -> tick(); onSetShutterNs(ns) }
                        )

                        ProManualParameter.EV -> EvCompensationProTray(
                            state = state,
                            onSelectEv = { ev -> tick(); onSetEvCompensation(ev) }
                        )

                        ProManualParameter.WB -> WhiteBalanceProTray(
                            state = state,
                            onToggleAuto = { tick(); onToggleAutoWb() },
                            onSelectKelvin = { k -> tick(); onSetWhiteBalance(k, state.manualWbTint) },
                            onTintChange = { t -> onSetWhiteBalance(state.manualWbKelvin, t) }
                        )
                    }
                }
            }
        }

        // 6-Parameter Leica Pro Strip: FOCO | ZOOM | ISO | VEL | EV | WB
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(if (compact) 10.dp else 12.dp))
                .background(HudGlassSurface.copy(alpha = if (compact) 0.78f else 0.88f))
                .border(1.dp, BorderHairline, RoundedCornerShape(if (compact) 10.dp else 12.dp))
                .padding(horizontal = 4.dp, vertical = if (compact) 3.dp else 5.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val baseFocal = state.activeProfile?.focalLengthMm ?: 23
            val effFocalMm = (baseFocal * state.zoomRatio).roundToInt()

            val focusValue = when {
                state.isManualFocus -> {
                    if (state.manualFocusDistance <= 0.05f) "MF ∞"
                    else "${(100f / state.manualFocusDistance).toInt().coerceAtLeast(1)}cm"
                }
                state.isMacroEnabled -> "AF-M"
                else -> "AF-C"
            }
            val zoomValue = "${effFocalMm}mm"
            val isoValue = if (state.isManualExposure) "${state.manualIso}" else "A${state.telemetry.currentIso}"
            val shutterValue = formatShutterSpeed(
                if (state.isManualExposure) state.manualExposureNs else state.telemetry.currentExposureNs
            ).removeSuffix("s")
            val evFloat = state.evCompensation / 10f
            val evValue = "${if (evFloat > 0f) "+" else ""}${"%.1f".format(evFloat)}"
            val wbValue = if (state.isManualWb) "${state.manualWbKelvin}K" else "AWB"

            ProSelectorCell(
                label = "FOCO",
                value = focusValue,
                isManual = state.isManualFocus || state.isMacroEnabled,
                isSelected = activeParam == ProManualParameter.FOCUS,
                isRingArmed = isRingActive && activeParam == ProManualParameter.FOCUS,
                compact = compact,
                accentColor = if (state.isMacroEnabled && !state.isManualFocus) TelemetryCyan else AmberGold,
                testTag = "pro_selector_focus",
                modifier = Modifier.weight(1f),
                onClick = { tick(); onToggleParameter(ProManualParameter.FOCUS) },
                onLongClick = { tick(); onLongPressParameter(ProManualParameter.FOCUS) }
            )
            ProSelectorCell(
                label = "ZOOM",
                value = zoomValue,
                isManual = state.zoomRatio > 1.02f,
                isSelected = activeParam == ProManualParameter.ZOOM,
                isRingArmed = isRingActive && activeParam == ProManualParameter.ZOOM,
                compact = compact,
                accentColor = TelemetryCyan,
                testTag = "pro_selector_zoom",
                modifier = Modifier.weight(1f),
                onClick = { tick(); onToggleParameter(ProManualParameter.ZOOM) },
                onLongClick = { tick(); onLongPressParameter(ProManualParameter.ZOOM) }
            )
            ProSelectorCell(
                label = "ISO",
                value = isoValue,
                isManual = state.isManualExposure,
                isSelected = activeParam == ProManualParameter.ISO,
                isRingArmed = isRingActive && activeParam == ProManualParameter.ISO,
                compact = compact,
                testTag = "pro_selector_iso",
                modifier = Modifier.weight(1f),
                onClick = { tick(); onToggleParameter(ProManualParameter.ISO) },
                onLongClick = { tick(); onLongPressParameter(ProManualParameter.ISO) }
            )
            ProSelectorCell(
                label = "VEL",
                value = shutterValue,
                isManual = state.isManualExposure,
                isSelected = activeParam == ProManualParameter.SHUTTER,
                isRingArmed = isRingActive && activeParam == ProManualParameter.SHUTTER,
                compact = compact,
                testTag = "pro_selector_shutter",
                modifier = Modifier.weight(1f),
                onClick = { tick(); onToggleParameter(ProManualParameter.SHUTTER) },
                onLongClick = { tick(); onLongPressParameter(ProManualParameter.SHUTTER) }
            )
            ProSelectorCell(
                label = "EV",
                value = evValue,
                isManual = state.evCompensation != 0,
                isSelected = activeParam == ProManualParameter.EV,
                isRingArmed = isRingActive && activeParam == ProManualParameter.EV,
                compact = compact,
                testTag = "pro_selector_ev",
                modifier = Modifier.weight(1f),
                onClick = { tick(); onToggleParameter(ProManualParameter.EV) },
                onLongClick = { tick(); onLongPressParameter(ProManualParameter.EV) }
            )
            ProSelectorCell(
                label = "WB",
                value = wbValue,
                isManual = state.isManualWb,
                isSelected = activeParam == ProManualParameter.WB,
                isRingArmed = isRingActive && activeParam == ProManualParameter.WB,
                compact = compact,
                accentColor = TelemetryCyan,
                testTag = "pro_selector_wb",
                modifier = Modifier.weight(1f),
                onClick = { tick(); onToggleParameter(ProManualParameter.WB) },
                onLongClick = { tick(); onLongPressParameter(ProManualParameter.WB) }
            )
        }
    }
}

/**
 * Minimalist 1-line translucent focal length indicator shown briefly ONLY while turning
 * the physical Leica ring in Zoom mode, displaying traditional Leica focal targets without a bulky tray.
 */
@Composable
fun FloatingZoomTargetStrip(
    state: CameraUiState,
    modifier: Modifier = Modifier
) {
    val baseFocalMm = (state.activeProfile?.focalLengthMm ?: 23).toFloat()
    val maxZoom = state.telemetry.hardwareMaxZoomRatio.coerceIn(2f, 20f)
    val currentFocalMm = baseFocalMm * state.zoomRatio
    val targets = remember(baseFocalMm, maxZoom) {
        val list = TRADITIONAL_LEICA_FOCALS_MM.filter {
            it.toFloat() >= baseFocalMm - 0.5f && it.toFloat() <= baseFocalMm * maxZoom + 0.5f
        }.toMutableList()
        val baseInt = baseFocalMm.roundToInt()
        if (baseInt !in list) list.add(0, baseInt)
        list.distinct().sorted()
    }
    val nearest = targets.minByOrNull { abs(it - currentFocalMm) }
    val onTarget = nearest != null && abs(currentFocalMm - nearest) <= (nearest * 0.025f).coerceAtLeast(0.7f)

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(HudGlassSurface.copy(alpha = 0.85f))
            .border(1.dp, if (onTarget) AmberGold else BorderActive, RoundedCornerShape(20.dp))
            .padding(horizontal = 12.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${"%.1f".format(currentFocalMm)}mm",
            style = MaterialTheme.typography.titleSmall,
            color = if (onTarget) AmberGold else TelemetryCyan,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "${"%.2f".format(state.zoomRatio)}×",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
        if (onTarget && nearest != null) {
            Text(
                text = "★ ${nearest}mm",
                style = MaterialTheme.typography.labelSmall,
                color = LeicaRed,
                fontWeight = FontWeight.Bold
            )
        } else if (nearest != null) {
            Text(
                text = "→ ${nearest}mm",
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted
            )
        }
    }
}

/**
 * Free-sliding continuous logarithmic Zoom Ruler with traditional Leica focal length targets
 * (14, 16, 20, 23, 24, 28, 35, 50, 75, 85, 90, 100, 135, 200, 300, 400mm) indicated directly
 * along the travel path. Fires a crisp haptic tick when gliding across a traditional target
 * without forcing snap-locking, so the photographer can stop at any arbitrary focal length.
 */
@Composable
private fun ZoomFocalRulerTray(
    state: CameraUiState,
    onSetZoomRatio: (Float) -> Unit,
    onHapticTargetCross: () -> Unit
) {
    val baseFocalMm = (state.activeProfile?.focalLengthMm ?: 23).toFloat()
    val maxZoom = state.telemetry.hardwareMaxZoomRatio.coerceIn(2f, 20f)
    val minFocalMm = baseFocalMm
    val maxFocalMm = baseFocalMm * maxZoom
    val currentFocalMm = baseFocalMm * state.zoomRatio

    val targetsInRange = remember(baseFocalMm, maxZoom) {
        val list = TRADITIONAL_LEICA_FOCALS_MM.filter {
            it.toFloat() >= minFocalMm - 0.5f && it.toFloat() <= maxFocalMm + 0.5f
        }.toMutableList()
        val baseInt = baseFocalMm.roundToInt()
        if (baseInt !in list) list.add(0, baseInt)
        list.distinct().sorted()
    }

    val nearestTargetMm = targetsInRange.minByOrNull { abs(it - currentFocalMm) }
    val isOnTraditionalTarget = nearestTargetMm != null && abs(currentFocalMm - nearestTargetMm) <= (nearestTargetMm * 0.025f).coerceAtLeast(0.7f)
    var lastHapticTarget by remember { mutableIntStateOf(-1) }

    fun fractionForZoom(z: Float): Float {
        val lnMax = ln(maxZoom.toDouble()).coerceAtLeast(0.01)
        return (ln(z.coerceIn(1f, maxZoom).toDouble()) / lnMax).toFloat().coerceIn(0f, 1f)
    }

    fun zoomForFraction(frac: Float): Float {
        val lnMax = ln(maxZoom.toDouble()).coerceAtLeast(0.01)
        return exp(frac.coerceIn(0f, 1f).toDouble() * lnMax).toFloat().coerceIn(1f, maxZoom)
    }

    fun applyZoomFromFraction(frac: Float) {
        val newZoom = zoomForFraction(frac)
        val effMm = baseFocalMm * newZoom
        val hit = targetsInRange.firstOrNull { abs(effMm - it) <= (it * 0.022f).coerceAtLeast(0.6f) }
        if (hit != null && hit != lastHapticTarget) {
            lastHapticTarget = hit
            onHapticTargetCross()
        } else if (hit == null) {
            lastHapticTarget = -1
        }
        onSetZoomRatio(newZoom)
    }

    // Header Row: Reset 1.0x | Live Focal mm & Zoom Ratio | Traditional Target Indicator Badge
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        QuickActionChip(
            label = "1.0× (${baseFocalMm.roundToInt()}mm)",
            highlight = state.zoomRatio <= 1.02f,
            onClick = { onHapticTargetCross(); onSetZoomRatio(1.0f) }
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isOnTraditionalTarget && nearestTargetMm != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(AmberGold.copy(alpha = 0.22f))
                        .border(1.dp, AmberGold, RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "★ ${nearestTargetMm}mm LEICA",
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberGold,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                text = "${"%.1f".format(currentFocalMm)}mm (${"%.2f".format(state.zoomRatio)}×)",
                style = MaterialTheme.typography.labelMedium,
                color = if (isOnTraditionalTarget) AmberGold else TelemetryCyan,
                fontWeight = FontWeight.Bold
            )
        }
    }

    // Free-Sliding Continuous Logarithmic Zoom Ruler with Traditional Focal Target Markers
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .testTag("zoom_free_focal_ruler")
            .clip(RoundedCornerShape(8.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(Color(0xFF0A0B0D), Color(0xFF171A20), Color(0xFF0A0B0D))
                )
            )
            .border(1.dp, if (isOnTraditionalTarget) AmberGold else BorderActive, RoundedCornerShape(8.dp))
            .pointerInput(baseFocalMm, maxZoom) {
                detectTapGestures { offset ->
                    val pad = 16.dp.toPx()
                    val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                    val frac = ((offset.x - pad) / usable).coerceIn(0f, 1f)
                    applyZoomFromFraction(frac)
                }
            }
            .pointerInput(baseFocalMm, maxZoom) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val pad = 16.dp.toPx()
                    val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                    val frac = ((change.position.x - pad) / usable).coerceIn(0f, 1f)
                    applyZoomFromFraction(frac)
                }
            }
    ) {
        val currentFrac = fractionForZoom(state.zoomRatio)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val pad = 16.dp.toPx()
            val usableW = (size.width - pad * 2f).coerceAtLeast(1f)
            val h = size.height

            // Fine continuous graduation ticks along track
            val tickCount = 48
            for (i in 0..tickCount) {
                val x = pad + (i / tickCount.toFloat()) * usableW
                val tickH = if (i % 4 == 0) h * 0.28f else h * 0.16f
                drawLine(
                    color = TextMuted.copy(alpha = 0.45f),
                    start = Offset(x, h - tickH - 2.dp.toPx()),
                    end = Offset(x, h - 2.dp.toPx()),
                    strokeWidth = 1.dp.toPx()
                )
            }

            // Highlighted Traditional Leica Focal Length Target Diamonds & Vertical Marks
            targetsInRange.forEach { targetMm ->
                val z = (targetMm / baseFocalMm).coerceIn(1f, maxZoom)
                val x = pad + fractionForZoom(z) * usableW
                val activeTarget = abs(currentFocalMm - targetMm) <= (targetMm * 0.025f).coerceAtLeast(0.7f)
                val markerColor = if (activeTarget) LeicaRed else AmberGold.copy(alpha = 0.85f)

                drawLine(
                    color = markerColor,
                    start = Offset(x, 12.dp.toPx()),
                    end = Offset(x, h - 2.dp.toPx()),
                    strokeWidth = if (activeTarget) 2.2.dp.toPx() else 1.4.dp.toPx()
                )

                // Target diamond indicator at top of tick
                val r = if (activeTarget) 4.dp.toPx() else 3.dp.toPx()
                val cy = 9.dp.toPx()
                val diamond = Path().apply {
                    moveTo(x, cy - r)
                    lineTo(x + r, cy)
                    lineTo(x, cy + r)
                    lineTo(x - r, cy)
                    close()
                }
                drawPath(diamond, color = markerColor)
            }

            // Current Free Position Cursor Needle (Cyan / Red on target)
            val cursorX = pad + currentFrac * usableW
            drawLine(
                color = if (isOnTraditionalTarget) LeicaRed else TelemetryCyan,
                start = Offset(cursorX, 2.dp.toPx()),
                end = Offset(cursorX, h - 2.dp.toPx()),
                strokeWidth = 2.6.dp.toPx()
            )
            drawCircle(
                color = if (isOnTraditionalTarget) LeicaRed else TelemetryCyan,
                radius = 4.dp.toPx(),
                center = Offset(cursorX, h / 2f)
            )
        }
    }

    // Traditional Focal Length Targets Strip along the path (1-tap jump OR visual reference)
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        contentPadding = PaddingValues(vertical = 1.dp)
    ) {
        items(targetsInRange) { targetMm ->
            val targetZoom = (targetMm / baseFocalMm).coerceIn(1f, maxZoom)
            val hit = abs(currentFocalMm - targetMm) <= (targetMm * 0.025f).coerceAtLeast(0.7f)
            StopChip(
                primaryText = "${targetMm}mm",
                secondaryText = if (targetMm == baseFocalMm.roundToInt()) "NATIVO" else "ALVO",
                selected = hit,
                onClick = {
                    onHapticTargetCross()
                    onSetZoomRatio(targetZoom)
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProSelectorCell(
    label: String,
    value: String,
    isManual: Boolean,
    isSelected: Boolean,
    isRingArmed: Boolean,
    compact: Boolean,
    testTag: String,
    modifier: Modifier = Modifier,
    accentColor: Color = AmberGold,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Box(
        modifier = modifier
            .testTag(testTag)
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    isSelected -> LeicaRed.copy(alpha = 0.24f)
                    isManual -> ElevatedSlate.copy(alpha = 0.88f)
                    else -> MachinedSurface.copy(alpha = 0.52f)
                }
            )
            .border(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = when {
                    isSelected -> LeicaRed
                    isManual -> accentColor.copy(alpha = 0.55f)
                    else -> BorderHairline
                },
                shape = RoundedCornerShape(8.dp)
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 2.dp, vertical = if (compact) 4.dp else 6.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isRingArmed) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 1.dp, end = 2.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(RootEmerald)
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 1.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (isSelected) TextPrimary else if (isManual) accentColor else TextSecondary,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
        }
    }
}

@Composable
private fun WhiteBalanceProTray(
    state: CameraUiState,
    onToggleAuto: () -> Unit,
    onSelectKelvin: (Int) -> Unit,
    onTintChange: (Int) -> Unit
) {
    val kelvinStops = listOf(2800, 3200, 3800, 4200, 4800, 5200, 5600, 6000, 6500, 7500, 8500)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        AutoManualPill(
            isManual = state.isManualWb,
            autoLabel = "AWB",
            manualLabel = "MAN",
            testTag = "pro_wb_auto_toggle",
            onClick = onToggleAuto
        )
        Text(
            text = if (state.isManualWb) "${state.manualWbKelvin}K  |  Tint ${if (state.manualWbTint >= 0) "+" else ""}${state.manualWbTint}" else "AWB Automático",
            style = MaterialTheme.typography.labelMedium,
            color = TelemetryCyan,
            fontWeight = FontWeight.Bold
        )
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(vertical = 2.dp)
    ) {
        items(kelvinStops) { k ->
            val selected = state.isManualWb && abs(state.manualWbKelvin - k) <= 150
            val presetTag = when (k) {
                3200 -> "Tungst."
                4200 -> "Fluor."
                5600 -> "Sol"
                6500 -> "Nubl."
                7500 -> "Sombra"
                else -> null
            }
            StopChip(
                primaryText = "${k}K",
                secondaryText = presetTag,
                selected = selected,
                onClick = { onSelectKelvin(k) }
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("G/M", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        Slider(
            value = state.manualWbTint.toFloat(),
            onValueChange = { onTintChange(it.roundToInt()) },
            valueRange = -50f..50f,
            modifier = Modifier.weight(1f).height(26.dp),
            colors = SliderDefaults.colors(thumbColor = TelemetryCyan, activeTrackColor = TelemetryCyan)
        )
    }
}

@Composable
private fun ShutterSpeedProTray(
    state: CameraUiState,
    onToggleAuto: () -> Unit,
    onSelectShutterNs: (Long) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        AutoManualPill(
            isManual = state.isManualExposure,
            autoLabel = "AUTO",
            manualLabel = "MAN",
            testTag = "pro_shutter_auto_toggle",
            onClick = onToggleAuto
        )
        Text(
            text = "Velocidade: ${formatShutterSpeed(if (state.isManualExposure) state.manualExposureNs else state.telemetry.currentExposureNs)}",
            style = MaterialTheme.typography.labelMedium,
            color = AmberGold,
            fontWeight = FontWeight.Bold
        )
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(vertical = 2.dp)
    ) {
        items(CameraViewModel.SHUTTER_STOPS_NS) { ns ->
            val selected = state.isManualExposure && abs(state.manualExposureNs - ns) < 40_000L
            val isCinemaAngle = ns == 20_833_333L || ns == 16_666_667L || ns == 8_333_333L
            StopChip(
                primaryText = formatShutterSpeed(ns),
                secondaryText = if (isCinemaAngle) "180°" else null,
                selected = selected,
                onClick = { onSelectShutterNs(ns) }
            )
        }
    }
}

@Composable
private fun IsoProTray(
    state: CameraUiState,
    onToggleAuto: () -> Unit,
    onSelectIso: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        AutoManualPill(
            isManual = state.isManualExposure,
            autoLabel = "AUTO",
            manualLabel = "MAN",
            testTag = "pro_iso_auto_toggle",
            onClick = onToggleAuto
        )
        Text(
            text = "ISO ${if (state.isManualExposure) state.manualIso else state.telemetry.currentIso}",
            style = MaterialTheme.typography.labelMedium,
            color = AmberGold,
            fontWeight = FontWeight.Bold
        )
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(vertical = 2.dp)
    ) {
        items(CameraViewModel.ISO_STOPS) { iso ->
            val selected = state.isManualExposure && state.manualIso == iso
            StopChip(
                primaryText = "$iso",
                secondaryText = if (iso == 100 || iso == 800) "BASE" else null,
                selected = selected,
                onClick = { onSelectIso(iso) }
            )
        }
    }
}

@Composable
private fun FocusProTray(
    state: CameraUiState,
    onToggleAutoFocus: () -> Unit,
    onSetFocusDistance: (Float) -> Unit,
    onJumpInfinity: () -> Unit,
    onJumpClosestMacro: () -> Unit
) {
    val maxDiopters = state.telemetry.hardwareMinFocusDiopters.coerceAtLeast(4f)
    val distLabel = if (!state.isManualFocus) {
        if (state.isMacroEnabled) "AF-MACRO Automático" else "AF-C Contínuo"
    } else if (state.manualFocusDistance <= 0.05f) {
        "MF ∞ Infinito"
    } else {
        val cm = (100f / state.manualFocusDistance).toInt().coerceAtLeast(1)
        "MF ${"%.2f".format(state.manualFocusDistance)} D (~${cm}cm)"
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            AutoManualPill(
                isManual = state.isManualFocus,
                autoLabel = "AF",
                manualLabel = "MF",
                testTag = "pro_focus_af_mf_toggle",
                onClick = onToggleAutoFocus
            )
            QuickActionChip("∞ INF", onClick = onJumpInfinity)
            if (state.telemetry.isMacroCapable) {
                QuickActionChip("MACRO", highlight = state.isMacroEnabled, onClick = onJumpClosestMacro)
            }
        }
        Text(
            text = distLabel,
            style = MaterialTheme.typography.labelSmall,
            color = if (state.isManualFocus) AmberGold else TelemetryCyan,
            fontWeight = FontWeight.Bold
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("∞", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        Slider(
            value = state.manualFocusDistance.coerceIn(0f, maxDiopters),
            onValueChange = { onSetFocusDistance(it) },
            valueRange = 0f..maxDiopters,
            modifier = Modifier.weight(1f).height(28.dp),
            colors = SliderDefaults.colors(thumbColor = LeicaRed, activeTrackColor = LeicaRed)
        )
        Text(
            text = "${(100f / maxDiopters).toInt().coerceAtLeast(1)}cm",
            style = MaterialTheme.typography.labelSmall,
            color = TelemetryCyan
        )
    }
}

@Composable
private fun EvCompensationProTray(
    state: CameraUiState,
    onSelectEv: (Int) -> Unit
) {
    // Ordered numerically from -4.0 on the left through 0.0 in the center to +4.0 on the right, in 0.2 EV steps
    val evStops = remember { (-40..40 step 2).toList() }
    val snappedEv = (state.evCompensation / 2) * 2
    val evFloat = snappedEv / 10f
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = ((snappedEv + 40) / 2 - 3).coerceIn(0, evStops.lastIndex)
    )

    LaunchedEffect(snappedEv) {
        val targetIndex = ((snappedEv + 40) / 2 - 3).coerceIn(0, evStops.lastIndex)
        listState.animateScrollToItem(targetIndex)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QuickActionChip("-0.2") { onSelectEv((snappedEv - 2).coerceIn(-40, 40)) }
            QuickActionChip("0.0 EV", highlight = snappedEv == 0) { onSelectEv(0) }
            QuickActionChip("+0.2") { onSelectEv((snappedEv + 2).coerceIn(-40, 40)) }
        }
        Text(
            text = "${if (evFloat > 0f) "+" else ""}${"%.1f".format(evFloat)} EV",
            style = MaterialTheme.typography.labelMedium,
            color = AmberGold,
            fontWeight = FontWeight.Bold
        )
    }
    LazyRow(
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        contentPadding = PaddingValues(vertical = 2.dp)
    ) {
        items(evStops, key = { it }) { tenths ->
            val v = tenths / 10f
            val isWhole = tenths % 10 == 0
            val formatted = if (tenths == 0) "0.0" else "${if (tenths > 0) "+" else ""}${"%.1f".format(v)}"
            StopChip(
                primaryText = formatted,
                secondaryText = if (isWhole) "EV" else null,
                selected = snappedEv == tenths,
                onClick = { onSelectEv(tenths) }
            )
        }
    }
}

@Composable
private fun AutoManualPill(
    isManual: Boolean,
    autoLabel: String,
    manualLabel: String,
    testTag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .testTag(testTag)
            .clip(RoundedCornerShape(6.dp))
            .background(if (isManual) AmberGold.copy(alpha = 0.22f) else ElevatedSlate)
            .border(1.dp, if (isManual) AmberGold else BorderHairline, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(
            text = if (isManual) manualLabel else autoLabel,
            style = MaterialTheme.typography.labelSmall,
            color = if (isManual) AmberGold else TextPrimary,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun QuickActionChip(
    label: String,
    highlight: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (highlight) TelemetryCyan.copy(alpha = 0.22f) else ElevatedSlate)
            .border(1.dp, if (highlight) TelemetryCyan else BorderHairline, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlight) TelemetryCyan else TextSecondary,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun StopChip(
    primaryText: String,
    secondaryText: String? = null,
    selected: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) LeicaRed.copy(alpha = 0.28f) else ElevatedSlate.copy(alpha = 0.85f))
            .border(1.dp, if (selected) LeicaRed else BorderHairline, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = primaryText,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) TextPrimary else TextSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
        if (secondaryText != null) {
            Text(
                text = secondaryText,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) RootEmerald else TextMuted
            )
        }
    }
}
