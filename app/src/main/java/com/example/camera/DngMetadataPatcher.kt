package com.example.camera

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.media.Image
import android.util.Log
import com.example.model.FormatNoiseReductionConfig
import com.example.model.LensProfile
import com.example.model.NoiseReductionMethod
import com.example.model.PhotoHighlightReconConfig
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * In-place TIFF/DNG metadata patcher for Xiaomi 17 Ultra / CamX LOFIC+DCG/DSG/DAG sensors.
 *
 * Verified on Xiaomi 17 Ultra (25128PNA1C / nezha, Android 16):
 * When `org.codeaurora.qcamera3.sensor_meta_data.current_mode` activates 14-bit DCG+LOFIC
 * (Main 23mm M4, Tele 75mm M6, Front DAG M3) or 12-bit DSG (UW 14mm M3), CamX delivers genuine
 * 14-bit (0..16383) / 12-bit (0..4095) LSB-aligned pixels in `ImageFormat.RAW_SENSOR` while
 * still reporting `SENSOR_INFO_WHITE_LEVEL = 1023` (10-bit). Android's `DngCreator` writes that
 * stale `WhiteLevel = 1023` into the DNG IFD/SubIFD (below `BlackLevel = 1025`!), causing RAW
 * editors to render the entire image clipped white.
 *
 * This patcher walks IFD0, next-IFD chains, and SubIFDs (`0x014A`) in both Little-Endian (`II`)
 * and Big-Endian (`MM`) TIFF/DNG containers and updates `BlackLevel` (`0xC61A`) and `WhiteLevel`
 * (`0xC61D`) in-place without re-encoding or disturbing pixel buffers.
 */
object DngMetadataPatcher {

    private const val TAG = "DngMetadataPatcher"

    private const val TAG_SUB_IFDS = 0x014A
    private const val TAG_BLACK_LEVEL = 0xC61A
    private const val TAG_WHITE_LEVEL = 0xC61D

    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5

    data class PatchStats(
        val patched: Boolean,
        val whiteLevelTagsPatched: Int,
        val blackLevelTagsPatched: Int,
        val appliedBlackLevels: FloatArray,
        val appliedWhiteLevel: Int
    )

    /**
     * Determines whether a profile needs DNG BlackLevel/WhiteLevel patching and resolves the
     * exact target levels (preferring live per-frame `SENSOR_DYNAMIC_BLACK_LEVEL` when it matches
     * the DCG bit depth, and always overriding `WhiteLevel` from the profile's customWhiteLevel).
     */
    fun resolveTargetLevels(
        profile: LensProfile?,
        captureResult: CaptureResult?
    ): Pair<FloatArray, Int>? {
        if (profile == null) return null
        val customWhite = profile.blackWhiteLevels.customWhiteLevel.roundToInt()
        if (!profile.isDcgLofic && customWhite <= 1023) return null
        if (customWhite <= 1023) return null

        val profileBlacks = FloatArray(4) { i ->
            profile.blackWhiteLevels.customBlackLevel.getOrElse(i) { 1024f }
        }

        val liveDynBlack = captureResult?.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
        val resolvedBlacks = if (liveDynBlack != null && liveDynBlack.size >= 4) {
            val arr = FloatArray(4) { i -> liveDynBlack[i] }
            val avg = arr.average().toFloat()
            // Accept hardware dynamic black level only if it is consistent with high-bit DCG/DSG (> 128)
            val minExpected = if (customWhite >= 8191) 512f else 128f
            if (avg in minExpected..(customWhite * 0.4f)) arr else profileBlacks
        } else {
            profileBlacks
        }

        return resolvedBlacks to customWhite.coerceIn(1024, 65535)
    }

    /**
     * Patches `BlackLevel` (0xC61A) and `WhiteLevel` (0xC61D) directly inside an on-disk `.dng` file.
     */
    fun patchDngFile(
        file: File,
        profile: LensProfile?,
        captureResult: CaptureResult?
    ): PatchStats? {
        val (blacks, white) = resolveTargetLevels(profile, captureResult) ?: return null
        return patchDngFile(file, blacks, white)
    }

    fun patchDngFile(
        file: File,
        blackLevels: FloatArray,
        whiteLevel: Int
    ): PatchStats {
        if (!file.exists() || file.length() < 16L) {
            return PatchStats(false, 0, 0, blackLevels, whiteLevel)
        }
        return runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                val len = raf.length()
                val header = ByteArray(8)
                raf.seek(0L)
                raf.readFully(header)
                val order = detectByteOrder(header)
                    ?: return PatchStats(false, 0, 0, blackLevels, whiteLevel)
                val magic = readUShort(header, 2, order)
                if (magic != 42) {
                    return PatchStats(false, 0, 0, blackLevels, whiteLevel)
                }
                val firstIfdOffset = readUInt(header, 4, order)

                val visited = HashSet<Long>()
                val queue = ArrayDeque<Long>()
                if (firstIfdOffset in 8L until len) {
                    queue.add(firstIfdOffset)
                }

                var whitePatched = 0
                var blackPatched = 0

                while (queue.isNotEmpty()) {
                    val ifdOffset = queue.removeFirst()
                    if (!visited.add(ifdOffset) || ifdOffset < 8L || ifdOffset + 2L > len) continue

                    raf.seek(ifdOffset)
                    val countBytes = ByteArray(2)
                    raf.readFully(countBytes)
                    val entryCount = readUShort(countBytes, 0, order)
                    val entriesBytesLen = entryCount.toLong() * 12L
                    if (entryCount <= 0 || ifdOffset + 2L + entriesBytesLen > len) continue

                    val entriesBuf = ByteArray(entriesBytesLen.toInt())
                    raf.readFully(entriesBuf)

                    for (i in 0 until entryCount) {
                        val base = i * 12
                        val tag = readUShort(entriesBuf, base, order)
                        val type = readUShort(entriesBuf, base + 2, order)
                        val count = readUInt(entriesBuf, base + 4, order).toInt()
                        val valueFieldPos = ifdOffset + 2L + base + 8L

                        when (tag) {
                            TAG_SUB_IFDS -> {
                                val elemSize = tiffTypeSize(type)
                                if (elemSize == 4 && count > 0) {
                                    if (count == 1) {
                                        val subOff = readUInt(entriesBuf, base + 8, order)
                                        if (subOff in 8L until len) queue.add(subOff)
                                    } else {
                                        val arrOff = readUInt(entriesBuf, base + 8, order)
                                        val byteSpan = count.toLong() * 4L
                                        if (arrOff in 8L..(len - byteSpan)) {
                                            val subBuf = ByteArray(byteSpan.toInt())
                                            raf.seek(arrOff)
                                            raf.readFully(subBuf)
                                            for (s in 0 until count) {
                                                val subOff = readUInt(subBuf, s * 4, order)
                                                if (subOff in 8L until len) queue.add(subOff)
                                            }
                                        }
                                    }
                                }
                            }

                            TAG_WHITE_LEVEL -> {
                                if (writeTagArrayToRaf(
                                        raf = raf,
                                        fileLen = len,
                                        entriesBuf = entriesBuf,
                                        entryBase = base,
                                        valueFieldPos = valueFieldPos,
                                        type = type,
                                        count = count,
                                        order = order,
                                        values = FloatArray(count.coerceAtLeast(1)) { whiteLevel.toFloat() }
                                    )
                                ) {
                                    whitePatched++
                                }
                            }

                            TAG_BLACK_LEVEL -> {
                                if (writeTagArrayToRaf(
                                        raf = raf,
                                        fileLen = len,
                                        entriesBuf = entriesBuf,
                                        entryBase = base,
                                        valueFieldPos = valueFieldPos,
                                        type = type,
                                        count = count,
                                        order = order,
                                        values = FloatArray(count.coerceAtLeast(1)) { idx ->
                                            blackLevels[idx % blackLevels.size.coerceAtLeast(1)]
                                        }
                                    )
                                ) {
                                    blackPatched++
                                }
                            }
                        }
                    }

                    // Follow next IFD pointer if present
                    val nextIfdPos = ifdOffset + 2L + entriesBytesLen
                    if (nextIfdPos + 4L <= len) {
                        raf.seek(nextIfdPos)
                        val nextBuf = ByteArray(4)
                        raf.readFully(nextBuf)
                        val nextOff = readUInt(nextBuf, 0, order)
                        if (nextOff in 8L until len) {
                            queue.add(nextOff)
                        }
                    }
                }

                PatchStats(
                    patched = whitePatched > 0 || blackPatched > 0,
                    whiteLevelTagsPatched = whitePatched,
                    blackLevelTagsPatched = blackPatched,
                    appliedBlackLevels = blackLevels,
                    appliedWhiteLevel = whiteLevel
                )
            }
        }.onFailure {
            Log.w(TAG, "DNG metadata patch failed for ${file.name}: ${it.message}")
        }.getOrElse {
            PatchStats(false, 0, 0, blackLevels, whiteLevel)
        }
    }

    /**
     * Pure in-memory variant for fast unit testing and verification without touching disk.
     */
    fun patchDngBytes(
        data: ByteArray,
        blackLevels: FloatArray,
        whiteLevel: Int
    ): PatchStats {
        if (data.size < 16) return PatchStats(false, 0, 0, blackLevels, whiteLevel)
        val order = detectByteOrder(data) ?: return PatchStats(false, 0, 0, blackLevels, whiteLevel)
        if (readUShort(data, 2, order) != 42) return PatchStats(false, 0, 0, blackLevels, whiteLevel)

        val len = data.size.toLong()
        val firstIfdOffset = readUInt(data, 4, order)
        val visited = HashSet<Long>()
        val queue = ArrayDeque<Long>()
        if (firstIfdOffset in 8L until len) queue.add(firstIfdOffset)

        var whitePatched = 0
        var blackPatched = 0

        while (queue.isNotEmpty()) {
            val ifdOffset = queue.removeFirst()
            if (!visited.add(ifdOffset) || ifdOffset < 8L || ifdOffset + 2L > len) continue
            val offInt = ifdOffset.toInt()
            val entryCount = readUShort(data, offInt, order)
            val entriesBytesLen = entryCount.toLong() * 12L
            if (entryCount <= 0 || ifdOffset + 2L + entriesBytesLen > len) continue

            for (i in 0 until entryCount) {
                val base = offInt + 2 + i * 12
                val tag = readUShort(data, base, order)
                val type = readUShort(data, base + 2, order)
                val count = readUInt(data, base + 4, order).toInt()
                val valueFieldPos = base + 8

                when (tag) {
                    TAG_SUB_IFDS -> {
                        if (tiffTypeSize(type) == 4 && count > 0) {
                            if (count == 1) {
                                val subOff = readUInt(data, valueFieldPos, order)
                                if (subOff in 8L until len) queue.add(subOff)
                            } else {
                                val arrOff = readUInt(data, valueFieldPos, order).toInt()
                                if (arrOff >= 8 && arrOff.toLong() + count * 4L <= len) {
                                    for (s in 0 until count) {
                                        val subOff = readUInt(data, arrOff + s * 4, order)
                                        if (subOff in 8L until len) queue.add(subOff)
                                    }
                                }
                            }
                        }
                    }

                    TAG_WHITE_LEVEL -> {
                        val vals = FloatArray(count.coerceAtLeast(1)) { whiteLevel.toFloat() }
                        if (writeTagArrayToBytes(data, valueFieldPos, type, count, order, vals)) {
                            whitePatched++
                        }
                    }

                    TAG_BLACK_LEVEL -> {
                        val vals = FloatArray(count.coerceAtLeast(1)) { idx ->
                            blackLevels[idx % blackLevels.size.coerceAtLeast(1)]
                        }
                        if (writeTagArrayToBytes(data, valueFieldPos, type, count, order, vals)) {
                            blackPatched++
                        }
                    }
                }
            }

            val nextIfdPos = offInt + 2 + entriesBytesLen.toInt()
            if (nextIfdPos + 4 <= data.size) {
                val nextOff = readUInt(data, nextIfdPos, order)
                if (nextOff in 8L until len) queue.add(nextOff)
            }
        }

        return PatchStats(
            patched = whitePatched > 0 || blackPatched > 0,
            whiteLevelTagsPatched = whitePatched,
            blackLevelTagsPatched = blackPatched,
            appliedBlackLevels = blackLevels,
            appliedWhiteLevel = whiteLevel
        )
    }

    /**
     * Calibrated high-bit-depth RGB frame decoded from a 16-bit Bayer `RAW_SENSOR` image.
     * Each channel array holds normalized sRGB samples in `[0f, 1f]` (quantized when needed to
     * [bitsPerChannel]) suitable for both 8-bit Chroma 4:4:4 JPEG and 10/12/14/16-bit Chroma 4:4:4 JXL.
     */
    data class CalibratedRgbFrame(
        val width: Int,
        val height: Int,
        val r: FloatArray,
        val g: FloatArray,
        val b: FloatArray,
        val bitsPerChannel: Int,
        val appliedWbGains: FloatArray
    )

    // Standard CIE XYZ (D50) -> Bradford D65 -> Linear sRGB 3x3 matrix
    private val XYZ_D50_TO_LINEAR_SRGB = floatArrayOf(
        3.1338561f, -1.6168667f, -0.4906146f,
        -0.9787684f, 1.9161415f, 0.0334540f,
        0.0719453f, -0.2289914f, 1.4052427f
    )

    // Row-sum-normalized fallback Camera RGB -> Linear sRGB matrix (row sums == 1.0)
    private val DEFAULT_CAM_TO_LINEAR_SRGB = floatArrayOf(
        1.58f, -0.46f, -0.12f,
        -0.24f, 1.42f, -0.18f,
        -0.06f, -0.34f, 1.40f
    )

    /**
     * Generates a color-calibrated, neutral-white-balanced companion JPEG in true **Chroma 4:4:4**
     * directly from an unpacked 16-bit `RAW_SENSOR` image.
     *
     * Fixes the green color cast caused by raw Bayer green-channel quantum efficiency by applying:
     * 1) Per-channel Bayer black-level subtraction (`blackLevels[0..3]`),
     * 2) True White Balance gains (`SENSOR_NEUTRAL_COLOR_POINT` -> `COLOR_CORRECTION_GAINS` -> Gray-World fallback),
     * 3) Row-normalized Camera RGB -> Linear sRGB 3×3 color matrix (`SENSOR_FORWARD_MATRIX1` / `SENSOR_COLOR_TRANSFORM1`),
     * 4) Gentle highlight-preserving exposure & IEC 61966-2-1 sRGB OETF,
     * 5) Pure ISO/IEC 10918-1 Chroma 4:4:4 JPEG encoding ([Jpeg444Encoder]).
     */
    fun writeCompanionJpegFromRaw16(
        image: Image,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult?,
        blackLevels: FloatArray,
        whiteLevel: Int,
        outputFile: File,
        quality: Int = 96,
        rotationDegrees: Int = 0
    ): Boolean {
        if (image.format != ImageFormat.RAW_SENSOR || image.planes.isEmpty()) return false
        return runCatching {
            val frame = debayerRaw16ToCalibratedRgb(
                image = image,
                characteristics = characteristics,
                captureResult = captureResult,
                blackLevels = blackLevels,
                whiteLevel = whiteLevel,
                targetBitsPerChannel = 8,
                rotationDegrees = rotationDegrees
            ) ?: return false

            val count = frame.width * frame.height
            val pixels = IntArray(count)
            for (i in 0 until count) {
                val r8 = (frame.r[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val g8 = (frame.g[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val b8 = (frame.b[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[i] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
            }
            java.io.BufferedOutputStream(FileOutputStream(outputFile), 65536).use { bos ->
                Jpeg444Encoder.encodeArgbToStream(
                    argbPixels = pixels,
                    width = frame.width,
                    height = frame.height,
                    out = bos,
                    quality = quality.coerceIn(80, 100)
                )
            }
            true
        }.onFailure {
            Log.w(TAG, "Companion RAW->JPEG 4:4:4 render failed: ${it.message}")
        }.getOrDefault(false)
    }

    /**
     * Debayers a 16-bit `RAW_SENSOR` [Image] into a color-calibrated [CalibratedRgbFrame] with
     * full white balance and Camera-RGB->sRGB color matrix correction.
     */
    fun debayerRaw16ToCalibratedRgb(
        image: Image,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult?,
        blackLevels: FloatArray,
        whiteLevel: Int,
        targetBitsPerChannel: Int = 14,
        rotationDegrees: Int = 0
    ): CalibratedRgbFrame? {
        if (image.format != ImageFormat.RAW_SENSOR || image.planes.isEmpty()) return null
        val w = image.width
        val h = image.height
        val plane = image.planes[0]
        val rowStride = plane.rowStride
        val dup = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dup.rewind()

        val rawSamples = IntArray(w * h)
        for (y in 0 until h) {
            val rOff = y * rowStride
            val dstRow = y * w
            for (x in 0 until w) {
                rawSamples[dstRow + x] = dup.getShort(rOff + (x shl 1)).toInt() and 0xFFFF
            }
        }

        val cfa = characteristics.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        val wbFromMeta = extractMetadataWbGains(captureResult)
        val camToSrgb = resolveCameraToLinearSrgbMatrix(characteristics)

        return debayerRaw16SamplesToCalibratedRgb(
            rawSamples = rawSamples,
            width = w,
            height = h,
            cfaArrangement = cfa,
            blackLevels = blackLevels,
            whiteLevel = whiteLevel,
            metadataWbGains = wbFromMeta,
            cameraToLinearSrgb = camToSrgb,
            targetBitsPerChannel = targetBitsPerChannel,
            rotationDegrees = rotationDegrees
        )
    }

    /**
     * Pure-Kotlin calibrated Bayer debayer pipeline operating on raw 16-bit sensor samples.
     * Directly unit-testable without requiring Android Camera2 `Image` mocks.
     */
    fun debayerRaw16SamplesToCalibratedRgb(
        rawSamples: IntArray,
        width: Int,
        height: Int,
        cfaArrangement: Int,
        blackLevels: FloatArray,
        whiteLevel: Int,
        metadataWbGains: FloatArray? = null,
        cameraToLinearSrgb: FloatArray? = null,
        targetBitsPerChannel: Int = 14,
        rotationDegrees: Int = 0
    ): CalibratedRgbFrame {
        val outW = (width / 2).coerceAtLeast(1)
        val outH = (height / 2).coerceAtLeast(1)
        val count = outW * outH

        val b00 = blackLevels.getOrElse(0) { 64f }.coerceAtLeast(0f)
        val b01 = blackLevels.getOrElse(1) { b00 }.coerceAtLeast(0f)
        val b10 = blackLevels.getOrElse(2) { b00 }.coerceAtLeast(0f)
        val b11 = blackLevels.getOrElse(3) { b00 }.coerceAtLeast(0f)

        val inv00 = 1f / (whiteLevel.toFloat() - b00).coerceAtLeast(256f)
        val inv01 = 1f / (whiteLevel.toFloat() - b01).coerceAtLeast(256f)
        val inv10 = 1f / (whiteLevel.toFloat() - b10).coerceAtLeast(256f)
        val inv11 = 1f / (whiteLevel.toFloat() - b11).coerceAtLeast(256f)

        val rLin = FloatArray(count)
        val gLin = FloatArray(count)
        val bLin = FloatArray(count)

        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var graySamples = 0L

        for (y in 0 until outH) {
            val r0 = (y * 2) * width
            val r1 = (y * 2 + 1) * width
            val dstRow = y * outW
            for (x in 0 until outW) {
                val c = x * 2
                val n00 = ((rawSamples[r0 + c] - b00) * inv00).coerceIn(0f, 1f)
                val n01 = ((rawSamples[r0 + c + 1] - b01) * inv01).coerceIn(0f, 1f)
                val n10 = ((rawSamples[r1 + c] - b10) * inv10).coerceIn(0f, 1f)
                val n11 = ((rawSamples[r1 + c + 1] - b11) * inv11).coerceIn(0f, 1f)

                val rv: Float
                val gv: Float
                val bv: Float
                when (cfaArrangement) {
                    CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> {
                        rv = n01; gv = 0.5f * (n00 + n11); bv = n10
                    }
                    CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> {
                        rv = n10; gv = 0.5f * (n00 + n11); bv = n01
                    }
                    CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> {
                        rv = n11; gv = 0.5f * (n01 + n10); bv = n00
                    }
                    else -> { // RGGB
                        rv = n00; gv = 0.5f * (n01 + n10); bv = n11
                    }
                }
                val idx = dstRow + x
                rLin[idx] = rv
                gLin[idx] = gv
                bLin[idx] = bv

                // Subsample for fast Gray-World WB estimation (skip shadows & clipped highlights)
                if (((x or y) and 3) == 0 && gv > 0.015f && rv < 0.92f && gv < 0.92f && bv < 0.92f) {
                    sumR += rv
                    sumG += gv
                    sumB += bv
                    graySamples++
                }
            }
        }

        // Resolve White Balance gains: prefer valid camera metadata; fall back to Gray-World auto-WB
        // so companion photos NEVER inherit raw Bayer green-channel excess even on vendor DCG streams.
        val wb = resolveFinalWbGains(metadataWbGains, sumR, sumG, sumB, graySamples)
        val gainR = wb[0]
        val gainG = wb[1]
        val gainB = wb[2]

        // Apply WB gains + estimate gentle highlight-safe exposure boost for 14-bit LOFIC headroom
        val hist = IntArray(256)
        var histTotal = 0
        for (i in 0 until count) {
            val r = rLin[i] * gainR
            val g = gLin[i] * gainG
            val b = bLin[i] * gainB
            rLin[i] = r
            gLin[i] = g
            bLin[i] = b
            if ((i and 7) == 0) {
                val lum = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
                hist[(lum * 255f).toInt().coerceIn(0, 255)]++
                histTotal++
            }
        }

        val exposureBoost = computeHighlightSafeExposureGain(hist, histTotal)

        // Row-normalized 3x3 Camera RGB -> Linear sRGB color matrix
        val m = cameraToLinearSrgb?.takeIf { it.size == 9 } ?: DEFAULT_CAM_TO_LINEAR_SRGB
        val m00 = m[0]; val m01 = m[1]; val m02 = m[2]
        val m10 = m[3]; val m11 = m[4]; val m12 = m[5]
        val m20 = m[6]; val m21 = m[7]; val m22 = m[8]

        val bits = targetBitsPerChannel.coerceIn(8, 16)
        val quantLevels = ((1 shl bits) - 1).toFloat()
        val invQuant = 1f / quantLevels

        for (i in 0 until count) {
            val rc = rLin[i] * exposureBoost
            val gc = gLin[i] * exposureBoost
            val bc = bLin[i] * exposureBoost

            // Highlight-preserving soft-clip in camera space before color matrix to prevent magenta highlights
            val rSoft = softClipHighlight(rc)
            val gSoft = softClipHighlight(gc)
            val bSoft = softClipHighlight(bc)

            val sr = (m00 * rSoft + m01 * gSoft + m02 * bSoft).coerceIn(0f, 1f)
            val sg = (m10 * rSoft + m11 * gSoft + m12 * bSoft).coerceIn(0f, 1f)
            val sb = (m20 * rSoft + m21 * gSoft + m22 * bSoft).coerceIn(0f, 1f)

            val er = linearToSrgb(sr)
            val eg = linearToSrgb(sg)
            val eb = linearToSrgb(sb)

            // Quantize cleanly to targetBitsPerChannel (8 / 10 / 12 / 14 / 16)
            rLin[i] = (er * quantLevels + 0.5f).toInt().coerceIn(0, quantLevels.toInt()) * invQuant
            gLin[i] = (eg * quantLevels + 0.5f).toInt().coerceIn(0, quantLevels.toInt()) * invQuant
            bLin[i] = (eb * quantLevels + 0.5f).toInt().coerceIn(0, quantLevels.toInt()) * invQuant
        }

        return rotateCalibratedFrame(
            CalibratedRgbFrame(outW, outH, rLin, gLin, bLin, bits, wb),
            rotationDegrees
        )
    }

    private fun extractMetadataWbGains(captureResult: CaptureResult?): FloatArray? {
        if (captureResult == null) return null
        // 1) Preferred DNG-standard neutral color point: [rN, gN, bN] -> gains = [gN/rN, 1, gN/bN]
        val neutral = captureResult.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)
        if (neutral != null && neutral.size >= 3) {
            val rN = neutral[0].toFloat()
            val gN = neutral[1].toFloat()
            val bN = neutral[2].toFloat()
            if (rN > 0.05f && gN > 0.05f && bN > 0.05f) {
                val gR = (gN / rN).coerceIn(0.6f, 5.0f)
                val gB = (gN / bN).coerceIn(0.6f, 5.0f)
                if (kotlin.math.abs(gR - 1f) > 0.04f || kotlin.math.abs(gB - 1f) > 0.04f) {
                    return floatArrayOf(gR, 1f, gB)
                }
            }
        }
        // 2) Secondary: Camera2 AWB RggbChannelVector gains
        val gains = captureResult.get(CaptureResult.COLOR_CORRECTION_GAINS)
        if (gains != null) {
            val gAvg = 0.5f * (gains.greenEven + gains.greenOdd)
            if (gAvg > 0.05f && gains.red > 0.05f && gains.blue > 0.05f) {
                val gR = (gains.red / gAvg).coerceIn(0.6f, 5.0f)
                val gB = (gains.blue / gAvg).coerceIn(0.6f, 5.0f)
                if (kotlin.math.abs(gR - 1f) > 0.04f || kotlin.math.abs(gB - 1f) > 0.04f) {
                    return floatArrayOf(gR, 1f, gB)
                }
            }
        }
        return null
    }

    private fun resolveFinalWbGains(
        metadataWbGains: FloatArray?,
        sumR: Double,
        sumG: Double,
        sumB: Double,
        graySamples: Long
    ): FloatArray {
        if (metadataWbGains != null && metadataWbGains.size >= 3 &&
            metadataWbGains[0] > 0.1f && metadataWbGains[1] > 0.1f && metadataWbGains[2] > 0.1f
        ) {
            val g = metadataWbGains[1]
            return floatArrayOf(
                (metadataWbGains[0] / g).coerceIn(0.6f, 5.0f),
                1f,
                (metadataWbGains[2] / g).coerceIn(0.6f, 5.0f)
            )
        }
        if (graySamples >= 32L && sumR > 1e-4 && sumG > 1e-4 && sumB > 1e-4) {
            val gR = (sumG / sumR).toFloat().coerceIn(0.85f, 3.6f)
            val gB = (sumG / sumB).toFloat().coerceIn(0.85f, 3.6f)
            return floatArrayOf(gR, 1f, gB)
        }
        // Safe daylight CMOS Bayer sensor fallback (typical OV50X / LYT-900 / HP9 D65 balance)
        return floatArrayOf(1.92f, 1.0f, 1.62f)
    }

    private fun resolveCameraToLinearSrgbMatrix(characteristics: CameraCharacteristics): FloatArray {
        // 1) Prefer ForwardMatrix1 (maps WB-balanced Camera RGB -> XYZ D50 directly)
        val fm = characteristics.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)
            ?: characteristics.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2)
        if (fm != null) {
            val fmArr = colorSpaceTransformToFloat9(fm)
            if (fmArr != null) {
                val camToSrgb = multiply3x3(XYZ_D50_TO_LINEAR_SRGB, fmArr)
                normalizeMatrixRowSums(camToSrgb)?.let { return it }
            }
        }
        // 2) Fallback: invert ColorTransform1 (XYZ D50 -> Camera RGB)
        val ct = characteristics.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)
            ?: characteristics.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)
        if (ct != null) {
            val ctArr = colorSpaceTransformToFloat9(ct)
            val invCt = ctArr?.let { invert3x3(it) }
            if (invCt != null) {
                val camToSrgb = multiply3x3(XYZ_D50_TO_LINEAR_SRGB, invCt)
                normalizeMatrixRowSums(camToSrgb)?.let { return it }
            }
        }
        return DEFAULT_CAM_TO_LINEAR_SRGB
    }

    private fun colorSpaceTransformToFloat9(t: android.hardware.camera2.params.ColorSpaceTransform): FloatArray? {
        val out = FloatArray(9)
        var idx = 0
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                val r = t.getElement(col, row)
                if (r.denominator == 0) return null
                out[idx++] = r.toFloat()
            }
        }
        return out
    }

    private fun multiply3x3(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                out[r * 3 + c] =
                    a[r * 3] * b[c] +
                    a[r * 3 + 1] * b[3 + c] +
                    a[r * 3 + 2] * b[6 + c]
            }
        }
        return out
    }

    private fun invert3x3(m: FloatArray): FloatArray? {
        val c00 = m[4] * m[8] - m[5] * m[7]
        val c01 = -(m[3] * m[8] - m[5] * m[6])
        val c02 = m[3] * m[7] - m[4] * m[6]
        val c10 = -(m[1] * m[8] - m[2] * m[7])
        val c11 = m[0] * m[8] - m[2] * m[6]
        val c12 = -(m[0] * m[7] - m[1] * m[6])
        val c20 = m[1] * m[5] - m[2] * m[4]
        val c21 = -(m[0] * m[5] - m[2] * m[3])
        val c22 = m[0] * m[4] - m[1] * m[3]
        val det = m[0] * c00 + m[1] * c01 + m[2] * c02
        if (kotlin.math.abs(det) < 1e-5f) return null
        val invDet = 1f / det
        return floatArrayOf(
            c00 * invDet, c10 * invDet, c20 * invDet,
            c01 * invDet, c11 * invDet, c21 * invDet,
            c02 * invDet, c12 * invDet, c22 * invDet
        )
    }

    private fun normalizeMatrixRowSums(m: FloatArray): FloatArray? {
        val out = m.copyOf()
        for (r in 0 until 3) {
            val sum = out[r * 3] + out[r * 3 + 1] + out[r * 3 + 2]
            if (kotlin.math.abs(sum) < 0.1f) return null
            val inv = 1f / sum
            out[r * 3] *= inv
            out[r * 3 + 1] *= inv
            out[r * 3 + 2] *= inv
        }
        // Reject wildly unstable matrices (e.g. broken HAL calibration)
        if (out[0] < 0.5f || out[4] < 0.5f || out[8] < 0.5f) return null
        return out
    }

    private fun computeHighlightSafeExposureGain(hist: IntArray, total: Int): Float {
        if (total <= 0) return 1f
        val targetCount = (total * 0.985f).toInt().coerceAtLeast(1)
        var acc = 0
        var p98 = 255
        for (i in 0 until 256) {
            acc += hist[i]
            if (acc >= targetCount) {
                p98 = i
                break
            }
        }
        val p98Lin = p98 / 255f
        return if (p98Lin in 0.18f..0.78f) {
            (0.84f / p98Lin).coerceIn(1.0f, 1.85f)
        } else {
            1.0f
        }
    }

    private fun softClipHighlight(v: Float): Float {
        if (v <= 0f) return 0f
        if (v <= 0.85f) return v
        val excess = v - 0.85f
        return 0.85f + 0.15f * (excess / (excess + 0.15f))
    }

    private fun linearToSrgb(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        return if (x <= 0.0031308f) {
            12.92f * x
        } else {
            (1.055f * x.pow(1f / 2.4f) - 0.055f).coerceIn(0f, 1f)
        }
    }

    private fun rotateCalibratedFrame(frame: CalibratedRgbFrame, degrees: Int): CalibratedRgbFrame {
        val normDeg = ((degrees % 360) + 360) % 360
        if (normDeg == 0) return frame
        val w = frame.width
        val h = frame.height
        val newW = if (normDeg == 90 || normDeg == 270) h else w
        val newH = if (normDeg == 90 || normDeg == 270) w else h
        val outR = FloatArray(newW * newH)
        val outG = FloatArray(newW * newH)
        val outB = FloatArray(newW * newH)

        for (y in 0 until h) {
            val srcRow = y * w
            for (x in 0 until w) {
                val srcIdx = srcRow + x
                val dstIdx = when (normDeg) {
                    90 -> x * newW + (newW - 1 - y)
                    180 -> (newH - 1 - y) * newW + (newW - 1 - x)
                    270 -> (newH - 1 - x) * newW + y
                    else -> srcIdx
                }
                outR[dstIdx] = frame.r[srcIdx]
                outG[dstIdx] = frame.g[srcIdx]
                outB[dstIdx] = frame.b[srcIdx]
            }
        }
        return frame.copy(width = newW, height = newH, r = outR, g = outG, b = outB)
    }

    private fun writeTagArrayToRaf(
        raf: RandomAccessFile,
        fileLen: Long,
        entriesBuf: ByteArray,
        entryBase: Int,
        valueFieldPos: Long,
        type: Int,
        count: Int,
        order: ByteOrder,
        values: FloatArray
    ): Boolean {
        val elemSize = tiffTypeSize(type)
        if (elemSize <= 0 || count <= 0) return false
        val totalBytes = count.toLong() * elemSize.toLong()
        val payload = encodeTiffArray(type, count, order, values) ?: return false

        val writePos = if (totalBytes <= 4L) {
            valueFieldPos
        } else {
            val off = readUInt(entriesBuf, entryBase + 8, order)
            if (off < 8L || off + totalBytes > fileLen) return false
            off
        }

        raf.seek(writePos)
        raf.write(payload)
        return true
    }

    private fun writeTagArrayToBytes(
        data: ByteArray,
        valueFieldPos: Int,
        type: Int,
        count: Int,
        order: ByteOrder,
        values: FloatArray
    ): Boolean {
        val elemSize = tiffTypeSize(type)
        if (elemSize <= 0 || count <= 0) return false
        val totalBytes = count * elemSize
        val payload = encodeTiffArray(type, count, order, values) ?: return false

        val writePos = if (totalBytes <= 4) {
            valueFieldPos
        } else {
            val off = readUInt(data, valueFieldPos, order).toInt()
            if (off < 8 || off + totalBytes > data.size) return false
            off
        }

        System.arraycopy(payload, 0, data, writePos, payload.size)
        return true
    }

    private fun encodeTiffArray(
        type: Int,
        count: Int,
        order: ByteOrder,
        values: FloatArray
    ): ByteArray? {
        val elemSize = tiffTypeSize(type)
        if (elemSize <= 0 || count <= 0) return null
        val buf = ByteBuffer.allocate(count * elemSize).order(order)
        for (i in 0 until count) {
            val v = values[i % values.size]
            when (type) {
                TYPE_SHORT -> buf.putShort(v.roundToInt().coerceIn(0, 65535).toShort())
                TYPE_LONG -> buf.putInt(v.roundToInt().coerceAtLeast(0))
                TYPE_RATIONAL -> {
                    val den = 100
                    val num = (v * den).roundToInt().coerceAtLeast(0)
                    buf.putInt(num)
                    buf.putInt(den)
                }
                else -> return null
            }
        }
        return buf.array()
    }

    private fun detectByteOrder(bytes: ByteArray): ByteOrder? {
        if (bytes.size < 2) return null
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            b0 == 0x49 && b1 == 0x49 -> ByteOrder.LITTLE_ENDIAN // "II"
            b0 == 0x4D && b1 == 0x4D -> ByteOrder.BIG_ENDIAN    // "MM"
            else -> null
        }
    }

    private fun tiffTypeSize(type: Int): Int = when (type) {
        TYPE_SHORT -> 2
        TYPE_LONG -> 4
        TYPE_RATIONAL -> 8
        else -> 0
    }

    private fun readUShort(buf: ByteArray, offset: Int, order: ByteOrder): Int {
        val b0 = buf[offset].toInt() and 0xFF
        val b1 = buf[offset + 1].toInt() and 0xFF
        return if (order == ByteOrder.LITTLE_ENDIAN) (b0 or (b1 shl 8)) else ((b0 shl 8) or b1)
    }

    /**
     * Applies Inpaint Opposed (Coloropp) highlight reconstruction directly onto a calibrated
     * high-bit-depth (12/14/16-bit) RAW companion frame before JXL encoding.
     */
    fun applyInpaintOpposedToCalibratedFrame(
        frame: CalibratedRgbFrame,
        config: PhotoHighlightReconConfig
    ) {
        if (!config.enabled || frame.width < 4 || frame.height < 4) return
        val n = frame.width * frame.height
        val interleaved = FloatArray(n * 3)
        for (i in 0 until n) {
            val base = i * 3
            // Convert sRGB encoded values to linear for accurate opponent reconstruction
            interleaved[base] = frame.r[i].coerceIn(0f, 1f).pow(2.2f)
            interleaved[base + 1] = frame.g[i].coerceIn(0f, 1f).pow(2.2f)
            interleaved[base + 2] = frame.b[i].coerceIn(0f, 1f).pow(2.2f)
        }
        AdvancedImagingPipeline.applyInpaintOpposedColoroppLinear(interleaved, frame.width, frame.height, config)
        for (i in 0 until n) {
            val base = i * 3
            frame.r[i] = interleaved[base].coerceIn(0f, 1f).pow(1f / 2.2f)
            frame.g[i] = interleaved[base + 1].coerceIn(0f, 1f).pow(1f / 2.2f)
            frame.b[i] = interleaved[base + 2].coerceIn(0f, 1f).pow(1f / 2.2f)
        }
    }

    /**
     * Locates the uncompressed 16-bit Bayer CFA strip inside a DNG file and applies
     * CFA-preserving Bayer noise reduction in-place (preserving TIFF headers, metadata & mosaic).
     */
    fun denoiseUncompressedDngInPlace(
        file: File,
        blackLevel: Float,
        whiteLevel: Float,
        config: FormatNoiseReductionConfig
    ): Boolean {
        if (!config.enabled || config.method == NoiseReductionMethod.HARDWARE_ISP) return false
        if (config.strength <= 0.01f || !file.exists() || file.length() < 32L) return false
        return runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                val len = raf.length()
                val header = ByteArray(8)
                raf.seek(0L)
                raf.readFully(header)
                val order = detectByteOrder(header) ?: return false
                if (readUShort(header, 2, order) != 42) return false
                val firstIfd = readUInt(header, 4, order)

                val visited = HashSet<Long>()
                val queue = ArrayDeque<Long>()
                if (firstIfd in 8L until len) queue.add(firstIfd)

                while (queue.isNotEmpty()) {
                    val ifdOff = queue.removeFirst()
                    if (!visited.add(ifdOff) || ifdOff < 8L || ifdOff + 2L > len) continue
                    raf.seek(ifdOff)
                    val cntBytes = ByteArray(2)
                    raf.readFully(cntBytes)
                    val entryCount = readUShort(cntBytes, 0, order)
                    val entriesLen = entryCount.toLong() * 12L
                    if (entryCount <= 0 || ifdOff + 2L + entriesLen > len) continue
                    val entries = ByteArray(entriesLen.toInt())
                    raf.readFully(entries)

                    var imgW = 0
                    var imgH = 0
                    var bitsPerSample = 0
                    var compression = 1
                    var samplesPerPixel = 1
                    var stripOffsets = LongArray(0)
                    var stripByteCounts = LongArray(0)

                    for (i in 0 until entryCount) {
                        val base = i * 12
                        val tag = readUShort(entries, base, order)
                        val type = readUShort(entries, base + 2, order)
                        val count = readUInt(entries, base + 4, order).toInt()
                        val rawVal = readUInt(entries, base + 8, order)
                        val shortVal = readUShort(entries, base + 8, order)

                        when (tag) {
                            TAG_SUB_IFDS -> {
                                if (count == 1 && rawVal in 8L until len) {
                                    queue.add(rawVal)
                                } else if (count > 1 && rawVal in 8L..(len - count * 4L)) {
                                    val sub = ByteArray(count * 4)
                                    raf.seek(rawVal); raf.readFully(sub)
                                    for (s in 0 until count) {
                                        val so = readUInt(sub, s * 4, order)
                                        if (so in 8L until len) queue.add(so)
                                    }
                                }
                            }
                            256 -> imgW = if (type == TYPE_SHORT) shortVal else rawVal.toInt()
                            257 -> imgH = if (type == TYPE_SHORT) shortVal else rawVal.toInt()
                            258 -> if (count == 1) bitsPerSample = if (type == TYPE_SHORT) shortVal else rawVal.toInt()
                            259 -> compression = if (type == TYPE_SHORT) shortVal else rawVal.toInt()
                            277 -> samplesPerPixel = if (type == TYPE_SHORT) shortVal else rawVal.toInt()
                            273 -> stripOffsets = readTiffLongArray(raf, entries, base, type, count, order, len)
                            279 -> stripByteCounts = readTiffLongArray(raf, entries, base, type, count, order, len)
                        }
                    }

                    val expectedBytes = imgW.toLong() * imgH.toLong() * 2L
                    if (imgW >= 16 && imgH >= 16 && bitsPerSample == 16 && compression == 1 &&
                        samplesPerPixel == 1 && stripOffsets.isNotEmpty() && stripOffsets.size == stripByteCounts.size &&
                        stripByteCounts.sum() == expectedBytes
                    ) {
                        val bayer16 = ShortArray(imgW * imgH)
                        var dstIdx = 0
                        for (s in stripOffsets.indices) {
                            val off = stripOffsets[s]
                            val cnt = stripByteCounts[s].toInt()
                            if (off < 8L || off + cnt > len) return false
                            val buf = ByteArray(cnt)
                            raf.seek(off)
                            raf.readFully(buf)
                            var bi = 0
                            while (bi + 1 < cnt && dstIdx < bayer16.size) {
                                val v = if (order == ByteOrder.LITTLE_ENDIAN) {
                                    (buf[bi].toInt() and 0xFF) or ((buf[bi + 1].toInt() and 0xFF) shl 8)
                                } else {
                                    ((buf[bi].toInt() and 0xFF) shl 8) or (buf[bi + 1].toInt() and 0xFF)
                                }
                                bayer16[dstIdx++] = v.toShort()
                                bi += 2
                            }
                        }

                        val applied = AdvancedImagingPipeline.denoiseBayer16InPlace(
                            bayer16 = bayer16,
                            width = imgW,
                            height = imgH,
                            blackLevel = blackLevel,
                            whiteLevel = whiteLevel,
                            config = config
                        )
                        if (!applied) return false

                        var srcIdx = 0
                        for (s in stripOffsets.indices) {
                            val off = stripOffsets[s]
                            val cnt = stripByteCounts[s].toInt()
                            val buf = ByteArray(cnt)
                            var bi = 0
                            while (bi + 1 < cnt && srcIdx < bayer16.size) {
                                val v = bayer16[srcIdx++].toInt() and 0xFFFF
                                if (order == ByteOrder.LITTLE_ENDIAN) {
                                    buf[bi] = (v and 0xFF).toByte()
                                    buf[bi + 1] = ((v ushr 8) and 0xFF).toByte()
                                } else {
                                    buf[bi] = ((v ushr 8) and 0xFF).toByte()
                                    buf[bi + 1] = (v and 0xFF).toByte()
                                }
                                bi += 2
                            }
                            raf.seek(off)
                            raf.write(buf)
                        }
                        return true
                    }

                    val nextPos = ifdOff + 2L + entriesLen
                    if (nextPos + 4L <= len) {
                        val nb = ByteArray(4)
                        raf.seek(nextPos); raf.readFully(nb)
                        val nextIfd = readUInt(nb, 0, order)
                        if (nextIfd in 8L until len) queue.add(nextIfd)
                    }
                }
                false
            }
        }.getOrDefault(false)
    }

    private fun readTiffLongArray(
        raf: RandomAccessFile,
        entries: ByteArray,
        base: Int,
        type: Int,
        count: Int,
        order: ByteOrder,
        fileLen: Long
    ): LongArray {
        if (count <= 0) return LongArray(0)
        val elemSize = tiffTypeSize(type)
        if (elemSize != 2 && elemSize != 4) return LongArray(0)
        val total = count.toLong() * elemSize
        val raw = if (total <= 4L) {
            entries.copyOfRange(base + 8, base + 12)
        } else {
            val off = readUInt(entries, base + 8, order)
            if (off < 8L || off + total > fileLen) return LongArray(0)
            ByteArray(total.toInt()).also { raf.seek(off); raf.readFully(it) }
        }
        return LongArray(count) { i ->
            if (elemSize == 2) readUShort(raw, i * 2, order).toLong()
            else readUInt(raw, i * 4, order)
        }
    }

    private fun readUInt(buf: ByteArray, offset: Int, order: ByteOrder): Long {
        val b0 = (buf[offset].toInt() and 0xFF).toLong()
        val b1 = (buf[offset + 1].toInt() and 0xFF).toLong()
        val b2 = (buf[offset + 2].toInt() and 0xFF).toLong()
        val b3 = (buf[offset + 3].toInt() and 0xFF).toLong()
        return if (order == ByteOrder.LITTLE_ENDIAN) {
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        } else {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }
}
