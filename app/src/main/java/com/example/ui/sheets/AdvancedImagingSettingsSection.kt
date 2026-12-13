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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BlurOff
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HdrOn
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.AdvancedImagingSettings
import com.example.model.CameraUiState
import com.example.model.HdrTechGradingParams
import com.example.model.HdrTechnologyType
import com.example.model.NoiseReductionFormat
import com.example.model.NoiseReductionMethod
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
import kotlin.math.roundToInt

/**
 * Modular Settings cards for:
 * - Per-HDR-Technology Grading Parameters (all 7 photo & video HDR standards)
 * - Per-Format Noise Reduction (DNG, JPEG, JXL, MCRAW, DNG Sequence)
 * - Photo Sharpness (JPG / JXL) & Optical Distortion Correction (RAW / JPG / JXL)
 * - Gradual Radial Border Correction (exposure/vignette, contrast, sharpness, luma NR, chroma NR, texture, clarity, dehaze)
 * - Highlight Reconstruction: JPG/JXL Inpaint Opposed (Coloropp) + Non-RAW Video Color Propagation
 */
fun LazyListScope.advancedImagingSettingsItems(
    state: CameraUiState,
    onUpdateImagingSettings: ((AdvancedImagingSettings) -> AdvancedImagingSettings) -> Unit,
    onResetHdrTechGrading: (HdrTechnologyType) -> Unit,
    onResetRadialEdgeCorrection: () -> Unit
) {
    val img = state.imagingSettings

    item(key = "section_hdr_tech_grading") {
        HdrTechnologyGradingCard(
            settings = img,
            onUpdateGrading = { tech, transform ->
                onUpdateImagingSettings { cur ->
                    val updated = cur.hdrGrading.toMutableMap()
                    updated[tech] = transform(cur.gradingFor(tech))
                    cur.copy(hdrGrading = updated)
                }
            },
            onResetTech = onResetHdrTechGrading
        )
    }

    item(key = "section_per_format_nr") {
        PerFormatNoiseReductionCard(
            settings = img,
            onUpdateSettings = onUpdateImagingSettings
        )
    }

    item(key = "section_sharpness_and_distortion") {
        SharpnessAndOpticalDistortionCard(
            settings = img,
            onUpdateSettings = onUpdateImagingSettings
        )
    }

    item(key = "section_radial_border_correction") {
        RadialBorderCorrectionCard(
            settings = img,
            onUpdateSettings = onUpdateImagingSettings,
            onReset = onResetRadialEdgeCorrection
        )
    }

    item(key = "section_highlight_reconstruction") {
        HighlightReconstructionCard(
            settings = img,
            onUpdateSettings = onUpdateImagingSettings
        )
    }
}

@Composable
private fun CollapsibleSettingsCard(
    title: String,
    subtitle: String,
    badge: String,
    icon: ImageVector,
    testTag: String,
    initiallyExpanded: Boolean = true,
    accentHighlight: Boolean = false,
    content: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CarbonCard)
            .border(
                1.dp,
                if (accentHighlight) TelemetryCyan.copy(alpha = 0.65f) else BorderActive,
                RoundedCornerShape(12.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(testTag)
                .clickable { expanded = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = AmberGold,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title.uppercase(),
                        style = MaterialTheme.typography.labelMedium,
                        color = AmberGold,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = TelemetryCyan,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Recolher seção" else "Expandir seção",
                    tint = TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (expanded) {
            HorizontalDivider(color = BorderHairline)
            content()
        }
    }
}

@Composable
private fun HdrTechnologyGradingCard(
    settings: AdvancedImagingSettings,
    onUpdateGrading: (HdrTechnologyType, (HdrTechGradingParams) -> HdrTechGradingParams) -> Unit,
    onResetTech: (HdrTechnologyType) -> Unit
) {
    var selectedTech by remember { mutableStateOf(HdrTechnologyType.PHOTO_ULTRA_HDR) }
    val g = settings.gradingFor(selectedTech)

    CollapsibleSettingsCard(
        title = "Graduação por Tecnologia HDR",
        subtitle = "Ajustes independentes para cada padrão HDR de Foto e Vídeo",
        badge = selectedTech.shortBadge,
        icon = Icons.Rounded.HdrOn,
        testTag = "card_hdr_tech_grading",
        initiallyExpanded = true
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(HdrTechnologyType.entries, key = { it.name }) { tech ->
                val selected = tech == selectedTech
                Box(
                    modifier = Modifier
                        .testTag("hdr_tech_pill_${tech.name.lowercase()}")
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) LeicaRed.copy(alpha = 0.25f) else ElevatedSlate)
                        .border(
                            1.dp,
                            if (selected) LeicaRed else BorderHairline,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { selectedTech = tech }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = tech.shortBadge,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) TextPrimary else AmberGold,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (tech.isVideo) "VÍDEO" else "FOTO",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (tech.isVideo) TelemetryCyan else RootEmerald
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = selectedTech.label,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { onResetTech(selectedTech) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("btn_reset_hdr_tech_grading")
            ) {
                Icon(
                    imageVector = Icons.Rounded.RestartAlt,
                    contentDescription = "Restaurar graduação HDR",
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.size(4.dp))
                Text("Padrão", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
            }
        }

        GradingSlider(
            title = "Exposição (EV)",
            valueText = "${if (g.exposureEv >= 0f) "+" else ""}${"%.2f".format(g.exposureEv)} EV",
            value = g.exposureEv,
            range = -2.0f..2.0f
        ) { v -> onUpdateGrading(selectedTech) { it.copy(exposureEv = v) } }

        GradingSlider(
            title = "Contraste",
            valueText = "${if (g.contrast >= 0f) "+" else ""}${(g.contrast * 100).roundToInt()}",
            value = g.contrast,
            range = -1.0f..1.5f
        ) { v -> onUpdateGrading(selectedTech) { it.copy(contrast = v) } }

        GradingSlider(
            title = "Altas Luzes (Highlights)",
            valueText = "${if (g.highlights >= 0f) "+" else ""}${(g.highlights * 100).roundToInt()}",
            value = g.highlights,
            range = -1.5f..1.5f
        ) { v -> onUpdateGrading(selectedTech) { it.copy(highlights = v) } }

        GradingSlider(
            title = "Sombras (Shadows)",
            valueText = "${if (g.shadows >= 0f) "+" else ""}${(g.shadows * 100).roundToInt()}",
            value = g.shadows,
            range = -1.5f..1.5f
        ) { v -> onUpdateGrading(selectedTech) { it.copy(shadows = v) } }

        GradingSlider(
            title = "Saturação",
            valueText = "${if (g.saturation >= 0f) "+" else ""}${(g.saturation * 100).roundToInt()}",
            value = g.saturation,
            range = -1.0f..1.5f
        ) { v -> onUpdateGrading(selectedTech) { it.copy(saturation = v) } }

        GradingSlider(
            title = "Roll-off de Altas Luzes",
            valueText = "${"%.2f".format(g.highlightRollOff)}×",
            value = g.highlightRollOff,
            range = 0.25f..2.0f
        ) { v -> onUpdateGrading(selectedTech) { it.copy(highlightRollOff = v) } }

        GradingSlider(
            title = "Headroom HDR (Gain-Map / Pico)",
            valueText = "${"%.1f".format(g.hdrHeadroomStops)} stops",
            value = g.hdrHeadroomStops,
            range = 1.0f..4.0f
        ) { v -> onUpdateGrading(selectedTech) { it.copy(hdrHeadroomStops = v) } }

        GradingSlider(
            title = "Intensidade da Curva (Filmic / Tone)",
            valueText = "${(g.curveStrength * 100).roundToInt()}%",
            value = g.curveStrength,
            range = 0.0f..1.5f
        ) { v -> onUpdateGrading(selectedTech) { it.copy(curveStrength = v) } }
    }
}

@Composable
private fun PerFormatNoiseReductionCard(
    settings: AdvancedImagingSettings,
    onUpdateSettings: ((AdvancedImagingSettings) -> AdvancedImagingSettings) -> Unit
) {
    var selectedFormat by remember { mutableStateOf(NoiseReductionFormat.JPEG) }
    val cfg = settings.noiseFor(selectedFormat)
    val activeCount = NoiseReductionFormat.entries.count { settings.noiseFor(it).enabled }

    fun updateCurrent(transform: (com.example.model.FormatNoiseReductionConfig) -> com.example.model.FormatNoiseReductionConfig) {
        onUpdateSettings { cur ->
            val updated = cur.noiseReduction.toMutableMap()
            updated[selectedFormat] = transform(cur.noiseFor(selectedFormat))
            cur.copy(noiseReduction = updated)
        }
    }

    CollapsibleSettingsCard(
        title = "1. Redução de Ruído por Formato",
        subtitle = "DNG • JPEG • JXL • MCRAW • Sequência DNG (método, força, detalhes, luma, scales)",
        badge = "$activeCount/5 ATIVOS",
        icon = Icons.Rounded.BlurOff,
        testTag = "card_noise_reduction_per_format",
        initiallyExpanded = true,
        accentHighlight = cfg.enabled
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(NoiseReductionFormat.entries, key = { it.name }) { fmt ->
                val fmtCfg = settings.noiseFor(fmt)
                val selected = fmt == selectedFormat
                Box(
                    modifier = Modifier
                        .testTag("nr_format_pill_${fmt.name.lowercase()}")
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) LeicaRed.copy(alpha = 0.25f) else ElevatedSlate)
                        .border(
                            1.dp,
                            if (selected) LeicaRed else if (fmtCfg.enabled) RootEmerald.copy(alpha = 0.6f) else BorderHairline,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { selectedFormat = fmt }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (fmtCfg.enabled) RootEmerald else TextMuted)
                            )
                            Text(
                                text = fmt.shortBadge,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) TextPrimary else AmberGold,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = if (fmtCfg.enabled) "ON" else "OFF",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (fmtCfg.enabled) RootEmerald else TextMuted
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Redução de Ruído — ${selectedFormat.label}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (selectedFormat.isRawBayer) {
                        "Preserva mosaico Bayer CFA 2×2 (16-bit sem demosaic destrutivo)"
                    } else {
                        "Processamento RGB multi-escala separado em Luminância e Crominância"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Switch(
                checked = cfg.enabled,
                onCheckedChange = { enabled -> updateCurrent { it.copy(enabled = enabled) } },
                modifier = Modifier.testTag("switch_nr_enabled_${selectedFormat.name.lowercase()}"),
                colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = LeicaRed)
            )
        }

        if (cfg.enabled) {
            Text(
                text = "Método de Filtragem",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(NoiseReductionMethod.entries, key = { it.name }) { method ->
                    SelectablePill(
                        label = method.shortBadge,
                        selected = cfg.method == method,
                        testTag = "nr_method_${selectedFormat.name.lowercase()}_${method.name.lowercase()}",
                        onClick = { updateCurrent { it.copy(method = method) } }
                    )
                }
            }
            Text(
                text = "Selecionado: ${cfg.method.label}",
                style = MaterialTheme.typography.bodySmall,
                color = TelemetryCyan
            )

            GradingSlider(
                title = "Força (Strength)",
                valueText = "${(cfg.strength * 100).roundToInt()}%",
                value = cfg.strength,
                range = 0.0f..1.0f
            ) { v -> updateCurrent { it.copy(strength = v) } }

            GradingSlider(
                title = "Detalhes (Preservação de Bordas)",
                valueText = "${(cfg.detailPreservation * 100).roundToInt()}%",
                value = cfg.detailPreservation,
                range = 0.0f..1.0f
            ) { v -> updateCurrent { it.copy(detailPreservation = v) } }

            GradingSlider(
                title = "Luma (Peso Luminância vs Chroma)",
                valueText = "${(cfg.lumaWeight * 100).roundToInt()}%",
                value = cfg.lumaWeight,
                range = 0.0f..1.0f
            ) { v -> updateCurrent { it.copy(lumaWeight = v) } }

            GradingSlider(
                title = "Scales (Níveis Multi-Escala)",
                valueText = "${cfg.scales} ${if (cfg.scales == 1) "escala" else "escalas"}",
                value = cfg.scales.toFloat(),
                range = 1f..5f
            ) { v -> updateCurrent { it.copy(scales = v.roundToInt().coerceIn(1, 5)) } }
        }
    }
}

@Composable
private fun SharpnessAndOpticalDistortionCard(
    settings: AdvancedImagingSettings,
    onUpdateSettings: ((AdvancedImagingSettings) -> AdvancedImagingSettings) -> Unit
) {
    val dist = settings.opticalDistortion

    CollapsibleSettingsCard(
        title = "2. Nitidez (JPG/JXL) & 3. Distorção Ótica",
        subtitle = "Nitidez edge-aware para fotos e correção geométrica RAW / JPG / JXL",
        badge = "${(settings.photoSharpnessLevel * 100).roundToInt()}%",
        icon = Icons.Rounded.Tune,
        testTag = "card_sharpness_and_distortion",
        initiallyExpanded = true
    ) {
        GradingSlider(
            title = "Nível de Nitidez de Fotos (JPG / JXL)",
            valueText = "${(settings.photoSharpnessLevel * 100).roundToInt()}%",
            value = settings.photoSharpnessLevel,
            range = 0.0f..2.0f
        ) { v -> onUpdateSettings { it.copy(photoSharpnessLevel = v) } }

        Text(
            text = "Aplica Unsharp Mask edge-aware sem halo em fotos JPEG 4:4:4 e JXL 16-bit.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        HorizontalDivider(color = BorderHairline)
        SectionLabel("3. Correção de Distorção Ótica")

        ToggleRow(
            label = "Corrigir distorção ótica em RAW (DNG / Camera2)",
            checked = dist.correctRaw
        ) { v -> onUpdateSettings { it.copy(opticalDistortion = it.opticalDistortion.copy(correctRaw = v)) } }

        ToggleRow(
            label = "Corrigir distorção ótica em JPEG",
            checked = dist.correctJpeg
        ) { v -> onUpdateSettings { it.copy(opticalDistortion = it.opticalDistortion.copy(correctJpeg = v)) } }

        ToggleRow(
            label = "Corrigir distorção ótica em JXL",
            checked = dist.correctJxl
        ) { v -> onUpdateSettings { it.copy(opticalDistortion = it.opticalDistortion.copy(correctJxl = v)) } }

        Text(
            text = "Usa os coeficientes LENS_DISTORTION da lente (modelo Brown-Conrady) para corrigir barril/almofada.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )
    }
}

@Composable
private fun RadialBorderCorrectionCard(
    settings: AdvancedImagingSettings,
    onUpdateSettings: ((AdvancedImagingSettings) -> AdvancedImagingSettings) -> Unit,
    onReset: () -> Unit
) {
    val rad = settings.radialEdgeCorrection

    fun updateRadial(transform: (com.example.model.RadialEdgeCorrectionConfig) -> com.example.model.RadialEdgeCorrectionConfig) {
        onUpdateSettings { it.copy(radialEdgeCorrection = transform(it.radialEdgeCorrection)) }
    }

    CollapsibleSettingsCard(
        title = "4. Correção Radial Gradual de Bordas",
        subtitle = "Compensação suave do centro para as bordas/cantos da captura",
        badge = if (rad.enabled) "ATIVO" else "OFF",
        icon = Icons.Rounded.CenterFocusWeak,
        testTag = "card_radial_border_correction",
        initiallyExpanded = false,
        accentHighlight = rad.enabled
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Ativar Correção Radial de Bordas",
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = rad.enabled,
                onCheckedChange = { v -> updateRadial { it.copy(enabled = v) } },
                modifier = Modifier.testTag("switch_radial_border_enabled"),
                colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = TelemetryCyan)
            )
        }

        if (rad.enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Aplicado em Foto (JPG/JXL) e Preview/Vídeo GPU",
                    style = MaterialTheme.typography.bodySmall,
                    color = TelemetryCyan,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onReset,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("btn_reset_radial_border")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = "Zerar correção radial",
                        tint = TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.size(4.dp))
                    Text("Zerar", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                }
            }

            GradingSlider(
                title = "Raio Interno (Início do Gradiente)",
                valueText = "${(rad.innerRadius * 100).roundToInt()}%",
                value = rad.innerRadius,
                range = 0.15f..0.85f
            ) { v -> updateRadial { it.copy(innerRadius = v) } }

            GradingSlider(
                title = "Suavização Radial (Feather)",
                valueText = "${(rad.feather * 100).roundToInt()}%",
                value = rad.feather,
                range = 0.10f..1.00f
            ) { v -> updateRadial { it.copy(feather = v) } }

            HorizontalDivider(color = BorderHairline)

            GradingSlider(
                title = "Exposição / Vinheta de Borda",
                valueText = "${if (rad.exposureVignette >= 0f) "+" else ""}${"%.2f".format(rad.exposureVignette)} EV",
                value = rad.exposureVignette,
                range = -2.0f..2.0f
            ) { v -> updateRadial { it.copy(exposureVignette = v) } }

            GradingSlider(
                title = "Contraste de Borda",
                valueText = "${if (rad.contrast >= 0f) "+" else ""}${(rad.contrast * 100).roundToInt()}",
                value = rad.contrast,
                range = -1.0f..1.0f
            ) { v -> updateRadial { it.copy(contrast = v) } }

            GradingSlider(
                title = "Nitidez de Borda",
                valueText = "${if (rad.sharpness >= 0f) "+" else ""}${(rad.sharpness * 100).roundToInt()}",
                value = rad.sharpness,
                range = -1.0f..1.5f
            ) { v -> updateRadial { it.copy(sharpness = v) } }

            GradingSlider(
                title = "Ruído de Borda (Luma)",
                valueText = "${(rad.lumaNoise * 100).roundToInt()}%",
                value = rad.lumaNoise,
                range = 0.0f..1.0f
            ) { v -> updateRadial { it.copy(lumaNoise = v) } }

            GradingSlider(
                title = "Ruído de Cor nas Bordas (Chroma)",
                valueText = "${(rad.chromaNoise * 100).roundToInt()}%",
                value = rad.chromaNoise,
                range = 0.0f..1.0f
            ) { v -> updateRadial { it.copy(chromaNoise = v) } }

            GradingSlider(
                title = "Textura de Borda",
                valueText = "${if (rad.texture >= 0f) "+" else ""}${(rad.texture * 100).roundToInt()}",
                value = rad.texture,
                range = -1.0f..1.0f
            ) { v -> updateRadial { it.copy(texture = v) } }

            GradingSlider(
                title = "Claridade de Borda",
                valueText = "${if (rad.clarity >= 0f) "+" else ""}${(rad.clarity * 100).roundToInt()}",
                value = rad.clarity,
                range = -1.0f..1.0f
            ) { v -> updateRadial { it.copy(clarity = v) } }

            GradingSlider(
                title = "Desembaçar de Borda (Dehaze)",
                valueText = "${if (rad.dehaze >= 0f) "+" else ""}${(rad.dehaze * 100).roundToInt()}",
                value = rad.dehaze,
                range = -1.0f..1.0f
            ) { v -> updateRadial { it.copy(dehaze = v) } }
        }
    }
}

@Composable
private fun HighlightReconstructionCard(
    settings: AdvancedImagingSettings,
    onUpdateSettings: ((AdvancedImagingSettings) -> AdvancedImagingSettings) -> Unit
) {
    val photoHl = settings.photoHighlightRecon
    val videoHl = settings.videoHighlightRecon

    CollapsibleSettingsCard(
        title = "5. Reconstrução de Highlights",
        subtitle = "JPG/JXL: Inpaint Opposed (Coloropp) • Vídeo (não-RAW): Color Propagation",
        badge = if (photoHl.enabled || videoHl.enabled) "ATIVO" else "OFF",
        icon = Icons.Rounded.WbSunny,
        testTag = "card_highlight_reconstruction",
        initiallyExpanded = true,
        accentHighlight = photoHl.enabled || videoHl.enabled
    ) {
        // 5A. Photo JPG / JXL — Inpaint Opposed (Coloropp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoFixHigh,
                    contentDescription = "Inpaint Opposed Coloropp",
                    tint = AmberGold,
                    modifier = Modifier.size(18.dp)
                )
                Column {
                    Text(
                        text = "JPG / JXL — Inpaint Opposed (Coloropp)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Reconstrói canais estourados via crominância oposta sem magenta",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
            Switch(
                checked = photoHl.enabled,
                onCheckedChange = { v ->
                    onUpdateSettings { it.copy(photoHighlightRecon = it.photoHighlightRecon.copy(enabled = v)) }
                },
                modifier = Modifier.testTag("switch_photo_hl_coloropp"),
                colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = LeicaRed)
            )
        }

        if (photoHl.enabled) {
            GradingSlider(
                title = "Highlight Threshold",
                valueText = "${"%.2f".format(photoHl.highlightThreshold)}",
                value = photoHl.highlightThreshold,
                range = 0.65f..0.99f
            ) { v ->
                onUpdateSettings {
                    it.copy(photoHighlightRecon = it.photoHighlightRecon.copy(highlightThreshold = v))
                }
            }

            GradingSlider(
                title = "Highlight Compression",
                valueText = "${(photoHl.highlightCompression * 100).roundToInt()}%",
                value = photoHl.highlightCompression,
                range = 0.0f..1.0f
            ) { v ->
                onUpdateSettings {
                    it.copy(photoHighlightRecon = it.photoHighlightRecon.copy(highlightCompression = v))
                }
            }
        }

        HorizontalDivider(color = BorderHairline)

        // 5B. Non-RAW Video — Color Propagation
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Vídeo (não-RAW) — Color Propagation",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Propagação cromática 8-direções em GPU (DirectLog, Log e HDR Vídeo; não afeta RAW Vídeo)",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Switch(
                checked = videoHl.enabled,
                onCheckedChange = { v ->
                    onUpdateSettings { it.copy(videoHighlightRecon = it.videoHighlightRecon.copy(enabled = v)) }
                },
                modifier = Modifier.testTag("switch_video_hl_color_prop"),
                colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = TelemetryCyan)
            )
        }

        if (videoHl.enabled) {
            GradingSlider(
                title = "Threshold (Color Propagation)",
                valueText = "${"%.2f".format(videoHl.threshold)}",
                value = videoHl.threshold,
                range = 0.70f..0.99f
            ) { v ->
                onUpdateSettings {
                    it.copy(videoHighlightRecon = it.videoHighlightRecon.copy(threshold = v))
                }
            }

            GradingSlider(
                title = "Intensidade (Color Propagation)",
                valueText = "${(videoHl.strength * 100).roundToInt()}%",
                value = videoHl.strength,
                range = 0.0f..1.0f
            ) { v ->
                onUpdateSettings {
                    it.copy(videoHighlightRecon = it.videoHighlightRecon.copy(strength = v))
                }
            }
        }
    }
}
