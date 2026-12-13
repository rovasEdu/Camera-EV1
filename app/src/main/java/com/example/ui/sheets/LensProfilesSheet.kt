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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.CameraUiState
import com.example.model.LensProfile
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
fun LensProfilesSheetContent(
    state: CameraUiState,
    onSelectProfile: (LensProfile) -> Unit,
    onUpdateBlackWhite: (Float, Float) -> Unit,
    onImportJsonClick: () -> Unit,
    onClose: () -> Unit
) {
    val active = state.activeProfile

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
                Column {
                    Text(
                        text = "Perfis de Sensor & Lentes",
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "Xiaomi 17 Ultra Leica Edition (2512BPNDAI) • ${state.profiles.size} perfis",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                OutlinedButton(
                    onClick = onImportJsonClick,
                    modifier = Modifier.testTag("btn_import_profile_json")
                ) {
                    Icon(Icons.Outlined.FileOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("JSON")
                }
            }
        }

        if (active != null) {
            item {
                val blackVal = active.blackWhiteLevels.customBlackLevel.firstOrNull() ?: 1024f
                val whiteVal = active.blackWhiteLevels.customWhiteLevel
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CarbonCard)
                        .border(1.dp, BorderActive, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Calibração Black/White Level — ${active.name}",
                        style = MaterialTheme.typography.titleSmall,
                        color = AmberGold
                    )
                    Text(
                        text = "Black Level: ${blackVal.toInt()}  |  White Level: ${whiteVal.toInt()} (${active.blackWhiteLevels.mode})",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextPrimary
                    )
                    Slider(
                        value = blackVal.coerceIn(0f, 2048f),
                        onValueChange = { onUpdateBlackWhite(it, whiteVal) },
                        valueRange = 0f..2048f,
                        colors = SliderDefaults.colors(thumbColor = LeicaRed, activeTrackColor = LeicaRed)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QuickLevelPresetChip("10-bit (64/1023)") { onUpdateBlackWhite(64f, 1023f) }
                        QuickLevelPresetChip("12-bit DSG (256/4095)") { onUpdateBlackWhite(256f, 4095f) }
                        QuickLevelPresetChip("14-bit DCG (1024/16383)") { onUpdateBlackWhite(1024f, 16383f) }
                    }
                }
            }
        }

        item {
            HorizontalDivider(color = BorderHairline)
        }

        items(state.profiles, key = { it.profileId }) { profile ->
            val selected = profile.profileId == active?.profileId
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sheet_profile_${profile.profileId.take(8)}")
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) LeicaRed.copy(alpha = 0.16f) else CarbonCard)
                    .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) LeicaRed else BorderHairline,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .clickable { onSelectProfile(profile) }
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                when {
                                    profile.isDcgLofic -> AmberGold.copy(alpha = 0.22f)
                                    profile.isIsz -> TelemetryCyan.copy(alpha = 0.2f)
                                    else -> ElevatedSlate
                                }
                            )
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = profile.sensorModeBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                profile.isDcgLofic -> AmberGold
                                profile.isIsz -> TelemetryCyan
                                else -> TextSecondary
                            }
                        )
                    }
                }

                Text(
                    text = buildString {
                        append("CamID: ${profile.cameraId} • ${profile.nativeSensorMp}MP Máx")
                        append(" • Open Gate 4:3")
                        if (profile.supports8k30) append(" • 8K@30")
                        append(" • ${profile.rawOutput.bits}-bit • ${profile.frameRate}fps")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )

                if (profile.vendorTags.isNotEmpty()) {
                    Text(
                        text = profile.vendorTags.joinToString(" | ") { "${it.keyName.substringAfterLast(".")}=${it.value}" },
                        style = MaterialTheme.typography.labelSmall,
                        color = TelemetryCyan.copy(alpha = 0.85f)
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(8.dp))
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
private fun QuickLevelPresetChip(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ElevatedSlate)
            .border(1.dp, BorderHairline, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
    }
}
