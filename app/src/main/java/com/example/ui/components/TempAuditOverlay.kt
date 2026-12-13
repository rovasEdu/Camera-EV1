package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.diagnostics.TempAuditPhase
import com.example.diagnostics.TempAuditUiState
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.MachinedSurface
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WarningOrange

/**
 * TEMPORARY investigative HUD overlay for the automatic post-root LOFIC+DCG 16-bit audit.
 */
@Composable
fun TempAuditOverlay(
    audit: TempAuditUiState,
    onStartNow: () -> Unit,
    onCancel: () -> Unit,
    onRerun: () -> Unit,
    onToggleViewer: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (audit.phase == TempAuditPhase.IDLE || audit.isDismissed) return

    val context = LocalContext.current

    if (audit.isViewerExpanded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianBlack.copy(alpha = 0.96f))
                .padding(14.dp)
                .testTag("temp_audit_log_viewer")
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.BugReport,
                            contentDescription = "Auditoria LOFIC DCG",
                            tint = WarningOrange,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "LOG INVESTIGATIVO LOFIC+DCG",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(
                            onClick = { copyTextToClipboard(context, audit.fullReportText) },
                            modifier = Modifier.testTag("audit_copy_button")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copiar log", tint = TelemetryCyan)
                        }
                        IconButton(
                            onClick = { shareReportText(context, audit.fullReportText) },
                            modifier = Modifier.testTag("audit_share_button")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Compartilhar log", tint = TelemetryCyan)
                        }
                        IconButton(
                            onClick = onToggleViewer,
                            modifier = Modifier.testTag("audit_close_viewer_button")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Fechar visualizador", tint = TextPrimary)
                        }
                    }
                }

                audit.publicDownloadPath?.let { dl ->
                    Text(
                        text = "Arquivo salvo: $dl",
                        style = MaterialTheme.typography.labelSmall,
                        color = RootEmerald,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val vScroll = rememberScrollState()
                val hScroll = rememberScrollState()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0A0D10))
                        .border(1.dp, BorderHairline, RoundedCornerShape(8.dp))
                        .padding(10.dp)
                        .verticalScroll(vScroll)
                        .horizontalScroll(hScroll)
                ) {
                    Text(
                        text = audit.fullReportText.ifBlank { audit.recentLogLines.joinToString("\n") },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = Color(0xFFD5E1EA)
                    )
                }
            }
        }
        return
    }

    val accentColor = when (audit.phase) {
        TempAuditPhase.COUNTDOWN -> WarningOrange
        TempAuditPhase.RUNNING -> TelemetryCyan
        TempAuditPhase.COMPLETED -> if (audit.trueHighBitCount > 0) RootEmerald else WarningOrange
        TempAuditPhase.CANCELLED -> TextSecondary
        TempAuditPhase.ERROR -> LeicaRed
        TempAuditPhase.IDLE -> BorderHairline
    }

    Column(
        modifier = modifier
            .widthIn(max = 460.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MachinedSurface.copy(alpha = 0.94f))
            .border(1.dp, accentColor.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .testTag("temp_audit_hud"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.BugReport,
                    contentDescription = "Auditoria temporária",
                    tint = accentColor,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = when (audit.phase) {
                        TempAuditPhase.COUNTDOWN -> "AUTO-LOG LOFIC+DCG (ROOT OK) EM ${audit.countdownSec}s"
                        TempAuditPhase.RUNNING -> "AUDITANDO LOFIC+DCG (${audit.completedSteps}/${audit.totalSteps})"
                        TempAuditPhase.COMPLETED -> "AUDITORIA CONCLUÍDA • ${audit.trueHighBitCount} >10b"
                        TempAuditPhase.CANCELLED -> "AUDITORIA CANCELADA"
                        TempAuditPhase.ERROR -> "ERRO NA AUDITORIA"
                        TempAuditPhase.IDLE -> ""
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (audit.phase != TempAuditPhase.RUNNING) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onDismiss() }
                        .testTag("audit_dismiss_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Ocultar", tint = TextSecondary, modifier = Modifier.size(16.dp))
                }
            }
        }

        if (audit.phase == TempAuditPhase.RUNNING) {
            val progress = if (audit.totalSteps > 0) {
                (audit.completedSteps.toFloat() / audit.totalSteps.toFloat()).coerceIn(0f, 1f)
            } else 0f
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = TelemetryCyan,
                trackColor = ObsidianBlack
            )
            Text(
                text = audit.currentLabel,
                style = MaterialTheme.typography.labelSmall,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = "OK:${audit.okCount}  >10b:${audit.trueHighBitCount}  Mismatch:${audit.mismatchCount}  Falhas:${audit.failCount}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                fontFamily = FontFamily.Monospace
            )
        } else if (audit.phase == TempAuditPhase.COMPLETED || audit.phase == TempAuditPhase.ERROR) {
            Text(
                text = "OK:${audit.okCount} • >10b:${audit.trueHighBitCount} • Mismatch:${audit.mismatchCount} • Falhas:${audit.failCount}",
                style = MaterialTheme.typography.labelSmall,
                color = TextPrimary,
                fontFamily = FontFamily.Monospace
            )
            val savedPath = audit.publicDownloadPath ?: audit.savedReportPath
            if (!savedPath.isNullOrBlank()) {
                Text(
                    text = "Salvo: $savedPath",
                    style = MaterialTheme.typography.labelSmall,
                    color = RootEmerald,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (audit.phase == TempAuditPhase.RUNNING && audit.recentLogLines.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 54.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(ObsidianBlack.copy(alpha = 0.85f))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(
                    text = audit.recentLogLines.takeLast(3).joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    color = TextSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (audit.phase) {
                TempAuditPhase.COUNTDOWN -> {
                    AuditPillButton(
                        label = "Iniciar Agora",
                        icon = Icons.Default.PlayArrow,
                        tint = TelemetryCyan,
                        tag = "audit_start_now_button",
                        onClick = onStartNow
                    )
                    AuditPillButton(
                        label = "Cancelar",
                        icon = Icons.Default.Close,
                        tint = LeicaRed,
                        tag = "audit_cancel_countdown_button",
                        onClick = onCancel
                    )
                }
                TempAuditPhase.RUNNING -> {
                    AuditPillButton(
                        label = "Parar",
                        icon = Icons.Default.Stop,
                        tint = LeicaRed,
                        tag = "audit_stop_button",
                        onClick = onCancel
                    )
                }
                TempAuditPhase.COMPLETED, TempAuditPhase.CANCELLED, TempAuditPhase.ERROR -> {
                    AuditPillButton(
                        label = "Ver Log",
                        icon = Icons.Default.Description,
                        tint = TelemetryCyan,
                        tag = "audit_open_log_button",
                        onClick = onToggleViewer
                    )
                    if (audit.fullReportText.isNotBlank()) {
                        AuditPillButton(
                            label = "Compartilhar",
                            icon = Icons.Default.Share,
                            tint = RootEmerald,
                            tag = "audit_quick_share_button",
                            onClick = { shareReportText(context, audit.fullReportText) }
                        )
                    }
                    AuditPillButton(
                        label = "Re-executar",
                        icon = Icons.Default.Refresh,
                        tint = WarningOrange,
                        tag = "audit_rerun_button",
                        onClick = onRerun
                    )
                }
                TempAuditPhase.IDLE -> Unit
            }
        }
    }
}

@Composable
private fun AuditPillButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    tag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ObsidianBlack.copy(alpha = 0.85f))
            .border(1.dp, tint.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 6.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextPrimary,
            fontWeight = FontWeight.SemiBold
        )
    }
}

private fun copyTextToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("Photon17 LOFIC DCG Audit", text))
}

private fun shareReportText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Photon Leitz — Log Investigativo LOFIC+DCG 16-bit")
        putExtra(Intent.EXTRA_TEXT, text.take(180_000))
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(Intent.createChooser(send, "Compartilhar Log LOFIC+DCG").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
