package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ColorLens
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ActiveSheet
import com.example.model.CameraUiState
import com.example.model.CaptureMode
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.HudGlassSurface
import com.example.ui.theme.HudScrimDark
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.MachinedSurface
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

/**
 * Reusable 5-Mode Cinema Selector Strip (can be placed inside a semi-hidden drawer in landscape or portrait).
 */
@Composable
fun CaptureModeSelectorRow(
    state: CameraUiState,
    onSelectMode: (CaptureMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
    ) {
        items(CaptureMode.entries) { mode ->
            val selected = mode == state.captureMode
            Box(
                modifier = Modifier
                    .testTag("capture_mode_${mode.name.lowercase()}")
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) LeicaRed.copy(alpha = 0.28f) else HudGlassSurface)
                    .border(
                        width = 1.dp,
                        color = if (selected) LeicaRed else BorderHairline,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .clickable {
                        if (state.overlays.hapticFeedback) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        onSelectMode(mode)
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = mode.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) TextPrimary else TextSecondary,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                )
            }
        }
    }
}

/**
 * Portrait Bottom Shutter Deck: clean single shutter row with Gallery | Cor/LUT | SHUTTER | Codec | Root.
 * Capture Modes live in the semi-hidden mode drawer pill for an unobstructed viewfinder.
 */
@Composable
fun BottomControlDeck(
    state: CameraUiState,
    onShutterClick: () -> Unit,
    onOpenSheet: (ActiveSheet) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(HudScrimDark)
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        DeckIconButton(
            testTag = "btn_open_gallery",
            icon = Icons.Outlined.PhotoLibrary,
            contentDesc = stringResource(R.string.cd_gallery),
            badgeText = if (state.galleryItems.isNotEmpty()) "${state.galleryItems.size}" else null,
            onClick = { onOpenSheet(ActiveSheet.GALLERY) }
        )

        DeckIconButton(
            testTag = "btn_open_render_style",
            icon = Icons.Outlined.ColorLens,
            contentDesc = stringResource(R.string.cd_settings_render),
            badgeText = if (state.customLut != null) "LUT" else state.activeRenderStyle.tonemappingMode.id.take(3),
            onClick = { onOpenSheet(ActiveSheet.RENDER_STYLE) }
        )

        LeicaShutterButton(
            state = state,
            outerSize = 72.dp,
            onShutterClick = onShutterClick
        )

        DeckIconButton(
            testTag = "btn_open_codec_pipeline",
            icon = if (state.captureMode == CaptureMode.TIMELAPSE) Icons.Outlined.Timer else Icons.Outlined.Tune,
            contentDesc = stringResource(R.string.cd_settings_codec),
            badgeText = codecBadgeFor(state),
            onClick = {
                onOpenSheet(
                    if (state.captureMode == CaptureMode.TIMELAPSE) ActiveSheet.TIMELAPSE_CONFIG
                    else ActiveSheet.CODEC_PIPELINE
                )
            }
        )

        DeckIconButton(
            testTag = "btn_open_root_control",
            icon = Icons.Outlined.Memory,
            contentDesc = stringResource(R.string.cd_settings_root),
            badgeText = if (state.rootStatus.isRootAvailable) "SU" else "HAL",
            badgeHighlight = state.rootStatus.isRootAvailable,
            onClick = { onOpenSheet(ActiveSheet.ROOT_CONTROL) }
        )
    }
}

/**
 * Landscape Right-Edge Cinema Control Rail: keeps 85%+ of the horizontal viewfinder completely clean
 * while preserving instant 1-tap access to Shutter, Codec/Binning, LUT/Color, Gallery, and Root/HAL.
 */
@Composable
fun VerticalCinemaControlRail(
    state: CameraUiState,
    onShutterClick: () -> Unit,
    onOpenSheet: (ActiveSheet) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(76.dp)
            .background(HudScrimDark.copy(alpha = 0.78f))
            .navigationBarsPadding()
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        DeckIconButton(
            testTag = "btn_open_codec_pipeline",
            icon = if (state.captureMode == CaptureMode.TIMELAPSE) Icons.Outlined.Timer else Icons.Outlined.Tune,
            contentDesc = stringResource(R.string.cd_settings_codec),
            badgeText = codecBadgeFor(state),
            compact = true,
            onClick = {
                onOpenSheet(
                    if (state.captureMode == CaptureMode.TIMELAPSE) ActiveSheet.TIMELAPSE_CONFIG
                    else ActiveSheet.CODEC_PIPELINE
                )
            }
        )

        DeckIconButton(
            testTag = "btn_open_render_style",
            icon = Icons.Outlined.ColorLens,
            contentDesc = stringResource(R.string.cd_settings_render),
            badgeText = if (state.customLut != null) "LUT" else state.activeRenderStyle.tonemappingMode.id.take(3),
            compact = true,
            onClick = { onOpenSheet(ActiveSheet.RENDER_STYLE) }
        )

        LeicaShutterButton(
            state = state,
            outerSize = 64.dp,
            onShutterClick = onShutterClick
        )

        DeckIconButton(
            testTag = "btn_open_gallery",
            icon = Icons.Outlined.PhotoLibrary,
            contentDesc = stringResource(R.string.cd_gallery),
            badgeText = if (state.galleryItems.isNotEmpty()) "${state.galleryItems.size}" else null,
            compact = true,
            onClick = { onOpenSheet(ActiveSheet.GALLERY) }
        )

        DeckIconButton(
            testTag = "btn_open_root_control",
            icon = Icons.Outlined.Memory,
            contentDesc = stringResource(R.string.cd_settings_root),
            badgeText = if (state.rootStatus.isRootAvailable) "SU" else "HAL",
            badgeHighlight = state.rootStatus.isRootAvailable,
            compact = true,
            onClick = { onOpenSheet(ActiveSheet.ROOT_CONTROL) }
        )
    }
}

private fun codecBadgeFor(state: CameraUiState): String = when (state.captureMode) {
    CaptureMode.PHOTO -> state.selectedHdrMode.shortBadge
    CaptureMode.HDR -> state.hdrPhotoConfig.standardizer.shortBadge
    CaptureMode.HDR_VIDEO -> state.hdrVideoConfig.standard.shortBadge
    CaptureMode.ASTRO -> "${state.astroConfig.skyFrameCount}f"
    CaptureMode.LONG_EXPOSURE -> state.longExposureConfig.mode.shortBadge
    CaptureMode.PANORAMA -> state.panoramaState.projection.shortBadge
    CaptureMode.RAW_VIDEO -> "${state.selectedRawBitDepth.bits}b"
    CaptureMode.DIRECT_LOG, CaptureMode.LOG_VIDEO -> state.selectedVideoPreset.shortBadge
    CaptureMode.TIMELAPSE -> "${state.timelapse.intervalSeconds.toInt()}s"
    CaptureMode.RAW_PHOTO -> state.selectedPhotoResolution?.shortBadge ?: "DNG"
}

@Composable
private fun LeicaShutterButton(
    state: CameraUiState,
    outerSize: Dp,
    onShutterClick: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val isActiveRecording = state.recording.isRecording ||
        state.timelapse.isRunning ||
        state.computationalProgress.isActive ||
        state.panoramaState.isCapturing
    val isVideoLikeMode = state.captureMode.isVideoMode || state.captureMode == CaptureMode.TIMELAPSE

    val innerTarget = if (isActiveRecording) outerSize * 0.38f else outerSize * 0.76f
    val innerSize by animateDpAsState(
        targetValue = innerTarget,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 450f),
        label = "shutter_inner_size"
    )
    val innerCorner by animateDpAsState(
        targetValue = if (isActiveRecording) 6.dp else outerSize * 0.38f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 450f),
        label = "shutter_inner_corner"
    )
    val innerColor by animateColorAsState(
        targetValue = when {
            isActiveRecording -> LeicaRed
            isVideoLikeMode -> LeicaRed
            state.captureMode == CaptureMode.HDR ||
                state.captureMode == CaptureMode.ASTRO ||
                state.captureMode == CaptureMode.LONG_EXPOSURE -> AmberGold
            else -> TextPrimary
        },
        label = "shutter_inner_color"
    )

    Box(
        modifier = Modifier
            .size(outerSize)
            .testTag("primary_shutter_button")
            .clip(CircleShape)
            .border(
                width = 3.dp,
                color = if (isActiveRecording) LeicaRed else TextPrimary,
                shape = CircleShape
            )
            .background(MachinedSurface.copy(alpha = 0.7f))
            .clickable {
                if (state.overlays.hapticFeedback) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                onShutterClick()
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(innerSize)
                .clip(RoundedCornerShape(innerCorner))
                .background(innerColor)
        )
    }
}

@Composable
private fun DeckIconButton(
    testTag: String,
    icon: ImageVector,
    contentDesc: String,
    badgeText: String? = null,
    badgeHighlight: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    val circleSize = if (compact) 42.dp else 48.dp
    val iconSize = if (compact) 19.dp else 22.dp
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .testTag(testTag)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 3.dp, vertical = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .size(circleSize)
                .clip(CircleShape)
                .background(ElevatedSlate.copy(alpha = 0.85f))
                .border(1.dp, if (badgeHighlight) RootEmerald else BorderActive, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDesc,
                tint = if (badgeHighlight) RootEmerald else TextPrimary,
                modifier = Modifier.size(iconSize)
            )
        }
        if (badgeText != null) {
            Spacer(Modifier.height(if (compact) 1.dp else 2.dp))
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                color = if (badgeHighlight) RootEmerald else AmberGold,
                maxLines = 1
            )
        }
    }
}
