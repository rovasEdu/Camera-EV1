package com.example.ui.sheets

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.AdvancedImagingSettings
import com.example.model.CameraUiState
import com.example.model.HdrTechnologyType
import com.example.model.OverlayPreferences
import com.example.model.PhotoOutputFormat
import com.example.model.PhotoResolutionOption
import com.example.model.PixelBinningMode
import com.example.model.RawBitDepth
import com.example.model.RawCompressionMode
import com.example.model.RawVideoContainer
import com.example.model.VideoCodecPreset
import com.example.model.VideoResolutionPreset
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CarbonCard
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun CodecAndPipelineSheetContent(
    state: CameraUiState,
    showTimelapseFocused: Boolean,
    onSelectVideoPreset: (VideoResolutionPreset) -> Unit,
    onSelectBinningMode: (PixelBinningMode) -> Unit,
    onSelectPhotoResolution: (PhotoResolutionOption) -> Unit,
    onToggleMacro: () -> Unit,
    onJumpClosestMacro: () -> Unit,
    onSelectRawBitDepth: (RawBitDepth) -> Unit,
    onSelectRawContainer: (RawVideoContainer) -> Unit,
    onSelectLogBitDepth: (Int) -> Unit,
    onSelectCodecPreset: (VideoCodecPreset) -> Unit,
    onUpdateBitrate: (Int) -> Unit,
    onUpdateTimelapse: (Float, Int, Boolean) -> Unit,
    onUpdateOverlays: ((OverlayPreferences) -> OverlayPreferences) -> Unit,
    onUpdateImagingSettings: ((AdvancedImagingSettings) -> AdvancedImagingSettings) -> Unit,
    onResetHdrTechGrading: (HdrTechnologyType) -> Unit,
    onResetRadialEdgeCorrection: () -> Unit,
    onClose: () -> Unit
) {
    val activeCodec = state.activeCodecPreset
    val ov = state.overlays
    val profile = state.activeProfile
    val supports8k = state.telemetry.isHardware8kSupported || (profile?.supports8k30 == true)

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = if (showTimelapseFocused) "Intervalômetro Timelapse & Resoluções" else "Open Gate, 8K@30, Resoluções & Codecs",
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary
            )
            Text(
                text = "Open Gate 4:3 em todas as lentes • 8K@30 • Foto 1/1, 1/2, 1/4, 1/8 • Macro Universal",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }

        // 1. Video Format: Open Gate (All Lenses) + 8K@30 (Supported Lenses)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(1.dp, BorderActive, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionLabel("Vídeo — Open Gate 4:3 & 8K@30")
                    Text(
                        text = if (supports8k) "8K@30 SUPORTADO" else "OPEN GATE ATIVO",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (supports8k) RootEmerald else AmberGold
                    )
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(VideoResolutionPreset.entries) { preset ->
                        val enabled = !preset.requires8kSupport || supports8k
                        val selected = preset == state.selectedVideoPreset
                        Box(
                            modifier = Modifier
                                .testTag("video_preset_${preset.name.lowercase()}")
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        selected -> LeicaRed.copy(alpha = 0.26f)
                                        !enabled -> ElevatedSlate.copy(alpha = 0.35f)
                                        else -> ElevatedSlate
                                    }
                                )
                                .border(
                                    1.dp,
                                    if (selected) LeicaRed else if (enabled) BorderHairline else BorderHairline.copy(alpha = 0.4f),
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable(enabled = enabled) { onSelectVideoPreset(preset) }
                                .padding(horizontal = 11.dp, vertical = 8.dp)
                        ) {
                            Column {
                                Text(
                                    text = preset.shortBadge,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (!enabled) TextMuted else if (selected) TextPrimary else AmberGold,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${preset.targetWidth}×${preset.targetHeight}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (!enabled) TextMuted else TextSecondary
                                )
                            }
                        }
                    }
                }
                Text(
                    text = "Open Gate lê a área 4:3 completa do sensor sem corte vertical em todas as câmeras (UW, Main, Tele e Frontal).",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }

        // 2. Sensor Pixel Binning (1x1, 1x4, 1x8, 1x16) + Fractional Intermediate Resolutions
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(1.dp, BorderActive, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionLabel("Pixel Binning (1×1 • 1×4 • 1×8 • 1×16)")
                    Text(
                        text = "Sensor ${profile?.nativeSensorMp ?: 50}MP",
                        style = MaterialTheme.typography.labelSmall,
                        color = TelemetryCyan
                    )
                }

                // Direct Hardware Pixel Binning Selector Row
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.availableBinningLevels, key = { it.mode.name }) { bin ->
                        val isActiveBinSource = state.selectedPhotoResolution?.sourceBinningMode == bin.mode &&
                            state.selectedPhotoResolution.isExactBinningMatch
                        Box(
                            modifier = Modifier
                                .testTag("binning_mode_${bin.mode.name.lowercase()}")
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        isActiveBinSource -> RootEmerald.copy(alpha = 0.22f)
                                        bin.isHardwareSupported -> ElevatedSlate
                                        else -> ElevatedSlate.copy(alpha = 0.4f)
                                    }
                                )
                                .border(
                                    1.dp,
                                    if (isActiveBinSource) RootEmerald else if (bin.isHardwareSupported) TelemetryCyan.copy(alpha = 0.55f) else BorderHairline,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { onSelectBinningMode(bin.mode) }
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = bin.mode.shortBadge,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (isActiveBinSource) RootEmerald else TextPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${bin.megapixels}MP",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TelemetryCyan
                                )
                                Text(
                                    text = if (bin.isHardwareSupported) "HW BIN" else "FRAC",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (bin.isHardwareSupported) RootEmerald else TextMuted
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = BorderHairline)
                SectionLabel("Foto RAW / JPEG — Máxima & Frações (1/1 a 1/16)")

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.availablePhotoResolutions, key = { it.fraction.name }) { opt ->
                        val selected = state.selectedPhotoResolution?.fraction == opt.fraction
                        Box(
                            modifier = Modifier
                                .testTag("photo_res_${opt.megapixels}mp_${opt.fraction.name.lowercase()}")
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) LeicaRed.copy(alpha = 0.25f) else ElevatedSlate)
                                .border(1.dp, if (selected) LeicaRed else BorderHairline, RoundedCornerShape(8.dp))
                                .clickable { onSelectPhotoResolution(opt) }
                                .padding(horizontal = 11.dp, vertical = 8.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "${opt.megapixels}MP",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (selected) TextPrimary else AmberGold,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = opt.fraction.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                                Text(
                                    text = opt.binningStrategyBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (opt.isExactBinningMatch) RootEmerald else AmberGold,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${opt.width}×${opt.height}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextMuted
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "Quando a fração coincide com um modo de binning (1×1, 1×4, 1×8 ou 1×16), o sensor usa binning nativo; caso contrário (ex: 1/2), fraciona automaticamente do binning superior mais próximo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }

        // 3. Universal Macro (Close Focus) Controller for ALL AF-capable cameras
        item {
            val minD = state.telemetry.hardwareMinFocusDiopters.coerceAtLeast(0.1f)
            val minCm = (100f / minD).toInt().coerceAtLeast(1)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(
                        1.dp,
                        if (state.isMacroEnabled) TelemetryCyan.copy(alpha = 0.8f) else BorderHairline,
                        RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SectionLabel("Macro (Foco Próximo) — Todas as Lentes AF")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.telemetry.isMacroCapable) {
                                "Atuador AF detectado • Distância mín. ~${minCm}cm (${"%.1f".format(minD)} D)"
                            } else {
                                "Esta câmera possui foco fixo (sem atuador Macro)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.telemetry.isMacroCapable) TextPrimary else TextSecondary
                        )
                    }
                    Switch(
                        checked = state.isMacroEnabled,
                        enabled = state.telemetry.isMacroCapable,
                        onCheckedChange = { onToggleMacro() },
                        colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = TelemetryCyan)
                    )
                }
                if (state.telemetry.isMacroCapable) {
                    OutlinedButton(
                        onClick = onJumpClosestMacro,
                        modifier = Modifier.fillMaxWidth().testTag("btn_jump_closest_macro")
                    ) {
                        Text("Ir para Foco Manual Macro Máximo (~${minCm}cm)", color = TelemetryCyan)
                    }
                }
            }
        }

        // Timelapse Intervalometer Card (top when Timelapse mode is active)
        if (showTimelapseFocused) {
            item {
                val tl = state.timelapse
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CarbonCard)
                        .border(1.dp, LeicaRed.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SectionLabel("Intervalômetro Timelapse RAW / Log")
                    GradingSlider(
                        title = "Intervalo entre quadros",
                        valueText = "${"%.1f".format(tl.intervalSeconds)} s",
                        value = tl.intervalSeconds,
                        range = 0.5f..30f
                    ) { onUpdateTimelapse(it, tl.totalDurationMinutes, tl.unlimitedCapture) }

                    GradingSlider(
                        title = "Duração total",
                        valueText = if (tl.unlimitedCapture) "Ilimitado" else "${tl.totalDurationMinutes} min",
                        value = tl.totalDurationMinutes.toFloat(),
                        range = 1f..120f
                    ) { onUpdateTimelapse(tl.intervalSeconds, it.toInt(), tl.unlimitedCapture) }

                    ToggleRow(
                        label = "Captura ilimitada até parar manualmente",
                        checked = tl.unlimitedCapture,
                        onCheckedChange = { onUpdateTimelapse(tl.intervalSeconds, tl.totalDurationMinutes, it) }
                    )
                }
            }
        }

        // RAW Video Bit-Depth (10 / 12 / 14 / 16 bit) & Container
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(1.dp, BorderHairline, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SectionLabel("RAW Video — Profundidade de Bits Bayer")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RawBitDepth.entries.forEach { bd ->
                        SelectablePill(
                            label = bd.label,
                            selected = bd == state.selectedRawBitDepth,
                            testTag = "raw_bitdepth_${bd.bits}",
                            onClick = { onSelectRawBitDepth(bd) }
                        )
                    }
                }
                SectionLabel("Container de Saída RAW Video")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RawVideoContainer.entries.forEach { c ->
                        SelectablePill(
                            label = c.label,
                            selected = c == state.selectedRawContainer,
                            testTag = "raw_container_${c.name.lowercase()}",
                            onClick = { onSelectRawContainer(c) }
                        )
                    }
                }
            }
        }

        // DirectLog / Log Video 10-bit vs 12-bit + Bitrate
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(1.dp, BorderHairline, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SectionLabel("DirectLog & Log Video — Profundidade & Bitrate")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectablePill("10-bit Hardware", state.selectedLogBitDepth == 10, "log_depth_10") {
                        onSelectLogBitDepth(10)
                    }
                    SelectablePill("12-bit High Precision", state.selectedLogBitDepth == 12, "log_depth_12") {
                        onSelectLogBitDepth(12)
                    }
                }
                if (activeCodec != null) {
                    GradingSlider(
                        title = "Taxa de Bits (Bitrate)",
                        valueText = "${activeCodec.bitrateMbps} Mbps",
                        value = activeCodec.bitrateMbps.toFloat(),
                        range = 20f..400f
                    ) { onUpdateBitrate(it.toInt()) }
                }
            }
        }

        // Hardware Video Codec Presets from Xiaomi 17 Ultra JSON
        item { SectionLabel("Presets de Codec Hardware (Xiaomi 17 Ultra)") }
        items(state.codecPresets, key = { it.key }) { codec ->
            val selected = codec.key == activeCodec?.key
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("codec_preset_${codec.presetName}")
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) LeicaRed.copy(alpha = 0.18f) else CarbonCard)
                    .border(1.dp, if (selected) LeicaRed else BorderHairline, RoundedCornerShape(10.dp))
                    .clickable { onSelectCodecPreset(codec) }
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = codec.presetName,
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${codec.bitDepthBits}-bit ${codec.pixelFormat} • ${codec.bitrateMbps} Mbps",
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberGold
                    )
                }
                Text(
                    text = "${codec.codecName} • ${codec.colorSpace} / ${codec.transferCurve.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TelemetryCyan
                )
            }
        }

        // Capture Formats (Chroma 4:4:4 JPEG / JXL 16-bit & RAW DNG Compression) + Safety Toggles
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(1.dp, BorderActive, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SectionLabel("Modo Foto — Formato de Saída (Chroma 4:4:4)")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectablePill(
                        label = "JPEG 4:4:4 (8-bit/ch)",
                        selected = ov.photoOutputFormat == PhotoOutputFormat.JPEG_444,
                        testTag = "photo_fmt_jpeg_444",
                        onClick = { onUpdateOverlays { it.copy(photoOutputFormat = PhotoOutputFormat.JPEG_444) } }
                    )
                    SelectablePill(
                        label = "JXL 4:4:4 (16-bit/ch)",
                        selected = ov.photoOutputFormat == PhotoOutputFormat.JXL_444,
                        testTag = "photo_fmt_jxl_444",
                        onClick = { onUpdateOverlays { it.copy(photoOutputFormat = PhotoOutputFormat.JXL_444) } }
                    )
                }
                Text(
                    text = if (ov.photoOutputFormat == PhotoOutputFormat.JXL_444) {
                        "JPEG XL sem subamostragem (Chroma 4:4:4) gravado em 16 bits por canal."
                    } else {
                        "Todo JPEG é entregue em Chroma 4:4:4 real (sem subamostragem 4:2:0)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )

                HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 2.dp))

                SectionLabel("Modo RAW DNG — Compressão & Cópia Par")
                ToggleRow("Salvar Foto RAW DNG 14/16-bit", ov.saveDng) { v -> onUpdateOverlays { it.copy(saveDng = v) } }

                Text(
                    text = "Compressão do Arquivo RAW (.dng)",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(RawCompressionMode.entries, key = { it.name }) { mode ->
                        SelectablePill(
                            label = mode.shortBadge,
                            selected = ov.rawCompressionMode == mode,
                            testTag = "raw_compression_${mode.name.lowercase()}",
                            onClick = { onUpdateOverlays { it.copy(rawCompressionMode = mode) } }
                        )
                    }
                }
                Text(
                    text = "${ov.rawCompressionMode.label}: ${ov.rawCompressionMode.description}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TelemetryCyan
                )

                ToggleRow(
                    label = "Salvar cópia par do RAW (${ov.rawCompanionFormat.shortBadge})",
                    checked = ov.saveJpeg
                ) { v -> onUpdateOverlays { it.copy(saveJpeg = v) } }

                if (ov.saveJpeg) {
                    val rawBits = profile?.effectiveColorBitsPerChannel ?: 14
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectablePill(
                            label = "JPEG 4:4:4",
                            selected = ov.rawCompanionFormat == PhotoOutputFormat.JPEG_444,
                            testTag = "raw_companion_jpeg_444",
                            onClick = { onUpdateOverlays { it.copy(rawCompanionFormat = PhotoOutputFormat.JPEG_444) } }
                        )
                        SelectablePill(
                            label = "JXL 4:4:4 (${rawBits}-bit/ch)",
                            selected = ov.rawCompanionFormat == PhotoOutputFormat.JXL_444,
                            testTag = "raw_companion_jxl_444",
                            onClick = { onUpdateOverlays { it.copy(rawCompanionFormat = PhotoOutputFormat.JXL_444) } }
                        )
                    }
                    Text(
                        text = if (ov.rawCompanionFormat == PhotoOutputFormat.JXL_444) {
                            "Cópia par JXL em Chroma 4:4:4 com os mesmos ${rawBits} bits/canal do RAW DNG e calibração neutra de cor."
                        } else {
                            "Cópia par JPEG em Chroma 4:4:4 com balanço de branco e matriz de cor calibrados (sem tom esverdeado)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberGold
                    )
                }

                ToggleRow("Rajada Multi-Frame RAW (Photon Stack 3×)", ov.multiFrameRawStack) { v -> onUpdateOverlays { it.copy(multiFrameRawStack = v) } }
                HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 4.dp))
                ToggleRow("Travar Exposição ao gravar", ov.lockExposureOnRecord) { v -> onUpdateOverlays { it.copy(lockExposureOnRecord = v) } }
                ToggleRow("Travar Balanço de Branco ao gravar", ov.lockWbOnRecord) { v -> onUpdateOverlays { it.copy(lockWbOnRecord = v) } }
                ToggleRow("Travar Foco ao gravar", ov.lockFocusOnRecord) { v -> onUpdateOverlays { it.copy(lockFocusOnRecord = v) } }
                ToggleRow("Gravar telemetria de Giroscópio (.gyro.csv)", ov.writeGyroData) { v -> onUpdateOverlays { it.copy(writeGyroData = v) } }
                ToggleRow("Focus Peaking automático ao girar Anel", ov.autoFocusPeakingOnRing) { v -> onUpdateOverlays { it.copy(autoFocusPeakingOnRing = v) } }
                ToggleRow("Parar se bateria < 5% ou armazenamento crítico", ov.stopLowBattery && ov.stopLowStorage) { v ->
                    onUpdateOverlays { it.copy(stopLowBattery = v, stopLowStorage = v) }
                }
            }
        }

        // Advanced Computational Imaging & Per-HDR-Technology Grading Settings
        advancedImagingSettingsItems(
            state = state,
            onUpdateImagingSettings = onUpdateImagingSettings,
            onResetHdrTechGrading = onResetHdrTechGrading,
            onResetRadialEdgeCorrection = onResetRadialEdgeCorrection
        )

        item {
            Button(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ElevatedSlate)
            ) {
                Text("Fechar", color = TextPrimary)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = LeicaRed)
        )
    }
}
