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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.hardware.DcgHardwareMode
import com.example.hardware.LoficHardwareStatus
import com.example.model.CameraUiState
import com.example.model.VendorTagOverride
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CarbonCard
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun RootControlSheetContent(
    state: CameraUiState,
    onReprobeRoot: () -> Unit,
    onApplyAuxWhitelist: () -> Unit,
    onInspectChiCdk: () -> Unit,
    onBindRingDevice: (String) -> Unit,
    onInspectAndWakeRing: () -> Unit,
    onStartAllRingSniffer: () -> Unit,
    onSetRingSensitivity: (Int) -> Unit,
    onAddVendorTag: (VendorTagOverride) -> Unit,
    onRemoveVendorTag: (String) -> Unit,
    onRunLoficAudit: () -> Unit,
    onClose: () -> Unit
) {
    val root = state.rootStatus
    val profile = state.activeProfile

    var newTagKey by remember { mutableStateOf("org.codeaurora.qcamera3.sensor_meta_data.current_mode") }
    var newTagVal by remember { mutableStateOf("4") }
    var newTagType by remember { mutableStateOf("i32[]") }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Root, HAL & Anel Físico Leitzphone",
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "Acesso de baixo nível ao sensor, evdev do anel e Vendor Tags Chi-CDK",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                IconButton(
                    onClick = onReprobeRoot,
                    modifier = Modifier.testTag("btn_reprobe_root")
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Reescanear Root", tint = TextPrimary)
                }
            }
        }

        // Hardware & Root Diagnostic Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(
                        1.dp,
                        if (root.isRootAvailable) RootEmerald.copy(alpha = 0.7f) else AmberGold.copy(alpha = 0.6f),
                        RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (root.isRootAvailable) "ROOT (SU) ATIVO • UID 0" else "SEM ACESSO ROOT (FALLBACK)",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (root.isRootAvailable) RootEmerald else AmberGold,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "SELinux: ${root.selinuxMode}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
                Text(
                    text = "Hardware: ${root.manufacturer} ${root.deviceModel}" +
                        if (root.isXiaomi17Ultra) " (Leitzphone / 17 Ultra ✓)" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextPrimary
                )
                Text(
                    text = "Câmeras Camera2 detectadas: ${state.telemetry.availableCameraIds.joinToString(", ").ifBlank { "verificando..." }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TelemetryCyan
                )
                Text(
                    text = "Último evento do Anel: ${root.lastRingEventSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberGold
                )

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onApplyAuxWhitelist,
                        modifier = Modifier.weight(1f).testTag("btn_apply_aux_whitelist"),
                        colors = ButtonDefaults.buttonColors(containerColor = LeicaRed)
                    ) {
                        Text("Liberar HAL Auxiliar", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onInspectChiCdk,
                        modifier = Modifier.weight(1f).testTag("btn_inspect_chicdk")
                    ) {
                        Text("Ler Props Chi-CDK", style = MaterialTheme.typography.labelMedium)
                    }
                }
                OutlinedButton(
                    onClick = onRunLoficAudit,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("btn_run_lofic_audit")
                ) {
                    Text("Executar Auditoria LOFIC+DCG (Log Completo)", style = MaterialTheme.typography.labelMedium, color = TelemetryCyan)
                }
            }
        }

        // Real-Time /sys/class/camera/ Sensor State Monitor Card (Gain, LOFIC, DCG)
        item {
            val hw = state.sensorHardwareState
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("root_sensor_hw_monitor_card")
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(
                        1.dp,
                        if (hw.isSysfsAvailable) TelemetryCyan.copy(alpha = 0.65f) else BorderHairline,
                        RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionLabel("Monitor Hardware ${hw.watchedBasePath}")
                    Text(
                        text = when {
                            hw.isMonitoring && hw.isSysfsAvailable -> "LIVE"
                            hw.isMonitoring -> "ESCUTANDO"
                            else -> "INATIVO"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            hw.isMonitoring && hw.isSysfsAvailable -> RootEmerald
                            hw.isMonitoring -> AmberGold
                            else -> TextSecondary
                        },
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ElevatedSlate)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text("GANHO SENSOR", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        Text(
                            text = hw.formattedGain,
                            style = MaterialTheme.typography.labelLarge,
                            color = TelemetryCyan,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ElevatedSlate)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text("LOFIC", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        Text(
                            text = hw.loficStatus.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = when (hw.loficStatus) {
                                LoficHardwareStatus.ACTIVE -> AmberGold
                                LoficHardwareStatus.STANDBY -> TelemetryCyan
                                else -> TextSecondary
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(ElevatedSlate)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text("MODO DCG", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        Text(
                            text = hw.dcgMode.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = when (hw.dcgMode) {
                                DcgHardwareMode.DUAL_CONVERSION_LOFIC,
                                DcgHardwareMode.DUAL_CONVERSION_HIGH_LOW -> RootEmerald
                                DcgHardwareMode.HIGH_CONVERSION_GAIN,
                                DcgHardwareMode.LOW_CONVERSION_GAIN -> AmberGold
                                else -> TextSecondary
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                val detailParts = buildList {
                    hw.activeSensorName?.let { add("Sensor: $it") }
                    hw.analogGain?.let { add("AGain: ${"%.2f".format(it)}x") }
                    hw.digitalGain?.let { add("DGain: ${"%.2f".format(it)}x") }
                    hw.dcgGainRatio?.let { add("Ratio DCG: ${"%.1f".format(it)}x") }
                }
                if (detailParts.isNotEmpty()) {
                    Text(
                        text = detailParts.joinToString(" • "),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextPrimary
                    )
                } else if (!hw.lastError.isNullOrBlank()) {
                    Text(
                        text = hw.lastError,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
            }
        }

        // Physical Camera Ring Live Diagnostics, Unbuffered Binary Evdev, Wakeup & Multi-Node Sniffer
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CarbonCard)
                    .border(
                        1.dp,
                        if (root.hasReceivedRealRingEvent) RootEmerald else AmberGold.copy(alpha = 0.65f),
                        RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SectionLabel("Anel Físico Leica — Driver Binário Evdev + Sensor + Wakeup")
                Text(
                    text = "Lê pacotes binários brutos (EV_REL, EV_ABS Hall/Óptico, EV_MSC, EV_KEY) sem buffer de pipe + sensores vendor Android. Gire o anel físico após tocar em Detectar:",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onStartAllRingSniffer,
                        modifier = Modifier.weight(1f).testTag("btn_sniff_all_ring_events"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (root.isSnifferActive) AmberGold else LeicaRed
                        )
                    ) {
                        Text(
                            text = if (root.isSnifferActive) "Parar Scan (10s)..." else "Detectar Girando Anel",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextPrimary
                        )
                    }
                    OutlinedButton(
                        onClick = onInspectAndWakeRing,
                        modifier = Modifier.weight(1f).testTag("btn_wake_inspect_ring")
                    ) {
                        Text("Acordar MCU / event5", style = MaterialTheme.typography.labelMedium)
                    }
                }

                // Encoder Sensitivity Divisor (for 0.03mm Hi-Res Optical/Hall encoders — default ÷8)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "Sensibilidade do Anel (Divisor: ÷${root.ringSensitivityDivisor} — maior = mais suave):",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(listOf(2, 4, 8, 12, 16, 24, 32, 48)) { div ->
                            val sel = root.ringSensitivityDivisor == div
                            Box(
                                modifier = Modifier
                                    .testTag("ring_sensitivity_div_$div")
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (sel) LeicaRed else ElevatedSlate)
                                    .border(1.dp, if (sel) LeicaRed else BorderHairline, RoundedCornerShape(6.dp))
                                    .clickable { onSetRingSensitivity(div) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = "÷$div",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextPrimary,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }

                if (root.detectedVendorSensors.isNotEmpty()) {
                    Text(
                        text = "Sensores Vendor Detectados: ${root.detectedVendorSensors.joinToString(" • ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TelemetryCyan
                    )
                }

                if (root.rawRingEventLog.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(ElevatedSlate.copy(alpha = 0.7f))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Pacotes Brutos Recebidos Ao Vivo:",
                            style = MaterialTheme.typography.labelSmall,
                            color = RootEmerald,
                            fontWeight = FontWeight.Bold
                        )
                        root.rawRingEventLog.takeLast(6).forEach { pkt ->
                            Text(pkt, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                        }
                    }
                }
            }
        }

        // Physical Camera Ring /dev/input/event* Binder
        item {
            SectionLabel("Mapeamento Manual de Nó (/dev/input/event*)")
            Text(
                text = if (root.detectedInputDevices.isEmpty()) {
                    "Nenhum nó /dev/input listado — controles Pro virtuais (FOCO, ZOOM, ISO, VEL, EV, WB) seguem ativos."
                } else {
                    "Toque em um nó para executar wakeup sysfs e iniciar leitura binária direta:"
                },
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }

        items(root.detectedInputDevices, key = { it.path }) { node ->
            val bound = node.path == root.selectedRingDevicePath
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (bound) RootEmerald.copy(alpha = 0.16f) else CarbonCard)
                    .border(1.dp, if (bound) RootEmerald else BorderHairline, RoundedCornerShape(10.dp))
                    .clickable { onBindRingDevice(node.path) }
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(node.name, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    Text(node.path, style = MaterialTheme.typography.labelSmall, color = TelemetryCyan)
                }
                if (node.isLikelyCameraRing) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(AmberGold.copy(alpha = 0.2f))
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Text("ROTATIVO", style = MaterialTheme.typography.labelSmall, color = AmberGold)
                    }
                }
            }
        }

        // Active Profile Camera2 Vendor Tags Inspector & Injector
        if (profile != null) {
            item {
                HorizontalDivider(color = BorderHairline)
                Spacer(Modifier.height(4.dp))
                SectionLabel("Vendor Tags Ativos — ${profile.name} (OpMode ${profile.vendorOpMode})")
            }

            items(profile.vendorTags, key = { it.keyName }) { tag ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(CarbonCard)
                        .border(1.dp, BorderHairline, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tag.keyName, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                        Text(
                            text = "Valor: ${tag.value} (${tag.valueType})",
                            style = MaterialTheme.typography.labelMedium,
                            color = AmberGold
                        )
                    }
                    IconButton(onClick = { onRemoveVendorTag(tag.keyName) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Remover tag", tint = TextSecondary)
                    }
                }
            }

            // Custom Vendor Tag Adder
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
                    Text("Injetar Vendor Tag Customizado", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    OutlinedTextField(
                        value = newTagKey,
                        onValueChange = { newTagKey = it },
                        label = { Text("CaptureRequest.Key") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = newTagVal,
                            onValueChange = { newTagVal = it },
                            label = { Text("Valor") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = newTagType,
                            onValueChange = { newTagType = it },
                            label = { Text("Tipo (i32[] / float[])") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Button(
                        onClick = {
                            if (newTagKey.isNotBlank() && newTagVal.isNotBlank()) {
                                onAddVendorTag(VendorTagOverride(newTagKey.trim(), newTagVal.trim(), newTagType.trim()))
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("btn_inject_vendor_tag"),
                        colors = ButtonDefaults.buttonColors(containerColor = LeicaRed)
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Aplicar na Sessão Camera2")
                    }
                }
            }
        }

        // Diagnostic Console Output
        if (root.diagnosticLog.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ElevatedSlate.copy(alpha = 0.65f))
                        .border(1.dp, BorderHairline, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    SectionLabel("Log de Diagnóstico HAL / Root")
                    root.diagnosticLog.forEach { line ->
                        Text(line, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    }
                }
            }
        }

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
