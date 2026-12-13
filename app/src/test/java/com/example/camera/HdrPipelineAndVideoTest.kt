package com.example.camera

import com.example.model.CaptureMode
import com.example.model.HdrPhotoSubMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HdrPipelineAndVideoTest {

    @Test
    fun captureModes_exposeHdrAndHdrVideoWithCorrectFlags() {
        assertTrue(CaptureMode.HDR.isStillPhotoLike)
        assertFalse(CaptureMode.HDR.isVideoMode)
        assertTrue(CaptureMode.HDR_VIDEO.isVideoMode)
        assertFalse(CaptureMode.HDR_VIDEO.isStillPhotoLike)
    }

    @Test
    fun buildCapturePlan_adaptsHeterogeneouslyForLoficVsDcgSensors() {
        val zslLofic = HdrPipelineEngine.buildCapturePlan(HdrPhotoSubMode.HDR_ZSL, hasHardwareLofic = true, isTripodStable = false)
        val zslDcg = HdrPipelineEngine.buildCapturePlan(HdrPhotoSubMode.HDR_ZSL, hasHardwareLofic = false, isTripodStable = false)
        assertTrue("LOFIC ZSL should stay single-exposure base", zslLofic.frames.all { it.evTenths == 0 })
        assertTrue("DCG-only ZSL must include a short highlight guard", zslDcg.frames.any { it.evTenths <= -20 && it.role == HdrFrameRole.SHORT_GUARD })

        val motLofic = HdrPipelineEngine.buildCapturePlan(HdrPhotoSubMode.MOTION_LIGHT, hasHardwareLofic = true, isTripodStable = false)
        val motDcg = HdrPipelineEngine.buildCapturePlan(HdrPhotoSubMode.MOTION_LIGHT, hasHardwareLofic = false, isTripodStable = false)
        assertEquals(1, motLofic.frames.count { it.role == HdrFrameRole.SHORT_GUARD })
        assertEquals(2, motDcg.frames.count { it.role == HdrFrameRole.SHORT_GUARD })

        val nightHand = HdrPipelineEngine.buildCapturePlan(HdrPhotoSubMode.NIGHT_EXTREME, hasHardwareLofic = true, isTripodStable = false)
        val nightTripod = HdrPipelineEngine.buildCapturePlan(HdrPhotoSubMode.NIGHT_EXTREME, hasHardwareLofic = true, isTripodStable = true)
        assertEquals(10, nightHand.frames.size)
        assertEquals(12, nightTripod.frames.size)
        assertTrue(nightTripod.strategySummary.contains("Sigma-Clip"))
    }

    @Test
    fun linearFusion_nightExtremeTripodSigmaClipRejectsHotOutlier() {
        val w = 2
        val h = 2
        val plan = HdrPipelineEngine.buildCapturePlan(HdrPhotoSubMode.NIGHT_EXTREME, hasHardwareLofic = true, isTripodStable = true)
        val frames = plan.frames.mapIndexed { idx, req ->
            val invScale = Math.pow(2.0, req.evTenths / 10.0).toFloat()
            val arr = FloatArray(w * h * 3)
            for (p in 0 until w * h) {
                val baseVal = if (idx == 5 && p == 0) 0.90f else (0.10f * invScale).coerceAtMost(0.92f)
                arr[p * 3] = baseVal
                arr[p * 3 + 1] = baseVal
                arr[p * 3 + 2] = baseVal
            }
            arr
        }

        val master = HdrPipelineEngine.fuseLinearFloatFrames(
            width = w,
            height = h,
            linearFrames = frames,
            requests = plan.frames,
            subMode = HdrPhotoSubMode.NIGHT_EXTREME,
            isTripodMode = true
        )
        // Pixel 0 had a single outlier spike on frame 5; Sigma-Clip should keep result close to 0.10 rather than jumping high
        assertTrue("Sigma-Clip should suppress single-frame spike (got ${master.rgb[0]})", master.rgb[0] < 0.16f)
    }

    @Test
    fun acesAgxFilmicToneMap_rollsOffBrightHighlightsSmoothlyWithoutClippingToZero() {
        val (rLow, gLow, bLow) = HdrPipelineEngine.applyAcesAgxFilmicToneMap(0.18f, 0.18f, 0.18f)
        val (rHigh, gHigh, bHigh) = HdrPipelineEngine.applyAcesAgxFilmicToneMap(6.0f, 1.2f, 0.2f)
        assertTrue(rLow in 0.10f..0.40f)
        assertTrue(rHigh in 0.85f..1.0f)
        // Highlight desaturation pulls green/blue up gently on extreme red luminance (organic filmic roll-off)
        assertTrue("Expected organic highlight desaturation on extreme emissive source", gHigh > gLow && bHigh > 0.25f)
    }

    @Test
    fun smpte2094Metadata_generatesValidItuT35HeaderAndAdaptsToSceneBrightness() {
        val darkR = FloatArray(48) { if (it in 2..8) 1.0f else 0.0f }
        val darkG = FloatArray(48) { if (it in 2..8) 1.0f else 0.0f }
        val darkB = FloatArray(48) { if (it in 2..8) 1.0f else 0.0f }

        val brightR = FloatArray(48) { if (it in 36..47) 1.0f else 0.05f }
        val brightG = FloatArray(48) { if (it in 36..47) 1.0f else 0.05f }
        val brightB = FloatArray(48) { if (it in 36..47) 1.0f else 0.05f }

        val darkStats = HdrVideoMetadataGenerator.buildSmpte2094MetadataFromHistogram(darkR, darkG, darkB, 1600)
        val brightStats = HdrVideoMetadataGenerator.buildSmpte2094MetadataFromHistogram(brightR, brightG, brightB, 1600)

        // Verify ITU-T T.35 + SMPTE ST 2094-40 fixed prefix: B5 00 3C 00 01 04 01
        val sei = brightStats.seiPayload
        assertTrue("SEI packet should contain complete ST 2094-40 body", sei.size >= 40)
        assertEquals(0xB5, sei[0].toInt() and 0xFF)
        assertEquals(0x00, sei[1].toInt() and 0xFF)
        assertEquals(0x3C, sei[2].toInt() and 0xFF)
        assertEquals(0x00, sei[3].toInt() and 0xFF)
        assertEquals(0x01, sei[4].toInt() and 0xFF)
        assertEquals(0x04, sei[5].toInt() and 0xFF)
        assertEquals(0x01, sei[6].toInt() and 0xFF)

        assertTrue(
            "Bright HDR scene peak (${brightStats.peakLuminanceNits} nits) must exceed dark scene peak (${darkStats.peakLuminanceNits} nits)",
            brightStats.peakLuminanceNits > darkStats.peakLuminanceNits * 3
        )
    }
}
