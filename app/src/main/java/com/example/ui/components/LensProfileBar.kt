package com.example.ui.components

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.LensProfile
import com.example.ui.theme.AmberGold
import com.example.ui.theme.AmberGoldDim
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.HudPillBackground
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun LensProfileBar(
    profiles: List<LensProfile>,
    activeProfile: LensProfile?,
    onSelectProfile: (LensProfile) -> Unit,
    modifier: Modifier = Modifier
) {
    if (profiles.isEmpty()) return

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(profiles, key = { it.profileId }) { profile ->
            val isSelected = profile.profileId == activeProfile?.profileId
            val accentColor = when {
                isSelected -> LeicaRed
                profile.isDcgLofic -> AmberGold
                profile.isIsz -> TelemetryCyan
                else -> BorderHairline
            }
            val bgColor = when {
                isSelected -> LeicaRed.copy(alpha = 0.24f)
                profile.isDcgLofic -> AmberGoldDim.copy(alpha = 0.25f)
                else -> HudPillBackground
            }

            Box(
                modifier = Modifier
                    .testTag("lens_pill_${profile.focalLengthMm}_${profile.profileId.take(6)}")
                    .clip(RoundedCornerShape(10.dp))
                    .background(bgColor)
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) LeicaRed else accentColor.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(10.dp)
                    )
                    .clickable { onSelectProfile(profile) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (profile.isFront) "F ${profile.focalLengthMm}mm" else "${profile.focalLengthMm}mm",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                        )
                        if (profile.frameRate >= 60) {
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "60",
                                style = MaterialTheme.typography.labelSmall,
                                color = LeicaRed,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Text(
                        text = when {
                            profile.isDcgLofic -> "DCG ${profile.bitDepthLabel}"
                            profile.isIsz -> "ISZ ${profile.bitDepthLabel}"
                            else -> "STD ${profile.bitDepthLabel}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            isSelected -> TextPrimary
                            profile.isDcgLofic -> AmberGold
                            profile.isIsz -> TelemetryCyan
                            else -> TextSecondary
                        }
                    )
                }
            }
        }
    }
}
