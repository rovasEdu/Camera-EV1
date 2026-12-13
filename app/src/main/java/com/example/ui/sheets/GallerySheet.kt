package com.example.ui.sheets

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.model.CameraUiState
import com.example.model.CapturedMediaItem
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CarbonCard
import com.example.ui.theme.ElevatedSlate
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed interface DecodedPreviewState {
    data object Loading : DecodedPreviewState
    data class Ready(val bitmap: Bitmap, val sequenceFrameCount: Int = 0) : DecodedPreviewState
    data class Unsupported(val reason: String, val sequenceFrameCount: Int = 0) : DecodedPreviewState
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GallerySheetContent(
    state: CameraUiState,
    onDeleteItem: (CapturedMediaItem) -> Unit,
    onClose: () -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("dd/MM HH:mm:ss", Locale("pt", "BR")) }
    var selectedItemId by remember { mutableStateOf<String?>(null) }
    val selectedItem = remember(state.galleryItems, selectedItemId) {
        state.galleryItems.firstOrNull { it.id == selectedItemId }
    }

    BackHandler(enabled = selectedItem != null) {
        selectedItemId = null
    }

    if (selectedItem != null) {
        GalleryMediaViewer(
            item = selectedItem,
            dateFmt = dateFmt,
            onBackToList = { selectedItemId = null },
            onDelete = {
                onDeleteItem(selectedItem)
                selectedItemId = null
            }
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "Capturas Recentes & Inspeção RAW",
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary
            )
            Text(
                text = "Salvas em DCIM/PhotonLeitz • Espaço livre: ${"%.1f".format(state.telemetry.freeStorageGb)} GB",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }

        if (state.galleryItems.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(CarbonCard)
                        .border(1.dp, BorderHairline, RoundedCornerShape(14.dp))
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoCamera,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = "Nenhuma captura RAW ou DirectLog ainda",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    Text(
                        text = "Dispare uma Foto RAW 50/200MP ou grave um vídeo Open Gate / 8K30 para inspecionar metadados aqui.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        } else {
            items(state.galleryItems, key = { it.id }) { item ->
                val isVideo = item.isVideo ||
                    item.formatBadge.contains("MCRAW") ||
                    item.formatBadge.contains("MP4") ||
                    item.formatBadge.contains("SEQ") ||
                    item.formatBadge.contains("8K") ||
                    item.formatBadge.contains("OPEN GATE")
                val sizeMb = item.sizeBytes / (1024f * 1024f)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("gallery_item_${item.displayName}")
                        .clip(RoundedCornerShape(12.dp))
                        .background(CarbonCard)
                        .border(1.dp, BorderHairline, RoundedCornerShape(12.dp))
                        .clickable { selectedItemId = item.id }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isVideo) LeicaRed.copy(alpha = 0.2f) else AmberGold.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isVideo) Icons.Outlined.Videocam else Icons.Outlined.PhotoCamera,
                            contentDescription = if (isVideo) "Abrir vídeo" else "Abrir foto",
                            tint = if (isVideo) LeicaRed else AmberGold
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SpecBadge(
                                text = item.bitDepthPerChannelLabel,
                                fg = if (item.colorBitDepthPerChannel >= 12) AmberGold else TelemetryCyan,
                                bg = if (item.colorBitDepthPerChannel >= 12) AmberGold.copy(alpha = 0.16f) else TelemetryCyan.copy(alpha = 0.16f)
                            )
                            SpecBadge(
                                text = if (item.hasLofic) "LOFIC: Sim" else "LOFIC: Não",
                                fg = if (item.hasLofic) RootEmerald else TextMuted,
                                bg = if (item.hasLofic) RootEmerald.copy(alpha = 0.16f) else ElevatedSlate
                            )
                            SpecBadge(
                                text = if (item.hasDcg) "DCG: Sim" else "DCG: Não",
                                fg = if (item.hasDcg) AmberGold else TextMuted,
                                bg = if (item.hasDcg) AmberGold.copy(alpha = 0.16f) else ElevatedSlate
                            )
                            SpecBadge(
                                text = item.formatBadge,
                                fg = TextPrimary,
                                bg = ElevatedSlate
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(item.resolution, style = MaterialTheme.typography.labelSmall, color = TelemetryCyan)
                            Text("${"%.2f".format(sizeMb)} MB", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                            Text(dateFmt.format(Date(item.timestampMs)), style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        }
                    }

                    IconButton(
                        onClick = { onDeleteItem(item) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("delete_${item.displayName}")
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Excluir arquivo", tint = TextSecondary)
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = onClose,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("btn_gallery_close"),
                colors = ButtonDefaults.buttonColors(containerColor = ElevatedSlate)
            ) {
                Text("Fechar", color = TextPrimary)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GalleryMediaViewer(
    item: CapturedMediaItem,
    dateFmt: SimpleDateFormat,
    onBackToList: () -> Unit,
    onDelete: () -> Unit
) {
    val file = remember(item.uri) { item.uri.path?.let(::File) }
    val lowerName = remember(item.displayName) { item.displayName.lowercase(Locale.US) }
    val isPlayableVideo = remember(lowerName, item.mimeType) {
        lowerName.endsWith(".mp4") ||
            lowerName.endsWith(".mov") ||
            lowerName.endsWith(".mkv") ||
            lowerName.endsWith(".3gp") ||
            item.mimeType.startsWith("video/mp4")
    }
    val isMcraw = remember(lowerName) { lowerName.endsWith(".mcraw") }
    val sizeMb = item.sizeBytes / (1024f * 1024f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Top navigation bar with return-to-list action
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = onBackToList,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(ElevatedSlate)
                    .testTag("btn_gallery_back_to_list")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Voltar para a lista de capturas",
                    tint = TextPrimary
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${item.formatBadge} • ${item.bitDepthPerChannelLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberGold
                )
            }

            IconButton(
                onClick = onDelete,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("btn_viewer_delete")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = "Excluir captura",
                    tint = LeicaRed
                )
            }
        }

        // Media preview / video player container
        when {
            isPlayableVideo -> VideoPreviewPlayer(uri = item.uri)
            isMcraw -> McrawContainerPreview(item = item, sizeMb = sizeMb)
            else -> PhotoPreviewViewer(file = file, displayName = item.displayName)
        }

        // Color bit-depth, LOFIC & DCG highlight strip
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SpecBadge(
                text = "Cor: ${item.bitDepthPerChannelLabel}",
                fg = if (item.colorBitDepthPerChannel >= 12) AmberGold else TelemetryCyan,
                bg = if (item.colorBitDepthPerChannel >= 12) AmberGold.copy(alpha = 0.18f) else TelemetryCyan.copy(alpha = 0.18f)
            )
            SpecBadge(
                text = if (item.hasLofic) "LOFIC: Ativo" else "LOFIC: Não",
                fg = if (item.hasLofic) RootEmerald else TextMuted,
                bg = if (item.hasLofic) RootEmerald.copy(alpha = 0.18f) else ElevatedSlate
            )
            SpecBadge(
                text = if (item.hasDcg) "DCG: Ativo" else "DCG: Não",
                fg = if (item.hasDcg) AmberGold else TextMuted,
                bg = if (item.hasDcg) AmberGold.copy(alpha = 0.18f) else ElevatedSlate
            )
        }

        // Detailed technical metadata card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(CarbonCard)
                .border(1.dp, BorderHairline, RoundedCornerShape(12.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MetadataRow("Profundidade de Cor", "${item.colorBitDepthPerChannel} bits/canal (${item.bitDepthPerChannelLabel})", TelemetryCyan)
            MetadataRow("LOFIC (Hardware)", if (item.hasLofic) "Sim — Ativo" else "Não", if (item.hasLofic) RootEmerald else TextSecondary)
            MetadataRow("DCG (Dual Gain)", if (item.hasDcg) "Sim — Ativo" else "Não", if (item.hasDcg) AmberGold else TextSecondary)
            MetadataRow("Formato", item.formatBadge, TextPrimary)
            MetadataRow("Resolução", item.resolution, TextPrimary)
            MetadataRow("Lente", item.lensName, TextPrimary)
            MetadataRow("Tamanho", "${"%.2f".format(sizeMb)} MB", TextPrimary)
            MetadataRow("Data", dateFmt.format(Date(item.timestampMs)), TextSecondary)
        }

        // Bottom return-to-list CTA
        Button(
            onClick = onBackToList,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("btn_viewer_return_list"),
            colors = ButtonDefaults.buttonColors(containerColor = ElevatedSlate)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = null,
                tint = TextPrimary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text("Voltar para a lista", color = TextPrimary)
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun PhotoPreviewViewer(
    file: File?,
    displayName: String
) {
    val previewState by produceState<DecodedPreviewState>(
        initialValue = DecodedPreviewState.Loading,
        key1 = file?.absolutePath
    ) {
        value = withContext(Dispatchers.IO) {
            decodeMediaPreview(file)
        }
    }

    var scale by remember(file?.absolutePath) { mutableFloatStateOf(1f) }
    var offset by remember(file?.absolutePath) { mutableStateOf(Offset.Zero) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 260.dp, max = 400.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianBlack)
            .border(1.dp, BorderHairline, RoundedCornerShape(14.dp))
            .clipToBounds()
            .testTag("gallery_photo_viewer"),
        contentAlignment = Alignment.Center
    ) {
        when (val state = previewState) {
            DecodedPreviewState.Loading -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    CircularProgressIndicator(color = AmberGold, strokeWidth = 2.dp)
                    Text("Decodificando imagem...", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
            }

            is DecodedPreviewState.Ready -> {
                Image(
                    bitmap = state.bitmap.asImageBitmap(),
                    contentDescription = displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val newScale = (scale * zoom).coerceIn(1f, 5f)
                                scale = newScale
                                offset = if (newScale > 1.01f) {
                                    Offset(offset.x + pan.x, offset.y + pan.y)
                                } else {
                                    Offset.Zero
                                }
                            }
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )

                if (state.sequenceFrameCount > 0) {
                    SpecBadge(
                        text = "Frame 1 / ${state.sequenceFrameCount} DNGs",
                        fg = AmberGold,
                        bg = ObsidianBlack.copy(alpha = 0.78f),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                    )
                }

                if (scale > 1.05f) {
                    IconButton(
                        onClick = {
                            scale = 1f
                            offset = Offset.Zero
                        },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(ObsidianBlack.copy(alpha = 0.75f))
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ZoomOutMap,
                            contentDescription = "Redefinir zoom",
                            tint = TextPrimary
                        )
                    }
                }
            }

            is DecodedPreviewState.Unsupported -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BrokenImage,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = state.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoPreviewPlayer(uri: Uri) {
    var videoViewRef by remember { mutableStateOf<VideoView?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var durationMs by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableIntStateOf(0) }
    var playbackError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(videoViewRef, isPlaying) {
        while (isPlaying) {
            val vv = videoViewRef
            if (vv != null && vv.isPlaying) {
                positionMs = vv.currentPosition.coerceAtLeast(0)
                if (vv.duration > 0) durationMs = vv.duration
            }
            delay(200L)
        }
    }

    DisposableEffect(uri) {
        onDispose {
            runCatching { videoViewRef?.stopPlayback() }
            videoViewRef = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianBlack)
            .border(1.dp, BorderHairline, RoundedCornerShape(14.dp))
            .testTag("gallery_video_player")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .background(ObsidianBlack),
            contentAlignment = Alignment.Center
        ) {
            if (playbackError != null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(20.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Movie,
                        contentDescription = null,
                        tint = LeicaRed,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = playbackError ?: "Erro ao reproduzir vídeo",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        val container = FrameLayout(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                        val videoView = VideoView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                Gravity.CENTER
                            )
                            setOnPreparedListener { mp ->
                                durationMs = mp.duration.coerceAtLeast(0)
                                mp.isLooping = false
                                start()
                                isPlaying = true
                            }
                            setOnCompletionListener {
                                isPlaying = false
                                positionMs = durationMs
                            }
                            setOnErrorListener { _, what, extra ->
                                isPlaying = false
                                playbackError = "Não foi possível reproduzir este codec/vídeo (código $what/$extra)."
                                true
                            }
                            setVideoURI(uri)
                        }
                        videoViewRef = videoView
                        container.addView(videoView)
                        container
                    },
                    update = { container ->
                        val vv = container.getChildAt(0) as? VideoView
                        if (vv != null && videoViewRef != vv) {
                            videoViewRef = vv
                        }
                    }
                )
            }
        }

        // Integrated Leica-styled playback controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CarbonCard)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(
                onClick = {
                    val vv = videoViewRef ?: return@IconButton
                    if (vv.isPlaying) {
                        vv.pause()
                        isPlaying = false
                    } else {
                        if (durationMs > 0 && positionMs >= durationMs - 250) {
                            vv.seekTo(0)
                            positionMs = 0
                        }
                        vv.start()
                        isPlaying = true
                    }
                },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("btn_video_play_pause")
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = if (isPlaying) "Pausar vídeo" else "Reproduzir vídeo",
                    tint = TextPrimary
                )
            }

            IconButton(
                onClick = {
                    val vv = videoViewRef ?: return@IconButton
                    vv.seekTo(0)
                    positionMs = 0
                    vv.start()
                    isPlaying = true
                },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("btn_video_replay")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Replay,
                    contentDescription = "Reiniciar vídeo",
                    tint = TextSecondary
                )
            }

            Slider(
                value = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                onValueChange = { fraction ->
                    val target = (fraction * durationMs).toInt()
                    positionMs = target
                    videoViewRef?.seekTo(target)
                },
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = LeicaRed,
                    activeTrackColor = LeicaRed,
                    inactiveTrackColor = ElevatedSlate
                )
            )

            Text(
                text = "${formatShortDuration(positionMs)} / ${formatShortDuration(durationMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                modifier = Modifier.padding(end = 6.dp)
            )
        }
    }
}

@Composable
private fun McrawContainerPreview(
    item: CapturedMediaItem,
    sizeMb: Float
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianBlack)
            .border(1.dp, BorderHairline, RoundedCornerShape(14.dp))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Outlined.Movie,
            contentDescription = "Contêiner RAW Cinema MCRAW",
            tint = LeicaRed,
            modifier = Modifier.size(44.dp)
        )
        Text(
            text = "Contêiner RAW Cinema (.mcraw)",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "${item.bitDepthPerChannelLabel} • ${item.resolution} • ${"%.2f".format(sizeMb)} MB",
            style = MaterialTheme.typography.bodySmall,
            color = AmberGold
        )
        Text(
            text = "Arquivo RAW sem demosaic em DCIM/PhotonLeitz pronto para exportação/revelação.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )
    }
}

@Composable
private fun SpecBadge(
    text: String,
    fg: Color,
    bg: Color,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = fg,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

@Composable
private fun MetadataRow(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = TextSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = valueColor,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun formatShortDuration(ms: Int): String {
    val totalSec = (ms.coerceAtLeast(0)) / 1000
    val mins = totalSec / 60
    val secs = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun decodeMediaPreview(file: File?): DecodedPreviewState {
    if (file == null || !file.exists()) {
        return DecodedPreviewState.Unsupported("Arquivo não encontrado no armazenamento.")
    }

    var sequenceCount = 0
    val targetFile: File = if (file.isDirectory) {
        val frames = file.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".dng", true) || it.name.endsWith(".jpg", true)) }
            ?.sortedBy { it.name }
            .orEmpty()
        sequenceCount = frames.size
        frames.firstOrNull()
            ?: return DecodedPreviewState.Unsupported("Pasta de sequência vazia ($sequenceCount frames).")
    } else {
        file
    }

    val maxDim = 2048
    if (targetFile.extension.equals("jxl", ignoreCase = true)) {
        val decodedJxl = com.example.camera.JxlImageCodec.decodeJxlFile(targetFile, maxDim)
        if (decodedJxl != null) {
            return DecodedPreviewState.Ready(decodedJxl, sequenceFrameCount = sequenceCount)
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val decoded = runCatching {
            val source = ImageDecoder.createSource(targetFile)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                if (w > maxDim || h > maxDim) {
                    val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
                    decoder.setTargetSize(
                        (w * ratio).toInt().coerceAtLeast(1),
                        (h * ratio).toInt().coerceAtLeast(1)
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull()
        if (decoded != null) {
            return DecodedPreviewState.Ready(decoded, sequenceFrameCount = sequenceCount)
        }
    }

    // Fallback via BitmapFactory + EXIF orientation (API < 28 or non-standard DNG)
    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(targetFile.absolutePath, boundsOpts)
    var sampleSize = 1
    if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
        var w = boundsOpts.outWidth
        var h = boundsOpts.outHeight
        while (w > maxDim || h > maxDim) {
            sampleSize *= 2
            w /= 2
            h /= 2
        }
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val rawBitmap = runCatching {
        BitmapFactory.decodeFile(targetFile.absolutePath, decodeOpts)
    }.getOrNull()
        ?: return DecodedPreviewState.Unsupported(
            "Pré-visualização não suportada diretamente para ${targetFile.extension.uppercase(Locale.US)}."
        )

    val rotated = applyExifOrientation(targetFile.absolutePath, rawBitmap)
    return DecodedPreviewState.Ready(rotated, sequenceFrameCount = sequenceCount)
}

private fun applyExifOrientation(path: String, bitmap: Bitmap): Bitmap {
    val orientation = runCatching {
        ExifInterface(path).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
        else -> return bitmap
    }
    return runCatching {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.getOrDefault(bitmap)
}
