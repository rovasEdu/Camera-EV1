package com.example.model

import org.json.JSONObject

/**
 * All HDR technologies supported by PhotonLeitz (both Still HDR Pro and HDR Video).
 * Each technology holds its own independent grading parameters inside Settings.
 */
enum class HdrTechnologyType(
    val label: String,
    val shortBadge: String,
    val isVideo: Boolean
) {
    PHOTO_ULTRA_HDR("Ultra HDR (ISO 21496-1)", "ULTRA HDR", false),
    PHOTO_DOLBY_84("Dolby Vision 8.4 (Foto)", "DV 8.4 FOTO", false),
    PHOTO_FILMIC_ACES("Leitz Filmic (ACES/AgX)", "FILMIC", false),
    VIDEO_HDR10_PLUS("HDR10+ (ST 2094-40)", "HDR10+", true),
    VIDEO_DOLBY_84("Dolby Vision 8.4 (Vídeo)", "DV 8.4 VID", true),
    VIDEO_HLG10("HLG 10-bit", "HLG10", true),
    VIDEO_LEITZ_FILMIC("Leitz Filmic HDR (Vídeo)", "LEITZ VID", true);

    companion object {
        fun fromPhotoStandardizer(std: HdrPhotoStandardizer): HdrTechnologyType = when (std) {
            HdrPhotoStandardizer.ULTRA_HDR_ISO21496 -> PHOTO_ULTRA_HDR
            HdrPhotoStandardizer.DOLBY_VISION_P84 -> PHOTO_DOLBY_84
            HdrPhotoStandardizer.CUSTOM_FILMIC_ACES -> PHOTO_FILMIC_ACES
        }

        fun fromVideoStandard(std: HdrVideoStandard): HdrTechnologyType = when (std) {
            HdrVideoStandard.HDR10_PLUS_ST2094 -> VIDEO_HDR10_PLUS
            HdrVideoStandard.DOLBY_VISION_P84_OEM -> VIDEO_DOLBY_84
            HdrVideoStandard.HLG10 -> VIDEO_HLG10
            HdrVideoStandard.CUSTOM_FILMIC_HDR -> VIDEO_LEITZ_FILMIC
        }
    }
}

/**
 * Independent grading & tone-mapping parameters per HDR technology.
 */
data class HdrTechGradingParams(
    val exposureEv: Float = 0.0f,         // -2.0 .. +2.0 EV
    val contrast: Float = 0.0f,           // -1.0 .. +1.5
    val highlights: Float = 0.0f,         // -1.5 .. +1.5
    val shadows: Float = 0.0f,            // -1.5 .. +1.5
    val saturation: Float = 0.0f,         // -1.0 .. +1.5
    val highlightRollOff: Float = 1.0f,   // 0.25 .. 2.0 (knee smoothness)
    val hdrHeadroomStops: Float = 2.0f,   // 1.0 .. 4.0 stops (Gain-Map / PQ peak headroom)
    val curveStrength: Float = 1.0f       // 0.0 .. 1.5 (Filmic / ACES / HLG intensity)
) {
    companion object {
        fun defaultFor(tech: HdrTechnologyType): HdrTechGradingParams = when (tech) {
            HdrTechnologyType.PHOTO_ULTRA_HDR -> HdrTechGradingParams(
                exposureEv = 0.05f,
                contrast = 0.08f,
                highlights = -0.10f,
                shadows = 0.15f,
                saturation = 0.06f,
                highlightRollOff = 1.0f,
                hdrHeadroomStops = 2.3f,
                curveStrength = 1.0f
            )
            HdrTechnologyType.PHOTO_DOLBY_84 -> HdrTechGradingParams(
                exposureEv = 0.10f,
                contrast = 0.12f,
                highlights = 0.0f,
                shadows = 0.18f,
                saturation = 0.10f,
                highlightRollOff = 1.15f,
                hdrHeadroomStops = 3.0f,
                curveStrength = 1.05f
            )
            HdrTechnologyType.PHOTO_FILMIC_ACES -> HdrTechGradingParams(
                exposureEv = 0.08f,
                contrast = 0.16f,
                highlights = -0.15f,
                shadows = 0.10f,
                saturation = 0.04f,
                highlightRollOff = 1.35f,
                hdrHeadroomStops = 1.5f,
                curveStrength = 1.10f
            )
            HdrTechnologyType.VIDEO_HDR10_PLUS -> HdrTechGradingParams(
                exposureEv = 0.0f,
                contrast = 0.08f,
                highlights = -0.05f,
                shadows = 0.12f,
                saturation = 0.08f,
                highlightRollOff = 1.10f,
                hdrHeadroomStops = 3.0f,
                curveStrength = 1.0f
            )
            HdrTechnologyType.VIDEO_DOLBY_84 -> HdrTechGradingParams(
                exposureEv = 0.05f,
                contrast = 0.10f,
                highlights = -0.08f,
                shadows = 0.15f,
                saturation = 0.08f,
                highlightRollOff = 1.20f,
                hdrHeadroomStops = 2.6f,
                curveStrength = 1.05f
            )
            HdrTechnologyType.VIDEO_HLG10 -> HdrTechGradingParams(
                exposureEv = 0.0f,
                contrast = 0.05f,
                highlights = -0.10f,
                shadows = 0.10f,
                saturation = 0.05f,
                highlightRollOff = 1.0f,
                hdrHeadroomStops = 2.0f,
                curveStrength = 1.0f
            )
            HdrTechnologyType.VIDEO_LEITZ_FILMIC -> HdrTechGradingParams(
                exposureEv = 0.05f,
                contrast = 0.18f,
                highlights = -0.18f,
                shadows = 0.08f,
                saturation = 0.02f,
                highlightRollOff = 1.40f,
                hdrHeadroomStops = 2.2f,
                curveStrength = 1.15f
            )
        }
    }
}

/**
 * Output container / format target for per-format Noise Reduction configuration.
 */
enum class NoiseReductionFormat(val label: String, val shortBadge: String, val isRawBayer: Boolean) {
    DNG("RAW DNG", "DNG", true),
    JPEG("Foto JPEG", "JPG", false),
    JXL("Foto JXL", "JXL", false),
    MCRAW("RAW Video MCRAW", "MCRAW", true),
    DNG_SEQUENCE("Sequência DNG", "SEQ DNG", true)
}

/**
 * Spatial / multi-scale denoising algorithms selectable per output format.
 */
enum class NoiseReductionMethod(val label: String, val shortBadge: String) {
    WAVELET_ATROUS("Wavelet À-Trous", "WAVELET"),
    BILATERAL_EDGE("Bilateral Edge-Aware", "BILATERAL"),
    NON_LOCAL_MEANS("Non-Local Means (NLM)", "NLM"),
    MEDIAN_CHROMA("Mediana + Chroma", "MEDIANA"),
    HARDWARE_ISP("ISP Hardware (Camera2)", "HW ISP")
}

/**
 * Per-format Noise Reduction settings (ativo/inativo, método, força, detalhes, luma, scales).
 */
data class FormatNoiseReductionConfig(
    val enabled: Boolean = false,
    val method: NoiseReductionMethod = NoiseReductionMethod.WAVELET_ATROUS,
    val strength: Float = 0.35f,           // 0.0 .. 1.0 (Força)
    val detailPreservation: Float = 0.65f, // 0.0 .. 1.0 (Detalhes)
    val lumaWeight: Float = 0.40f,         // 0.0 .. 1.0 (Luma vs Chroma)
    val scales: Int = 3                    // 1 .. 5 (Scales / níveis multi-escala)
) {
    companion object {
        fun defaultFor(format: NoiseReductionFormat): FormatNoiseReductionConfig = when (format) {
            NoiseReductionFormat.DNG -> FormatNoiseReductionConfig(
                enabled = false,
                method = NoiseReductionMethod.WAVELET_ATROUS,
                strength = 0.25f,
                detailPreservation = 0.80f,
                lumaWeight = 0.35f,
                scales = 2
            )
            NoiseReductionFormat.JPEG -> FormatNoiseReductionConfig(
                enabled = true,
                method = NoiseReductionMethod.WAVELET_ATROUS,
                strength = 0.28f,
                detailPreservation = 0.72f,
                lumaWeight = 0.35f,
                scales = 3
            )
            NoiseReductionFormat.JXL -> FormatNoiseReductionConfig(
                enabled = true,
                method = NoiseReductionMethod.WAVELET_ATROUS,
                strength = 0.22f,
                detailPreservation = 0.78f,
                lumaWeight = 0.30f,
                scales = 3
            )
            NoiseReductionFormat.MCRAW -> FormatNoiseReductionConfig(
                enabled = false,
                method = NoiseReductionMethod.BILATERAL_EDGE,
                strength = 0.20f,
                detailPreservation = 0.85f,
                lumaWeight = 0.30f,
                scales = 2
            )
            NoiseReductionFormat.DNG_SEQUENCE -> FormatNoiseReductionConfig(
                enabled = false,
                method = NoiseReductionMethod.BILATERAL_EDGE,
                strength = 0.20f,
                detailPreservation = 0.85f,
                lumaWeight = 0.30f,
                scales = 2
            )
        }
    }
}

/**
 * Optical lens distortion correction toggles per output format (RAW / JPG / JXL).
 */
data class OpticalDistortionConfig(
    val correctRaw: Boolean = false,
    val correctJpeg: Boolean = true,
    val correctJxl: Boolean = true
)

/**
 * Gradual Radial Border Correction (correção radial gradual de bordas de captura):
 * Smoothly blends optical & tonal border corrections from innerRadius to frame corners.
 */
data class RadialEdgeCorrectionConfig(
    val enabled: Boolean = false,
    val innerRadius: Float = 0.45f,      // 0.15 .. 0.85 (início do gradiente radial)
    val feather: Float = 0.55f,          // 0.10 .. 1.00 (suavidade da transição)
    val exposureVignette: Float = 0.0f,  // -2.0 .. +2.0 EV (exposição / vinheta de borda)
    val contrast: Float = 0.0f,          // -1.0 .. +1.0 (contraste de borda)
    val sharpness: Float = 0.0f,         // -1.0 .. +1.5 (nitidez de borda)
    val lumaNoise: Float = 0.0f,         // 0.0 .. 1.0 (redução de ruído nas bordas)
    val chromaNoise: Float = 0.0f,       // 0.0 .. 1.0 (redução de ruído de cor nas bordas)
    val texture: Float = 0.0f,           // -1.0 .. +1.0 (textura / micro-detalhe nas bordas)
    val clarity: Float = 0.0f,           // -1.0 .. +1.0 (claridade nas bordas)
    val dehaze: Float = 0.0f             // -1.0 .. +1.0 (desembaçar nas bordas)
) {
    val hasActiveAdjustments: Boolean
        get() = enabled && (
            kotlin.math.abs(exposureVignette) > 0.005f ||
                kotlin.math.abs(contrast) > 0.005f ||
                kotlin.math.abs(sharpness) > 0.005f ||
                lumaNoise > 0.005f ||
                chromaNoise > 0.005f ||
                kotlin.math.abs(texture) > 0.005f ||
                kotlin.math.abs(clarity) > 0.005f ||
                kotlin.math.abs(dehaze) > 0.005f
            )
}

/**
 * Highlight Reconstruction for JPG / JXL using Inpaint Opposed (Coloropp)
 * with Highlight Threshold & Highlight Compression controls.
 */
data class PhotoHighlightReconConfig(
    val enabled: Boolean = true,
    val highlightThreshold: Float = 0.88f,   // 0.65 .. 0.99
    val highlightCompression: Float = 0.45f  // 0.00 .. 1.00
)

/**
 * Highlight Reconstruction for Non-RAW Video (DirectLog / Log Video / HDR Video)
 * using real-time GPU Color Propagation.
 */
data class VideoHighlightReconConfig(
    val enabled: Boolean = true,
    val threshold: Float = 0.86f,  // 0.70 .. 0.99
    val strength: Float = 0.65f    // 0.00 .. 1.00
)

/**
 * Root container for all Advanced Imaging & HDR Grading settings persisted in DataStore.
 */
data class AdvancedImagingSettings(
    val hdrGrading: Map<HdrTechnologyType, HdrTechGradingParams> = defaultHdrGradingMap(),
    val noiseReduction: Map<NoiseReductionFormat, FormatNoiseReductionConfig> = defaultNoiseReductionMap(),
    val photoSharpnessLevel: Float = 0.35f, // 0.0 .. 2.0 (JPG / JXL sharpness)
    val opticalDistortion: OpticalDistortionConfig = OpticalDistortionConfig(),
    val radialEdgeCorrection: RadialEdgeCorrectionConfig = RadialEdgeCorrectionConfig(),
    val photoHighlightRecon: PhotoHighlightReconConfig = PhotoHighlightReconConfig(),
    val videoHighlightRecon: VideoHighlightReconConfig = VideoHighlightReconConfig()
) {
    fun gradingFor(tech: HdrTechnologyType): HdrTechGradingParams =
        hdrGrading[tech] ?: HdrTechGradingParams.defaultFor(tech)

    fun gradingFor(std: HdrPhotoStandardizer): HdrTechGradingParams =
        gradingFor(HdrTechnologyType.fromPhotoStandardizer(std))

    fun gradingFor(std: HdrVideoStandard): HdrTechGradingParams =
        gradingFor(HdrTechnologyType.fromVideoStandard(std))

    fun noiseFor(format: NoiseReductionFormat): FormatNoiseReductionConfig =
        noiseReduction[format] ?: FormatNoiseReductionConfig.defaultFor(format)

    fun toJsonString(): String {
        val root = JSONObject()
        val hdrObj = JSONObject()
        HdrTechnologyType.entries.forEach { tech ->
            val g = gradingFor(tech)
            hdrObj.put(
                tech.name,
                JSONObject().apply {
                    put("exposureEv", g.exposureEv.toDouble())
                    put("contrast", g.contrast.toDouble())
                    put("highlights", g.highlights.toDouble())
                    put("shadows", g.shadows.toDouble())
                    put("saturation", g.saturation.toDouble())
                    put("highlightRollOff", g.highlightRollOff.toDouble())
                    put("hdrHeadroomStops", g.hdrHeadroomStops.toDouble())
                    put("curveStrength", g.curveStrength.toDouble())
                }
            )
        }
        root.put("hdrGrading", hdrObj)

        val nrObj = JSONObject()
        NoiseReductionFormat.entries.forEach { fmt ->
            val cfg = noiseFor(fmt)
            nrObj.put(
                fmt.name,
                JSONObject().apply {
                    put("enabled", cfg.enabled)
                    put("method", cfg.method.name)
                    put("strength", cfg.strength.toDouble())
                    put("detailPreservation", cfg.detailPreservation.toDouble())
                    put("lumaWeight", cfg.lumaWeight.toDouble())
                    put("scales", cfg.scales)
                }
            )
        }
        root.put("noiseReduction", nrObj)
        root.put("photoSharpnessLevel", photoSharpnessLevel.toDouble())

        root.put(
            "opticalDistortion",
            JSONObject().apply {
                put("correctRaw", opticalDistortion.correctRaw)
                put("correctJpeg", opticalDistortion.correctJpeg)
                put("correctJxl", opticalDistortion.correctJxl)
            }
        )

        root.put(
            "radialEdgeCorrection",
            JSONObject().apply {
                put("enabled", radialEdgeCorrection.enabled)
                put("innerRadius", radialEdgeCorrection.innerRadius.toDouble())
                put("feather", radialEdgeCorrection.feather.toDouble())
                put("exposureVignette", radialEdgeCorrection.exposureVignette.toDouble())
                put("contrast", radialEdgeCorrection.contrast.toDouble())
                put("sharpness", radialEdgeCorrection.sharpness.toDouble())
                put("lumaNoise", radialEdgeCorrection.lumaNoise.toDouble())
                put("chromaNoise", radialEdgeCorrection.chromaNoise.toDouble())
                put("texture", radialEdgeCorrection.texture.toDouble())
                put("clarity", radialEdgeCorrection.clarity.toDouble())
                put("dehaze", radialEdgeCorrection.dehaze.toDouble())
            }
        )

        root.put(
            "photoHighlightRecon",
            JSONObject().apply {
                put("enabled", photoHighlightRecon.enabled)
                put("highlightThreshold", photoHighlightRecon.highlightThreshold.toDouble())
                put("highlightCompression", photoHighlightRecon.highlightCompression.toDouble())
            }
        )

        root.put(
            "videoHighlightRecon",
            JSONObject().apply {
                put("enabled", videoHighlightRecon.enabled)
                put("threshold", videoHighlightRecon.threshold.toDouble())
                put("strength", videoHighlightRecon.strength.toDouble())
            }
        )
        return root.toString()
    }

    companion object {
        fun defaultHdrGradingMap(): Map<HdrTechnologyType, HdrTechGradingParams> =
            HdrTechnologyType.entries.associateWith { HdrTechGradingParams.defaultFor(it) }

        fun defaultNoiseReductionMap(): Map<NoiseReductionFormat, FormatNoiseReductionConfig> =
            NoiseReductionFormat.entries.associateWith { FormatNoiseReductionConfig.defaultFor(it) }

        fun fromJsonString(json: String?): AdvancedImagingSettings {
            if (json.isNullOrBlank()) return AdvancedImagingSettings()
            return runCatching {
                val root = JSONObject(json)

                val hdrMap = defaultHdrGradingMap().toMutableMap()
                root.optJSONObject("hdrGrading")?.let { hdrObj ->
                    HdrTechnologyType.entries.forEach { tech ->
                        val o = hdrObj.optJSONObject(tech.name) ?: return@forEach
                        val def = HdrTechGradingParams.defaultFor(tech)
                        hdrMap[tech] = HdrTechGradingParams(
                            exposureEv = o.optDouble("exposureEv", def.exposureEv.toDouble()).toFloat().coerceIn(-2f, 2f),
                            contrast = o.optDouble("contrast", def.contrast.toDouble()).toFloat().coerceIn(-1f, 1.5f),
                            highlights = o.optDouble("highlights", def.highlights.toDouble()).toFloat().coerceIn(-1.5f, 1.5f),
                            shadows = o.optDouble("shadows", def.shadows.toDouble()).toFloat().coerceIn(-1.5f, 1.5f),
                            saturation = o.optDouble("saturation", def.saturation.toDouble()).toFloat().coerceIn(-1f, 1.5f),
                            highlightRollOff = o.optDouble("highlightRollOff", def.highlightRollOff.toDouble()).toFloat().coerceIn(0.25f, 2f),
                            hdrHeadroomStops = o.optDouble("hdrHeadroomStops", def.hdrHeadroomStops.toDouble()).toFloat().coerceIn(1f, 4f),
                            curveStrength = o.optDouble("curveStrength", def.curveStrength.toDouble()).toFloat().coerceIn(0f, 1.5f)
                        )
                    }
                }

                val nrMap = defaultNoiseReductionMap().toMutableMap()
                root.optJSONObject("noiseReduction")?.let { nrObj ->
                    NoiseReductionFormat.entries.forEach { fmt ->
                        val o = nrObj.optJSONObject(fmt.name) ?: return@forEach
                        val def = FormatNoiseReductionConfig.defaultFor(fmt)
                        val methodName = o.optString("method", def.method.name)
                        nrMap[fmt] = FormatNoiseReductionConfig(
                            enabled = o.optBoolean("enabled", def.enabled),
                            method = NoiseReductionMethod.entries.firstOrNull { it.name == methodName } ?: def.method,
                            strength = o.optDouble("strength", def.strength.toDouble()).toFloat().coerceIn(0f, 1f),
                            detailPreservation = o.optDouble("detailPreservation", def.detailPreservation.toDouble()).toFloat().coerceIn(0f, 1f),
                            lumaWeight = o.optDouble("lumaWeight", def.lumaWeight.toDouble()).toFloat().coerceIn(0f, 1f),
                            scales = o.optInt("scales", def.scales).coerceIn(1, 5)
                        )
                    }
                }

                val sharpness = root.optDouble("photoSharpnessLevel", 0.35).toFloat().coerceIn(0f, 2f)

                val distObj = root.optJSONObject("opticalDistortion")
                val distortion = OpticalDistortionConfig(
                    correctRaw = distObj?.optBoolean("correctRaw", false) ?: false,
                    correctJpeg = distObj?.optBoolean("correctJpeg", true) ?: true,
                    correctJxl = distObj?.optBoolean("correctJxl", true) ?: true
                )

                val radObj = root.optJSONObject("radialEdgeCorrection")
                val radial = RadialEdgeCorrectionConfig(
                    enabled = radObj?.optBoolean("enabled", false) ?: false,
                    innerRadius = radObj?.optDouble("innerRadius", 0.45)?.toFloat()?.coerceIn(0.15f, 0.85f) ?: 0.45f,
                    feather = radObj?.optDouble("feather", 0.55)?.toFloat()?.coerceIn(0.1f, 1f) ?: 0.55f,
                    exposureVignette = radObj?.optDouble("exposureVignette", 0.0)?.toFloat()?.coerceIn(-2f, 2f) ?: 0f,
                    contrast = radObj?.optDouble("contrast", 0.0)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f,
                    sharpness = radObj?.optDouble("sharpness", 0.0)?.toFloat()?.coerceIn(-1f, 1.5f) ?: 0f,
                    lumaNoise = radObj?.optDouble("lumaNoise", 0.0)?.toFloat()?.coerceIn(0f, 1f) ?: 0f,
                    chromaNoise = radObj?.optDouble("chromaNoise", 0.0)?.toFloat()?.coerceIn(0f, 1f) ?: 0f,
                    texture = radObj?.optDouble("texture", 0.0)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f,
                    clarity = radObj?.optDouble("clarity", 0.0)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f,
                    dehaze = radObj?.optDouble("dehaze", 0.0)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
                )

                val pHlObj = root.optJSONObject("photoHighlightRecon")
                val photoHl = PhotoHighlightReconConfig(
                    enabled = pHlObj?.optBoolean("enabled", true) ?: true,
                    highlightThreshold = pHlObj?.optDouble("highlightThreshold", 0.88)?.toFloat()?.coerceIn(0.65f, 0.99f) ?: 0.88f,
                    highlightCompression = pHlObj?.optDouble("highlightCompression", 0.45)?.toFloat()?.coerceIn(0f, 1f) ?: 0.45f
                )

                val vHlObj = root.optJSONObject("videoHighlightRecon")
                val videoHl = VideoHighlightReconConfig(
                    enabled = vHlObj?.optBoolean("enabled", true) ?: true,
                    threshold = vHlObj?.optDouble("threshold", 0.86)?.toFloat()?.coerceIn(0.70f, 0.99f) ?: 0.86f,
                    strength = vHlObj?.optDouble("strength", 0.65)?.toFloat()?.coerceIn(0f, 1f) ?: 0.65f
                )

                AdvancedImagingSettings(
                    hdrGrading = hdrMap,
                    noiseReduction = nrMap,
                    photoSharpnessLevel = sharpness,
                    opticalDistortion = distortion,
                    radialEdgeCorrection = radial,
                    photoHighlightRecon = photoHl,
                    videoHighlightRecon = videoHl
                )
            }.getOrDefault(AdvancedImagingSettings())
        }
    }
}
