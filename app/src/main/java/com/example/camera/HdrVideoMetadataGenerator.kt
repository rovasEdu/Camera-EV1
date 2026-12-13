package com.example.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.DynamicRangeProfiles
import android.os.Build
import com.example.model.HardwareHdrCapabilities
import com.example.model.HdrVideoStandard
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

data class Hdr10PlusSceneStats(
    val peakLuminanceNits: Int,
    val averageLuminanceNits: Int,
    val p99Nits: Int,
    val seiPayload: ByteArray
)

/**
 * 10-bit HDR Video Pipeline Companion:
 * 1) Probes real Camera2 `DynamicRangeProfiles` hardware capabilities (API 33+):
 *    DOLBY_VISION_10B_HDR_OEM, HDR10_PLUS, HDR10, HLG10.
 * 2) Generates live spec-compliant SMPTE ST 2094-40 (HDR10+) ITU-T T.35 User Data Registered SEI
 *    dynamic metadata packets from real-time luminance histograms for `MediaCodec.PARAMETER_KEY_HDR10_PLUS_INFO`.
 */
object HdrVideoMetadataGenerator {

    /**
     * Probes Android 13+ Camera2 DynamicRangeProfiles supported by the active sensor.
     */
    fun probeHardwareHdrCapabilities(chars: CameraCharacteristics?): HardwareHdrCapabilities {
        if (chars == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return HardwareHdrCapabilities()
        }
        return runCatching {
            val drp = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                ?: return HardwareHdrCapabilities()
            val supported = drp.supportedProfiles
            val hasDvOem = DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM in supported ||
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM_PO in supported ||
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF in supported ||
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF_PO in supported
            val hasHdr10Plus = DynamicRangeProfiles.HDR10_PLUS in supported
            val hasHdr10 = DynamicRangeProfiles.HDR10 in supported
            val hasHlg10 = DynamicRangeProfiles.HLG10 in supported

            val labels = buildList {
                if (hasDvOem) add("Dolby Vision 10b OEM")
                if (hasHdr10Plus) add("HDR10+")
                if (hasHdr10) add("HDR10")
                if (hasHlg10) add("HLG10")
            }
            HardwareHdrCapabilities(
                supportsDolbyVisionOem = hasDvOem,
                supportsHdr10Plus = hasHdr10Plus,
                supportsHdr10 = hasHdr10,
                supportsHlg10 = hasHlg10,
                supportedProfileLabels = labels
            )
        }.getOrDefault(HardwareHdrCapabilities())
    }

    /**
     * Resolves the best Camera2 OutputConfiguration dynamic range profile ID for API 33+,
     * safely returning null when unsupported or STANDARD so session creation never fails.
     */
    fun resolveCamera2DynamicRangeProfile(
        chars: CameraCharacteristics?,
        standard: HdrVideoStandard
    ): Long? {
        if (chars == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return runCatching {
            val supported = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                ?.supportedProfiles ?: return null
            val candidates: List<Long> = when (standard) {
                HdrVideoStandard.HDR10_PLUS_ST2094 -> listOf(
                    DynamicRangeProfiles.HDR10_PLUS,
                    DynamicRangeProfiles.HDR10,
                    DynamicRangeProfiles.HLG10
                )
                HdrVideoStandard.DOLBY_VISION_P84_OEM -> listOf(
                    DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM,
                    DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF,
                    DynamicRangeProfiles.HLG10
                )
                HdrVideoStandard.HLG10, HdrVideoStandard.CUSTOM_FILMIC_HDR -> listOf(
                    DynamicRangeProfiles.HLG10
                )
            }
            candidates.firstOrNull { it in supported }
        }.getOrNull()
    }

    /**
     * Builds a real SMPTE ST 2094-40 (HDR10+) ITU-T T.35 User Data Registered SEI payload from
     * live RGB histograms (48 bins normalized 0..1) for `MediaCodec.PARAMETER_KEY_HDR10_PLUS_INFO`.
     *
     * Header layout (CTA-861 / SMPTE ST 2094-40 Application 4):
     * - itu_t_t35_country_code = 0xB5 (USA)
     * - itu_t_t35_terminal_provider_code = 0x003C (Samsung / HDR10+ LLC)
     * - itu_t_t35_terminal_provider_oriented_code = 0x0001
     * - application_identifier = 0x04
     * - application_version = 0x01
     * - num_windows = 1 (2 bits) + targeted_system_display_maximum_luminance + maxscl + average_maxrgb
     *   + 9 distribution percentiles + Bezier tone-mapping anchors (knee_point + 3 anchors).
     */
    fun buildSmpte2094MetadataFromHistogram(
        rHist: FloatArray,
        gHist: FloatArray,
        bHist: FloatArray,
        sensorHeadroomNits: Int = 1000
    ): Hdr10PlusSceneStats {
        val bins = minOf(rHist.size, gHist.size, bHist.size).coerceAtLeast(1)
        val lumaDist = FloatArray(bins)
        var totalMass = 0f
        var weightedSum = 0f
        var maxRBin = 0
        var maxGBin = 0
        var maxBBin = 0

        for (i in 0 until bins) {
            val r = rHist[i].coerceAtLeast(0f)
            val g = gHist[i].coerceAtLeast(0f)
            val b = bHist[i].coerceAtLeast(0f)
            if (r > 0.01f) maxRBin = i
            if (g > 0.01f) maxGBin = i
            if (b > 0.01f) maxBBin = i
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            lumaDist[i] = l
            totalMass += l
            weightedSum += l * (i.toFloat() / (bins - 1).coerceAtLeast(1))
        }

        val maxScale = sensorHeadroomNits.coerceIn(400, 4000).toFloat()
        val avgNorm = if (totalMass > 0f) (weightedSum / totalMass).coerceIn(0.02f, 0.98f) else 0.18f

        fun percentileNorm(targetFrac: Float): Float {
            if (totalMass <= 0f) return targetFrac
            var acc = 0f
            val goal = totalMass * targetFrac
            for (i in 0 until bins) {
                acc += lumaDist[i]
                if (acc >= goal) return (i.toFloat() / (bins - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
            }
            return 1f
        }

        // Convert normalized display bin to perceptual luminance (nits) using quadratic HDR knee
        fun binToNits(norm: Float): Int {
            val curved = norm * norm * maxScale
            return curved.roundToInt().coerceIn(5, maxScale.toInt())
        }

        val p01 = binToNits(percentileNorm(0.01f))
        val p05 = binToNits(percentileNorm(0.05f))
        val p10 = binToNits(percentileNorm(0.10f))
        val p25 = binToNits(percentileNorm(0.25f))
        val p50 = binToNits(percentileNorm(0.50f))
        val p75 = binToNits(percentileNorm(0.75f))
        val p90 = binToNits(percentileNorm(0.90f))
        val p95 = binToNits(percentileNorm(0.95f))
        val p99 = binToNits(percentileNorm(0.99f))

        val maxSclR = binToNits(maxRBin.toFloat() / (bins - 1).coerceAtLeast(1))
        val maxSclG = binToNits(maxGBin.toFloat() / (bins - 1).coerceAtLeast(1))
        val maxSclB = binToNits(maxBBin.toFloat() / (bins - 1).coerceAtLeast(1))
        val peakNits = maxOf(maxSclR, maxSclG, maxSclB, p99).coerceIn(100, maxScale.toInt())
        val avgNits = binToNits(avgNorm).coerceIn(10, peakNits)

        // SMPTE ST 2094-40 encodes luminance in units of 0.1 cd/m^2 (17-bit unsigned max 100,000 = 10,000 nits)
        fun toSt2094Units(nits: Int): Int = (nits * 10).coerceIn(0, 100_000)

        val bw = BitWriter()
        // ITU-T T.35 fixed header (6 bytes)
        bw.writeBits(0xB5, 8)   // itu_t_t35_country_code (USA)
        bw.writeBits(0x003C, 16) // itu_t_t35_terminal_provider_code (HDR10+ LLC)
        bw.writeBits(0x0001, 16) // itu_t_t35_terminal_provider_oriented_code
        bw.writeBits(0x04, 8)   // application_identifier (ST 2094-40)
        bw.writeBits(0x01, 8)   // application_version = 1

        // Application 4 metadata body
        bw.writeBits(1, 2)      // num_windows = 1
        bw.writeBits(400, 27)   // targeted_system_display_maximum_luminance (400 nits reference display)
        bw.writeBits(0, 1)      // targeted_system_display_actual_peak_luminance_flag = 0

        // maxscl[0..2] (17 bits each)
        bw.writeBits(toSt2094Units(maxSclR), 17)
        bw.writeBits(toSt2094Units(maxSclG), 17)
        bw.writeBits(toSt2094Units(maxSclB), 17)

        // average_maxrgb (17 bits)
        bw.writeBits(toSt2094Units(avgNits), 17)

        // num_distribution_maxrgb_percentiles = 9 (4 bits)
        val percentiles = listOf(
            1 to p01, 5 to p05, 10 to p10, 25 to p25, 50 to p50,
            75 to p75, 90 to p90, 95 to p95, 99 to p99
        )
        bw.writeBits(percentiles.size, 4)
        for ((pct, nits) in percentiles) {
            bw.writeBits(pct, 7)                  // distribution_index (7 bits)
            bw.writeBits(toSt2094Units(nits), 17) // distribution_values (17 bits)
        }

        // fraction_bright_pixels (10 bits, 0..1000)
        val brightFrac = ((p99 - p75).toFloat() / maxScale * 1000f).roundToInt().coerceIn(0, 1000)
        bw.writeBits(brightFrac, 10)
        bw.writeBits(0, 1) // mastering_display_actual_peak_luminance_flag = 0

        // Dynamic Bezier Tone Mapping Curve (tone_mapping_flag = 1)
        bw.writeBits(1, 1)
        val kneeX = (avgNorm * 1400f).roundToInt().coerceIn(200, 1800) // 12-bit [0..4095]
        val kneeY = (avgNorm * 1650f).roundToInt().coerceIn(250, 2200) // 12-bit [0..4095]
        bw.writeBits(kneeX, 12)
        bw.writeBits(kneeY, 12)
        bw.writeBits(3, 4) // num_bezier_curve_anchors = 3
        val anchor1 = (380 + (avgNorm * 220f).roundToInt()).coerceIn(200, 900)
        val anchor2 = (680 + (avgNorm * 180f).roundToInt()).coerceIn(450, 960)
        val anchor3 = (890 + (avgNorm * 90f).roundToInt()).coerceIn(720, 1020)
        bw.writeBits(anchor1, 10)
        bw.writeBits(anchor2, 10)
        bw.writeBits(anchor3, 10)

        bw.writeBits(0, 1) // color_saturation_mapping_flag = 0

        return Hdr10PlusSceneStats(
            peakLuminanceNits = peakNits,
            averageLuminanceNits = avgNits,
            p99Nits = p99,
            seiPayload = bw.toByteArray()
        )
    }

    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var currentByte = 0
        private var bitsInByte = 0

        fun writeBits(value: Int, bitCount: Int) {
            for (i in bitCount - 1 downTo 0) {
                currentByte = (currentByte shl 1) or ((value ushr i) and 1)
                bitsInByte++
                if (bitsInByte == 8) {
                    out.write(currentByte)
                    currentByte = 0
                    bitsInByte = 0
                }
            }
        }

        fun toByteArray(): ByteArray {
            if (bitsInByte > 0) {
                out.write(currentByte shl (8 - bitsInByte))
                currentByte = 0
                bitsInByte = 0
            }
            return out.toByteArray()
        }
    }
}
