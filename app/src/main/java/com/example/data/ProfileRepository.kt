package com.example.data

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AdvancedImagingSettings
import com.example.model.BlackWhiteLevels
import com.example.model.CaptureMode
import com.example.model.CustomLut3D
import com.example.model.HdrCaptureMode
import com.example.model.HdrPhotoStandardizer
import com.example.model.HdrPhotoSubMode
import com.example.model.HdrVideoStandard
import com.example.model.LensProfile
import com.example.model.LogTransferCurve
import com.example.model.NoiseReductionPreset
import com.example.model.OverlayPreferences
import com.example.model.PhotoAspectRatio
import com.example.model.PhotoDenoiseMode
import com.example.model.PhotoOutputFormat
import com.example.model.PhotoResolutionFraction
import com.example.model.RawBitDepth
import com.example.model.RawCompressionMode
import com.example.model.RawOutputSpec
import com.example.model.RawVideoContainer
import com.example.model.RenderStylePreset
import com.example.model.RingControlMode
import com.example.model.TonemappingMode
import com.example.model.VendorTagOverride
import com.example.model.VideoAspectRatio
import com.example.model.VideoCodecPreset
import com.example.model.VideoResolutionPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader

private val Context.photonDataStore by preferencesDataStore(name = "photon_leitz_prefs")

data class LoadedProfileBundle(
    val deviceModel: String,
    val manufacturer: String,
    val profiles: List<LensProfile>,
    val renderPresets: List<RenderStylePreset>,
    val noisePresets: List<NoiseReductionPreset>,
    val codecPresets: List<VideoCodecPreset>,
    val defaultOverlays: OverlayPreferences
)

data class SavedUserPrefs(
    val lastProfileId: String? = null,
    val lastCaptureMode: CaptureMode = CaptureMode.RAW_PHOTO,
    val lastRingMode: RingControlMode = RingControlMode.FOCUS,
    val selectedRawBitDepth: RawBitDepth = RawBitDepth.BIT_16,
    val selectedRawContainer: RawVideoContainer = RawVideoContainer.MCRAW,
    val selectedLogBitDepth: Int = 10,
    val selectedLogCurve: LogTransferCurve = LogTransferCurve.APPLE_LOG,
    val selectedVideoPreset: VideoResolutionPreset = VideoResolutionPreset.OPEN_GATE_4K,
    val selectedPhotoFraction: PhotoResolutionFraction = PhotoResolutionFraction.QUARTER,
    val macroEnabled: Boolean = false,
    val selectedRingDevicePath: String? = null,
    val ringSensitivityDivisor: Int = 8,
    val physicalRingConfirmed: Boolean = false,
    val timelapseIntervalSec: Float = 5.0f,
    val timelapseDurationMins: Int = 10,
    val selectedPhotoAspectRatio: PhotoAspectRatio = PhotoAspectRatio.SENSOR_OPEN_GATE,
    val selectedVideoAspectRatio: VideoAspectRatio = VideoAspectRatio.OPEN_GATE,
    val selectedHdrMode: HdrCaptureMode = HdrCaptureMode.ULTRA_HDR,
    val selectedPhotoDenoiseMode: PhotoDenoiseMode = PhotoDenoiseMode.MULTI_FRAME_DENOISE,
    val selectedHdrSubMode: HdrPhotoSubMode = HdrPhotoSubMode.HDR_ZSL,
    val selectedHdrStandardizer: HdrPhotoStandardizer = HdrPhotoStandardizer.ULTRA_HDR_ISO21496,
    val selectedHdrVideoStandard: HdrVideoStandard = HdrVideoStandard.HDR10_PLUS_ST2094,
    val overlays: OverlayPreferences? = null,
    val imagingSettings: AdvancedImagingSettings = AdvancedImagingSettings()
)

class ProfileRepository(private val context: Context) {

    private object Keys {
        val LAST_PROFILE_ID = stringPreferencesKey("last_profile_id")
        val LAST_CAPTURE_MODE = stringPreferencesKey("last_capture_mode")
        val LAST_RING_MODE = stringPreferencesKey("last_ring_mode")
        val RAW_BIT_DEPTH = intPreferencesKey("raw_bit_depth")
        val RAW_CONTAINER = stringPreferencesKey("raw_container")
        val LOG_BIT_DEPTH = intPreferencesKey("log_bit_depth")
        val LOG_CURVE = stringPreferencesKey("log_curve")
        val VIDEO_PRESET = stringPreferencesKey("video_preset")
        val PHOTO_FRACTION = stringPreferencesKey("photo_fraction")
        val PHOTO_ASPECT_RATIO = stringPreferencesKey("photo_aspect_ratio")
        val VIDEO_ASPECT_RATIO = stringPreferencesKey("video_aspect_ratio")
        val HDR_MODE = stringPreferencesKey("hdr_mode")
        val PHOTO_DENOISE_MODE = stringPreferencesKey("photo_denoise_mode")
        val HDR_SUB_MODE = stringPreferencesKey("hdr_sub_mode")
        val HDR_STANDARDIZER = stringPreferencesKey("hdr_standardizer")
        val HDR_VIDEO_STANDARD = stringPreferencesKey("hdr_video_standard")
        val MACRO_ENABLED = booleanPreferencesKey("macro_enabled")
        val RING_DEVICE_PATH = stringPreferencesKey("ring_device_path")
        val RING_SENSITIVITY_DIVISOR = intPreferencesKey("ring_sensitivity_divisor")
        val PHYSICAL_RING_CONFIRMED = booleanPreferencesKey("physical_ring_confirmed")
        val TIMELAPSE_INTERVAL = floatPreferencesKey("timelapse_interval")
        val TIMELAPSE_MINS = intPreferencesKey("timelapse_mins")
        val SHOW_HISTOGRAM = booleanPreferencesKey("show_histogram")
        val SHOW_PEAKING = booleanPreferencesKey("show_peaking")
        val AUTO_PEAKING = booleanPreferencesKey("auto_peaking")
        val SHOW_ZEBRAS = booleanPreferencesKey("show_zebras")
        val SHOW_GRID = booleanPreferencesKey("show_grid")
        val SHOW_LEVEL = booleanPreferencesKey("show_level")
        val SHOW_AUDIO = booleanPreferencesKey("show_audio")
        val SHOW_DEBUG = booleanPreferencesKey("show_debug")
        val HAPTICS = booleanPreferencesKey("haptics")
        val WRITE_GYRO = booleanPreferencesKey("write_gyro")
        val SAVE_DNG = booleanPreferencesKey("save_dng")
        val SAVE_JPEG = booleanPreferencesKey("save_jpeg")
        val PHOTO_OUTPUT_FORMAT = stringPreferencesKey("photo_output_format")
        val RAW_COMPANION_FORMAT = stringPreferencesKey("raw_companion_format")
        val RAW_COMPRESSION_MODE = stringPreferencesKey("raw_compression_mode")
        val MULTI_FRAME_RAW = booleanPreferencesKey("multi_frame_raw")
        val LOCK_EXPOSURE_REC = booleanPreferencesKey("lock_exposure_rec")
        val LOCK_FOCUS_REC = booleanPreferencesKey("lock_focus_rec")
        val LOCK_WB_REC = booleanPreferencesKey("lock_wb_rec")
        val ADVANCED_IMAGING_SETTINGS_JSON = stringPreferencesKey("advanced_imaging_settings_json")
    }

    suspend fun loadBundledXiaomi17UltraBundle(): LoadedProfileBundle = withContext(Dispatchers.IO) {
        val rawJson = context.assets.open("xiaomi_17_ultra_profiles.json").bufferedReader().use { it.readText() }
        parseBundleJson(rawJson)
    }

    suspend fun importExternalProfileJson(uri: Uri): LoadedProfileBundle? = withContext(Dispatchers.IO) {
        runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: return@withContext null
            parseBundleJson(text)
        }.getOrNull()
    }

    private fun parseBundleJson(rawJson: String): LoadedProfileBundle {
        val root = JSONObject(rawJson)
        val filesObj = root.optJSONObject("files") ?: JSONObject()
        val manifestObj = filesObj.optJSONObject("settings_manifest.json")
        val deviceModel = manifestObj?.optString("a", "2512BPNDAI") ?: "2512BPNDAI"
        val manufacturer = manifestObj?.optString("b", "Xiaomi") ?: "Xiaomi"

        val renderPresets = mutableListOf(
            RenderStylePreset(
                key = "neutral_dcg",
                presetName = "Leitz Neutro DCG",
                tonemappingMode = TonemappingMode.OFF,
                highlightReconstruction = true
            )
        )
        val renderArr = filesObj.optJSONArray("render_styles.json") ?: JSONArray()
        for (i in 0 until renderArr.length()) {
            val item = renderArr.getJSONObject(i)
            val tmStr = item.optString("tonemappingMode", "OFF")
            val tm = TonemappingMode.entries.firstOrNull { it.id.equals(tmStr, ignoreCase = true) }
                ?: TonemappingMode.OFF
            renderPresets += RenderStylePreset(
                key = item.optString("key", "style_$i"),
                presetName = item.optString("presetName", "Estilo $i"),
                tonemappingMode = tm,
                gain = item.optDouble("gain", 0.0).toFloat(),
                blackPoint = item.optDouble("blackPoint", 0.0).toFloat(),
                whitePoint = item.optDouble("whitePoint", 0.0).toFloat(),
                contrast = item.optDouble("contrast", 0.0).toFloat(),
                highlights = item.optDouble("highlights", 0.0).toFloat(),
                midtones = item.optDouble("midtones", 0.0).toFloat(),
                shadows = item.optDouble("shadows", 0.0).toFloat(),
                saturation = item.optDouble("saturation", 0.0).toFloat(),
                sharpness = item.optDouble("sharpness", 1.0).toFloat(),
                detail = item.optDouble("detail", 1.0).toFloat(),
                keepVignetting = item.optBoolean("keepVignetting", false),
                highlightReconstruction = item.optBoolean("highlightReconstruction", true),
                lutStrength = item.optDouble("lutStrength", 1.0).toFloat()
            )
        }

        val noisePresets = mutableListOf(
            NoiseReductionPreset("none", "Sem Redução (Puro)", 0f, 0f, 8)
        )
        val nrArr = filesObj.optJSONArray("noise_reduction.json") ?: JSONArray()
        for (i in 0 until nrArr.length()) {
            val item = nrArr.getJSONObject(i)
            noisePresets += NoiseReductionPreset(
                key = item.optString("key", "nr_$i"),
                presetName = item.optString("presetName", "NR $i"),
                chromaNoiseReduction = item.optDouble("chromaNoiseReduction", 0.0).toFloat(),
                lumaNoiseReduction = item.optDouble("lumaNoiseReduction", 0.0).toFloat(),
                temporalNoiseReduction = item.optInt("temporalNoiseReduction", 8)
            )
        }

        val codecPresets = mutableListOf<VideoCodecPreset>()
        val codecArr = filesObj.optJSONArray("video_codecs.json") ?: JSONArray()
        for (i in 0 until codecArr.length()) {
            val item = codecArr.getJSONObject(i)
            val cfg = item.optJSONObject("codecConfig") ?: JSONObject()
            val customSettings = item.optJSONObject("customCodecSettings") ?: JSONObject()
            val transferStr = item.optString("transferFunc", "APPLE_LOG")
            val transfer = when (transferStr.uppercase()) {
                "APPLE_LOG" -> LogTransferCurve.APPLE_LOG
                "ACES_CCT" -> LogTransferCurve.ACES_CCT
                "HLG" -> LogTransferCurve.HLG
                "PQ" -> LogTransferCurve.PQ
                else -> LogTransferCurve.BT_709
            }
            val bitDepthStr = item.optString("bitDepth", "BIT_DEPTH10")
            val bits = if (bitDepthStr.contains("12")) 12 else if (bitDepthStr.contains("8")) 8 else 10
            codecPresets += VideoCodecPreset(
                key = item.optString("key", "codec_$i"),
                presetName = item.optString("presetName", "Codec $i"),
                codecName = cfg.optString("name", "OMX.qcom.video.encoder.hevc"),
                videoCodec = cfg.optString("videoCodec", "H265"),
                bitDepthBits = bits,
                pixelFormat = item.optString("pixelFormat", "YUV_420"),
                bitrateMbps = item.optInt("bitrateMbps", 180).coerceIn(10, 600),
                keyFrameInterval = item.optInt("keyFrameInterval", 30),
                colorSpace = item.optString("colorSpace", "APPLE_LOG2"),
                transferCurve = transfer,
                hardwareAccelerated = cfg.optBoolean("hardwareAccelerated", true),
                hardwareProfile = customSettings.optString("codec.hardware.profile").toIntOrNull(),
                hardwareBitrateMode = customSettings.optString("codec.hardware.bitrate_mode").toIntOrNull()
            )
        }

        val settingsObj = filesObj.optJSONObject("settings.json")
        val generalObj = settingsObj?.optJSONObject("general")
        val photoObj = settingsObj?.optJSONObject("photo")
        val defaultOverlays = OverlayPreferences(
            showHistogram = generalObj?.optBoolean("histogram", true) ?: true,
            showFocusPeaking = false,
            autoFocusPeakingOnRing = generalObj?.optBoolean("autoFocusPeaking", true) ?: true,
            showZebras = generalObj?.optBoolean("autoExposureClipping", false) ?: false,
            showGrid3x3 = (generalObj?.optString("gridMode", "GRID_3_3") ?: "GRID_3_3") != "OFF",
            showLevelMeter = generalObj?.optBoolean("levelMeter", true) ?: true,
            showAudioMeter = generalObj?.optBoolean("audioMeter", true) ?: true,
            showDebugOverlay = settingsObj?.optJSONObject("advanced")
                ?.optBoolean("showRecordingDebugOverlay", true) ?: true,
            hapticFeedback = generalObj?.optBoolean("hapticFeedback", true) ?: true,
            lockExposureOnRecord = generalObj?.optBoolean("lockExposureOnRecord", true) ?: true,
            lockFocusOnRecord = generalObj?.optBoolean("lockFocusOnRecord", false) ?: false,
            lockWbOnRecord = generalObj?.optBoolean("lockWbOnRecord", true) ?: true,
            writeGyroData = generalObj?.optBoolean("writeGyroData", true) ?: true,
            saveDng = photoObj?.optBoolean("saveDng", true) ?: true,
            saveJpeg = photoObj?.optBoolean("saveJpeg", false) ?: false,
            stopLowBattery = generalObj?.optBoolean("stopRecordingLowBattery", true) ?: true,
            stopLowStorage = generalObj?.optBoolean("stopRecordingLowStorage", true) ?: true
        )

        val profiles = mutableListOf<LensProfile>()
        val lensGroupsObj = root.optJSONObject("lens_profiles") ?: JSONObject()
        val groupKeys = lensGroupsObj.keys()
        while (groupKeys.hasNext()) {
            val groupKey = groupKeys.next()
            val groupObj = lensGroupsObj.optJSONObject(groupKey) ?: continue
            val profileFileKeys = groupObj.keys()
            while (profileFileKeys.hasNext()) {
                val fileKey = profileFileKeys.next()
                val pObj = groupObj.optJSONObject(fileKey) ?: continue
                profiles += parseSingleLensProfile(pObj)
            }
        }

        val sortedProfiles = profiles.sortedWith(
            compareBy<LensProfile> { it.isFront }
                .thenBy { it.focalLengthMm }
                .thenByDescending { it.isDcgLofic }
                .thenBy { it.frameRate }
        )

        return LoadedProfileBundle(
            deviceModel = deviceModel,
            manufacturer = manufacturer,
            profiles = sortedProfiles,
            renderPresets = renderPresets,
            noisePresets = noisePresets,
            codecPresets = codecPresets,
            defaultOverlays = defaultOverlays
        )
    }

    private fun parseSingleLensProfile(pObj: JSONObject): LensProfile {
        val rawName = pObj.optString("name", "Lente")
        val cleanName = rawName
            .replace("⭐", "★")
            .replace("✴️", "◈")
            .replace("🪨", "STD")
            .trim()
        val groupId = pObj.optString("cameraGroupId", "back_24mm")
        val cameraId = pObj.optString("cameraId", "2")
        val bwObj = pObj.optJSONObject("blackWhiteLevels")
        val blackArr = bwObj?.optJSONArray("customBlackLevel")
        val blacks = if (blackArr != null && blackArr.length() == 4) {
            List(4) { idx -> blackArr.optDouble(idx, 1024.0).toFloat() }
        } else {
            listOf(1024f, 1024f, 1024f, 1024f)
        }
        val white = bwObj?.optDouble("customWhiteLevel", 16383.0)?.toFloat() ?: 16383f
        val bwMode = bwObj?.optString("mode", "CUSTOM") ?: "CUSTOM"

        val settingsObj = pObj.optJSONObject("settings") ?: JSONObject()
        val rawOutObj = settingsObj.optJSONObject("rawOutput")
        val vfOutObj = settingsObj.optJSONObject("viewfinderOutput")
        val startupObj = settingsObj.optJSONObject("startupSettings") ?: JSONObject()
        val vendorObj = settingsObj.optJSONObject("vendorOverrides")

        val tags = mutableListOf<VendorTagOverride>()
        val tagArr = vendorObj?.optJSONArray("requestTags")
            ?: startupObj.optJSONArray("vendorRequestTags")
            ?: JSONArray()
        for (i in 0 until tagArr.length()) {
            val t = tagArr.getJSONObject(i)
            tags += VendorTagOverride(
                keyName = t.optString("keyName"),
                value = t.optString("value"),
                valueType = t.optString("valueType", "i32[]"),
                isSessionKey = t.optBoolean("isSessionKey", false)
            )
        }

        val focalRegex = Regex("(\\d+)mm")
        val focalMm = focalRegex.find(rawName)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: when {
                groupId.contains("15") -> 14
                groupId.contains("24") -> 23
                groupId.contains("78") -> 75
                groupId.contains("22") -> 22
                else -> 23
            }

        val upperName = rawName.uppercase()
        val isDcg = upperName.contains("DCG") || upperName.contains("DSG") || upperName.contains("DAG")
        val isIsz = upperName.contains("ISZ")
        val isFront = groupId.startsWith("front") || cameraId == "1"
        val isTele200Mp = groupId.contains("78") || cameraId.endsWith("4")

        // Xiaomi 17 Ultra Leica Edition native full-sensor arrays:
        // Tele Periscope (ID 4 / 0/4): 200MP (16320x12240)
        // Main 23mm (ID 2), UW 14mm (ID 3), Front (ID 1): 50MP (8192x6144)
        val nativeMaxW = if (isTele200Mp) 16320 else 8192
        val nativeMaxH = if (isTele200Mp) 12240 else 6144
        val nativeMp = if (isTele200Mp) 200 else 50
        val supports8k = !isFront

        return LensProfile(
            profileId = pObj.optString("profileId", rawName),
            name = cleanName,
            cameraGroupId = groupId,
            cameraId = cameraId,
            focalLengthMm = focalMm,
            isDcgLofic = isDcg,
            isIsz = isIsz,
            isFront = isFront,
            nativeMaxWidth = nativeMaxW,
            nativeMaxHeight = nativeMaxH,
            nativeSensorMp = nativeMp,
            supports8k30 = supports8k,
            blackWhiteLevels = BlackWhiteLevels(
                mode = bwMode,
                customBlackLevel = blacks,
                customWhiteLevel = white
            ),
            rawOutput = RawOutputSpec(
                width = rawOutObj?.optInt("width", 4096) ?: 4096,
                height = rawOutObj?.optInt("height", 3072) ?: 3072,
                bits = rawOutObj?.optInt("bits", 16) ?: 16
            ),
            viewfinderWidth = vfOutObj?.optInt("width", 1600) ?: 1600,
            viewfinderHeight = vfOutObj?.optInt("height", 1200) ?: 1200,
            frameRate = startupObj.optInt("frameRate", 30),
            defaultIso = startupObj.optInt("iso", 100),
            defaultExposureNs = startupObj.optLong("exposureTime", 10_000_000L),
            defaultFocusDistance = startupObj.optDouble("focusValue", 0.5).toFloat(),
            defaultWbKelvin = startupObj.optInt("wbTemperature", 5500),
            defaultWbTint = startupObj.optInt("wbTint", 0),
            oisEnabled = startupObj.optBoolean("ois", true),
            vendorOpMode = vendorObj?.optInt("sessionOpMode", startupObj.optInt("vendorOpMode", 0))
                ?: startupObj.optInt("vendorOpMode", 0),
            vendorOverridesEnabled = vendorObj?.optBoolean("enabled", tags.isNotEmpty()) ?: tags.isNotEmpty(),
            vendorTags = tags
        )
    }

    suspend fun parseCubeLut(uri: Uri, fallbackName: String): CustomLut3D? = withContext(Dispatchers.IO) {
        runCatching {
            val stream = context.contentResolver.openInputStream(uri) ?: return@withContext null
            var lutSize = 0
            var title = fallbackName
            val values = ArrayList<Float>(33 * 33 * 33 * 3)
            BufferedReader(InputStreamReader(stream)).use { reader ->
                reader.lineSequence().forEach { rawLine ->
                    val line = rawLine.trim()
                    if (line.isEmpty() || line.startsWith("#")) return@forEach
                    when {
                        line.startsWith("TITLE") -> {
                            title = line.removePrefix("TITLE").trim().trim('"')
                        }
                        line.startsWith("LUT_3D_SIZE") -> {
                            lutSize = line.removePrefix("LUT_3D_SIZE").trim().toIntOrNull() ?: 0
                        }
                        line.startsWith("DOMAIN_") || line.startsWith("LUT_1D") -> Unit
                        else -> {
                            val parts = line.split(Regex("\\s+"))
                            if (parts.size >= 3) {
                                val r = parts[0].toFloatOrNull()
                                val g = parts[1].toFloatOrNull()
                                val b = parts[2].toFloatOrNull()
                                if (r != null && g != null && b != null) {
                                    values.add(r.coerceIn(0f, 1f))
                                    values.add(g.coerceIn(0f, 1f))
                                    values.add(b.coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                }
            }
            if (lutSize in 2..65 && values.size >= lutSize * lutSize * lutSize * 3) {
                CustomLut3D(
                    name = title.ifBlank { fallbackName },
                    size = lutSize,
                    data = values.take(lutSize * lutSize * lutSize * 3).toFloatArray()
                )
            } else {
                null
            }
        }.getOrNull()
    }

    suspend fun loadSavedPreferences(): SavedUserPrefs {
        val prefs = context.photonDataStore.data.first()
        val hasOverlays = prefs.contains(Keys.SHOW_HISTOGRAM)
        val overlays = if (hasOverlays) {
            OverlayPreferences(
                showHistogram = prefs[Keys.SHOW_HISTOGRAM] ?: true,
                showFocusPeaking = prefs[Keys.SHOW_PEAKING] ?: false,
                autoFocusPeakingOnRing = prefs[Keys.AUTO_PEAKING] ?: true,
                showZebras = prefs[Keys.SHOW_ZEBRAS] ?: false,
                showGrid3x3 = prefs[Keys.SHOW_GRID] ?: true,
                showLevelMeter = prefs[Keys.SHOW_LEVEL] ?: true,
                showAudioMeter = prefs[Keys.SHOW_AUDIO] ?: true,
                showDebugOverlay = prefs[Keys.SHOW_DEBUG] ?: true,
                hapticFeedback = prefs[Keys.HAPTICS] ?: true,
                lockExposureOnRecord = prefs[Keys.LOCK_EXPOSURE_REC] ?: true,
                lockFocusOnRecord = prefs[Keys.LOCK_FOCUS_REC] ?: false,
                lockWbOnRecord = prefs[Keys.LOCK_WB_REC] ?: true,
                writeGyroData = prefs[Keys.WRITE_GYRO] ?: true,
                saveDng = prefs[Keys.SAVE_DNG] ?: true,
                saveJpeg = prefs[Keys.SAVE_JPEG] ?: false,
                photoOutputFormat = PhotoOutputFormat.entries.firstOrNull {
                    it.name == prefs[Keys.PHOTO_OUTPUT_FORMAT]
                } ?: PhotoOutputFormat.JPEG_444,
                rawCompanionFormat = PhotoOutputFormat.entries.firstOrNull {
                    it.name == prefs[Keys.RAW_COMPANION_FORMAT]
                } ?: PhotoOutputFormat.JPEG_444,
                rawCompressionMode = RawCompressionMode.entries.firstOrNull {
                    it.name == prefs[Keys.RAW_COMPRESSION_MODE]
                } ?: RawCompressionMode.UNCOMPRESSED,
                multiFrameRawStack = prefs[Keys.MULTI_FRAME_RAW] ?: false
            )
        } else null

        val modeName = prefs[Keys.LAST_CAPTURE_MODE]
        val ringName = prefs[Keys.LAST_RING_MODE]
        val rawBits = prefs[Keys.RAW_BIT_DEPTH] ?: 16
        val containerName = prefs[Keys.RAW_CONTAINER]
        val curveName = prefs[Keys.LOG_CURVE]

        val videoPresetName = prefs[Keys.VIDEO_PRESET]
        val photoFracName = prefs[Keys.PHOTO_FRACTION]

        return SavedUserPrefs(
            lastProfileId = prefs[Keys.LAST_PROFILE_ID],
            lastCaptureMode = CaptureMode.entries.firstOrNull { it.name == modeName } ?: CaptureMode.RAW_PHOTO,
            lastRingMode = RingControlMode.entries.firstOrNull { it.name == ringName } ?: RingControlMode.FOCUS,
            selectedRawBitDepth = RawBitDepth.entries.firstOrNull { it.bits == rawBits } ?: RawBitDepth.BIT_16,
            selectedRawContainer = RawVideoContainer.entries.firstOrNull { it.name == containerName }
                ?: RawVideoContainer.MCRAW,
            selectedLogBitDepth = prefs[Keys.LOG_BIT_DEPTH] ?: 10,
            selectedLogCurve = LogTransferCurve.entries.firstOrNull { it.name == curveName }
                ?: LogTransferCurve.APPLE_LOG,
            selectedVideoPreset = VideoResolutionPreset.entries.firstOrNull { it.name == videoPresetName }
                ?: VideoResolutionPreset.OPEN_GATE_4K,
            selectedPhotoFraction = PhotoResolutionFraction.entries.firstOrNull { it.name == photoFracName }
                ?: PhotoResolutionFraction.QUARTER,
            macroEnabled = prefs[Keys.MACRO_ENABLED] ?: false,
            selectedRingDevicePath = prefs[Keys.RING_DEVICE_PATH],
            ringSensitivityDivisor = (prefs[Keys.RING_SENSITIVITY_DIVISOR] ?: 8).coerceIn(1, 64),
            physicalRingConfirmed = prefs[Keys.PHYSICAL_RING_CONFIRMED] ?: false,
            timelapseIntervalSec = prefs[Keys.TIMELAPSE_INTERVAL] ?: 5.0f,
            timelapseDurationMins = prefs[Keys.TIMELAPSE_MINS] ?: 10,
            selectedPhotoAspectRatio = PhotoAspectRatio.entries.firstOrNull { it.name == prefs[Keys.PHOTO_ASPECT_RATIO] }
                ?: PhotoAspectRatio.SENSOR_OPEN_GATE,
            selectedVideoAspectRatio = VideoAspectRatio.entries.firstOrNull { it.name == prefs[Keys.VIDEO_ASPECT_RATIO] }
                ?: VideoAspectRatio.OPEN_GATE,
            selectedHdrMode = HdrCaptureMode.entries.firstOrNull { it.name == prefs[Keys.HDR_MODE] }
                ?: HdrCaptureMode.ULTRA_HDR,
            selectedPhotoDenoiseMode = PhotoDenoiseMode.entries.firstOrNull { it.name == prefs[Keys.PHOTO_DENOISE_MODE] }
                ?: PhotoDenoiseMode.MULTI_FRAME_DENOISE,
            selectedHdrSubMode = HdrPhotoSubMode.entries.firstOrNull { it.name == prefs[Keys.HDR_SUB_MODE] }
                ?: HdrPhotoSubMode.HDR_ZSL,
            selectedHdrStandardizer = HdrPhotoStandardizer.entries.firstOrNull { it.name == prefs[Keys.HDR_STANDARDIZER] }
                ?: HdrPhotoStandardizer.ULTRA_HDR_ISO21496,
            selectedHdrVideoStandard = HdrVideoStandard.entries.firstOrNull { it.name == prefs[Keys.HDR_VIDEO_STANDARD] }
                ?: HdrVideoStandard.HDR10_PLUS_ST2094,
            overlays = overlays,
            imagingSettings = AdvancedImagingSettings.fromJsonString(prefs[Keys.ADVANCED_IMAGING_SETTINGS_JSON])
        )
    }

    suspend fun saveCoreSelections(
        profileId: String?,
        captureMode: CaptureMode,
        ringMode: RingControlMode,
        rawBitDepth: RawBitDepth,
        rawContainer: RawVideoContainer,
        logBitDepth: Int,
        logCurve: LogTransferCurve,
        videoPreset: VideoResolutionPreset,
        photoFraction: PhotoResolutionFraction,
        macroEnabled: Boolean,
        ringDevicePath: String?,
        ringSensitivityDivisor: Int,
        physicalRingConfirmed: Boolean,
        timelapseIntervalSec: Float,
        timelapseMins: Int,
        photoAspectRatio: PhotoAspectRatio = PhotoAspectRatio.SENSOR_OPEN_GATE,
        videoAspectRatio: VideoAspectRatio = VideoAspectRatio.OPEN_GATE,
        hdrMode: HdrCaptureMode = HdrCaptureMode.ULTRA_HDR,
        photoDenoiseMode: PhotoDenoiseMode = PhotoDenoiseMode.MULTI_FRAME_DENOISE,
        hdrSubMode: HdrPhotoSubMode = HdrPhotoSubMode.HDR_ZSL,
        hdrStandardizer: HdrPhotoStandardizer = HdrPhotoStandardizer.ULTRA_HDR_ISO21496,
        hdrVideoStandard: HdrVideoStandard = HdrVideoStandard.HDR10_PLUS_ST2094,
        overlays: OverlayPreferences,
        imagingSettings: AdvancedImagingSettings = AdvancedImagingSettings()
    ) {
        context.photonDataStore.edit { p ->
            profileId?.let { p[Keys.LAST_PROFILE_ID] = it }
            p[Keys.LAST_CAPTURE_MODE] = captureMode.name
            p[Keys.LAST_RING_MODE] = ringMode.name
            p[Keys.RAW_BIT_DEPTH] = rawBitDepth.bits
            p[Keys.RAW_CONTAINER] = rawContainer.name
            p[Keys.LOG_BIT_DEPTH] = logBitDepth
            p[Keys.LOG_CURVE] = logCurve.name
            p[Keys.VIDEO_PRESET] = videoPreset.name
            p[Keys.PHOTO_FRACTION] = photoFraction.name
            p[Keys.PHOTO_ASPECT_RATIO] = photoAspectRatio.name
            p[Keys.VIDEO_ASPECT_RATIO] = videoAspectRatio.name
            p[Keys.HDR_MODE] = hdrMode.name
            p[Keys.PHOTO_DENOISE_MODE] = photoDenoiseMode.name
            p[Keys.HDR_SUB_MODE] = hdrSubMode.name
            p[Keys.HDR_STANDARDIZER] = hdrStandardizer.name
            p[Keys.HDR_VIDEO_STANDARD] = hdrVideoStandard.name
            p[Keys.MACRO_ENABLED] = macroEnabled
            if (ringDevicePath != null) p[Keys.RING_DEVICE_PATH] = ringDevicePath
            p[Keys.RING_SENSITIVITY_DIVISOR] = ringSensitivityDivisor.coerceIn(1, 64)
            p[Keys.PHYSICAL_RING_CONFIRMED] = physicalRingConfirmed
            p[Keys.TIMELAPSE_INTERVAL] = timelapseIntervalSec
            p[Keys.TIMELAPSE_MINS] = timelapseMins
            p[Keys.SHOW_HISTOGRAM] = overlays.showHistogram
            p[Keys.SHOW_PEAKING] = overlays.showFocusPeaking
            p[Keys.AUTO_PEAKING] = overlays.autoFocusPeakingOnRing
            p[Keys.SHOW_ZEBRAS] = overlays.showZebras
            p[Keys.SHOW_GRID] = overlays.showGrid3x3
            p[Keys.SHOW_LEVEL] = overlays.showLevelMeter
            p[Keys.SHOW_AUDIO] = overlays.showAudioMeter
            p[Keys.SHOW_DEBUG] = overlays.showDebugOverlay
            p[Keys.HAPTICS] = overlays.hapticFeedback
            p[Keys.WRITE_GYRO] = overlays.writeGyroData
            p[Keys.SAVE_DNG] = overlays.saveDng
            p[Keys.SAVE_JPEG] = overlays.saveJpeg
            p[Keys.PHOTO_OUTPUT_FORMAT] = overlays.photoOutputFormat.name
            p[Keys.RAW_COMPANION_FORMAT] = overlays.rawCompanionFormat.name
            p[Keys.RAW_COMPRESSION_MODE] = overlays.rawCompressionMode.name
            p[Keys.MULTI_FRAME_RAW] = overlays.multiFrameRawStack
            p[Keys.LOCK_EXPOSURE_REC] = overlays.lockExposureOnRecord
            p[Keys.LOCK_FOCUS_REC] = overlays.lockFocusOnRecord
            p[Keys.LOCK_WB_REC] = overlays.lockWbOnRecord
            p[Keys.ADVANCED_IMAGING_SETTINGS_JSON] = imagingSettings.toJsonString()
        }
    }
}
