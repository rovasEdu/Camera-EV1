package com.example.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import android.hardware.camera2.params.RggbChannelVector
import com.example.data.MediaStorageRepository
import com.example.model.AdvancedImagingSettings
import com.example.model.AspectRatioHelper
import com.example.model.CaptureMode
import com.example.model.HardwareHdrCapabilities
import com.example.model.HdrVideoStandard
import com.example.model.LensProfile
import com.example.model.LogTransferCurve
import com.example.model.NoiseReductionFormat
import com.example.model.NoiseReductionMethod
import com.example.model.PhotoResolutionOption
import com.example.model.PixelBinningMode
import com.example.model.RawBitDepth
import com.example.model.RawVideoContainer
import com.example.model.SensorResolutionCalculator
import com.example.model.VideoAspectRatio
import com.example.model.VideoCodecPreset
import com.example.model.VideoResolutionPreset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

data class HardwareLensCapabilities(
    val minFocusDiopters: Float,
    val maxZoomRatio: Float,
    val isMacroCapable: Boolean,
    val supportsAfMacroMode: Boolean,
    val maxSensorWidth: Int,
    val maxSensorHeight: Int,
    val isHardware8kSupported: Boolean,
    val activeRawWidth: Int,
    val activeRawHeight: Int,
    val supportedBinningModes: Set<PixelBinningMode> = PixelBinningMode.entries.toSet(),
    val hardwareHdrCaps: HardwareHdrCapabilities = HardwareHdrCapabilities()
)

data class CameraEngineCallbacks(
    val onTelemetry: (
        iso: Int,
        exposureNs: Long,
        focusDist: Float,
        fps: Float,
        isRawActive: Boolean,
        hwCameraId: String,
        availableIds: List<String>,
        vendorTagCount: Int,
        opMode: Int
    ) -> Unit,
    val onHardwareCapabilities: (HardwareLensCapabilities) -> Unit,
    val onHistogram: (r: FloatArray, g: FloatArray, b: FloatArray) -> Unit,
    val onStatusMessage: (String) -> Unit,
    val onPhotoSaved: (fileName: String, isDng: Boolean) -> Unit,
    val onRecordingStats: (
        frames: Int,
        dropped: Int,
        bytes: Long,
        mbps: Float,
        bufPct: Int,
        encoderName: String,
        resolutionLabel: String
    ) -> Unit,
    val onHdrVideoTelemetry: (packetsSent: Int, peakNits: Int) -> Unit = { _, _ -> }
)

class PhotonCameraEngine(
    private val context: Context,
    private val storageRepo: MediaStorageRepository,
    private val callbacks: CameraEngineCallbacks
) {
    companion object {
        private const val TAG = "PhotonCameraEngine"
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val glRenderer = BayerGlRenderer()
    private val directLogEncoder = DirectLogEncoder()
    private val rawVideoRecorder = RawVideoRecorder()

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var rawImageReader: ImageReader? = null
    private var jpegImageReader: ImageReader? = null
    private var analysisImageReader: ImageReader? = null

    private var activeCharacteristics: CameraCharacteristics? = null
    private var activeProfile: LensProfile? = null
    private var activePhotoResolution: PhotoResolutionOption? = null
    private var activeVideoPreset: VideoResolutionPreset = VideoResolutionPreset.OPEN_GATE_4K
    private var activeVideoAspect: VideoAspectRatio = VideoAspectRatio.OPEN_GATE
    private var activeCaptureMode: CaptureMode = CaptureMode.RAW_PHOTO
    private var activeRawBitDepth: RawBitDepth = RawBitDepth.BIT_16
    private var activeHwCameraId: String = "0"
    private var glCameraInputSurface: Surface? = null
    private var latestCaptureResult: TotalCaptureResult? = null
    private val stillCaptureResults = ConcurrentHashMap<Long, TotalCaptureResult>()

    private var isRawStreamConfigured = false
    private var isCurrentSessionDcgSafe = false
    private var activeRawWidth = 4096
    private var activeRawHeight = 3072
    private var supportsAfMacroMode = false
    private var hardwareMinFocusDiopters = 10f
    private var vendorTagsInjectedCount = 0
    private var activeSessionOpMode = 0
    private var availableIdsCache: List<String> = emptyList()

    private val isRecordingRawVideo = AtomicBoolean(false)
    private val isRecordingDirectLog = AtomicBoolean(false)
    private val pendingPhotoCapture = AtomicBoolean(false)
    private val pendingCompanionJpegFromRaw = AtomicBoolean(false)
    private var activeRawCompanionFormat: com.example.model.PhotoOutputFormat = com.example.model.PhotoOutputFormat.JPEG_444
    private var activeRawCompressionMode: com.example.model.RawCompressionMode = com.example.model.RawCompressionMode.UNCOMPRESSED
    private var activePhotoOutputFormat: com.example.model.PhotoOutputFormat = com.example.model.PhotoOutputFormat.JPEG_444
    @Volatile
    private var activeImagingSettings: AdvancedImagingSettings = AdvancedImagingSettings()
    private var pendingPhotoBurstRemaining = 0
    private val computationalJpegIntercept = AtomicReference<((ByteArray) -> Unit)?>(null)
    @Volatile
    private var currentDisplayRotationDeg: Int = 0

    fun updateImagingSettings(settings: AdvancedImagingSettings) {
        activeImagingSettings = settings
        cameraHandler?.post { applyRepeatingRequest() }
    }

    fun getHardwareLensDistortion(): FloatArray? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { activeCharacteristics?.get(CameraCharacteristics.LENS_DISTORTION) }.getOrNull()
        } else null
    }

    private var manualExposure = false
    private var manualIso = 100
    private var manualExposureNs = 10_000_000L
    private var evComp = 0
    private var manualFocus = false
    private var manualFocusDist = 0.5f
    private var macroEnabled = false
    private var manualWb = false
    private var manualWbKelvin = 5500
    private var manualWbTint = 0
    private var zoomRatio = 1.0f
    private var lockAe = false
    private var lockAwb = false

    private var lastFrameTimestampNs = 0L
    private var smoothedFps = 30f
    private var lastHistTimeMs = 0L
    private var lastTelemetryMs = 0L

    fun startThread() {
        if (cameraThread != null) return
        cameraThread = HandlerThread("PhotonLeitzCamera2").apply { start() }
        cameraHandler = Handler(cameraThread!!.looper)
    }

    fun discoverAllCameraIds(): List<String> {
        val discovered = linkedSetOf<String>()
        runCatching {
            for (id in cameraManager.cameraIdList) {
                discovered += id
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val chars = cameraManager.getCameraCharacteristics(id)
                    chars.physicalCameraIds.forEach { phys ->
                        discovered += phys
                        discovered += "$id/$phys"
                    }
                }
            }
        }
        for (probeId in listOf("0", "1", "2", "3", "4")) {
            runCatching {
                cameraManager.getCameraCharacteristics(probeId)
                discovered += probeId
            }
        }
        availableIdsCache = discovered.toList()
        return availableIdsCache
    }

    private fun isAndroidEmulator(): Boolean {
        val fp = Build.FINGERPRINT.lowercase()
        val model = Build.MODEL.lowercase()
        val hw = Build.HARDWARE.lowercase()
        val product = Build.PRODUCT.lowercase()
        return fp.startsWith("generic") ||
            fp.contains("emulator") ||
            model.contains("emulator") ||
            model.contains("android sdk built for") ||
            hw.contains("goldfish") ||
            hw.contains("ranchu") ||
            hw.contains("cutf_cvm") ||
            product.contains("sdk_gphone") ||
            product.contains("emulator")
    }

    fun attachPreviewSurface(
        surface: Surface,
        width: Int,
        height: Int,
        profile: LensProfile,
        photoRes: PhotoResolutionOption?,
        videoPreset: VideoResolutionPreset,
        captureMode: CaptureMode = activeCaptureMode,
        rawBitDepth: RawBitDepth = activeRawBitDepth
    ) {
        if (!surface.isValid) return
        startThread()
        activeProfile = profile
        activePhotoResolution = photoRes
        activeVideoPreset = videoPreset
        activeCaptureMode = captureMode
        activeRawBitDepth = rawBitDepth
        updateGlBufferForVideoPreset(profile, videoPreset)

        // On Android emulators (EGL_emulation), SurfaceTexture probes EGL_PROTECTED_CONTENT_EXT (0x32c0)
        // which triggers E/EGL_emulation: eglQueryContext 32c0 EGL_BAD_ATTRIBUTE. Bind SurfaceView directly
        // to Camera2 on emulators while keeping the full GLSL ES 3.00 BayerGlRenderer on real devices!
        if (isAndroidEmulator()) {
            glCameraInputSurface = surface
            cameraHandler?.post { openCameraForProfile(profile) }
            return
        }

        glRenderer.start(
            outputSurface = surface,
            width = width,
            height = height,
            onCameraSurfaceReady = { glSurface ->
                glCameraInputSurface = glSurface
                cameraHandler?.post { openCameraForProfile(profile) }
            },
            onFrameRendered = { ts ->
                if (lastFrameTimestampNs > 0L) {
                    val dt = (ts - lastFrameTimestampNs) / 1_000_000_000f
                    if (dt in 0.005f..0.5f) {
                        val instant = 1f / dt
                        smoothedFps = smoothedFps * 0.85f + instant * 0.15f
                    }
                }
                lastFrameTimestampNs = ts
            }
        )
    }

    fun updateDisplayRotation(rotationDegrees: Int) {
        currentDisplayRotationDeg = rotationDegrees
        glRenderer.updateDisplayRotation(rotationDegrees)
    }

    fun reconfigureForProfileAndResolution(
        profile: LensProfile,
        photoRes: PhotoResolutionOption?,
        videoPreset: VideoResolutionPreset,
        videoAspect: VideoAspectRatio = activeVideoAspect,
        captureMode: CaptureMode = activeCaptureMode,
        rawBitDepth: RawBitDepth = activeRawBitDepth
    ) {
        activeProfile = profile
        activePhotoResolution = photoRes
        activeVideoPreset = videoPreset
        activeVideoAspect = videoAspect
        activeCaptureMode = captureMode
        activeRawBitDepth = rawBitDepth
        updateGlBufferForVideoPreset(profile, videoPreset, videoAspect)
        cameraHandler?.post {
            closeSessionAndDevice()
            openCameraForProfile(profile)
        }
    }

    private fun updateGlBufferForVideoPreset(
        profile: LensProfile,
        preset: VideoResolutionPreset,
        videoAspect: VideoAspectRatio = activeVideoAspect
    ) {
        val nativeAspect = AspectRatioHelper.computeNativeSensorAspect(
            profile.rawOutput.width,
            profile.rawOutput.height
        )
        // Never request 4096x3072 on SurfaceTexture — CamX stalls preview streams above 1920px in video/HDR modes.
        val targetSize = if (preset.isOpenGate && videoAspect == VideoAspectRatio.OPEN_GATE) {
            val h = (1920f / nativeAspect).roundToInt().coerceIn(960, 1440)
            Size(1920, (h / 2) * 2)
        } else {
            val (w, h) = AspectRatioHelper.computeVideoDimensions(preset, videoAspect, nativeAspect)
            val maxEdge = max(w, h).coerceAtLeast(1)
            if (maxEdge > 1920) {
                val scale = 1920f / maxEdge.toFloat()
                Size(((w * scale).roundToInt() / 2) * 2, ((h * scale).roundToInt() / 2) * 2)
            } else {
                Size(w, h)
            }
        }
        glRenderer.updateCameraBufferSize(
            targetSize.width.coerceIn(640, 1920),
            targetSize.height.coerceIn(480, 1440)
        )
    }

    private fun resolveSafePreviewBufferSize(
        chars: CameraCharacteristics?,
        profile: LensProfile,
        preset: VideoResolutionPreset,
        videoAspect: VideoAspectRatio
    ): Size {
        val nativeAspect = AspectRatioHelper.computeNativeSensorAspect(
            profile.rawOutput.width,
            profile.rawOutput.height
        )
        val desiredAspect = if (preset.isOpenGate && videoAspect == VideoAspectRatio.OPEN_GATE) {
            nativeAspect
        } else {
            val (w, h) = AspectRatioHelper.computeVideoDimensions(preset, videoAspect, nativeAspect)
            w.toFloat() / h.coerceAtLeast(1).toFloat()
        }
        val previewSizes = runCatching {
            chars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(SurfaceTexture::class.java)
                ?.toList()
        }.getOrNull().orEmpty()

        val eligible = previewSizes.filter { it.width in 960..1920 && it.height in 540..1440 }
        if (eligible.isNotEmpty()) {
            return eligible.minByOrNull { sz ->
                val arDiff = abs((sz.width.toFloat() / sz.height.coerceAtLeast(1).toFloat()) - desiredAspect)
                // Prefer closest aspect ratio first, then higher resolution up to 1920x1440
                arDiff * 10f - (sz.width.toLong() * sz.height.toLong()).toFloat() / 10_000_000f
            } ?: Size(1920, 1440)
        }
        val fallbackH = (1920f / desiredAspect).roundToInt().coerceIn(720, 1440)
        return Size(1920, (fallbackH / 2) * 2)
    }

    fun updateControls(
        isManualExposure: Boolean,
        iso: Int,
        exposureNs: Long,
        evCompensation: Int,
        isManualFocus: Boolean,
        focusDistance: Float,
        isMacroEnabled: Boolean,
        isManualWb: Boolean,
        wbKelvin: Int,
        wbTint: Int,
        zoom: Float,
        aeLock: Boolean,
        awbLock: Boolean
    ) {
        manualExposure = isManualExposure
        manualIso = iso
        manualExposureNs = exposureNs
        evComp = evCompensation
        manualFocus = isManualFocus
        manualFocusDist = focusDistance
        macroEnabled = isMacroEnabled
        manualWb = isManualWb
        manualWbKelvin = wbKelvin
        manualWbTint = wbTint
        zoomRatio = zoom
        lockAe = aeLock
        lockAwb = awbLock
        cameraHandler?.post { applyRepeatingRequest() }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraForProfile(profile: LensProfile) {
        val allIds = discoverAllCameraIds()
        val resolvedId = resolveCameraIdForProfile(profile, allIds)
        if (resolvedId == null) {
            callbacks.onStatusMessage("Nenhuma câmera Camera2 disponível no dispositivo.")
            return
        }
        activeHwCameraId = resolvedId
        val chars = runCatching { cameraManager.getCameraCharacteristics(resolvedId) }.getOrNull()
        activeCharacteristics = chars

        val caps = probeLensCapabilities(chars, profile)
        hardwareMinFocusDiopters = caps.minFocusDiopters
        supportsAfMacroMode = caps.supportsAfMacroMode
        callbacks.onHardwareCapabilities(caps)

        val handler = cameraHandler ?: return
        runCatching {
            cameraManager.openCamera(
                resolvedId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        createCaptureSession(camera, profile, chars)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        cameraDevice = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        cameraDevice = null
                        callbacks.onStatusMessage("Erro Camera2 ($error) ao abrir lente ID $resolvedId")
                    }
                },
                handler
            )
        }.onFailure {
            callbacks.onStatusMessage("Falha ao abrir câmera $resolvedId: ${it.message}")
        }
    }

    private fun probeLensCapabilities(
        chars: CameraCharacteristics?,
        profile: LensProfile
    ): HardwareLensCapabilities {
        val minFocus = chars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val afModes = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val hasAfMacro = afModes.contains(CaptureRequest.CONTROL_AF_MODE_MACRO)
        val isMacroCapable = minFocus > 0.05f || hasAfMacro

        val pixelArray = chars?.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val maxResArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION)
        } else null

        val hwMaxW = maxOf(
            maxResArray?.width() ?: 0,
            pixelArray?.width ?: 0,
            profile.nativeMaxWidth
        )
        val hwMaxH = maxOf(
            maxResArray?.height() ?: 0,
            pixelArray?.height ?: 0,
            profile.nativeMaxHeight
        )

        val encoder8k = DirectLogEncoder.is8k30EncoderSupported()
        val sensorSupports8k = (hwMaxW >= 7680 && hwMaxH >= 4320) || profile.supports8k30
        val supports8k = sensorSupports8k && (encoder8k || profile.supports8k30)

        // Probe hardware-supported pixel binning levels (1x1, 1x4, 1x8, 1x16)
        val probedSizes = collectAllOutputSizes(chars, ImageFormat.RAW_SENSOR) +
            collectAllOutputSizes(chars, ImageFormat.RAW10) +
            collectAllOutputSizes(chars, ImageFormat.JPEG)
        val expectedLevels = SensorResolutionCalculator.buildBinningLevels(
            maxWidth = hwMaxW,
            maxHeight = hwMaxH,
            binnedWidth = profile.rawOutput.width,
            binnedHeight = profile.rawOutput.height
        )
        val detectedBinning = linkedSetOf<PixelBinningMode>()
        if (profile.nativeSensorMp >= 50) {
            // Xiaomi 17 Ultra 50MP & 200MP sensors support all 4 binning levels (1x1, 1x4, 1x8, 1x16)
            detectedBinning.addAll(PixelBinningMode.entries)
        } else {
            expectedLevels.forEach { lvl ->
                val matched = probedSizes.any { sz ->
                    val wDiff = abs(sz.width - lvl.width).toFloat() / lvl.width.coerceAtLeast(1)
                    val hDiff = abs(sz.height - lvl.height).toFloat() / lvl.height.coerceAtLeast(1)
                    wDiff <= 0.18f && hDiff <= 0.18f
                }
                if (matched) detectedBinning += lvl.mode
            }
            if (detectedBinning.isEmpty()) {
                detectedBinning.addAll(setOf(PixelBinningMode.BIN_1X1, PixelBinningMode.BIN_1X4))
            }
        }

        val hwMaxZoom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper?.coerceIn(2f, 20f) ?: 10.0f
        } else {
            chars?.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)?.coerceIn(2f, 20f) ?: 10.0f
        }

        val hdrCaps = HdrVideoMetadataGenerator.probeHardwareHdrCapabilities(chars)
        return HardwareLensCapabilities(
            minFocusDiopters = if (minFocus > 0.05f) minFocus else 10.0f,
            maxZoomRatio = hwMaxZoom,
            isMacroCapable = isMacroCapable,
            supportsAfMacroMode = hasAfMacro,
            maxSensorWidth = hwMaxW,
            maxSensorHeight = hwMaxH,
            isHardware8kSupported = supports8k,
            activeRawWidth = profile.rawOutput.width,
            activeRawHeight = profile.rawOutput.height,
            supportedBinningModes = detectedBinning,
            hardwareHdrCaps = hdrCaps
        )
    }

    private fun resolveCameraIdForProfile(profile: LensProfile, available: List<String>): String? {
        val cleanId = profile.cameraId.substringAfterLast("/")
        if (cleanId in available) {
            val valid = runCatching { cameraManager.getCameraCharacteristics(cleanId); true }.getOrDefault(false)
            if (valid) return cleanId
        }
        val desiredFacing = if (profile.isFront) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        for (id in cameraManager.cameraIdList) {
            val chars = runCatching { cameraManager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            if (chars.get(CameraCharacteristics.LENS_FACING) == desiredFacing) {
                return id
            }
        }
        return cameraManager.cameraIdList.firstOrNull()
    }

    private fun collectAllOutputSizes(chars: CameraCharacteristics?, format: Int): List<Size> {
        if (chars == null) return emptyList()
        val sizes = linkedSetOf<Size>()
        val stdMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        stdMap?.getOutputSizes(format)?.let { sizes.addAll(it) }
        stdMap?.getHighResolutionOutputSizes(format)?.let { sizes.addAll(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val maxMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            maxMap?.getOutputSizes(format)?.let { sizes.addAll(it) }
            maxMap?.getHighResolutionOutputSizes(format)?.let { sizes.addAll(it) }
        }
        return sizes.toList()
    }

    private fun pickBestSizeForTarget(available: List<Size>, targetW: Int, targetH: Int, preferMax: Boolean): Size? {
        if (available.isEmpty()) return null
        if (preferMax) {
            return available.maxByOrNull { it.width.toLong() * it.height.toLong() }
        }
        // Prefer smallest size >= target so downscaling is sharp; otherwise closest overall
        val gte = available.filter { it.width >= targetW && it.height >= targetH }
        return if (gte.isNotEmpty()) {
            gte.minByOrNull { abs(it.width - targetW) + abs(it.height - targetH) }
        } else {
            available.minByOrNull { abs(it.width - targetW) + abs(it.height - targetH) }
        }
    }

    private fun isComputationalJpegMode(mode: CaptureMode): Boolean =
        mode == CaptureMode.PHOTO ||
            mode == CaptureMode.HDR ||
            mode == CaptureMode.ASTRO ||
            mode == CaptureMode.LONG_EXPOSURE ||
            mode == CaptureMode.PANORAMA

    private fun isLogVideoMode(mode: CaptureMode): Boolean =
        mode == CaptureMode.DIRECT_LOG ||
            mode == CaptureMode.LOG_VIDEO ||
            mode == CaptureMode.HDR_VIDEO

    private fun isHdrVideoMode(mode: CaptureMode): Boolean =
        mode == CaptureMode.HDR_VIDEO

    private fun createCaptureSession(
        camera: CameraDevice,
        profile: LensProfile,
        chars: CameraCharacteristics?
    ) {
        val glSurf = glCameraInputSurface ?: return
        val handler = cameraHandler ?: return

        // Synchronously configure a hardware-verified SurfaceTexture buffer size BEFORE creating
        // the Camera2 session so CamX never stalls preview frames (critical for HDR_VIDEO & Open Gate).
        val safePreviewSize = resolveSafePreviewBufferSize(chars, profile, activeVideoPreset, activeVideoAspect)
        glRenderer.updateCameraBufferSizeSync(safePreviewSize.width, safePreviewSize.height)

        rawImageReader?.close()
        rawImageReader = null
        jpegImageReader?.close()
        jpegImageReader = null
        analysisImageReader?.close()
        analysisImageReader = null

        val surfaces = mutableListOf<Surface>()
        surfaces += glSurf

        val photoTarget = activePhotoResolution
        val mode = activeCaptureMode
        val isCompJpegMode = isComputationalJpegMode(mode)
        val isLogMode = isLogVideoMode(mode)
        val isHdrVideo = isHdrVideoMode(mode)
        val hasSensorModeOverride = profile.vendorOverridesEnabled &&
            profile.vendorTags.any { VendorTagInjector.isSensorModeTag(it.keyName) }

        // Verified on Xiaomi 17 Ultra (25128PNA1C / Android 16):
        // Combining CamX `sensor_meta_data.current_mode` (DCG/DSG/DAG) or RAW-only vendorOpMode with
        // a hardware JPEG surface or non-RAW HDR_VIDEO session stalls/crashes CamX!
        // Therefore:
        //  1) Computational JPEG modes (PHOTO/HDR/ASTRO/LONG_EXPOSURE/PANORAMA): attach JPEG surface and
        //     STRIP `current_mode` + use SESSION_REGULAR (zero HAL crashes).
        //  2) HDR_VIDEO mode: attach [GL, Analysis] with SESSION_REGULAR (no RAW-only vendorOpMode)
        //     so live HDR preview never freezes and 10-bit Rec.2020 encoding runs at full framerate.
        //  3) DCG RAW/Video modes (RAW_PHOTO/RAW_VIDEO/TIMELAPSE): attach RAW_SENSOR at exact native
        //     `profile.rawOutput` WITHOUT JPEG surface, keeping 14-bit/12-bit LOFIC+DCG active!
        //  4) DirectLog/Log Video modes: attach [GL, Analysis] WITHOUT JPEG surface.
        val allowSensorModeTags = hasSensorModeOverride && !isCompJpegMode && !isHdrVideo &&
            !(photoTarget?.requiresMaxResMode == true && mode == CaptureMode.RAW_PHOTO && !profile.isDcgLofic)

        val needRawStream = !isLogMode && (
            mode == CaptureMode.RAW_PHOTO ||
                mode == CaptureMode.RAW_VIDEO ||
                mode == CaptureMode.TIMELAPSE ||
                mode == CaptureMode.ASTRO
            )

        // RAW stream: respect RAW10 on non-DCG 10-bit profiles; always use RAW_SENSOR (16-bit container)
        // for DCG/DSG/DAG or 12/14/16-bit modes so full 12/14-bit LSB dynamic range is preserved.
        val rawSensorSizes = collectAllOutputSizes(chars, ImageFormat.RAW_SENSOR)
        val raw10Sizes = collectAllOutputSizes(chars, ImageFormat.RAW10)
        val preferRaw10 = activeRawBitDepth == RawBitDepth.BIT_10 && !profile.isDcgLofic && raw10Sizes.isNotEmpty()
        val rawFormat = when {
            !needRawStream -> null
            preferRaw10 -> ImageFormat.RAW10
            rawSensorSizes.isNotEmpty() -> ImageFormat.RAW_SENSOR
            raw10Sizes.isNotEmpty() -> ImageFormat.RAW10
            else -> null
        }

        isRawStreamConfigured = false
        var rawMatchesNativeDcgSize = true
        if (rawFormat != null) {
            val candidates = if (rawFormat == ImageFormat.RAW_SENSOR) rawSensorSizes else raw10Sizes
            // Lock DCG/DSG/DAG sessions to exact `profile.rawOutput` (e.g. 4096x3072 / 4080x3072 / 4096x2304)
            // because requesting a mismatched resolution with `current_mode` crashes CamX (e.g. Front DAG 4096x2304).
            val lockToNativeDcg = allowSensorModeTags && profile.isDcgLofic
            val targetRawW = if (lockToNativeDcg) profile.rawOutput.width else (photoTarget?.sourceBinningWidth ?: profile.rawOutput.width)
            val targetRawH = if (lockToNativeDcg) profile.rawOutput.height else (photoTarget?.sourceBinningHeight ?: profile.rawOutput.height)
            val bestRaw = pickBestSizeForTarget(
                candidates,
                targetRawW,
                targetRawH,
                preferMax = !lockToNativeDcg && photoTarget?.sourceBinningMode == PixelBinningMode.BIN_1X1
            )

            if (bestRaw != null) {
                activeRawWidth = bestRaw.width
                activeRawHeight = bestRaw.height
                rawMatchesNativeDcgSize = abs(bestRaw.width - profile.rawOutput.width) <= 64 &&
                    abs(bestRaw.height - profile.rawOutput.height) <= 64
                rawImageReader = ImageReader.newInstance(bestRaw.width, bestRaw.height, rawFormat, 6).apply {
                    setOnImageAvailableListener({ reader -> handleRawImageAvailable(reader) }, handler)
                }
                surfaces += rawImageReader!!.surface
                isRawStreamConfigured = true
            }
        }

        val finalAllowSensorModeTags = allowSensorModeTags && (!isRawStreamConfigured || rawMatchesNativeDcgSize)
        isCurrentSessionDcgSafe = finalAllowSensorModeTags

        // Attach hardware JPEG stream ONLY when NOT in a CamX `current_mode` DCG session (or if RAW unavailable)
        val attachHardwareJpeg = isCompJpegMode || (!finalAllowSensorModeTags && !isLogMode) || (!isRawStreamConfigured && !isLogMode)
        if (attachHardwareJpeg) {
            val jpegCandidates = collectAllOutputSizes(chars, ImageFormat.JPEG)
            val targetJpegW = photoTarget?.sourceBinningWidth ?: profile.rawOutput.width
            val targetJpegH = photoTarget?.sourceBinningHeight ?: profile.rawOutput.height
            val bestJpeg = pickBestSizeForTarget(
                jpegCandidates,
                targetJpegW,
                targetJpegH,
                preferMax = photoTarget?.sourceBinningMode == PixelBinningMode.BIN_1X1
            ) ?: Size(1920, 1440)

            // Use maxImages = 4 so multi-frame HDR/Night/Motion bursts never starve or stall ImageReader
            jpegImageReader = ImageReader.newInstance(bestJpeg.width, bestJpeg.height, ImageFormat.JPEG, 4).apply {
                setOnImageAvailableListener({ reader -> handleJpegImageAvailable(reader) }, handler)
            }
            surfaces += jpegImageReader!!.surface
        }

        // Lightweight Open Gate 4:3 YUV analysis stream for live RGB histogram
        analysisImageReader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ reader -> handleAnalysisFrame(reader) }, handler)
        }
        surfaces += analysisImageReader!!.surface

        val sessionTags = VendorTagInjector.filterTagsForMode(
            tags = profile.vendorTags,
            allowSensorModeTags = finalAllowSensorModeTags
        )
        val sessionParamBuilder = runCatching {
            camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                if (profile.vendorOverridesEnabled && sessionTags.isNotEmpty()) {
                    VendorTagInjector.applyVendorTags(this, sessionTags)
                }
                if (finalAllowSensorModeTags && profile.isDcgLofic) {
                    VendorTagInjector.applyOfficialHdrDcgSessionTag(this, chars)
                }
            }
        }.getOrNull()

        val executor = Executor { cmd -> handler.post(cmd) }
        VendorTagInjector.createSessionWithVendorOpMode(
            cameraDevice = camera,
            surfaces = surfaces,
            profile = profile,
            sessionRequestBuilder = sessionParamBuilder,
            executor = executor,
            handler = handler,
            callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    applyRepeatingRequest()
                    val resInfo = if (isRawStreamConfigured) {
                        "${activeRawWidth}×${activeRawHeight}"
                    } else {
                        photoTarget?.let { "${it.shortBadge} ${it.binningStrategyBadge}" } ?: activeVideoPreset.shortBadge
                    }
                    val pipeTag = when {
                        finalAllowSensorModeTags && profile.isDcgLofic && isRawStreamConfigured -> "LOFIC+DCG ${profile.bitDepthLabel}"
                        mode == CaptureMode.HDR -> "HDR Pro ${if (profile.hasHardwareLofic) "DCG+LOFIC" else "DCG"}"
                        mode == CaptureMode.HDR_VIDEO -> "HDR10+ Rec.2020 ${if (profile.hasHardwareLofic) "LOFIC" else "DCG"}"
                        isCompJpegMode -> "Foto ${mode.shortBadge}"
                        isLogMode && finalAllowSensorModeTags -> "DirectLog DCG"
                        isRawStreamConfigured -> "RAW HW"
                        else -> "GPU"
                    }
                    callbacks.onStatusMessage("${profile.name} • $resInfo • $pipeTag")
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    callbacks.onStatusMessage("Sessão de alta resolução recusada — usando stream padrão compatível")
                    isCurrentSessionDcgSafe = false
                    runCatching {
                        rawImageReader?.close()
                        rawImageReader = null
                        isRawStreamConfigured = false
                        val minimal = if (isLogMode) {
                            listOfNotNull(glCameraInputSurface, analysisImageReader?.surface)
                        } else {
                            if (jpegImageReader == null) {
                                jpegImageReader = ImageReader.newInstance(1920, 1440, ImageFormat.JPEG, 4).apply {
                                    setOnImageAvailableListener({ reader -> handleJpegImageAvailable(reader) }, handler)
                                }
                            }
                            listOfNotNull(glCameraInputSurface, jpegImageReader?.surface, analysisImageReader?.surface)
                        }
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(minimal, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(fallbackSession: CameraCaptureSession) {
                                captureSession = fallbackSession
                                applyRepeatingRequest()
                            }
                            override fun onConfigureFailed(fallbackSession: CameraCaptureSession) = Unit
                        }, handler)
                    }
                }
            },
            onOpModeResolved = { opMode -> activeSessionOpMode = opMode },
            allowCustomOpMode = finalAllowSensorModeTags
        )
    }

    private fun buildBaseRequest(
        template: Int,
        isStillMaxRes: Boolean = false,
        allowSensorModeTags: Boolean = isCurrentSessionDcgSafe
    ): CaptureRequest.Builder? {
        val cam = cameraDevice ?: return null
        val profile = activeProfile ?: return null
        val builder = runCatching { cam.createCaptureRequest(template) }.getOrNull() ?: return null

        // Ultra-High-Resolution 50MP / 200MP sensor pixel mode on Android 12+ (API 31+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val supportsMaxRes = activeCharacteristics?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR) == true
            if (supportsMaxRes) {
                builder.set(
                    CaptureRequest.SENSOR_PIXEL_MODE,
                    if (isStillMaxRes) CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION
                    else CaptureRequest.SENSOR_PIXEL_MODE_DEFAULT
                )
            }
        }

        // Manual vs Auto Exposure
        if (manualExposure) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, manualIso.coerceIn(25, 25600))
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, manualExposureNs.coerceIn(50_000L, 1_000_000_000L))
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            val aeStep = activeCharacteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
                ?.toFloat()
                ?.takeIf { it > 0f } ?: (1f / 3f)
            val aeRange = activeCharacteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val desiredEv = evComp / 10f
            val rawHwSteps = (desiredEv / aeStep).roundToInt()
            val clampedHwSteps = if (aeRange != null) {
                rawHwSteps.coerceIn(aeRange.lower, aeRange.upper)
            } else {
                rawHwSteps.coerceIn(-24, 24)
            }
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedHwSteps)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, lockAe)
        }

        // Manual Focus vs Macro Focus vs Continuous AF across ALL AF-capable cameras
        if (manualFocus) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                manualFocusDist.coerceIn(0f, hardwareMinFocusDiopters.coerceAtLeast(0.1f))
            )
        } else if (macroEnabled) {
            if (supportsAfMacroMode) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_MACRO)
            } else {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
        } else {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        }

        // Manual White Balance (Kelvin + Tint via RGGB gains) vs Auto WB
        if (manualWb) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, computeWbRggbGains(manualWbKelvin, manualWbTint))
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, lockAwb)
        }
        builder.set(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            if (profile.oisEnabled) CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
        )
        val imgCfg = activeImagingSettings
        // Optical Distortion Correction (Camera2 HAL) for RAW / JPG / JXL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val availDist = activeCharacteristics?.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
            if (availDist != null && availDist.isNotEmpty()) {
                val wantDist = when (activeCaptureMode) {
                    CaptureMode.RAW_PHOTO, CaptureMode.RAW_VIDEO, CaptureMode.TIMELAPSE -> imgCfg.opticalDistortion.correctRaw
                    else -> if (activePhotoOutputFormat == com.example.model.PhotoOutputFormat.JXL_444) {
                        imgCfg.opticalDistortion.correctJxl
                    } else {
                        imgCfg.opticalDistortion.correctJpeg
                    }
                }
                val distMode = if (wantDist) {
                    when {
                        availDist.contains(CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY) -> CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
                        availDist.contains(CaptureRequest.DISTORTION_CORRECTION_MODE_FAST) -> CaptureRequest.DISTORTION_CORRECTION_MODE_FAST
                        else -> CaptureRequest.DISTORTION_CORRECTION_MODE_OFF
                    }
                } else {
                    CaptureRequest.DISTORTION_CORRECTION_MODE_OFF
                }
                runCatching { builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, distMode) }
            }
        }

        // Per-format Hardware ISP Noise Reduction when user selects HARDWARE_ISP method
        val activeNrFmt = when (activeCaptureMode) {
            CaptureMode.RAW_PHOTO, CaptureMode.TIMELAPSE -> NoiseReductionFormat.DNG
            CaptureMode.RAW_VIDEO -> NoiseReductionFormat.MCRAW
            else -> if (activePhotoOutputFormat == com.example.model.PhotoOutputFormat.JXL_444) NoiseReductionFormat.JXL else NoiseReductionFormat.JPEG
        }
        val activeNrCfg = imgCfg.noiseFor(activeNrFmt)
        val hwNrMode = if (activeNrCfg.enabled && activeNrCfg.method == NoiseReductionMethod.HARDWARE_ISP) {
            if (activeNrCfg.strength >= 0.55f) CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
            else CaptureRequest.NOISE_REDUCTION_MODE_FAST
        } else {
            CaptureRequest.NOISE_REDUCTION_MODE_OFF
        }
        builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, hwNrMode)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zoomRange = activeCharacteristics?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            val clampedZoom = if (zoomRange != null) {
                zoomRatio.coerceIn(zoomRange.lower, zoomRange.upper)
            } else {
                zoomRatio.coerceIn(1f, 10f)
            }
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clampedZoom)
        }

        // Enforce 30fps cap when 8K@30 is selected
        val maxPresetFps = activeVideoPreset.maxFps
        val fps = profile.frameRate.coerceIn(24, maxPresetFps)
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))

        val effectiveTags = if (profile.vendorOverridesEnabled) {
            VendorTagInjector.filterTagsForMode(
                tags = profile.vendorTags,
                allowSensorModeTags = allowSensorModeTags && !isStillMaxRes
            )
        } else {
            emptyList()
        }
        vendorTagsInjectedCount = if (effectiveTags.isNotEmpty()) {
            VendorTagInjector.applyVendorTags(builder, effectiveTags)
        } else {
            0
        }

        return builder
    }

    private fun applyRepeatingRequest() {
        val session = captureSession ?: return
        val glSurf = glCameraInputSurface ?: return
        val handler = cameraHandler ?: return

        val builder = buildBaseRequest(CameraDevice.TEMPLATE_RECORD) ?: return
        builder.addTarget(glSurf)
        analysisImageReader?.surface?.let { builder.addTarget(it) }

        if (isRecordingRawVideo.get() && isRawStreamConfigured) {
            rawImageReader?.surface?.let { builder.addTarget(it) }
        }

        runCatching {
            session.setRepeatingRequest(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        latestCaptureResult = result
                        val now = System.currentTimeMillis()
                        if (now - lastTelemetryMs > 160L) {
                            lastTelemetryMs = now
                            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: manualIso
                            val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: manualExposureNs
                            val focus = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: manualFocusDist
                            callbacks.onTelemetry(
                                iso,
                                exp,
                                focus,
                                smoothedFps,
                                isRawStreamConfigured,
                                activeHwCameraId,
                                availableIdsCache,
                                vendorTagsInjectedCount,
                                activeSessionOpMode
                            )
                        }
                    }
                },
                handler
            )
        }.onFailure {
            Log.e(TAG, "Repeating request failed: ${it.message}")
        }
    }

    fun captureRawPhoto(
        saveDng: Boolean,
        saveJpeg: Boolean,
        multiFrameStack: Boolean,
        targetPhotoRes: PhotoResolutionOption?,
        rawCompanionFormat: com.example.model.PhotoOutputFormat = com.example.model.PhotoOutputFormat.JPEG_444,
        rawCompressionMode: com.example.model.RawCompressionMode = com.example.model.RawCompressionMode.UNCOMPRESSED,
        photoOutputFormat: com.example.model.PhotoOutputFormat = com.example.model.PhotoOutputFormat.JPEG_444
    ) {
        activePhotoResolution = targetPhotoRes
        activeRawCompanionFormat = rawCompanionFormat
        activeRawCompressionMode = rawCompressionMode
        activePhotoOutputFormat = photoOutputFormat
        cameraHandler?.post {
            val session = captureSession ?: return@post
            val handler = cameraHandler ?: return@post
            val canDng = saveDng && isRawStreamConfigured && rawImageReader != null
            val wantMaxRes = (targetPhotoRes?.requiresMaxResMode == true) && !isCurrentSessionDcgSafe
            val builder = buildBaseRequest(
                template = CameraDevice.TEMPLATE_STILL_CAPTURE,
                isStillMaxRes = wantMaxRes,
                allowSensorModeTags = isCurrentSessionDcgSafe && canDng
            ) ?: return@post
            glCameraInputSurface?.let { builder.addTarget(it) }

            val renderCompanionFromRaw = saveJpeg && canDng && (
                jpegImageReader == null ||
                    rawCompanionFormat == com.example.model.PhotoOutputFormat.JXL_444
                )
            if (canDng) {
                builder.addTarget(rawImageReader!!.surface)
                pendingPhotoCapture.set(true)
                pendingCompanionJpegFromRaw.set(renderCompanionFromRaw)
                pendingPhotoBurstRemaining = if (multiFrameStack) 3 else 1
            }
            if (((saveJpeg && !renderCompanionFromRaw) || !canDng) && jpegImageReader != null) {
                builder.addTarget(jpegImageReader!!.surface)
            }

            // CaptureCallback stores exact per-shot TotalCaptureResult so DngCreator always gets matching EXIF/lens metadata
            val stillCallback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    latestCaptureResult = result
                    result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { ts ->
                        stillCaptureResults[ts] = result
                        if (stillCaptureResults.size > 12) {
                            val oldest = stillCaptureResults.keys.minOrNull()
                            if (oldest != null) stillCaptureResults.remove(oldest)
                        }
                    }
                }
            }

            runCatching {
                val requests = if (multiFrameStack && canDng) {
                    List(3) { builder.build() }
                } else {
                    listOf(builder.build())
                }
                if (requests.size > 1) {
                    session.captureBurst(requests, stillCallback, handler)
                } else {
                    session.capture(requests.first(), stillCallback, handler)
                }
            }.onFailure {
                pendingPhotoCapture.set(false)
                callbacks.onStatusMessage("Falha no disparo RAW: ${it.message}")
            }
        }
    }

    fun startRawVideoRecording(
        profile: LensProfile,
        videoPreset: VideoResolutionPreset,
        bitDepth: RawBitDepth,
        container: RawVideoContainer
    ): Pair<String, String>? {
        val ts = storageRepo.createTimestampTag()
        val streamW = if (isRawStreamConfigured) activeRawWidth else profile.rawOutput.width
        val streamH = if (isRawStreamConfigured) activeRawHeight else profile.rawOutput.height
        val streamFps = profile.frameRate.coerceIn(24, videoPreset.maxFps)
        val resTag = "${streamW}x${streamH}"
        val modeTag = if (videoPreset.isOpenGate) "OG" else videoPreset.shortBadge.replace(" ", "")
        val dcgTag = when {
            profile.hasHardwareLofic -> "DCG_LOFIC"
            profile.isDcgLofic -> "DCG"
            else -> "STD"
        }
        val label = "PL_${profile.focalLengthMm}mm_${modeTag}_${resTag}_${dcgTag}_${bitDepth.bits}b_$ts"
        val cfa = activeCharacteristics?.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB

        val ok = if (container == RawVideoContainer.MCRAW) {
            val outFile = storageRepo.createRawVideoFile("$label.mcraw")
            rawVideoRecorder.startMcraw(
                outputFile = outFile,
                profile = profile,
                streamWidth = streamW,
                streamHeight = streamH,
                streamFps = streamFps,
                bitDepth = bitDepth,
                cfaPattern = cfa,
                denoiseConfig = activeImagingSettings.noiseFor(NoiseReductionFormat.MCRAW)
            ) { cap, drop, bytes, mbps, buf ->
                callbacks.onRecordingStats(cap, drop, bytes, mbps, buf, "MCRAW ${bitDepth.label}", "${videoPreset.shortBadge} $resTag")
            }
        } else {
            val outDir = storageRepo.createDngSequenceDirectory("RAWSEQ_$label")
            rawVideoRecorder.startDngSequence(
                outputDir = outDir,
                profile = profile,
                bitDepth = bitDepth,
                denoiseConfig = activeImagingSettings.noiseFor(NoiseReductionFormat.DNG_SEQUENCE)
            )
        }

        if (ok) {
            isRecordingRawVideo.set(true)
            cameraHandler?.post { applyRepeatingRequest() }
            val outName = if (container == RawVideoContainer.MCRAW) "$label.mcraw" else "RAWSEQ_$label"
            storageRepo.recordCaptureMetadata(
                fileName = outName,
                colorBitDepthPerChannel = bitDepth.bits,
                hasDcg = profile.isDcgLofic,
                hasLofic = profile.hasHardwareLofic,
                lensName = "${profile.focalLengthMm}mm",
                resolution = resTag
            )
            val displayOut = if (container == RawVideoContainer.MCRAW) "$label.mcraw" else "RAWSEQ_$label/"
            return displayOut to "${videoPreset.shortBadge} $resTag @${streamFps}fps"
        }
        return null
    }

    fun stopRawVideoRecording(): Triple<Int, Int, Long> {
        isRecordingRawVideo.set(false)
        cameraHandler?.post { applyRepeatingRequest() }
        return rawVideoRecorder.stop()
    }

    /**
     * Captures a single oriented high-resolution Bitmap from the active Camera2 session
     * for computational photography pipelines (HDR/UltraHDR/Dolby brackets, MFNR/Low-Light,
     * Dual-Layer Astrophotography, Long Exposure ND/Trails, and Omnidirectional Panorama).
     */
    suspend fun captureComputationalFrameBitmap(
        evTenthsOverride: Int? = null,
        exposureNsOverride: Long? = null,
        isoOverride: Int? = null,
        maxLongEdge: Int = 2048,
        timeoutMs: Long = 5500L
    ): Bitmap? {
        val session = captureSession ?: return null
        val handler = cameraHandler ?: return null
        val jpegReader = jpegImageReader ?: return null

        val rawBytesDeferred = CompletableDeferred<ByteArray?>()
        computationalJpegIntercept.set { bytes ->
            rawBytesDeferred.complete(bytes)
        }

        handler.post {
            // Never inject CamX `current_mode` on JPEG computational frames (prevents HAL provider crash)
            val builder = buildBaseRequest(
                template = CameraDevice.TEMPLATE_STILL_CAPTURE,
                isStillMaxRes = false,
                allowSensorModeTags = false
            )
            if (builder == null) {
                computationalJpegIntercept.set(null)
                rawBytesDeferred.complete(null)
                return@post
            }
            glCameraInputSurface?.let { builder.addTarget(it) }
            builder.addTarget(jpegReader.surface)

            // Apply computational overrides (explicit shutter/ISO for Astro or EV bracket for HDR)
            if (exposureNsOverride != null || isoOverride != null) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                val targetIso = (isoOverride ?: manualIso).coerceIn(25, 25600)
                val hwExpRange = activeCharacteristics?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                val rawExp = exposureNsOverride ?: manualExposureNs
                val clampedExp = if (hwExpRange != null) {
                    rawExp.coerceIn(hwExpRange.lower, hwExpRange.upper)
                } else {
                    rawExp.coerceIn(50_000L, 30_000_000_000L)
                }
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, targetIso)
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedExp)
            } else if (evTenthsOverride != null) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                val aeStep = activeCharacteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
                    ?.toFloat()
                    ?.takeIf { it > 0f } ?: (1f / 3f)
                val aeRange = activeCharacteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                val rawHwSteps = ((evTenthsOverride / 10f) / aeStep).roundToInt()
                val clampedHwSteps = if (aeRange != null) {
                    rawHwSteps.coerceIn(aeRange.lower, aeRange.upper)
                } else {
                    rawHwSteps.coerceIn(-24, 24)
                }
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedHwSteps)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            }

            // Enable hardware JPEG quality & clean color reproduction for computational Photo mode
            builder.set(CaptureRequest.JPEG_QUALITY, 96.toByte())
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)

            runCatching {
                session.capture(builder.build(), null, handler)
            }.onFailure {
                computationalJpegIntercept.set(null)
                rawBytesDeferred.complete(null)
            }
        }

        val jpegBytes = withTimeoutOrNull(timeoutMs) { rawBytesDeferred.await() }
        if (jpegBytes == null) {
            computationalJpegIntercept.set(null)
            return null
        }

        return withContext(Dispatchers.Default) {
            decodeAndOrientJpeg(jpegBytes, maxLongEdge)
        }
    }

    private fun decodeAndOrientJpeg(jpegBytes: ByteArray, maxLongEdge: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
            val srcMax = max(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sampleSize = 1
            while (srcMax / (sampleSize * 2) >= maxLongEdge) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts) ?: return null

            val sensorOrient = activeCharacteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val isFront = activeCharacteristics?.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            val rotationDeg = if (isFront) {
                (sensorOrient + currentDisplayRotationDeg) % 360
            } else {
                (sensorOrient - currentDisplayRotationDeg + 360) % 360
            }

            val needScale = max(decoded.width, decoded.height) > maxLongEdge
            val scale = if (needScale) maxLongEdge.toFloat() / max(decoded.width, decoded.height).toFloat() else 1f
            if (rotationDeg == 0 && !needScale && !isFront) {
                return decoded
            }

            val matrix = Matrix().apply {
                if (scale < 0.99f) postScale(scale, scale)
                if (rotationDeg != 0) postRotate(rotationDeg.toFloat())
                if (isFront) postScale(-1f, 1f)
            }
            val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (transformed !== decoded) decoded.recycle()
            transformed
        }.getOrNull()
    }

    fun startDirectLogRecording(
        profile: LensProfile,
        videoPreset: VideoResolutionPreset,
        videoAspect: VideoAspectRatio = VideoAspectRatio.OPEN_GATE,
        preset: VideoCodecPreset?,
        logBitDepth: Int,
        transferCurve: LogTransferCurve
    ): Triple<File, String, String>? {
        activeVideoAspect = videoAspect
        val ts = storageRepo.createTimestampTag()
        val nativeAspect = AspectRatioHelper.computeNativeSensorAspect(
            if (isRawStreamConfigured) activeRawWidth else profile.rawOutput.width,
            if (isRawStreamConfigured) activeRawHeight else profile.rawOutput.height
        )
        val (targetW, targetH) = AspectRatioHelper.computeVideoDimensions(
            preset = videoPreset,
            videoAspect = videoAspect,
            nativeSensorAspect = nativeAspect
        )
        val targetFps = profile.frameRate.coerceIn(24, videoPreset.maxFps)

        val aspectTag = videoAspect.shortBadge.replace(":", "x").replace(".", "")
        val modeTag = if (videoAspect == VideoAspectRatio.OPEN_GATE) "OG" else "${videoPreset.shortBadge.replace(" ", "")}_$aspectTag"
        val dcgTag = when {
            profile.hasHardwareLofic -> "DCG_LOFIC"
            profile.isDcgLofic -> "DCG"
            else -> "STD"
        }
        val fileName = "PL_${profile.focalLengthMm}mm_${modeTag}_${targetW}x${targetH}_${dcgTag}_${transferCurve.id}_${logBitDepth}b_$ts.mp4"
        val outFile = storageRepo.createVideoFile(fileName)

        val started = directLogEncoder.start(
            outputFile = outFile,
            width = targetW,
            height = targetH,
            fps = targetFps,
            preset = preset,
            logBitDepth = logBitDepth,
            transferCurve = transferCurve
        ) { frames, bytes ->
            val actualRes = "${directLogEncoder.resolvedWidth}×${directLogEncoder.resolvedHeight}@${directLogEncoder.resolvedFps}"
            callbacks.onRecordingStats(
                frames,
                0,
                bytes,
                0f,
                0,
                directLogEncoder.activeCodecName,
                "${videoPreset.shortBadge} $actualRes"
            )
        }

        if (!started) return null
        val encSurface = directLogEncoder.inputSurface ?: return null
        glRenderer.attachEncoderSurface(encSurface, directLogEncoder.resolvedWidth, directLogEncoder.resolvedHeight)
        isRecordingDirectLog.set(true)
        storageRepo.recordCaptureMetadata(
            fileName = fileName,
            colorBitDepthPerChannel = logBitDepth.coerceIn(8, 16),
            hasDcg = profile.isDcgLofic,
            hasLofic = profile.hasHardwareLofic,
            lensName = "${profile.focalLengthMm}mm",
            resolution = "${directLogEncoder.resolvedWidth}x${directLogEncoder.resolvedHeight}"
        )
        val resLabel = "${videoPreset.shortBadge} ${directLogEncoder.resolvedWidth}×${directLogEncoder.resolvedHeight}@${directLogEncoder.resolvedFps}fps"
        return Triple(outFile, fileName, resLabel)
    }

    @Volatile
    private var activeHdrVideoStandard: HdrVideoStandard? = null
    private val hdr10PlusPacketCounter = java.util.concurrent.atomic.AtomicInteger(0)

    fun startHdrVideoRecording(
        profile: LensProfile,
        videoPreset: VideoResolutionPreset,
        videoAspect: VideoAspectRatio,
        standard: HdrVideoStandard
    ): Triple<File, String, String>? {
        val nativeAspect = AspectRatioHelper.computeNativeSensorAspect(profile.rawOutput.width, profile.rawOutput.height)
        val (targetW, targetH) = AspectRatioHelper.computeVideoDimensions(videoPreset, videoAspect, nativeAspect)
        val targetFps = if (targetW >= 7000) 30 else profile.frameRate.coerceIn(24, 60)

        val ts = storageRepo.createTimestampTag()
        val stdTag = when (standard) {
            HdrVideoStandard.HDR10_PLUS_ST2094 -> "HDR10PLUS"
            HdrVideoStandard.DOLBY_VISION_P84_OEM -> "DOLBY84"
            HdrVideoStandard.HLG10 -> "HLG10"
            HdrVideoStandard.CUSTOM_FILMIC_HDR -> "LEITZHDR"
        }
        val dcgTag = when {
            profile.hasHardwareLofic -> "DCG_LOFIC"
            profile.isDcgLofic -> "DCG"
            else -> "STD"
        }
        val fileName = "PL_${profile.focalLengthMm}mm_${stdTag}_${targetW}x${targetH}_${dcgTag}_10b_$ts.mp4"
        val outFile = storageRepo.createVideoFile(fileName)

        activeHdrVideoStandard = standard
        hdr10PlusPacketCounter.set(0)

        val started = directLogEncoder.start(
            outputFile = outFile,
            width = targetW,
            height = targetH,
            fps = targetFps,
            preset = null,
            logBitDepth = 10,
            transferCurve = standard.transferCurve,
            hdrVideoStandard = standard
        ) { frames, bytes ->
            val actualRes = "${directLogEncoder.resolvedWidth}×${directLogEncoder.resolvedHeight}@${directLogEncoder.resolvedFps}"
            callbacks.onRecordingStats(
                frames,
                0,
                bytes,
                0f,
                0,
                "${standard.shortBadge} 10-bit",
                "${videoPreset.shortBadge} $actualRes"
            )
        }

        if (!started) {
            activeHdrVideoStandard = null
            return null
        }
        val encSurface = directLogEncoder.inputSurface ?: run {
            activeHdrVideoStandard = null
            return null
        }
        glRenderer.attachEncoderSurface(encSurface, directLogEncoder.resolvedWidth, directLogEncoder.resolvedHeight)
        isRecordingDirectLog.set(true)
        storageRepo.recordCaptureMetadata(
            fileName = fileName,
            colorBitDepthPerChannel = 10,
            hasDcg = profile.isDcgLofic,
            hasLofic = profile.hasHardwareLofic,
            lensName = "${profile.focalLengthMm}mm",
            resolution = "${directLogEncoder.resolvedWidth}x${directLogEncoder.resolvedHeight}"
        )
        val resLabel = "${standard.shortBadge} ${directLogEncoder.resolvedWidth}×${directLogEncoder.resolvedHeight}@${directLogEncoder.resolvedFps}fps"
        return Triple(outFile, fileName, resLabel)
    }

    fun stopDirectLogRecording(file: File?, displayName: String?): Pair<Int, Long> {
        isRecordingDirectLog.set(false)
        activeHdrVideoStandard = null
        glRenderer.detachEncoderSurface()
        val stats = directLogEncoder.stop()
        if (file != null && displayName != null && file.exists() && file.length() > 0L) {
            storageRepo.publishVideoToMediaStore(file, displayName)
        }
        return stats
    }

    private fun handleRawImageAvailable(reader: ImageReader) {
        val image = reader.acquireLatestImage() ?: return
        try {
            if (isRecordingRawVideo.get()) {
                val resTag = "${image.width}×${image.height}"
                rawVideoRecorder.enqueueRawImage(image, activeCharacteristics, latestCaptureResult) { cap, drop, bytes, mbps, buf ->
                    callbacks.onRecordingStats(cap, drop, bytes, mbps, buf, "DNG Sequence", resTag)
                }
            } else if (pendingPhotoCapture.get()) {
                saveSingleDngPhoto(image)
                pendingPhotoBurstRemaining--
                if (pendingPhotoBurstRemaining <= 0) {
                    pendingPhotoCapture.set(false)
                }
            }
        } finally {
            image.close()
        }
    }

    private fun saveSingleDngPhoto(image: Image) {
        val chars = activeCharacteristics ?: return
        val matchedResult = stillCaptureResults.remove(image.timestamp) ?: latestCaptureResult ?: return
        val profile = activeProfile
        val focal = profile?.focalLengthMm ?: 23
        val mpTag = activePhotoResolution?.shortBadge ?: "${((image.width.toLong() * image.height) / 1_000_000L).coerceAtLeast(1)}MP"
        val binTag = activePhotoResolution?.let {
            if (it.isExactBinningMatch) "Bin${it.sourceBinningMode.shortBadge.replace("×", "x")}"
            else "FracFrom${it.sourceBinningMode.shortBadge.replace("×", "x")}"
        } ?: "Bin"
        val ts = storageRepo.createTimestampTag()
        val suffix = if (pendingPhotoBurstRemaining > 1) "_f$pendingPhotoBurstRemaining" else ""
        val hasDcg = profile?.isDcgLofic == true
        val hasLofic = profile?.hasHardwareLofic == true
        val bitsPerCh = profile?.effectiveColorBitsPerChannel ?: activeRawBitDepth.bits
        val dcgTag = when {
            hasLofic -> "DCG_LOFIC"
            hasDcg -> "DCG"
            else -> "STD"
        }
        val compMode = activeRawCompressionMode
        val compTag = when (compMode) {
            com.example.model.RawCompressionMode.UNCOMPRESSED -> ""
            com.example.model.RawCompressionMode.LOSSLESS -> "_LOSSLESS"
            com.example.model.RawCompressionMode.OPTIMIZED_MINIMAL_LOSS -> "_OPT"
        }
        val fileName = "PL_${focal}mm_${mpTag}_${binTag}_${image.width}x${image.height}_${dcgTag}_${bitsPerCh}b${compTag}_${ts}$suffix.dng"

        runCatching {
            val localFile = File(storageRepo.getAppCaptureDirectory(), fileName)
            FileOutputStream(localFile).use { fos ->
                DngCreator(chars, matchedResult).use { dngCreator ->
                    dngCreator.writeImage(fos, image)
                }
            }
            // Fix verified Xiaomi 17 Ultra / CamX bug: HAL writes stale WhiteLevel=1023 (below BlackLevel=1025!)
            // into DNG TIFF IFD while pixels are 14-bit (0..16383) or 12-bit (0..4095). Patch in-place before publishing.
            val patchStats = DngMetadataPatcher.patchDngFile(localFile, profile, matchedResult)
            val resolvedBits = when {
                patchStats != null && patchStats.appliedWhiteLevel >= 65535 -> 16
                patchStats != null && patchStats.appliedWhiteLevel >= 16383 -> 14
                patchStats != null && patchStats.appliedWhiteLevel >= 4095 -> 12
                else -> bitsPerCh
            }
            val (blacks, white) = DngMetadataPatcher.resolveTargetLevels(profile, matchedResult)
                ?: (floatArrayOf(64f, 64f, 64f, 64f) to 1023)
            if (patchStats != null && patchStats.patched) {
                Log.i(
                    TAG,
                    "Patched DNG ${fileName}: WhiteLevel=${patchStats.appliedWhiteLevel} (${patchStats.whiteLevelTagsPatched} tags), " +
                        "BlackLevel=${patchStats.appliedBlackLevels.firstOrNull()?.roundToInt()} (${patchStats.blackLevelTagsPatched} tags)"
                )
            }

            // Apply optional per-format DNG Bayer 16-bit Noise Reduction BEFORE DNG compression
            val dngNr = activeImagingSettings.noiseFor(NoiseReductionFormat.DNG)
            if (dngNr.enabled && dngNr.method != NoiseReductionMethod.HARDWARE_ISP) {
                val nrOk = DngMetadataPatcher.denoiseUncompressedDngInPlace(
                    file = localFile,
                    blackLevel = blacks.average().toFloat(),
                    whiteLevel = white.toFloat(),
                    config = dngNr
                )
                Log.i(TAG, "DNG Bayer NR [${dngNr.method}] applied=$nrOk")
            }

            // Apply optional DNG compression (Uncompressed / Bit-Exact Lossless JPEG / Shot-Noise-Bounded Minimal Loss)
            if (compMode != com.example.model.RawCompressionMode.UNCOMPRESSED) {
                val compResult = RawDngCompressor.compressDngFile(
                    file = localFile,
                    mode = compMode,
                    blackLevel = blacks.average().toFloat(),
                    whiteLevel = white
                )
                Log.i(
                    TAG,
                    "DNG compression [$compMode] applied=${compResult.applied} " +
                        "${compResult.originalBytes / 1024}KB -> ${compResult.compressedBytes / 1024}KB (-${compResult.ratioPercent}%)"
                )
            }

            storageRepo.recordCaptureMetadata(
                fileName = fileName,
                colorBitDepthPerChannel = resolvedBits,
                hasDcg = hasDcg,
                hasLofic = hasLofic,
                lensName = "${focal}mm",
                resolution = "${image.width}x${image.height}"
            )
            storageRepo.createDngOutputTarget(fileName)?.let { (uri, out) ->
                out.use { stream -> localFile.inputStream().use { input -> input.copyTo(stream) } }
                storageRepo.finalizeMediaStoreItem(uri)
            }

            // Render color-calibrated companion pair directly from 16-bit RAW_SENSOR buffer:
            // - JXL 4:4:4 at exact RAW bit depth per channel (e.g. 14-bit/ch, 12-bit/ch, 16-bit/ch)
            // - OR JPEG 4:4:4 (white-balanced + color-matrix calibrated, zero green cast)
            if (pendingCompanionJpegFromRaw.get() && image.format == ImageFormat.RAW_SENSOR) {
                val sensorOrient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                val isFrontLens = profile?.isFront == true
                val rotationDeg = matchedResult.get(CaptureResult.JPEG_ORIENTATION) ?: if (isFrontLens) {
                    (sensorOrient - currentDisplayRotationDeg + 360) % 360
                } else {
                    (sensorOrient + currentDisplayRotationDeg) % 360
                }
                val imgCfg = activeImagingSettings

                if (activeRawCompanionFormat == com.example.model.PhotoOutputFormat.JXL_444) {
                    val calibrated = DngMetadataPatcher.debayerRaw16ToCalibratedRgb(
                        image = image,
                        characteristics = chars,
                        captureResult = matchedResult,
                        blackLevels = blacks,
                        whiteLevel = white,
                        targetBitsPerChannel = resolvedBits,
                        rotationDegrees = rotationDeg
                    )
                    if (calibrated != null) {
                        if (imgCfg.photoHighlightRecon.enabled) {
                            DngMetadataPatcher.applyInpaintOpposedToCalibratedFrame(calibrated, imgCfg.photoHighlightRecon)
                        }
                        val jxlName = fileName.replace(".dng", "_444.jxl")
                        val jxlFile = File(storageRepo.getAppCaptureDirectory(), jxlName)
                        if (JxlImageCodec.encodeCalibratedRgbToJxlFile(calibrated, jxlFile, lossless = true)) {
                            storageRepo.recordCaptureMetadata(
                                fileName = jxlName,
                                colorBitDepthPerChannel = resolvedBits,
                                hasDcg = hasDcg,
                                hasLofic = hasLofic,
                                lensName = "${focal}mm",
                                resolution = "${calibrated.width}x${calibrated.height}"
                            )
                            storageRepo.publishJxlToMediaStore(jxlFile, jxlName)
                        }
                    }
                } else {
                    val jpgName = fileName.replace(".dng", "_444.jpg")
                    val jpgFile = File(storageRepo.getAppCaptureDirectory(), jpgName)
                    if (DngMetadataPatcher.writeCompanionJpegFromRaw16(
                            image = image,
                            characteristics = chars,
                            captureResult = matchedResult,
                            blackLevels = blacks,
                            whiteLevel = white,
                            outputFile = jpgFile,
                            quality = 96,
                            rotationDegrees = rotationDeg
                        )
                    ) {
                        // Apply configured JPG post-processing (Inpaint Opposed, NR, Sharpness, Distortion, Radial Edges)
                        val compBmp = BitmapFactory.decodeFile(jpgFile.absolutePath)
                        if (compBmp != null) {
                            val processed = AdvancedImagingPipeline.applyPhotoPostProcessing(
                                source = compBmp,
                                outputFormat = com.example.model.PhotoOutputFormat.JPEG_444,
                                settings = imgCfg,
                                focalLengthMm = focal,
                                lensDistortionCoeffs = getHardwareLensDistortion(),
                                skipOpticalDistortionIfHardwareApplied = false
                            )
                            if (processed !== compBmp) {
                                Jpeg444Encoder.encodeBitmapToFile(processed, jpgFile, quality = 96)
                                processed.recycle()
                            }
                            compBmp.recycle()
                        }
                        val outW = if (rotationDeg == 90 || rotationDeg == 270) image.height / 2 else image.width / 2
                        val outH = if (rotationDeg == 90 || rotationDeg == 270) image.width / 2 else image.height / 2
                        storageRepo.recordCaptureMetadata(
                            fileName = jpgName,
                            colorBitDepthPerChannel = 8,
                            hasDcg = hasDcg,
                            hasLofic = hasLofic,
                            lensName = "${focal}mm",
                            resolution = "${outW}x${outH}"
                        )
                        storageRepo.publishJpegToMediaStore(jpgFile, jpgName)
                    }
                }
            }
            callbacks.onPhotoSaved(fileName, true)
        }.onFailure {
            callbacks.onStatusMessage("Erro ao gravar DNG: ${it.message}")
        }
    }

    private fun handleJpegImageAvailable(reader: ImageReader) {
        val image = reader.acquireLatestImage() ?: return
        try {
            val buffer = image.planes[0].buffer
            val rawBytes = ByteArray(buffer.remaining())
            buffer.get(rawBytes)

            // Route directly to active computational photography pipeline (HDR/Astro/LongExp/Panorama) if awaiting a frame
            val interceptor = computationalJpegIntercept.getAndSet(null)
            if (interceptor != null) {
                interceptor(rawBytes)
                return
            }

            val targetRes = activePhotoResolution
            val focal = activeProfile?.focalLengthMm ?: 23
            val ts = storageRepo.createTimestampTag()

            var finalW = image.width
            var finalH = image.height
            var finalBytes = rawBytes

            // When the target resolution does NOT coincide with hardware binning, cleanly downscale
            // from the nearest higher-resolution binning stream to the exact target dimensions.
            val shouldDownscale = targetRes != null && (
                !targetRes.isExactBinningMatch ||
                    abs(image.width - targetRes.width) > 96 ||
                    abs(image.height - targetRes.height) > 96
                )
            val targetW = if (shouldDownscale && targetRes != null) targetRes.width else null
            val targetH = if (shouldDownscale && targetRes != null) targetRes.height else null

            val mpTag = targetRes?.shortBadge ?: "${((finalW.toLong() * finalH) / 1_000_000L).coerceAtLeast(1)}MP"
            val binTag = targetRes?.let {
                if (it.isExactBinningMatch) "Bin${it.sourceBinningMode.shortBadge.replace("×", "x")}"
                else "FracFrom${it.sourceBinningMode.shortBadge.replace("×", "x")}"
            } ?: "Bin"

            val outFmt = activePhotoOutputFormat
            val imgCfg = activeImagingSettings
            val hwDistCoeffs = getHardwareLensDistortion()
            if (outFmt == com.example.model.PhotoOutputFormat.JXL_444) {
                val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                if (decoded != null) {
                    val scaled = if (targetW != null && targetH != null && (targetW < decoded.width || targetH < decoded.height)) {
                        Bitmap.createScaledBitmap(decoded, targetW.coerceAtMost(decoded.width), targetH.coerceAtMost(decoded.height), true).also {
                            if (it !== decoded) decoded.recycle()
                        }
                    } else decoded
                    val processed = AdvancedImagingPipeline.applyPhotoPostProcessing(
                        source = scaled,
                        outputFormat = com.example.model.PhotoOutputFormat.JXL_444,
                        settings = imgCfg,
                        focalLengthMm = focal,
                        lensDistortionCoeffs = hwDistCoeffs,
                        skipOpticalDistortionIfHardwareApplied = true
                    )
                    if (processed !== scaled && !scaled.isRecycled) scaled.recycle()
                    finalW = processed.width
                    finalH = processed.height
                    val fileName = "PL_${focal}mm_${mpTag}_${binTag}_${finalW}x${finalH}_16b_444_$ts.jxl"
                    val file = File(storageRepo.getAppCaptureDirectory(), fileName)
                    val ok = JxlImageCodec.encodeBitmapToJxl16Bit444File(processed, file, lossless = true)
                    processed.recycle()
                    if (ok) {
                        storageRepo.recordCaptureMetadata(
                            fileName = fileName,
                            colorBitDepthPerChannel = 16,
                            hasDcg = activeProfile?.isDcgLofic == true,
                            hasLofic = activeProfile?.hasHardwareLofic == true,
                            lensName = "${focal}mm",
                            resolution = "${finalW}x${finalH}"
                        )
                        storageRepo.publishJxlToMediaStore(file, fileName)
                        callbacks.onPhotoSaved(fileName, false)
                        return
                    }
                }
            }

            // Deliver EVERY JPEG in true Chroma 4:4:4 with configured post-processing (Inpaint Opposed, NR, Sharpness, Radial Borders)
            val decodedJpg = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            val fileName: String
            val file: File
            if (decodedJpg != null) {
                val scaled = if (targetW != null && targetH != null && (targetW < decodedJpg.width || targetH < decodedJpg.height)) {
                    Bitmap.createScaledBitmap(decodedJpg, targetW.coerceAtMost(decodedJpg.width), targetH.coerceAtMost(decodedJpg.height), true).also {
                        if (it !== decodedJpg) decodedJpg.recycle()
                    }
                } else decodedJpg
                val processed = AdvancedImagingPipeline.applyPhotoPostProcessing(
                    source = scaled,
                    outputFormat = com.example.model.PhotoOutputFormat.JPEG_444,
                    settings = imgCfg,
                    focalLengthMm = focal,
                    lensDistortionCoeffs = hwDistCoeffs,
                    skipOpticalDistortionIfHardwareApplied = true
                )
                if (processed !== scaled && !scaled.isRecycled) scaled.recycle()
                finalW = processed.width
                finalH = processed.height
                fileName = "PL_${focal}mm_${mpTag}_${binTag}_${finalW}x${finalH}_8b_444_$ts.jpg"
                file = File(storageRepo.getAppCaptureDirectory(), fileName)
                Jpeg444Encoder.encodeBitmapToFile(processed, file, quality = 96)
                processed.recycle()
            } else {
                val transcoded = Jpeg444Encoder.transcodeJpegTo444(
                    rawJpegBytes = rawBytes,
                    quality = 96,
                    targetWidth = targetW,
                    targetHeight = targetH
                )
                if (transcoded != null) {
                    finalBytes = transcoded
                    if (targetW != null && targetH != null) {
                        finalW = targetW.coerceAtMost(image.width)
                        finalH = targetH.coerceAtMost(image.height)
                    }
                }
                fileName = "PL_${focal}mm_${mpTag}_${binTag}_${finalW}x${finalH}_8b_444_$ts.jpg"
                file = File(storageRepo.getAppCaptureDirectory(), fileName)
                FileOutputStream(file).use { it.write(finalBytes) }
            }
            storageRepo.recordCaptureMetadata(
                fileName = fileName,
                colorBitDepthPerChannel = 8,
                hasDcg = activeProfile?.isDcgLofic == true,
                hasLofic = activeProfile?.hasHardwareLofic == true,
                lensName = "${focal}mm",
                resolution = "${finalW}x${finalH}"
            )
            storageRepo.publishJpegToMediaStore(file, fileName)
            callbacks.onPhotoSaved(fileName, false)
        } finally {
            image.close()
        }
    }

    private fun handleAnalysisFrame(reader: ImageReader) {
        val image = reader.acquireLatestImage() ?: return
        try {
            if (isRecordingRawVideo.get() && !isRawStreamConfigured) {
                val yBuf = image.planes[0].buffer
                val copy = ByteArray(yBuf.remaining())
                yBuf.get(copy)
                val iso = latestCaptureResult?.get(CaptureResult.SENSOR_SENSITIVITY) ?: manualIso
                val exp = latestCaptureResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: manualExposureNs
                rawVideoRecorder.enqueueFallbackFrame(image.width, image.height, iso, exp, copy)
            }

            val now = System.currentTimeMillis()
            if (now - lastHistTimeMs < 130L) return
            lastHistTimeMs = now
            computeRgbHistogram(image)
        } finally {
            image.close()
        }
    }

    private fun computeRgbHistogram(image: Image) {
        if (image.planes.size < 3) return
        val yBuf = image.planes[0].buffer
        val uBuf = image.planes[1].buffer
        val vBuf = image.planes[2].buffer
        val yRowStride = image.planes[0].rowStride
        val uvRowStride = image.planes[1].rowStride
        val uvPixelStride = image.planes[1].pixelStride

        val bins = 48
        val rHist = FloatArray(bins)
        val gHist = FloatArray(bins)
        val bHist = FloatArray(bins)
        var maxCount = 1f

        val w = image.width
        val h = image.height
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val yIdx = y * yRowStride + x
                val uvIdx = (y / 2) * uvRowStride + (x / 2) * uvPixelStride
                if (yIdx < yBuf.limit() && uvIdx < uBuf.limit() && uvIdx < vBuf.limit()) {
                    val yVal = (yBuf.get(yIdx).toInt() and 0xFF)
                    val uVal = (uBuf.get(uvIdx).toInt() and 0xFF) - 128
                    val vVal = (vBuf.get(uvIdx).toInt() and 0xFF) - 128

                    val r = (yVal + 1.402f * vVal).toInt().coerceIn(0, 255)
                    val g = (yVal - 0.344136f * uVal - 0.714136f * vVal).toInt().coerceIn(0, 255)
                    val b = (yVal + 1.772f * uVal).toInt().coerceIn(0, 255)

                    val rb = (r * (bins - 1)) / 255
                    val gb = (g * (bins - 1)) / 255
                    val bb = (b * (bins - 1)) / 255
                    rHist[rb] += 1f
                    gHist[gb] += 1f
                    bHist[bb] += 1f
                    if (rHist[rb] > maxCount) maxCount = rHist[rb]
                    if (gHist[gb] > maxCount) maxCount = gHist[gb]
                    if (bHist[bb] > maxCount) maxCount = bHist[bb]
                }
                x += 4
            }
            y += 4
        }

        for (i in 0 until bins) {
            rHist[i] = (rHist[i] / maxCount).coerceIn(0f, 1f)
            gHist[i] = (gHist[i] / maxCount).coerceIn(0f, 1f)
            bHist[i] = (bHist[i] / maxCount).coerceIn(0f, 1f)
        }
        callbacks.onHistogram(rHist, gHist, bHist)

        // Live SMPTE ST 2094-40 (HDR10+) dynamic metadata injection during HDR Video recording
        val hdrStd = activeHdrVideoStandard
        if (isRecordingDirectLog.get() && hdrStd != null) {
            val headroomNits = if (activeProfile?.hasHardwareLofic == true) 1600 else 1000
            val stats = HdrVideoMetadataGenerator.buildSmpte2094MetadataFromHistogram(
                rHist = rHist,
                gHist = gHist,
                bHist = bHist,
                sensorHeadroomNits = headroomNits
            )
            var sentCount = hdr10PlusPacketCounter.get()
            if (hdrStd == HdrVideoStandard.HDR10_PLUS_ST2094) {
                if (directLogEncoder.pushHdr10PlusDynamicMetadata(stats.seiPayload)) {
                    sentCount = hdr10PlusPacketCounter.incrementAndGet()
                }
            }
            callbacks.onHdrVideoTelemetry(sentCount, stats.peakLuminanceNits)
        }
    }

    private fun closeSessionAndDevice() {
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { rawImageReader?.close() }
        rawImageReader = null
        runCatching { jpegImageReader?.close() }
        jpegImageReader = null
        runCatching { analysisImageReader?.close() }
        analysisImageReader = null
    }

    private fun computeWbRggbGains(kelvin: Int, tint: Int): RggbChannelVector {
        val temp = (kelvin.coerceIn(2400, 9500) / 100.0)
        val r: Double
        val g: Double
        val b: Double
        if (temp <= 66.0) {
            r = 255.0
            g = (99.4708025861 * ln(temp) - 161.1195681661).coerceIn(1.0, 255.0)
            b = if (temp <= 19.0) 1.0 else (138.5177312231 * ln(temp - 10.0) - 305.0447927307).coerceIn(1.0, 255.0)
        } else {
            r = (329.698727446 * Math.pow(temp - 60.0, -0.1332047592)).coerceIn(1.0, 255.0)
            g = (288.1221695283 * Math.pow(temp - 60.0, -0.0755148492)).coerceIn(1.0, 255.0)
            b = 255.0
        }
        val tintScale = (1.0 + (tint.coerceIn(-60, 60) / 150.0)).coerceIn(0.6, 1.4)
        val gGain = (1.0 / tintScale).toFloat().coerceIn(0.6f, 2.0f)
        val rGain = (255.0 / r).toFloat().coerceIn(0.6f, 3.8f)
        val bGain = (255.0 / b).toFloat().coerceIn(0.6f, 3.8f)
        return RggbChannelVector(rGain, gGain, gGain, bGain)
    }

    fun detachPreviewSurface() {
        val handler = cameraHandler
        if (handler != null) {
            val latch = java.util.concurrent.CountDownLatch(1)
            handler.post {
                closeSessionAndDevice()
                glCameraInputSurface = null
                latch.countDown()
            }
            latch.await(1000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        } else {
            glCameraInputSurface = null
        }
        glRenderer.stop()
    }

    /**
     * Temporarily releases Camera2 session & device while keeping the GL viewfinder surface alive,
     * allowing the temporary LOFIC+DCG audit runner to probe all physical cameras without conflict.
     */
    fun suspendForAudit() {
        val handler = cameraHandler ?: return
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            closeSessionAndDevice()
            latch.countDown()
        }
        latch.await(1500L, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /**
     * Re-opens the active lens profile and restores the live viewfinder after the audit finishes.
     */
    fun resumeAfterAudit() {
        val profile = activeProfile ?: return
        if (glCameraInputSurface?.isValid != true) return
        cameraHandler?.post {
            closeSessionAndDevice()
            openCameraForProfile(profile)
        }
    }

    fun release() {
        stopRawVideoRecording()
        stopDirectLogRecording(null, null)
        detachPreviewSurface()
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
    }
}
