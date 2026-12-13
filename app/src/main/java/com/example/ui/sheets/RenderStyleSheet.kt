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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import com.example.model.CameraUiState
import com.example.model.LogTransferCurve
import com.example.model.NoiseReductionPreset
import com.example.model.RenderStylePreset
import com.example.model.TonemappingMode
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CarbonCard
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun RenderStyleSheetContent(
    state: CameraUiState,
    onSelectRenderPreset: (RenderStylePreset) -> Unit,
    onUpdateRenderStyle: ((RenderStylePreset) -> RenderStylePreset) -> Unit,
    onSelectTonemap: (TonemappingMode) -> Unit,
    onSelectLogCurve: (LogTransferCurve) -> Unit,
    onSelectNoisePreset: (NoiseReductionPreset) -> Unit,
    onSetWhiteBalance: (Int, Int) -> Unit,
    onImportLutClick: () -> Unit,
    onClearLutClick: () -> Unit,
    onClose: () -> Unit
) {
    val style = state.activeRenderStyle

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Cor, Curvas Log, LUT 3D & Tonemapping",
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary
            )
            Text(
                text = "Processamento GPU OpenGL ES 3.0 em tempo real (DirectLog / Log Video / Visor)",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }

        // Render Style Presets from Xiaomi 17 Ultra JSON (Neutral, t1 AGX, 4ev ACES)
        item {
            SectionLabel("Presets de Renderização (MotionCam / Leitz)")
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.renderPresets, key = { it.key }) { preset ->
                    val selected = preset.key == style.key
                    SelectablePill(
                        label = "${preset.presetName} (${preset.tonemappingMode.id})",
                        selected = selected,
                        testTag = "render_preset_${preset.presetName}",
                        onClick = { onSelectRenderPreset(preset) }
                    )
                }
            }
        }

        // Log Transfer Curves
        item {
            SectionLabel("Curva de Transferência Log / Espaço de Cor")
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(LogTransferCurve.entries) { curve ->
                    SelectablePill(
                        label = curve.label,
                        selected = curve == state.selectedLogCurve,
                        testTag = "log_curve_${curve.id.lowercase()}",
                        onClick = { onSelectLogCurve(curve) }
                    )
                }
            }
        }

        // Tonemapping Operator (OFF / AGX / ACES)
        item {
            SectionLabel("Operador de Tonemapping")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TonemappingMode.entries.forEach { tm ->
                    SelectablePill(
                        label = tm.label,
                        selected = style.tonemappingMode == tm,
                        testTag = "tonemap_${tm.id.lowercase()}",
                        onClick = { onSelectTonemap(tm) }
                    )
                }
            }
        }

        // 3D LUT (.cube) Loader
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(1.dp, BorderActive, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.customLut?.let { "LUT 3D: ${it.name} (${it.size}³)" } ?: "Nenhuma LUT 3D (.cube) ativa",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (state.customLut != null) AmberGold else TextPrimary
                    )
                    Text(
                        text = "Carregue perfis Leica / Fujifilm / Cinema .cube em tempo real",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                if (state.customLut != null) {
                    IconButton(onClick = onClearLutClick) {
                        Icon(Icons.Outlined.Close, contentDescription = "Remover LUT", tint = LeicaRed)
                    }
                }
                OutlinedButton(
                    onClick = onImportLutClick,
                    modifier = Modifier.testTag("btn_import_cube_lut")
                ) {
                    Icon(Icons.Outlined.FileOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(".cube")
                }
            }
        }

        // White Balance Kelvin + Tint
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(1.dp, BorderHairline, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SectionLabel("Balanço de Branco Manual")
                GradingSlider("Temperatura", "${state.manualWbKelvin}K", state.manualWbKelvin.toFloat(), 2500f..9000f) {
                    onSetWhiteBalance(it.toInt(), state.manualWbTint)
                }
                GradingSlider("Matiz (Tint)", "${state.manualWbTint}", state.manualWbTint.toFloat(), -60f..60f) {
                    onSetWhiteBalance(state.manualWbKelvin, it.toInt())
                }
            }
        }

        // Fine GPU Color Grading Sliders
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(1.dp, BorderHairline, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SectionLabel("Ajustes Finos de Renderização GPU")
                GradingSlider("Ganho EV", "${"%.2f".format(style.gain)} EV", style.gain, -3f..4.5f) { v ->
                    onUpdateRenderStyle { it.copy(gain = v) }
                }
                GradingSlider("Contraste", "${"%.2f".format(style.contrast)}", style.contrast, -1f..2f) { v ->
                    onUpdateRenderStyle { it.copy(contrast = v) }
                }
                GradingSlider("Altas Luzes", "${"%.2f".format(style.highlights)}", style.highlights, -1.5f..1.5f) { v ->
                    onUpdateRenderStyle { it.copy(highlights = v) }
                }
                GradingSlider("Sombras", "${"%.2f".format(style.shadows)}", style.shadows, -1.5f..1.5f) { v ->
                    onUpdateRenderStyle { it.copy(shadows = v) }
                }
                GradingSlider("Saturação", "${"%.2f".format(style.saturation)}", style.saturation, -1f..1.5f) { v ->
                    onUpdateRenderStyle { it.copy(saturation = v) }
                }
                GradingSlider("Nitidez Óptica", "${"%.2f".format(style.sharpness)}", style.sharpness, 0.5f..2.5f) { v ->
                    onUpdateRenderStyle { it.copy(sharpness = v) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Reconstrução de Altas Luzes (DCG)", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    Switch(
                        checked = style.highlightReconstruction,
                        onCheckedChange = { c -> onUpdateRenderStyle { it.copy(highlightReconstruction = c) } },
                        colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = LeicaRed)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Manter Vinheta Natural Leica", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    Switch(
                        checked = style.keepVignetting,
                        onCheckedChange = { c -> onUpdateRenderStyle { it.copy(keepVignetting = c) } },
                        colors = SwitchDefaults.colors(checkedThumbColor = TextPrimary, checkedTrackColor = LeicaRed)
                    )
                }
            }
        }

        // Noise Reduction Preset (cr from Xiaomi 17 Ultra JSON)
        item {
            SectionLabel("Redução de Ruído (Chroma / Temporal)")
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.noisePresets, key = { it.key }) { nr ->
                    SelectablePill(
                        label = "${nr.presetName} (C:${nr.chromaNoiseReduction} T:${nr.temporalNoiseReduction}f)",
                        selected = nr.key == state.activeNoisePreset.key,
                        testTag = "nr_preset_${nr.presetName}",
                        onClick = { onSelectNoisePreset(nr) }
                    )
                }
            }
        }

        item {
            HorizontalDivider(color = BorderHairline)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ElevatedSlate)
            ) {
                Text("Concluir", color = TextPrimary)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = AmberGold,
        fontWeight = FontWeight.Bold
    )
}

@Composable
internal fun SelectablePill(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .testTag(testTag)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) LeicaRed.copy(alpha = 0.25f) else ElevatedSlate)
            .border(1.dp, if (selected) LeicaRed else BorderHairline, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) TextPrimary else TextSecondary
        )
    }
}

@Composable
internal fun GradingSlider(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = TelemetryCyan)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = LeicaRed, activeTrackColor = LeicaRed)
        )
    }
}
