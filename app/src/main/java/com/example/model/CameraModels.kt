package com.example.model

import android.net.Uri
import com.example.diagnostics.TempAuditUiState
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class CaptureMode(val label: String, val shortBadge: String) {
    PHOTO("FOTO", "JPG"),
    HDR("HDR PRO", "HDR"),
    RAW_PHOTO("FOTO RAW", "DNG"),
    ASTRO("ASTROFOTO", "ASTRO"),
    LONG_EXPOSURE("LONGA EXP.", "ND/LUZ"),
    PANORAMA("PANORAMA", "PANO"),
    HDR_VIDEO("HDR VÍDEO", "HDR10+"),
    RAW_VIDEO("RAW VIDEO", "MCRAW"),
    DIRECT_LOG("DIRECTLOG", "D-LOG"),
    LOG_VIDEO("LOG VIDEO", "LOG LUT"),
    TIMELAPSE("TIMELAPSE", "TLAPSE");

    val isVideoMode: Boolean
        get() = this == HDR_VIDEO || this == RAW_VIDEO || this == DIRECT_LOG || this == LOG_VIDEO

    val isStillPhotoLike: Boolean
        get() = !isVideoMode

    val forcesFullSensorOpenGate: Boolean
        get() = this == RAW_PHOTO || this == ASTRO || this == LONG_EXPOSURE || this == PANORAMA
}

enum class PhotoAspectRatio(
    val label: String,
    val shortBadge: String,
    val landscapeRatio: Float? // null = use exact native sensor Open Gate ratio
) {
    SENSOR_OPEN_GATE("Open Gate (Sensor)", "OG", null),
    RATIO_4_3("4:3 Clássico", "4:3", 4f / 3f),
    RATIO_3_2("3:2 Leica", "3:2", 3f / 2f),
    RATIO_16_9("16:9 Wide", "16:9", 16f / 9f),
    RATIO_1_1("1:1 Quadrado", "1:1", 1f),
    RATIO_21_9("21:9 XPan", "21:9", 21f / 9f)
}

enum class VideoAspectRatio(
    val label: String,
    val shortBadge: String,
    val landscapeRatio: Float?, // null = use exact native sensor Open Gate ratio
    val isVerticalLock: Boolean = false
) {
    OPEN_GATE("Open Gate (Sensor)", "OG", null),
    RATIO_16_9("16:9 UHD", "16:9", 16f / 9f),
    DCI_1_90("1.90:1 DCI", "1.90:1", 256f / 135f),
    UNIVISIUM_2_00("2.00:1 Cinema", "2.00:1", 2.0f),
    SCOPE_2_39("2.39:1 Anamórfico", "2.39:1", 2.39f),
    RATIO_1_1("1:1 Quadrado", "1:1", 1f),
    VERTICAL_9_16("9:16 Vertical", "9:16", 9f / 16f, isVerticalLock = true)
}

enum class HdrCaptureMode(val label: String, val shortBadge: String) {
    SDR("SDR Padrão", "SDR"),
    HDR_MULTI_FRAME("HDR Multi-Frame", "HDR"),
    ULTRA_HDR("UltraHDR 10-bit", "UHDR"),
    DOLBY_VISION("Dolby / HLG HDR", "DOLBY")
}

enum class HdrPhotoSubMode(
    val label: String,
    val shortBadge: String,
    val description: String
) {
    HDR_ZSL(
        label = "HDR-ZSL",
        shortBadge = "ZSL",
        description = "Captura instantânea com alinhamento IMU e proteção de altas luzes"
    ),
    MOTION_LIGHT(
        label = "Motion + Luz",
        shortBadge = "MOT+LUZ",
        description = "Fusão assimétrica: nitidez de quadros curtos + sombras limpas de quadros longos"
    ),
    NIGHT_EXTREME(
        label = "Night Extreme",
        shortBadge = "NOITE+",
        description = "Empilhamento temporal multi-quadro (mão livre) ou Sigma-Clip automático (tripé)"
    ),
    RELIGHT_3D(
        label = "Relight 3D",
        shortBadge = "RELIGHT",
        description = "Separa retrato e fontes emissivas (neon/fogos) com iluminação local harmonizada"
    )
}

enum class HdrPhotoStandardizer(
    val label: String,
    val shortBadge: String,
    val description: String
) {
    ULTRA_HDR_ISO21496(
        label = "Ultra HDR (ISO 21496-1)",
        shortBadge = "ULTRA HDR",
        description = "Base SDR/P3 + Gain-Map logarítmico 1/4 res (compatível SDR/HDR)"
    ),
    DOLBY_VISION_P84(
        label = "Dolby Vision 8.4",
        shortBadge = "DOLBY 8.4",
        description = "Alto headroom Rec.2020/P3 com curva HLG/PQ e Gain-Map de pico estendido"
    ),
    CUSTOM_FILMIC_ACES(
        label = "Leitz Filmic (ACES/AgX)",
        shortBadge = "FILMIC",
        description = "Curva sigmoide ACES/AgX com dessaturação orgânica + equalização entre lentes"
    )
}

data class HdrPhotoConfig(
    val subMode: HdrPhotoSubMode = HdrPhotoSubMode.HDR_ZSL,
    val standardizer: HdrPhotoStandardizer = HdrPhotoStandardizer.ULTRA_HDR_ISO21496,
    val enableCrossLensEqualization: Boolean = true,
    val isTripodStableDetected: Boolean = false
)

enum class HdrVideoStandard(
    val label: String,
    val shortBadge: String,
    val description: String,
    val transferCurve: LogTransferCurve
) {
    HDR10_PLUS_ST2094(
        label = "HDR10+ (ST 2094-40)",
        shortBadge = "HDR10+",
        description = "10-bit HEVC Main10 PQ Rec.2020 + metadados dinâmicos SMPTE ST 2094-40",
        transferCurve = LogTransferCurve.PQ
    ),
    DOLBY_VISION_P84_OEM(
        label = "Dolby Vision 8.4",
        shortBadge = "DOLBY 8.4",
        description = "10-bit Rec.2020 Profile 8.4 OEM/HLG retrocompatível",
        transferCurve = LogTransferCurve.HLG
    ),
    HLG10(
        label = "HLG 10-bit",
        shortBadge = "HLG10",
        description = "Broadcast Rec.2020 HLG universal em telas HDR e SDR",
        transferCurve = LogTransferCurve.HLG
    ),
    CUSTOM_FILMIC_HDR(
        label = "Leitz Filmic HDR",
        shortBadge = "LEITZ HDR",
        description = "10-bit Rec.2020 HLG com curva ACES/AgX e equalização colorimétrica",
        transferCurve = LogTransferCurve.HLG
    )
}

data class HardwareHdrCapabilities(
    val supportsDolbyVisionOem: Boolean = false,
    val supportsHdr10Plus: Boolean = false,
    val supportsHdr10: Boolean = false,
    val supportsHlg10: Boolean = false,
    val supportedProfileLabels: List<String> = emptyList()
) {
    val bestBadge: String
        get() = when {
            supportsDolbyVisionOem && supportsHdr10Plus -> "DV8.4 • HDR10+ • HLG10"
            supportsHdr10Plus -> "HDR10+ • HLG10"
            supportsDolbyVisionOem -> "DV8.4 • HLG10"
            supportsHlg10 -> "HLG10 HW"
            else -> "Rec.2020 10-bit"
        }
}

data class HdrVideoConfig(
    val standard: HdrVideoStandard = HdrVideoStandard.HDR10_PLUS_ST2094,
    val dynamicMetadataPacketsSent: Int = 0,
    val scenePeakNitsEstimate: Int = 1000,
    val activeHardwareProfileLabel: String = "Rec.2020 10-bit"
)

enum class PhotoDenoiseMode(val label: String, val shortBadge: String, val burstCount: Int) {
    STANDARD("Rápido (1x)", "1×", 1),
    MULTI_FRAME_DENOISE("Multi-Frame Denoise", "MFNR", 6),
    LOW_LIGHT_NIGHT("Low Light Noturno", "NOITE", 8)
}

data class AstroConfig(
    val skyFrameCount: Int = 12,
    val foregroundDualExposure: Boolean = true,
    val foregroundEvBoostTenths: Int = 20, // +2.0 EV for mountains/trees foreground
    val saveDngReference: Boolean = false
)

enum class LongExposureMode(val label: String, val shortBadge: String, val description: String) {
    SILKY_WATER_ND("Efeito ND (Água/Nuvens)", "ND ÁGUA", "Média contínua ND virtual para suavizar água e nuvens"),
    STAR_TRAILS("Rastro de Estrelas", "ESTRELAS", "Empilhamento Lighten preservando arcos estelares limpos"),
    LIGHT_PAINTING("Light Painting", "LIGHT P.", "Acúmulo progressivo de luz em tempo real no escuro"),
    CITY_LIGHT_TRAILS("Rastros Urbanos", "URBANO", "Base urbana equilibrada + rastros luminosos de faróis")
}

data class LongExposureConfig(
    val mode: LongExposureMode = LongExposureMode.SILKY_WATER_ND,
    val targetDurationSec: Int = 6, // 0 = Manual (stop on tap)
    val ndStrengthStops: Int = 6 // ND64 equivalent display
)

enum class PanoramaProjection(
    val label: String,
    val shortBadge: String,
    val maxFovDeg: Float,
    val stepAngleDeg: Float
) {
    RECTILINEAR_LOW_DISTORTION("Sem Distorção", "RETO", 110f, 16f),
    CYLINDRICAL_WIDE("Cilíndrico 180°", "180°", 200f, 18f),
    SPHERICAL_360("Esférico 360°", "360°", 360f, 22f)
}

data class PanoramaTelemetry(
    val isCapturing: Boolean = false,
    val projection: PanoramaProjection = PanoramaProjection.RECTILINEAR_LOW_DISTORTION,
    val tilesCaptured: Int = 0,
    val sweptHorizontalDeg: Float = 0f,
    val sweptVerticalDeg: Float = 0f,
    val currentYawDeg: Float = 0f,
    val currentPitchDeg: Float = 0f,
    val currentRollDeg: Float = 0f,
    val directionHint: String = "Mova em qualquer direção (esq, dir, cima, baixo ou 360°)"
)

data class ComputationalProgress(
    val isActive: Boolean = false,
    val title: String = "",
    val phaseLabel: String = "",
    val framesCompleted: Int = 0,
    val framesTarget: Int = 0,
    val canStopEarly: Boolean = false
)

object AspectRatioHelper {
    /**
     * Computes the exact native Open Gate landscape aspect ratio (width/height >= 1.0)
     * directly from the active sensor's real pixel array or RAW dimensions.
     */
    fun computeNativeSensorAspect(
        sensorWidth: Int,
        sensorHeight: Int
    ): Float {
        val w = maxOf(sensorWidth, sensorHeight).coerceAtLeast(1)
        val h = minOf(sensorWidth, sensorHeight).coerceAtLeast(1)
        return (w.toFloat() / h.toFloat()).coerceIn(1.0f, 2.5f)
    }

    fun formatSensorRatioLabel(sensorAspect: Float): String = when {
        kotlin.math.abs(sensorAspect - (4f / 3f)) < 0.04f -> "4:3"
        kotlin.math.abs(sensorAspect - (3f / 2f)) < 0.04f -> "3:2"
        kotlin.math.abs(sensorAspect - (16f / 9f)) < 0.04f -> "16:9"
        kotlin.math.abs(sensorAspect - 1f) < 0.04f -> "1:1"
        else -> "${"%.2f".format(sensorAspect)}:1"
    }

    /**
     * Returns the exact preview box width/height ratio for the current screen orientation.
     */
    fun resolvePreviewAspectForUi(
        captureMode: CaptureMode,
        photoAspect: PhotoAspectRatio,
        videoAspect: VideoAspectRatio,
        nativeSensorAspect: Float,
        isLandscapeUi: Boolean
    ): Float {
        if (captureMode.forcesFullSensorOpenGate) {
            return if (isLandscapeUi) nativeSensorAspect else (1f / nativeSensorAspect)
        }
        if (captureMode == CaptureMode.PHOTO || captureMode == CaptureMode.HDR) {
            val baseLandscape = photoAspect.landscapeRatio ?: nativeSensorAspect
            return if (isLandscapeUi) baseLandscape else (1f / baseLandscape)
        }
        // Video / Timelapse modes
        if (videoAspect.isVerticalLock) {
            return 9f / 16f
        }
        val baseLandscape = videoAspect.landscapeRatio ?: nativeSensorAspect
        return if (isLandscapeUi) baseLandscape else (1f / baseLandscape)
    }

    /**
     * Computes exact 16-aligned video recording dimensions preserving the selected VideoAspectRatio.
     */
    fun computeVideoDimensions(
        preset: VideoResolutionPreset,
        videoAspect: VideoAspectRatio,
        nativeSensorAspect: Float
    ): Pair<Int, Int> {
        if (videoAspect == VideoAspectRatio.OPEN_GATE && preset.isOpenGate) {
            return align16(preset.targetWidth) to align16(preset.targetHeight)
        }
        val longEdge = maxOf(preset.targetWidth, preset.targetHeight)
        if (videoAspect.isVerticalLock) {
            val h = align16(longEdge.coerceAtMost(3840))
            val w = align16((h * 9f / 16f).roundToInt())
            return w to h
        }
        val ratio = videoAspect.landscapeRatio ?: nativeSensorAspect
        val w = align16(longEdge)
        val h = align16((w / ratio).roundToInt()).coerceAtLeast(240)
        return w to h
    }

    private fun align16(v: Int): Int = ((v / 16) * 16).coerceAtLeast(160)
}

enum class RingControlMode(val label: String, val unit: String) {
    FOCUS("FOCO", "m"),
    ZOOM_ISZ("ZOOM / ISZ", "mm"),
    ISO("ISO", ""),
    SHUTTER("OBTURADOR", "s"),
    EV("EV", "EV"),
    WB("WB", "K")
}

enum class ProManualParameter(val label: String, val shortLabel: String) {
    FOCUS("Foco AF/MF", "FOCO"),
    ZOOM("Zoom / Distância Focal", "ZOOM"),
    ISO("Sensibilidade ISO", "ISO"),
    SHUTTER("Velocidade", "VEL"),
    EV("Exposição EV", "EV"),
    WB("Balanço de Branco", "WB")
}

enum class RawBitDepth(val bits: Int, val label: String) {
    BIT_10(10, "10-bit"),
    BIT_12(12, "12-bit"),
    BIT_14(14, "14-bit"),
    BIT_16(16, "16-bit")
}

enum class RawVideoContainer(val label: String, val extension: String) {
    MCRAW("MCRAW (MotionCam)", "mcraw"),
    DNG_SEQUENCE("Sequência DNG", "dng")
}

enum class PhotoOutputFormat(
    val label: String,
    val shortBadge: String,
    val extension: String,
    val mimeType: String
) {
    JPEG_444("JPEG 4:4:4", "JPG 4:4:4", "jpg", "image/jpeg"),
    JXL_444("JPEG XL 4:4:4", "JXL 4:4:4", "jxl", "image/jxl")
}

enum class RawCompressionMode(
    val label: String,
    val shortBadge: String,
    val description: String
) {
    UNCOMPRESSED(
        label = "Puro (Sem Compressão)",
        shortBadge = "PURO",
        description = "DNG 16-bit sem compressão (Tag 259 = 1) — arquivo bruto integral."
    ),
    LOSSLESS(
        label = "Compressão Lossless",
        shortBadge = "LOSSLESS",
        description = "DNG Lossless JPEG (Tag 259 = 7) — 100% bit-exato, ~35–50% menor."
    ),
    OPTIMIZED_MINIMAL_LOSS(
        label = "Otimizada Leve",
        shortBadge = "OTIMIZADA",
        description = "Suavização de piso de ruído térmico + Lossless JPEG — perda desprezível, ~55–70% menor."
    )
}

enum class VideoResolutionPreset(
    val label: String,
    val shortBadge: String,
    val targetWidth: Int,
    val targetHeight: Int,
    val maxFps: Int,
    val isOpenGate: Boolean,
    val requires8kSupport: Boolean = false
) {
    OPEN_GATE_4K("Open Gate 4:3 (4K Full Sensor)", "OG 4:3", 4096, 3072, 60, isOpenGate = true),
    OPEN_GATE_6K("Open Gate 4:3 (6K Ultra)", "OG 6K", 5760, 4320, 30, isOpenGate = true, requires8kSupport = true),
    UHD_8K_30("8K @ 30fps (16:9)", "8K30", 7680, 4320, 30, isOpenGate = false, requires8kSupport = true),
    UHD_4K_16_9("4K UHD (16:9)", "4K 16:9", 3840, 2160, 60, isOpenGate = false),
    FHD_1080P("Full HD (16:9)", "1080p", 1920, 1080, 60, isOpenGate = false)
}

enum class PixelBinningMode(
    val label: String,
    val shortBadge: String,
    val factor: Int
) {
    BIN_1X1("1×1 Full Remosaic", "1×1", 1),
    BIN_1X4("1×4 Quad-Binning (2×2)", "1×4", 4),
    BIN_1X8("1×8 Octa-Binning", "1×8", 8),
    BIN_1X16("1×16 Hexadeca (4×4)", "1×16", 16)
}

data class SensorBinningLevel(
    val mode: PixelBinningMode,
    val width: Int,
    val height: Int,
    val megapixels: Int,
    val isHardwareSupported: Boolean
)

enum class PhotoResolutionFraction(val label: String, val divisor: Int) {
    FULL("1/1 Máx", 1),
    HALF("1/2", 2),
    QUARTER("1/4", 4),
    EIGHTH("1/8", 8),
    SIXTEENTH("1/16", 16)
}

data class PhotoResolutionOption(
    val fraction: PhotoResolutionFraction,
    val width: Int,
    val height: Int,
    val megapixels: Int,
    val requiresMaxResMode: Boolean,
    val sourceBinningMode: PixelBinningMode = PixelBinningMode.BIN_1X1,
    val sourceBinningWidth: Int = width,
    val sourceBinningHeight: Int = height,
    val isExactBinningMatch: Boolean = true
) {
    val shortBadge: String get() = "${megapixels}MP"
    val binningStrategyBadge: String
        get() = if (isExactBinningMatch) "Bin ${sourceBinningMode.shortBadge}" else "Frac ← ${sourceBinningMode.shortBadge}"
    val fullLabel: String
        get() = "${megapixels}MP (${fraction.label} • $binningStrategyBadge) • ${width}×${height}"
}

object SensorResolutionCalculator {

    /**
     * Resolves which hardware pixel binning mode feeds a target fractional resolution:
     * - If a supported binning mode coincides with the target divisor (e.g., 1/1 -> 1x1, 1/4 -> 1x4,
     *   1/8 -> 1x8, 1/16 -> 1x16), uses that hardware binning directly (exact match = true).
     * - If no supported binning coincides (e.g., 1/2 = 25MP on 50MP or 100MP on 200MP, or 1/8 when
     *   hardware lacks native 1x8), selects the closest higher-resolution supported binning mode
     *   (largest factor < divisor) and downscales cleanly from it (exact match = false).
     */
    fun resolveSourceBinning(
        fraction: PhotoResolutionFraction,
        supportedBinningModes: Set<PixelBinningMode>
    ): Pair<PixelBinningMode, Boolean> {
        val activeModes = supportedBinningModes.ifEmpty { setOf(PixelBinningMode.BIN_1X1) }
        val exact = activeModes.firstOrNull { it.factor == fraction.divisor }
        if (exact != null) {
            return exact to true
        }
        val nearestHigher = activeModes
            .filter { it.factor < fraction.divisor }
            .maxByOrNull { it.factor }
            ?: activeModes.minByOrNull { it.factor }
            ?: PixelBinningMode.BIN_1X1
        return nearestHigher to false
    }

    /**
     * Builds the sensor's full pixel binning table (1x1, 1x4, 1x8, 1x16).
     */
    fun buildBinningLevels(
        maxWidth: Int,
        maxHeight: Int,
        binnedWidth: Int,
        binnedHeight: Int,
        supportedBinningModes: Set<PixelBinningMode> = PixelBinningMode.entries.toSet()
    ): List<SensorBinningLevel> {
        val safeMaxW = maxWidth.coerceAtLeast(binnedWidth).coerceAtLeast(1280)
        val safeMaxH = maxHeight.coerceAtLeast(binnedHeight).coerceAtLeast(960)
        val maxMp = ((safeMaxW.toLong() * safeMaxH.toLong()) / 1_000_000.0).roundToInt().coerceAtLeast(1)

        return PixelBinningMode.entries.map { mode ->
            val (w, h, mp) = computeDimensionsForDivisor(
                safeMaxW = safeMaxW,
                safeMaxH = safeMaxH,
                maxMp = maxMp,
                binnedWidth = binnedWidth,
                binnedHeight = binnedHeight,
                divisor = mode.factor
            )
            SensorBinningLevel(
                mode = mode,
                width = w,
                height = h,
                megapixels = mp,
                isHardwareSupported = mode in supportedBinningModes
            )
        }
    }

    /**
     * Generates full + intermediate (1/1, 1/2, 1/4, 1/8, 1/16) resolution options with automatic
     * pixel binning coincidence & nearest-higher binning downscale routing:
     * - 50MP sensor (8192x6144)  -> 50MP (1x1), 25MP (Frac<-1x1), 12MP (1x4), 6MP (1x8 or Frac<-1x4), 3MP (1x16)
     * - 200MP sensor (16320x12240) -> 200MP (1x1), 100MP (Frac<-1x1), 50MP (1x4), 25MP (1x8 or Frac<-1x4), 12MP (1x16)
     */
    fun buildOptionsForSensor(
        maxWidth: Int,
        maxHeight: Int,
        binnedWidth: Int,
        binnedHeight: Int,
        supportedBinningModes: Set<PixelBinningMode> = PixelBinningMode.entries.toSet()
    ): List<PhotoResolutionOption> {
        val safeMaxW = maxWidth.coerceAtLeast(binnedWidth).coerceAtLeast(1280)
        val safeMaxH = maxHeight.coerceAtLeast(binnedHeight).coerceAtLeast(960)
        val maxMp = ((safeMaxW.toLong() * safeMaxH.toLong()) / 1_000_000.0).roundToInt().coerceAtLeast(1)
        val binnedArea = binnedWidth.toLong() * binnedHeight.toLong()

        val binningMap = buildBinningLevels(
            maxWidth = safeMaxW,
            maxHeight = safeMaxH,
            binnedWidth = binnedWidth,
            binnedHeight = binnedHeight,
            supportedBinningModes = supportedBinningModes
        ).associateBy { it.mode }

        val fractions = listOf(
            PhotoResolutionFraction.FULL,
            PhotoResolutionFraction.HALF,
            PhotoResolutionFraction.QUARTER,
            PhotoResolutionFraction.EIGHTH,
            PhotoResolutionFraction.SIXTEENTH
        )

        return fractions.map { frac ->
            val (finalW, finalH, friendlyMp) = computeDimensionsForDivisor(
                safeMaxW = safeMaxW,
                safeMaxH = safeMaxH,
                maxMp = maxMp,
                binnedWidth = binnedWidth,
                binnedHeight = binnedHeight,
                divisor = frac.divisor
            )
            val (sourceMode, isExact) = resolveSourceBinning(frac, supportedBinningModes)
            val sourceLevel = binningMap[sourceMode]
            val srcW = sourceLevel?.width ?: finalW
            val srcH = sourceLevel?.height ?: finalH

            PhotoResolutionOption(
                fraction = frac,
                width = finalW,
                height = finalH,
                megapixels = friendlyMp,
                requiresMaxResMode = (srcW.toLong() * srcH.toLong()) > (binnedArea * 1.15).toLong(),
                sourceBinningMode = sourceMode,
                sourceBinningWidth = srcW,
                sourceBinningHeight = srcH,
                isExactBinningMatch = isExact
            )
        }
    }

    private fun computeDimensionsForDivisor(
        safeMaxW: Int,
        safeMaxH: Int,
        maxMp: Int,
        binnedWidth: Int,
        binnedHeight: Int,
        divisor: Int
    ): Triple<Int, Int, Int> {
        val linearScale = sqrt(divisor.toDouble())
        val w = alignEven((safeMaxW / linearScale).roundToInt()).coerceAtLeast(640)
        val h = alignEven((safeMaxH / linearScale).roundToInt()).coerceAtLeast(480)
        val rawMp = ((w.toLong() * h.toLong()) / 1_000_000.0).roundToInt().coerceAtLeast(1)
        val friendlyMp = when {
            maxMp in 45..55 -> when (divisor) {
                1 -> 50
                2 -> 25
                4 -> 12
                8 -> 6
                16 -> 3
                else -> rawMp
            }
            maxMp in 180..215 -> when (divisor) {
                1 -> 200
                2 -> 100
                4 -> 50
                8 -> 25
                16 -> 12
                else -> rawMp
            }
            else -> rawMp
        }
        val finalW = if (friendlyMp == 12 && binnedWidth in 4000..4160 && binnedHeight in 3000..3120) binnedWidth else w
        val finalH = if (friendlyMp == 12 && binnedWidth in 4000..4160 && binnedHeight in 3000..3120) binnedHeight else h
        return Triple(finalW, finalH, friendlyMp)
    }

    private fun alignEven(v: Int): Int = (v / 16) * 16
}

enum class LogTransferCurve(val id: String, val label: String, val shaderIndex: Int) {
    APPLE_LOG("APPLE_LOG", "Apple Log 2", 1),
    ACES_CCT("ACES_CCT", "ACEScct", 2),
    HLG("HLG", "HLG 10-bit", 3),
    PQ("PQ", "PQ (ST.2084)", 4),
    BT_709("BT_709", "Rec.709", 0),
    LINEAR_RAW("LINEAR", "RAW Linear", 5)
}

enum class TonemappingMode(val id: String, val label: String, val shaderIndex: Int) {
    OFF("OFF", "Desligado (Log Puro)", 0),
    AGX("AGX", "AGX", 1),
    ACES("ACES", "ACES Filmic", 2)
}

enum class ActiveSheet {
    NONE,
    LENS_PROFILES,
    RENDER_STYLE,
    CODEC_PIPELINE,
    ROOT_CONTROL,
    GALLERY,
    TIMELAPSE_CONFIG
}

data class BlackWhiteLevels(
    val mode: String = "CUSTOM",
    val customBlackLevel: List<Float> = listOf(1024f, 1024f, 1024f, 1024f),
    val customWhiteLevel: Float = 16383f
)

data class VendorTagOverride(
    val keyName: String,
    val value: String,
    val valueType: String = "i32[]",
    val isSessionKey: Boolean = false
)

data class RawOutputSpec(
    val width: Int = 4096,
    val height: Int = 3072,
    val bits: Int = 16
)

data class LensProfile(
    val profileId: String,
    val name: String,
    val cameraGroupId: String,
    val cameraId: String,
    val focalLengthMm: Int,
    val isDcgLofic: Boolean,
    val isIsz: Boolean,
    val isFront: Boolean,
    val nativeMaxWidth: Int,
    val nativeMaxHeight: Int,
    val nativeSensorMp: Int,
    val supports8k30: Boolean,
    val blackWhiteLevels: BlackWhiteLevels,
    val rawOutput: RawOutputSpec,
    val viewfinderWidth: Int,
    val viewfinderHeight: Int,
    val frameRate: Int,
    val defaultIso: Int,
    val defaultExposureNs: Long,
    val defaultFocusDistance: Float,
    val defaultWbKelvin: Int,
    val defaultWbTint: Int,
    val oisEnabled: Boolean,
    val vendorOpMode: Int,
    val vendorOverridesEnabled: Boolean,
    val vendorTags: List<VendorTagOverride>
) {
    val sensorModeBadge: String
        get() {
            val modeTag = vendorTags.firstOrNull { it.keyName.endsWith("current_mode") }?.value
            return buildString {
                if (isDcgLofic) append("DCG+LOFIC")
                else if (isIsz) append("ISZ")
                else append("STD")
                if (modeTag != null) append(" M$modeTag")
            }
        }

    val hasHardwareLofic: Boolean
        get() = isDcgLofic && (
            name.contains("LOFIC", ignoreCase = true) ||
                focalLengthMm == 23 ||
                blackWhiteLevels.customWhiteLevel >= 16383f
            )

    val effectiveColorBitsPerChannel: Int
        get() = when {
            blackWhiteLevels.customWhiteLevel >= 65535f -> 16
            blackWhiteLevels.customWhiteLevel >= 16383f -> 14
            blackWhiteLevels.customWhiteLevel >= 4095f -> 12
            rawOutput.bits in 8..16 -> rawOutput.bits
            else -> 10
        }

    val bitDepthLabel: String
        get() = when {
            blackWhiteLevels.customWhiteLevel >= 16383f -> "14/16b"
            blackWhiteLevels.customWhiteLevel >= 4095f -> "12/16b"
            rawOutput.bits >= 16 -> "16b"
            else -> "${rawOutput.bits}b"
        }
}

data class RenderStylePreset(
    val key: String,
    val presetName: String,
    val tonemappingMode: TonemappingMode = TonemappingMode.OFF,
    val gain: Float = 0f,
    val blackPoint: Float = 0f,
    val whitePoint: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val midtones: Float = 0f,
    val shadows: Float = 0f,
    val saturation: Float = 0f,
    val sharpness: Float = 1f,
    val detail: Float = 1f,
    val keepVignetting: Boolean = false,
    val highlightReconstruction: Boolean = true,
    val lutStrength: Float = 1f
)

data class NoiseReductionPreset(
    val key: String,
    val presetName: String,
    val chromaNoiseReduction: Float = 0.25f,
    val lumaNoiseReduction: Float = 0.0f,
    val temporalNoiseReduction: Int = 15
)

data class VideoCodecPreset(
    val key: String,
    val presetName: String,
    val codecName: String,
    val videoCodec: String,
    val bitDepthBits: Int,
    val pixelFormat: String,
    val bitrateMbps: Int,
    val keyFrameInterval: Int,
    val colorSpace: String,
    val transferCurve: LogTransferCurve,
    val hardwareAccelerated: Boolean,
    val hardwareProfile: Int? = null,
    val hardwareBitrateMode: Int? = null
)

data class CustomLut3D(
    val name: String,
    val size: Int,
    val data: FloatArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CustomLut3D) return false
        return name == other.name && size == other.size
    }

    override fun hashCode(): Int = 31 * name.hashCode() + size
}

data class InputDeviceNode(
    val path: String,
    val name: String,
    val isLikelyCameraRing: Boolean
)

data class RootStatusInfo(
    val isRootAvailable: Boolean = false,
    val deviceModel: String = "",
    val manufacturer: String = "",
    val isXiaomi17Ultra: Boolean = false,
    val selinuxMode: String = "Desconhecido",
    val auxPackageListProp: String = "",
    val detectedInputDevices: List<InputDeviceNode> = emptyList(),
    val detectedVendorSensors: List<String> = emptyList(),
    val selectedRingDevicePath: String? = null,
    val isRingDaemonActive: Boolean = false,
    val isHardwareRotaryDetected: Boolean = false,
    val hasReceivedRealRingEvent: Boolean = false,
    val isSnifferActive: Boolean = false,
    val ringSensitivityDivisor: Int = 8,
    val rawRingEventLog: List<String> = emptyList(),
    val lastRingEventSummary: String = "Aguardando giro do anel físico (controles virtuais ativos)",
    val diagnosticLog: List<String> = emptyList()
) {
    val isPhysicalHardwareRingActive: Boolean
        get() = hasReceivedRealRingEvent || isHardwareRotaryDetected
}

data class RecordingTelemetry(
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val framesCaptured: Int = 0,
    val framesDropped: Int = 0,
    val currentFps: Float = 0f,
    val writeSpeedMBps: Float = 0f,
    val totalBytesWritten: Long = 0L,
    val bufferUsagePercent: Int = 0,
    val activeEncoderName: String = "",
    val activeResolutionLabel: String = "",
    val outputFileName: String = ""
)

data class TimelapseConfig(
    val intervalSeconds: Float = 5.0f,
    val totalDurationMinutes: Int = 10,
    val unlimitedCapture: Boolean = false,
    val framesTaken: Int = 0,
    val isRunning: Boolean = false
)

data class CapturedMediaItem(
    val id: String,
    val displayName: String,
    val uri: Uri,
    val mimeType: String,
    val sizeBytes: Long,
    val timestampMs: Long,
    val formatBadge: String,
    val lensName: String,
    val resolution: String,
    val colorBitDepthPerChannel: Int = 8,
    val hasDcg: Boolean = false,
    val hasLofic: Boolean = false,
    val isVideo: Boolean = false
) {
    val bitDepthPerChannelLabel: String
        get() = "${colorBitDepthPerChannel}-bit/ch"
}

data class LiveCameraTelemetry(
    val currentIso: Int = 100,
    val currentExposureNs: Long = 10_000_000L,
    val currentFocusDistance: Float = 0.5f,
    val hardwareMinFocusDiopters: Float = 10.0f,
    val hardwareMaxZoomRatio: Float = 10.0f,
    val isMacroCapable: Boolean = true,
    val isHardware8kSupported: Boolean = false,
    val hardwareMaxSensorWidth: Int = 8192,
    val hardwareMaxSensorHeight: Int = 6144,
    val supportedBinningModes: Set<PixelBinningMode> = PixelBinningMode.entries.toSet(),
    val previewFps: Float = 30f,
    val isRawPipelineActive: Boolean = false,
    val activeCameraHardwareId: String = "0",
    val availableCameraIds: List<String> = emptyList(),
    val vendorTagsInjectedCount: Int = 0,
    val activeSessionOpMode: Int = 0,
    val freeStorageGb: Float = 0f,
    val batteryPercent: Int = 100,
    val horizonRollDeg: Float = 0f,
    val horizonPitchDeg: Float = 0f,
    val audioDbLeft: Float = -60f,
    val audioDbRight: Float = -60f,
    val histogramRed: FloatArray = FloatArray(48),
    val histogramGreen: FloatArray = FloatArray(48),
    val histogramBlue: FloatArray = FloatArray(48)
)

data class OverlayPreferences(
    val showHistogram: Boolean = true,
    val showFocusPeaking: Boolean = false,
    val autoFocusPeakingOnRing: Boolean = true,
    val showZebras: Boolean = false,
    val showGrid3x3: Boolean = true,
    val showLevelMeter: Boolean = true,
    val showAudioMeter: Boolean = true,
    val showDebugOverlay: Boolean = true,
    val hapticFeedback: Boolean = true,
    val lockExposureOnRecord: Boolean = true,
    val lockFocusOnRecord: Boolean = false,
    val lockWbOnRecord: Boolean = true,
    val writeGyroData: Boolean = true,
    val saveDng: Boolean = true,
    val saveJpeg: Boolean = false,
    val photoOutputFormat: PhotoOutputFormat = PhotoOutputFormat.JPEG_444,
    val rawCompanionFormat: PhotoOutputFormat = PhotoOutputFormat.JPEG_444,
    val rawCompressionMode: RawCompressionMode = RawCompressionMode.UNCOMPRESSED,
    val multiFrameRawStack: Boolean = false,
    val stopLowBattery: Boolean = true,
    val stopLowStorage: Boolean = true
)

data class CameraUiState(
    val hasCameraPermission: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val captureMode: CaptureMode = CaptureMode.RAW_PHOTO,
    val ringMode: RingControlMode = RingControlMode.FOCUS,
    val activeProParameter: ProManualParameter? = ProManualParameter.FOCUS,
    val isVirtualTrayExpanded: Boolean = false,
    val isRingZoomHudVisible: Boolean = false,
    val profiles: List<LensProfile> = emptyList(),
    val activeProfile: LensProfile? = null,
    val availableBinningLevels: List<SensorBinningLevel> = emptyList(),
    val availablePhotoResolutions: List<PhotoResolutionOption> = emptyList(),
    val selectedPhotoResolution: PhotoResolutionOption? = null,
    val selectedVideoPreset: VideoResolutionPreset = VideoResolutionPreset.OPEN_GATE_4K,
    val selectedPhotoAspectRatio: PhotoAspectRatio = PhotoAspectRatio.SENSOR_OPEN_GATE,
    val selectedVideoAspectRatio: VideoAspectRatio = VideoAspectRatio.OPEN_GATE,
    val selectedHdrMode: HdrCaptureMode = HdrCaptureMode.ULTRA_HDR,
    val selectedPhotoDenoiseMode: PhotoDenoiseMode = PhotoDenoiseMode.MULTI_FRAME_DENOISE,
    val hdrPhotoConfig: HdrPhotoConfig = HdrPhotoConfig(),
    val hdrVideoConfig: HdrVideoConfig = HdrVideoConfig(),
    val hardwareHdrCaps: HardwareHdrCapabilities = HardwareHdrCapabilities(),
    val astroConfig: AstroConfig = AstroConfig(),
    val longExposureConfig: LongExposureConfig = LongExposureConfig(),
    val panoramaState: PanoramaTelemetry = PanoramaTelemetry(),
    val computationalProgress: ComputationalProgress = ComputationalProgress(),
    val isMacroEnabled: Boolean = false,
    val renderPresets: List<RenderStylePreset> = emptyList(),
    val activeRenderStyle: RenderStylePreset = RenderStylePreset("default", "Neutro DCG"),
    val noisePresets: List<NoiseReductionPreset> = emptyList(),
    val activeNoisePreset: NoiseReductionPreset = NoiseReductionPreset("none", "Sem Redução", 0f, 0f, 8),
    val codecPresets: List<VideoCodecPreset> = emptyList(),
    val activeCodecPreset: VideoCodecPreset? = null,
    val selectedRawBitDepth: RawBitDepth = RawBitDepth.BIT_16,
    val selectedRawContainer: RawVideoContainer = RawVideoContainer.MCRAW,
    val selectedLogBitDepth: Int = 10,
    val selectedLogCurve: LogTransferCurve = LogTransferCurve.APPLE_LOG,
    val customLut: CustomLut3D? = null,
    val isManualExposure: Boolean = false,
    val manualIso: Int = 100,
    val manualExposureNs: Long = 10_000_000L,
    val evCompensation: Int = 0,
    val isManualFocus: Boolean = false,
    val manualFocusDistance: Float = 0.5f,
    val zoomRatio: Float = 1.0f,
    val isManualWb: Boolean = false,
    val manualWbKelvin: Int = 5500,
    val manualWbTint: Int = 0,
    val ringVisualAngleDeg: Float = 0f,
    val isPeakingTemporarilyActive: Boolean = false,
    val overlays: OverlayPreferences = OverlayPreferences(),
    val imagingSettings: AdvancedImagingSettings = AdvancedImagingSettings(),
    val telemetry: LiveCameraTelemetry = LiveCameraTelemetry(),
    val recording: RecordingTelemetry = RecordingTelemetry(),
    val timelapse: TimelapseConfig = TimelapseConfig(),
    val rootStatus: RootStatusInfo = RootStatusInfo(),
    val sensorHardwareState: com.example.hardware.SensorHardwareState = com.example.hardware.SensorHardwareState(),
    val activeSheet: ActiveSheet = ActiveSheet.NONE,
    val galleryItems: List<CapturedMediaItem> = emptyList(),
    val statusBanner: String? = null,
    val isCapturingPhoto: Boolean = false,
    val tempAudit: TempAuditUiState = TempAuditUiState()
) {
    val nativeSensorAspectRatio: Float
        get() {
            val w = activeProfile?.rawOutput?.width ?: telemetry.hardwareMaxSensorWidth
            val h = activeProfile?.rawOutput?.height ?: telemetry.hardwareMaxSensorHeight
            return AspectRatioHelper.computeNativeSensorAspect(w, h)
        }
}
