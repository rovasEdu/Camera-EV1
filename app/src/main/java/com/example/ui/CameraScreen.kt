package com.example.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Camera
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.FilterVintage
import androidx.compose.material.icons.outlined.Grid3x3
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.ActiveSheet
import com.example.model.AspectRatioHelper
import com.example.model.CameraUiState
import com.example.model.CaptureMode
import com.example.model.PhotoAspectRatio
import com.example.model.PhotoResolutionOption
import com.example.model.VideoAspectRatio
import com.example.model.VideoResolutionPreset
import com.example.ui.components.BottomControlDeck
import com.example.ui.components.CaptureModeSelectorRow
import com.example.ui.components.ComputationalProgressHud
import com.example.ui.components.DebugTelemetryStrip
import com.example.ui.components.ElectronicLevelMeterOverlay
import com.example.ui.components.FloatingZoomTargetStrip
import com.example.ui.components.LensProfileBar
import com.example.ui.components.LiveRgbHistogramCard
import com.example.ui.components.ModeSpecificMiniRibbon
import com.example.ui.components.PanoramaLiveGuidanceOverlay
import com.example.ui.components.ProManualControlBar
import com.example.ui.components.QuickFormatAndHdrDrawerBar
import com.example.ui.components.RuleOfThirdsGridOverlay
import com.example.ui.components.StereoAudioVuMeter
import com.example.ui.components.TempAuditOverlay
import com.example.ui.components.VerticalCinemaControlRail
import com.example.ui.components.formatElapsedMs
import com.example.ui.sheets.CodecAndPipelineSheetContent
import com.example.ui.sheets.GallerySheetContent
import com.example.ui.sheets.LensProfilesSheetContent
import com.example.ui.sheets.RenderStyleSheetContent
import com.example.ui.sheets.RootControlSheetContent
import com.example.ui.theme.AmberGold
import com.example.ui.theme.BorderActive
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.HudGlassSurface
import com.example.ui.theme.HudPillBackground
import com.example.ui.theme.LeicaRed
import com.example.ui.theme.MachinedSurface
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.RootEmerald
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.viewmodel.CameraViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Semi-hidden collapsible drawers for a clean, uncluttered viewfinder in both landscape and portrait
    var showToolsDrawer by remember { mutableStateOf(false) }
    var showLensesDrawer by remember { mutableStateOf(false) }
    var showModesDrawer by remember { mutableStateOf(false) }
    var showResolutionDrawer by remember { mutableStateOf(false) }
    var showFormatDrawer by remember { mutableStateOf(false) }

    fun collapseAllDrawers() {
        showToolsDrawer = false
        showLensesDrawer = false
        showModesDrawer = false
        showResolutionDrawer = false
        showFormatDrawer = false
        viewModel.collapseVirtualTray()
    }

    // Track live display rotation (0/90/180/270) so OpenGL camera preview rotates smoothly in landscape!
    DisposableEffect(context) {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val syncRotation = {
            viewModel.onDisplayRotationChanged(context.currentDisplayRotationDegrees())
        }
        syncRotation()
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = syncRotation()
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) = syncRotation()
        }
        dm?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose {
            dm?.unregisterDisplayListener(listener)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val camOk = result[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val micOk = result[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionsUpdated(camOk, micOk)
    }

    val lutPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importCubeLut(uri)
    }

    val profileJsonPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importExternalProfiles(uri)
    }

    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration.orientation, configuration.screenWidthDp, configuration.screenHeightDp) {
        viewModel.onDisplayRotationChanged(context.currentDisplayRotationDegrees())
    }

    LaunchedEffect(Unit) {
        viewModel.onDisplayRotationChanged(context.currentDisplayRotationDegrees())
        val camOk = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionsUpdated(camOk, micOk)
        if (!camOk) {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBlack)
    ) {
        val isLandscape = maxWidth > maxHeight
        val rightRailInset = if (isLandscape) 82.dp else 0.dp

        // True Aspect-Ratio Viewfinder Framing:
        // RAW Photo / Astro / LongExp / Panorama always match exact sensor Open Gate (e.g. 4:3);
        // Photo & Video modes match the exact selected aspect ratio cleanly centered on ObsidianBlack matte.
        val targetPreviewAspect = AspectRatioHelper.resolvePreviewAspectForUi(
            captureMode = state.captureMode,
            photoAspect = state.selectedPhotoAspectRatio,
            videoAspect = state.selectedVideoAspectRatio,
            nativeSensorAspect = state.nativeSensorAspectRatio,
            isLandscapeUi = isLandscape
        ).coerceIn(0.35f, 3.0f)

        val availWidth = (maxWidth - rightRailInset).coerceAtLeast(160.dp)
        val availHeight = maxHeight.coerceAtLeast(160.dp)
        val availAspect = availWidth.value / availHeight.value
        val vfWidth = if (availAspect > targetPreviewAspect) availHeight * targetPreviewAspect else availWidth
        val vfHeight = if (availAspect > targetPreviewAspect) availHeight else availWidth / targetPreviewAspect

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(end = rightRailInset)
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { collapseAllDrawers() })
                },
            contentAlignment = Alignment.Center
        ) {
            if (state.hasCameraPermission) {
                Box(
                    modifier = Modifier
                        .size(width = vfWidth, height = vfHeight)
                        .testTag("true_aspect_viewfinder_frame")
                        .border(1.dp, BorderHairline.copy(alpha = 0.75f))
                ) {
                    GpuViewfinderSurface(
                        onSurfaceReady = { surface, w, h ->
                            viewModel.onDisplayRotationChanged(context.currentDisplayRotationDegrees())
                            viewModel.onSurfaceAvailable(surface, w, h)
                        },
                        onSurfaceSizeChanged = { w, h ->
                            viewModel.onDisplayRotationChanged(context.currentDisplayRotationDegrees())
                            viewModel.onSurfaceSizeChanged(w, h)
                        },
                        onSurfaceDestroyed = { viewModel.onSurfaceDestroyed() },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Optical Guides strictly aligned to the true framed image area
                    if (state.overlays.showGrid3x3) {
                        RuleOfThirdsGridOverlay(modifier = Modifier.fillMaxSize())
                    }
                    if (state.overlays.showLevelMeter) {
                        ElectronicLevelMeterOverlay(
                            rollDeg = state.telemetry.horizonRollDeg,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }
            } else {
                PermissionGateOverlay(
                    onRequestPermissions = {
                        permissionLauncher.launch(
                            arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                        )
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Top Ultra-Slim Leica Telemetry Bar + Semi-Hidden Resolution, Format/HDR, Tools & Mode Drawers
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(end = rightRailInset)
                .background(
                    Brush.verticalGradient(
                        listOf(ObsidianBlack.copy(alpha = 0.78f), Color.Transparent)
                    )
                )
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TopSlimHudRow(
                state = state,
                isLandscape = isLandscape,
                showResolutionDrawer = showResolutionDrawer,
                showFormatDrawer = showFormatDrawer,
                showToolsDrawer = showToolsDrawer,
                showModesDrawer = showModesDrawer,
                onOpenProfiles = { viewModel.openSheet(ActiveSheet.LENS_PROFILES) },
                onToggleResolutionDrawer = {
                    val next = !showResolutionDrawer
                    showResolutionDrawer = next
                    if (next) {
                        showFormatDrawer = false
                        showToolsDrawer = false
                        showModesDrawer = false
                    }
                },
                onToggleFormatDrawer = {
                    val next = !showFormatDrawer
                    showFormatDrawer = next
                    if (next) {
                        showResolutionDrawer = false
                        showToolsDrawer = false
                        showModesDrawer = false
                    }
                },
                onToggleModesDrawer = {
                    val next = !showModesDrawer
                    showModesDrawer = next
                    if (next) {
                        showToolsDrawer = false
                        showResolutionDrawer = false
                        showFormatDrawer = false
                    }
                },
                onToggleToolsDrawer = {
                    val next = !showToolsDrawer
                    showToolsDrawer = next
                    if (next) {
                        showModesDrawer = false
                        showResolutionDrawer = false
                        showFormatDrawer = false
                    }
                },
                onOpenRoot = { viewModel.openSheet(ActiveSheet.ROOT_CONTROL) }
            )

            // Momentary Inline Sensor Resolution Picker Bar (appears right below top bar on tap, auto-closes on pick)
            AnimatedVisibility(
                visible = showResolutionDrawer,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                QuickResolutionDrawerBar(
                    state = state,
                    onSelectPhotoRes = { opt ->
                        viewModel.selectPhotoResolution(opt)
                        showResolutionDrawer = false
                    },
                    onSelectVideoPreset = { preset ->
                        viewModel.selectVideoResolutionPreset(preset)
                        showResolutionDrawer = false
                    },
                    onOpenFullSettings = {
                        showResolutionDrawer = false
                        viewModel.openSheet(ActiveSheet.CODEC_PIPELINE)
                    }
                )
            }

            // Momentary Inline Aspect Ratio / HDR / UltraHDR / Dolby / Denoise Drawer
            AnimatedVisibility(
                visible = showFormatDrawer,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                QuickFormatAndHdrDrawerBar(
                    state = state,
                    onSelectPhotoAspect = { ratio -> viewModel.selectPhotoAspectRatio(ratio) },
                    onSelectVideoAspect = { ratio ->
                        viewModel.selectVideoAspectRatio(ratio)
                        showFormatDrawer = false
                    },
                    onSelectHdrMode = { hdr -> viewModel.selectHdrMode(hdr) },
                    onSelectDenoiseMode = { dn -> viewModel.selectPhotoDenoiseMode(dn) },
                    onUpdateOverlays = { transform -> viewModel.updateOverlays(transform) },
                    onToggleHdrCrossLensEq = { viewModel.toggleHdrCrossLensEqualization() }
                )
            }

            // Semi-Hidden Optical Assist Tools Drawer (MACRO, HIST, PEAK, ZEBRA, 3×3, NÍV, HUD)
            AnimatedVisibility(
                visible = showToolsDrawer,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                OpticalAssistToolsDrawer(
                    state = state,
                    onToggleMacro = { viewModel.toggleMacroMode() },
                    onToggleHistogram = { viewModel.updateOverlays { it.copy(showHistogram = !it.showHistogram) } },
                    onTogglePeaking = { viewModel.updateOverlays { it.copy(showFocusPeaking = !it.showFocusPeaking) } },
                    onToggleZebras = { viewModel.updateOverlays { it.copy(showZebras = !it.showZebras) } },
                    onToggleGrid = { viewModel.updateOverlays { it.copy(showGrid3x3 = !it.showGrid3x3) } },
                    onToggleLevel = { viewModel.updateOverlays { it.copy(showLevelMeter = !it.showLevelMeter) } },
                    onToggleDebug = { viewModel.updateOverlays { it.copy(showDebugOverlay = !it.showDebugOverlay) } }
                )
            }

            // Semi-Hidden 5-Mode Cinema Selector Drawer
            AnimatedVisibility(
                visible = showModesDrawer,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                CaptureModeSelectorRow(
                    state = state,
                    onSelectMode = {
                        viewModel.selectCaptureMode(it)
                        showModesDrawer = false
                    }
                )
            }

            // Translucent Floating Zoom Target Indicator (shown ONLY briefly while turning physical ring in Zoom)
            AnimatedVisibility(
                visible = state.isRingZoomHudVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                FloatingZoomTargetStrip(state = state)
            }

            // Always-Visible Live Video Recording Time Counter Pill (portrait & landscape)
            AnimatedVisibility(
                visible = state.recording.isRecording,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                val rec = state.recording
                val blinkOn = ((rec.elapsedMs / 500L) % 2L) == 0L
                val sizeMb = rec.totalBytesWritten / (1024f * 1024f)
                Row(
                    modifier = Modifier
                        .testTag("hud_recording_timer_pill")
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianBlack.copy(alpha = 0.86f))
                        .border(1.2.dp, LeicaRed.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (blinkOn) LeicaRed else LeicaRed.copy(alpha = 0.35f))
                    )
                    Text(
                        text = "REC ${formatElapsedMs(rec.elapsedMs)}",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    if (rec.activeEncoderName.isNotBlank()) {
                        Text(
                            text = rec.activeEncoderName,
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberGold,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (sizeMb >= 0.1f) {
                        Text(
                            text = "${"%.1f".format(sizeMb)} MB",
                            style = MaterialTheme.typography.labelSmall,
                            color = TelemetryCyan
                        )
                    }
                }
            }

            // Floating Analytical Instruments (tucked cleanly under the slim top bar)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                if (state.overlays.showDebugOverlay) {
                    DebugTelemetryStrip(
                        state = state,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                } else {
                    Spacer(Modifier.width(1.dp))
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (state.overlays.showHistogram) {
                        LiveRgbHistogramCard(
                            red = state.telemetry.histogramRed,
                            green = state.telemetry.histogramGreen,
                            blue = state.telemetry.histogramBlue
                        )
                    }
                    if (state.overlays.showAudioMeter && state.hasAudioPermission) {
                        StereoAudioVuMeter(
                            leftDb = state.telemetry.audioDbLeft,
                            rightDb = state.telemetry.audioDbRight
                        )
                    }
                }
            }

            // Transient Status Toast
            AnimatedVisibility(
                visible = state.statusBanner != null,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                state.statusBanner?.let { msg ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MachinedSurface.copy(alpha = 0.90f))
                            .border(1.dp, LeicaRed.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary
                        )
                    }
                }
            }
        }

        // Landscape Right Vertical Shutter & Cinema Rail
        if (isLandscape) {
            VerticalCinemaControlRail(
                state = state,
                onShutterClick = { viewModel.onShutterPressed() },
                onOpenSheet = { viewModel.openSheet(it) },
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }

        // Center-Bottom Live Omnidirectional Panorama HUD & Computational Progress HUD
        if (state.panoramaState.isCapturing) {
            PanoramaLiveGuidanceOverlay(
                state = state,
                onFinish = { viewModel.stopOrFinishComputationalCapture() },
                onCancel = { viewModel.cancelComputationalCapture() },
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(end = rightRailInset, start = 16.dp)
            )
        } else if (state.computationalProgress.isActive) {
            ComputationalProgressHud(
                state = state,
                onStopEarly = { viewModel.stopOrFinishComputationalCapture() },
                onCancel = { viewModel.cancelComputationalCapture() },
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(end = rightRailInset, start = 16.dp)
            )
        }

        // Bottom Clean Control Area (Mode Mini-Ribbon + Semi-Hidden 19-Lens Drawer + 6 Compact Pro Selectors + Portrait Deck)
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(end = rightRailInset)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Transparent,
                            ObsidianBlack.copy(alpha = if (isLandscape) 0.55f else 0.72f),
                            ObsidianBlack.copy(alpha = if (isLandscape) 0.85f else 1f)
                        )
                    )
                ),
            verticalArrangement = Arrangement.spacedBy(if (isLandscape) 5.dp else 7.dp)
        ) {
            // Contextual Mode-Only Mini Ribbon (visible for HDR, HDR_VIDEO, ASTRO, LONG_EXPOSURE, PANORAMA)
            ModeSpecificMiniRibbon(
                state = state,
                onUpdateAstro = { viewModel.updateAstroConfig(it) },
                onUpdateLongExposure = { viewModel.updateLongExposureConfig(it) },
                onSelectPanoramaProjection = { viewModel.selectPanoramaProjection(it) },
                onSelectHdrSubMode = { viewModel.selectHdrPhotoSubMode(it) },
                onSelectHdrStandardizer = { viewModel.selectHdrPhotoStandardizer(it) },
                onSelectHdrVideoStandard = { viewModel.selectHdrVideoStandard(it) },
                modifier = Modifier.padding(horizontal = 10.dp)
            )

            // Semi-Hidden 19-Profile Lens Carousel Drawer
            AnimatedVisibility(
                visible = showLensesDrawer,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                LensProfileBar(
                    profiles = state.profiles,
                    activeProfile = state.activeProfile,
                    onSelectProfile = {
                        viewModel.selectProfile(it)
                        showLensesDrawer = false
                    }
                )
            }

            if (isLandscape) {
                // Landscape Single Slim Bottom Row: [LENTES ▾] + [FOCO | ZOOM | ISO | VEL | EV | WB]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 6.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CompactLensDrawerPill(
                        state = state,
                        expanded = showLensesDrawer,
                        onClick = { showLensesDrawer = !showLensesDrawer }
                    )
                    ProManualControlBar(
                        state = state,
                        onToggleParameter = { viewModel.toggleProParameter(it) },
                        onLongPressParameter = { viewModel.toggleProParameter(it, forceExpandVirtualTray = true) },
                        onToggleAutoFocus = { viewModel.toggleAutoFocus() },
                        onSetFocusDistance = { viewModel.setManualFocusDistance(it) },
                        onJumpClosestMacro = { viewModel.jumpToClosestMacroFocus() },
                        onSetZoomRatio = { viewModel.setZoomRatio(it) },
                        onToggleAutoExposure = { viewModel.toggleAutoExposure() },
                        onSetIso = { viewModel.setManualIso(it) },
                        onSetShutterNs = { viewModel.setManualShutter(it) },
                        onSetEvCompensation = { viewModel.setEvCompensation(it) },
                        onToggleAutoWb = { viewModel.toggleAutoWb() },
                        onSetWhiteBalance = { k, t -> viewModel.setWhiteBalance(k, t, manual = true) },
                        compact = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                // Portrait: Quick [LENTES ▾] & [MODO ▾] slim toggle row + 6 Pro Selectors + Clean Shutter Deck
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactLensDrawerPill(
                        state = state,
                        expanded = showLensesDrawer,
                        onClick = {
                            val next = !showLensesDrawer
                            showLensesDrawer = next
                            if (next) showModesDrawer = false
                        }
                    )
                    CompactModeDrawerPill(
                        mode = state.captureMode,
                        expanded = showModesDrawer,
                        onClick = {
                            val next = !showModesDrawer
                            showModesDrawer = next
                            if (next) showLensesDrawer = false
                        }
                    )
                }

                ProManualControlBar(
                    state = state,
                    onToggleParameter = { viewModel.toggleProParameter(it) },
                    onLongPressParameter = { viewModel.toggleProParameter(it, forceExpandVirtualTray = true) },
                    onToggleAutoFocus = { viewModel.toggleAutoFocus() },
                    onSetFocusDistance = { viewModel.setManualFocusDistance(it) },
                    onJumpClosestMacro = { viewModel.jumpToClosestMacroFocus() },
                    onSetZoomRatio = { viewModel.setZoomRatio(it) },
                    onToggleAutoExposure = { viewModel.toggleAutoExposure() },
                    onSetIso = { viewModel.setManualIso(it) },
                    onSetShutterNs = { viewModel.setManualShutter(it) },
                    onSetEvCompensation = { viewModel.setEvCompensation(it) },
                    onToggleAutoWb = { viewModel.toggleAutoWb() },
                    onSetWhiteBalance = { k, t -> viewModel.setWhiteBalance(k, t, manual = true) },
                    compact = false,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )

                BottomControlDeck(
                    state = state,
                    onShutterClick = { viewModel.onShutterPressed() },
                    onOpenSheet = { viewModel.openSheet(it) }
                )
            }
        }

        // Pro Configuration Modal Bottom Sheets
        if (state.activeSheet != ActiveSheet.NONE) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { viewModel.closeSheet() },
                sheetState = sheetState,
                containerColor = MachinedSurface,
                contentColor = TextPrimary
            ) {
                when (state.activeSheet) {
                    ActiveSheet.LENS_PROFILES -> LensProfilesSheetContent(
                        state = state,
                        onSelectProfile = { viewModel.selectProfile(it) },
                        onUpdateBlackWhite = { b, w -> viewModel.updateActiveProfileBlackWhite(b, w) },
                        onImportJsonClick = { profileJsonPickerLauncher.launch(arrayOf("application/json", "*/*")) },
                        onClose = { viewModel.closeSheet() }
                    )

                    ActiveSheet.RENDER_STYLE -> RenderStyleSheetContent(
                        state = state,
                        onSelectRenderPreset = { viewModel.selectRenderStyle(it) },
                        onUpdateRenderStyle = { viewModel.updateRenderStyle(it) },
                        onSelectTonemap = { viewModel.setTonemappingMode(it) },
                        onSelectLogCurve = { viewModel.selectLogCurve(it) },
                        onSelectNoisePreset = { viewModel.selectNoisePreset(it) },
                        onSetWhiteBalance = { k, t -> viewModel.setWhiteBalance(k, t, manual = true) },
                        onImportLutClick = { lutPickerLauncher.launch(arrayOf("*/*")) },
                        onClearLutClick = { viewModel.clearCustomLut() },
                        onClose = { viewModel.closeSheet() }
                    )

                    ActiveSheet.CODEC_PIPELINE, ActiveSheet.TIMELAPSE_CONFIG -> CodecAndPipelineSheetContent(
                        state = state,
                        showTimelapseFocused = state.activeSheet == ActiveSheet.TIMELAPSE_CONFIG,
                        onSelectVideoPreset = { viewModel.selectVideoResolutionPreset(it) },
                        onSelectBinningMode = { viewModel.selectBinningMode(it) },
                        onSelectPhotoResolution = { viewModel.selectPhotoResolution(it) },
                        onToggleMacro = { viewModel.toggleMacroMode() },
                        onJumpClosestMacro = { viewModel.jumpToClosestMacroFocus() },
                        onSelectRawBitDepth = { viewModel.selectRawBitDepth(it) },
                        onSelectRawContainer = { viewModel.selectRawContainer(it) },
                        onSelectLogBitDepth = { viewModel.selectLogBitDepth(it) },
                        onSelectCodecPreset = { viewModel.selectCodecPreset(it) },
                        onUpdateBitrate = { viewModel.updateCodecBitrate(it) },
                        onUpdateTimelapse = { iv, mins, unl -> viewModel.updateTimelapseConfig(iv, mins, unl) },
                        onUpdateOverlays = { viewModel.updateOverlays(it) },
                        onUpdateImagingSettings = { viewModel.updateImagingSettings(it) },
                        onResetHdrTechGrading = { viewModel.resetHdrTechGrading(it) },
                        onResetRadialEdgeCorrection = { viewModel.resetRadialEdgeCorrection() },
                        onClose = { viewModel.closeSheet() }
                    )

                    ActiveSheet.ROOT_CONTROL -> RootControlSheetContent(
                        state = state,
                        onReprobeRoot = { viewModel.probeRootAndRing() },
                        onApplyAuxWhitelist = { viewModel.applyRootAuxCameraWhitelist() },
                        onInspectChiCdk = { viewModel.inspectChiCdkProps() },
                        onBindRingDevice = { viewModel.bindPhysicalRingDevice(it) },
                        onInspectAndWakeRing = { viewModel.inspectAndWakeSelectedRing() },
                        onStartAllRingSniffer = { viewModel.startAllDevicesRingSniffer() },
                        onSetRingSensitivity = { viewModel.setRingSensitivityDivisor(it) },
                        onAddVendorTag = { viewModel.addOrUpdateVendorTag(it) },
                        onRemoveVendorTag = { viewModel.removeVendorTag(it) },
                        onRunLoficAudit = {
                            viewModel.closeSheet()
                            viewModel.startTempAuditNow()
                        },
                        onClose = { viewModel.closeSheet() }
                    )

                    ActiveSheet.GALLERY -> GallerySheetContent(
                        state = state,
                        onDeleteItem = { viewModel.deleteCaptureItem(it) },
                        onClose = { viewModel.closeSheet() }
                    )

                    ActiveSheet.NONE -> Unit
                }
            }
        }

        // TEMPORARY: Floating post-SuperUser LOFIC+DCG 16-bit Investigative Audit HUD & Log Viewer
        TempAuditOverlay(
            audit = state.tempAudit,
            onStartNow = { viewModel.startTempAuditNow() },
            onCancel = { viewModel.cancelTempAudit() },
            onRerun = { viewModel.startTempAuditNow() },
            onToggleViewer = { viewModel.toggleTempAuditViewer() },
            onDismiss = { viewModel.dismissTempAudit() },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 56.dp, start = 12.dp, end = if (isLandscape) rightRailInset + 12.dp else 12.dp)
        )
    }
}

@Composable
private fun TopSlimHudRow(
    state: CameraUiState,
    isLandscape: Boolean,
    showResolutionDrawer: Boolean,
    showFormatDrawer: Boolean,
    showToolsDrawer: Boolean,
    showModesDrawer: Boolean,
    onOpenProfiles: () -> Unit,
    onToggleResolutionDrawer: () -> Unit,
    onToggleFormatDrawer: () -> Unit,
    onToggleModesDrawer: () -> Unit,
    onToggleToolsDrawer: () -> Unit,
    onOpenRoot: () -> Unit
) {
    val active = state.activeProfile
    val isPhotoLike = state.captureMode.isStillPhotoLike
    val resolutionBadge = if (isPhotoLike) {
        state.selectedPhotoResolution?.shortBadge ?: "${active?.nativeSensorMp ?: 50}MP"
    } else {
        state.selectedVideoPreset.shortBadge
    }

    val sensorLabel = AspectRatioHelper.formatSensorRatioLabel(state.nativeSensorAspectRatio)
    val formatBadge = when {
        state.captureMode.forcesFullSensorOpenGate -> "OG $sensorLabel"
        state.captureMode == CaptureMode.PHOTO -> {
            val ar = if (state.selectedPhotoAspectRatio == PhotoAspectRatio.SENSOR_OPEN_GATE) "OG" else state.selectedPhotoAspectRatio.shortBadge
            "$ar•${state.selectedHdrMode.shortBadge}"
        }
        state.captureMode == CaptureMode.HDR -> {
            val ar = if (state.selectedPhotoAspectRatio == PhotoAspectRatio.SENSOR_OPEN_GATE) "OG" else state.selectedPhotoAspectRatio.shortBadge
            "$ar•${state.hdrPhotoConfig.subMode.shortBadge}"
        }
        state.captureMode == CaptureMode.HDR_VIDEO -> {
            val vr = if (state.selectedVideoAspectRatio == VideoAspectRatio.OPEN_GATE) "OG" else state.selectedVideoAspectRatio.shortBadge
            "$vr•${state.hdrVideoConfig.standard.shortBadge}"
        }
        else -> {
            if (state.selectedVideoAspectRatio == VideoAspectRatio.OPEN_GATE) "OG $sensorLabel"
            else state.selectedVideoAspectRatio.shortBadge
        }
    }

    val activeToolCount = listOf(
        state.isMacroEnabled,
        state.overlays.showHistogram,
        state.overlays.showFocusPeaking,
        state.overlays.showZebras,
        state.overlays.showGrid3x3,
        state.overlays.showLevelMeter,
        state.overlays.showDebugOverlay
    ).count { it }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left: Active Profile + Resolution Pill + Format/HDR Pill + (in Landscape) Active Mode Drawer Trigger
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f, fill = false)
        ) {
            Row(
                modifier = Modifier
                    .testTag("hud_active_profile_badge")
                    .clip(RoundedCornerShape(9.dp))
                    .background(HudPillBackground)
                    .border(1.dp, BorderActive, RoundedCornerShape(9.dp))
                    .clickable(onClick = onOpenProfiles)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(LeicaRed)
                )
                Text(
                    text = active?.name ?: "PhotonLeitz",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .testTag("hud_resolution_format_pill")
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (showResolutionDrawer) AmberGold.copy(alpha = 0.34f) else AmberGold.copy(alpha = 0.2f))
                    .border(
                        1.dp,
                        if (showResolutionDrawer) AmberGold else AmberGold.copy(alpha = 0.7f),
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(onClick = onToggleResolutionDrawer)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = resolutionBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberGold,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    imageVector = if (showResolutionDrawer) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Selecionar resolução do sensor",
                    tint = AmberGold,
                    modifier = Modifier.size(12.dp)
                )
            }

            Row(
                modifier = Modifier
                    .testTag("hud_aspect_hdr_pill")
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (showFormatDrawer) TelemetryCyan.copy(alpha = 0.32f) else TelemetryCyan.copy(alpha = 0.16f))
                    .border(
                        1.dp,
                        if (showFormatDrawer) TelemetryCyan else TelemetryCyan.copy(alpha = 0.65f),
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(onClick = onToggleFormatDrawer)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = formatBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = TelemetryCyan,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Icon(
                    imageVector = if (showFormatDrawer) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Selecionar proporção e HDR",
                    tint = TelemetryCyan,
                    modifier = Modifier.size(12.dp)
                )
            }

            if (isLandscape) {
                CompactModeDrawerPill(
                    mode = state.captureMode,
                    expanded = showModesDrawer,
                    onClick = onToggleModesDrawer
                )
            }
        }

        // Right: Semi-Hidden Tools Trigger (AUX) + Root/Storage Pill
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .testTag("hud_tools_drawer_toggle")
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (showToolsDrawer) LeicaRed.copy(alpha = 0.25f) else HudPillBackground)
                    .border(
                        1.dp,
                        if (showToolsDrawer) LeicaRed else if (activeToolCount > 0) TelemetryCyan.copy(alpha = 0.65f) else BorderHairline,
                        RoundedCornerShape(9.dp)
                    )
                    .clickable(onClick = onToggleToolsDrawer)
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = "Ferramentas de assistência óptica",
                    tint = if (showToolsDrawer) LeicaRed else if (activeToolCount > 0) TelemetryCyan else TextSecondary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = if (activeToolCount > 0) "AUX($activeToolCount)" else "AUX",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    imageVector = if (showToolsDrawer) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(13.dp)
                )
            }

            Row(
                modifier = Modifier
                    .testTag("hud_root_status_pill")
                    .clip(RoundedCornerShape(9.dp))
                    .background(HudPillBackground)
                    .border(
                        1.dp,
                        if (state.rootStatus.isRootAvailable) RootEmerald.copy(alpha = 0.65f) else BorderHairline,
                        RoundedCornerShape(9.dp)
                    )
                    .clickable(onClick = onOpenRoot)
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (state.rootStatus.isRootAvailable) RootEmerald else AmberGold)
                )
                Text(
                    text = if (state.rootStatus.isRootAvailable) "SU" else "STD",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state.rootStatus.isRootAvailable) RootEmerald else TextSecondary,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${"%.0f".format(state.telemetry.freeStorageGb)}G•${state.telemetry.batteryPercent}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextPrimary
                )
            }
        }
    }
}

@Composable
private fun QuickResolutionDrawerBar(
    state: CameraUiState,
    onSelectPhotoRes: (PhotoResolutionOption) -> Unit,
    onSelectVideoPreset: (VideoResolutionPreset) -> Unit,
    onOpenFullSettings: () -> Unit
) {
    val isPhotoLike = state.captureMode.isStillPhotoLike
    val can8k = state.telemetry.isHardware8kSupported || (state.activeProfile?.supports8k30 == true)

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("quick_resolution_drawer_bar")
            .clip(RoundedCornerShape(10.dp))
            .background(HudGlassSurface)
            .border(1.dp, AmberGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .padding(vertical = 5.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isPhotoLike) {
            items(state.availablePhotoResolutions, key = { it.fraction.name }) { opt ->
                val selected = state.selectedPhotoResolution?.fraction == opt.fraction
                Column(
                    modifier = Modifier
                        .testTag("quick_res_${opt.fraction.name.lowercase()}")
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) LeicaRed.copy(alpha = 0.30f) else HudPillBackground)
                        .border(
                            1.dp,
                            if (selected) LeicaRed else BorderHairline,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onSelectPhotoRes(opt) }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = opt.shortBadge,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) TextPrimary else AmberGold,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = opt.binningStrategyBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (opt.isExactBinningMatch) RootEmerald else TelemetryCyan
                    )
                }
            }
        } else {
            val supportedVideoPresets = VideoResolutionPreset.entries.filter { !it.requires8kSupport || can8k }
            items(supportedVideoPresets, key = { it.name }) { preset ->
                val selected = state.selectedVideoPreset == preset
                Column(
                    modifier = Modifier
                        .testTag("quick_video_res_${preset.name.lowercase()}")
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) LeicaRed.copy(alpha = 0.30f) else HudPillBackground)
                        .border(
                            1.dp,
                            if (selected) LeicaRed else BorderHairline,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onSelectVideoPreset(preset) }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = preset.shortBadge,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) TextPrimary else AmberGold,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${preset.targetWidth}×${preset.targetHeight}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .testTag("btn_resolution_full_settings")
                    .clip(RoundedCornerShape(8.dp))
                    .background(HudPillBackground)
                    .border(1.dp, BorderHairline, RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenFullSettings)
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Configurações avançadas de resolução e codec",
                    tint = TextSecondary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun OpticalAssistToolsDrawer(
    state: CameraUiState,
    onToggleMacro: () -> Unit,
    onToggleHistogram: () -> Unit,
    onTogglePeaking: () -> Unit,
    onToggleZebras: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleLevel: () -> Unit,
    onToggleDebug: () -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HudGlassSurface)
            .border(1.dp, BorderHairline, RoundedCornerShape(10.dp))
            .padding(vertical = 5.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item {
            HudToggleChip(
                icon = Icons.Outlined.FilterVintage,
                label = "MACRO",
                active = state.isMacroEnabled,
                accentColor = TelemetryCyan,
                testTag = "toggle_macro",
                contentDesc = "Alternar modo Macro foco próximo",
                onClick = onToggleMacro
            )
        }
        item {
            HudToggleChip(
                icon = Icons.Outlined.BarChart,
                label = "HIST",
                active = state.overlays.showHistogram,
                testTag = "toggle_histogram",
                contentDesc = stringResource(R.string.cd_toggle_histogram),
                onClick = onToggleHistogram
            )
        }
        item {
            HudToggleChip(
                icon = Icons.Outlined.CenterFocusStrong,
                label = "PEAK",
                active = state.overlays.showFocusPeaking || state.isPeakingTemporarilyActive,
                testTag = "toggle_peaking",
                contentDesc = stringResource(R.string.cd_toggle_peaking),
                onClick = onTogglePeaking
            )
        }
        item {
            HudToggleChip(
                icon = Icons.Outlined.Contrast,
                label = "ZEBRA",
                active = state.overlays.showZebras,
                testTag = "toggle_zebras",
                contentDesc = stringResource(R.string.cd_toggle_zebras),
                onClick = onToggleZebras
            )
        }
        item {
            HudToggleChip(
                icon = Icons.Outlined.Grid3x3,
                label = "3×3",
                active = state.overlays.showGrid3x3,
                testTag = "toggle_grid",
                contentDesc = stringResource(R.string.cd_toggle_grid),
                onClick = onToggleGrid
            )
        }
        item {
            HudToggleChip(
                icon = Icons.Outlined.Straighten,
                label = "NÍV",
                active = state.overlays.showLevelMeter,
                testTag = "toggle_level",
                contentDesc = stringResource(R.string.cd_toggle_level),
                onClick = onToggleLevel
            )
        }
        item {
            HudToggleChip(
                icon = Icons.Outlined.Info,
                label = "HUD",
                active = state.overlays.showDebugOverlay,
                testTag = "toggle_debug",
                contentDesc = stringResource(R.string.cd_toggle_debug),
                onClick = onToggleDebug
            )
        }
    }
}

@Composable
private fun CompactLensDrawerPill(
    state: CameraUiState,
    expanded: Boolean,
    onClick: () -> Unit
) {
    val active = state.activeProfile
    val focalText = active?.let { "${it.focalLengthMm}mm" } ?: "LENTE"
    Row(
        modifier = Modifier
            .testTag("btn_toggle_lenses_drawer")
            .clip(RoundedCornerShape(9.dp))
            .background(if (expanded) LeicaRed.copy(alpha = 0.28f) else HudGlassSurface)
            .border(1.dp, if (expanded) LeicaRed else BorderActive, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = focalText,
            style = MaterialTheme.typography.labelMedium,
            color = TextPrimary,
            fontWeight = FontWeight.Bold
        )
        Icon(
            imageVector = if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.Outlined.KeyboardArrowUp,
            contentDescription = "Abrir seletor de lentes",
            tint = AmberGold,
            modifier = Modifier.size(14.dp)
        )
    }
}

@Composable
private fun CompactModeDrawerPill(
    mode: CaptureMode,
    expanded: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .testTag("btn_toggle_modes_drawer")
            .clip(RoundedCornerShape(9.dp))
            .background(if (expanded) LeicaRed.copy(alpha = 0.28f) else HudPillBackground)
            .border(1.dp, if (expanded) LeicaRed else BorderHairline, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = mode.label,
            style = MaterialTheme.typography.labelSmall,
            color = TextPrimary,
            fontWeight = FontWeight.Bold
        )
        Icon(
            imageVector = if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
            contentDescription = "Selecionar modo de captura",
            tint = LeicaRed,
            modifier = Modifier.size(14.dp)
        )
    }
}

@Composable
private fun HudToggleChip(
    icon: ImageVector,
    label: String,
    active: Boolean,
    accentColor: Color = LeicaRed,
    testTag: String,
    contentDesc: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .testTag(testTag)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) accentColor.copy(alpha = 0.25f) else HudPillBackground)
            .border(1.dp, if (active) accentColor else BorderHairline, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = if (active) accentColor else TextSecondary,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) TextPrimary else TextSecondary
        )
    }
}

@Composable
private fun GpuViewfinderSurface(
    onSurfaceReady: (Surface, Int, Int) -> Unit,
    onSurfaceSizeChanged: (Int, Int) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentOnSurfaceReady = androidx.compose.runtime.rememberUpdatedState(onSurfaceReady)
    val currentOnSurfaceSizeChanged = androidx.compose.runtime.rememberUpdatedState(onSurfaceSizeChanged)
    val currentOnSurfaceDestroyed = androidx.compose.runtime.rememberUpdatedState(onSurfaceDestroyed)

    AndroidView(
        factory = { ctx ->
            SurfaceView(ctx).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    private var hasAttached = false

                    override fun surfaceCreated(holder: SurfaceHolder) {
                        val surf = holder.surface
                        if (surf != null && surf.isValid) {
                            val w = width.coerceAtLeast(1)
                            val h = height.coerceAtLeast(1)
                            hasAttached = true
                            currentOnSurfaceReady.value(surf, w, h)
                        }
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        if (!hasAttached) {
                            val surf = holder.surface
                            if (surf != null && surf.isValid) {
                                hasAttached = true
                                currentOnSurfaceReady.value(surf, width.coerceAtLeast(1), height.coerceAtLeast(1))
                                return
                            }
                        }
                        currentOnSurfaceSizeChanged.value(width.coerceAtLeast(1), height.coerceAtLeast(1))
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        hasAttached = false
                        currentOnSurfaceDestroyed.value()
                    }
                })
            }
        },
        modifier = modifier
    )
}

@Composable
private fun PermissionGateOverlay(
    onRequestPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .background(ObsidianBlack)
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(MachinedSurface)
                .border(1.dp, BorderActive, RoundedCornerShape(18.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(LeicaRed.copy(alpha = 0.2f))
                    .border(1.5.dp, LeicaRed, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Camera,
                    contentDescription = null,
                    tint = LeicaRed,
                    modifier = Modifier.size(28.dp)
                )
            }
            Text(
                text = stringResource(R.string.perm_title),
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.perm_description),
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onRequestPermissions,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("btn_grant_camera_permissions"),
                colors = ButtonDefaults.buttonColors(containerColor = LeicaRed)
            ) {
                Text(
                    text = stringResource(R.string.perm_grant_button),
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary
                )
            }
        }
    }
}

private fun Context.currentDisplayRotationDegrees(): Int {
    val rot = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation
        } else {
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation
        }
    }.getOrNull() ?: Surface.ROTATION_0
    return when (rot) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }
}
