package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.camera.AdvancedImagingPipeline
import com.example.camera.CameraEngineCallbacks
import com.example.camera.ComputationalPhotoProcessor
import com.example.camera.HdrPipelineEngine
import com.example.camera.NightExtremeStreamingAccumulator
import com.example.camera.PanoramaStitcherEngine
import com.example.camera.PhotonCameraEngine
import com.example.camera.ShaderRenderParams
import kotlinx.coroutines.CancellationException
import com.example.data.MediaStorageRepository
import com.example.data.ProfileRepository
import com.example.diagnostics.LoficDcgAuditRunner
import com.example.diagnostics.TempAuditPhase
import com.example.diagnostics.TempAuditUiState
import com.example.hardware.AudioMeterRecorder
import com.example.hardware.GyroTelemetryManager
import com.example.hardware.RootHardwareBridge
import com.example.hardware.SensorStateMonitor
import com.example.model.ActiveSheet
import com.example.model.AdvancedImagingSettings
import com.example.model.AstroConfig
import com.example.model.BlackWhiteLevels
import com.example.model.CameraUiState
import com.example.model.CaptureMode
import com.example.model.CapturedMediaItem
import com.example.model.ComputationalProgress
import com.example.model.HdrCaptureMode
import com.example.model.HdrPhotoStandardizer
import com.example.model.HdrPhotoSubMode
import com.example.model.HdrTechGradingParams
import com.example.model.HdrTechnologyType
import com.example.model.HdrVideoStandard
import com.example.model.RadialEdgeCorrectionConfig
import com.example.model.LensProfile
import com.example.model.LogTransferCurve
import com.example.model.LongExposureConfig
import com.example.model.LongExposureMode
import com.example.model.NoiseReductionPreset
import com.example.model.OverlayPreferences
import com.example.model.PanoramaProjection
import com.example.model.PanoramaTelemetry
import com.example.model.PhotoAspectRatio
import com.example.model.PhotoDenoiseMode
import com.example.model.PhotoResolutionFraction
import com.example.model.PhotoResolutionOption
import com.example.model.PixelBinningMode
import com.example.model.ProManualParameter
import com.example.model.RawBitDepth
import com.example.model.RawVideoContainer
import com.example.model.RecordingTelemetry
import com.example.model.RenderStylePreset
import com.example.model.RingControlMode
import com.example.model.SensorResolutionCalculator
import com.example.model.TonemappingMode
import com.example.model.VendorTagOverride
import com.example.model.VideoAspectRatio
import com.example.model.VideoCodecPreset
import com.example.model.VideoResolutionPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToLong

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        val ISO_STOPS = listOf(
            25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320,
            400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 6400, 12800
        )

        val SHUTTER_STOPS_NS = listOf(
            125_000L,       // 1/8000
            250_000L,       // 1/4000
            500_000L,       // 1/2000
            1_000_000L,     // 1/1000
            2_000_000L,     // 1/500
            4_000_000L,     // 1/250
            8_333_333L,     // 1/120
            10_000_000L,    // 1/100
            16_666_667L,    // 1/60
            20_833_333L,    // 1/48
            33_333_333L,    // 1/30
            41_666_667L,    // 1/24
            66_666_667L,    // 1/15
            125_000_000L,   // 1/8
            250_000_000L,   // 1/4
            500_000_000L    // 1/2
        )
    }

    private val profileRepo = ProfileRepository(application)
    private val storageRepo = MediaStorageRepository(application)
    private val rootBridge = RootHardwareBridge(application, application.packageName)
    private val sensorStateMonitor = SensorStateMonitor()
    private val tempAuditRunner = LoficDcgAuditRunner(application)
    private val autoTempAuditScheduled = AtomicBoolean(false)
    private var tempAuditJob: Job? = null

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    // Fixes race when TextureView surface becomes available before bundled profiles finish loading
    private var pendingSurfaceAttach: Triple<Surface, Int, Int>? = null
    private var preferredPhotoFraction: PhotoResolutionFraction = PhotoResolutionFraction.QUARTER

    private val cameraEngine = PhotonCameraEngine(
        context = application,
        storageRepo = storageRepo,
        callbacks = CameraEngineCallbacks(
            onTelemetry = { iso, expNs, focusDist, fps, isRaw, hwId, availIds, tagCount, opMode ->
                _uiState.update { st ->
                    st.copy(
                        telemetry = st.telemetry.copy(
                            currentIso = iso,
                            currentExposureNs = expNs,
                            currentFocusDistance = focusDist,
                            previewFps = fps,
                            isRawPipelineActive = isRaw,
                            activeCameraHardwareId = hwId,
                            availableCameraIds = availIds,
                            vendorTagsInjectedCount = tagCount,
                            activeSessionOpMode = opMode
                        )
                    )
                }
            },
            onHardwareCapabilities = { caps ->
                _uiState.update { st ->
                    val profile = st.activeProfile
                    val binningLevels = if (profile != null) {
                        SensorResolutionCalculator.buildBinningLevels(
                            maxWidth = caps.maxSensorWidth,
                            maxHeight = caps.maxSensorHeight,
                            binnedWidth = profile.rawOutput.width,
                            binnedHeight = profile.rawOutput.height,
                            supportedBinningModes = caps.supportedBinningModes
                        )
                    } else st.availableBinningLevels

                    val options = if (profile != null) {
                        SensorResolutionCalculator.buildOptionsForSensor(
                            maxWidth = caps.maxSensorWidth,
                            maxHeight = caps.maxSensorHeight,
                            binnedWidth = profile.rawOutput.width,
                            binnedHeight = profile.rawOutput.height,
                            supportedBinningModes = caps.supportedBinningModes
                        )
                    } else st.availablePhotoResolutions

                    val selectedPhoto = options.firstOrNull { it.fraction == preferredPhotoFraction }
                        ?: options.firstOrNull { it.fraction == PhotoResolutionFraction.QUARTER }
                        ?: options.firstOrNull()

                    val safeVideoPreset = if (st.selectedVideoPreset.requires8kSupport && !caps.isHardware8kSupported) {
                        VideoResolutionPreset.OPEN_GATE_4K
                    } else {
                        st.selectedVideoPreset
                    }

                    st.copy(
                        availableBinningLevels = binningLevels,
                        availablePhotoResolutions = options,
                        selectedPhotoResolution = selectedPhoto,
                        selectedVideoPreset = safeVideoPreset,
                        isMacroEnabled = st.isMacroEnabled && caps.isMacroCapable,
                        hardwareHdrCaps = caps.hardwareHdrCaps,
                        hdrVideoConfig = st.hdrVideoConfig.copy(
                            activeHardwareProfileLabel = caps.hardwareHdrCaps.bestBadge
                        ),
                        telemetry = st.telemetry.copy(
                            hardwareMinFocusDiopters = caps.minFocusDiopters,
                            hardwareMaxZoomRatio = caps.maxZoomRatio,
                            isMacroCapable = caps.isMacroCapable,
                            isHardware8kSupported = caps.isHardware8kSupported,
                            hardwareMaxSensorWidth = caps.maxSensorWidth,
                            hardwareMaxSensorHeight = caps.maxSensorHeight,
                            supportedBinningModes = caps.supportedBinningModes
                        )
                    )
                }
            },
            onHistogram = { r, g, b ->
                _uiState.update { st ->
                    st.copy(
                        telemetry = st.telemetry.copy(
                            histogramRed = r,
                            histogramGreen = g,
                            histogramBlue = b
                        )
                    )
                }
            },
            onStatusMessage = { msg -> showBanner(msg) },
            onPhotoSaved = { fileName, isDng ->
                _uiState.update { it.copy(isCapturingPhoto = false) }
                showBanner(if (isDng) "Foto RAW salva: $fileName" else "Foto JPEG salva: $fileName")
                refreshGallery()
            },
            onRecordingStats = { frames, dropped, bytes, mbps, bufPct, encoderName, resLabel ->
                _uiState.update { st ->
                    val elapsedSec = (st.recording.elapsedMs / 1000f).coerceAtLeast(0.1f)
                    val computedMbps = if (mbps > 0f) mbps else (bytes / (1024f * 1024f)) / elapsedSec
                    st.copy(
                        recording = st.recording.copy(
                            framesCaptured = frames,
                            framesDropped = dropped,
                            totalBytesWritten = bytes,
                            writeSpeedMBps = computedMbps,
                            bufferUsagePercent = bufPct,
                            activeEncoderName = encoderName.ifBlank { st.recording.activeEncoderName },
                            activeResolutionLabel = resLabel.ifBlank { st.recording.activeResolutionLabel },
                            currentFps = if (elapsedSec > 0.3f) frames / elapsedSec else st.telemetry.previewFps
                        )
                    )
                }
            },
            onHdrVideoTelemetry = { packetsSent, peakNits ->
                _uiState.update { st ->
                    st.copy(
                        hdrVideoConfig = st.hdrVideoConfig.copy(
                            dynamicMetadataPacketsSent = packetsSent,
                            scenePeakNitsEstimate = peakNits
                        )
                    )
                }
            }
        )
    )

    private val panoramaEngine = PanoramaStitcherEngine()
    private val longExposureStopRequested = AtomicBoolean(false)
    private val isCapturingPanoramaTile = AtomicBoolean(false)
    @Volatile
    private var lastYawDeg = 0f
    @Volatile
    private var lastPitchDeg = 0f
    @Volatile
    private var lastRollDeg = 0f
    private var panoramaOriginYawDeg = 0f
    private var panoramaOriginPitchDeg = 0f

    private var imuStabilityWindow = 0
    private var prevMotionYawDeg = 0f
    private var prevMotionPitchDeg = 0f
    private var prevMotionRollDeg = 0f

    private val gyroManager = GyroTelemetryManager(
        context = application,
        onHorizonUpdate = { roll, pitch ->
            _uiState.update { st ->
                st.copy(
                    telemetry = st.telemetry.copy(
                        horizonRollDeg = roll,
                        horizonPitchDeg = pitch
                    )
                )
            }
        },
        onAttitude3dUpdate = { yaw, pitch, roll ->
            val motionDelta = abs(PanoramaStitcherEngine.wrapAngleDeg(yaw - prevMotionYawDeg)) +
                abs(pitch - prevMotionPitchDeg) +
                abs(roll - prevMotionRollDeg)
            prevMotionYawDeg = yaw
            prevMotionPitchDeg = pitch
            prevMotionRollDeg = roll
            imuStabilityWindow = if (motionDelta < 0.08f) {
                (imuStabilityWindow + 1).coerceAtMost(40)
            } else {
                0
            }
            val tripodDetected = imuStabilityWindow >= 24

            lastYawDeg = yaw
            lastPitchDeg = pitch
            lastRollDeg = roll
            val cur = _uiState.value
            if (cur.captureMode == CaptureMode.HDR && cur.hdrPhotoConfig.isTripodStableDetected != tripodDetected) {
                _uiState.update { st ->
                    st.copy(hdrPhotoConfig = st.hdrPhotoConfig.copy(isTripodStableDetected = tripodDetected))
                }
            }
            if (cur.captureMode == CaptureMode.PANORAMA) {
                val relYaw = PanoramaStitcherEngine.wrapAngleDeg(yaw - panoramaOriginYawDeg)
                val relPitch = (pitch - panoramaOriginPitchDeg).coerceIn(-89f, 89f)
                val hint = if (cur.panoramaState.isCapturing) {
                    PanoramaStitcherEngine.describeSweepDirection(relYaw, relPitch)
                } else {
                    "Mova em qualquer direção (esq, dir, cima, baixo ou 360°)"
                }
                _uiState.update { st ->
                    st.copy(
                        panoramaState = st.panoramaState.copy(
                            currentYawDeg = relYaw,
                            currentPitchDeg = relPitch,
                            currentRollDeg = roll,
                            directionHint = hint
                        )
                    )
                }
                if (cur.panoramaState.isCapturing && panoramaEngine.shouldCaptureTile(yaw, pitch)) {
                    captureNextPanoramaTileAsync(yaw, pitch, roll)
                }
            }
        }
    )

    private val audioMeter = AudioMeterRecorder { dbL, dbR ->
        _uiState.update { st ->
            st.copy(
                telemetry = st.telemetry.copy(
                    audioDbLeft = dbL,
                    audioDbRight = dbR
                )
            )
        }
    }

    private var recordingTimerJob: Job? = null
    private var timelapseJob: Job? = null
    private var computationalJob: Job? = null
    private var peakingAutoOffJob: Job? = null
    private var zoomHudAutoHideJob: Job? = null
    private var bannerClearJob: Job? = null
    private var systemStatsJob: Job? = null

    private var activeDirectLogFile: File? = null
    private var activeDirectLogName: String? = null
    private var activeGyroOutputFile: File? = null

    // Clean EV ring pacing: 45ms min detent interval + 1-tick glitch filter on direction flip
    // prevents mid-turn reversals without starving physical ring responsiveness.
    private var lastEvDirection: Int = 0
    private var evReversalCount: Int = 0
    private var lastEvStepTimeMs: Long = 0L
    private var rotaryFallbackAccum: Int = 0

    fun isEvdevRingStreamActive(): Boolean = rootBridge.isEvdevActivelyEmitting()

    init {
        loadInitialState()
        observePhysicalRingEvents()
        startSystemStatsPolling()
    }

    private fun loadInitialState() {
        viewModelScope.launch {
            val bundle = profileRepo.loadBundledXiaomi17UltraBundle()
            val saved = profileRepo.loadSavedPreferences()
            preferredPhotoFraction = saved.selectedPhotoFraction

            val defaultMainDcg = bundle.profiles.firstOrNull {
                it.profileId == saved.lastProfileId
            } ?: bundle.profiles.firstOrNull {
                it.focalLengthMm == 23 && it.isDcgLofic && it.frameRate == 30
            } ?: bundle.profiles.firstOrNull()

            val defaultCodec = bundle.codecPresets.firstOrNull {
                it.videoCodec.contains("APV", ignoreCase = true)
            } ?: bundle.codecPresets.firstOrNull()

            val overlays = saved.overlays ?: bundle.defaultOverlays

            val initialBinningLevels = defaultMainDcg?.let { p ->
                SensorResolutionCalculator.buildBinningLevels(
                    maxWidth = p.nativeMaxWidth,
                    maxHeight = p.nativeMaxHeight,
                    binnedWidth = p.rawOutput.width,
                    binnedHeight = p.rawOutput.height
                )
            }.orEmpty()
            val initialPhotoOptions = defaultMainDcg?.let { p ->
                SensorResolutionCalculator.buildOptionsForSensor(
                    maxWidth = p.nativeMaxWidth,
                    maxHeight = p.nativeMaxHeight,
                    binnedWidth = p.rawOutput.width,
                    binnedHeight = p.rawOutput.height
                )
            }.orEmpty()
            val initialSelectedPhoto = initialPhotoOptions.firstOrNull { it.fraction == preferredPhotoFraction }
                ?: initialPhotoOptions.firstOrNull { it.fraction == PhotoResolutionFraction.QUARTER }
                ?: initialPhotoOptions.firstOrNull()

            val initialVideoPreset = if (saved.selectedVideoPreset.requires8kSupport && defaultMainDcg?.supports8k30 != true) {
                VideoResolutionPreset.OPEN_GATE_4K
            } else {
                saved.selectedVideoPreset
            }

            val savedDivisor = saved.ringSensitivityDivisor.coerceIn(1, 64)
            rootBridge.setSensitivityDivisor(savedDivisor)

            val initialProParam = when (saved.lastRingMode) {
                RingControlMode.FOCUS -> ProManualParameter.FOCUS
                RingControlMode.ZOOM_ISZ -> ProManualParameter.ZOOM
                RingControlMode.ISO -> ProManualParameter.ISO
                RingControlMode.SHUTTER -> ProManualParameter.SHUTTER
                RingControlMode.EV -> ProManualParameter.EV
                RingControlMode.WB -> ProManualParameter.WB
            }

            _uiState.update { st ->
                st.copy(
                    profiles = bundle.profiles,
                    activeProfile = defaultMainDcg,
                    availableBinningLevels = initialBinningLevels,
                    availablePhotoResolutions = initialPhotoOptions,
                    selectedPhotoResolution = initialSelectedPhoto,
                    selectedVideoPreset = initialVideoPreset,
                    selectedPhotoAspectRatio = saved.selectedPhotoAspectRatio,
                    selectedVideoAspectRatio = saved.selectedVideoAspectRatio,
                    selectedHdrMode = saved.selectedHdrMode,
                    selectedPhotoDenoiseMode = saved.selectedPhotoDenoiseMode,
                    hdrPhotoConfig = st.hdrPhotoConfig.copy(
                        subMode = saved.selectedHdrSubMode,
                        standardizer = saved.selectedHdrStandardizer
                    ),
                    hdrVideoConfig = st.hdrVideoConfig.copy(
                        standard = saved.selectedHdrVideoStandard
                    ),
                    isMacroEnabled = saved.macroEnabled,
                    renderPresets = bundle.renderPresets,
                    activeRenderStyle = bundle.renderPresets.firstOrNull() ?: st.activeRenderStyle,
                    noisePresets = bundle.noisePresets,
                    activeNoisePreset = bundle.noisePresets.firstOrNull() ?: st.activeNoisePreset,
                    codecPresets = bundle.codecPresets,
                    activeCodecPreset = defaultCodec,
                    captureMode = saved.lastCaptureMode,
                    ringMode = saved.lastRingMode,
                    activeProParameter = initialProParam,
                    isVirtualTrayExpanded = false,
                    selectedRawBitDepth = saved.selectedRawBitDepth,
                    selectedRawContainer = saved.selectedRawContainer,
                    selectedLogBitDepth = saved.selectedLogBitDepth,
                    selectedLogCurve = saved.selectedLogCurve,
                    overlays = overlays,
                    imagingSettings = saved.imagingSettings,
                    rootStatus = st.rootStatus.copy(
                        selectedRingDevicePath = saved.selectedRingDevicePath,
                        ringSensitivityDivisor = savedDivisor,
                        hasReceivedRealRingEvent = saved.physicalRingConfirmed
                    ),
                    timelapse = st.timelapse.copy(
                        intervalSeconds = saved.timelapseIntervalSec,
                        totalDurationMinutes = saved.timelapseDurationMins
                    ),
                    manualIso = defaultMainDcg?.defaultIso ?: 100,
                    manualExposureNs = defaultMainDcg?.defaultExposureNs ?: 10_000_000L,
                    manualFocusDistance = defaultMainDcg?.defaultFocusDistance ?: 0.5f,
                    manualWbKelvin = defaultMainDcg?.defaultWbKelvin ?: 5500,
                    manualWbTint = defaultMainDcg?.defaultWbTint ?: 0
                )
            }
            cameraEngine.updateImagingSettings(saved.imagingSettings)
            syncShaderParams()

            // Attach pending surface if TextureView was ready before profiles loaded!
            pendingSurfaceAttach?.let { (surf, w, h) ->
                pendingSurfaceAttach = null
                if (defaultMainDcg != null && surf.isValid) {
                    cameraEngine.attachPreviewSurface(
                        surface = surf,
                        width = w,
                        height = h,
                        profile = defaultMainDcg,
                        photoRes = initialSelectedPhoto,
                        videoPreset = initialVideoPreset,
                        captureMode = saved.lastCaptureMode,
                        rawBitDepth = saved.selectedRawBitDepth
                    )
                    pushCameraControls()
                }
            }

            probeRootAndRing(saved.selectedRingDevicePath)
            refreshGallery()
        }
    }

    private fun observePhysicalRingEvents() {
        viewModelScope.launch {
            rootBridge.ringEvents.collect { ev ->
                val wasConfirmed = _uiState.value.rootStatus.hasReceivedRealRingEvent
                _uiState.update { st ->
                    st.copy(
                        isVirtualTrayExpanded = false,
                        rootStatus = st.rootStatus.copy(
                            isRingDaemonActive = true,
                            hasReceivedRealRingEvent = true,
                            lastRingEventSummary = "${ev.rawCode} (${if (ev.deltaSteps > 0) "+" else ""}${ev.deltaSteps}) em ${ev.devicePath}"
                        )
                    )
                }
                if (!wasConfirmed) {
                    persistPreferences()
                }
                onRingDelta(ev.deltaSteps, fromPhysicalRing = true)
            }
        }
        viewModelScope.launch {
            rootBridge.rawPacketLogs.collect { pkt ->
                val line = "${pkt.devicePath.substringAfterLast("/")}: ${pkt.summary}"
                _uiState.update { st ->
                    st.copy(
                        rootStatus = st.rootStatus.copy(
                            rawRingEventLog = (st.rootStatus.rawRingEventLog + line).takeLast(12)
                        )
                    )
                }
            }
        }
        viewModelScope.launch {
            sensorStateMonitor.state.collect { hwState ->
                _uiState.update { st ->
                    if (st.sensorHardwareState.hasSameHardwareValuesAs(hwState)) {
                        st
                    } else {
                        st.copy(sensorHardwareState = hwState)
                    }
                }
            }
        }
    }

    private fun startSystemStatsPolling() {
        systemStatsJob?.cancel()
        systemStatsJob = viewModelScope.launch {
            while (isActive) {
                val freeGb = storageRepo.getFreeStorageGb()
                val battery = readBatteryPercent(getApplication())
                _uiState.update { st ->
                    st.copy(
                        telemetry = st.telemetry.copy(
                            freeStorageGb = freeGb,
                            batteryPercent = battery
                        )
                    )
                }
                val st = _uiState.value
                if (st.recording.isRecording) {
                    if (st.overlays.stopLowBattery && battery in 1..4) {
                        stopActiveRecording()
                        showBanner("Gravação encerrada automaticamente: bateria crítica ($battery%).")
                    } else if (st.overlays.stopLowStorage && freeGb in 0.01f..0.4f) {
                        stopActiveRecording()
                        showBanner("Gravação encerrada automaticamente: espaço insuficiente.")
                    }
                }
                delay(4000L)
            }
        }
    }

    private fun readBatteryPercent(context: Context): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (level >= 0 && scale > 0) (level * 100) / scale else 100
    }

    fun onPermissionsUpdated(cameraGranted: Boolean, audioGranted: Boolean) {
        _uiState.update {
            it.copy(hasCameraPermission = cameraGranted, hasAudioPermission = audioGranted)
        }
        if (cameraGranted) {
            gyroManager.start()
        }
        if (audioGranted && _uiState.value.overlays.showAudioMeter) {
            audioMeter.startMetering(viewModelScope, true)
        }
    }

    fun onSurfaceAvailable(surface: Surface, width: Int, height: Int) {
        if (!surface.isValid) return
        val st = _uiState.value
        val profile = st.activeProfile
        if (profile == null) {
            pendingSurfaceAttach = Triple(surface, width, height)
            return
        }
        syncShaderParams()
        cameraEngine.attachPreviewSurface(
            surface = surface,
            width = width,
            height = height,
            profile = profile,
            photoRes = st.selectedPhotoResolution,
            videoPreset = st.selectedVideoPreset,
            captureMode = st.captureMode,
            rawBitDepth = st.selectedRawBitDepth
        )
        pushCameraControls()
    }

    fun onSurfaceSizeChanged(width: Int, height: Int) {
        cameraEngine.glRenderer.updateOutputSize(width, height)
    }

    fun onDisplayRotationChanged(rotationDegrees: Int) {
        cameraEngine.updateDisplayRotation(rotationDegrees)
    }

    fun onSurfaceDestroyed() {
        pendingSurfaceAttach = null
        if (_uiState.value.recording.isRecording) {
            stopActiveRecording()
        }
        cameraEngine.detachPreviewSurface()
    }

    fun selectProfile(profile: LensProfile) {
        if (_uiState.value.recording.isRecording) {
            showBanner("Pare a gravação antes de trocar o perfil do sensor.")
            return
        }
        val zoomTag = profile.vendorTags.firstOrNull { it.keyName == "android.control.zoomRatio" }
            ?.value?.toFloatOrNull() ?: 1.0f

        val newBinningLevels = SensorResolutionCalculator.buildBinningLevels(
            maxWidth = profile.nativeMaxWidth,
            maxHeight = profile.nativeMaxHeight,
            binnedWidth = profile.rawOutput.width,
            binnedHeight = profile.rawOutput.height
        )
        val newPhotoOptions = SensorResolutionCalculator.buildOptionsForSensor(
            maxWidth = profile.nativeMaxWidth,
            maxHeight = profile.nativeMaxHeight,
            binnedWidth = profile.rawOutput.width,
            binnedHeight = profile.rawOutput.height
        )
        val matchedPhotoRes = newPhotoOptions.firstOrNull { it.fraction == preferredPhotoFraction }
            ?: newPhotoOptions.firstOrNull { it.fraction == PhotoResolutionFraction.QUARTER }
            ?: newPhotoOptions.firstOrNull()

        val nextVideoPreset = if (_uiState.value.selectedVideoPreset.requires8kSupport && !profile.supports8k30) {
            VideoResolutionPreset.OPEN_GATE_4K
        } else {
            _uiState.value.selectedVideoPreset
        }

        val nextRawBitDepth = when {
            profile.isDcgLofic && _uiState.value.selectedRawBitDepth == RawBitDepth.BIT_10 -> RawBitDepth.BIT_16
            else -> _uiState.value.selectedRawBitDepth
        }

        _uiState.update { st ->
            st.copy(
                activeProfile = profile,
                availableBinningLevels = newBinningLevels,
                availablePhotoResolutions = newPhotoOptions,
                selectedPhotoResolution = matchedPhotoRes,
                selectedVideoPreset = nextVideoPreset,
                manualIso = profile.defaultIso,
                manualExposureNs = profile.defaultExposureNs,
                manualFocusDistance = profile.defaultFocusDistance,
                manualWbKelvin = profile.defaultWbKelvin,
                manualWbTint = profile.defaultWbTint,
                zoomRatio = zoomTag,
                selectedRawBitDepth = nextRawBitDepth
            )
        }
        syncShaderParams()
        val cur = _uiState.value
        cameraEngine.reconfigureForProfileAndResolution(
            profile = profile,
            photoRes = matchedPhotoRes,
            videoPreset = nextVideoPreset,
            videoAspect = cur.selectedVideoAspectRatio,
            captureMode = cur.captureMode,
            rawBitDepth = nextRawBitDepth
        )
        pushCameraControls()
        persistPreferences()
    }

    fun selectPhotoResolution(option: PhotoResolutionOption) {
        if (_uiState.value.recording.isRecording) {
            showBanner("Pare a gravação antes de alterar a resolução do sensor.")
            return
        }
        preferredPhotoFraction = option.fraction
        _uiState.update { it.copy(selectedPhotoResolution = option) }
        val st = _uiState.value
        st.activeProfile?.let { profile ->
            cameraEngine.reconfigureForProfileAndResolution(
                profile = profile,
                photoRes = option,
                videoPreset = st.selectedVideoPreset,
                videoAspect = st.selectedVideoAspectRatio,
                captureMode = st.captureMode,
                rawBitDepth = st.selectedRawBitDepth
            )
        }
        showBanner("Foto RAW/JPEG: ${option.fullLabel}")
        persistPreferences()
    }

    fun selectBinningMode(mode: PixelBinningMode) {
        val targetFraction = when (mode) {
            PixelBinningMode.BIN_1X1 -> PhotoResolutionFraction.FULL
            PixelBinningMode.BIN_1X4 -> PhotoResolutionFraction.QUARTER
            PixelBinningMode.BIN_1X8 -> PhotoResolutionFraction.EIGHTH
            PixelBinningMode.BIN_1X16 -> PhotoResolutionFraction.SIXTEENTH
        }
        val match = _uiState.value.availablePhotoResolutions.firstOrNull { it.fraction == targetFraction }
        if (match != null) {
            selectPhotoResolution(match)
        }
    }

    fun selectVideoResolutionPreset(preset: VideoResolutionPreset) {
        if (_uiState.value.recording.isRecording) {
            showBanner("Pare a gravação antes de alterar o formato de vídeo.")
            return
        }
        val st = _uiState.value
        val can8k = st.telemetry.isHardware8kSupported || (st.activeProfile?.supports8k30 == true)
        if (preset.requires8kSupport && !can8k) {
            showBanner("Esta lente não suporta 8K@30 — mantendo Open Gate 4:3.")
            return
        }
        _uiState.update { it.copy(selectedVideoPreset = preset) }
        st.activeProfile?.let { profile ->
            cameraEngine.reconfigureForProfileAndResolution(profile, st.selectedPhotoResolution, preset)
        }
        val msg = when {
            preset.isOpenGate -> "Open Gate 4:3 ativo nesta câmera (${preset.targetWidth}×${preset.targetHeight})"
            preset == VideoResolutionPreset.UHD_8K_30 -> "8K@30 ativo (7680×4320 • 30fps)"
            else -> "Formato de vídeo: ${preset.label}"
        }
        showBanner(msg)
        persistPreferences()
    }

    fun toggleMacroMode() {
        val st = _uiState.value
        if (!st.telemetry.isMacroCapable) {
            showBanner("Esta câmera possui foco fixo (sem atuador para macro).")
            return
        }
        val enable = !st.isMacroEnabled
        val minFocus = st.telemetry.hardwareMinFocusDiopters.coerceAtLeast(2f)
        val macroTargetDiopters = (minFocus * 0.85f).coerceIn(1f, minFocus)

        _uiState.update { cur ->
            cur.copy(
                isMacroEnabled = enable,
                manualFocusDistance = if (enable && cur.isManualFocus) macroTargetDiopters else cur.manualFocusDistance,
                isPeakingTemporarilyActive = if (enable && cur.overlays.autoFocusPeakingOnRing) true else cur.isPeakingTemporarilyActive
            )
        }
        if (enable && st.overlays.autoFocusPeakingOnRing) {
            scheduleAutoPeakingOff()
        }
        syncShaderParams()
        pushCameraControls()
        persistPreferences()

        val minCm = (100f / minFocus).toInt().coerceAtLeast(1)
        showBanner(
            if (enable) "Macro (Foco Próximo) ATIVO — distância mínima ~${minCm}cm"
            else "Modo Macro desativado"
        )
    }

    fun jumpToClosestMacroFocus() {
        val st = _uiState.value
        if (!st.telemetry.isMacroCapable) {
            showBanner("Esta lente não possui foco próximo ajustável.")
            return
        }
        val maxD = st.telemetry.hardwareMinFocusDiopters.coerceAtLeast(2f)
        val closeFocus = (maxD * 0.94f).coerceIn(0.5f, maxD)
        _uiState.update {
            it.copy(
                isMacroEnabled = true,
                isManualFocus = true,
                ringMode = RingControlMode.FOCUS,
                manualFocusDistance = closeFocus,
                isPeakingTemporarilyActive = it.overlays.autoFocusPeakingOnRing
            )
        }
        if (st.overlays.autoFocusPeakingOnRing) scheduleAutoPeakingOff()
        syncShaderParams()
        pushCameraControls()
        val cm = (100f / closeFocus).toInt().coerceAtLeast(1)
        showBanner("Foco Manual no limite Macro (~${cm}cm • ${"%.1f".format(closeFocus)} D)")
    }

    fun selectPhotoAspectRatio(ratio: PhotoAspectRatio) {
        _uiState.update { it.copy(selectedPhotoAspectRatio = ratio) }
        showBanner("Formato Foto: ${ratio.label}")
        persistPreferences()
    }

    fun selectVideoAspectRatio(ratio: VideoAspectRatio) {
        if (_uiState.value.recording.isRecording) {
            showBanner("Pare a gravação antes de alterar a proporção do vídeo.")
            return
        }
        _uiState.update { it.copy(selectedVideoAspectRatio = ratio) }
        val st = _uiState.value
        st.activeProfile?.let { profile ->
            cameraEngine.reconfigureForProfileAndResolution(
                profile = profile,
                photoRes = st.selectedPhotoResolution,
                videoPreset = st.selectedVideoPreset,
                videoAspect = ratio
            )
        }
        showBanner("Formato Vídeo: ${ratio.label}")
        persistPreferences()
    }

    fun selectHdrMode(mode: HdrCaptureMode) {
        _uiState.update { it.copy(selectedHdrMode = mode) }
        showBanner("HDR Foto: ${mode.label}")
        persistPreferences()
    }

    fun selectPhotoDenoiseMode(mode: PhotoDenoiseMode) {
        _uiState.update { it.copy(selectedPhotoDenoiseMode = mode) }
        showBanner("Processamento: ${mode.label}")
        persistPreferences()
    }

    fun updateAstroConfig(transform: (AstroConfig) -> AstroConfig) {
        _uiState.update { it.copy(astroConfig = transform(it.astroConfig)) }
    }

    fun updateLongExposureConfig(transform: (LongExposureConfig) -> LongExposureConfig) {
        _uiState.update { it.copy(longExposureConfig = transform(it.longExposureConfig)) }
    }

    fun selectPanoramaProjection(projection: PanoramaProjection) {
        if (_uiState.value.panoramaState.isCapturing) return
        _uiState.update { it.copy(panoramaState = it.panoramaState.copy(projection = projection)) }
        showBanner("Panorama: ${projection.label}")
    }

    fun selectHdrPhotoSubMode(subMode: HdrPhotoSubMode) {
        _uiState.update { it.copy(hdrPhotoConfig = it.hdrPhotoConfig.copy(subMode = subMode)) }
        showBanner("HDR Pro: ${subMode.label} — ${subMode.description}")
        persistPreferences()
    }

    fun selectHdrPhotoStandardizer(standardizer: HdrPhotoStandardizer) {
        _uiState.update { it.copy(hdrPhotoConfig = it.hdrPhotoConfig.copy(standardizer = standardizer)) }
        showBanner("Padronizador HDR: ${standardizer.label}")
        persistPreferences()
    }

    fun toggleHdrCrossLensEqualization() {
        _uiState.update {
            it.copy(
                hdrPhotoConfig = it.hdrPhotoConfig.copy(
                    enableCrossLensEqualization = !it.hdrPhotoConfig.enableCrossLensEqualization
                )
            )
        }
        val on = _uiState.value.hdrPhotoConfig.enableCrossLensEqualization
        showBanner(if (on) "Equalização colorimétrica entre lentes: ATIVA" else "Equalização entre lentes: OFF")
    }

    fun selectHdrVideoStandard(standard: HdrVideoStandard) {
        if (_uiState.value.recording.isRecording) {
            showBanner("Finalize a gravação antes de mudar o padrão HDR Vídeo.")
            return
        }
        _uiState.update {
            it.copy(
                hdrVideoConfig = it.hdrVideoConfig.copy(standard = standard),
                selectedLogCurve = standard.transferCurve
            )
        }
        syncShaderParams()
        showBanner("HDR Vídeo: ${standard.label}")
        persistPreferences()
    }

    fun updateImagingSettings(transform: (AdvancedImagingSettings) -> AdvancedImagingSettings) {
        val next = transform(_uiState.value.imagingSettings)
        _uiState.update { it.copy(imagingSettings = next) }
        cameraEngine.updateImagingSettings(next)
        syncShaderParams()
        persistPreferences()
    }

    fun resetHdrTechGrading(tech: HdrTechnologyType) {
        updateImagingSettings { cur ->
            val updated = cur.hdrGrading.toMutableMap()
            updated[tech] = HdrTechGradingParams.defaultFor(tech)
            cur.copy(hdrGrading = updated)
        }
        showBanner("Graduação ${tech.shortBadge} restaurada para padrão.")
    }

    fun resetRadialEdgeCorrection() {
        updateImagingSettings { cur ->
            cur.copy(radialEdgeCorrection = RadialEdgeCorrectionConfig(enabled = cur.radialEdgeCorrection.enabled))
        }
        showBanner("Correção radial de bordas zerada.")
    }

    private fun sessionTopologyGroup(mode: CaptureMode): Int = when (mode) {
        CaptureMode.RAW_PHOTO, CaptureMode.RAW_VIDEO, CaptureMode.TIMELAPSE -> 0
        CaptureMode.PHOTO, CaptureMode.HDR, CaptureMode.ASTRO, CaptureMode.LONG_EXPOSURE, CaptureMode.PANORAMA -> 1
        CaptureMode.DIRECT_LOG, CaptureMode.LOG_VIDEO -> 2
        CaptureMode.HDR_VIDEO -> 3
    }

    fun selectCaptureMode(mode: CaptureMode) {
        val cur = _uiState.value
        if (cur.recording.isRecording || cur.timelapse.isRunning || cur.computationalProgress.isActive || cur.panoramaState.isCapturing) {
            showBanner("Finalize a captura atual antes de mudar de modo.")
            return
        }
        val needsReconfigure = sessionTopologyGroup(cur.captureMode) != sessionTopologyGroup(mode)
        _uiState.update { st ->
            val nextCurve = when (mode) {
                CaptureMode.HDR_VIDEO -> st.hdrVideoConfig.standard.transferCurve
                CaptureMode.DIRECT_LOG, CaptureMode.LOG_VIDEO ->
                    if (st.selectedLogCurve == LogTransferCurve.BT_709) LogTransferCurve.APPLE_LOG else st.selectedLogCurve
                else -> st.selectedLogCurve
            }
            st.copy(captureMode = mode, selectedLogCurve = nextCurve)
        }
        syncShaderParams()
        if (needsReconfigure) {
            val updated = _uiState.value
            updated.activeProfile?.let { profile ->
                cameraEngine.reconfigureForProfileAndResolution(
                    profile = profile,
                    photoRes = updated.selectedPhotoResolution,
                    videoPreset = updated.selectedVideoPreset,
                    videoAspect = updated.selectedVideoAspectRatio,
                    captureMode = mode,
                    rawBitDepth = updated.selectedRawBitDepth
                )
            }
        }
        persistPreferences()
    }

    fun selectRingMode(mode: RingControlMode) {
        val mappedParam = when (mode) {
            RingControlMode.FOCUS -> ProManualParameter.FOCUS
            RingControlMode.ZOOM_ISZ -> ProManualParameter.ZOOM
            RingControlMode.ISO -> ProManualParameter.ISO
            RingControlMode.SHUTTER -> ProManualParameter.SHUTTER
            RingControlMode.EV -> ProManualParameter.EV
            RingControlMode.WB -> ProManualParameter.WB
        }
        _uiState.update { it.copy(ringMode = mode, activeProParameter = mappedParam) }
        persistPreferences()
    }

    fun toggleProParameter(param: ProManualParameter, forceExpandVirtualTray: Boolean = false) {
        val st = _uiState.value
        val mappedRingMode = when (param) {
            ProManualParameter.FOCUS -> RingControlMode.FOCUS
            ProManualParameter.ZOOM -> RingControlMode.ZOOM_ISZ
            ProManualParameter.ISO -> RingControlMode.ISO
            ProManualParameter.SHUTTER -> RingControlMode.SHUTTER
            ProManualParameter.EV -> RingControlMode.EV
            ProManualParameter.WB -> RingControlMode.WB
        }

        // When the physical Leica ring is active, selecting an item simply arms it for ring adjustment
        // without opening the virtual popup box. Tapping the already-armed item toggles AUTO/MAN or resets.
        if (st.rootStatus.isPhysicalHardwareRingActive && !forceExpandVirtualTray) {
            if (st.activeProParameter == param && !st.isVirtualTrayExpanded) {
                when (param) {
                    ProManualParameter.FOCUS -> toggleAutoFocus()
                    ProManualParameter.ISO, ProManualParameter.SHUTTER -> toggleAutoExposure()
                    ProManualParameter.WB -> toggleAutoWb()
                    ProManualParameter.ZOOM -> if (st.zoomRatio > 1.02f) setZoomRatio(1.0f)
                    ProManualParameter.EV -> if (st.evCompensation != 0) setEvCompensation(0)
                }
            } else {
                _uiState.update {
                    it.copy(
                        activeProParameter = param,
                        ringMode = mappedRingMode,
                        isVirtualTrayExpanded = false
                    )
                }
                persistPreferences()
            }
            return
        }

        // Virtual touch mode OR explicit long-press: toggle the precision virtual tray
        _uiState.update { cur ->
            val shouldExpand = if (forceExpandVirtualTray) {
                true
            } else {
                !(cur.activeProParameter == param && cur.isVirtualTrayExpanded)
            }
            cur.copy(
                activeProParameter = param,
                ringMode = mappedRingMode,
                isVirtualTrayExpanded = shouldExpand
            )
        }
        persistPreferences()
    }

    fun collapseVirtualTray() {
        if (_uiState.value.isVirtualTrayExpanded) {
            _uiState.update { it.copy(isVirtualTrayExpanded = false) }
        }
    }

    fun setZoomRatio(zoom: Float) {
        val maxZ = _uiState.value.telemetry.hardwareMaxZoomRatio.coerceAtLeast(2f)
        val clamped = zoom.coerceIn(1.0f, maxZ)
        _uiState.update { it.copy(zoomRatio = clamped) }
        pushCameraControls()
    }

    fun setManualIso(iso: Int) {
        _uiState.update { it.copy(isManualExposure = true, manualIso = iso.coerceIn(25, 25600)) }
        pushCameraControls()
    }

    fun setManualShutter(exposureNs: Long) {
        _uiState.update {
            it.copy(
                isManualExposure = true,
                manualExposureNs = exposureNs.coerceIn(50_000L, 1_000_000_000L)
            )
        }
        pushCameraControls()
    }

    fun setEvCompensation(evTenths: Int) {
        val snappedEven = (evTenths.coerceIn(-40, 40) / 2) * 2
        _uiState.update { it.copy(isManualExposure = false, evCompensation = snappedEven) }
        pushCameraControls()
    }

    fun setManualFocusDistance(diopters: Float) {
        val maxD = _uiState.value.telemetry.hardwareMinFocusDiopters.coerceAtLeast(4f)
        val clamped = diopters.coerceIn(0f, maxD)
        _uiState.update {
            it.copy(
                isManualFocus = true,
                manualFocusDistance = clamped,
                isPeakingTemporarilyActive = it.overlays.autoFocusPeakingOnRing
            )
        }
        if (_uiState.value.overlays.autoFocusPeakingOnRing) {
            scheduleAutoPeakingOff()
        }
        syncShaderParams()
        pushCameraControls()
    }

    fun onHardwareRotaryEvent(steps: Int, sourceLabel: String) {
        if (steps == 0) return
        val unitStep = if (steps > 0) 1 else -1
        val div = _uiState.value.rootStatus.ringSensitivityDivisor.coerceIn(1, 64)
        if ((rotaryFallbackAccum > 0 && unitStep < 0) || (rotaryFallbackAccum < 0 && unitStep > 0)) {
            rotaryFallbackAccum = 0
        }
        rotaryFallbackAccum += unitStep
        val threshold = (div / 4).coerceAtLeast(1)
        if (abs(rotaryFallbackAccum) < threshold) return
        rotaryFallbackAccum = 0

        val wasConfirmed = _uiState.value.rootStatus.hasReceivedRealRingEvent
        _uiState.update { st ->
            st.copy(
                isVirtualTrayExpanded = false,
                rootStatus = st.rootStatus.copy(
                    isHardwareRotaryDetected = true,
                    hasReceivedRealRingEvent = true,
                    lastRingEventSummary = "Anel físico ($sourceLabel) → ${st.ringMode.label} (${if (unitStep > 0) "+" else ""}$unitStep)"
                )
            )
        }
        if (!wasConfirmed) {
            persistPreferences()
        }
        onRingDelta(unitStep, fromPhysicalRing = true)
    }

    fun onVolumeKeyStep(steps: Int) {
        if (steps == 0) return
        val st = _uiState.value
        if (st.rootStatus.isPhysicalHardwareRingActive) {
            onRingDelta(steps, fromPhysicalRing = false)
            return
        }
        val targetMode = when (st.activeProParameter) {
            ProManualParameter.FOCUS -> RingControlMode.FOCUS
            ProManualParameter.ZOOM -> RingControlMode.ZOOM_ISZ
            ProManualParameter.ISO -> RingControlMode.ISO
            ProManualParameter.SHUTTER -> RingControlMode.SHUTTER
            ProManualParameter.EV -> RingControlMode.EV
            ProManualParameter.WB -> RingControlMode.WB
            null -> RingControlMode.EV
        }
        _uiState.update { it.copy(ringMode = targetMode) }
        onRingDelta(steps, fromPhysicalRing = false)
    }

    fun onRingDelta(steps: Int, fromPhysicalRing: Boolean = false) {
        if (steps == 0) return
        val st = _uiState.value
        val newAngle = (st.ringVisualAngleDeg + steps * 9f) % 360f

        when (st.ringMode) {
            RingControlMode.FOCUS -> {
                val maxDiopters = st.telemetry.hardwareMinFocusDiopters.coerceAtLeast(4f)
                val stepDiopters = if (st.isMacroEnabled) {
                    (maxDiopters / 130f).coerceAtLeast(0.04f)
                } else {
                    (maxDiopters / 85f).coerceAtLeast(0.08f)
                }
                val nextFocus = (st.manualFocusDistance + steps * stepDiopters).coerceIn(0f, maxDiopters)
                _uiState.update {
                    it.copy(
                        isManualFocus = true,
                        manualFocusDistance = nextFocus,
                        ringVisualAngleDeg = newAngle,
                        isPeakingTemporarilyActive = it.overlays.autoFocusPeakingOnRing
                    )
                }
                if (st.overlays.autoFocusPeakingOnRing) {
                    scheduleAutoPeakingOff()
                }
                syncShaderParams()
            }

            RingControlMode.ZOOM_ISZ -> {
                val maxZoom = st.telemetry.hardwareMaxZoomRatio.coerceAtLeast(2f)
                val nextZoom = (st.zoomRatio + steps * 0.06f).coerceIn(1.0f, maxZoom)
                _uiState.update {
                    it.copy(
                        zoomRatio = nextZoom,
                        ringVisualAngleDeg = newAngle,
                        isRingZoomHudVisible = fromPhysicalRing
                    )
                }
                if (fromPhysicalRing) {
                    scheduleZoomHudAutoHide()
                }
            }

            RingControlMode.ISO -> {
                val curIdx = ISO_STOPS.indices.minByOrNull { abs(ISO_STOPS[it] - st.manualIso) } ?: 6
                val nextIdx = (curIdx + steps).coerceIn(0, ISO_STOPS.lastIndex)
                _uiState.update {
                    it.copy(
                        isManualExposure = true,
                        manualIso = ISO_STOPS[nextIdx],
                        ringVisualAngleDeg = newAngle
                    )
                }
            }

            RingControlMode.SHUTTER -> {
                val curIdx = SHUTTER_STOPS_NS.indices.minByOrNull { abs(SHUTTER_STOPS_NS[it] - st.manualExposureNs) } ?: 8
                val nextIdx = (curIdx + steps).coerceIn(0, SHUTTER_STOPS_NS.lastIndex)
                _uiState.update {
                    it.copy(
                        isManualExposure = true,
                        manualExposureNs = SHUTTER_STOPS_NS[nextIdx],
                        ringVisualAngleDeg = newAngle
                    )
                }
            }

            RingControlMode.EV -> {
                val unitStep = if (steps > 0) 1 else -1
                if (fromPhysicalRing) {
                    val nowMs = System.currentTimeMillis()
                    if ((nowMs - lastEvStepTimeMs) < 45L) {
                        return
                    }
                    // Absorb a single opposite-sign bounce tick within 350ms of active turning
                    if (lastEvDirection != 0 && unitStep != lastEvDirection && (nowMs - lastEvStepTimeMs) < 350L) {
                        evReversalCount++
                        if (evReversalCount < 2) {
                            return
                        }
                    }
                    evReversalCount = 0
                    lastEvDirection = unitStep
                    lastEvStepTimeMs = nowMs
                }
                // Step strictly in +-0.2 EV increments (-4.0 left -> 0.0 center -> +4.0 right)
                val currentEven = (st.evCompensation / 2) * 2
                val nextEv = (currentEven + unitStep * 2).coerceIn(-40, 40)
                _uiState.update {
                    it.copy(
                        isManualExposure = false,
                        evCompensation = nextEv,
                        ringVisualAngleDeg = newAngle
                    )
                }
            }

            RingControlMode.WB -> {
                val nextK = (st.manualWbKelvin + steps * 50).coerceIn(2400, 9500)
                _uiState.update {
                    it.copy(
                        isManualWb = true,
                        manualWbKelvin = nextK,
                        ringVisualAngleDeg = newAngle
                    )
                }
                syncShaderParams()
            }
        }

        if (fromPhysicalRing) {
            if (st.overlays.hapticFeedback) {
                triggerHardwareDetentHaptic()
            }
            _uiState.update {
                it.copy(
                    rootStatus = it.rootStatus.copy(
                        lastRingEventSummary = "Anel físico → ${it.ringMode.label} (${if (steps > 0) "+" else ""}$steps)"
                    )
                )
            }
        }
        pushCameraControls()
    }

    private fun triggerHardwareDetentHaptic() {
        runCatching {
            val app = getApplication<Application>()
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(8L, 120))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(8L)
            }
        }
    }

    private fun scheduleAutoPeakingOff() {
        peakingAutoOffJob?.cancel()
        peakingAutoOffJob = viewModelScope.launch {
            delay(2000L)
            _uiState.update { it.copy(isPeakingTemporarilyActive = false) }
            syncShaderParams()
        }
    }

    private fun scheduleZoomHudAutoHide() {
        zoomHudAutoHideJob?.cancel()
        zoomHudAutoHideJob = viewModelScope.launch {
            delay(1600L)
            _uiState.update { it.copy(isRingZoomHudVisible = false) }
        }
    }

    fun toggleAutoExposure() {
        _uiState.update { it.copy(isManualExposure = !it.isManualExposure) }
        pushCameraControls()
    }

    fun toggleAutoFocus() {
        _uiState.update { it.copy(isManualFocus = !it.isManualFocus) }
        pushCameraControls()
    }

    fun toggleAutoWb() {
        _uiState.update { it.copy(isManualWb = !it.isManualWb) }
        syncShaderParams()
        pushCameraControls()
    }

    fun setWhiteBalance(kelvin: Int, tint: Int, manual: Boolean = true) {
        _uiState.update {
            it.copy(
                isManualWb = manual,
                manualWbKelvin = kelvin.coerceIn(2400, 9500),
                manualWbTint = tint.coerceIn(-60, 60)
            )
        }
        syncShaderParams()
        pushCameraControls()
    }

    fun onShutterPressed() {
        val st = _uiState.value
        when (st.captureMode) {
            CaptureMode.PHOTO -> {
                if (st.computationalProgress.isActive || st.isCapturingPhoto) return
                captureComputationalPhoto()
            }

            CaptureMode.HDR -> {
                if (st.computationalProgress.isActive || st.isCapturingPhoto) return
                captureAdvancedHdrPhoto()
            }

            CaptureMode.RAW_PHOTO -> {
                if (st.isCapturingPhoto) return
                _uiState.update { it.copy(isCapturingPhoto = true) }
                cameraEngine.captureRawPhoto(
                    saveDng = st.overlays.saveDng,
                    saveJpeg = st.overlays.saveJpeg,
                    multiFrameStack = st.overlays.multiFrameRawStack,
                    targetPhotoRes = st.selectedPhotoResolution,
                    rawCompanionFormat = st.overlays.rawCompanionFormat,
                    rawCompressionMode = st.overlays.rawCompressionMode,
                    photoOutputFormat = st.overlays.photoOutputFormat
                )
            }

            CaptureMode.ASTRO -> {
                if (st.computationalProgress.isActive) {
                    stopOrFinishComputationalCapture()
                } else {
                    captureDualLayerAstro()
                }
            }

            CaptureMode.LONG_EXPOSURE -> {
                if (st.computationalProgress.isActive) {
                    stopOrFinishComputationalCapture()
                } else {
                    startLongExposureCapture()
                }
            }

            CaptureMode.PANORAMA -> {
                if (st.panoramaState.isCapturing) {
                    finishAndStitchPanorama()
                } else {
                    startPanoramaSession()
                }
            }

            CaptureMode.HDR_VIDEO -> {
                if (st.recording.isRecording) stopActiveRecording() else startHdrVideo()
            }

            CaptureMode.RAW_VIDEO -> {
                if (st.recording.isRecording) stopActiveRecording() else startRawVideo()
            }

            CaptureMode.DIRECT_LOG, CaptureMode.LOG_VIDEO -> {
                if (st.recording.isRecording) stopActiveRecording() else startDirectOrLogVideo()
            }

            CaptureMode.TIMELAPSE -> {
                if (st.timelapse.isRunning) stopTimelapse() else startTimelapse()
            }
        }
    }

    fun stopOrFinishComputationalCapture() {
        val st = _uiState.value
        if (st.panoramaState.isCapturing) {
            finishAndStitchPanorama()
            return
        }
        if (st.computationalProgress.isActive) {
            longExposureStopRequested.set(true)
        }
    }

    fun cancelComputationalCapture() {
        longExposureStopRequested.set(true)
        computationalJob?.cancel()
        computationalJob = null
        panoramaEngine.clear()
        isCapturingPanoramaTile.set(false)
        _uiState.update {
            it.copy(
                isCapturingPhoto = false,
                computationalProgress = ComputationalProgress(),
                panoramaState = PanoramaTelemetry(projection = it.panoramaState.projection)
            )
        }
        showBanner("Captura computacional cancelada.")
    }

    private fun captureComputationalPhoto() {
        val st = _uiState.value
        val hdr = st.selectedHdrMode
        val denoise = st.selectedPhotoDenoiseMode
        val aspect = st.selectedPhotoAspectRatio
        val focal = st.activeProfile?.focalLengthMm ?: 23

        longExposureStopRequested.set(false)
        computationalJob?.cancel()
        computationalJob = viewModelScope.launch {
            val isBracketHdr = hdr != HdrCaptureMode.SDR
            val totalFrames = if (isBracketHdr) 3 + (if (denoise != PhotoDenoiseMode.STANDARD) 2 else 0) else denoise.burstCount
            _uiState.update {
                it.copy(
                    isCapturingPhoto = true,
                    computationalProgress = ComputationalProgress(
                        isActive = true,
                        title = "Foto ${hdr.shortBadge} • ${denoise.shortBadge}",
                        phaseLabel = "Capturando quadros...",
                        framesCompleted = 0,
                        framesTarget = totalFrames,
                        canStopEarly = false
                    )
                )
            }

            val capturedBitmaps = mutableListOf<android.graphics.Bitmap>()
            try {
                if (isBracketHdr) {
                    val evOffsets = if (denoise == PhotoDenoiseMode.LOW_LIGHT_NIGHT) {
                        listOf(-14, 0, 0, +16, +24)
                    } else if (denoise == PhotoDenoiseMode.MULTI_FRAME_DENOISE) {
                        listOf(-20, 0, 0, 0, +16)
                    } else {
                        listOf(-20, 0, +16)
                    }
                    for ((idx, ev) in evOffsets.withIndex()) {
                        if (!isActive) break
                        _uiState.update { cur ->
                            cur.copy(
                                computationalProgress = cur.computationalProgress.copy(
                                    phaseLabel = "Bracket ${if (ev >= 0) "+" else ""}${"%.1f".format(ev / 10f)} EV",
                                    framesCompleted = idx + 1,
                                    framesTarget = evOffsets.size
                                )
                            )
                        }
                        val bmp = cameraEngine.captureComputationalFrameBitmap(
                            evTenthsOverride = ev,
                            maxLongEdge = 2560
                        )
                        if (bmp != null) capturedBitmaps += bmp
                        delay(70L)
                    }
                } else {
                    val burst = denoise.burstCount.coerceAtLeast(1)
                    val evTarget = if (denoise == PhotoDenoiseMode.LOW_LIGHT_NIGHT) (st.evCompensation + 8).coerceIn(-40, 40) else null
                    for (i in 0 until burst) {
                        if (!isActive) break
                        _uiState.update { cur ->
                            cur.copy(
                                computationalProgress = cur.computationalProgress.copy(
                                    phaseLabel = if (denoise == PhotoDenoiseMode.LOW_LIGHT_NIGHT) "Low Light ${i + 1}/$burst" else "MFNR ${i + 1}/$burst",
                                    framesCompleted = i + 1,
                                    framesTarget = burst
                                )
                            )
                        }
                        val bmp = cameraEngine.captureComputationalFrameBitmap(
                            evTenthsOverride = evTarget,
                            maxLongEdge = 2560
                        )
                        if (bmp != null) capturedBitmaps += bmp
                        delay(45L)
                    }
                }

                if (capturedBitmaps.isEmpty()) {
                    showBanner("Não foi possível capturar quadros para Foto.")
                    return@launch
                }

                _uiState.update { cur ->
                    cur.copy(
                        computationalProgress = cur.computationalProgress.copy(
                            phaseLabel = "Processando fusão ${hdr.shortBadge}..."
                        )
                    )
                }

                val outFmt = _uiState.value.overlays.photoOutputFormat
                val imgCfg = _uiState.value.imagingSettings
                val hwDistCoeffs = cameraEngine.getHardwareLensDistortion()
                val finalBitmap = withContext(Dispatchers.Default) {
                    val processed = when {
                        isBracketHdr -> {
                            // If MFNR/Night collected extra 0EV frames, pre-denoise the mid exposure
                            if (capturedBitmaps.size >= 5) {
                                val midClean = ComputationalPhotoProcessor.fuseMultiFrameDenoise(
                                    listOf(capturedBitmaps[1], capturedBitmaps[2]),
                                    isLowLightNight = denoise == PhotoDenoiseMode.LOW_LIGHT_NIGHT
                                )
                                val merged = ComputationalPhotoProcessor.fuseHdrAndUltraHdr(
                                    listOf(capturedBitmaps.first(), midClean, capturedBitmaps.last()),
                                    hdrMode = hdr
                                )
                                if (midClean !== merged) midClean.recycle()
                                merged
                            } else {
                                ComputationalPhotoProcessor.fuseHdrAndUltraHdr(capturedBitmaps, hdrMode = hdr)
                            }
                        }
                        capturedBitmaps.size > 1 || denoise == PhotoDenoiseMode.LOW_LIGHT_NIGHT -> {
                            ComputationalPhotoProcessor.fuseMultiFrameDenoise(
                                capturedBitmaps,
                                isLowLightNight = denoise == PhotoDenoiseMode.LOW_LIGHT_NIGHT
                            )
                        }
                        else -> capturedBitmaps.first().copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                    }
                    val cropped = ComputationalPhotoProcessor.cropBitmapToAspectRatio(processed, aspect.landscapeRatio)
                    if (cropped !== processed) processed.recycle()
                    val finished = AdvancedImagingPipeline.applyPhotoPostProcessing(
                        source = cropped,
                        outputFormat = outFmt,
                        settings = imgCfg,
                        focalLengthMm = focal,
                        lensDistortionCoeffs = hwDistCoeffs,
                        skipOpticalDistortionIfHardwareApplied = true
                    )
                    if (finished !== cropped && !cropped.isRecycled) cropped.recycle()
                    finished
                }

                val ts = storageRepo.createTimestampTag()
                val hdrTag = when (hdr) {
                    HdrCaptureMode.ULTRA_HDR -> "UHDR"
                    HdrCaptureMode.DOLBY_VISION -> "DOLBY"
                    HdrCaptureMode.HDR_MULTI_FRAME -> "HDR"
                    HdrCaptureMode.SDR -> when (denoise) {
                        PhotoDenoiseMode.LOW_LIGHT_NIGHT -> "NOITE"
                        PhotoDenoiseMode.MULTI_FRAME_DENOISE -> "MFNR"
                        PhotoDenoiseMode.STANDARD -> "FOTO"
                    }
                }
                val aspectTag = aspect.shortBadge.replace(":", "x")
                val isJxl = outFmt == com.example.model.PhotoOutputFormat.JXL_444
                val bitsTag = if (isJxl) "16b" else when (hdr) {
                    HdrCaptureMode.ULTRA_HDR, HdrCaptureMode.DOLBY_VISION -> "10b"
                    else -> "8b"
                }
                val fileName = "PL_${focal}mm_${hdrTag}_${aspectTag}_${finalBitmap.width}x${finalBitmap.height}_${bitsTag}_444_$ts.${outFmt.extension}"
                val outFile = File(storageRepo.getAppCaptureDirectory(), fileName)

                val saved = withContext(Dispatchers.IO) {
                    val ok = ComputationalPhotoProcessor.writePhotoOutputFile(
                        bitmap = finalBitmap,
                        outFile = outFile,
                        format = outFmt,
                        quality = 96
                    )
                    if (ok) {
                        val activeProf = _uiState.value.activeProfile
                        val colorBits = if (isJxl) {
                            16
                        } else {
                            when (hdr) {
                                HdrCaptureMode.ULTRA_HDR, HdrCaptureMode.DOLBY_VISION -> 10
                                else -> 8
                            }
                        }
                        storageRepo.recordCaptureMetadata(
                            fileName = fileName,
                            colorBitDepthPerChannel = colorBits,
                            hasDcg = activeProf?.isDcgLofic == true,
                            hasLofic = activeProf?.hasHardwareLofic == true,
                            lensName = "${focal}mm",
                            resolution = "${finalBitmap.width}x${finalBitmap.height}"
                        )
                        if (isJxl) {
                            storageRepo.publishJxlToMediaStore(outFile, fileName)
                        } else {
                            storageRepo.publishJpegToMediaStore(outFile, fileName)
                        }
                    }
                    ok
                }
                finalBitmap.recycle()

                if (saved) {
                    val fmtLabel = if (isJxl) "JXL 16b 4:4:4" else "JPG 4:4:4"
                    showBanner("Foto ${hdr.shortBadge} $fmtLabel (${aspect.shortBadge}) salva: $fileName")
                    refreshGallery()
                } else {
                    showBanner("Erro ao salvar foto processada.")
                }
            } finally {
                capturedBitmaps.forEach { if (!it.isRecycled) it.recycle() }
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = false,
                        computationalProgress = ComputationalProgress()
                    )
                }
            }
        }
    }

    /**
     * Dedicated Two-Layer Computational HDR Pro Pipeline (CaptureMode.HDR):
     * Layer 1: Sensor-heterogeneous burst (Wide DCG+LOFIC vs UW/Tele DCG-only) -> Linear Master Buffer
     * Layer 2: Cross-Lens Equalization -> Ultra HDR (ISO 21496-1 Gainmap) / Dolby 8.4 / Leitz Filmic (ACES/AgX)
     */
    private fun captureAdvancedHdrPhoto() {
        val st = _uiState.value
        val cfg = st.hdrPhotoConfig
        val profile = st.activeProfile
        val focal = profile?.focalLengthMm ?: 23
        val hasLofic = profile?.hasHardwareLofic == true
        val hasDcg = profile?.isDcgLofic == true
        val aspect = st.selectedPhotoAspectRatio

        val plan = HdrPipelineEngine.buildCapturePlan(
            subMode = cfg.subMode,
            hasHardwareLofic = hasLofic,
            isTripodStable = cfg.isTripodStableDetected
        )

        longExposureStopRequested.set(false)
        computationalJob?.cancel()
        computationalJob = viewModelScope.launch {
            val capturedBitmaps = mutableListOf<android.graphics.Bitmap>()
            var nightAccumulator: NightExtremeStreamingAccumulator? = null
            var finalBitmap: android.graphics.Bitmap? = null
            try {
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = true,
                        computationalProgress = ComputationalProgress(
                            isActive = true,
                            title = "${cfg.subMode.label} • ${cfg.standardizer.shortBadge}",
                            phaseLabel = plan.strategySummary,
                            framesCompleted = 0,
                            framesTarget = plan.frames.size,
                            canStopEarly = cfg.subMode == HdrPhotoSubMode.NIGHT_EXTREME
                        )
                    )
                }

                // Memory-safe resolution budget per sub-mode to eliminate OOM on 256MB/512MB heaps
                val targetLongEdge = when (cfg.subMode) {
                    HdrPhotoSubMode.HDR_ZSL -> 2560
                    HdrPhotoSubMode.MOTION_LIGHT, HdrPhotoSubMode.RELIGHT_3D -> 2048
                    HdrPhotoSubMode.NIGHT_EXTREME -> 1920
                }
                val isStreamingNight = cfg.subMode == HdrPhotoSubMode.NIGHT_EXTREME
                if (isStreamingNight) {
                    nightAccumulator = NightExtremeStreamingAccumulator(isTripodMode = plan.isTripodMode)
                }
                var framesCapturedCount = 0

                for ((idx, req) in plan.frames.withIndex()) {
                    if (!isActive || longExposureStopRequested.get()) break
                    _uiState.update { cur ->
                        cur.copy(
                            computationalProgress = cur.computationalProgress.copy(
                                phaseLabel = "${req.label} (${idx + 1}/${plan.frames.size})",
                                framesCompleted = idx + 1,
                                framesTarget = plan.frames.size
                            )
                        )
                    }
                    val bmp = cameraEngine.captureComputationalFrameBitmap(
                        evTenthsOverride = req.evTenths,
                        maxLongEdge = targetLongEdge,
                        timeoutMs = if (isStreamingNight) 6500L else 4500L
                    )
                    if (bmp != null) {
                        framesCapturedCount++
                        if (isStreamingNight && nightAccumulator != null) {
                            withContext(Dispatchers.Default) {
                                nightAccumulator.addFrame(bmp, req)
                            }
                            if (!bmp.isRecycled) bmp.recycle()
                        } else {
                            capturedBitmaps += bmp
                        }
                    }
                    delay(if (cfg.subMode == HdrPhotoSubMode.HDR_ZSL) 40L else 60L)
                }

                if (framesCapturedCount == 0) {
                    showBanner("Não foi possível capturar quadros para ${cfg.subMode.label}.")
                    return@launch
                }

                _uiState.update { cur ->
                    cur.copy(
                        computationalProgress = cur.computationalProgress.copy(
                            phaseLabel = "Fusão Linear 16F → ${cfg.standardizer.shortBadge}...",
                            canStopEarly = false
                        )
                    )
                }

                val outFmt = _uiState.value.overlays.photoOutputFormat
                val imgCfg = _uiState.value.imagingSettings
                val hdrGrading = imgCfg.gradingFor(cfg.standardizer)
                val hwDistCoeffs = cameraEngine.getHardwareLensDistortion()
                val effectivePlan = plan.copy(frames = plan.frames.take(framesCapturedCount))
                val mergedBitmap = withContext(Dispatchers.Default) {
                    val standardized = if (isStreamingNight && nightAccumulator != null) {
                        val res = nightAccumulator.buildStandardizedBitmap(
                            standardizer = cfg.standardizer,
                            focalLengthMm = focal,
                            hasHardwareLofic = hasLofic,
                            enableCrossLensEqualization = cfg.enableCrossLensEqualization,
                            grading = hdrGrading
                        )
                        nightAccumulator.release()
                        nightAccumulator = null
                        res
                    } else {
                        val res = HdrPipelineEngine.processCapturedFrames(
                            bitmaps = capturedBitmaps,
                            plan = effectivePlan,
                            standardizer = cfg.standardizer,
                            focalLengthMm = focal,
                            enableCrossLensEqualization = cfg.enableCrossLensEqualization,
                            grading = hdrGrading
                        )
                        // Release all burst frames immediately before cropping & encoding to keep RAM minimal
                        capturedBitmaps.forEach { if (!it.isRecycled) it.recycle() }
                        capturedBitmaps.clear()
                        res
                    } ?: return@withContext null

                    val cropped = ComputationalPhotoProcessor.cropBitmapToAspectRatio(standardized, aspect.landscapeRatio)
                    if (cropped !== standardized) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && standardized.hasGainmap()) {
                            runCatching { cropped.gainmap = standardized.gainmap }
                        }
                        if (!standardized.isRecycled) standardized.recycle()
                    }
                    val polished = AdvancedImagingPipeline.applyPhotoPostProcessing(
                        source = cropped,
                        outputFormat = outFmt,
                        settings = imgCfg,
                        focalLengthMm = focal,
                        lensDistortionCoeffs = hwDistCoeffs,
                        skipOpticalDistortionIfHardwareApplied = true
                    )
                    if (polished !== cropped && !cropped.isRecycled) cropped.recycle()
                    polished
                }

                if (mergedBitmap == null) {
                    showBanner("Falha na fusão HDR Pro (${cfg.subMode.label}).")
                    return@launch
                }
                finalBitmap = mergedBitmap

                val ts = storageRepo.createTimestampTag()
                val subTag = when (cfg.subMode) {
                    HdrPhotoSubMode.HDR_ZSL -> "HDRZSL"
                    HdrPhotoSubMode.MOTION_LIGHT -> "MOTLUZ"
                    HdrPhotoSubMode.NIGHT_EXTREME -> "NIGHTHDR"
                    HdrPhotoSubMode.RELIGHT_3D -> "RELIGHT3D"
                }
                val stdTag = when (cfg.standardizer) {
                    HdrPhotoStandardizer.ULTRA_HDR_ISO21496 -> "UHDR"
                    HdrPhotoStandardizer.DOLBY_VISION_P84 -> "DOLBY84"
                    HdrPhotoStandardizer.CUSTOM_FILMIC_ACES -> "FILMIC"
                }
                val dcgTag = when {
                    hasLofic -> "DCG_LOFIC"
                    hasDcg -> "DCG"
                    else -> "STD"
                }
                val isJxl = outFmt == com.example.model.PhotoOutputFormat.JXL_444
                val colorBits = when {
                    isJxl -> 16
                    cfg.standardizer != HdrPhotoStandardizer.CUSTOM_FILMIC_ACES -> 10
                    else -> 8
                }
                val fileName = "PL_${focal}mm_${subTag}_${stdTag}_${mergedBitmap.width}x${mergedBitmap.height}_${dcgTag}_${colorBits}b_$ts.${outFmt.extension}"
                val outFile = File(storageRepo.getAppCaptureDirectory(), fileName)

                val saved = withContext(Dispatchers.IO) {
                    val ok = HdrPipelineEngine.writeHdrPhotoOutput(
                        bitmap = mergedBitmap,
                        outFile = outFile,
                        format = outFmt,
                        standardizer = cfg.standardizer,
                        quality = 96
                    )
                    if (ok) {
                        storageRepo.recordCaptureMetadata(
                            fileName = fileName,
                            colorBitDepthPerChannel = colorBits,
                            hasDcg = hasDcg,
                            hasLofic = hasLofic,
                            lensName = "${focal}mm",
                            resolution = "${mergedBitmap.width}x${mergedBitmap.height}"
                        )
                        if (isJxl) storageRepo.publishJxlToMediaStore(outFile, fileName)
                        else storageRepo.publishJpegToMediaStore(outFile, fileName)
                    }
                    ok
                }

                if (saved) {
                    showBanner("${cfg.subMode.label} (${cfg.standardizer.shortBadge}) salvo: $fileName")
                    refreshGallery()
                } else {
                    showBanner("Falha ao gravar foto HDR Pro (${cfg.subMode.label}).")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                showBanner("Erro no HDR Pro (${cfg.subMode.shortBadge}): ${t.message ?: t.javaClass.simpleName}")
            } finally {
                nightAccumulator?.release()
                capturedBitmaps.forEach { if (!it.isRecycled) it.recycle() }
                capturedBitmaps.clear()
                finalBitmap?.let { if (!it.isRecycled) it.recycle() }
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = false,
                        computationalProgress = ComputationalProgress()
                    )
                }
            }
        }
    }

    private fun captureDualLayerAstro() {
        val st = _uiState.value
        val cfg = st.astroConfig
        val focal = st.activeProfile?.focalLengthMm ?: 23
        val npfMaxSec = ComputationalPhotoProcessor.computeNpfMaxShutterSec(focal)
        // Clamp per-frame exposure strictly to NPF anti-star-trail limit (in ns, capped to responsive mobile hardware time)
        val skyExposureSec = npfMaxSec.coerceIn(1.0f, 4.0f)
        val skyExposureNs = (skyExposureSec * 1_000_000_000.0).roundToLong()
        val skyIso = if (st.isManualExposure) st.manualIso.coerceIn(400, 6400) else 1600
        val fgFramesCount = if (cfg.foregroundDualExposure) 3 else 0
        val totalTarget = cfg.skyFrameCount + fgFramesCount

        longExposureStopRequested.set(false)
        computationalJob?.cancel()
        computationalJob = viewModelScope.launch {
            val skyBitmaps = mutableListOf<android.graphics.Bitmap>()
            val fgBitmaps = mutableListOf<android.graphics.Bitmap>()
            try {
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = true,
                        computationalProgress = ComputationalProgress(
                            isActive = true,
                            title = "Astrofoto Dupla Camada (NPF ≤ ${"%.1f".format(npfMaxSec)}s)",
                            phaseLabel = "Céu sem arrasto 1/${cfg.skyFrameCount}...",
                            framesCompleted = 0,
                            framesTarget = totalTarget,
                            canStopEarly = true
                        )
                    )
                }

                if (cfg.saveDngReference) {
                    cameraEngine.captureRawPhoto(
                        saveDng = true,
                        saveJpeg = false,
                        multiFrameStack = false,
                        targetPhotoRes = st.selectedPhotoResolution
                    )
                    delay(350L)
                }

                // Layer 1: Star-sharp NPF sky frames
                for (i in 0 until cfg.skyFrameCount) {
                    if (!isActive || longExposureStopRequested.get()) break
                    _uiState.update { cur ->
                        cur.copy(
                            computationalProgress = cur.computationalProgress.copy(
                                phaseLabel = "Céu (NPF ${"%.1f".format(skyExposureSec)}s • ISO $skyIso) ${i + 1}/${cfg.skyFrameCount}",
                                framesCompleted = i + 1
                            )
                        )
                    }
                    val bmp = cameraEngine.captureComputationalFrameBitmap(
                        exposureNsOverride = skyExposureNs,
                        isoOverride = skyIso,
                        maxLongEdge = 2200,
                        timeoutMs = 7500L
                    )
                    if (bmp != null) skyBitmaps += bmp
                }

                // Layer 2: Dedicated well-exposed foreground (mountains, trees, horizon)
                if (cfg.foregroundDualExposure && isActive && skyBitmaps.isNotEmpty()) {
                    for (j in 0 until fgFramesCount) {
                        if (!isActive || longExposureStopRequested.get()) break
                        _uiState.update { cur ->
                            cur.copy(
                                computationalProgress = cur.computationalProgress.copy(
                                    phaseLabel = "Primeiro Plano (+${"%.1f".format(cfg.foregroundEvBoostTenths / 10f)} EV) ${j + 1}/$fgFramesCount",
                                    framesCompleted = skyBitmaps.size + j + 1
                                )
                            )
                        }
                        val bmp = cameraEngine.captureComputationalFrameBitmap(
                            evTenthsOverride = cfg.foregroundEvBoostTenths,
                            maxLongEdge = 2200,
                            timeoutMs = 6500L
                        )
                        if (bmp != null) fgBitmaps += bmp
                    }
                }

                if (skyBitmaps.isEmpty()) {
                    showBanner("Astrofoto cancelada: nenhum quadro de céu capturado.")
                    return@launch
                }

                _uiState.update { cur ->
                    cur.copy(
                        computationalProgress = cur.computationalProgress.copy(
                            phaseLabel = "Alinhando estrelas + fundindo horizonte...",
                            canStopEarly = false
                        )
                    )
                }

                val result = withContext(Dispatchers.Default) {
                    ComputationalPhotoProcessor.processDualLayerAstro(skyBitmaps, fgBitmaps)
                }

                val ts = storageRepo.createTimestampTag()
                val outFmt = _uiState.value.overlays.photoOutputFormat
                val isJxl = outFmt == com.example.model.PhotoOutputFormat.JXL_444
                val fileName = "PL_${focal}mm_ASTRO_${skyBitmaps.size}f_${result.width}x${result.height}_${if (isJxl) "16b" else "8b"}_444_$ts.${outFmt.extension}"
                val outFile = File(storageRepo.getAppCaptureDirectory(), fileName)
                val ok = withContext(Dispatchers.IO) {
                    val written = ComputationalPhotoProcessor.writePhotoOutputFile(result, outFile, outFmt, quality = 97)
                    if (written) {
                        storageRepo.recordCaptureMetadata(
                            fileName = fileName,
                            colorBitDepthPerChannel = if (isJxl) 16 else 8,
                            hasDcg = _uiState.value.activeProfile?.isDcgLofic == true,
                            hasLofic = _uiState.value.activeProfile?.hasHardwareLofic == true,
                            lensName = "${focal}mm",
                            resolution = "${result.width}x${result.height}"
                        )
                        if (isJxl) storageRepo.publishJxlToMediaStore(outFile, fileName)
                        else storageRepo.publishJpegToMediaStore(outFile, fileName)
                    }
                    written
                }
                result.recycle()

                if (ok) {
                    showBanner("Astrofoto salva (${skyBitmaps.size} céu + ${fgBitmaps.size} solo): $fileName")
                    refreshGallery()
                }
            } finally {
                skyBitmaps.forEach { if (!it.isRecycled) it.recycle() }
                fgBitmaps.forEach { if (!it.isRecycled) it.recycle() }
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = false,
                        computationalProgress = ComputationalProgress()
                    )
                }
            }
        }
    }

    private fun startLongExposureCapture() {
        val st = _uiState.value
        val cfg = st.longExposureConfig
        val focal = st.activeProfile?.focalLengthMm ?: 23
        val targetSec = cfg.targetDurationSec

        longExposureStopRequested.set(false)
        computationalJob?.cancel()
        computationalJob = viewModelScope.launch {
            val accumulator = ComputationalPhotoProcessor.LongExposureAccumulator(cfg.mode)
            val startMs = System.currentTimeMillis()
            val estTargetFrames = if (targetSec > 0) (targetSec * 3).coerceIn(6, 90) else 0

            _uiState.update {
                it.copy(
                    isCapturingPhoto = true,
                    computationalProgress = ComputationalProgress(
                        isActive = true,
                        title = cfg.mode.label,
                        phaseLabel = "Acumulando luz (toque Parar para concluir)...",
                        framesCompleted = 0,
                        framesTarget = estTargetFrames,
                        canStopEarly = true
                    )
                )
            }

            try {
                while (isActive && !longExposureStopRequested.get()) {
                    val bmp = cameraEngine.captureComputationalFrameBitmap(
                        maxLongEdge = 2048,
                        timeoutMs = 4000L
                    )
                    if (bmp != null) {
                        val count = withContext(Dispatchers.Default) {
                            accumulator.addFrame(bmp)
                        }
                        bmp.recycle()
                        val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000f)
                        _uiState.update { cur ->
                            cur.copy(
                                computationalProgress = cur.computationalProgress.copy(
                                    phaseLabel = "${"%.1f".format(elapsedSec)}s • $count quadros fundidos",
                                    framesCompleted = count
                                )
                            )
                        }
                        if (count >= 120) break
                    } else {
                        delay(120L)
                    }
                    if (targetSec > 0 && (System.currentTimeMillis() - startMs) >= targetSec * 1000L) {
                        break
                    }
                    delay(if (cfg.mode == LongExposureMode.SILKY_WATER_ND) 90L else 120L)
                }

                if (accumulator.framesAccumulated == 0) {
                    showBanner("Nenhum quadro acumulado.")
                    return@launch
                }

                _uiState.update { cur ->
                    cur.copy(
                        computationalProgress = cur.computationalProgress.copy(
                            phaseLabel = "Finalizando ${cfg.mode.shortBadge}...",
                            canStopEarly = false
                        )
                    )
                }

                val finalBitmap = withContext(Dispatchers.Default) {
                    accumulator.buildFinalBitmap()
                }
                if (finalBitmap != null) {
                    val ts = storageRepo.createTimestampTag()
                    val modeTag = when (cfg.mode) {
                        LongExposureMode.SILKY_WATER_ND -> "ND_AGUA"
                        LongExposureMode.STAR_TRAILS -> "STARTR"
                        LongExposureMode.LIGHT_PAINTING -> "LIGHTP"
                        LongExposureMode.CITY_LIGHT_TRAILS -> "TRAILS"
                    }
                    val outFmt = _uiState.value.overlays.photoOutputFormat
                    val isJxl = outFmt == com.example.model.PhotoOutputFormat.JXL_444
                    val fileName = "PL_${focal}mm_${modeTag}_${accumulator.framesAccumulated}f_${finalBitmap.width}x${finalBitmap.height}_${if (isJxl) "16b" else "8b"}_444_$ts.${outFmt.extension}"
                    val outFile = File(storageRepo.getAppCaptureDirectory(), fileName)
                    val ok = withContext(Dispatchers.IO) {
                        val written = ComputationalPhotoProcessor.writePhotoOutputFile(finalBitmap, outFile, outFmt, quality = 96)
                        if (written) {
                            storageRepo.recordCaptureMetadata(
                                fileName = fileName,
                                colorBitDepthPerChannel = if (isJxl) 16 else 8,
                                hasDcg = _uiState.value.activeProfile?.isDcgLofic == true,
                                hasLofic = _uiState.value.activeProfile?.hasHardwareLofic == true,
                                lensName = "${focal}mm",
                                resolution = "${finalBitmap.width}x${finalBitmap.height}"
                            )
                            if (isJxl) storageRepo.publishJxlToMediaStore(outFile, fileName)
                            else storageRepo.publishJpegToMediaStore(outFile, fileName)
                        }
                        written
                    }
                    finalBitmap.recycle()
                    if (ok) {
                        showBanner("${cfg.mode.label} salva (${accumulator.framesAccumulated} quadros): $fileName")
                        refreshGallery()
                    }
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = false,
                        computationalProgress = ComputationalProgress()
                    )
                }
            }
        }
    }

    private fun startPanoramaSession() {
        val st = _uiState.value
        val projection = st.panoramaState.projection
        val focal = st.activeProfile?.focalLengthMm ?: 23

        panoramaOriginYawDeg = lastYawDeg
        panoramaOriginPitchDeg = lastPitchDeg
        panoramaEngine.startSession(
            projection = projection,
            focalLengthMmEq = focal,
            startYawDeg = lastYawDeg,
            startPitchDeg = lastPitchDeg
        )
        isCapturingPanoramaTile.set(false)

        _uiState.update {
            it.copy(
                panoramaState = PanoramaTelemetry(
                    isCapturing = true,
                    projection = projection,
                    tilesCaptured = 0,
                    sweptHorizontalDeg = 0f,
                    sweptVerticalDeg = 0f,
                    directionHint = "Varra em qualquer direção (esq, dir, cima, baixo ou 360°)"
                )
            )
        }
        // Immediately capture the anchor tile at (0°, 0°)
        captureNextPanoramaTileAsync(lastYawDeg, lastPitchDeg, lastRollDeg)
    }

    private fun captureNextPanoramaTileAsync(yawDeg: Float, pitchDeg: Float, rollDeg: Float) {
        if (!isCapturingPanoramaTile.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val bmp = cameraEngine.captureComputationalFrameBitmap(
                    maxLongEdge = 1280,
                    timeoutMs = 2800L
                )
                if (bmp != null && _uiState.value.panoramaState.isCapturing) {
                    val (count, sweptH, sweptV) = withContext(Dispatchers.Default) {
                        panoramaEngine.addTile(bmp, yawDeg, pitchDeg, rollDeg)
                    }
                    bmp.recycle()
                    if (_uiState.value.overlays.hapticFeedback) {
                        triggerHardwareDetentHaptic()
                    }
                    _uiState.update { st ->
                        st.copy(
                            panoramaState = st.panoramaState.copy(
                                tilesCaptured = count,
                                sweptHorizontalDeg = sweptH,
                                sweptVerticalDeg = sweptV
                            )
                        )
                    }
                } else {
                    bmp?.recycle()
                }
            } finally {
                isCapturingPanoramaTile.set(false)
            }
        }
    }

    private fun finishAndStitchPanorama() {
        val st = _uiState.value
        val projection = st.panoramaState.projection
        val focal = st.activeProfile?.focalLengthMm ?: 23
        val tilesCount = panoramaEngine.tileCount()

        _uiState.update {
            it.copy(
                panoramaState = it.panoramaState.copy(isCapturing = false),
                computationalProgress = ComputationalProgress(
                    isActive = true,
                    title = "Costurando Panorama (${projection.shortBadge})",
                    phaseLabel = "Projetando $tilesCount quadros...",
                    framesCompleted = tilesCount,
                    framesTarget = tilesCount,
                    canStopEarly = false
                )
            )
        }

        computationalJob?.cancel()
        computationalJob = viewModelScope.launch {
            try {
                val stitched = withContext(Dispatchers.Default) {
                    panoramaEngine.stitchFinalBitmap()
                }
                panoramaEngine.clear()
                if (stitched == null) {
                    showBanner("Panorama precisa de pelo menos 1 quadro válido.")
                    return@launch
                }

                val ts = storageRepo.createTimestampTag()
                val tag = when (projection) {
                    PanoramaProjection.SPHERICAL_360 -> "PANO360"
                    PanoramaProjection.CYLINDRICAL_WIDE -> "PANO180"
                    PanoramaProjection.RECTILINEAR_LOW_DISTORTION -> "PANO_RETO"
                }
                val outFmt = _uiState.value.overlays.photoOutputFormat
                val isJxl = outFmt == com.example.model.PhotoOutputFormat.JXL_444
                val fileName = "PL_${focal}mm_${tag}_${tilesCount}t_${stitched.width}x${stitched.height}_${if (isJxl) "16b" else "8b"}_444_$ts.${outFmt.extension}"
                val outFile = File(storageRepo.getAppCaptureDirectory(), fileName)
                val ok = withContext(Dispatchers.IO) {
                    val written = ComputationalPhotoProcessor.writePhotoOutputFile(stitched, outFile, outFmt, quality = 96)
                    if (written) {
                        storageRepo.recordCaptureMetadata(
                            fileName = fileName,
                            colorBitDepthPerChannel = if (isJxl) 16 else 8,
                            hasDcg = _uiState.value.activeProfile?.isDcgLofic == true,
                            hasLofic = _uiState.value.activeProfile?.hasHardwareLofic == true,
                            lensName = "${focal}mm",
                            resolution = "${stitched.width}x${stitched.height}"
                        )
                        if (isJxl) storageRepo.publishJxlToMediaStore(outFile, fileName)
                        else storageRepo.publishJpegToMediaStore(outFile, fileName)
                    }
                    written
                }
                stitched.recycle()
                if (ok) {
                    showBanner("Panorama ${projection.label} salvo ($tilesCount quadros): $fileName")
                    refreshGallery()
                } else {
                    showBanner("Falha ao gravar arquivo de panorama.")
                }
            } finally {
                _uiState.update {
                    it.copy(
                        computationalProgress = ComputationalProgress(),
                        panoramaState = PanoramaTelemetry(projection = projection)
                    )
                }
            }
        }
    }

    private fun startRawVideo() {
        val st = _uiState.value
        val profile = st.activeProfile ?: return
        val started = cameraEngine.startRawVideoRecording(
            profile = profile,
            videoPreset = st.selectedVideoPreset,
            bitDepth = st.selectedRawBitDepth,
            container = st.selectedRawContainer
        )
        if (started == null) {
            showBanner("Falha ao iniciar gravador RAW Video.")
            return
        }
        val (outputName, resLabel) = started
        if (st.overlays.writeGyroData) {
            activeGyroOutputFile = storageRepo.createRawVideoFile("${outputName.removeSuffix("/")}.gyro.csv")
            gyroManager.startLoggingSession()
        }
        _uiState.update {
            it.copy(
                recording = RecordingTelemetry(
                    isRecording = true,
                    activeEncoderName = "${st.selectedRawContainer.label} ${st.selectedRawBitDepth.label}",
                    activeResolutionLabel = resLabel,
                    outputFileName = outputName
                )
            )
        }
        pushCameraControls()
        startRecordingTimer()
    }

    private fun startDirectOrLogVideo() {
        val st = _uiState.value
        val profile = st.activeProfile ?: return
        val result = cameraEngine.startDirectLogRecording(
            profile = profile,
            videoPreset = st.selectedVideoPreset,
            videoAspect = st.selectedVideoAspectRatio,
            preset = st.activeCodecPreset,
            logBitDepth = st.selectedLogBitDepth,
            transferCurve = st.selectedLogCurve
        )
        if (result == null) {
            showBanner("Erro ao inicializar codificador de hardware DirectLog.")
            return
        }
        val (file, displayName, resLabel) = result
        activeDirectLogFile = file
        activeDirectLogName = displayName
        if (st.overlays.writeGyroData) {
            activeGyroOutputFile = storageRepo.createVideoFile("$displayName.gyro.csv")
            gyroManager.startLoggingSession()
        }
        _uiState.update {
            it.copy(
                recording = RecordingTelemetry(
                    isRecording = true,
                    activeEncoderName = st.activeCodecPreset?.presetName ?: "HEVC 10-bit",
                    activeResolutionLabel = resLabel,
                    outputFileName = displayName
                )
            )
        }
        pushCameraControls()
        startRecordingTimer()
    }

    private fun startHdrVideo() {
        val st = _uiState.value
        val profile = st.activeProfile ?: return
        val std = st.hdrVideoConfig.standard
        val result = cameraEngine.startHdrVideoRecording(
            profile = profile,
            videoPreset = st.selectedVideoPreset,
            videoAspect = st.selectedVideoAspectRatio,
            standard = std
        )
        if (result == null) {
            showBanner("Erro ao inicializar codificador 10-bit ${std.label}.")
            return
        }
        val (file, displayName, resLabel) = result
        activeDirectLogFile = file
        activeDirectLogName = displayName
        if (st.overlays.writeGyroData) {
            activeGyroOutputFile = storageRepo.createVideoFile("$displayName.gyro.csv")
            gyroManager.startLoggingSession()
        }
        _uiState.update {
            it.copy(
                hdrVideoConfig = it.hdrVideoConfig.copy(dynamicMetadataPacketsSent = 0),
                recording = RecordingTelemetry(
                    isRecording = true,
                    activeEncoderName = "${std.shortBadge} 10-bit",
                    activeResolutionLabel = resLabel,
                    outputFileName = displayName
                )
            )
        }
        syncShaderParams()
        pushCameraControls()
        startRecordingTimer()
    }

    fun stopActiveRecording() {
        val st = _uiState.value
        recordingTimerJob?.cancel()
        recordingTimerJob = null

        val gyroSamples = if (st.overlays.writeGyroData) {
            gyroManager.stopLoggingAndExport(activeGyroOutputFile)
        } else 0
        activeGyroOutputFile = null

        when (st.captureMode) {
            CaptureMode.RAW_VIDEO -> {
                val (frames, dropped, bytes) = cameraEngine.stopRawVideoRecording()
                val mb = bytes / (1024f * 1024f)
                showBanner(
                    "RAW Video salvo: $frames quadros (${"%.1f".format(mb)} MB, $dropped perdidos" +
                        if (gyroSamples > 0) ", $gyroSamples gyro)" else ")"
                )
            }

            CaptureMode.DIRECT_LOG, CaptureMode.LOG_VIDEO, CaptureMode.HDR_VIDEO -> {
                val (frames, bytes) = cameraEngine.stopDirectLogRecording(activeDirectLogFile, activeDirectLogName)
                val mb = bytes / (1024f * 1024f)
                val hdrExtra = if (st.captureMode == CaptureMode.HDR_VIDEO && st.hdrVideoConfig.dynamicMetadataPacketsSent > 0) {
                    ", ${st.hdrVideoConfig.dynamicMetadataPacketsSent} SEI ST2094"
                } else ""
                showBanner("Vídeo ${st.recording.activeResolutionLabel} salvo: $frames quadros (${"%.1f".format(mb)} MB$hdrExtra)")
                activeDirectLogFile = null
                activeDirectLogName = null
            }

            else -> Unit
        }

        _uiState.update { it.copy(recording = RecordingTelemetry()) }
        pushCameraControls()
        refreshGallery()
    }

    private fun startRecordingTimer() {
        recordingTimerJob?.cancel()
        val startMs = System.currentTimeMillis()
        recordingTimerJob = viewModelScope.launch {
            while (isActive) {
                val elapsed = System.currentTimeMillis() - startMs
                _uiState.update { st ->
                    st.copy(recording = st.recording.copy(elapsedMs = elapsed))
                }
                delay(200L)
            }
        }
    }

    private fun startTimelapse() {
        val cfg = _uiState.value.timelapse
        _uiState.update { it.copy(timelapse = cfg.copy(isRunning = true, framesTaken = 0)) }
        timelapseJob?.cancel()
        timelapseJob = viewModelScope.launch {
            val startMs = System.currentTimeMillis()
            val maxDurationMs = cfg.totalDurationMinutes * 60_000L
            var count = 0
            while (isActive) {
                val st = _uiState.value
                cameraEngine.captureRawPhoto(
                    saveDng = st.overlays.saveDng,
                    saveJpeg = st.overlays.saveJpeg,
                    multiFrameStack = false,
                    targetPhotoRes = st.selectedPhotoResolution,
                    rawCompanionFormat = st.overlays.rawCompanionFormat,
                    rawCompressionMode = st.overlays.rawCompressionMode,
                    photoOutputFormat = st.overlays.photoOutputFormat
                )
                count++
                _uiState.update { it.copy(timelapse = it.timelapse.copy(framesTaken = count)) }
                if (!cfg.unlimitedCapture && (System.currentTimeMillis() - startMs) >= maxDurationMs) {
                    break
                }
                delay((cfg.intervalSeconds * 1000L).toLong().coerceAtLeast(500L))
            }
            stopTimelapse()
        }
        showBanner("Timelapse iniciado (${cfg.intervalSeconds}s / quadro)")
    }

    fun stopTimelapse() {
        timelapseJob?.cancel()
        timelapseJob = null
        val taken = _uiState.value.timelapse.framesTaken
        _uiState.update { it.copy(timelapse = it.timelapse.copy(isRunning = false)) }
        if (taken > 0) {
            showBanner("Timelapse finalizado: $taken quadros capturados.")
        }
    }

    fun updateTimelapseConfig(intervalSec: Float, durationMins: Int, unlimited: Boolean) {
        _uiState.update { st ->
            st.copy(
                timelapse = st.timelapse.copy(
                    intervalSeconds = intervalSec.coerceIn(0.5f, 60f),
                    totalDurationMinutes = durationMins.coerceIn(1, 240),
                    unlimitedCapture = unlimited
                )
            )
        }
        persistPreferences()
    }

    fun updateOverlays(transform: (OverlayPreferences) -> OverlayPreferences) {
        _uiState.update { st -> st.copy(overlays = transform(st.overlays)) }
        val ov = _uiState.value.overlays
        if (ov.showAudioMeter && _uiState.value.hasAudioPermission) {
            audioMeter.startMetering(viewModelScope, true)
        } else {
            audioMeter.stopMetering()
        }
        syncShaderParams()
        persistPreferences()
    }

    fun selectRenderStyle(preset: RenderStylePreset) {
        _uiState.update { it.copy(activeRenderStyle = preset) }
        syncShaderParams()
    }

    fun updateRenderStyle(transform: (RenderStylePreset) -> RenderStylePreset) {
        _uiState.update { it.copy(activeRenderStyle = transform(it.activeRenderStyle)) }
        syncShaderParams()
    }

    fun setTonemappingMode(mode: TonemappingMode) {
        updateRenderStyle { it.copy(tonemappingMode = mode) }
    }

    fun selectNoisePreset(preset: NoiseReductionPreset) {
        _uiState.update { it.copy(activeNoisePreset = preset) }
    }

    fun selectCodecPreset(preset: VideoCodecPreset) {
        _uiState.update {
            it.copy(
                activeCodecPreset = preset,
                selectedLogCurve = preset.transferCurve,
                selectedLogBitDepth = preset.bitDepthBits
            )
        }
        syncShaderParams()
        persistPreferences()
    }

    fun updateCodecBitrate(mbps: Int) {
        _uiState.update { st ->
            val cur = st.activeCodecPreset ?: return@update st
            st.copy(activeCodecPreset = cur.copy(bitrateMbps = mbps.coerceIn(20, 600)))
        }
    }

    fun selectRawBitDepth(bitDepth: RawBitDepth) {
        val prev = _uiState.value.selectedRawBitDepth
        _uiState.update { it.copy(selectedRawBitDepth = bitDepth) }
        val st = _uiState.value
        val profile = st.activeProfile
        val streamFormatChanged = profile != null && !profile.isDcgLofic &&
            ((prev == RawBitDepth.BIT_10) != (bitDepth == RawBitDepth.BIT_10))
        if (streamFormatChanged && profile != null && !st.recording.isRecording) {
            cameraEngine.reconfigureForProfileAndResolution(
                profile = profile,
                photoRes = st.selectedPhotoResolution,
                videoPreset = st.selectedVideoPreset,
                videoAspect = st.selectedVideoAspectRatio,
                captureMode = st.captureMode,
                rawBitDepth = bitDepth
            )
        }
        persistPreferences()
    }

    fun selectRawContainer(container: RawVideoContainer) {
        _uiState.update { it.copy(selectedRawContainer = container) }
        persistPreferences()
    }

    fun selectLogBitDepth(bits: Int) {
        _uiState.update { it.copy(selectedLogBitDepth = bits) }
        persistPreferences()
    }

    fun selectLogCurve(curve: LogTransferCurve) {
        _uiState.update { it.copy(selectedLogCurve = curve) }
        syncShaderParams()
        persistPreferences()
    }

    fun importCubeLut(uri: Uri) {
        viewModelScope.launch {
            val lut = profileRepo.parseCubeLut(uri, "LUT Personalizada")
            if (lut != null) {
                _uiState.update { it.copy(customLut = lut) }
                cameraEngine.glRenderer.updateLut(lut)
                showBanner("LUT 3D carregada: ${lut.name} (${lut.size}³)")
            } else {
                showBanner("Arquivo .cube inválido ou não suportado.")
            }
        }
    }

    fun clearCustomLut() {
        _uiState.update { it.copy(customLut = null) }
        cameraEngine.glRenderer.updateLut(null)
    }

    fun importExternalProfiles(uri: Uri) {
        viewModelScope.launch {
            val loaded = profileRepo.importExternalProfileJson(uri)
            if (loaded != null && loaded.profiles.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        profiles = loaded.profiles,
                        renderPresets = loaded.renderPresets,
                        codecPresets = loaded.codecPresets
                    )
                }
                showBanner("Importados ${loaded.profiles.size} perfis (${loaded.deviceModel}).")
            } else {
                showBanner("Falha ao importar JSON de perfis MotionCam.")
            }
        }
    }

    fun updateActiveProfileBlackWhite(black: Float, white: Float) {
        val current = _uiState.value.activeProfile ?: return
        val updated = current.copy(
            blackWhiteLevels = BlackWhiteLevels(
                mode = "CUSTOM",
                customBlackLevel = listOf(black, black, black, black),
                customWhiteLevel = white
            )
        )
        replaceProfileInState(updated)
        syncShaderParams()
    }

    fun addOrUpdateVendorTag(tag: VendorTagOverride) {
        val st = _uiState.value
        val current = st.activeProfile ?: return
        val nextTags = current.vendorTags.filterNot { it.keyName == tag.keyName } + tag
        val updated = current.copy(vendorOverridesEnabled = true, vendorTags = nextTags)
        replaceProfileInState(updated)
        cameraEngine.reconfigureForProfileAndResolution(updated, st.selectedPhotoResolution, st.selectedVideoPreset)
        showBanner("Vendor Tag aplicado: ${tag.keyName} = ${tag.value}")
    }

    fun removeVendorTag(keyName: String) {
        val st = _uiState.value
        val current = st.activeProfile ?: return
        val nextTags = current.vendorTags.filterNot { it.keyName == keyName }
        val updated = current.copy(vendorTags = nextTags)
        replaceProfileInState(updated)
        cameraEngine.reconfigureForProfileAndResolution(updated, st.selectedPhotoResolution, st.selectedVideoPreset)
    }

    private fun replaceProfileInState(updated: LensProfile) {
        _uiState.update { st ->
            st.copy(
                activeProfile = updated,
                profiles = st.profiles.map { if (it.profileId == updated.profileId) updated else it }
            )
        }
    }

    fun probeRootAndRing(preferredRingPath: String? = null) {
        viewModelScope.launch {
            val info = rootBridge.probeHardwareAndRoot()
            val chosenPath = preferredRingPath ?: info.selectedRingDevicePath
            var daemonStarted = false
            val vendorSensorsCount = rootBridge.startVendorSensorRingMonitor()
            val extraLogs = mutableListOf<String>()
            if (info.isRootAvailable) {
                val pkg = getApplication<Application>().packageName
                if (!info.auxPackageListProp.contains(pkg)) {
                    val (ok, msg) = rootBridge.enableAuxCameraWhitelistViaRoot()
                    if (ok) extraLogs += msg
                }
                if (!chosenPath.isNullOrBlank()) {
                    // Attempt sysfs wakeup before starting unbuffered binary evdev stream
                    rootBridge.inspectAndWakeInputDevice(chosenPath)
                    daemonStarted = rootBridge.startLeitzRingMonitor(viewModelScope, chosenPath)
                }
                // Start real-time /sys/class/camera/ observer for gain, LOFIC status, and DCG mode
                sensorStateMonitor.start(viewModelScope)
            } else {
                sensorStateMonitor.stop()
            }
            if (vendorSensorsCount > 0) {
                extraLogs += "SensorManager: $vendorSensorsCount sensor(es) vendor rotativo/hall ativo(s)"
            }
            _uiState.update { st ->
                st.copy(
                    rootStatus = info.copy(
                        selectedRingDevicePath = chosenPath,
                        isRingDaemonActive = daemonStarted || vendorSensorsCount > 0,
                        hasReceivedRealRingEvent = st.rootStatus.hasReceivedRealRingEvent,
                        isHardwareRotaryDetected = st.rootStatus.isHardwareRotaryDetected,
                        ringSensitivityDivisor = st.rootStatus.ringSensitivityDivisor,
                        rawRingEventLog = st.rootStatus.rawRingEventLog,
                        diagnosticLog = (info.diagnosticLog + extraLogs).takeLast(18)
                    )
                )
            }
        }
    }

    /**
     * TEMPORARY: Auto-schedules the investigative LOFIC+DCG 16-bit matrix audit 4 seconds after
     * SuperUser (uid=0) is confirmed and camera permission is granted.
     */
    private fun maybeScheduleAutoTempAudit() {
        val st = _uiState.value
        if (!st.rootStatus.isRootAvailable || !st.hasCameraPermission || st.profiles.isEmpty()) return
        if (!autoTempAuditScheduled.compareAndSet(false, true)) return

        tempAuditJob?.cancel()
        tempAuditJob = viewModelScope.launch {
            for (sec in 4 downTo 1) {
                _uiState.update { cur ->
                    cur.copy(
                        tempAudit = TempAuditUiState(
                            phase = TempAuditPhase.COUNTDOWN,
                            countdownSec = sec,
                            currentLabel = "Aguardando ${sec}s pós-root para iniciar auditoria..."
                        )
                    )
                }
                delay(1000L)
            }
            executeTempAuditInternal()
        }
    }

    fun startTempAuditNow() {
        if (!_uiState.value.hasCameraPermission) {
            showBanner("Permissão de câmera necessária para a auditoria LOFIC+DCG.")
            return
        }
        autoTempAuditScheduled.set(true)
        tempAuditJob?.cancel()
        tempAuditJob = viewModelScope.launch {
            executeTempAuditInternal()
        }
    }

    fun cancelTempAudit() {
        val wasRunning = _uiState.value.tempAudit.phase == TempAuditPhase.RUNNING
        tempAuditJob?.cancel()
        tempAuditJob = null
        _uiState.update { st ->
            st.copy(
                tempAudit = st.tempAudit.copy(
                    phase = TempAuditPhase.CANCELLED,
                    currentLabel = "Auditoria cancelada pelo usuário."
                )
            )
        }
        if (wasRunning) {
            cameraEngine.resumeAfterAudit()
            pushCameraControls()
        }
    }

    fun toggleTempAuditViewer() {
        _uiState.update { st ->
            st.copy(tempAudit = st.tempAudit.copy(isViewerExpanded = !st.tempAudit.isViewerExpanded))
        }
    }

    fun dismissTempAudit() {
        _uiState.update { st ->
            st.copy(tempAudit = st.tempAudit.copy(isDismissed = true, isViewerExpanded = false))
        }
    }

    private suspend fun executeTempAuditInternal() {
        val st = _uiState.value
        if (st.recording.isRecording) {
            stopActiveRecording()
        }
        _uiState.update { cur ->
            cur.copy(
                tempAudit = TempAuditUiState(
                    phase = TempAuditPhase.RUNNING,
                    currentLabel = "Pausando preview e iniciando varredura Camera2/HAL..."
                )
            )
        }
        withContext(Dispatchers.IO) {
            cameraEngine.suspendForAudit()
        }
        try {
            val finalState = tempAuditRunner.runFullAudit(
                profiles = st.profiles,
                codecPresets = st.codecPresets
            ) { progressState ->
                _uiState.update { cur ->
                    cur.copy(
                        tempAudit = progressState.copy(
                            isViewerExpanded = cur.tempAudit.isViewerExpanded,
                            isDismissed = false
                        )
                    )
                }
            }
            val savedPath = finalState.publicDownloadPath ?: finalState.savedReportPath
            if (!savedPath.isNullOrBlank()) {
                showBanner("Log LOFIC+DCG salvo: $savedPath")
            }
        } finally {
            cameraEngine.resumeAfterAudit()
            delay(250L)
            pushCameraControls()
        }
    }

    fun bindPhysicalRingDevice(devicePath: String) {
        if (!_uiState.value.rootStatus.isRootAvailable) {
            showBanner("Root (su) necessário para escutar $devicePath diretamente.")
            return
        }
        viewModelScope.launch {
            val inspectLogs = rootBridge.inspectAndWakeInputDevice(devicePath)
            val ok = rootBridge.startLeitzRingMonitor(viewModelScope, devicePath)
            _uiState.update { st ->
                st.copy(
                    rootStatus = st.rootStatus.copy(
                        selectedRingDevicePath = devicePath,
                        isRingDaemonActive = ok,
                        lastRingEventSummary = "Leitor binário sem buffer ativo em $devicePath — gire o anel",
                        diagnosticLog = (st.rootStatus.diagnosticLog + inspectLogs).takeLast(20)
                    )
                )
            }
            persistPreferences()
            showBanner("Anel vinculado a $devicePath (modo binário evdev + wakeup)")
        }
    }

    fun inspectAndWakeSelectedRing() {
        val target = _uiState.value.rootStatus.selectedRingDevicePath ?: "/dev/input/event5"
        viewModelScope.launch {
            val vendorCount = rootBridge.startVendorSensorRingMonitor()
            val lines = rootBridge.inspectAndWakeInputDevice(target) +
                "Sensores vendor monitorados: $vendorCount"
            _uiState.update { st ->
                st.copy(
                    rootStatus = st.rootStatus.copy(
                        diagnosticLog = (st.rootStatus.diagnosticLog + lines).takeLast(22)
                    )
                )
            }
            showBanner("Inspeção & wakeup executados em $target")
        }
    }

    fun startAllDevicesRingSniffer() {
        val st = _uiState.value
        if (!st.rootStatus.isRootAvailable) {
            showBanner("Root (su) necessário para escanear todos os nós /dev/input/event*.")
            return
        }
        if (st.rootStatus.isSnifferActive) {
            rootBridge.stopAllDevicesSniffer()
            _uiState.update { it.copy(rootStatus = it.rootStatus.copy(isSnifferActive = false)) }
            return
        }
        rootBridge.startVendorSensorRingMonitor()
        _uiState.update {
            it.copy(
                rootStatus = it.rootStatus.copy(
                    isSnifferActive = true,
                    lastRingEventSummary = "Escutando TODOS os event* (10s) — gire o anel físico agora!"
                )
            )
        }
        showBanner("Gire o anel físico Leica agora (escaneando todos os event* por 10s)...")

        var discoveredPath: String? = null
        rootBridge.startAllDevicesSniffer(
            scope = viewModelScope,
            nodes = st.rootStatus.detectedInputDevices,
            onActiveNodeDiscovered = { path, summary ->
                if (discoveredPath == null) {
                    discoveredPath = path
                    _uiState.update { cur ->
                        cur.copy(
                            rootStatus = cur.rootStatus.copy(
                                selectedRingDevicePath = path,
                                lastRingEventSummary = "DETECTADO: $path ($summary)"
                            )
                        )
                    }
                }
            },
            onSnifferFinished = {
                _uiState.update { cur ->
                    cur.copy(rootStatus = cur.rootStatus.copy(isSnifferActive = false))
                }
                val found = discoveredPath
                if (found != null) {
                    bindPhysicalRingDevice(found)
                } else {
                    showBanner("Nenhum evento bruto recebido — tente Acordar MCU ou verifique o log abaixo.")
                }
            }
        )
    }

    fun setRingSensitivityDivisor(divisor: Int) {
        val clamped = divisor.coerceIn(1, 64)
        rootBridge.setSensitivityDivisor(clamped)
        _uiState.update {
            it.copy(rootStatus = it.rootStatus.copy(ringSensitivityDivisor = clamped))
        }
        persistPreferences()
    }

    fun applyRootAuxCameraWhitelist() {
        viewModelScope.launch {
            val (ok, msg) = rootBridge.enableAuxCameraWhitelistViaRoot()
            showBanner(msg)
            if (ok) probeRootAndRing(_uiState.value.rootStatus.selectedRingDevicePath)
        }
    }

    fun inspectChiCdkProps() {
        viewModelScope.launch {
            val lines = rootBridge.dumpXiaomiCameraProps()
            _uiState.update { st ->
                st.copy(
                    rootStatus = st.rootStatus.copy(
                        diagnosticLog = (st.rootStatus.diagnosticLog + lines).takeLast(18)
                    )
                )
            }
        }
    }

    fun openSheet(sheet: ActiveSheet) {
        _uiState.update { it.copy(activeSheet = sheet) }
        if (sheet == ActiveSheet.GALLERY) refreshGallery()
    }

    fun closeSheet() {
        _uiState.update { it.copy(activeSheet = ActiveSheet.NONE) }
    }

    fun refreshGallery() {
        viewModelScope.launch {
            val items = storageRepo.loadRecentCaptures()
            _uiState.update { it.copy(galleryItems = items) }
        }
    }

    fun deleteCaptureItem(item: CapturedMediaItem) {
        viewModelScope.launch {
            if (storageRepo.deleteCapture(item)) {
                showBanner("Arquivo removido: ${item.displayName}")
                refreshGallery()
            }
        }
    }

    private fun syncShaderParams() {
        val st = _uiState.value
        val img = st.imagingSettings
        val isHdrVideo = st.captureMode == CaptureMode.HDR_VIDEO
        val isRawVideo = st.captureMode == CaptureMode.RAW_VIDEO
        val isLogMode = st.captureMode == CaptureMode.DIRECT_LOG || st.captureMode == CaptureMode.LOG_VIDEO || isHdrVideo
        val effectiveCurve = if (isHdrVideo) st.hdrVideoConfig.standard.transferCurve else st.selectedLogCurve
        val hdrVideoGrading = if (isHdrVideo) img.gradingFor(st.hdrVideoConfig.standard) else null
        val effectiveStyle = if (isHdrVideo && hdrVideoGrading != null) {
            st.activeRenderStyle.copy(
                tonemappingMode = if (st.hdrVideoConfig.standard == HdrVideoStandard.CUSTOM_FILMIC_HDR) TonemappingMode.ACES else st.activeRenderStyle.tonemappingMode,
                gain = (st.activeRenderStyle.gain + hdrVideoGrading.exposureEv * 2.0f).coerceIn(-4f, 6f),
                contrast = (st.activeRenderStyle.contrast + hdrVideoGrading.contrast).coerceIn(-1.5f, 2.5f),
                highlights = (st.activeRenderStyle.highlights + hdrVideoGrading.highlights).coerceIn(-2f, 2f),
                shadows = (st.activeRenderStyle.shadows + hdrVideoGrading.shadows).coerceIn(-2f, 2f),
                saturation = (st.activeRenderStyle.saturation + hdrVideoGrading.saturation).coerceIn(-1.5f, 2f),
                highlightReconstruction = true
            )
        } else {
            st.activeRenderStyle
        }
        cameraEngine.glRenderer.updateParams(
            ShaderRenderParams(
                renderStyle = effectiveStyle,
                logCurve = effectiveCurve,
                blackWhiteLevels = st.activeProfile?.blackWhiteLevels ?: BlackWhiteLevels(),
                isLogOutputEnabled = isLogMode,
                isRawVideoMode = isRawVideo,
                showFocusPeaking = st.overlays.showFocusPeaking || st.isPeakingTemporarilyActive,
                showZebras = st.overlays.showZebras,
                wbKelvin = st.manualWbKelvin,
                wbTint = st.manualWbTint,
                isFrontCamera = st.activeProfile?.isFront == true,
                hdrRollOff = hdrVideoGrading?.highlightRollOff ?: 1.0f,
                videoHighlightRecon = img.videoHighlightRecon,
                radialEdgeCorrection = img.radialEdgeCorrection
            )
        )
    }

    private fun pushCameraControls() {
        val st = _uiState.value
        val recLockAe = st.recording.isRecording && st.overlays.lockExposureOnRecord
        val recLockAwb = st.recording.isRecording && st.overlays.lockWbOnRecord
        cameraEngine.updateControls(
            isManualExposure = st.isManualExposure,
            iso = st.manualIso,
            exposureNs = st.manualExposureNs,
            evCompensation = st.evCompensation,
            isManualFocus = st.isManualFocus || (st.recording.isRecording && st.overlays.lockFocusOnRecord),
            focusDistance = st.manualFocusDistance,
            isMacroEnabled = st.isMacroEnabled,
            isManualWb = st.isManualWb,
            wbKelvin = st.manualWbKelvin,
            wbTint = st.manualWbTint,
            zoom = st.zoomRatio,
            aeLock = recLockAe,
            awbLock = recLockAwb
        )
    }

    private fun persistPreferences() {
        val st = _uiState.value
        viewModelScope.launch {
            profileRepo.saveCoreSelections(
                profileId = st.activeProfile?.profileId,
                captureMode = st.captureMode,
                ringMode = st.ringMode,
                rawBitDepth = st.selectedRawBitDepth,
                rawContainer = st.selectedRawContainer,
                logBitDepth = st.selectedLogBitDepth,
                logCurve = st.selectedLogCurve,
                videoPreset = st.selectedVideoPreset,
                photoFraction = preferredPhotoFraction,
                macroEnabled = st.isMacroEnabled,
                ringDevicePath = st.rootStatus.selectedRingDevicePath,
                ringSensitivityDivisor = st.rootStatus.ringSensitivityDivisor,
                physicalRingConfirmed = st.rootStatus.isPhysicalHardwareRingActive,
                timelapseIntervalSec = st.timelapse.intervalSeconds,
                timelapseMins = st.timelapse.totalDurationMinutes,
                photoAspectRatio = st.selectedPhotoAspectRatio,
                videoAspectRatio = st.selectedVideoAspectRatio,
                hdrMode = st.selectedHdrMode,
                photoDenoiseMode = st.selectedPhotoDenoiseMode,
                hdrSubMode = st.hdrPhotoConfig.subMode,
                hdrStandardizer = st.hdrPhotoConfig.standardizer,
                hdrVideoStandard = st.hdrVideoConfig.standard,
                overlays = st.overlays,
                imagingSettings = st.imagingSettings
            )
        }
    }

    private fun showBanner(message: String) {
        _uiState.update { it.copy(statusBanner = message) }
        bannerClearJob?.cancel()
        bannerClearJob = viewModelScope.launch {
            delay(3200L)
            _uiState.update { it.copy(statusBanner = null) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        tempAuditJob?.cancel()
        computationalJob?.cancel()
        panoramaEngine.clear()
        stopActiveRecording()
        stopTimelapse()
        sensorStateMonitor.stop()
        rootBridge.releaseAll()
        gyroManager.stop()
        audioMeter.stopMetering()
        cameraEngine.release()
    }
}
