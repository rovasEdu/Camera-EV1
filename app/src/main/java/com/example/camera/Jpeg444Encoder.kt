package com.example.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure Kotlin ISO/IEC 10918-1 Baseline DCT JPEG encoder enforcing true Chroma 4:4:4
 * (`SOF0` sampling factors `H=1, V=1` -> `0x11, 0x11, 0x11` for Y, Cb, Cr — zero chroma subsampling).
 *
 * Unlike Android's built-in `Bitmap.compress(CompressFormat.JPEG)` which hardcodes YCbCr 4:2:0,
 * this encoder preserves 100% chroma resolution on every pixel and supports preserving APP1 EXIF
 * segments from camera HAL captures.
 */
object Jpeg444Encoder {

    private const val TAG = "Jpeg444Encoder"

    // Standard ITU-T T.81 Annex K Table K.1 (Luminance Quantization Table, natural order)
    private val STD_LUMA_QUANT = intArrayOf(
        16, 11, 10, 16, 24, 40, 51, 61,
        12, 12, 14, 19, 26, 58, 60, 55,
        14, 13, 16, 24, 40, 57, 69, 56,
        14, 17, 22, 29, 51, 87, 80, 62,
        18, 22, 37, 56, 68, 109, 103, 77,
        24, 35, 55, 64, 81, 104, 113, 92,
        49, 64, 78, 87, 103, 121, 120, 101,
        72, 92, 95, 98, 112, 100, 103, 99
    )

    // Standard ITU-T T.81 Annex K Table K.2 (Chrominance Quantization Table, natural order)
    private val STD_CHROMA_QUANT = intArrayOf(
        17, 18, 24, 47, 99, 99, 99, 99,
        18, 21, 26, 66, 99, 99, 99, 99,
        24, 26, 56, 99, 99, 99, 99, 99,
        47, 66, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99
    )

    // Zigzag order: natural index = ZIGZAG_TO_NATURAL[zigzagIdx]
    private val ZIGZAG_TO_NATURAL = intArrayOf(
        0, 1, 8, 16, 9, 2, 3, 10,
        17, 24, 32, 25, 18, 11, 4, 5,
        12, 19, 26, 33, 40, 48, 41, 34,
        27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36,
        29, 22, 15, 23, 30, 37, 44, 51,
        58, 59, 52, 45, 38, 31, 39, 46,
        53, 60, 61, 54, 47, 55, 62, 63
    )

    // ITU-T T.81 Annex K Standard Huffman Tables
    private val DC_LUMA_BITS = intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0)
    private val DC_LUMA_VALS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)

    private val DC_CHROMA_BITS = intArrayOf(0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0)
    private val DC_CHROMA_VALS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)

    private val AC_LUMA_BITS = intArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 125)
    private val AC_LUMA_VALS = intArrayOf(
        0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12,
        0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
        0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xA1, 0x08,
        0x23, 0x42, 0xB1, 0xC1, 0x15, 0x52, 0xD1, 0xF0,
        0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0A, 0x16,
        0x17, 0x18, 0x19, 0x1A, 0x25, 0x26, 0x27, 0x28,
        0x29, 0x2A, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39,
        0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
        0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59,
        0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
        0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79,
        0x7A, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
        0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98,
        0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7,
        0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6,
        0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3, 0xC4, 0xC5,
        0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4,
        0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA, 0xE1, 0xE2,
        0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA,
        0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8,
        0xF9, 0xFA
    )

    private val AC_CHROMA_BITS = intArrayOf(0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 119)
    private val AC_CHROMA_VALS = intArrayOf(
        0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21,
        0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
        0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91,
        0xA1, 0xB1, 0xC1, 0x09, 0x23, 0x33, 0x52, 0xF0,
        0x15, 0x62, 0x72, 0xD1, 0x0A, 0x16, 0x24, 0x34,
        0xE1, 0x25, 0xF1, 0x17, 0x18, 0x19, 0x1A, 0x26,
        0x27, 0x28, 0x29, 0x2A, 0x35, 0x36, 0x37, 0x38,
        0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
        0x49, 0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58,
        0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
        0x69, 0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78,
        0x79, 0x7A, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
        0x88, 0x89, 0x8A, 0x92, 0x93, 0x94, 0x95, 0x96,
        0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5,
        0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4,
        0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3,
        0xC4, 0xC5, 0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2,
        0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA,
        0xE2, 0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9,
        0xEA, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8,
        0xF9, 0xFA
    )

    private class HuffmanLookup(bits: IntArray, vals: IntArray) {
        val codes = IntArray(256)
        val lengths = IntArray(256)

        init {
            var code = 0
            var idx = 0
            for (len in 1..16) {
                val count = bits[len - 1]
                for (i in 0 until count) {
                    val sym = vals[idx++]
                    codes[sym] = code
                    lengths[sym] = len
                    code++
                }
                code = code shl 1
            }
        }
    }

    private val dcLumaHuff = HuffmanLookup(DC_LUMA_BITS, DC_LUMA_VALS)
    private val dcChromaHuff = HuffmanLookup(DC_CHROMA_BITS, DC_CHROMA_VALS)
    private val acLumaHuff = HuffmanLookup(AC_LUMA_BITS, AC_LUMA_VALS)
    private val acChromaHuff = HuffmanLookup(AC_CHROMA_BITS, AC_CHROMA_VALS)

    // Precomputed orthonormal 8-point DCT-II basis for even/odd butterfly decomposition
    // Even rows (u = 0,2,4,6) operate on s[k] = x[k] + x[7-k], k=0..3
    // Odd rows (u = 1,3,5,7) operate on d[k] = x[k] - x[7-k], k=0..3
    private val COS_EVEN = Array(4) { i ->
        val u = i * 2
        val scale = if (u == 0) (1.0 / sqrt(8.0)) else 0.5
        FloatArray(4) { x -> (scale * cos((2 * x + 1) * u * PI / 16.0)).toFloat() }
    }
    private val COS_ODD = Array(4) { i ->
        val u = i * 2 + 1
        FloatArray(4) { x -> (0.5 * cos((2 * x + 1) * u * PI / 16.0)).toFloat() }
    }

    fun encodeBitmapToFile(
        bitmap: Bitmap,
        outFile: File,
        quality: Int = 96,
        exifApp1Payload: ByteArray? = null
    ): Boolean {
        return runCatching {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return false
            val argb = IntArray(w * h)
            bitmap.getPixels(argb, 0, w, 0, 0, w, h)
            BufferedOutputStream(FileOutputStream(outFile), 65536).use { bos ->
                encodeArgbToStream(argb, w, h, bos, quality, exifApp1Payload)
            }
            true
        }.onFailure {
            Log.w(TAG, "JPEG 4:4:4 file encode failed: ${it.message}")
        }.getOrDefault(false)
    }

    fun encodeBitmapToBytes(
        bitmap: Bitmap,
        quality: Int = 96,
        exifApp1Payload: ByteArray? = null
    ): ByteArray? {
        return runCatching {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return null
            val argb = IntArray(w * h)
            bitmap.getPixels(argb, 0, w, 0, 0, w, h)
            val baos = ByteArrayOutputStream((w * h / 3).coerceAtLeast(16384))
            encodeArgbToStream(argb, w, h, baos, quality, exifApp1Payload)
            baos.toByteArray()
        }.onFailure {
            Log.w(TAG, "JPEG 4:4:4 byte encode failed: ${it.message}")
        }.getOrNull()
    }

    /**
     * Re-encodes a HAL JPEG (typically 4:2:0) into true Chroma 4:4:4 while preserving its APP1 EXIF segment
     * and optionally downscaling to [targetWidth] x [targetHeight].
     */
    fun transcodeJpegTo444(
        rawJpegBytes: ByteArray,
        quality: Int = 96,
        targetWidth: Int? = null,
        targetHeight: Int? = null
    ): ByteArray? {
        return runCatching {
            val exifApp1 = extractExifApp1Segment(rawJpegBytes)
            val decoded = BitmapFactory.decodeByteArray(rawJpegBytes, 0, rawJpegBytes.size)
                ?: return null
            val workBitmap = if (
                targetWidth != null && targetHeight != null &&
                (targetWidth < decoded.width || targetHeight < decoded.height)
            ) {
                Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
            try {
                encodeBitmapToBytes(workBitmap, quality = quality, exifApp1Payload = exifApp1)
            } finally {
                workBitmap.recycle()
            }
        }.onFailure {
            Log.w(TAG, "HAL JPEG -> 4:4:4 transcode failed: ${it.message}")
        }.getOrNull()
    }

    /**
     * Encodes an ARGB pixel buffer directly to an ISO/IEC 10918-1 Baseline DCT Chroma 4:4:4 JPEG stream.
     */
    fun encodeArgbToStream(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        out: OutputStream,
        quality: Int = 96,
        exifApp1Payload: ByteArray? = null
    ) {
        require(width > 0 && height > 0 && argbPixels.size >= width * height) {
            "Invalid image dimensions ($width x $height) for pixel buffer size ${argbPixels.size}"
        }
        val q = quality.coerceIn(50, 100)
        val lumaQ = scaleQuantTable(STD_LUMA_QUANT, q)
        val chromaQ = scaleQuantTable(STD_CHROMA_QUANT, q)
        val invLumaQ = FloatArray(64) { 1f / lumaQ[it].toFloat() }
        val invChromaQ = FloatArray(64) { 1f / chromaQ[it].toFloat() }

        // SOI
        out.write(0xFF)
        out.write(0xD8)

        // APP0 JFIF 1.01
        writeApp0Jfif(out)

        // Optional APP1 EXIF segment (payload starts with "Exif\0\0...")
        if (exifApp1Payload != null && exifApp1Payload.size in 6..65533) {
            out.write(0xFF)
            out.write(0xE1)
            val segLen = exifApp1Payload.size + 2
            out.write((segLen ushr 8) and 0xFF)
            out.write(segLen and 0xFF)
            out.write(exifApp1Payload)
        }

        // DQT (Luminance id=0, Chrominance id=1)
        writeDqt(out, tableId = 0, naturalTable = lumaQ)
        writeDqt(out, tableId = 1, naturalTable = chromaQ)

        // SOF0 (Baseline DCT, 8-bit, 3 components, Chroma 4:4:4 -> 0x11, 0x11, 0x11)
        writeSof0Chroma444(out, width, height)

        // DHT (Annex K standard DC/AC tables)
        writeDht(out, 0x00, DC_LUMA_BITS, DC_LUMA_VALS)
        writeDht(out, 0x10, AC_LUMA_BITS, AC_LUMA_VALS)
        writeDht(out, 0x01, DC_CHROMA_BITS, DC_CHROMA_VALS)
        writeDht(out, 0x11, AC_CHROMA_BITS, AC_CHROMA_VALS)

        // SOS
        writeSos(out)

        val writer = JpegBitWriter(out)
        val yBlock = FloatArray(64)
        val cbBlock = FloatArray(64)
        val crBlock = FloatArray(64)
        val dctTmp = FloatArray(64)
        val dctOut = FloatArray(64)
        val zzQuant = IntArray(64)

        var prevDcY = 0
        var prevDcCb = 0
        var prevDcCr = 0

        val maxX = width - 1
        val maxY = height - 1

        var by = 0
        while (by < height) {
            var bx = 0
            while (bx < width) {
                var idx = 0
                for (dy in 0 until 8) {
                    val py = (by + dy).coerceAtMost(maxY)
                    val rowOff = py * width
                    for (dx in 0 until 8) {
                        val px = (bx + dx).coerceAtMost(maxX)
                        val argb = argbPixels[rowOff + px]
                        val r = ((argb ushr 16) and 0xFF).toFloat()
                        val g = ((argb ushr 8) and 0xFF).toFloat()
                        val b = (argb and 0xFF).toFloat()
                        // Full-range ITU-R BT.601 RGB -> YCbCr level-shifted by -128
                        yBlock[idx] = 0.299000f * r + 0.587000f * g + 0.114000f * b - 128f
                        cbBlock[idx] = -0.168736f * r - 0.331264f * g + 0.500000f * b
                        crBlock[idx] = 0.500000f * r - 0.418688f * g - 0.081312f * b
                        idx++
                    }
                }

                prevDcY = encodeBlock(yBlock, dctTmp, dctOut, invLumaQ, zzQuant, prevDcY, dcLumaHuff, acLumaHuff, writer)
                prevDcCb = encodeBlock(cbBlock, dctTmp, dctOut, invChromaQ, zzQuant, prevDcCb, dcChromaHuff, acChromaHuff, writer)
                prevDcCr = encodeBlock(crBlock, dctTmp, dctOut, invChromaQ, zzQuant, prevDcCr, dcChromaHuff, acChromaHuff, writer)

                bx += 8
            }
            by += 8
        }

        writer.flushToByteBoundary()

        // EOI
        out.write(0xFF)
        out.write(0xD9)
        out.flush()
    }

    /**
     * Parses SOF0 sampling factors from JPEG bytes to verify Chroma 4:4:4 (`0x11, 0x11, 0x11`).
     */
    fun inspectChromaSubsampling(jpegBytes: ByteArray): Triple<Int, Int, Int>? {
        if (jpegBytes.size < 20) return null
        if ((jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) return null
        var pos = 2
        while (pos + 4 < jpegBytes.size) {
            if ((jpegBytes[pos].toInt() and 0xFF) != 0xFF) break
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= jpegBytes.size) break
            val marker = jpegBytes[pos++].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) break
            if (pos + 2 > jpegBytes.size) break
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > jpegBytes.size) break
            if (marker == 0xC0 || marker == 0xC2) {
                val nf = jpegBytes[pos + 7].toInt() and 0xFF
                if (nf >= 3 && pos + 8 + 9 <= jpegBytes.size) {
                    val hv1 = jpegBytes[pos + 9].toInt() and 0xFF
                    val hv2 = jpegBytes[pos + 12].toInt() and 0xFF
                    val hv3 = jpegBytes[pos + 15].toInt() and 0xFF
                    return Triple(hv1, hv2, hv3)
                }
            }
            pos += segLen
        }
        return null
    }

    fun extractExifApp1Segment(jpegBytes: ByteArray): ByteArray? {
        if (jpegBytes.size < 16) return null
        if ((jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) return null
        var pos = 2
        while (pos + 4 < jpegBytes.size) {
            if ((jpegBytes[pos].toInt() and 0xFF) != 0xFF) break
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= jpegBytes.size) break
            val marker = jpegBytes[pos++].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            if (pos + 2 > jpegBytes.size) break
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > jpegBytes.size) break
            if (marker == 0xE1 && segLen > 8) {
                val payloadLen = segLen - 2
                if (jpegBytes[pos + 2] == 'E'.code.toByte() &&
                    jpegBytes[pos + 3] == 'x'.code.toByte() &&
                    jpegBytes[pos + 4] == 'i'.code.toByte() &&
                    jpegBytes[pos + 5] == 'f'.code.toByte()
                ) {
                    return jpegBytes.copyOfRange(pos + 2, pos + 2 + payloadLen)
                }
            }
            pos += segLen
        }
        return null
    }

    private fun encodeBlock(
        src: FloatArray,
        tmp: FloatArray,
        dct: FloatArray,
        invQuant: FloatArray,
        zz: IntArray,
        prevDc: Int,
        dcHuff: HuffmanLookup,
        acHuff: HuffmanLookup,
        writer: JpegBitWriter
    ): Int {
        // 1. Separable 8x8 orthonormal 2D FDCT (rows then columns) via even/odd butterfly
        val ce0 = COS_EVEN[0]; val ce1 = COS_EVEN[1]; val ce2 = COS_EVEN[2]; val ce3 = COS_EVEN[3]
        val co0 = COS_ODD[0]; val co1 = COS_ODD[1]; val co2 = COS_ODD[2]; val co3 = COS_ODD[3]

        for (r in 0 until 8) {
            val o = r shl 3
            val s0 = src[o] + src[o + 7]; val d0 = src[o] - src[o + 7]
            val s1 = src[o + 1] + src[o + 6]; val d1 = src[o + 1] - src[o + 6]
            val s2 = src[o + 2] + src[o + 5]; val d2 = src[o + 2] - src[o + 5]
            val s3 = src[o + 3] + src[o + 4]; val d3 = src[o + 3] - src[o + 4]

            tmp[o] = ce0[0] * s0 + ce0[1] * s1 + ce0[2] * s2 + ce0[3] * s3
            tmp[o + 2] = ce1[0] * s0 + ce1[1] * s1 + ce1[2] * s2 + ce1[3] * s3
            tmp[o + 4] = ce2[0] * s0 + ce2[1] * s1 + ce2[2] * s2 + ce2[3] * s3
            tmp[o + 6] = ce3[0] * s0 + ce3[1] * s1 + ce3[2] * s2 + ce3[3] * s3

            tmp[o + 1] = co0[0] * d0 + co0[1] * d1 + co0[2] * d2 + co0[3] * d3
            tmp[o + 3] = co1[0] * d0 + co1[1] * d1 + co1[2] * d2 + co1[3] * d3
            tmp[o + 5] = co2[0] * d0 + co2[1] * d1 + co2[2] * d2 + co2[3] * d3
            tmp[o + 7] = co3[0] * d0 + co3[1] * d1 + co3[2] * d2 + co3[3] * d3
        }

        for (c in 0 until 8) {
            val s0 = tmp[c] + tmp[56 + c]; val d0 = tmp[c] - tmp[56 + c]
            val s1 = tmp[8 + c] + tmp[48 + c]; val d1 = tmp[8 + c] - tmp[48 + c]
            val s2 = tmp[16 + c] + tmp[40 + c]; val d2 = tmp[16 + c] - tmp[40 + c]
            val s3 = tmp[24 + c] + tmp[32 + c]; val d3 = tmp[24 + c] - tmp[32 + c]

            dct[c] = ce0[0] * s0 + ce0[1] * s1 + ce0[2] * s2 + ce0[3] * s3
            dct[16 + c] = ce1[0] * s0 + ce1[1] * s1 + ce1[2] * s2 + ce1[3] * s3
            dct[32 + c] = ce2[0] * s0 + ce2[1] * s1 + ce2[2] * s2 + ce2[3] * s3
            dct[48 + c] = ce3[0] * s0 + ce3[1] * s1 + ce3[2] * s2 + ce3[3] * s3

            dct[8 + c] = co0[0] * d0 + co0[1] * d1 + co0[2] * d2 + co0[3] * d3
            dct[24 + c] = co1[0] * d0 + co1[1] * d1 + co1[2] * d2 + co1[3] * d3
            dct[40 + c] = co2[0] * d0 + co2[1] * d1 + co2[2] * d2 + co2[3] * d3
            dct[56 + c] = co3[0] * d0 + co3[1] * d1 + co3[2] * d2 + co3[3] * d3
        }

        // 2. Quantize & reorder to zigzag
        for (i in 0 until 64) {
            val nat = ZIGZAG_TO_NATURAL[i]
            val v = dct[nat] * invQuant[nat]
            zz[i] = if (v >= 0f) (v + 0.5f).toInt() else (v - 0.5f).toInt()
        }

        // 3. Encode DC coefficient difference
        val dc = zz[0]
        val dcDiff = dc - prevDc
        val dcCat = bitCategory(dcDiff)
        writer.writeBits(dcHuff.codes[dcCat], dcHuff.lengths[dcCat])
        if (dcCat > 0) {
            val bits = if (dcDiff > 0) dcDiff else dcDiff + ((1 shl dcCat) - 1)
            writer.writeBits(bits, dcCat)
        }

        // 4. Encode AC coefficients with RLE
        var lastNonZero = 63
        while (lastNonZero > 0 && zz[lastNonZero] == 0) lastNonZero--

        var i = 1
        while (i <= lastNonZero) {
            var zeroRun = 0
            while (i <= lastNonZero && zz[i] == 0) {
                zeroRun++
                i++
            }
            while (zeroRun >= 16) {
                // ZRL (0xF0)
                writer.writeBits(acHuff.codes[0xF0], acHuff.lengths[0xF0])
                zeroRun -= 16
            }
            val ac = zz[i]
            val cat = bitCategory(ac)
            val sym = (zeroRun shl 4) or cat
            writer.writeBits(acHuff.codes[sym], acHuff.lengths[sym])
            val bits = if (ac > 0) ac else ac + ((1 shl cat) - 1)
            writer.writeBits(bits, cat)
            i++
        }

        if (lastNonZero < 63) {
            // EOB (0x00)
            writer.writeBits(acHuff.codes[0x00], acHuff.lengths[0x00])
        }

        return dc
    }

    private fun bitCategory(value: Int): Int {
        var v = if (value < 0) -value else value
        var cat = 0
        while (v > 0) {
            cat++
            v = v ushr 1
        }
        return cat.coerceAtMost(11)
    }

    private fun scaleQuantTable(base: IntArray, quality: Int): IntArray {
        val scale = if (quality < 50) (5000 / quality) else (200 - quality * 2)
        return IntArray(64) { i ->
            val v = (base[i] * scale + 50) / 100
            v.coerceIn(1, 255)
        }
    }

    private fun writeApp0Jfif(out: OutputStream) {
        val app0 = byteArrayOf(
            0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10,
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
            0x01, 0x01, // JFIF 1.01
            0x00,       // density units: none
            0x00, 0x01, // Xdensity = 1
            0x00, 0x01, // Ydensity = 1
            0x00, 0x00  // thumbnail 0x0
        )
        out.write(app0)
    }

    private fun writeDqt(out: OutputStream, tableId: Int, naturalTable: IntArray) {
        out.write(0xFF)
        out.write(0xDB)
        out.write(0x00)
        out.write(67) // 2 + 1 + 64
        out.write(tableId and 0x0F)
        for (i in 0 until 64) {
            out.write(naturalTable[ZIGZAG_TO_NATURAL[i]] and 0xFF)
        }
    }

    private fun writeSof0Chroma444(out: OutputStream, width: Int, height: Int) {
        out.write(0xFF)
        out.write(0xC0) // SOF0 Baseline DCT
        out.write(0x00)
        out.write(17)   // 8 + 3*3
        out.write(8)    // 8-bit precision
        out.write((height ushr 8) and 0xFF)
        out.write(height and 0xFF)
        out.write((width ushr 8) and 0xFF)
        out.write(width and 0xFF)
        out.write(3)    // 3 components: Y, Cb, Cr
        // Component 1 (Y):  H=1, V=1 (0x11 -> Chroma 4:4:4), Q=0
        out.write(1); out.write(0x11); out.write(0)
        // Component 2 (Cb): H=1, V=1 (0x11 -> Chroma 4:4:4), Q=1
        out.write(2); out.write(0x11); out.write(1)
        // Component 3 (Cr): H=1, V=1 (0x11 -> Chroma 4:4:4), Q=1
        out.write(3); out.write(0x11); out.write(1)
    }

    private fun writeDht(out: OutputStream, tcTh: Int, bits: IntArray, vals: IntArray) {
        val len = 2 + 1 + 16 + vals.size
        out.write(0xFF)
        out.write(0xC4)
        out.write((len ushr 8) and 0xFF)
        out.write(len and 0xFF)
        out.write(tcTh and 0xFF)
        for (b in bits) out.write(b and 0xFF)
        for (v in vals) out.write(v and 0xFF)
    }

    private fun writeSos(out: OutputStream) {
        out.write(0xFF)
        out.write(0xDA)
        out.write(0x00)
        out.write(12)
        out.write(3)
        out.write(1); out.write(0x00) // Y:  DC0 / AC0
        out.write(2); out.write(0x11) // Cb: DC1 / AC1
        out.write(3); out.write(0x11) // Cr: DC1 / AC1
        out.write(0)  // Ss = 0
        out.write(63) // Se = 63
        out.write(0)  // Ah/Al = 0
    }

    private class JpegBitWriter(private val out: OutputStream) {
        private var bitBuf = 0L
        private var bitCount = 0

        fun writeBits(value: Int, numBits: Int) {
            if (numBits <= 0) return
            val mask = (1L shl numBits) - 1L
            bitBuf = (bitBuf shl numBits) or (value.toLong() and mask)
            bitCount += numBits
            while (bitCount >= 8) {
                bitCount -= 8
                val b = ((bitBuf ushr bitCount) and 0xFFL).toInt()
                out.write(b)
                if (b == 0xFF) out.write(0x00) // JPEG byte stuffing
            }
        }

        fun flushToByteBoundary() {
            if (bitCount > 0) {
                val pad = 8 - bitCount
                writeBits((1 shl pad) - 1, pad)
            }
        }
    }
}
