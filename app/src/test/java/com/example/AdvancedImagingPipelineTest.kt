package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.camera.AdvancedImagingPipeline
import com.example.model.AdvancedImagingSettings
import com.example.model.FormatNoiseReductionConfig
import com.example.model.HdrPhotoStandardizer
import com.example.model.HdrTechGradingParams
import com.example.model.HdrTechnologyType
import com.example.model.HdrVideoStandard
import com.example.model.NoiseReductionFormat
import com.example.model.NoiseReductionMethod
import com.example.model.OpticalDistortionConfig
import com.example.model.PhotoHighlightReconConfig
import com.example.model.PhotoOutputFormat
import com.example.model.RadialEdgeCorrectionConfig
import com.example.model.VideoHighlightReconConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdvancedImagingPipelineTest {

    @Test
    fun `AdvancedImagingSettings JSON round-trip preserves all 7 HDR techs, all 5 NR formats, distortion, radial border and highlight configs`() {
        val customHdr = HdrTechnologyType.entries.associateWithIndexed()
        val customNr = mapOf(
            NoiseReductionFormat.DNG to FormatNoiseReductionConfig(true, NoiseReductionMethod.WAVELET_ATROUS, 0.42f, 0.78f, 0.35f, 4),
            NoiseReductionFormat.JPEG to FormatNoiseReductionConfig(true, NoiseReductionMethod.BILATERAL_EDGE, 0.55f, 0.60f, 0.50f, 3),
            NoiseReductionFormat.JXL to FormatNoiseReductionConfig(false, NoiseReductionMethod.NON_LOCAL_MEANS, 0.25f, 0.90f, 0.20f, 5),
            NoiseReductionFormat.MCRAW to FormatNoiseReductionConfig(true, NoiseReductionMethod.MEDIAN_CHROMA, 0.30f, 0.85f, 0.40f, 2),
            NoiseReductionFormat.DNG_SEQUENCE to FormatNoiseReductionConfig(true, NoiseReductionMethod.HARDWARE_ISP, 0.15f, 0.70f, 0.65f, 1)
        )
        val original = AdvancedImagingSettings(
            hdrGrading = customHdr,
            noiseReduction = customNr,
            photoSharpnessLevel = 1.25f,
            opticalDistortion = OpticalDistortionConfig(correctRaw = true, correctJpeg = false, correctJxl = true),
            radialEdgeCorrection = RadialEdgeCorrectionConfig(
                enabled = true,
                innerRadius = 0.35f,
                feather = 0.70f,
                exposureVignette = 0.85f,
                contrast = 0.30f,
                sharpness = 0.65f,
                lumaNoise = 0.40f,
                chromaNoise = 0.55f,
                texture = 0.25f,
                clarity = -0.20f,
                dehaze = 0.45f
            ),
            photoHighlightRecon = PhotoHighlightReconConfig(
                enabled = true,
                highlightThreshold = 0.82f,
                highlightCompression = 0.72f
            ),
            videoHighlightRecon = VideoHighlightReconConfig(
                enabled = false,
                threshold = 0.91f,
                strength = 0.48f
            )
        )

        val json = original.toJsonString()
        val restored = AdvancedImagingSettings.fromJsonString(json)

        HdrTechnologyType.entries.forEach { tech ->
            val a = original.gradingFor(tech)
            val b = restored.gradingFor(tech)
            assertEquals(a.exposureEv, b.exposureEv, 0.001f)
            assertEquals(a.contrast, b.contrast, 0.001f)
            assertEquals(a.highlights, b.highlights, 0.001f)
            assertEquals(a.shadows, b.shadows, 0.001f)
            assertEquals(a.saturation, b.saturation, 0.001f)
            assertEquals(a.highlightRollOff, b.highlightRollOff, 0.001f)
            assertEquals(a.hdrHeadroomStops, b.hdrHeadroomStops, 0.001f)
            assertEquals(a.curveStrength, b.curveStrength, 0.001f)
        }

        NoiseReductionFormat.entries.forEach { fmt ->
            val a = original.noiseFor(fmt)
            val b = restored.noiseFor(fmt)
            assertEquals(a.enabled, b.enabled)
            assertEquals(a.method, b.method)
            assertEquals(a.strength, b.strength, 0.001f)
            assertEquals(a.detailPreservation, b.detailPreservation, 0.001f)
            assertEquals(a.lumaWeight, b.lumaWeight, 0.001f)
            assertEquals(a.scales, b.scales)
        }

        assertEquals(1.25f, restored.photoSharpnessLevel, 0.001f)
        assertEquals(original.opticalDistortion, restored.opticalDistortion)
        assertTrue(restored.radialEdgeCorrection.hasActiveAdjustments)
        assertEquals(0.85f, restored.radialEdgeCorrection.exposureVignette, 0.001f)
        assertEquals(0.45f, restored.radialEdgeCorrection.dehaze, 0.001f)
        assertEquals(0.82f, restored.photoHighlightRecon.highlightThreshold, 0.001f)
        assertEquals(0.72f, restored.photoHighlightRecon.highlightCompression, 0.001f)
        assertFalse(restored.videoHighlightRecon.enabled)
        assertEquals(0.91f, restored.videoHighlightRecon.threshold, 0.001f)
        assertEquals(0.48f, restored.videoHighlightRecon.strength, 0.001f)
    }

    @Test
    fun `HdrTechnologyType maps all photo and video standards to distinct defaults`() {
        assertEquals(
            HdrTechnologyType.PHOTO_ULTRA_HDR,
            HdrTechnologyType.fromPhotoStandardizer(HdrPhotoStandardizer.ULTRA_HDR_ISO21496)
        )
        assertEquals(
            HdrTechnologyType.PHOTO_DOLBY_84,
            HdrTechnologyType.fromPhotoStandardizer(HdrPhotoStandardizer.DOLBY_VISION_P84)
        )
        assertEquals(
            HdrTechnologyType.PHOTO_FILMIC_ACES,
            HdrTechnologyType.fromPhotoStandardizer(HdrPhotoStandardizer.CUSTOM_FILMIC_ACES)
        )
        assertEquals(
            HdrTechnologyType.VIDEO_HDR10_PLUS,
            HdrTechnologyType.fromVideoStandard(HdrVideoStandard.HDR10_PLUS_ST2094)
        )
        assertEquals(
            HdrTechnologyType.VIDEO_DOLBY_84,
            HdrTechnologyType.fromVideoStandard(HdrVideoStandard.DOLBY_VISION_P84_OEM)
        )
        assertEquals(
            HdrTechnologyType.VIDEO_HLG10,
            HdrTechnologyType.fromVideoStandard(HdrVideoStandard.HLG10)
        )
        assertEquals(
            HdrTechnologyType.VIDEO_LEITZ_FILMIC,
            HdrTechnologyType.fromVideoStandard(HdrVideoStandard.CUSTOM_FILMIC_HDR)
        )
        assertTrue(HdrTechGradingParams.defaultFor(HdrTechnologyType.PHOTO_DOLBY_84).hdrHeadroomStops >
            HdrTechGradingParams.defaultFor(HdrTechnologyType.PHOTO_FILMIC_ACES).hdrHeadroomStops)
    }

    @Test
    fun `Inpaint Opposed Coloropp reconstructs clipped channels and applies highlight compression`() {
        val w = 16
        val h = 16
        val rgb = FloatArray(w * h * 3)
        // Warm bright reference pixels around edges: R=0.78, G=0.60, B=0.45 (R-G = +0.18)
        for (i in 0 until w * h) {
            rgb[i * 3] = 0.78f
            rgb[i * 3 + 1] = 0.60f
            rgb[i * 3 + 2] = 0.45f
        }
        // Center clipped highlight where Red clipped at 0.99 while Green rose to 0.85, Blue=0.70
        val cx = 8
        val cy = 8
        val cIdx = (cy * w + cx) * 3
        rgb[cIdx] = 0.99f
        rgb[cIdx + 1] = 0.85f
        rgb[cIdx + 2] = 0.70f

        val cfg = PhotoHighlightReconConfig(
            enabled = true,
            highlightThreshold = 0.88f,
            highlightCompression = 0.70f
        )
        AdvancedImagingPipeline.applyInpaintOpposedColoroppLinear(rgb, w, h, cfg)

        // With R reconstructed to G + 0.18 = 1.03 and compressed smoothly into [0.88, 1.0],
        // peak must stay valid <= 1.0, preserve warm tint (R > G > B), and be smoothly compressed below raw 0.99.
        val outR = rgb[cIdx]
        val outG = rgb[cIdx + 1]
        val outB = rgb[cIdx + 2]
        assertTrue(outR in 0.88f..1.0f)
        assertTrue(outR > outG && outG > outB)
        assertTrue(outR < 0.99f)

        // Disabled config must leave pixels untouched
        val copyBefore = rgb.copyOf()
        AdvancedImagingPipeline.applyInpaintOpposedColoroppLinear(rgb, w, h, cfg.copy(enabled = false))
        assertTrue(copyBefore.contentEquals(rgb))
    }

    @Test
    fun `CFA-preserving 16-bit Bayer noise reduction lowers noise variance without cross-channel bleeding`() {
        val w = 32
        val h = 32
        val bayer = ShortArray(w * h)
        // Synthetic RGGB patch: R=4000, Gr=8000, Gb=8000, B=3000 with deterministic zero-mean noise
        for (y in 0 until h) {
            for (x in 0 until w) {
                val base = when {
                    (y and 1) == 0 && (x and 1) == 0 -> 4000
                    (y and 1) == 1 && (x and 1) == 1 -> 3000
                    else -> 8000
                }
                val noise = if (((x / 2 + y / 2) and 1) == 0) 260 else -260
                bayer[y * w + x] = (base + noise).toShort()
            }
        }

        fun redDeviation(arr: ShortArray): Double {
            var acc = 0.0
            var count = 0
            for (y in 4 until h - 4 step 2) {
                for (x in 4 until w - 4 step 2) {
                    acc += abs((arr[y * w + x].toInt() and 0xFFFF) - 4000)
                    count++
                }
            }
            return acc / count
        }

        val beforeDev = redDeviation(bayer)
        val applied = AdvancedImagingPipeline.denoiseBayer16InPlace(
            bayer16 = bayer,
            width = w,
            height = h,
            blackLevel = 1024f,
            whiteLevel = 16383f,
            config = FormatNoiseReductionConfig(
                enabled = true,
                method = NoiseReductionMethod.WAVELET_ATROUS,
                strength = 0.75f,
                detailPreservation = 0.30f,
                lumaWeight = 0.80f,
                scales = 3
            )
        )
        assertTrue(applied)
        val afterDev = redDeviation(bayer)
        assertTrue("Expected Bayer NR to reduce noise ($afterDev < $beforeDev)", afterDev < beforeDev * 0.75)

        // Verify R mean stays near 4000 (no bleed from G=8000!)
        var redSum = 0.0
        var redCount = 0
        for (y in 4 until h - 4 step 2) {
            for (x in 4 until w - 4 step 2) {
                redSum += (bayer[y * w + x].toInt() and 0xFFFF)
                redCount++
            }
        }
        assertEquals(4000.0, redSum / redCount, 120.0)
    }

    @Test
    fun `applyPhotoPostProcessing executes distortion, Coloropp, NR, radial border exposure and sharpness end-to-end`() {
        val src = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(90, 90, 90))
        }
        val settings = AdvancedImagingSettings(
            photoSharpnessLevel = 0.6f,
            opticalDistortion = OpticalDistortionConfig(correctRaw = false, correctJpeg = true, correctJxl = true),
            radialEdgeCorrection = RadialEdgeCorrectionConfig(
                enabled = true,
                innerRadius = 0.30f,
                feather = 0.45f,
                exposureVignette = 1.2f,
                contrast = 0.15f,
                sharpness = 0.35f,
                lumaNoise = 0.25f,
                chromaNoise = 0.25f,
                texture = 0.20f,
                clarity = 0.15f,
                dehaze = 0.20f
            ),
            photoHighlightRecon = PhotoHighlightReconConfig(enabled = true, highlightThreshold = 0.85f, highlightCompression = 0.5f)
        )

        val out = AdvancedImagingPipeline.applyPhotoPostProcessing(
            source = src,
            outputFormat = PhotoOutputFormat.JPEG_444,
            settings = settings,
            focalLengthMm = 14
        )
        assertEquals(64, out.width)
        assertEquals(48, out.height)

        // Positive radial edge exposure (+1.2 EV) must brighten corner relative to center!
        val centerLuma = Color.red(out.getPixel(32, 24))
        val cornerLuma = Color.red(out.getPixel(2, 2))
        assertTrue("Expected radial border boost: corner=$cornerLuma > center=$centerLuma", cornerLuma > centerLuma + 20)

        out.recycle()
        src.recycle()
    }

    private fun List<HdrTechnologyType>.associateWithIndexed(): Map<HdrTechnologyType, HdrTechGradingParams> =
        mapIndexed { idx, tech ->
            tech to HdrTechGradingParams(
                exposureEv = -0.3f + idx * 0.12f,
                contrast = 0.05f + idx * 0.05f,
                highlights = -0.2f + idx * 0.06f,
                shadows = 0.1f + idx * 0.04f,
                saturation = -0.1f + idx * 0.08f,
                highlightRollOff = 0.8f + idx * 0.1f,
                hdrHeadroomStops = 1.5f + idx * 0.25f,
                curveStrength = 0.7f + idx * 0.08f
            )
        }.toMap()
}
