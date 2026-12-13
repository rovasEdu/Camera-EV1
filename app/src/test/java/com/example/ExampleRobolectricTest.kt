package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProfileRepository
import com.example.model.PhotoResolutionFraction
import com.example.model.PixelBinningMode
import com.example.model.RootStatusInfo
import com.example.model.SensorResolutionCalculator
import com.example.model.VideoResolutionPreset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @Test
    fun `read app name and bundled xiaomi 17 ultra profiles with 8k and native MP specs`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("PhotonLeitz", appName)

        val repo = ProfileRepository(context)
        val bundle = repo.loadBundledXiaomi17UltraBundle()
        assertEquals("2512BPNDAI", bundle.deviceModel)
        assertEquals(19, bundle.profiles.size)

        val uw = bundle.profiles.first { it.focalLengthMm == 14 && it.isDcgLofic }
        assertEquals(50, uw.nativeSensorMp)
        assertTrue(uw.supports8k30)

        val main = bundle.profiles.first { it.focalLengthMm == 23 && it.isDcgLofic }
        assertEquals(50, main.nativeSensorMp)
        assertTrue(main.supports8k30)

        val tele = bundle.profiles.first { it.focalLengthMm == 85 && it.vendorOpMode == 36877 }
        assertEquals(200, tele.nativeSensorMp)
        assertTrue(tele.supports8k30)

        val front = bundle.profiles.first { it.isFront && it.isDcgLofic }
        assertEquals(50, front.nativeSensorMp)
        assertFalse(front.supports8k30)

        assertEquals(4, bundle.codecPresets.size)
    }

    @Test
    fun `50MP sensor supports 1x1 1x4 1x8 1x16 binning and routes 25MP 1_2 from nearest higher 1x1`() {
        val binning = SensorResolutionCalculator.buildBinningLevels(
            maxWidth = 8192,
            maxHeight = 6144,
            binnedWidth = 4096,
            binnedHeight = 3072
        )
        assertEquals(listOf(50, 12, 6, 3), binning.map { it.megapixels })

        val options = SensorResolutionCalculator.buildOptionsForSensor(
            maxWidth = 8192,
            maxHeight = 6144,
            binnedWidth = 4096,
            binnedHeight = 3072
        )
        assertEquals(listOf(50, 25, 12, 6, 3), options.map { it.megapixels })

        // 50MP (1/1) -> exact 1x1
        assertTrue(options[0].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X1, options[0].sourceBinningMode)

        // 25MP (1/2) -> does not coincide with binning -> downscale from nearest higher 1x1
        assertFalse(options[1].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X1, options[1].sourceBinningMode)
        assertEquals(8192, options[1].sourceBinningWidth)

        // 12MP (1/4) -> exact 1x4
        assertTrue(options[2].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X4, options[2].sourceBinningMode)

        // 6MP (1/8) -> exact 1x8
        assertTrue(options[3].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X8, options[3].sourceBinningMode)

        // 3MP (1/16) -> exact 1x16
        assertTrue(options[4].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X16, options[4].sourceBinningMode)
    }

    @Test
    fun `200MP sensor routes missing 1x8 binning from nearest higher 1x4 while keeping 1x16 native`() {
        val subsetBinning = setOf(
            PixelBinningMode.BIN_1X1,
            PixelBinningMode.BIN_1X4,
            PixelBinningMode.BIN_1X16
        )
        val options = SensorResolutionCalculator.buildOptionsForSensor(
            maxWidth = 16320,
            maxHeight = 12240,
            binnedWidth = 4080,
            binnedHeight = 3072,
            supportedBinningModes = subsetBinning
        )
        assertEquals(listOf(200, 100, 50, 25, 12), options.map { it.megapixels })

        // 100MP (1/2) -> fractional from nearest higher 1x1
        assertFalse(options[1].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X1, options[1].sourceBinningMode)

        // 50MP (1/4) -> exact 1x4
        assertTrue(options[2].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X4, options[2].sourceBinningMode)

        // 25MP (1/8) without hardware 1x8 -> fractional from nearest higher 1x4 (50MP)
        assertFalse(options[3].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X4, options[3].sourceBinningMode)
        assertEquals(8160, options[3].sourceBinningWidth)

        // 12MP (1/16) -> exact 1x16
        assertTrue(options[4].isExactBinningMatch)
        assertEquals(PixelBinningMode.BIN_1X16, options[4].sourceBinningMode)
    }

    @Test
    fun `hardware ring stays inactive until real physical event arrives and all 6 Pro selectors exist`() {
        val virtualDefault = RootStatusInfo()
        assertFalse(virtualDefault.isPhysicalHardwareRingActive)

        // Daemon listening on event5 without any real event must NOT mark ring physically active
        val listeningOnly = virtualDefault.copy(isRingDaemonActive = true, hasReceivedRealRingEvent = false)
        assertFalse(listeningOnly.isPhysicalHardwareRingActive)

        val realEventActive = listeningOnly.copy(hasReceivedRealRingEvent = true)
        assertTrue(realEventActive.isPhysicalHardwareRingActive)

        val rotaryActive = virtualDefault.copy(isHardwareRotaryDetected = true)
        assertTrue(rotaryActive.isPhysicalHardwareRingActive)

        assertEquals(6, com.example.model.ProManualParameter.entries.size)
        assertEquals(PhotoResolutionFraction.HALF.divisor, 2)
        assertTrue(VideoResolutionPreset.OPEN_GATE_4K.isOpenGate)
        assertEquals(7680, VideoResolutionPreset.UHD_8K_30.targetWidth)
    }

    @Test
    fun `EvdevPacketDecoder avoids static-axis starvation, suppresses paired HI_RES duplicates, and emits +-1 steps`() {
        assertEquals(8, RootStatusInfo().ringSensitivityDivisor)

        val defaultDecoder = com.example.hardware.EvdevPacketDecoder()
        // Requires 8 units for 1 step at default sensitivity divisor 8
        assertEquals(null, defaultDecoder.decode(0x02, 0x08, 4, "/dev/input/event5")?.detectedEvent)
        assertEquals(1, defaultDecoder.decode(0x02, 0x08, 4, "/dev/input/event5")?.detectedEvent?.deltaSteps)

        // Paired REL_WHEEL + REL_WHEEL_HI_RES suppresses legacy REL_WHEEL once HI_RES appears
        val hiResDecoder = com.example.hardware.EvdevPacketDecoder(sensitivityDivisor = 2)
        assertEquals(null, hiResDecoder.decode(0x02, 0x08, 1, "/dev/input/event5")?.detectedEvent)
        assertEquals(null, hiResDecoder.decode(0x02, 0x0b, 120, "/dev/input/event5")?.detectedEvent)
        assertEquals(null, hiResDecoder.decode(0x02, 0x08, 1, "/dev/input/event5")?.detectedEvent)
        assertEquals(1, hiResDecoder.decode(0x02, 0x0b, 120, "/dev/input/event5")?.detectedEvent?.deltaSteps)
        // Competing EV_MSC counter is ignored once EV_REL has emitted real steps
        assertEquals(null, hiResDecoder.decode(0x04, 0x03, -20, "/dev/input/event5")?.detectedEvent)

        // Static status EV_ABS axis 0x00 arriving first must NEVER lock out the real rotating EV_ABS axis 0x08!
        val absDecoder = com.example.hardware.EvdevPacketDecoder(sensitivityDivisor = 2)
        absDecoder.setAbsAxisRange(0x08, 0, 359)
        assertEquals(null, absDecoder.decode(0x03, 0x00, 1, "/dev/input/event5")?.detectedEvent)
        assertEquals(null, absDecoder.decode(0x03, 0x08, 358, "/dev/input/event5")?.detectedEvent)
        assertEquals(1, absDecoder.decode(0x03, 0x08, 2, "/dev/input/event5")?.detectedEvent?.deltaSteps)
        // Secondary EV_ABS axis 0x09 is suppressed while active rotating axis 0x08 is moving
        assertEquals(null, absDecoder.decode(0x03, 0x09, 100, "/dev/input/event5")?.detectedEvent)
        assertEquals(null, absDecoder.decode(0x03, 0x09, 90, "/dev/input/event5")?.detectedEvent)
    }

    @Test
    fun `ring preferences persist last selected mode and EV uses 0_2 steps from -4 to +4`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProfileRepository(context)
        repo.saveCoreSelections(
            profileId = "test_23mm",
            captureMode = com.example.model.CaptureMode.RAW_PHOTO,
            ringMode = com.example.model.RingControlMode.EV,
            rawBitDepth = com.example.model.RawBitDepth.BIT_14,
            rawContainer = com.example.model.RawVideoContainer.MCRAW,
            logBitDepth = 10,
            logCurve = com.example.model.LogTransferCurve.APPLE_LOG,
            videoPreset = VideoResolutionPreset.OPEN_GATE_4K,
            photoFraction = PhotoResolutionFraction.QUARTER,
            macroEnabled = false,
            ringDevicePath = "/dev/input/event5",
            ringSensitivityDivisor = 8,
            physicalRingConfirmed = true,
            timelapseIntervalSec = 5f,
            timelapseMins = 10,
            overlays = com.example.model.OverlayPreferences()
        )
        val restored = repo.loadSavedPreferences()
        assertEquals(com.example.model.RingControlMode.EV, restored.lastRingMode)
        assertEquals("/dev/input/event5", restored.selectedRingDevicePath)
        assertEquals(8, restored.ringSensitivityDivisor)
        assertTrue(restored.physicalRingConfirmed)

        // Verify numeric EV ordering: 0 to -4 going left, 0 to +4 going right in 0.2 EV steps
        val evTenths = (-40..40 step 2).toList()
        assertEquals(41, evTenths.size)
        assertEquals(-40, evTenths.first())
        assertEquals(0, evTenths[20])
        assertEquals(40, evTenths.last())
        assertEquals(-0.2f, evTenths[19] / 10f, 0.001f)
        assertEquals(0.2f, evTenths[21] / 10f, 0.001f)
    }

    @Test
    fun `AspectRatioHelper enforces Open Gate on RAW Photo and computes accurate Photo and Video formats`() {
        val native43 = com.example.model.AspectRatioHelper.computeNativeSensorAspect(4096, 3072)
        assertEquals(4f / 3f, native43, 0.01f)
        assertEquals("4:3", com.example.model.AspectRatioHelper.formatSensorRatioLabel(native43))

        // RAW_PHOTO always displays full Open Gate sensor ratio regardless of photoAspect selection
        val rawLandscape = com.example.model.AspectRatioHelper.resolvePreviewAspectForUi(
            captureMode = com.example.model.CaptureMode.RAW_PHOTO,
            photoAspect = com.example.model.PhotoAspectRatio.RATIO_16_9,
            videoAspect = com.example.model.VideoAspectRatio.SCOPE_2_39,
            nativeSensorAspect = native43,
            isLandscapeUi = true
        )
        assertEquals(4f / 3f, rawLandscape, 0.01f)

        val rawPortrait = com.example.model.AspectRatioHelper.resolvePreviewAspectForUi(
            captureMode = com.example.model.CaptureMode.RAW_PHOTO,
            photoAspect = com.example.model.PhotoAspectRatio.RATIO_16_9,
            videoAspect = com.example.model.VideoAspectRatio.SCOPE_2_39,
            nativeSensorAspect = native43,
            isLandscapeUi = false
        )
        assertEquals(3f / 4f, rawPortrait, 0.01f)

        // PHOTO respects chosen PhotoAspectRatio (e.g. 3:2 Leica)
        val photo32 = com.example.model.AspectRatioHelper.resolvePreviewAspectForUi(
            captureMode = com.example.model.CaptureMode.PHOTO,
            photoAspect = com.example.model.PhotoAspectRatio.RATIO_3_2,
            videoAspect = com.example.model.VideoAspectRatio.OPEN_GATE,
            nativeSensorAspect = native43,
            isLandscapeUi = true
        )
        assertEquals(1.5f, photo32, 0.01f)

        // Video Scope 2.39:1 computes 16-aligned anamorphic dimensions
        val (scopeW, scopeH) = com.example.model.AspectRatioHelper.computeVideoDimensions(
            preset = VideoResolutionPreset.UHD_4K_16_9,
            videoAspect = com.example.model.VideoAspectRatio.SCOPE_2_39,
            nativeSensorAspect = native43
        )
        assertEquals(0, scopeW % 16)
        assertEquals(0, scopeH % 16)
        assertEquals(2.39f, scopeW.toFloat() / scopeH.toFloat(), 0.04f)

        // Vertical 9:16 locks to vertical ratio even in landscape UI
        val vertPreview = com.example.model.AspectRatioHelper.resolvePreviewAspectForUi(
            captureMode = com.example.model.CaptureMode.DIRECT_LOG,
            photoAspect = com.example.model.PhotoAspectRatio.SENSOR_OPEN_GATE,
            videoAspect = com.example.model.VideoAspectRatio.VERTICAL_9_16,
            nativeSensorAspect = native43,
            isLandscapeUi = true
        )
        assertEquals(9f / 16f, vertPreview, 0.01f)
    }

    @Test
    fun `ComputationalPhotoProcessor runs NPF rule, aspect crop, MFNR, HDR, Dual-Layer Astro, and Long Exposure modes`() {
        // NPF rule: wider focal length permits longer sharp star exposure than telephoto
        val npf14 = com.example.camera.ComputationalPhotoProcessor.computeNpfMaxShutterSec(14)
        val npf23 = com.example.camera.ComputationalPhotoProcessor.computeNpfMaxShutterSec(23)
        val npf85 = com.example.camera.ComputationalPhotoProcessor.computeNpfMaxShutterSec(85)
        assertTrue(npf14 > npf23 && npf23 > npf85)

        // Synthetic 160x120 (4:3) test bitmaps
        val bmpDark = android.graphics.Bitmap.createBitmap(160, 120, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(24, 28, 42))
            setPixel(80, 25, android.graphics.Color.rgb(255, 255, 255)) // Star in sky
        }
        val bmpMid = android.graphics.Bitmap.createBitmap(160, 120, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(90, 95, 110))
            setPixel(80, 25, android.graphics.Color.rgb(255, 255, 255))
        }
        val bmpBright = android.graphics.Bitmap.createBitmap(160, 120, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(190, 185, 175))
        }

        // Aspect crop 4:3 -> 16:9
        val cropped169 = com.example.camera.ComputationalPhotoProcessor.cropBitmapToAspectRatio(bmpMid, 16f / 9f)
        assertEquals(160, cropped169.width)
        assertEquals(90, cropped169.height)

        // MFNR / Low Light Night fusion
        val nightOut = com.example.camera.ComputationalPhotoProcessor.fuseMultiFrameDenoise(
            listOf(bmpDark, bmpMid),
            isLowLightNight = true
        )
        assertEquals(160, nightOut.width)
        assertEquals(120, nightOut.height)

        // HDR / UltraHDR / Dolby fusion
        val hdrOut = com.example.camera.ComputationalPhotoProcessor.fuseHdrAndUltraHdr(
            listOf(bmpDark, bmpMid, bmpBright),
            com.example.model.HdrCaptureMode.ULTRA_HDR
        )
        assertEquals(160, hdrOut.width)
        assertEquals(120, hdrOut.height)

        // Dual-Layer Astrophotography (star-tracked sky + bright foreground blend)
        val astroOut = com.example.camera.ComputationalPhotoProcessor.processDualLayerAstro(
            skyFrames = listOf(bmpDark, bmpDark),
            foregroundFrames = listOf(bmpBright)
        )
        assertEquals(160, astroOut.width)
        assertEquals(120, astroOut.height)

        // All 4 Long Exposure accumulator modes produce valid composites
        for (mode in com.example.model.LongExposureMode.entries) {
            val acc = com.example.camera.ComputationalPhotoProcessor.LongExposureAccumulator(mode)
            assertEquals(1, acc.addFrame(bmpDark))
            assertEquals(2, acc.addFrame(bmpBright))
            val out = acc.buildFinalBitmap()
            assertTrue(out != null && out.width == 160 && out.height == 120)
            out?.recycle()
        }

        cropped169.recycle()
        nightOut.recycle()
        hdrOut.recycle()
        astroOut.recycle()
        bmpDark.recycle()
        bmpMid.recycle()
        bmpBright.recycle()
    }

    @Test
    fun `PanoramaStitcherEngine supports omnidirectional triggers and rectilinear, 180, and 360 projections`() {
        val tileA = android.graphics.Bitmap.createBitmap(120, 90, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(60, 120, 180))
        }
        val tileB = android.graphics.Bitmap.createBitmap(120, 90, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(90, 140, 190))
        }

        for (proj in com.example.model.PanoramaProjection.entries) {
            val engine = com.example.camera.PanoramaStitcherEngine()
            engine.startSession(proj, focalLengthMmEq = 23, startYawDeg = 0f, startPitchDeg = 0f)
            assertTrue(engine.shouldCaptureTile(0f, 0f))
            engine.addTile(tileA, 0f, 0f, 0f)
            // Small movement should not duplicate tile
            assertFalse(engine.shouldCaptureTile(3f, 2f))
            // Diagonal / upward / leftward movement beyond stepAngleDeg MUST trigger capture
            assertTrue(engine.shouldCaptureTile(-25f, 18f))
            engine.addTile(tileB, -25f, 18f, 0f)
            assertEquals(2, engine.tileCount())

            val stitched = engine.stitchFinalBitmap()
            assertTrue(stitched != null && stitched.width > 100 && stitched.height > 80)
            stitched?.recycle()
            engine.clear()
        }

        tileA.recycle()
        tileB.recycle()
    }

    @Test
    fun `DngMetadataPatcher updates WhiteLevel and BlackLevel in both Little-Endian and Big-Endian SubIFDs`() {
        fun buildSyntheticDng(order: java.nio.ByteOrder): ByteArray {
            val buf = java.nio.ByteBuffer.allocate(256).order(order)
            // TIFF header
            if (order == java.nio.ByteOrder.LITTLE_ENDIAN) {
                buf.put('I'.code.toByte()).put('I'.code.toByte())
            } else {
                buf.put('M'.code.toByte()).put('M'.code.toByte())
            }
            buf.putShort(42)
            buf.putInt(8) // IFD0 at offset 8

            // IFD0 at 8: 1 entry (SubIFDs = 0x014A, LONG, count=1, value=32) + nextIFD=0
            buf.position(8)
            buf.putShort(1)
            buf.putShort(0x014A.toShort())
            buf.putShort(4) // LONG
            buf.putInt(1)
            buf.putInt(32) // SubIFD offset = 32
            buf.putInt(0)  // nextIFD = 0

            // SubIFD at 32: 2 entries -> BlackLevel (0xC61A, RATIONAL[4] @ offset 100), WhiteLevel (0xC61D, LONG[1] inline = 1023)
            buf.position(32)
            buf.putShort(2)
            // Entry 0: BlackLevel (0xC61A)
            buf.putShort(0xC61A.toShort())
            buf.putShort(5) // RATIONAL
            buf.putInt(4)
            buf.putInt(100) // offset to 4 rationals (32 bytes)
            // Entry 1: WhiteLevel (0xC61D)
            buf.putShort(0xC61D.toShort())
            buf.putShort(4) // LONG
            buf.putInt(1)
            buf.putInt(1023) // Stale 10-bit white level written by HAL
            buf.putInt(0) // nextIFD = 0

            // Initial BlackLevel RATIONAL[4] at 100 = 64/1
            buf.position(100)
            repeat(4) {
                buf.putInt(64)
                buf.putInt(1)
            }
            // Sentinel pixel payload at 200 (must stay untouched!)
            buf.position(200)
            buf.putInt(0x12345678)
            return buf.array()
        }

        for (order in listOf(java.nio.ByteOrder.LITTLE_ENDIAN, java.nio.ByteOrder.BIG_ENDIAN)) {
            val bytes = buildSyntheticDng(order)
            val stats = com.example.camera.DngMetadataPatcher.patchDngBytes(
                data = bytes,
                blackLevels = floatArrayOf(1025.5f, 1025.0f, 1025.0f, 1025.5f),
                whiteLevel = 16383
            )
            assertTrue(stats.patched)
            assertEquals(1, stats.whiteLevelTagsPatched)
            assertEquals(1, stats.blackLevelTagsPatched)

            val check = java.nio.ByteBuffer.wrap(bytes).order(order)
            // WhiteLevel inline field in SubIFD entry 1: offset 32 + 2 + 12 + 8 = 54
            assertEquals(16383, check.getInt(54))
            // BlackLevel RATIONAL[0] at 100: 102550 / 100 = 1025.5
            assertEquals(102550, check.getInt(100))
            assertEquals(100, check.getInt(104))
            // BlackLevel RATIONAL[1] at 108: 102500 / 100 = 1025.0
            assertEquals(102500, check.getInt(108))
            assertEquals(100, check.getInt(112))
            // Sentinel pixel data at 200 completely untouched
            assertEquals(0x12345678, check.getInt(200))
        }
    }

    @Test
    fun `RawVideoRecorder packBayerBits preserves LSB-aligned 14b 12b 10b dynamic range without MSB loss or wraparound`() {
        assertEquals(14, com.example.camera.RawVideoRecorder.resolveSourceEffectiveBits(16383f))
        assertEquals(12, com.example.camera.RawVideoRecorder.resolveSourceEffectiveBits(4095f))
        assertEquals(10, com.example.camera.RawVideoRecorder.resolveSourceEffectiveBits(1023f))

        fun encodeU16Le(values: IntArray): ByteArray {
            val bb = java.nio.ByteBuffer.allocate(values.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            values.forEach { bb.putShort(it.toShort()) }
            return bb.array()
        }

        // 14-bit LSB source with one out-of-range pixel (20000) to verify clamping instead of wraparound
        val src14 = encodeU16Le(intArrayOf(1024, 8192, 16383, 20000))

        // BIT_16: lossless pass-through
        val out16 = com.example.camera.RawVideoRecorder.packBayerBits(src14, com.example.model.RawBitDepth.BIT_16, 14)
        assertTrue(src14.contentEquals(out16))

        // BIT_14: 4 pixels -> 7 bytes, clamped to 16383 (0x3FFF), no wraparound!
        val out14 = com.example.camera.RawVideoRecorder.packBayerBits(src14, com.example.model.RawBitDepth.BIT_14, 14)
        assertEquals(7, out14.size)
        var packed56 = 0L
        for (b in 0..6) packed56 = packed56 or ((out14[b].toLong() and 0xFFL) shl (b * 8))
        assertEquals(1024, (packed56 and 0x3FFFL).toInt())
        assertEquals(8192, ((packed56 shr 14) and 0x3FFFL).toInt())
        assertEquals(16383, ((packed56 shr 28) and 0x3FFFL).toInt())
        assertEquals(16383, ((packed56 shr 42) and 0x3FFFL).toInt())

        // BIT_12 from 14-bit LSB: shiftDown = 2 (16383 >> 2 = 4095, 8192 >> 2 = 2048)
        val out12From14 = com.example.camera.RawVideoRecorder.packBayerBits(src14, com.example.model.RawBitDepth.BIT_12, 14)
        assertEquals(6, out12From14.size)
        val p0 = (out12From14[0].toInt() and 0xFF) or ((out12From14[1].toInt() and 0x0F) shl 8)
        val p1 = ((out12From14[1].toInt() and 0xF0) shr 4) or ((out12From14[2].toInt() and 0xFF) shl 4)
        assertEquals(256, p0)  // 1024 >> 2
        assertEquals(2048, p1) // 8192 >> 2

        // BIT_12 from 12-bit LSB (UW 14mm DSG): shiftDown = 0 (preserves full 4092!)
        val src12 = encodeU16Le(intArrayOf(256, 4092, 1024, 3800))
        val out12From12 = com.example.camera.RawVideoRecorder.packBayerBits(src12, com.example.model.RawBitDepth.BIT_12, 12)
        val u0 = (out12From12[0].toInt() and 0xFF) or ((out12From12[1].toInt() and 0x0F) shl 8)
        val u1 = ((out12From12[1].toInt() and 0xF0) shr 4) or ((out12From12[2].toInt() and 0xFF) shl 4)
        assertEquals(256, u0)
        assertEquals(4092, u1)

        // BIT_10 from 10-bit LSB: shiftDown = 0 (preserves full 900 without old >>6 crushing to 14!)
        val src10 = encodeU16Le(intArrayOf(64, 512, 900, 1023))
        val out10 = com.example.camera.RawVideoRecorder.packBayerBits(src10, com.example.model.RawBitDepth.BIT_10, 10)
        assertEquals(5, out10.size)
        val lsb = out10[4].toInt() and 0xFF
        val q0 = ((out10[0].toInt() and 0xFF) shl 2) or (lsb and 0x3)
        val q1 = ((out10[1].toInt() and 0xFF) shl 2) or ((lsb shr 2) and 0x3)
        val q2 = ((out10[2].toInt() and 0xFF) shl 2) or ((lsb shr 4) and 0x3)
        val q3 = ((out10[3].toInt() and 0xFF) shl 2) or ((lsb shr 6) and 0x3)
        assertEquals(64, q0)
        assertEquals(512, q1)
        assertEquals(900, q2)
        assertEquals(1023, q3)
    }

    @Test
    fun `VendorTagInjector strips current_mode for JPEG computational modes while preserving zoomRatio`() {
        val tags = listOf(
            com.example.model.VendorTagOverride("org.codeaurora.qcamera3.sensor_meta_data.current_mode", "4", "i32[]"),
            com.example.model.VendorTagOverride("android.control.zoomRatio", "3.2", "float[]")
        )
        val rawFiltered = com.example.camera.VendorTagInjector.filterTagsForMode(tags, allowSensorModeTags = true)
        assertEquals(2, rawFiltered.size)

        val jpegFiltered = com.example.camera.VendorTagInjector.filterTagsForMode(tags, allowSensorModeTags = false)
        assertEquals(1, jpegFiltered.size)
        assertEquals("android.control.zoomRatio", jpegFiltered.first().keyName)
    }

    @Test
    fun `RootShellManager detects su binary, executes root and batch commands, and enforces sysfs and prop validation`() = runTest {
        // 1. Validate path/property sanitization & POSIX quoting
        assertTrue(com.example.hardware.RootShellManager.isValidHardwareNodePath("/sys/class/input/event5/device/enable"))
        assertTrue(com.example.hardware.RootShellManager.isValidHardwareNodePath("/dev/input/event5"))
        assertFalse(com.example.hardware.RootShellManager.isValidHardwareNodePath("/sys/class/../../etc/passwd"))
        assertFalse(com.example.hardware.RootShellManager.isValidHardwareNodePath("/sys/class/input;rm -rf /"))
        assertTrue(com.example.hardware.RootShellManager.isValidPropertyKey("vendor.camera.aux.packagelist"))
        assertFalse(com.example.hardware.RootShellManager.isValidPropertyKey("bad key;id"))
        assertEquals("'a'\\''b'", com.example.hardware.RootShellManager.shellQuote("a'b"))

        // 2. Create a temporary fake executable `su` script delegating to /bin/sh for real Process execution
        val tmpDir = java.nio.file.Files.createTempDirectory("root_shell_test").toFile()
        val fakeSu = java.io.File(tmpDir, "su").apply {
            writeText(
                """
                #!/bin/sh
                if [ "$1" = "-v" ]; then
                  echo "28.1:MAGISKSU"
                  exit 0
                fi
                if [ "$1" = "-c" ]; then
                  shift
                  if [ "$1" = "id" ]; then
                    echo "uid=0(root) gid=0(root)"
                    exit 0
                  fi
                  exec /bin/sh -c "$1"
                fi
                exec /bin/sh
                """.trimIndent() + "\n"
            )
            setExecutable(true)
        }

        try {
            val manager = com.example.hardware.RootShellManager(
                extraSuSearchPaths = listOf(fakeSu.absolutePath),
                systemPathProvider = { tmpDir.absolutePath }
            )

            assertTrue(manager.isSuBinaryPresent(forceRefresh = true))
            assertEquals(fakeSu.absolutePath, manager.findSuBinaryPath())
            assertTrue(manager.isRootGranted())
            assertEquals("28.1:MAGISKSU", manager.getSuVersion())

            val singleRes = manager.executeRoot("echo photon_dcg_ok")
            assertTrue(singleRes.isSuccess)
            assertEquals("photon_dcg_ok", singleRes.stdout.trim())
            assertEquals(fakeSu.absolutePath, singleRes.suBinaryPath)

            val batchRes = manager.executeRootBatch(listOf("echo line_one", "echo line_two"))
            assertTrue(batchRes.isSuccess)
            assertTrue(batchRes.stdout.contains("line_one"))
            assertTrue(batchRes.stdout.contains("line_two"))

            // Invalid sysfs write must be blocked before invoking shell
            val blockedWrite = manager.writeSysfsNode("/etc/passwd", "1")
            assertFalse(blockedWrite.isSuccess)

            // Invalid prop key must be blocked before invoking shell
            val blockedProp = manager.setSystemProperty("invalid key!", "1")
            assertFalse(blockedProp.isSuccess)

            // Persistent streaming root process helper
            val streamProc = manager.startRootProcess("printf 'evdev_ok'")
            assertTrue(streamProc != null)
            val streamText = streamProc!!.inputStream.bufferedReader().use { it.readText() }
            streamProc.waitFor()
            assertEquals("evdev_ok", streamText)

            // Verify missing `su` returns false and fails gracefully without throwing
            val noRootManager = com.example.hardware.RootShellManager(
                extraSuSearchPaths = emptyList(),
                includeStandardSuPaths = false,
                enableShellFallbackLookup = false,
                systemPathProvider = { "" }
            )
            assertFalse(noRootManager.isSuBinaryPresent(forceRefresh = true))
            assertFalse(noRootManager.isRootGranted())
            val noSuRes = noRootManager.executeRoot("id")
            assertFalse(noSuRes.isSuccess)
            assertEquals(null, noSuRes.suBinaryPath)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `CommandExecutor inspects camera sysfs trees, executes chains, parses sensor parameters, and handles errors`() = runTest {
        val tmpDir = java.nio.file.Files.createTempDirectory("cmd_executor_test").toFile()
        val fakeCameraSysfs = java.io.File(tmpDir, "sys_class_camera").apply { mkdirs() }
        val rearDir = java.io.File(fakeCameraSysfs, "rear").apply { mkdirs() }

        java.io.File(rearDir, "rear_caminfo").writeText("ISP=QCOM;SENSOR=OV50X;DCG=1;LOFIC=1\n")
        java.io.File(rearDir, "rear_cal_info").writeText("white_level: 16383\nblack_level: 1024\n")
        java.io.File(fakeCameraSysfs, "dcg_enable").writeText("1\n")

        val fakeSu = java.io.File(tmpDir, "su").apply {
            writeText(
                """
                #!/bin/sh
                if [ "$1" = "-c" ]; then
                  shift
                  exec /bin/sh -c "$1"
                fi
                exec /bin/sh
                """.trimIndent() + "\n"
            )
            setExecutable(true)
        }

        try {
            val testManager = com.example.hardware.RootShellManager(
                extraSuSearchPaths = listOf(fakeSu.absolutePath),
                includeStandardSuPaths = false,
                enableShellFallbackLookup = false,
                systemPathProvider = { tmpDir.absolutePath }
            )
            com.example.hardware.CommandExecutor.configure(
                manager = testManager,
                allowedPrefixes = setOf("/sys/", "/proc/", fakeCameraSysfs.absolutePath)
            )

            // 1. Inspect synthetic /sys/class/camera tree
            val sysfsOutcome = com.example.hardware.CommandExecutor.inspectCameraSysfs(
                basePath = fakeCameraSysfs.absolutePath,
                maxDepth = 3
            )
            assertTrue(sysfsOutcome is com.example.hardware.ExecutionOutcome.Success)
            val report = (sysfsOutcome as com.example.hardware.ExecutionOutcome.Success).data
            assertEquals(3, report.entries.size)
            assertEquals("OV50X", report.sensorParameters["rear_caminfo.SENSOR"])
            assertEquals("1", report.sensorParameters["rear_caminfo.LOFIC"])
            assertEquals("16383", report.sensorParameters["rear_cal_info.white_level"])
            assertEquals("1", report.sensorParameters["dcg_enable"])
            assertTrue(report.detectedSensors.contains("OV50X"))

            // 2. Read explicit sensor nodes including a missing node (reported as warning)
            val missingNode = java.io.File(fakeCameraSysfs, "missing_node").absolutePath
            val readOutcome = com.example.hardware.CommandExecutor.readCameraSensorParameters(
                listOf(
                    java.io.File(fakeCameraSysfs, "dcg_enable").absolutePath,
                    missingNode
                )
            )
            assertTrue(readOutcome is com.example.hardware.ExecutionOutcome.Success)
            val readSuccess = readOutcome as com.example.hardware.ExecutionOutcome.Success
            assertEquals("1", readSuccess.data[java.io.File(fakeCameraSysfs, "dcg_enable").absolutePath])
            assertEquals(1, readSuccess.warnings.size)

            // 3. Multi-step chain with optional failure continues and succeeds with warning
            val okChain = com.example.hardware.CommandExecutor.executeChain(
                listOf(
                    com.example.hardware.ChainStep("step_ok", "echo hello_sensor", required = true),
                    com.example.hardware.ChainStep("step_opt_fail", "exit 1", required = false),
                    com.example.hardware.ChainStep("step_final", "echo done_sensor", required = true)
                )
            )
            assertTrue(okChain is com.example.hardware.ExecutionOutcome.Success)
            val okChainData = okChain as com.example.hardware.ExecutionOutcome.Success
            assertEquals(3, okChainData.data.steps.size)
            assertTrue(okChainData.data.allRequiredSucceeded)
            assertEquals(1, okChainData.warnings.size)

            // 4. Required failure aborts chain cleanly
            val failChain = com.example.hardware.CommandExecutor.executeChain(
                listOf(
                    com.example.hardware.ChainStep("req_fail", "echo bad >&2; exit 42", required = true),
                    com.example.hardware.ChainStep("never_runs", "echo should_not_run", required = true)
                )
            )
            assertTrue(failChain is com.example.hardware.ExecutionOutcome.Failure)
            val failData = failChain as com.example.hardware.ExecutionOutcome.Failure
            assertEquals(com.example.hardware.ExecutionErrorReason.COMMAND_FAILED, failData.reason)
            assertEquals(42, failData.exitCode)

            // 5. Reject path traversal & disallowed paths
            val blocked = com.example.hardware.CommandExecutor.inspectCameraSysfs("/etc/passwd")
            assertTrue(blocked is com.example.hardware.ExecutionOutcome.Failure)
            assertEquals(
                com.example.hardware.ExecutionErrorReason.INVALID_INPUT,
                (blocked as com.example.hardware.ExecutionOutcome.Failure).reason
            )

            // 6. Missing `su` binary reports SU_BINARY_MISSING cleanly
            val noRootManager = com.example.hardware.RootShellManager(
                extraSuSearchPaths = emptyList(),
                includeStandardSuPaths = false,
                enableShellFallbackLookup = false,
                systemPathProvider = { "" }
            )
            com.example.hardware.CommandExecutor.configure(noRootManager)
            val noSuOutcome = com.example.hardware.CommandExecutor.inspectCameraSysfs()
            assertTrue(noSuOutcome is com.example.hardware.ExecutionOutcome.Failure)
            assertEquals(
                com.example.hardware.ExecutionErrorReason.SU_BINARY_MISSING,
                (noSuOutcome as com.example.hardware.ExecutionOutcome.Failure).reason
            )
        } finally {
            com.example.hardware.CommandExecutor.reset()
            tmpDir.deleteRecursively()
        }
    }
}


