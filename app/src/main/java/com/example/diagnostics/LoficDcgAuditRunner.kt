package com.example.diagnostics

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.example.camera.VendorTagInjector
import com.example.model.LensProfile
import com.example.model.LogTransferCurve
import com.example.model.PixelBinningMode
import com.example.model.RawBitDepth
import com.example.model.SensorResolutionCalculator
import com.example.model.VendorTagOverride
import com.example.model.VideoCodecPreset
import com.example.model.VideoResolutionPreset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.abs

enum class TempAuditPhase {
    IDLE,
    COUNTDOWN,
    RUNNING,
    COMPLETED,
    CANCELLED,
    ERROR
}

data class TempAuditUiState(
    val phase: TempAuditPhase = TempAuditPhase.IDLE,
    val countdownSec: Int = 0,
    val completedSteps: Int = 0,
    val totalSteps: Int = 0,
    val currentLabel: String = "",
    val okCount: Int = 0,
    val failCount: Int = 0,
    val trueHighBitCount: Int = 0,
    val mismatchCount: Int = 0,
    val savedReportPath: String? = null,
    val publicDownloadPath: String? = null,
    val recentLogLines: List<String> = emptyList(),
    val fullReportText: String = "",
    val isViewerExpanded: Boolean = false,
    val isDismissed: Boolean = false
)

data class PixelBitAnalysis(
    val width: Int,
    val height: Int,
    val formatName: String,
    val rowStride: Int,
    val pixelStride: Int,
    val bufferBytes: Int,
    val expected16bBytes: Int,
    val minVal: Int,
    val maxVal: Int,
    val p50Val: Int,
    val p99Val: Int,
    val bitMaskHex: String,
    val effectiveBits: Int,
    val trailingZeroBits: Int,
    val alignmentGuess: String,
    val pctAbove10b: Float,
    val pctAbove12b: Float,
    val pctAbove14b: Float
)

data class TagApplyAudit(
    val keyName: String,
    val requestedType: String,
    val value: String,
    val method: String,
    val success: Boolean,
    val halKeyFound: Boolean,
    val halKeyClass: String,
    val error: String? = null
)

data class AuditMatrixCaseResult(
    val index: Int,
    val category: String,
    val profileName: String,
    val cameraId: String,
    val isDcgLofic: Boolean,
    val modeLabel: String,
    val topology: String,
    val injectionStrategy: String,
    val reqFormatName: String,
    val reqSize: String,
    val reqBitDepth: Int,
    val reqOpMode: Int,
    val reqMaxResPixelMode: Boolean,
    val reqFps: Int,
    val sessionOutcome: String,
    val actualOpMode: Int,
    val tagsAudit: List<TagApplyAudit>,
    val pixelAnalysis: PixelBitAnalysis?,
    val resultIso: Int?,
    val resultExpNs: Long?,
    val resultPostRawBoost: Int?,
    val resultDynWhite: Int?,
    val resultDynBlack: String?,
    val vendorResultReadback: Map<String, String>,
    val bitDepthVerdict: String,
    val logcatSnippet: List<String>
)

/**
 * TEMPORARY investigative audit engine for Xiaomi 17 Ultra LOFIC + DCG 16-bit bypass diagnostics.
 * Automatically executes after SuperUser confirmation to cross-check ALL Photo & Video modes,
 * resolutions, bit depths, and DCG+LOFIC vs STD profiles (Input Request vs Actual HAL Output).
 */
class LoficDcgAuditRunner(private val context: Context) {

    companion object {
        private const val TAG = "PhotonLoficAudit"
        private val INTERESTING_KEY_TOKENS = listOf(
            "sensor_meta_data", "current_mode", "dcg", "dsg", "dag", "lofic", "shdr",
            "hdr", "raw", "bit", "zoom", "xiaomi", "qcamera", "camx", "mivi", "leica",
            "binning", "remosaic", "super", "gain", "exposure", "sat", "high_quality"
        )
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val dateFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    private data class ShellOut(val exitCode: Int, val stdout: String, val stderr: String)

    @SuppressLint("MissingPermission")
    suspend fun runFullAudit(
        profiles: List<LensProfile>,
        codecPresets: List<VideoCodecPreset>,
        onProgress: (TempAuditUiState) -> Unit
    ): TempAuditUiState = withContext(Dispatchers.IO) {
        val report = StringBuilder(128 * 1024)
        val recentLines = ArrayDeque<String>(24)
        val results = mutableListOf<AuditMatrixCaseResult>()

        var okCount = 0
        var failCount = 0
        var highBitCount = 0
        var mismatchCount = 0
        var completed = 0
        var totalEstimated = 1

        fun emitLine(line: String, currentLabel: String? = null) {
            report.append(line).append('\n')
            Log.i(TAG, line)
            synchronized(recentLines) {
                if (recentLines.size >= 18) recentLines.removeFirst()
                recentLines.addLast(line)
            }
            onProgress(
                TempAuditUiState(
                    phase = TempAuditPhase.RUNNING,
                    completedSteps = completed,
                    totalSteps = totalEstimated.coerceAtLeast(completed.coerceAtLeast(1)),
                    currentLabel = currentLabel ?: line.take(88),
                    okCount = okCount,
                    failCount = failCount,
                    trueHighBitCount = highBitCount,
                    mismatchCount = mismatchCount,
                    recentLogLines = synchronized(recentLines) { recentLines.toList() }
                )
            )
        }

        val auditThread = HandlerThread("PhotonLoficAuditCamera2").apply { start() }
        val auditHandler = Handler(auditThread.looper)
        val auditExecutor = Executor { cmd -> auditHandler.post(cmd) }

        try {
            val timestamp = dateFmt.format(Date())
            emitLine("================================================================================", "Fase 0: Ambiente & Root")
            emitLine("PHOTON LEITZ — AUDITORIA INVESTIGATIVA TEMPORARIA LOFIC + DCG 16-BIT")
            emitLine("Timestamp: $timestamp | Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            emitLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | Build: ${Build.DISPLAY}")
            emitLine("Package: ${context.packageName}")
            emitLine("================================================================================")

            // -------------------------------------------------------------------------
            // PHASE 0: ROOT, SELINUX, HIDDEN API REFLECTION, HAL PROPS & CAMERA IDS
            // -------------------------------------------------------------------------
            val uidRes = execRoot("id", 2000L)
            val selinux = execRoot("getenforce", 1500L).stdout.trim()
            emitLine("[ROOT] id=${uidRes.stdout.trim()} (exit=${uidRes.exitCode}) | SELinux=$selinux")

            // Test Hidden API Reflection directly (Suspected Bug #1)
            val reqReflectStatus = testKeyConstructorReflection(CaptureRequest.Key::class.java)
            val resReflectStatus = testKeyConstructorReflection(CaptureResult.Key::class.java)
            emitLine("[REFLECT] CaptureRequest.Key(String,Class) -> $reqReflectStatus")
            emitLine("[REFLECT] CaptureResult.Key(String,Class)  -> $resReflectStatus")

            val propsRes = execRoot(
                "getprop | grep -iE 'camera\\.aux|privapp|expose\\.aux|dcg|lofic|camx|chi|mivi|xiaomi\\.camera|qcamera|raw' | sort | head -n 80",
                3000L
            )
            emitLine("\n--- [FASE 0] PROPRIEDADES HAL / CAMX / XIAOMI (getprop) ---")
            if (propsRes.stdout.isBlank()) {
                emitLine("(Nenhuma propriedade retornada — exit=${propsRes.exitCode}, err=${propsRes.stderr.trim()})")
            } else {
                propsRes.stdout.lines().filter { it.isNotBlank() }.forEach { emitLine("  $it") }
            }

            // Discover all logical + physical + hidden aux camera IDs
            val allDiscoveredIds = linkedSetOf<String>()
            runCatching {
                cameraManager.cameraIdList.forEach { id ->
                    allDiscoveredIds += id
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        runCatching {
                            cameraManager.getCameraCharacteristics(id).physicalCameraIds.forEach { p ->
                                allDiscoveredIds += p
                            }
                        }
                    }
                }
            }
            for (probe in listOf("0", "1", "2", "3", "4", "5", "6", "7")) {
                runCatching {
                    cameraManager.getCameraCharacteristics(probe)
                    allDiscoveredIds += probe
                }
            }
            emitLine("\n[CAMERA_IDS] cameraIdList=${cameraManager.cameraIdList.joinToString(",")} | probedAll=${allDiscoveredIds.joinToString(",")}")

            // -------------------------------------------------------------------------
            // PHASE 1: PER-CAMERA CHARACTERISTICS & VENDOR KEY CATALOG
            // -------------------------------------------------------------------------
            emitLine("\n--- [FASE 1] CHARACTERISTICS & VENDOR KEYS REGISTRADAS PELO HAL ---", "Fase 1: Catalogando Vendor Keys")
            val charsByCameraId = mutableMapOf<String, CameraCharacteristics>()
            val halRequestKeysByCam = mutableMapOf<String, Map<String, CaptureRequest.Key<*>>>()
            val halSessionKeysByCam = mutableMapOf<String, Map<String, CaptureRequest.Key<*>>>()
            val halResultKeysByCam = mutableMapOf<String, Map<String, CaptureResult.Key<*>>>()

            val uniqueProfileCamIds = profiles.map { it.cameraId.substringAfterLast("/") }.distinct()
            val idsToInspect = (allDiscoveredIds + uniqueProfileCamIds).distinct()

            for (camId in idsToInspect) {
                if (!currentCoroutineContext().isActive) break
                val chars = runCatching { cameraManager.getCameraCharacteristics(camId) }.getOrNull()
                if (chars == null) {
                    emitLine("  [CAM $camId] INACESSIVEL via getCameraCharacteristics (bloqueado por aux whitelist?)")
                    continue
                }
                charsByCameraId[camId] = chars
                val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                    CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                    else -> "EXT"
                }
                val focalList = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString(",") ?: "?"
                val whiteLevel = chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)
                val blackPattern = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p ->
                    intArrayOf(
                        p.getOffsetForIndex(0, 0),
                        p.getOffsetForIndex(0, 1),
                        p.getOffsetForIndex(1, 0),
                        p.getOffsetForIndex(1, 1)
                    ).joinToString(",")
                } ?: "?"
                val pixelArr = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                val maxActiveArr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION)
                } else null
                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.map { capName(it) } ?: emptyList()
                val dynProfiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                        ?.supportedProfiles?.map { dynRangeName(it) } ?: emptyList()
                } else emptyList()

                emitLine("  [CAM $camId] facing=$facing focal=${focalList}mm pixelArr=$pixelArr maxActive=$maxActiveArr")
                emitLine("           staticWhiteLevel=$whiteLevel staticBlack=[$blackPattern] caps=${caps.joinToString(",")}")
                emitLine("           dynamicRangeProfiles=${dynProfiles.ifEmpty { listOf("NONE") }.joinToString(",")}")

                val fmtCheck = listOf(
                    ImageFormat.RAW_SENSOR to "RAW_SENSOR",
                    ImageFormat.RAW10 to "RAW10",
                    ImageFormat.RAW12 to "RAW12",
                    ImageFormat.RAW_PRIVATE to "RAW_PRIVATE",
                    ImageFormat.JPEG to "JPEG",
                    ImageFormat.YUV_420_888 to "YUV_420_888",
                    ImageFormat.YCBCR_P010 to "YCBCR_P010"
                )
                for ((fmt, name) in fmtCheck) {
                    val stdSizes = getSizes(chars, fmt, maxResOnly = false)
                    val maxSizes = getSizes(chars, fmt, maxResOnly = true)
                    if (stdSizes.isNotEmpty() || maxSizes.isNotEmpty()) {
                        val stdStr = stdSizes.take(8).joinToString(",") { "${it.width}x${it.height}" }
                        val maxStr = maxSizes.take(6).joinToString(",") { "${it.width}x${it.height}" }
                        emitLine("           fmt=$name std=[$stdStr] maxRes=[$maxStr]")
                    }
                }

                // Catalog available request, session, and result keys exposed by HAL
                val reqMap = linkedMapOf<String, CaptureRequest.Key<*>>()
                runCatching {
                    chars.availableCaptureRequestKeys.forEach { k -> reqMap[k.name] = k }
                }
                val sesMap = linkedMapOf<String, CaptureRequest.Key<*>>()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    runCatching {
                        chars.availableSessionKeys.forEach { k -> sesMap[k.name] = k }
                    }
                }
                val resMap = linkedMapOf<String, CaptureResult.Key<*>>()
                runCatching {
                    chars.availableCaptureResultKeys.forEach { k -> resMap[k.name] = k }
                }
                halRequestKeysByCam[camId] = reqMap
                halSessionKeysByCam[camId] = sesMap
                halResultKeysByCam[camId] = resMap

                val matchedReq = reqMap.values.filter { k ->
                    INTERESTING_KEY_TOKENS.any { tok -> k.name.lowercase().contains(tok) } &&
                        !k.name.startsWith("android.control.ae") &&
                        !k.name.startsWith("android.control.af") &&
                        !k.name.startsWith("android.control.awb")
                }
                val matchedSes = sesMap.values.filter { k ->
                    INTERESTING_KEY_TOKENS.any { tok -> k.name.lowercase().contains(tok) }
                }
                val matchedRes = resMap.values.filter { k ->
                    INTERESTING_KEY_TOKENS.any { tok -> k.name.lowercase().contains(tok) } &&
                        !k.name.startsWith("android.control.ae") &&
                        !k.name.startsWith("android.control.af") &&
                        !k.name.startsWith("android.control.awb")
                }
                emitLine("           HAL_REQ_KEYS total=${reqMap.size}, vendorRelevant=${matchedReq.size}:")
                matchedReq.take(35).forEach { k ->
                    emitLine("             REQ: ${k.name} [${inspectKeyValueType(k)}]")
                }
                emitLine("           HAL_SES_KEYS total=${sesMap.size}, vendorRelevant=${matchedSes.size}:")
                matchedSes.take(25).forEach { k ->
                    emitLine("             SES: ${k.name} [${inspectKeyValueType(k)}]")
                }
                emitLine("           HAL_RES_KEYS total=${resMap.size}, vendorRelevant=${matchedRes.size}:")
                matchedRes.take(35).forEach { k ->
                    emitLine("             RES: ${k.name} [${inspectKeyValueType(k)}]")
                }

                // Specifically verify whether the JSON profile tags exist in HAL keys!
                val sensorModeKeyName = "org.codeaurora.qcamera3.sensor_meta_data.current_mode"
                val hasInReq = reqMap[sensorModeKeyName]
                val hasInSes = sesMap[sensorModeKeyName]
                val hasInRes = resMap[sensorModeKeyName]
                emitLine(
                    "           [KEY_CHECK] $sensorModeKeyName -> inReq=${hasInReq != null}(${hasInReq?.let { inspectKeyValueType(it) } ?: "NO"}) " +
                        "inSes=${hasInSes != null}(${hasInSes?.let { inspectKeyValueType(it) } ?: "NO"}) " +
                        "inRes=${hasInRes != null}(${hasInRes?.let { inspectKeyValueType(it) } ?: "NO"})"
                )
            }

            // -------------------------------------------------------------------------
            // PHASE 2: BUILD CROSS-MATRIX TEST PLAN (ALL MODES, RES, BIT DEPTHS, PROFILES)
            // -------------------------------------------------------------------------
            data class ProbeTask(
                val category: String,
                val profile: LensProfile,
                val resolvedCamId: String,
                val modeLabel: String,
                val topology: String,
                val injectionStrategy: String,
                val reqFormat: Int,
                val reqSize: Size,
                val reqBitDepth: Int,
                val reqOpMode: Int,
                val reqMaxResPixelMode: Boolean,
                val reqFps: Int,
                val useTemplateRecord: Boolean,
                val useDynamicRange10b: Boolean = false
            )

            val tasks = mutableListOf<ProbeTask>()
            val profilesToSweep = profiles.ifEmpty { emptyList() }

            for (profile in profilesToSweep) {
                val cleanCamId = profile.cameraId.substringAfterLast("/")
                val chars = charsByCameraId[cleanCamId] ?: continue
                val rawSensorSizes = (getSizes(chars, ImageFormat.RAW_SENSOR, false) + getSizes(chars, ImageFormat.RAW_SENSOR, true)).distinct()
                val raw10Sizes = (getSizes(chars, ImageFormat.RAW10, false) + getSizes(chars, ImageFormat.RAW10, true)).distinct()
                val raw12Sizes = (getSizes(chars, ImageFormat.RAW12, false) + getSizes(chars, ImageFormat.RAW12, true)).distinct()
                val jpegSizes = (getSizes(chars, ImageFormat.JPEG, false) + getSizes(chars, ImageFormat.JPEG, true)).distinct()
                val p010Sizes = getSizes(chars, ImageFormat.YCBCR_P010, false)

                val profileRawSize = pickClosestSize(rawSensorSizes, profile.rawOutput.width, profile.rawOutput.height)
                    ?: Size(profile.rawOutput.width, profile.rawOutput.height)
                val maxRawSize = rawSensorSizes.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: profileRawSize
                val smallRawSize = rawSensorSizes.minByOrNull { it.width.toLong() * it.height.toLong() } ?: profileRawSize

                // A) RAW PHOTO: Current app 4-surface topology + reflection (reproduces exact app path!)
                tasks += ProbeTask(
                    category = "RAW_PHOTO",
                    profile = profile,
                    resolvedCamId = cleanCamId,
                    modeLabel = "RAW_PHOTO_APP_PATH",
                    topology = "T1_APP_4SURF",
                    injectionStrategy = "CURRENT_REFLECT",
                    reqFormat = ImageFormat.RAW_SENSOR,
                    reqSize = profileRawSize,
                    reqBitDepth = profile.rawOutput.bits,
                    reqOpMode = if (profile.vendorOverridesEnabled) profile.vendorOpMode else 0,
                    reqMaxResPixelMode = false,
                    reqFps = profile.frameRate.coerceIn(24, 60),
                    useTemplateRecord = true
                )

                // B) RAW PHOTO: Minimal 2-surface (Preview + RAW) + HAL-matched key (isolates 4-surf & reflection bugs!)
                tasks += ProbeTask(
                    category = "RAW_PHOTO",
                    profile = profile,
                    resolvedCamId = cleanCamId,
                    modeLabel = "RAW_PHOTO_MIN_HALKEY",
                    topology = "T2_MIN_PREV_RAW",
                    injectionStrategy = "HAL_KEY_AUTO_TYPE",
                    reqFormat = ImageFormat.RAW_SENSOR,
                    reqSize = profileRawSize,
                    reqBitDepth = 16,
                    reqOpMode = if (profile.vendorOverridesEnabled) profile.vendorOpMode else 0,
                    reqMaxResPixelMode = false,
                    reqFps = profile.frameRate.coerceIn(24, 60),
                    useTemplateRecord = false
                )

                // If profile has vendorOpMode > 0 (e.g. 36877), ALSO test SESSION_REGULAR (0) with HAL_KEY
                if (profile.vendorOverridesEnabled && profile.vendorOpMode > 0) {
                    tasks += ProbeTask(
                        category = "RAW_PHOTO",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "RAW_PHOTO_MIN_OP0",
                        topology = "T2_MIN_PREV_RAW",
                        injectionStrategy = "HAL_KEY_AUTO_TYPE",
                        reqFormat = ImageFormat.RAW_SENSOR,
                        reqSize = profileRawSize,
                        reqBitDepth = 16,
                        reqOpMode = 0,
                        reqMaxResPixelMode = false,
                        reqFps = profile.frameRate.coerceIn(24, 60),
                        useTemplateRecord = false
                    )
                }

                // If profile is DCG+LOFIC, ALSO test pure RAW-only single surface + i32 scalar vs i32[] array toggle!
                if (profile.isDcgLofic) {
                    tasks += ProbeTask(
                        category = "RAW_PHOTO",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "RAW_ONLY_SCALAR_I32",
                        topology = "T3_RAW_ONLY",
                        injectionStrategy = "FORCE_SCALAR_I32",
                        reqFormat = ImageFormat.RAW_SENSOR,
                        reqSize = profileRawSize,
                        reqBitDepth = 16,
                        reqOpMode = 0,
                        reqMaxResPixelMode = false,
                        reqFps = 30,
                        useTemplateRecord = false
                    )
                    tasks += ProbeTask(
                        category = "RAW_PHOTO",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "RAW_ONLY_ARRAY_I32",
                        topology = "T3_RAW_ONLY",
                        injectionStrategy = "FORCE_ARRAY_I32",
                        reqFormat = ImageFormat.RAW_SENSOR,
                        reqSize = profileRawSize,
                        reqBitDepth = 16,
                        reqOpMode = 0,
                        reqMaxResPixelMode = false,
                        reqFps = 30,
                        useTemplateRecord = false
                    )
                }

                // C) Resolution & Binning sweep (Full 1x1 MaxRes + Smallest Binning if distinct from profileRawSize)
                if (maxRawSize != profileRawSize) {
                    tasks += ProbeTask(
                        category = "RAW_RES_BIN",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "RAW_1x1_MAXRES",
                        topology = "T2_MIN_PREV_RAW",
                        injectionStrategy = "HAL_KEY_AUTO_TYPE",
                        reqFormat = ImageFormat.RAW_SENSOR,
                        reqSize = maxRawSize,
                        reqBitDepth = 16,
                        reqOpMode = 0,
                        reqMaxResPixelMode = true,
                        reqFps = 30,
                        useTemplateRecord = false
                    )
                }
                if (smallRawSize != profileRawSize && smallRawSize != maxRawSize) {
                    tasks += ProbeTask(
                        category = "RAW_RES_BIN",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "RAW_BIN_LOW",
                        topology = "T2_MIN_PREV_RAW",
                        injectionStrategy = "HAL_KEY_AUTO_TYPE",
                        reqFormat = ImageFormat.RAW_SENSOR,
                        reqSize = smallRawSize,
                        reqBitDepth = 16,
                        reqOpMode = 0,
                        reqMaxResPixelMode = false,
                        reqFps = 30,
                        useTemplateRecord = false
                    )
                }

                // D) Bit-depth format cross-check (RAW10 / RAW12 vs RAW_SENSOR 14b/16b)
                if (raw10Sizes.isNotEmpty()) {
                    val sz10 = pickClosestSize(raw10Sizes, profile.rawOutput.width, profile.rawOutput.height) ?: raw10Sizes.first()
                    tasks += ProbeTask(
                        category = "RAW_VIDEO_BITS",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "RAW_VIDEO_RAW10",
                        topology = "T2_MIN_PREV_RAW",
                        injectionStrategy = "HAL_KEY_AUTO_TYPE",
                        reqFormat = ImageFormat.RAW10,
                        reqSize = sz10,
                        reqBitDepth = 10,
                        reqOpMode = 0,
                        reqMaxResPixelMode = false,
                        reqFps = profile.frameRate.coerceIn(24, 60),
                        useTemplateRecord = true
                    )
                }
                if (raw12Sizes.isNotEmpty()) {
                    val sz12 = pickClosestSize(raw12Sizes, profile.rawOutput.width, profile.rawOutput.height) ?: raw12Sizes.first()
                    tasks += ProbeTask(
                        category = "RAW_VIDEO_BITS",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "RAW_VIDEO_RAW12",
                        topology = "T2_MIN_PREV_RAW",
                        injectionStrategy = "HAL_KEY_AUTO_TYPE",
                        reqFormat = ImageFormat.RAW12,
                        reqSize = sz12,
                        reqBitDepth = 12,
                        reqOpMode = 0,
                        reqMaxResPixelMode = false,
                        reqFps = profile.frameRate.coerceIn(24, 60),
                        useTemplateRecord = true
                    )
                }

                // E) RAW VIDEO repeating 16-bit (TEMPLATE_RECORD + repeating RAW_SENSOR target)
                tasks += ProbeTask(
                    category = "RAW_VIDEO",
                    profile = profile,
                    resolvedCamId = cleanCamId,
                    modeLabel = "RAW_VIDEO_16B_REP",
                    topology = "T2_MIN_PREV_RAW",
                    injectionStrategy = "HAL_KEY_AUTO_TYPE",
                    reqFormat = ImageFormat.RAW_SENSOR,
                    reqSize = profileRawSize,
                    reqBitDepth = 16,
                    reqOpMode = if (profile.vendorOverridesEnabled) profile.vendorOpMode else 0,
                    reqMaxResPixelMode = false,
                    reqFps = profile.frameRate.coerceIn(24, 60),
                    useTemplateRecord = true
                )

                // F) PHOTO JPEG (Standard / HDR) & 10-bit YCBCR_P010 / HLG10 Video Stream Probe
                val bestJpeg = pickClosestSize(jpegSizes, profile.rawOutput.width, profile.rawOutput.height)
                    ?: jpegSizes.firstOrNull()
                if (bestJpeg != null) {
                    tasks += ProbeTask(
                        category = "PHOTO_JPEG",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "PHOTO_JPEG_HDR_CHECK",
                        topology = "T4_PREV_JPEG",
                        injectionStrategy = "HAL_KEY_AUTO_TYPE",
                        reqFormat = ImageFormat.JPEG,
                        reqSize = bestJpeg,
                        reqBitDepth = 8,
                        reqOpMode = 0,
                        reqMaxResPixelMode = false,
                        reqFps = 30,
                        useTemplateRecord = false
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && p010Sizes.isNotEmpty()) {
                    val bestP010 = pickClosestSize(p010Sizes, 3840, 2160) ?: p010Sizes.first()
                    tasks += ProbeTask(
                        category = "VIDEO_10B_P010",
                        profile = profile,
                        resolvedCamId = cleanCamId,
                        modeLabel = "VIDEO_HLG10_P010",
                        topology = "T5_P010_HLG10",
                        injectionStrategy = "HAL_KEY_AUTO_TYPE",
                        reqFormat = ImageFormat.YCBCR_P010,
                        reqSize = bestP010,
                        reqBitDepth = 10,
                        reqOpMode = 0,
                        reqMaxResPixelMode = false,
                        reqFps = profile.frameRate.coerceIn(24, 60),
                        useTemplateRecord = true,
                        useDynamicRange10b = true
                    )
                }
            }

            // Video MediaCodec cross-check count
            val videoCodecChecks = VideoResolutionPreset.entries.size * 3 // 8b, 10b, 12b
            totalEstimated = tasks.size + videoCodecChecks

            emitLine("\n--- [FASE 2] VARREDURA HARDWARE CAMERA2 (${tasks.size} combinacoes de sessao/frame) ---")

            // Group tasks by cameraId so we only open/close each physical CameraDevice once!
            val groupedByCam = tasks.groupBy { it.resolvedCamId }
            var caseIdx = 0

            for ((camId, camTasks) in groupedByCam) {
                if (!currentCoroutineContext().isActive) break
                val chars = charsByCameraId[camId] ?: continue
                val reqKeyMap = halRequestKeysByCam[camId].orEmpty()
                val sesKeyMap = halSessionKeysByCam[camId].orEmpty()
                val resKeyMap = halResultKeysByCam[camId].orEmpty()

                emitLine("\n>>> Abrindo CameraDevice ID=$camId (${camTasks.size} testes) <<<", "Abrindo Camera ID=$camId...")
                val openRes = openCameraSuspending(camId, auditHandler)
                val device = openRes.first
                if (device == null) {
                    emitLine("  [ERRO_ABERTURA] Falha ao abrir Camera ID=$camId: ${openRes.second}")
                    camTasks.forEach { t ->
                        caseIdx++
                        completed++
                        failCount++
                        emitLine("  #${"%03d".format(caseIdx)} FAIL_OPEN | ${t.profile.name} | ${t.modeLabel} | err=${openRes.second}")
                    }
                    continue
                }

                try {
                    for (t in camTasks) {
                        if (!currentCoroutineContext().isActive) break
                        caseIdx++
                        val shortLabel = "[${caseIdx}/${tasks.size}] ${t.profile.name} • ${t.modeLabel} (${t.reqSize.width}x${t.reqSize.height})"
                        onProgress(
                            TempAuditUiState(
                                phase = TempAuditPhase.RUNNING,
                                completedSteps = completed,
                                totalSteps = totalEstimated,
                                currentLabel = shortLabel,
                                okCount = okCount,
                                failCount = failCount,
                                trueHighBitCount = highBitCount,
                                mismatchCount = mismatchCount,
                                recentLogLines = synchronized(recentLines) { recentLines.toList() }
                            )
                        )

                        val caseRes = executeSingleCameraProbe(
                            index = caseIdx,
                            device = device,
                            chars = chars,
                            halReqKeys = reqKeyMap,
                            halSesKeys = sesKeyMap,
                            halResKeys = resKeyMap,
                            category = t.category,
                            profile = t.profile,
                            cameraId = camId,
                            modeLabel = t.modeLabel,
                            topology = t.topology,
                            injectionStrategy = t.injectionStrategy,
                            reqFormat = t.reqFormat,
                            reqSize = t.reqSize,
                            reqBitDepth = t.reqBitDepth,
                            reqOpMode = t.reqOpMode,
                            reqMaxResPixelMode = t.reqMaxResPixelMode,
                            reqFps = t.reqFps,
                            useTemplateRecord = t.useTemplateRecord,
                            useDynamicRange10b = t.useDynamicRange10b,
                            handler = auditHandler,
                            executor = auditExecutor
                        )
                        results += caseRes
                        completed++

                        val isOk = caseRes.sessionOutcome == "OK" && caseRes.pixelAnalysis != null
                        if (isOk) okCount++ else failCount++
                        val effBits = caseRes.pixelAnalysis?.effectiveBits ?: 0
                        if (t.reqFormat == ImageFormat.RAW_SENSOR && effBits > 10) {
                            highBitCount++
                        }
                        if (caseRes.bitDepthVerdict.startsWith("MISMATCH")) {
                            mismatchCount++
                        }

                        // Compact structured single-block log entry
                        val tagSummary = if (caseRes.tagsAudit.isEmpty()) {
                            "none"
                        } else {
                            caseRes.tagsAudit.joinToString("; ") { ta ->
                                "${ta.keyName.substringAfterLast(".")}=${ta.value}(${ta.method}:${if (ta.success) "OK" else "FAIL:${ta.error}"};hal=${ta.halKeyFound}/${ta.halKeyClass})"
                            }
                        }
                        val px = caseRes.pixelAnalysis
                        val pxStr = if (px != null) {
                            "out=${px.formatName} ${px.width}x${px.height} stride=${px.rowStride}/${px.pixelStride} " +
                                "bytes=${px.bufferBytes}(exp16b=${px.expected16bBytes}) " +
                                "min=${px.minVal} p50=${px.p50Val} p99=${px.p99Val} max=${px.maxVal} " +
                                "mask=${px.bitMaskHex} effBits=${px.effectiveBits} tz=${px.trailingZeroBits} align=${px.alignmentGuess} " +
                                ">10b=${"%.1f".format(px.pctAbove10b)}% >12b=${"%.1f".format(px.pctAbove12b)}% >14b=${"%.1f".format(px.pctAbove14b)}%"
                        } else {
                            "out=NO_FRAME"
                        }
                        val metaStr = "iso=${caseRes.resultIso} expNs=${caseRes.resultExpNs} boost=${caseRes.resultPostRawBoost} " +
                            "dynW=${caseRes.resultDynWhite} dynB=${caseRes.resultDynBlack}"
                        val vReadStr = if (caseRes.vendorResultReadback.isNotEmpty()) {
                            " | vendorRes=" + caseRes.vendorResultReadback.entries.joinToString(",") { "${it.key}=${it.value}" }
                        } else ""

                        emitLine(
                            "#${"%03d".format(caseIdx)} [${caseRes.sessionOutcome}] [${caseRes.bitDepthVerdict}] " +
                                "cam=$camId prof='${t.profile.name}' dcg=${t.profile.isDcgLofic} " +
                                "cat=${t.category} mode=${t.modeLabel} topo=${t.topology} inj=${t.injectionStrategy} " +
                                "IN=(${formatName(t.reqFormat)} ${t.reqSize.width}x${t.reqSize.height} ${t.reqBitDepth}b op=${t.reqOpMode} maxRes=${t.reqMaxResPixelMode} fps=${t.reqFps}) " +
                                "TAGS=[$tagSummary] | OUT=($pxStr) | META=($metaStr)$vReadStr",
                            currentLabel = shortLabel
                        )
                        if (caseRes.logcatSnippet.isNotEmpty()) {
                            caseRes.logcatSnippet.forEach { lc ->
                                emitLine("      [HAL_LOGCAT] $lc")
                            }
                        }

                        // Small cooldown so CamX/Chi-CDK releases buffers cleanly between sessions
                        delay(80L)
                    }
                } finally {
                    runCatching { device.close() }
                    delay(180L)
                }
            }

            // -------------------------------------------------------------------------
            // PHASE 3: VIDEO ENCODER (MediaCodec) & BIT-PACKING CROSS-CHECK MATRIX
            // -------------------------------------------------------------------------
            emitLine("\n--- [FASE 3] MATRIZ MEDIACODEC VIDEO (Resolucoes x BitDepths 8/10/12b x Codecs) ---", "Fase 3: Testando MediaCodec Video")
            val codecMatrixResults = probeVideoEncoderMatrix(codecPresets) { line ->
                completed++
                emitLine("  $line", "MediaCodec: ${line.take(64)}")
            }

            // Software RawVideoRecorder packing sanity check on LSB-aligned 10b / 12b / 14b / 16b samples
            emitLine("\n--- [FASE 3B] AUDITORIA DE BIT-PACKING (RawVideoRecorder LSB vs MSB) ---")
            auditBitPackingShiftBug().forEach { emitLine("  $it") }

            // -------------------------------------------------------------------------
            // PHASE 4: EXECUTIVE SUMMARY & WINNING COMBINATIONS
            // -------------------------------------------------------------------------
            emitLine("\n================================================================================", "Fase 4: Resumo Executivo")
            emitLine("RESUMO EXECUTIVO DA AUDITORIA LOFIC + DCG 16-BIT")
            emitLine("================================================================================")
            emitLine("Total de testes Camera2: ${results.size} | OK: $okCount | Falhas: $failCount")
            emitLine("Capturas RAW confirmadas >10-bit real (DCG/LOFIC ativo!): $highBitCount")
            emitLine("Incompatibilidades BitDepth (REQ DCG 14/16b -> GOT <=10b): $mismatchCount")
            emitLine("Testes MediaCodec Video: ${codecMatrixResults.first} OK / ${codecMatrixResults.second} Falhas")

            val winners = results.filter {
                it.sessionOutcome == "OK" && it.reqFormatName == "RAW_SENSOR" && (it.pixelAnalysis?.effectiveBits ?: 0) > 10
            }
            emitLine("\n[COMBINACOES VENCEDORAS (>10-BIT REAL NO BUFFER RAW)]: ${winners.size}")
            if (winners.isEmpty()) {
                emitLine("  NENHUMA combinacao retornou pixels > 1023 (10-bit). Verifique [REFLECT], [KEY_CHECK] e [HAL_LOGCAT] acima!")
            } else {
                winners.forEach { w ->
                    val px = w.pixelAnalysis!!
                    emitLine(
                        "  WIN #${"%03d".format(w.index)}: cam=${w.cameraId} '${w.profileName}' topo=${w.topology} inj=${w.injectionStrategy} " +
                            "op=${w.actualOpMode} size=${px.width}x${px.height} -> effBits=${px.effectiveBits} max=${px.maxVal} p99=${px.p99Val} align=${px.alignmentGuess}"
                    )
                }
            }

            val configFailures = results.filter { it.sessionOutcome != "OK" }
            emitLine("\n[FALHAS DE SESSAO / CAPTURA]: ${configFailures.size}")
            configFailures.take(40).forEach { f ->
                emitLine(
                    "  FAIL #${"%03d".format(f.index)}: cam=${f.cameraId} '${f.profileName}' mode=${f.modeLabel} topo=${f.topology} " +
                        "op=${f.reqOpMode} size=${f.reqSize} fmt=${f.reqFormatName} -> ${f.sessionOutcome}"
                )
            }

            val tagFailures = results.flatMap { r -> r.tagsAudit.filter { !it.success }.map { r to it } }
            emitLine("\n[FALHAS DE INJECAO DE VENDOR TAGS]: ${tagFailures.size}")
            tagFailures.take(30).forEach { (r, ta) ->
                emitLine(
                    "  TAG_FAIL #${"%03d".format(r.index)} '${r.profileName}' (${ta.method}): " +
                        "${ta.keyName}=${ta.value} type=${ta.requestedType} halFound=${ta.halKeyFound}(${ta.halKeyClass}) err=${ta.error}"
                )
            }

            val fullText = report.toString()
            val (appPath, downloadPath) = saveAuditReportFiles(timestamp, fullText)
            emitLine("\n[RELATORIO SALVO]")
            emitLine("  App Dir:  $appPath")
            emitLine("  Download: ${downloadPath ?: "indisponivel"}")

            val finalReport = report.toString()
            val finalState = TempAuditUiState(
                phase = if (currentCoroutineContext().isActive) TempAuditPhase.COMPLETED else TempAuditPhase.CANCELLED,
                completedSteps = totalEstimated,
                totalSteps = totalEstimated,
                currentLabel = "Concluido: $okCount OK • $highBitCount >10b • $failCount falhas",
                okCount = okCount,
                failCount = failCount,
                trueHighBitCount = highBitCount,
                mismatchCount = mismatchCount,
                savedReportPath = appPath,
                publicDownloadPath = downloadPath,
                recentLogLines = synchronized(recentLines) { recentLines.toList() },
                fullReportText = finalReport
            )
            onProgress(finalState)
            finalState
        } catch (ex: Exception) {
            val errMsg = "Erro fatal na auditoria: ${ex.javaClass.simpleName}: ${ex.message}"
            Log.e(TAG, errMsg, ex)
            report.append("\n[FATAL] ").append(errMsg).append('\n')
            val ts = dateFmt.format(Date())
            val (appPath, dlPath) = saveAuditReportFiles(ts, report.toString())
            val errState = TempAuditUiState(
                phase = TempAuditPhase.ERROR,
                completedSteps = completed,
                totalSteps = totalEstimated,
                currentLabel = errMsg,
                okCount = okCount,
                failCount = failCount + 1,
                trueHighBitCount = highBitCount,
                mismatchCount = mismatchCount,
                savedReportPath = appPath,
                publicDownloadPath = dlPath,
                recentLogLines = synchronized(recentLines) { recentLines.toList() },
                fullReportText = report.toString()
            )
            onProgress(errState)
            errState
        } finally {
            runCatching { auditThread.quitSafely() }
        }
    }

    private suspend fun executeSingleCameraProbe(
        index: Int,
        device: CameraDevice,
        chars: CameraCharacteristics,
        halReqKeys: Map<String, CaptureRequest.Key<*>>,
        halSesKeys: Map<String, CaptureRequest.Key<*>>,
        halResKeys: Map<String, CaptureResult.Key<*>>,
        category: String,
        profile: LensProfile,
        cameraId: String,
        modeLabel: String,
        topology: String,
        injectionStrategy: String,
        reqFormat: Int,
        reqSize: Size,
        reqBitDepth: Int,
        reqOpMode: Int,
        reqMaxResPixelMode: Boolean,
        reqFps: Int,
        useTemplateRecord: Boolean,
        useDynamicRange10b: Boolean,
        handler: Handler,
        executor: Executor
    ): AuditMatrixCaseResult {
        val readersToClose = mutableListOf<ImageReader>()
        var session: CameraCaptureSession? = null
        val tagsAudit = mutableListOf<TagApplyAudit>()

        try {
            val primaryReader = ImageReader.newInstance(reqSize.width, reqSize.height, reqFormat, 3)
            readersToClose += primaryReader

            val previewSurface: Surface?
            val extraSurfaces = mutableListOf<Surface>()
            val previewReader: ImageReader?

            when (topology) {
                "T1_APP_4SURF" -> {
                    // Exact match to current PhotonCameraEngine 4-surface topology!
                    previewReader = ImageReader.newInstance(1280, 960, ImageFormat.YUV_420_888, 2)
                    val jpegReader = ImageReader.newInstance(reqSize.width.coerceAtMost(4096), reqSize.height.coerceAtMost(3072), ImageFormat.JPEG, 2)
                    val analysisReader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2)
                    readersToClose += listOf(previewReader, jpegReader, analysisReader)
                    previewReader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
                    jpegReader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
                    analysisReader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
                    previewSurface = previewReader.surface
                    extraSurfaces += listOf(previewReader.surface, primaryReader.surface, jpegReader.surface, analysisReader.surface)
                }
                "T2_MIN_PREV_RAW", "T4_PREV_JPEG" -> {
                    previewReader = ImageReader.newInstance(1280, 960, ImageFormat.YUV_420_888, 2)
                    readersToClose += previewReader
                    previewReader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
                    previewSurface = previewReader.surface
                    extraSurfaces += listOf(previewReader.surface, primaryReader.surface)
                }
                "T3_RAW_ONLY", "T5_P010_HLG10" -> {
                    previewReader = null
                    previewSurface = null
                    extraSurfaces += primaryReader.surface
                }
                else -> {
                    previewReader = null
                    previewSurface = null
                    extraSurfaces += primaryReader.surface
                }
            }

            // Build Session Parameters request
            val sessionTemplate = if (useTemplateRecord) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
            val sessionBuilder = runCatching { device.createCaptureRequest(sessionTemplate) }.getOrNull()
            if (sessionBuilder != null && profile.vendorOverridesEnabled && profile.vendorTags.isNotEmpty()) {
                tagsAudit += applyVendorTagsAudited(
                    builder = sessionBuilder,
                    tags = profile.vendorTags,
                    strategy = injectionStrategy,
                    halReqKeys = halReqKeys,
                    halSesKeys = halSesKeys
                )
            }

            // Configure CameraCaptureSession
            val sessionDeferred = CompletableDeferred<Pair<CameraCaptureSession?, String>>()
            val stateCallback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    sessionDeferred.complete(s to "OK")
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    sessionDeferred.complete(null to "ON_CONFIGURE_FAILED")
                }
            }

            var resolvedOpMode = reqOpMode
            val createErr = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val outConfigs = extraSurfaces.map { surf ->
                        OutputConfiguration(surf).apply {
                            if (useDynamicRange10b && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && surf === primaryReader.surface) {
                                runCatching {
                                    dynamicRangeProfile = DynamicRangeProfiles.HLG10
                                }
                            }
                        }
                    }
                    val cfg = SessionConfiguration(reqOpMode, outConfigs, executor, stateCallback)
                    sessionBuilder?.let { cfg.sessionParameters = it.build() }
                    device.createCaptureSession(cfg)
                } else {
                    @Suppress("DEPRECATION")
                    device.createCaptureSession(extraSurfaces, stateCallback, handler)
                    resolvedOpMode = 0
                }
                null
            }.getOrElse { ex ->
                "EXCEPTION:${ex.javaClass.simpleName}:${ex.message}"
            }

            if (createErr != null) {
                return buildFailedResult(
                    index, category, profile, cameraId, modeLabel, topology, injectionStrategy,
                    reqFormat, reqSize, reqBitDepth, reqOpMode, reqMaxResPixelMode, reqFps,
                    createErr, resolvedOpMode, tagsAudit, captureHalLogcatSnippet()
                )
            }

            val sessionResult = withTimeoutOrNull(3000L) { sessionDeferred.await() }
            if (sessionResult == null || sessionResult.first == null) {
                val reason = sessionResult?.second ?: "SESSION_TIMEOUT"
                return buildFailedResult(
                    index, category, profile, cameraId, modeLabel, topology, injectionStrategy,
                    reqFormat, reqSize, reqBitDepth, reqOpMode, reqMaxResPixelMode, reqFps,
                    reason, resolvedOpMode, tagsAudit, captureHalLogcatSnippet()
                )
            }
            session = sessionResult.first!!

            // Capture real frame + TotalCaptureResult
            val imageDeferred = CompletableDeferred<PixelBitAnalysis?>()
            primaryReader.setOnImageAvailableListener({ reader ->
                val img = reader.acquireLatestImage()
                if (img != null) {
                    try {
                        if (!imageDeferred.isCompleted) {
                            imageDeferred.complete(analyzeImageBuffer(img))
                        }
                    } finally {
                        img.close()
                    }
                }
            }, handler)

            val resultDeferred = CompletableDeferred<TotalCaptureResult?>()
            val capCallback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    if (!resultDeferred.isCompleted) {
                        resultDeferred.complete(result)
                    }
                }
            }

            // Warmup repeating request if we have preview surface (lets AE/sensor mode settle for 2 frames!)
            if (previewSurface != null) {
                runCatching {
                    val warmBuilder = device.createCaptureRequest(sessionTemplate)
                    warmBuilder.addTarget(previewSurface)
                    if (category == "RAW_VIDEO" || category == "RAW_VIDEO_BITS") {
                        warmBuilder.addTarget(primaryReader.surface)
                    }
                    configureAuditCaptureRequest(
                        builder = warmBuilder,
                        chars = chars,
                        profile = profile,
                        reqMaxResPixelMode = reqMaxResPixelMode,
                        reqFps = reqFps,
                        injectionStrategy = injectionStrategy,
                        halReqKeys = halReqKeys,
                        halSesKeys = halSesKeys
                    )
                    session.setRepeatingRequest(warmBuilder.build(), if (category.startsWith("RAW_VIDEO")) capCallback else null, handler)
                }
                delay(220L)
            }

            // Single-shot capture for still / single-surface / P010 modes if not already captured via repeating
            if (!imageDeferred.isCompleted) {
                val capTemplate = when {
                    useTemplateRecord -> CameraDevice.TEMPLATE_RECORD
                    reqFormat == ImageFormat.RAW_SENSOR || reqFormat == ImageFormat.JPEG -> CameraDevice.TEMPLATE_STILL_CAPTURE
                    else -> CameraDevice.TEMPLATE_PREVIEW
                }
                val capBuilder = device.createCaptureRequest(capTemplate)
                capBuilder.addTarget(primaryReader.surface)
                previewSurface?.let { capBuilder.addTarget(it) }
                configureAuditCaptureRequest(
                    builder = capBuilder,
                    chars = chars,
                    profile = profile,
                    reqMaxResPixelMode = reqMaxResPixelMode,
                    reqFps = reqFps,
                    injectionStrategy = injectionStrategy,
                    halReqKeys = halReqKeys,
                    halSesKeys = halSesKeys
                )
                runCatching {
                    session.capture(capBuilder.build(), capCallback, handler)
                }.onFailure { ex ->
                    if (!imageDeferred.isCompleted) imageDeferred.complete(null)
                    if (!resultDeferred.isCompleted) resultDeferred.complete(null)
                    return buildFailedResult(
                        index, category, profile, cameraId, modeLabel, topology, injectionStrategy,
                        reqFormat, reqSize, reqBitDepth, reqOpMode, reqMaxResPixelMode, reqFps,
                        "CAPTURE_EXC:${ex.javaClass.simpleName}:${ex.message}", resolvedOpMode, tagsAudit, captureHalLogcatSnippet()
                    )
                }
            }

            val pxAnalysis = withTimeoutOrNull(2800L) { imageDeferred.await() }
            val capResult = withTimeoutOrNull(1200L) { resultDeferred.await() }

            val iso = capResult?.get(CaptureResult.SENSOR_SENSITIVITY)
            val expNs = capResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val postBoost = capResult?.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)
            val dynWhite = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                capResult?.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)
            } else null
            val dynBlack = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                capResult?.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.joinToString(",") { "%.1f".format(it) }
            } else null

            val vendorReadback = linkedMapOf<String, String>()
            if (capResult != null) {
                for ((kName, kObj) in halResKeys) {
                    val lower = kName.lowercase()
                    if (lower.contains("sensor_meta_data") || lower.contains("current_mode") ||
                        lower.contains("dcg") || lower.contains("lofic") || lower.contains("hdr") ||
                        lower.contains("shdr") || lower.contains("raw")
                    ) {
                        val v = runCatching { capResult.get(kObj) }.getOrNull()
                        if (v != null) {
                            vendorReadback[kName.substringAfterLast(".")] = formatAnyValue(v)
                        }
                    }
                }
            }

            val verdict = computeBitDepthVerdict(profile, reqFormat, reqBitDepth, pxAnalysis)
            val needLogcat = pxAnalysis == null || verdict.startsWith("MISMATCH") || tagsAudit.any { !it.success }
            val logcatLines = if (needLogcat) captureHalLogcatSnippet() else emptyList()

            return AuditMatrixCaseResult(
                index = index,
                category = category,
                profileName = profile.name,
                cameraId = cameraId,
                isDcgLofic = profile.isDcgLofic,
                modeLabel = modeLabel,
                topology = topology,
                injectionStrategy = injectionStrategy,
                reqFormatName = formatName(reqFormat),
                reqSize = "${reqSize.width}x${reqSize.height}",
                reqBitDepth = reqBitDepth,
                reqOpMode = reqOpMode,
                reqMaxResPixelMode = reqMaxResPixelMode,
                reqFps = reqFps,
                sessionOutcome = if (pxAnalysis != null) "OK" else "FRAME_TIMEOUT",
                actualOpMode = resolvedOpMode,
                tagsAudit = tagsAudit,
                pixelAnalysis = pxAnalysis,
                resultIso = iso,
                resultExpNs = expNs,
                resultPostRawBoost = postBoost,
                resultDynWhite = dynWhite,
                resultDynBlack = dynBlack,
                vendorResultReadback = vendorReadback,
                bitDepthVerdict = verdict,
                logcatSnippet = logcatLines
            )
        } catch (ex: Exception) {
            return buildFailedResult(
                index, category, profile, cameraId, modeLabel, topology, injectionStrategy,
                reqFormat, reqSize, reqBitDepth, reqOpMode, reqMaxResPixelMode, reqFps,
                "EXC:${ex.javaClass.simpleName}:${ex.message}", reqOpMode, tagsAudit, captureHalLogcatSnippet()
            )
        } finally {
            runCatching { session?.stopRepeating() }
            runCatching { session?.close() }
            readersToClose.forEach { r -> runCatching { r.close() } }
        }
    }

    private fun configureAuditCaptureRequest(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics,
        profile: LensProfile,
        reqMaxResPixelMode: Boolean,
        reqFps: Int,
        injectionStrategy: String,
        halReqKeys: Map<String, CaptureRequest.Key<*>>,
        halSesKeys: Map<String, CaptureRequest.Key<*>>
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val supportsMaxRes = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR) == true
            if (supportsMaxRes) {
                builder.set(
                    CaptureRequest.SENSOR_PIXEL_MODE,
                    if (reqMaxResPixelMode) CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION
                    else CaptureRequest.SENSOR_PIXEL_MODE_DEFAULT
                )
            }
        }
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(reqFps.coerceIn(15, 60), reqFps.coerceIn(15, 60)))
        if (profile.vendorOverridesEnabled && profile.vendorTags.isNotEmpty()) {
            applyVendorTagsAudited(builder, profile.vendorTags, injectionStrategy, halReqKeys, halSesKeys)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun applyVendorTagsAudited(
        builder: CaptureRequest.Builder,
        tags: List<VendorTagOverride>,
        strategy: String,
        halReqKeys: Map<String, CaptureRequest.Key<*>>,
        halSesKeys: Map<String, CaptureRequest.Key<*>>
    ): List<TagApplyAudit> {
        val out = mutableListOf<TagApplyAudit>()
        for (tag in tags) {
            if (tag.keyName.isBlank()) continue
            val halKey = halReqKeys[tag.keyName] ?: halSesKeys[tag.keyName]
            val halClass = halKey?.let { inspectKeyValueType(it) } ?: "NOT_IN_HAL"

            if (strategy == "CURRENT_REFLECT") {
                // Exact current VendorTagInjector path
                val ok = VendorTagInjector.applyVendorTags(builder, listOf(tag)) > 0
                out += TagApplyAudit(
                    keyName = tag.keyName,
                    requestedType = tag.valueType,
                    value = tag.value,
                    method = "REFLECT",
                    success = ok,
                    halKeyFound = halKey != null,
                    halKeyClass = halClass,
                    error = if (ok) null else "VendorTagInjector returned 0 (hidden API or type mismatch)"
                )
                continue
            }

            // Try exact HAL-registered Key instance first (no hidden API reflection needed!)
            val forceType = when (strategy) {
                "FORCE_SCALAR_I32" -> if (tag.keyName.contains("current_mode")) "i32" else tag.valueType
                "FORCE_ARRAY_I32" -> if (tag.keyName.contains("current_mode")) "i32[]" else tag.valueType
                else -> tag.valueType
            }

            val attempt = runCatching {
                if (tag.keyName == "android.control.zoomRatio" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val f = tag.value.split(",").firstNotNullOfOrNull { it.trim().toFloatOrNull() }
                        ?: error("invalid float")
                    builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, f)
                    return@runCatching "STD_ZOOM"
                }

                if (halKey != null && strategy == "HAL_KEY_AUTO_TYPE") {
                    // Try setting using the EXACT HAL-provided CaptureRequest.Key<*> matching its native type!
                    val triedTypes = buildCandidateValuesForTag(tag.value, halClass, forceType)
                    var lastErr: Throwable? = null
                    for ((label, v) in triedTypes) {
                        val setRes = runCatching {
                            builder.set(halKey as CaptureRequest.Key<Any>, v)
                            "HAL_KEY:$label"
                        }
                        if (setRes.isSuccess) return@runCatching setRes.getOrThrow()
                        lastErr = setRes.exceptionOrNull()
                    }
                    throw lastErr ?: IllegalArgumentException("No compatible type for HAL key ($halClass)")
                }

                // Fallback or forced scalar/array via reflection
                when (forceType.lowercase()) {
                    "i32", "int", "int32" -> {
                        val v = tag.value.split(",").first().trim().toInt()
                        val k = (halKey as? CaptureRequest.Key<Int>)
                            ?: VendorTagInjector.createVendorKey(tag.keyName, Int::class.javaObjectType)
                            ?: error("ctor null")
                        builder.set(k, v)
                        "I32_SCALAR"
                    }
                    "i32[]", "int[]", "int32[]" -> {
                        val arr = tag.value.split(",").mapNotNull { it.trim().toIntOrNull() }.toIntArray()
                        val k = (halKey as? CaptureRequest.Key<IntArray>)
                            ?: VendorTagInjector.createVendorKey(tag.keyName, IntArray::class.java)
                            ?: error("ctor null")
                        builder.set(k, arr)
                        "I32_ARRAY"
                    }
                    "float", "f32" -> {
                        val v = tag.value.split(",").first().trim().toFloat()
                        val k = (halKey as? CaptureRequest.Key<Float>)
                            ?: VendorTagInjector.createVendorKey(tag.keyName, Float::class.javaObjectType)
                            ?: error("ctor null")
                        builder.set(k, v)
                        "F32_SCALAR"
                    }
                    "float[]", "f32[]" -> {
                        val arr = tag.value.split(",").mapNotNull { it.trim().toFloatOrNull() }.toFloatArray()
                        val k = (halKey as? CaptureRequest.Key<FloatArray>)
                            ?: VendorTagInjector.createVendorKey(tag.keyName, FloatArray::class.java)
                            ?: error("ctor null")
                        builder.set(k, arr)
                        "F32_ARRAY"
                    }
                    "byte", "u8" -> {
                        val v = tag.value.split(",").first().trim().toByte()
                        val k = (halKey as? CaptureRequest.Key<Byte>)
                            ?: VendorTagInjector.createVendorKey(tag.keyName, Byte::class.javaObjectType)
                            ?: error("ctor null")
                        builder.set(k, v)
                        "U8_SCALAR"
                    }
                    else -> {
                        val k = (halKey as? CaptureRequest.Key<String>)
                            ?: VendorTagInjector.createVendorKey(tag.keyName, String::class.java)
                            ?: error("ctor null")
                        builder.set(k, tag.value)
                        "STRING"
                    }
                }
            }

            out += TagApplyAudit(
                keyName = tag.keyName,
                requestedType = forceType,
                value = tag.value,
                method = attempt.getOrElse { strategy },
                success = attempt.isSuccess,
                halKeyFound = halKey != null,
                halKeyClass = halClass,
                error = attempt.exceptionOrNull()?.let { "${it.javaClass.simpleName}:${it.message}" }
            )
        }
        return out
    }

    private fun buildCandidateValuesForTag(rawValue: String, halClassHint: String, jsonType: String): List<Pair<String, Any>> {
        val list = mutableListOf<Pair<String, Any>>()
        val intArr = rawValue.split(",").mapNotNull { it.trim().toIntOrNull() }.toIntArray()
        val floatArr = rawValue.split(",").mapNotNull { it.trim().toFloatOrNull() }.toFloatArray()
        val byteArr = rawValue.split(",").mapNotNull { it.trim().toByteOrNull() }.toByteArray()

        // Prioritize based on HAL's actual type hint first!
        when {
            halClassHint.contains("[I") || halClassHint.contains("IntArray") -> {
                if (intArr.isNotEmpty()) list += "int[]" to intArr
                if (intArr.isNotEmpty()) list += "Int" to intArr[0]
            }
            halClassHint.contains("Integer") || halClassHint.contains("Int") -> {
                if (intArr.isNotEmpty()) list += "Int" to intArr[0]
                if (intArr.isNotEmpty()) list += "int[]" to intArr
            }
            halClassHint.contains("[F") || halClassHint.contains("FloatArray") -> {
                if (floatArr.isNotEmpty()) list += "float[]" to floatArr
                if (floatArr.isNotEmpty()) list += "Float" to floatArr[0]
            }
            halClassHint.contains("Float") -> {
                if (floatArr.isNotEmpty()) list += "Float" to floatArr[0]
                if (floatArr.isNotEmpty()) list += "float[]" to floatArr
            }
            halClassHint.contains("[B") || halClassHint.contains("ByteArray") -> {
                if (byteArr.isNotEmpty()) list += "byte[]" to byteArr
                if (byteArr.isNotEmpty()) list += "Byte" to byteArr[0]
            }
            halClassHint.contains("Byte") -> {
                if (byteArr.isNotEmpty()) list += "Byte" to byteArr[0]
                if (byteArr.isNotEmpty()) list += "byte[]" to byteArr
            }
            else -> {
                if (jsonType.endsWith("[]")) {
                    if (intArr.isNotEmpty()) list += "int[]" to intArr
                    if (floatArr.isNotEmpty()) list += "float[]" to floatArr
                    if (intArr.isNotEmpty()) list += "Int" to intArr[0]
                    if (floatArr.isNotEmpty()) list += "Float" to floatArr[0]
                } else {
                    if (intArr.isNotEmpty()) list += "Int" to intArr[0]
                    if (intArr.isNotEmpty()) list += "int[]" to intArr
                    if (floatArr.isNotEmpty()) list += "Float" to floatArr[0]
                    if (floatArr.isNotEmpty()) list += "float[]" to floatArr
                }
                if (byteArr.isNotEmpty()) list += "Byte" to byteArr[0]
                if (byteArr.isNotEmpty()) list += "byte[]" to byteArr
            }
        }
        return list
    }

    /**
     * Directly inspects the raw Image plane buffer to measure TRUE hardware bit depth,
     * LSB vs MSB bit alignment, high-bit occupancy (>10b, >12b, >14b), and white/black headroom.
     */
    private fun analyzeImageBuffer(image: Image): PixelBitAnalysis {
        val plane = image.planes[0]
        val buf = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val remaining = buf.remaining()
        val w = image.width
        val h = image.height
        val fmt = image.format
        val exp16b = w * h * 2

        if (fmt == ImageFormat.RAW_SENSOR || fmt == ImageFormat.YCBCR_P010) {
            val totalShorts = remaining / 2
            val step = (totalShorts / 4096).coerceAtLeast(1)
            val samples = ArrayList<Int>(4096)
            var bitOr = 0
            var minV = Int.MAX_VALUE
            var maxV = 0
            var above10 = 0
            var above12 = 0
            var above14 = 0
            var idx = 0
            while (idx < totalShorts && samples.size < 4096) {
                val u16 = buf.getShort(idx * 2).toInt() and 0xFFFF
                samples += u16
                bitOr = bitOr or u16
                if (u16 < minV) minV = u16
                if (u16 > maxV) maxV = u16
                if (u16 > 1023) above10++
                if (u16 > 4095) above12++
                if (u16 > 16383) above14++
                idx += step
            }
            samples.sort()
            val n = samples.size.coerceAtLeast(1)
            val p50 = samples[n / 2]
            val p99 = samples[((n - 1) * 99) / 100]
            val effBits = if (maxV == 0) 0 else (32 - Integer.numberOfLeadingZeros(maxV))
            val tz = if (bitOr == 0) 16 else Integer.numberOfTrailingZeros(bitOr)
            val align = when {
                fmt == ImageFormat.YCBCR_P010 && tz >= 6 -> "P010_MSB_10b(<<6)"
                tz >= 6 && effBits > 14 -> "MSB_10b(<<6)"
                tz >= 4 && effBits > 14 -> "MSB_12b(<<4)"
                tz >= 2 && effBits > 14 -> "MSB_14b(<<2)"
                tz == 0 && effBits <= 10 -> "LSB_10b"
                tz == 0 && effBits in 11..12 -> "LSB_12b"
                tz == 0 && effBits in 13..14 -> "LSB_14b"
                tz == 0 && effBits in 15..16 -> "LSB_16b_TRUE"
                else -> "MIXED(eff=$effBits,tz=$tz)"
            }
            return PixelBitAnalysis(
                width = w,
                height = h,
                formatName = formatName(fmt),
                rowStride = plane.rowStride,
                pixelStride = plane.pixelStride,
                bufferBytes = remaining,
                expected16bBytes = exp16b,
                minVal = if (minV == Int.MAX_VALUE) 0 else minV,
                maxVal = maxV,
                p50Val = p50,
                p99Val = p99,
                bitMaskHex = "0x%04X".format(bitOr),
                effectiveBits = effBits,
                trailingZeroBits = tz,
                alignmentGuess = align,
                pctAbove10b = (above10 * 100f) / n,
                pctAbove12b = (above12 * 100f) / n,
                pctAbove14b = (above14 * 100f) / n
            )
        }

        // Packed RAW10 / RAW12 / JPEG / YUV_420_888
        val step = (remaining / 2048).coerceAtLeast(1)
        var minV = 255
        var maxV = 0
        var bitOr = 0
        var pos = 0
        while (pos < remaining) {
            val b = buf.get(pos).toInt() and 0xFF
            if (b < minV) minV = b
            if (b > maxV) maxV = b
            bitOr = bitOr or b
            pos += step
        }
        val nominalBits = when (fmt) {
            ImageFormat.RAW10 -> 10
            ImageFormat.RAW12 -> 12
            else -> 8
        }
        return PixelBitAnalysis(
            width = w,
            height = h,
            formatName = formatName(fmt),
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride,
            bufferBytes = remaining,
            expected16bBytes = exp16b,
            minVal = minV,
            maxVal = maxV,
            p50Val = (minV + maxV) / 2,
            p99Val = maxV,
            bitMaskHex = "0x%02X".format(bitOr),
            effectiveBits = nominalBits,
            trailingZeroBits = if (bitOr == 0) 8 else Integer.numberOfTrailingZeros(bitOr),
            alignmentGuess = formatName(fmt),
            pctAbove10b = 0f,
            pctAbove12b = 0f,
            pctAbove14b = 0f
        )
    }

    private fun computeBitDepthVerdict(
        profile: LensProfile,
        reqFormat: Int,
        reqBitDepth: Int,
        px: PixelBitAnalysis?
    ): String {
        if (px == null) return "NO_FRAME"
        if (reqFormat != ImageFormat.RAW_SENSOR) return "OK_${px.formatName}"
        return when {
            profile.isDcgLofic && px.effectiveBits <= 10 ->
                "MISMATCH_DCG_GOT_10B(max=${px.maxVal})"
            profile.isDcgLofic && px.effectiveBits in 11..12 ->
                "OK_DCG_12B(max=${px.maxVal},align=${px.alignmentGuess})"
            profile.isDcgLofic && px.effectiveBits in 13..14 ->
                "OK_DCG_14B_LOFIC(max=${px.maxVal},align=${px.alignmentGuess})"
            profile.isDcgLofic && px.effectiveBits >= 15 ->
                "OK_DCG_16B_LOFIC(max=${px.maxVal},tz=${px.trailingZeroBits},align=${px.alignmentGuess})"
            !profile.isDcgLofic && reqBitDepth >= 14 && px.effectiveBits <= 10 ->
                "STD_10B_IN_16B_CONTAINER(max=${px.maxVal})"
            else -> "OK_${px.effectiveBits}B(max=${px.maxVal})"
        }
    }

    private fun probeVideoEncoderMatrix(
        codecPresets: List<VideoCodecPreset>,
        onLine: (String) -> Unit
    ): Pair<Int, Int> {
        var ok = 0
        var fail = 0
        val codecs = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { it.isEncoder }
        val hwHevc = codecs.firstOrNull {
            it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) } &&
                !it.name.startsWith("c2.android.") && !it.name.startsWith("OMX.google.")
        }
        val hwApv = codecs.firstOrNull {
            it.supportedTypes.any { t -> t.equals("video/apv", true) }
        }
        val hwAvc = codecs.firstOrNull {
            it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } &&
                !it.name.startsWith("c2.android.") && !it.name.startsWith("OMX.google.")
        }
        onLine("[ENCODERS] HW_HEVC=${hwHevc?.name ?: "NONE"} | HW_APV=${hwApv?.name ?: "NONE"} | HW_AVC=${hwAvc?.name ?: "NONE"}")

        for (preset in VideoResolutionPreset.entries) {
            val w = preset.targetWidth
            val h = preset.targetHeight
            val fps = preset.maxFps.coerceIn(24, 60)
            for (bitDepth in listOf(8, 10, 12)) {
                val targetInfo = if (bitDepth == 12 && hwApv != null) hwApv else hwHevc ?: hwAvc
                val mime = when {
                    bitDepth == 12 && hwApv != null -> "video/apv"
                    hwHevc != null -> MediaFormat.MIMETYPE_VIDEO_HEVC
                    else -> MediaFormat.MIMETYPE_VIDEO_AVC
                }
                val res = runCatching {
                    val caps = targetInfo?.getCapabilitiesForType(mime)
                    val sizeOk = caps?.videoCapabilities?.isSizeSupported(w, h) == true
                    val fmt = MediaFormat.createVideoFormat(mime, w, h).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, if (w >= 7000) 240_000_000 else 120_000_000)
                        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC && bitDepth >= 10) {
                            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                        }
                    }
                    val mc = if (targetInfo != null) MediaCodec.createByCodecName(targetInfo.name) else MediaCodec.createEncoderByType(mime)
                    try {
                        mc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        val surf = mc.createInputSurface()
                        surf.release()
                        ok++
                        "OK   | ${preset.shortBadge} (${w}x${h}@${fps}) ${bitDepth}b | codec=${mc.name} ($mime) sizeCaps=$sizeOk"
                    } finally {
                        runCatching { mc.release() }
                    }
                }.getOrElse { ex ->
                    fail++
                    "FAIL | ${preset.shortBadge} (${w}x${h}@${fps}) ${bitDepth}b | codec=${targetInfo?.name ?: mime} err=${ex.javaClass.simpleName}:${ex.message}"
                }
                onLine(res)
            }
        }
        return ok to fail
    }

    private fun auditBitPackingShiftBug(): List<String> {
        // Demonstrates mathematically what RawVideoRecorder.packBayerBits() does to LSB-aligned 10b/12b/14b RAW_SENSOR!
        val out = mutableListOf<String>()
        val sampleLsb10 = 900    // Bright 10-bit LSB value (0..1023)
        val sampleLsb12 = 3800   // Bright 12-bit LSB value (0..4095)
        val sampleLsb14 = 15000  // Bright 14-bit DCG value (0..16383)
        val sampleLofic16 = 52000 // Bright 16-bit LOFIC highlight (>16383)
        out += "Teste LSB-10b (900) com 'shr 6' atual em RawVideoRecorder -> ${sampleLsb10 shr 6} (PERDE 6 STOPS / QUASE PRETO!)"
        out += "Teste LSB-12b (3800) com 'shr 4' atual em RawVideoRecorder -> ${sampleLsb12 shr 4} (PERDE 4 STOPS!)"
        out += "Teste LSB-14b (15000) com '& 0x3FFF' atual em RawVideoRecorder -> ${sampleLsb14 and 0x3FFF} (OK se <=16383)"
        out += "Teste LOFIC-16b (52000) com '& 0x3FFF' atual em BIT_14 -> ${sampleLofic16 and 0x3FFF} (WRAP/CORROMPE ALTAS LUZES >16383!)"
        return out
    }

    @SuppressLint("MissingPermission")
    private suspend fun openCameraSuspending(camId: String, handler: Handler): Pair<CameraDevice?, String> {
        val deferred = CompletableDeferred<Pair<CameraDevice?, String>>()
        runCatching {
            cameraManager.openCamera(
                camId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (!deferred.isCompleted) deferred.complete(camera to "OK")
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        runCatching { camera.close() }
                        if (!deferred.isCompleted) deferred.complete(null to "DISCONNECTED")
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        runCatching { camera.close() }
                        if (!deferred.isCompleted) deferred.complete(null to "CAMERA_ERROR_$error")
                    }
                },
                handler
            )
        }.onFailure { ex ->
            if (!deferred.isCompleted) deferred.complete(null to "OPEN_EXC:${ex.javaClass.simpleName}:${ex.message}")
        }
        return withTimeoutOrNull(3500L) { deferred.await() } ?: (null to "OPEN_TIMEOUT")
    }

    private fun buildFailedResult(
        index: Int,
        category: String,
        profile: LensProfile,
        cameraId: String,
        modeLabel: String,
        topology: String,
        injectionStrategy: String,
        reqFormat: Int,
        reqSize: Size,
        reqBitDepth: Int,
        reqOpMode: Int,
        reqMaxResPixelMode: Boolean,
        reqFps: Int,
        outcome: String,
        actualOpMode: Int,
        tagsAudit: List<TagApplyAudit>,
        logcatSnippet: List<String>
    ) = AuditMatrixCaseResult(
        index = index,
        category = category,
        profileName = profile.name,
        cameraId = cameraId,
        isDcgLofic = profile.isDcgLofic,
        modeLabel = modeLabel,
        topology = topology,
        injectionStrategy = injectionStrategy,
        reqFormatName = formatName(reqFormat),
        reqSize = "${reqSize.width}x${reqSize.height}",
        reqBitDepth = reqBitDepth,
        reqOpMode = reqOpMode,
        reqMaxResPixelMode = reqMaxResPixelMode,
        reqFps = reqFps,
        sessionOutcome = outcome,
        actualOpMode = actualOpMode,
        tagsAudit = tagsAudit,
        pixelAnalysis = null,
        resultIso = null,
        resultExpNs = null,
        resultPostRawBoost = null,
        resultDynWhite = null,
        resultDynBlack = null,
        vendorResultReadback = emptyMap(),
        bitDepthVerdict = "FAIL_$outcome",
        logcatSnippet = logcatSnippet
    )

    private fun saveAuditReportFiles(timestamp: String, content: String): Pair<String, String?> {
        val fileName = "Photon17_LOFIC_DCG_Audit_$timestamp.txt"
        val appDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "audits").apply { mkdirs() }
        val appFile = File(appDir, fileName)
        runCatching { appFile.writeText(content) }

        var publicPath: String? = null
        // 1) Save via MediaStore Downloads (Android 10+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PhotonLeitzAudit")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                    publicPath = "Download/PhotonLeitzAudit/$fileName"
                }
            }
        }
        // 2) Also mirror to /sdcard/Download/ via root cp for direct adb pull / file manager access
        val rootCopy = execRoot("cp \"${appFile.absolutePath}\" \"/sdcard/Download/$fileName\" && chmod 644 \"/sdcard/Download/$fileName\"", 2500L)
        if (rootCopy.exitCode == 0) {
            publicPath = "/sdcard/Download/$fileName"
        }
        return appFile.absolutePath to publicPath
    }

    private fun captureHalLogcatSnippet(): List<String> {
        val res = execRoot(
            "logcat -d -t 65 | grep -iE 'CamX|CHI|CameraService|Camera3-Device|mivi|lofic|dcg|sensor_meta|opMode|ConfigureStreams|FAIL|ERROR|reject|Invalid' | tail -n 8",
            1500L
        )
        return if (res.exitCode == 0 && res.stdout.isNotBlank()) {
            res.stdout.lines().map { it.trim() }.filter { it.isNotBlank() }
        } else {
            emptyList()
        }
    }

    private fun testKeyConstructorReflection(clazz: Class<*>): String {
        return runCatching {
            val ctor = clazz.getDeclaredConstructor(String::class.java, Class::class.java)
            ctor.isAccessible = true
            val instance = ctor.newInstance("org.codeaurora.qcamera3.sensor_meta_data.current_mode", IntArray::class.java)
            "OK (instance=${instance?.javaClass?.simpleName})"
        }.getOrElse { ex ->
            "BLOCKED (${ex.javaClass.simpleName}: ${ex.message})"
        }
    }

    private fun inspectKeyValueType(keyObj: Any): String {
        return runCatching {
            val mKeyField = keyObj.javaClass.getDeclaredField("mKey")
            mKeyField.isAccessible = true
            val nativeKey = mKeyField.get(keyObj) ?: return "unknown"
            val getType = nativeKey.javaClass.getMethod("getType")
            val t = getType.invoke(nativeKey) as? Class<*>
            t?.simpleName ?: t?.name ?: nativeKey.toString()
        }.getOrElse {
            runCatching {
                val getTypeMethod = keyObj.javaClass.getDeclaredMethod("getNativeKey")
                getTypeMethod.isAccessible = true
                val nk = getTypeMethod.invoke(keyObj)
                nk?.javaClass?.getMethod("getType")?.invoke(nk)?.toString() ?: "hidden"
            }.getOrElse { "hidden" }
        }
    }

    private fun getSizes(chars: CameraCharacteristics, format: Int, maxResOnly: Boolean): List<Size> {
        val map = if (maxResOnly) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            } else null
        } else {
            chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        } ?: return emptyList()
        val set = linkedSetOf<Size>()
        runCatching { map.getOutputSizes(format)?.let { set.addAll(it) } }
        runCatching { map.getHighResolutionOutputSizes(format)?.let { set.addAll(it) } }
        return set.toList()
    }

    private fun pickClosestSize(sizes: List<Size>, w: Int, h: Int): Size? {
        if (sizes.isEmpty()) return null
        return sizes.minByOrNull { abs(it.width - w) + abs(it.height - h) }
    }

    private fun formatName(fmt: Int): String = when (fmt) {
        ImageFormat.RAW_SENSOR -> "RAW_SENSOR"
        ImageFormat.RAW10 -> "RAW10"
        ImageFormat.RAW12 -> "RAW12"
        ImageFormat.RAW_PRIVATE -> "RAW_PRIVATE"
        ImageFormat.JPEG -> "JPEG"
        ImageFormat.YUV_420_888 -> "YUV_420_888"
        ImageFormat.YCBCR_P010 -> "YCBCR_P010"
        else -> "FMT_$fmt"
    }

    private fun capName(cap: Int): String = when (cap) {
        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW -> "RAW"
        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> "MANUAL_SENSOR"
        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA -> "LOGICAL_MULTI"
        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR -> "ULTRA_HIGH_RES"
        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT -> "TEN_BIT_HDR"
        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_STREAM_USE_CASE -> "STREAM_USE_CASE"
        else -> "CAP_$cap"
    }

    private fun dynRangeName(p: Long): String = when (p) {
        DynamicRangeProfiles.STANDARD -> "STANDARD"
        DynamicRangeProfiles.HLG10 -> "HLG10"
        DynamicRangeProfiles.HDR10 -> "HDR10"
        DynamicRangeProfiles.HDR10_PLUS -> "HDR10+"
        DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF -> "DV10_REF"
        DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM -> "DV10_OEM"
        else -> "DR_$p"
    }

    private fun formatAnyValue(v: Any): String = when (v) {
        is IntArray -> v.take(6).joinToString(",", "[", "]")
        is FloatArray -> v.take(6).joinToString(",", "[", "]") { "%.3f".format(it) }
        is ByteArray -> v.take(8).joinToString(",", "[", "]")
        is LongArray -> v.take(6).joinToString(",", "[", "]")
        else -> v.toString().take(48)
    }

    private val rootShellManager = com.example.hardware.RootShellManager.shared

    private fun execRoot(cmd: String, timeoutMs: Long): ShellOut {
        val res = rootShellManager.executeRootBlocking(cmd, timeoutMs)
        return ShellOut(res.exitCode, res.stdout, res.stderr)
    }
}
