package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.HdrOn
import androidx.compose.material.icons.outlined.Landscape
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.PanoramaPhotosphere
import androidx.compose.material.icons.outlined.ShutterSpeed
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.camera.ComputationalPhotoProcessor
import com.example.camera.HdrPipelineEngine
import com.example.model.AspectRatioHelper
import com.example.model.AstroConfig
import com.example.model.CameraUiState
import com.example.model.CaptureMode
import com.example.model.HdrCaptureMode
import com.example.model.HdrPhotoStandardizer
import com.example.model.HdrPhotoSubMode
import com.example.model.HdrVideoStandard
import com.example.model.LongExposureConfig
import com.example.model.LongExposureMode
import com.example.model.OverlayPreferences
import com.example.model.PanoramaProjection
import com.example.model.PhotoAspectRatio
import com.example.model.PhotoDenoiseMode
import com.example.model.PhotoOutputFormat
import com.example.model.RawCompressionMode
import com.example.model.VideoAspectRatio
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.HudGlassSurface
import com.example.ui.theme.HudPillBackground
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.MachinedSurface
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

/**
 * Momentary inline drawer below the top HUD for choosing:
 * - Photo Aspect Ratio + HDR / UltraHDR / Dolby + MFNR / Low-Light Night (in PHOTO mode)
 * - Traditional Video Aspect Ratios (in Video / Timelapse modes)
 * - Native Open Gate sensor framing info (in RAW_PHOTO / ASTRO / LONG_EXPOSURE / PANORAMA)
 */
@Composable
fun QuickFormatAndHdrDrawerBar(
    state: CameraUiState,
    onSelectPhotoAspect: (PhotoAspectRatio) -> Unit,
    onSelectVideoAspect: (VideoAspectRatio) -> Unit,
    onSelectHdrMode: (HdrCaptureMode) -> Unit,
    onSelectDenoiseMode: (PhotoDenoiseMode) -> Unit,
    onUpdateOverlays: ((OverlayPreferences) -> OverlayPreferences) -> Unit = {},
    onToggleHdrCrossLensEq: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val sensorLabel = AspectRatioHelper.formatSensorRatioLabel(state.nativeSensorAspectRatio)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("quick_format_hdr_drawer")
            .clip(RoundedCornerShape(10.dp))
            .background(HudGlassSurface)
            .border(1.dp, TelemetryCyan.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        when {
            state.captureMode == CaptureMode.PHOTO -> {
                // Row 1: Photo Aspect Ratios
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        DrawerSectionTag("FORMATO")
                    }
                    items(PhotoAspectRatio.entries, key = { it.name }) { ratio ->
                        val selected = state.selectedPhotoAspectRatio == ratio
                        val chipLabel = if (ratio == PhotoAspectRatio.SENSOR_OPEN_GATE) "OG $sensorLabel" else ratio.shortBadge
                        FormatChip(
                            label = chipLabel,
                            selected = selected,
                            accent = TelemetryCyan,
                            testTag = "photo_aspect_${ratio.name.lowercase()}",
                            onClick = { onSelectPhotoAspect(ratio) }
                        )
                    }
                }

                // Row 2: HDR / UltraHDR / Dolby + Multi-Frame Denoise / Low Light
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        DrawerSectionTag("HDR")
                    }
                    items(HdrCaptureMode.entries, key = { it.name }) { hdr ->
                        val selected = state.selectedHdrMode == hdr
                        FormatChip(
                            label = hdr.shortBadge,
                            selected = selected,
                            accent = AmberGold,
                            testTag = "hdr_mode_${hdr.name.lowercase()}",
                            onClick = { onSelectHdrMode(hdr) }
                        )
                    }
                    item {
                        Spacer(Modifier.width(4.dp))
                        DrawerSectionTag("NOISE")
                    }
                    items(PhotoDenoiseMode.entries, key = { it.name }) { dn ->
                        val selected = state.selectedPhotoDenoiseMode == dn
                        FormatChip(
                            label = dn.shortBadge,
                            selected = selected,
                            accent = RootEmerald,
                            testTag = "denoise_mode_${dn.name.lowercase()}",
                            onClick = { onSelectDenoiseMode(dn) }
                        )
                    }
                    item {
                        Spacer(Modifier.width(4.dp))
                        DrawerSectionTag("ARQUIVO")
                    }
                    item {
                        FormatChip(
                            label = "JPG 4:4:4",
                            selected = state.overlays.photoOutputFormat == PhotoOutputFormat.JPEG_444,
                            accent = TelemetryCyan,
                            testTag = "quick_photo_fmt_jpg444",
                            onClick = { onUpdateOverlays { it.copy(photoOutputFormat = PhotoOutputFormat.JPEG_444) } }
                        )
                    }
                    item {
                        FormatChip(
                            label = "JXL 16b 4:4:4",
                            selected = state.overlays.photoOutputFormat == PhotoOutputFormat.JXL_444,
                            accent = AmberGold,
                            testTag = "quick_photo_fmt_jxl16",
                            onClick = { onUpdateOverlays { it.copy(photoOutputFormat = PhotoOutputFormat.JXL_444) } }
                        )
                    }
                }
            }

            state.captureMode == CaptureMode.HDR -> {
                // Row 1: Photo Aspect Ratios for HDR Pro
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item { DrawerSectionTag("FORMATO") }
                    items(PhotoAspectRatio.entries, key = { it.name }) { ratio ->
                        val selected = state.selectedPhotoAspectRatio == ratio
                        val chipLabel = if (ratio == PhotoAspectRatio.SENSOR_OPEN_GATE) "OG $sensorLabel" else ratio.shortBadge
                        FormatChip(
                            label = chipLabel,
                            selected = selected,
                            accent = TelemetryCyan,
                            testTag = "hdr_photo_aspect_${ratio.name.lowercase()}",
                            onClick = { onSelectPhotoAspect(ratio) }
                        )
                    }
                }

                // Row 2: Output Container (UltraHDR JPEG vs 16-bit JXL 4:4:4) + Cross-Lens Color Equalization
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item { DrawerSectionTag("SAÍDA") }
                    item {
                        FormatChip(
                            label = "JPG Gain-Map",
                            selected = state.overlays.photoOutputFormat == PhotoOutputFormat.JPEG_444,
                            accent = TelemetryCyan,
                            testTag = "hdr_fmt_jpg_gainmap",
                            onClick = { onUpdateOverlays { it.copy(photoOutputFormat = PhotoOutputFormat.JPEG_444) } }
                        )
                    }
                    item {
                        FormatChip(
                            label = "JXL 16b 4:4:4",
                            selected = state.overlays.photoOutputFormat == PhotoOutputFormat.JXL_444,
                            accent = AmberGold,
                            testTag = "hdr_fmt_jxl16",
                            onClick = { onUpdateOverlays { it.copy(photoOutputFormat = PhotoOutputFormat.JXL_444) } }
                        )
                    }
                    item {
                        Spacer(Modifier.width(4.dp))
                        DrawerSectionTag("COR")
                    }
                    item {
                        FormatChip(
                            label = if (state.hdrPhotoConfig.enableCrossLensEqualization) "EQ Lentes ON" else "EQ Lentes OFF",
                            selected = state.hdrPhotoConfig.enableCrossLensEqualization,
                            accent = RootEmerald,
                            testTag = "hdr_toggle_cross_lens_eq",
                            onClick = onToggleHdrCrossLensEq
                        )
                    }
                }
            }

            state.captureMode == CaptureMode.RAW_PHOTO -> {
                val rawBits = state.activeProfile?.effectiveColorBitsPerChannel ?: 14
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item { DrawerSectionTag("DNG") }
                    items(RawCompressionMode.entries, key = { it.name }) { comp ->
                        FormatChip(
                            label = comp.shortBadge,
                            selected = state.overlays.rawCompressionMode == comp,
                            accent = TelemetryCyan,
                            testTag = "quick_raw_comp_${comp.name.lowercase()}",
                            onClick = { onUpdateOverlays { it.copy(rawCompressionMode = comp) } }
                        )
                    }
                    item {
                        Spacer(Modifier.width(4.dp))
                        DrawerSectionTag("CÓPIA PAR")
                    }
                    item {
                        FormatChip(
                            label = "OFF",
                            selected = !state.overlays.saveJpeg,
                            accent = TextSecondary,
                            testTag = "quick_raw_pair_off",
                            onClick = { onUpdateOverlays { it.copy(saveJpeg = false) } }
                        )
                    }
                    item {
                        FormatChip(
                            label = "JPG 4:4:4",
                            selected = state.overlays.saveJpeg && state.overlays.rawCompanionFormat == PhotoOutputFormat.JPEG_444,
                            accent = RootEmerald,
                            testTag = "quick_raw_pair_jpg444",
                            onClick = {
                                onUpdateOverlays {
                                    it.copy(saveJpeg = true, rawCompanionFormat = PhotoOutputFormat.JPEG_444)
                                }
                            }
                        )
                    }
                    item {
                        FormatChip(
                            label = "JXL ${rawBits}b 4:4:4",
                            selected = state.overlays.saveJpeg && state.overlays.rawCompanionFormat == PhotoOutputFormat.JXL_444,
                            accent = AmberGold,
                            testTag = "quick_raw_pair_jxl444",
                            onClick = {
                                onUpdateOverlays {
                                    it.copy(saveJpeg = true, rawCompanionFormat = PhotoOutputFormat.JXL_444)
                                }
                            }
                        )
                    }
                }
            }

            state.captureMode.isVideoMode || state.captureMode == CaptureMode.TIMELAPSE -> {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        DrawerSectionTag("VÍDEO")
                    }
                    items(VideoAspectRatio.entries, key = { it.name }) { ratio ->
                        val selected = state.selectedVideoAspectRatio == ratio
                        val chipLabel = if (ratio == VideoAspectRatio.OPEN_GATE) "OG $sensorLabel" else ratio.shortBadge
                        FormatChip(
                            label = chipLabel,
                            selected = selected,
                            accent = TelemetryCyan,
                            testTag = "video_aspect_${ratio.name.lowercase()}",
                            onClick = { onSelectVideoAspect(ratio) }
                        )
                    }
                }
            }

            else -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DrawerSectionTag("OPEN GATE $sensorLabel")
                    Text(
                        text = "${state.captureMode.label} usa 100% da área nativa do sensor sem corte.",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Slim mode-only contextual ribbon shown ONLY for ASTRO, LONG_EXPOSURE, and PANORAMA.
 * Keeps PHOTO, RAW_PHOTO, and Video viewfinders completely unobstructed.
 */
@Composable
fun ModeSpecificMiniRibbon(
    state: CameraUiState,
    onUpdateAstro: ((AstroConfig) -> AstroConfig) -> Unit,
    onUpdateLongExposure: ((LongExposureConfig) -> LongExposureConfig) -> Unit,
    onSelectPanoramaProjection: (PanoramaProjection) -> Unit,
    onSelectHdrSubMode: (HdrPhotoSubMode) -> Unit = {},
    onSelectHdrStandardizer: (HdrPhotoStandardizer) -> Unit = {},
    onSelectHdrVideoStandard: (HdrVideoStandard) -> Unit = {},
    modifier: Modifier = Modifier
) {
    when (state.captureMode) {
        CaptureMode.HDR -> {
            val hdrCfg = state.hdrPhotoConfig
            val hasLofic = state.activeProfile?.hasHardwareLofic == true
            val plan = HdrPipelineEngine.buildCapturePlan(
                subMode = hdrCfg.subMode,
                hasHardwareLofic = hasLofic,
                isTripodStable = hdrCfg.isTripodStableDetected
            )
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("hdr_pro_config_ribbon")
                    .clip(RoundedCornerShape(10.dp))
                    .background(HudGlassSurface)
                    .border(1.dp, AmberGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Row 1: Layer 1 Computational Sub-Modes (HDR-ZSL | Motion+Luz | Night Extreme | Relight 3D)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        Icon(
                            imageVector = Icons.Outlined.HdrOn,
                            contentDescription = "Modo HDR Computacional",
                            tint = AmberGold,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    items(HdrPhotoSubMode.entries, key = { it.name }) { sub ->
                        FormatChip(
                            label = sub.shortBadge,
                            selected = hdrCfg.subMode == sub,
                            accent = AmberGold,
                            testTag = "hdr_submode_${sub.name.lowercase()}",
                            onClick = { onSelectHdrSubMode(sub) }
                        )
                    }
                    item {
                        val sensorChip = if (hasLofic) "DCG+LOFIC" else "DCG"
                        val stabilityChip = if (hdrCfg.subMode == HdrPhotoSubMode.NIGHT_EXTREME) {
                            if (hdrCfg.isTripodStableDetected) " • TRIPÉ" else " • MÃO LIVRE"
                        } else ""
                        Text(
                            text = "$sensorChip (${plan.frames.size}f)$stabilityChip",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasLofic) RootEmerald else TelemetryCyan,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }

                // Row 2: Layer 2 Output Standardizers (Ultra HDR ISO 21496-1 | Dolby Vision 8.4 | Leitz Filmic ACES/AgX)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item { DrawerSectionTag("SAÍDA") }
                    items(HdrPhotoStandardizer.entries, key = { it.name }) { std ->
                        FormatChip(
                            label = std.shortBadge,
                            selected = hdrCfg.standardizer == std,
                            accent = TelemetryCyan,
                            testTag = "hdr_standardizer_${std.name.lowercase()}",
                            onClick = { onSelectHdrStandardizer(std) }
                        )
                    }
                }
            }
        }

        CaptureMode.HDR_VIDEO -> {
            val vidCfg = state.hdrVideoConfig
            val hasLofic = state.activeProfile?.hasHardwareLofic == true
            LazyRow(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("hdr_video_config_ribbon")
                    .clip(RoundedCornerShape(10.dp))
                    .background(HudGlassSurface)
                    .border(1.dp, LeicaRed.copy(alpha = 0.50f), RoundedCornerShape(10.dp))
                    .padding(vertical = 5.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Icon(
                        imageVector = Icons.Outlined.Videocam,
                        contentDescription = "Padrão de vídeo HDR 10-bit",
                        tint = LeicaRed,
                        modifier = Modifier.size(15.dp)
                    )
                }
                items(HdrVideoStandard.entries, key = { it.name }) { std ->
                    FormatChip(
                        label = std.shortBadge,
                        selected = vidCfg.standard == std,
                        accent = LeicaRed,
                        testTag = "hdr_video_std_${std.name.lowercase()}",
                        onClick = { onSelectHdrVideoStandard(std) }
                    )
                }
                item {
                    val liveMetaText = if (state.recording.isRecording && vidCfg.standard == HdrVideoStandard.HDR10_PLUS_ST2094) {
                        "ST2094: ${vidCfg.dynamicMetadataPacketsSent}p • ${vidCfg.scenePeakNitsEstimate}nit"
                    } else {
                        val sensorTag = if (hasLofic) "DCG+LOFIC" else "DCG"
                        "${state.hardwareHdrCaps.bestBadge} • $sensorTag"
                    }
                    Text(
                        text = liveMetaText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.recording.isRecording) AmberGold else RootEmerald,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }
        }

        CaptureMode.ASTRO -> {
            val focal = state.activeProfile?.focalLengthMm ?: 23
            val npfMax = ComputationalPhotoProcessor.computeNpfMaxShutterSec(focal)
            val cfg = state.astroConfig
            LazyRow(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("astro_config_ribbon")
                    .clip(RoundedCornerShape(10.dp))
                    .background(HudGlassSurface)
                    .border(1.dp, BorderHairline, RoundedCornerShape(10.dp))
                    .padding(vertical = 4.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.NightsStay,
                            contentDescription = "Regra NPF anti-arrasto estelar",
                            tint = TelemetryCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "NPF ≤ ${"%.1f".format(npfMax)}s",
                            style = MaterialTheme.typography.labelSmall,
                            color = TelemetryCyan,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                items(listOf(8, 12, 20, 30), key = { it }) { count ->
                    FormatChip(
                        label = "${count}f",
                        selected = cfg.skyFrameCount == count,
                        accent = AmberGold,
                        testTag = "astro_frames_$count",
                        onClick = { onUpdateAstro { it.copy(skyFrameCount = count) } }
                    )
                }
                item {
                    FormatChip(
                        label = if (cfg.foregroundDualExposure) "Solo+Céu ON" else "Só Céu",
                        selected = cfg.foregroundDualExposure,
                        accent = RootEmerald,
                        testTag = "astro_toggle_foreground",
                        onClick = { onUpdateAstro { it.copy(foregroundDualExposure = !it.foregroundDualExposure) } }
                    )
                }
                item {
                    FormatChip(
                        label = "+DNG",
                        selected = cfg.saveDngReference,
                        accent = LeicaRed,
                        testTag = "astro_toggle_dng",
                        onClick = { onUpdateAstro { it.copy(saveDngReference = !it.saveDngReference) } }
                    )
                }
            }
        }

        CaptureMode.LONG_EXPOSURE -> {
            val cfg = state.longExposureConfig
            LazyRow(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("long_exposure_config_ribbon")
                    .clip(RoundedCornerShape(10.dp))
                    .background(HudGlassSurface)
                    .border(1.dp, BorderHairline, RoundedCornerShape(10.dp))
                    .padding(vertical = 4.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Icon(
                        imageVector = Icons.Outlined.ShutterSpeed,
                        contentDescription = "Modo longa exposição",
                        tint = AmberGold,
                        modifier = Modifier.size(14.dp)
                    )
                }
                items(LongExposureMode.entries, key = { it.name }) { mode ->
                    FormatChip(
                        label = mode.shortBadge,
                        selected = cfg.mode == mode,
                        accent = LeicaRed,
                        testTag = "long_exp_mode_${mode.name.lowercase()}",
                        onClick = { onUpdateLongExposure { it.copy(mode = mode) } }
                    )
                }
                item {
                    Spacer(Modifier.width(2.dp))
                    DrawerSectionTag("TEMPO")
                }
                items(listOf(4, 8, 15, 0), key = { it }) { sec ->
                    FormatChip(
                        label = if (sec == 0) "MAN" else "${sec}s",
                        selected = cfg.targetDurationSec == sec,
                        accent = TelemetryCyan,
                        testTag = "long_exp_dur_$sec",
                        onClick = { onUpdateLongExposure { it.copy(targetDurationSec = sec) } }
                    )
                }
            }
        }

        CaptureMode.PANORAMA -> {
            val proj = state.panoramaState.projection
            LazyRow(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("panorama_config_ribbon")
                    .clip(RoundedCornerShape(10.dp))
                    .background(HudGlassSurface)
                    .border(1.dp, BorderHairline, RoundedCornerShape(10.dp))
                    .padding(vertical = 4.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Icon(
                        imageVector = Icons.Outlined.PanoramaPhotosphere,
                        contentDescription = "Projeção do panorama",
                        tint = TelemetryCyan,
                        modifier = Modifier.size(14.dp)
                    )
                }
                items(PanoramaProjection.entries, key = { it.name }) { option ->
                    FormatChip(
                        label = "${option.shortBadge} • ${option.label}",
                        selected = proj == option,
                        accent = TelemetryCyan,
                        testTag = "pano_proj_${option.name.lowercase()}",
                        onClick = { onSelectPanoramaProjection(option) }
                    )
                }
            }
        }

        else -> Unit
    }
}

/**
 * Omnidirectional Gyroscope Guidance HUD during live Panorama capture (supports any sweep direction & 360°).
 */
@Composable
fun PanoramaLiveGuidanceOverlay(
    state: CameraUiState,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pano = state.panoramaState
    if (!pano.isCapturing) return

    Column(
        modifier = modifier
            .widthIn(max = 340.dp)
            .testTag("panorama_live_guidance_hud")
            .clip(RoundedCornerShape(14.dp))
            .background(MachinedSurface.copy(alpha = 0.88f))
            .border(1.dp, TelemetryCyan.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(LeicaRed)
                )
                Text(
                    text = "PANORAMA ${pano.projection.shortBadge}",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "${pano.tilesCaptured} quadros • ${pano.sweptHorizontalDeg.toInt()}°×${pano.sweptVerticalDeg.toInt()}°",
                style = MaterialTheme.typography.labelSmall,
                color = AmberGold,
                fontWeight = FontWeight.SemiBold
            )
        }

        // Omnidirectional 360° Gyro Reticle (horizontal yaw + vertical pitch freely in all directions)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            drawLine(Color.White.copy(alpha = 0.25f), Offset(12f, cy), Offset(size.width - 12f, cy), strokeWidth = 1.5f)
            drawLine(Color.White.copy(alpha = 0.25f), Offset(cx, 4f), Offset(cx, size.height - 4f), strokeWidth = 1.5f)
            drawCircle(TelemetryCyan.copy(alpha = 0.45f), radius = 14f, center = Offset(cx, cy), style = Stroke(width = 1.5f))

            val normX = (pano.currentYawDeg / 180f).coerceIn(-1f, 1f)
            val normY = (-pano.currentPitchDeg / 75f).coerceIn(-1f, 1f)
            val dotX = cx + normX * (size.width / 2f - 16f)
            val dotY = cy + normY * (size.height / 2f - 8f)
            drawCircle(AmberGold, radius = 6.5f, center = Offset(dotX, dotY))
            drawCircle(Color.White, radius = 2.5f, center = Offset(dotX, dotY))
        }

        Text(
            text = pano.directionHint,
            style = MaterialTheme.typography.labelSmall,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .testTag("btn_panorama_cancel")
                    .clip(RoundedCornerShape(8.dp))
                    .background(HudPillBackground)
                    .border(1.dp, BorderHairline, RoundedCornerShape(8.dp))
                    .clickable(onClick = onCancel)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Outlined.Close, contentDescription = "Cancelar panorama", tint = TextSecondary, modifier = Modifier.size(14.dp))
                Text("Cancelar", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            Row(
                modifier = Modifier
                    .testTag("btn_panorama_finish")
                    .clip(RoundedCornerShape(8.dp))
                    .background(RootEmerald.copy(alpha = 0.28f))
                    .border(1.dp, RootEmerald, RoundedCornerShape(8.dp))
                    .clickable(onClick = onFinish)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Outlined.Check, contentDescription = "Finalizar e costurar panorama", tint = RootEmerald, modifier = Modifier.size(14.dp))
                Text("Finalizar & Costurar", style = MaterialTheme.typography.labelSmall, color = TextPrimary, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Live progress HUD for HDR/UltraHDR/Dolby, MFNR/Low-Light Night, Dual-Layer Astrophotography,
 * Long Exposure accumulation, and Panorama stitching.
 */
@Composable
fun ComputationalProgressHud(
    state: CameraUiState,
    onStopEarly: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val prog = state.computationalProgress
    if (!prog.isActive) return

    Column(
        modifier = modifier
            .widthIn(max = 330.dp)
            .testTag("computational_progress_hud")
            .clip(RoundedCornerShape(14.dp))
            .background(MachinedSurface.copy(alpha = 0.90f))
            .border(1.dp, AmberGold.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = AmberGold,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = prog.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (prog.framesTarget > 0) {
                Text(
                    text = "${prog.framesCompleted}/${prog.framesTarget}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberGold,
                    fontWeight = FontWeight.Bold
                )
            } else if (prog.framesCompleted > 0) {
                Text(
                    text = "${prog.framesCompleted}f",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberGold,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Text(
            text = prog.phaseLabel,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        if (prog.framesTarget > 0) {
            LinearProgressIndicator(
                progress = { (prog.framesCompleted.toFloat() / prog.framesTarget.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = AmberGold,
                trackColor = BorderHairline
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = AmberGold,
                trackColor = BorderHairline
            )
        }

        if (prog.canStopEarly) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cancelar",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    modifier = Modifier
                        .testTag("btn_computational_cancel")
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onCancel)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .testTag("btn_computational_finish_early")
                        .clip(RoundedCornerShape(6.dp))
                        .background(LeicaRed.copy(alpha = 0.28f))
                        .border(1.dp, LeicaRed, RoundedCornerShape(6.dp))
                        .clickable(onClick = onStopEarly)
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Concluir Agora",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerSectionTag(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = TextSecondary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun FormatChip(
    label: String,
    selected: Boolean,
    accent: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .testTag(testTag)
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) accent.copy(alpha = 0.28f) else HudPillBackground)
            .border(
                width = 1.dp,
                color = if (selected) accent else BorderHairline,
                shape = RoundedCornerShape(7.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) TextPrimary else TextSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}
