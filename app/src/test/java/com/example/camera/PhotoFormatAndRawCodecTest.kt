package com.example.camera

import android.hardware.camera2.CameraCharacteristics
import com.example.model.RawCompressionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Unit tests verifying:
 * 1) [Jpeg444Encoder] emits valid ISO/IEC 10918-1 Baseline DCT JPEG with true Chroma 4:4:4 (`0x11, 0x11, 0x11`)
 *    and preserves APP1 EXIF payloads.
 * 2) [DngMetadataPatcher.debayerRaw16SamplesToCalibratedRgb] eliminates the green color cast on
 *    raw 14-bit Bayer sensor frames (with both explicit WB and automatic fallback) and preserves
 *    high-bit-depth precision for RAW companion JXL output.
 * 3) [RawDngCompressor] supports UNCOMPRESSED (Tag 259=1), bit-exact LOSSLESS (Tag 259=7 SOF3),
 *    and OPTIMIZED_MINIMAL_LOSS (shot-noise-bounded shadow-exact compression).
 */
class PhotoFormatAndRawCodecTest {

    @Test
    fun `Jpeg444Encoder writes genuine Chroma 4_4_4 SOF0 header and preserves APP1 EXIF`() {
        val w = 32
        val h = 24
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val r = (x * 8).coerceIn(0, 255)
            val g = (y * 10).coerceIn(0, 255)
            val b = ((x + y) * 4).coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val fakeExif = "Exif\u0000\u0000II*\u0000\u0008\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

        val baos = ByteArrayOutputStream()
        Jpeg444Encoder.encodeArgbToStream(
            argbPixels = pixels,
            width = w,
            height = h,
            out = baos,
            quality = 96,
            exifApp1Payload = fakeExif
        )
        val jpeg = baos.toByteArray()

        // Valid SOI (FF D8) and EOI (FF D9)
        assertEquals(0xFF, jpeg[0].toInt() and 0xFF)
        assertEquals(0xD8, jpeg[1].toInt() and 0xFF)
        assertEquals(0xFF, jpeg[jpeg.size - 2].toInt() and 0xFF)
        assertEquals(0xD9, jpeg[jpeg.size - 1].toInt() and 0xFF)

        // Strictly Chroma 4:4:4 -> Y=0x11, Cb=0x11, Cr=0x11
        val subsampling = Jpeg444Encoder.inspectChromaSubsampling(jpeg)
        assertNotNull(subsampling)
        assertEquals(Triple(0x11, 0x11, 0x11), subsampling)

        // APP1 EXIF segment preserved cleanly
        val extractedExif = Jpeg444Encoder.extractExifApp1Segment(jpeg)
        assertNotNull(extractedExif)
        assertTrue(fakeExif.contentEquals(extractedExif!!))
    }

    @Test
    fun `RAW 14-bit companion debayer eliminates green cast on neutral Bayer scene`() {
        val w = 64
        val h = 64
        val black = 1024f
        val white = 16383
        // Simulate real 14-bit OV50X/LYT-900 RGGB raw frame of a neutral gray target where
        // Green has ~2x higher quantum efficiency than Red and ~1.6x higher than Blue.
        val raw = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val isEvenY = (y and 1) == 0
                val isEvenX = (x and 1) == 0
                raw[y * w + x] = when {
                    isEvenY && isEvenX -> 4100 // R (~3076 above black)
                    !isEvenY && !isEvenX -> 4870 // B (~3846 above black)
                    else -> 7176 // G (~6152 above black = 2.0x Red!)
                }
            }
        }

        // Case 1: With explicit camera WB gains (R=2.0, G=1.0, B=1.6)
        val withMetaWb = DngMetadataPatcher.debayerRaw16SamplesToCalibratedRgb(
            rawSamples = raw,
            width = w,
            height = h,
            cfaArrangement = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB,
            blackLevels = floatArrayOf(black, black, black, black),
            whiteLevel = white,
            metadataWbGains = floatArrayOf(2.0f, 1.0f, 1.6f),
            targetBitsPerChannel = 14
        )
        val mid = (withMetaWb.width * withMetaWb.height) / 2
        assertEquals(14, withMetaWb.bitsPerChannel)
        assertTrue(
            "Expected neutral R≈G (no green tint), got R=${withMetaWb.r[mid]} G=${withMetaWb.g[mid]}",
            abs(withMetaWb.r[mid] - withMetaWb.g[mid]) < 0.03f
        )
        assertTrue(
            "Expected neutral B≈G (no green tint), got B=${withMetaWb.b[mid]} G=${withMetaWb.g[mid]}",
            abs(withMetaWb.b[mid] - withMetaWb.g[mid]) < 0.03f
        )

        // Case 2: Without metadata WB (Gray-World fallback still prevents green cast!)
        val withFallbackWb = DngMetadataPatcher.debayerRaw16SamplesToCalibratedRgb(
            rawSamples = raw,
            width = w,
            height = h,
            cfaArrangement = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB,
            blackLevels = floatArrayOf(black, black, black, black),
            whiteLevel = white,
            metadataWbGains = null,
            targetBitsPerChannel = 14
        )
        assertTrue(
            "Fallback WB must keep R≈G, got R=${withFallbackWb.r[mid]} G=${withFallbackWb.g[mid]}",
            abs(withFallbackWb.r[mid] - withFallbackWb.g[mid]) < 0.03f
        )
        assertTrue(
            "Fallback WB must keep B≈G, got B=${withFallbackWb.b[mid]} G=${withFallbackWb.g[mid]}",
            abs(withFallbackWb.b[mid] - withFallbackWb.g[mid]) < 0.03f
        )
    }

    @Test
    fun `RawDngCompressor verifies Uncompressed, bit-exact Lossless JPEG, and Optimized Minimal-Loss modes`() {
        val w = 64
        val h = 48
        val black = 1024
        val white = 16383
        val samples = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // Smooth sensor ramp from deep shadow (black+10) to bright highlight + subtle photon noise
            val base = black + ((x * 180 + y * 90) % 13000)
            val noise = ((x * 7 + y * 13) % 7) - 3
            (base + noise).coerceIn(black, white)
        }
        val uncompressedDng = buildMinimalUncompressedCfaDng(w, h, samples)

        // 1. UNCOMPRESSED stays untouched (Tag 259 = 1)
        val (uncompOut, uncompRes) = RawDngCompressor.compressDngBytes(
            uncompressedDng,
            RawCompressionMode.UNCOMPRESSED,
            black.toFloat(),
            white
        )
        assertFalse(uncompRes.applied)
        assertEquals(1, uncompRes.compressionTag)
        assertEquals(uncompressedDng.size, uncompOut.size)

        // 2. LOSSLESS encodes as Tag 259 = 7 (SOF3), shrinks file, and round-trips 100% BIT-EXACT!
        val (losslessOut, losslessRes) = RawDngCompressor.compressDngBytes(
            uncompressedDng,
            RawCompressionMode.LOSSLESS,
            black.toFloat(),
            white
        )
        assertTrue(losslessRes.applied)
        assertEquals(7, losslessRes.compressionTag)
        assertTrue("Lossless DNG should be smaller than uncompressed", losslessOut.size < uncompressedDng.size)

        // Extract the compressed strip and decode back via ITU-T T.81 SOF3 decoder
        val stripStart = readTagLong(losslessOut, 0x0111)
        val stripLen = readTagLong(losslessOut, 0x0117)
        val stripBytes = losslessOut.copyOfRange(stripStart, stripStart + stripLen)
        val decoded = RawDngCompressor.decodeLosslessJpegBayer16(stripBytes)
        assertNotNull(decoded)
        assertEquals(w to h, decoded!!.second)
        assertTrue("Lossless JPEG must match every 16-bit Bayer pixel bit-for-bit", samples.contentEquals(decoded.first))

        // 3. OPTIMIZED_MINIMAL_LOSS compresses even further while preserving deep shadows 100% bit-exact
        val (optOut, optRes) = RawDngCompressor.compressDngBytes(
            uncompressedDng,
            RawCompressionMode.OPTIMIZED_MINIMAL_LOSS,
            black.toFloat(),
            white
        )
        assertTrue(optRes.applied)
        assertEquals(7, optRes.compressionTag)
        assertTrue("Optimized DNG must shrink vs uncompressed", optOut.size < uncompressedDng.size)
        assertTrue("Optimized DNG should be <= lossless size", optOut.size <= losslessOut.size)

        val optStripStart = readTagLong(optOut, 0x0111)
        val optStripLen = readTagLong(optOut, 0x0117)
        val optDecoded = RawDngCompressor.decodeLosslessJpegBayer16(
            optOut.copyOfRange(optStripStart, optStripStart + optStripLen)
        )!!
        for (i in samples.indices) {
            val orig = samples[i]
            val rec = optDecoded.first[i]
            if (orig - black < 600) {
                assertEquals("Deep shadows must remain 100% bit-exact at idx=$i", orig, rec)
            } else {
                assertTrue("Highlight delta must stay <= 4 ADU (<0.03% of 14-bit), got ${abs(orig - rec)}", abs(orig - rec) <= 4)
            }
        }
    }

    private fun buildMinimalUncompressedCfaDng(width: Int, height: Int, samples: IntArray): ByteArray {
        val entryCount = 9
        val ifdOffset = 8
        val stripOffset = ifdOffset + 2 + entryCount * 12 + 4
        val stripByteCount = width * height * 2
        val totalSize = stripOffset + stripByteCount
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

        // TIFF Little-Endian header
        buf.put('I'.code.toByte()); buf.put('I'.code.toByte())
        buf.putShort(42)
        buf.putInt(ifdOffset)

        // IFD0 with 9 tags
        buf.putShort(entryCount.toShort())
        fun putTag(tag: Int, type: Int, count: Int, value: Int) {
            buf.putShort(tag.toShort())
            buf.putShort(type.toShort())
            buf.putInt(count)
            if (type == 3 && count == 1) {
                buf.putShort(value.toShort())
                buf.putShort(0)
            } else {
                buf.putInt(value)
            }
        }
        putTag(0x0100, 4, 1, width)         // ImageWidth
        putTag(0x0101, 4, 1, height)        // ImageLength
        putTag(0x0102, 3, 1, 16)            // BitsPerSample
        putTag(0x0103, 3, 1, 1)             // Compression = 1 (Uncompressed)
        putTag(0x0106, 3, 1, 32803)         // PhotometricInterpretation = CFA
        putTag(0x0111, 4, 1, stripOffset)   // StripOffsets
        putTag(0x0115, 3, 1, 1)             // SamplesPerPixel
        putTag(0x0116, 4, 1, height)        // RowsPerStrip
        putTag(0x0117, 4, 1, stripByteCount)// StripByteCounts
        buf.putInt(0) // next IFD = 0

        for (s in samples) {
            buf.putShort((s and 0xFFFF).toShort())
        }
        return buf.array()
    }

    private fun readTagLong(dng: ByteArray, targetTag: Int): Int {
        val buf = ByteBuffer.wrap(dng).order(ByteOrder.LITTLE_ENDIAN)
        val ifdOff = buf.getInt(4)
        val count = buf.getShort(ifdOff).toInt() and 0xFFFF
        for (i in 0 until count) {
            val base = ifdOff + 2 + i * 12
            val tag = buf.getShort(base).toInt() and 0xFFFF
            if (tag == targetTag) return buf.getInt(base + 8)
        }
        error("Tag 0x${targetTag.toString(16)} not found")
    }
}
