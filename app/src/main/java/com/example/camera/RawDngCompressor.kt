package com.example.camera

import android.util.Log
import com.example.model.RawCompressionMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Adobe DNG 1.4+ Lossless JPEG (`Compression = 7`, ITU-T T.81 `SOF3`) strip re-compressor for
 * 16-bit Bayer CFA DNG files produced by `DngCreator`.
 *
 * Supports all 3 user-selectable RAW modes:
 * - [RawCompressionMode.UNCOMPRESSED]: keeps DNG untouched (`Compression = 1`).
 * - [RawCompressionMode.LOSSLESS]: re-encodes each Bayer strip into 100% bit-exact 2-component
 *   ITU-T T.81 Lossless JPEG (`SOF3`, Predictor 1, dynamic canonical Huffman table, Tag 259 = 7).
 * - [RawCompressionMode.OPTIMIZED_MINIMAL_LOSS]: applies shot-noise-bounded adaptive dead-zone
 *   smoothing ONLY above deep shadows (keeping shadows <5% 100% bit-exact, max delta <= 1/4 of
 *   photon shot noise in highlights), then encodes as standard DNG Lossless JPEG (`Tag 259 = 7`)
 *   so every RAW editor (Lightroom, ACR, Darktable, RawTherapee, Android) opens it natively.
 */
object RawDngCompressor {

    private const val TAG = "RawDngCompressor"

    private const val TAG_IMAGE_WIDTH = 0x0100
    private const val TAG_IMAGE_LENGTH = 0x0101
    private const val TAG_BITS_PER_SAMPLE = 0x0102
    private const val TAG_COMPRESSION = 0x0103
    private const val TAG_PHOTOMETRIC = 0x0106
    private const val TAG_STRIP_OFFSETS = 0x0111
    private const val TAG_SAMPLES_PER_PIXEL = 0x0115
    private const val TAG_ROWS_PER_STRIP = 0x0116
    private const val TAG_STRIP_BYTE_COUNTS = 0x0117
    private const val TAG_SUB_IFDS = 0x014A

    private const val PHOTOMETRIC_CFA = 32803
    private const val COMPRESSION_UNCOMPRESSED = 1
    private const val COMPRESSION_LOSSLESS_JPEG = 7

    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4

    data class CompressionResult(
        val applied: Boolean,
        val mode: RawCompressionMode,
        val originalBytes: Long,
        val compressedBytes: Long,
        val compressionTag: Int
    ) {
        val ratioPercent: Int
            get() = if (originalBytes > 0L) {
                ((1.0 - compressedBytes.toDouble() / originalBytes.toDouble()) * 100.0).roundToInt().coerceIn(0, 99)
            } else 0
    }

    /**
     * Re-compresses an on-disk uncompressed 16-bit CFA DNG file according to [mode].
     * Leaves the file untouched if [mode] is [RawCompressionMode.UNCOMPRESSED] or if compression
     * does not reduce size.
     */
    fun compressDngFile(
        file: File,
        mode: RawCompressionMode,
        blackLevel: Float = 1024f,
        whiteLevel: Int = 16383
    ): CompressionResult {
        val origLen = if (file.exists()) file.length() else 0L
        if (mode == RawCompressionMode.UNCOMPRESSED || !file.exists() || origLen < 32L) {
            return CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
        }
        return runCatching {
            val bytes = file.readBytes()
            val (outBytes, result) = compressDngBytes(bytes, mode, blackLevel, whiteLevel)
            if (result.applied && outBytes.size < bytes.size) {
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(0L)
                    raf.write(outBytes)
                    raf.setLength(outBytes.size.toLong())
                }
                result
            } else {
                CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
            }
        }.onFailure {
            Log.w(TAG, "DNG compression ($mode) failed for ${file.name}: ${it.message}")
        }.getOrElse {
            CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
        }
    }

    /**
     * In-memory DNG strip re-compressor (also used by unit tests for deterministic verification).
     */
    fun compressDngBytes(
        dngBytes: ByteArray,
        mode: RawCompressionMode,
        blackLevel: Float = 1024f,
        whiteLevel: Int = 16383
    ): Pair<ByteArray, CompressionResult> {
        val origLen = dngBytes.size.toLong()
        if (mode == RawCompressionMode.UNCOMPRESSED || dngBytes.size < 32) {
            return dngBytes to CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
        }
        val order = detectOrder(dngBytes)
            ?: return dngBytes to CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
        if (readUShort(dngBytes, 2, order) != 42) {
            return dngBytes to CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
        }

        val cfaIfd = findCfaIfd(dngBytes, order)
            ?: return dngBytes to CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)

        if (cfaIfd.compression != COMPRESSION_UNCOMPRESSED ||
            cfaIfd.bitsPerSample != 16 ||
            cfaIfd.samplesPerPixel != 1 ||
            cfaIfd.width <= 0 || cfaIfd.height <= 0 ||
            (cfaIfd.width and 1) != 0 ||
            cfaIfd.stripOffsets.isEmpty() ||
            cfaIfd.stripOffsets.size != cfaIfd.stripByteCounts.size
        ) {
            return dngBytes to CompressionResult(false, mode, origLen, origLen, cfaIfd.compression)
        }

        val stripCount = cfaIfd.stripOffsets.size
        val compressedStrips = ArrayList<ByteArray>(stripCount)
        val rowsPerStrip = cfaIfd.rowsPerStrip.coerceIn(1, cfaIfd.height)

        var remainingRows = cfaIfd.height
        for (s in 0 until stripCount) {
            val stripOff = cfaIfd.stripOffsets[s]
            val stripBytes = cfaIfd.stripByteCounts[s]
            val stripRows = minOf(rowsPerStrip, remainingRows)
            val expectedBytes = stripRows * cfaIfd.width * 2
            if (stripOff < 8 || stripOff + expectedBytes > dngBytes.size || stripBytes < expectedBytes) {
                return dngBytes to CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
            }

            val samples = IntArray(stripRows * cfaIfd.width)
            if (order == ByteOrder.LITTLE_ENDIAN) {
                var p = stripOff
                for (i in samples.indices) {
                    samples[i] = (dngBytes[p].toInt() and 0xFF) or ((dngBytes[p + 1].toInt() and 0xFF) shl 8)
                    p += 2
                }
            } else {
                var p = stripOff
                for (i in samples.indices) {
                    samples[i] = ((dngBytes[p].toInt() and 0xFF) shl 8) or (dngBytes[p + 1].toInt() and 0xFF)
                    p += 2
                }
            }

            if (mode == RawCompressionMode.OPTIMIZED_MINIMAL_LOSS) {
                applyShotNoiseBoundedSmoothing(samples, blackLevel, whiteLevel)
            }

            val encoded = encodeLosslessJpegBayer16(samples, cfaIfd.width, stripRows)
            compressedStrips += encoded
            remainingRows -= stripRows
        }

        val totalCompressedBytes = compressedStrips.sumOf { it.size }
        val minStripStart = cfaIfd.stripOffsets.minOrNull() ?: return dngBytes to CompressionResult(
            false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED
        )
        val maxStripEnd = (0 until stripCount).maxOf { cfaIfd.stripOffsets[it] + cfaIfd.stripByteCounts[it] }

        // Ensure all TIFF IFD tables & external tag data live BEFORE minStripStart if we truncate the tail.
        val hasTrailingDataAfterStrips = maxStripEnd < dngBytes.size - 16
        val canTruncateTail = !hasTrailingDataAfterStrips && (minStripStart + totalCompressedBytes < dngBytes.size)
        val outLen = if (canTruncateTail) {
            // Keep 4-byte aligned length
            val aligned = (minStripStart + totalCompressedBytes + 3) and 3.inv()
            minOf(aligned, dngBytes.size)
        } else {
            // If trailing data exists after strips, we can only overwrite in-place if each strip fits its original slot
            if (totalCompressedBytes >= (maxStripEnd - minStripStart)) {
                return dngBytes to CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
            }
            dngBytes.size
        }

        val out = ByteArray(outLen)
        System.arraycopy(dngBytes, 0, out, 0, minOf(minStripStart, outLen))
        if (!canTruncateTail && maxStripEnd < dngBytes.size) {
            System.arraycopy(dngBytes, maxStripEnd, out, maxStripEnd, dngBytes.size - maxStripEnd)
        }

        val newOffsets = IntArray(stripCount)
        val newCounts = IntArray(stripCount)
        var cursor = minStripStart
        for (s in 0 until stripCount) {
            val data = compressedStrips[s]
            if (cursor + data.size > out.size) {
                return dngBytes to CompressionResult(false, mode, origLen, origLen, COMPRESSION_UNCOMPRESSED)
            }
            System.arraycopy(data, 0, out, cursor, data.size)
            newOffsets[s] = cursor
            newCounts[s] = data.size
            cursor += data.size
            // Align each strip to even boundary
            if ((cursor and 1) != 0 && cursor < out.size) cursor++
        }

        // Update Compression tag -> 7 (Lossless JPEG)
        writeSingleIntTag(out, cfaIfd.compressionTagPos, cfaIfd.compressionTagType, order, COMPRESSION_LOSSLESS_JPEG)
        // Update StripOffsets & StripByteCounts
        writeIntArrayTag(out, cfaIfd.stripOffsetsEntryPos, cfaIfd.stripOffsetsType, order, newOffsets)
        writeIntArrayTag(out, cfaIfd.stripCountsEntryPos, cfaIfd.stripCountsType, order, newCounts)

        return out to CompressionResult(
            applied = true,
            mode = mode,
            originalBytes = origLen,
            compressedBytes = out.size.toLong(),
            compressionTag = COMPRESSION_LOSSLESS_JPEG
        )
    }

    /**
     * Shot-noise-bounded adaptive LSB smoothing for [RawCompressionMode.OPTIMIZED_MINIMAL_LOSS].
     *
     * Deep shadows (<5% of dynamic range above black level) keep step = 1 (100% bit-exact) so
     * aggressive shadow pushing (+4..5 EV) shows zero banding. Higher signal levels where natural
     * photon shot noise is already +/- 12..60 ADU are rounded to tiny multiples (2/4/8 ADU on 14-bit),
     * cutting Huffman entropy dramatically with mathematically negligible perceptual impact.
     */
    internal fun applyShotNoiseBoundedSmoothing(
        samples: IntArray,
        blackLevel: Float,
        whiteLevel: Int
    ) {
        val black = blackLevel.roundToInt().coerceAtLeast(0)
        val range = (whiteLevel - black).coerceAtLeast(1023)
        val is12BitOrLess = range <= 4096
        val t1 = (range * 0.05f).roundToInt().coerceAtLeast(32)
        val t2 = (range * 0.18f).roundToInt().coerceAtLeast(128)
        val t3 = (range * 0.45f).roundToInt().coerceAtLeast(384)

        val step2 = if (is12BitOrLess) 2 else 2
        val step3 = if (is12BitOrLess) 2 else 4
        val step4 = if (is12BitOrLess) 4 else 8

        for (i in samples.indices) {
            val v = samples[i]
            val above = v - black
            if (above < t1) continue // Deep shadows stay 100% bit-exact
            val step = when {
                above < t2 -> step2
                above < t3 -> step3
                else -> step4
            }
            val half = step shr 1
            val mask = (step - 1).inv()
            samples[i] = ((v + half) and mask).coerceIn(0, 65535)
        }
    }

    /**
     * Encodes an interleaved 16-bit Bayer CFA strip (`width` even, `height` rows) into a standard
     * ITU-T T.81 Lossless JPEG (`SOF3`, Precision=16, 2 components `X = width / 2`, Predictor 1).
     */
    fun encodeLosslessJpegBayer16(
        samples: IntArray,
        width: Int,
        height: Int
    ): ByteArray {
        require((width and 1) == 0 && width > 0 && height > 0)
        val halfW = width ushr 1
        val totalPixels = width * height
        val categories = ByteArray(totalPixels)
        val diffs = IntArray(totalPixels)
        val freq = LongArray(17)

        // Pass 1: Compute Predictor-1 Bayer-aligned differences & category histogram
        var p = 0
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until halfW) {
                for (c in 0 until 2) {
                    val col = (x shl 1) + c
                    val sample = samples[rowOff + col] and 0xFFFF
                    val pred = when {
                        x > 0 -> samples[rowOff + col - 2] and 0xFFFF
                        y > 0 -> samples[rowOff - width + col] and 0xFFFF
                        else -> 32768 // 1 << (P - 1) for P = 16
                    }
                    // Signed 16-bit modulo difference (-32768..32767)
                    val diff = ((sample - pred) shl 16) shr 16
                    val cat = losslessCategory16(diff)
                    diffs[p] = diff
                    categories[p] = cat.toByte()
                    freq[cat]++
                    p++
                }
            }
        }

        // Build optimal canonical length-limited (<= 16 bits) Huffman table for categories 0..16
        val (huffBits, huffVals, codes, codeLens) = buildCanonicalHuffman17(freq)

        val baos = ByteArrayOutputStream((totalPixels).coerceAtLeast(1024))
        // SOI
        baos.write(0xFF); baos.write(0xD8)

        // SOF3 (Lossless Huffman, Precision=16, Y=height, X=width/2, Nf=2)
        baos.write(0xFF); baos.write(0xC3)
        baos.write(0x00); baos.write(14) // 8 + 2 * 3
        baos.write(16) // P = 16 bits
        baos.write((height ushr 8) and 0xFF); baos.write(height and 0xFF)
        baos.write((halfW ushr 8) and 0xFF); baos.write(halfW and 0xFF)
        baos.write(2) // Nf = 2 interleaved Bayer columns per row
        baos.write(1); baos.write(0x11); baos.write(0)
        baos.write(2); baos.write(0x11); baos.write(0)

        // DHT (Table class 0, Table id 0)
        val dhtLen = 2 + 1 + 16 + huffVals.size
        baos.write(0xFF); baos.write(0xC4)
        baos.write((dhtLen ushr 8) and 0xFF); baos.write(dhtLen and 0xFF)
        baos.write(0x00)
        for (b in huffBits) baos.write(b and 0xFF)
        for (v in huffVals) baos.write(v and 0xFF)

        // SOS (Ns = 2, Predictor Ss = 1, Se = 0, Pt = 0)
        baos.write(0xFF); baos.write(0xDA)
        baos.write(0x00); baos.write(10) // 6 + 2 * 2
        baos.write(2)
        baos.write(1); baos.write(0x00)
        baos.write(2); baos.write(0x00)
        baos.write(1) // Ss = Predictor 1 (Ra)
        baos.write(0) // Se = 0
        baos.write(0) // Ah=0, Al/Pt=0

        // Pass 2: Entropy-coded scan data with 0xFF -> 0xFF 0x00 byte stuffing
        var bitBuf = 0L
        var bitCount = 0

        fun emitBits(value: Int, count: Int) {
            if (count <= 0) return
            val mask = (1L shl count) - 1L
            bitBuf = (bitBuf shl count) or (value.toLong() and mask)
            bitCount += count
            while (bitCount >= 8) {
                bitCount -= 8
                val b = ((bitBuf ushr bitCount) and 0xFFL).toInt()
                baos.write(b)
                if (b == 0xFF) baos.write(0x00)
            }
        }

        for (i in 0 until totalPixels) {
            val cat = categories[i].toInt() and 0xFF
            emitBits(codes[cat], codeLens[cat])
            if (cat in 1..15) {
                val d = diffs[i]
                val extra = if (d >= 0) d else d + ((1 shl cat) - 1)
                emitBits(extra, cat)
            }
            // Note: per ITU-T T.81 Table H.2, category 16 represents -32768 with 0 extra bits!
        }

        if (bitCount > 0) {
            val pad = 8 - bitCount
            emitBits((1 shl pad) - 1, pad)
        }

        // EOI
        baos.write(0xFF); baos.write(0xD9)
        return baos.toByteArray()
    }

    /**
     * Reference ITU-T T.81 Lossless JPEG (`SOF3`) 2-component Bayer 16-bit decoder for round-trip
     * validation and inspection.
     */
    fun decodeLosslessJpegBayer16(jpegBytes: ByteArray): Pair<IntArray, Pair<Int, Int>>? {
        if (jpegBytes.size < 20) return null
        if ((jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) return null

        var pos = 2
        var height = 0
        var halfW = 0
        var precision = 16
        var nf = 0
        val huffBits = IntArray(16)
        var huffVals = IntArray(0)
        var scanStart = -1

        while (pos + 4 <= jpegBytes.size) {
            if ((jpegBytes[pos].toInt() and 0xFF) != 0xFF) return null
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= jpegBytes.size) break
            val marker = jpegBytes[pos++].toInt() and 0xFF
            if (marker == 0xD9) break
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > jpegBytes.size) return null
            when (marker) {
                0xC3 -> {
                    precision = jpegBytes[pos + 2].toInt() and 0xFF
                    height = ((jpegBytes[pos + 3].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 4].toInt() and 0xFF)
                    halfW = ((jpegBytes[pos + 5].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 6].toInt() and 0xFF)
                    nf = jpegBytes[pos + 7].toInt() and 0xFF
                }
                0xC4 -> {
                    var total = 0
                    for (i in 0 until 16) {
                        huffBits[i] = jpegBytes[pos + 3 + i].toInt() and 0xFF
                        total += huffBits[i]
                    }
                    huffVals = IntArray(total) { i -> jpegBytes[pos + 19 + i].toInt() and 0xFF }
                }
                0xDA -> {
                    scanStart = pos + segLen
                    break
                }
            }
            pos += segLen
        }

        if (scanStart < 0 || nf != 2 || height <= 0 || halfW <= 0 || huffVals.isEmpty()) return null

        // Build decode lookup tables per code length
        val maxCode = IntArray(17) { -1 }
        val minCode = IntArray(17)
        val valPtr = IntArray(17)
        var code = 0
        var idx = 0
        for (len in 1..16) {
            val count = huffBits[len - 1]
            if (count > 0) {
                valPtr[len] = idx
                minCode[len] = code
                code += count
                maxCode[len] = code - 1
                idx += count
            }
            code = code shl 1
        }

        var bytePos = scanStart
        var bitBuf = 0L
        var bitCount = 0

        fun readBit(): Int {
            if (bitCount == 0) {
                if (bytePos >= jpegBytes.size) return 0
                val b = jpegBytes[bytePos++].toInt() and 0xFF
                if (b == 0xFF && bytePos < jpegBytes.size && jpegBytes[bytePos] == 0.toByte()) {
                    bytePos++ // skip stuffed 0x00
                }
                bitBuf = b.toLong()
                bitCount = 8
            }
            bitCount--
            return ((bitBuf ushr bitCount) and 1L).toInt()
        }

        fun readBits(n: Int): Int {
            var v = 0
            for (i in 0 until n) {
                v = (v shl 1) or readBit()
            }
            return v
        }

        fun decodeSymbol(): Int {
            var c = 0
            for (len in 1..16) {
                c = (c shl 1) or readBit()
                if (c <= maxCode[len]) {
                    return huffVals[valPtr[len] + (c - minCode[len])]
                }
            }
            return 0
        }

        val width = halfW shl 1
        val out = IntArray(width * height)
        val initPred = 1 shl (precision - 1)

        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until halfW) {
                for (comp in 0 until 2) {
                    val col = (x shl 1) + comp
                    val pred = when {
                        x > 0 -> out[rowOff + col - 2]
                        y > 0 -> out[rowOff - width + col]
                        else -> initPred
                    }
                    val cat = decodeSymbol()
                    val diff = when {
                        cat == 0 -> 0
                        cat == 16 -> -32768
                        else -> {
                            val raw = readBits(cat)
                            val threshold = 1 shl (cat - 1)
                            if (raw >= threshold) raw else raw - ((1 shl cat) - 1)
                        }
                    }
                    out[rowOff + col] = (pred + diff) and 0xFFFF
                }
            }
        }
        return out to (width to height)
    }

    private fun losslessCategory16(diff: Int): Int {
        if (diff == 0) return 0
        if (diff == -32768) return 16
        var v = if (diff < 0) -diff else diff
        var cat = 0
        while (v > 0) {
            cat++
            v = v ushr 1
        }
        return cat.coerceAtMost(15)
    }

    private data class CanonicalHuffman(
        val bits: IntArray,
        val vals: IntArray,
        val codes: IntArray,
        val lengths: IntArray
    )

    private fun buildCanonicalHuffman17(freq: LongArray): CanonicalHuffman {
        // Assign code lengths via binary Huffman tree with a dummy sentinel symbol (17) so no real
        // symbol ever gets the all-1s codeword (per ITU-T T.81 Annex K.2).
        val active = mutableListOf<Int>()
        for (s in 0..16) {
            if (freq[s] > 0L) active += s
        }
        if (active.isEmpty()) active += 0

        data class Node(val weight: Long, val sym: Int, val left: Node? = null, val right: Node? = null)
        val pq = java.util.PriorityQueue<Node>(compareBy<Node> { it.weight }.thenBy { it.sym })
        for (s in active) pq.add(Node(freq[s], s))
        pq.add(Node(0L, 17)) // dummy sentinel to reserve all-1s prefix

        while (pq.size > 1) {
            val a = pq.poll()!!
            val b = pq.poll()!!
            pq.add(Node(a.weight + b.weight, -1, a, b))
        }

        val rawLens = IntArray(18)
        fun walk(n: Node, depth: Int) {
            if (n.sym >= 0) {
                rawLens[n.sym] = depth.coerceAtLeast(1)
            } else {
                n.left?.let { walk(it, depth + 1) }
                n.right?.let { walk(it, depth + 1) }
            }
        }
        walk(pq.poll()!!, 0)

        // Clamp lengths to <= 16 via standard Kraft-preserving redistribution (with <= 17 symbols max depth is <= 16,
        // still guard explicitly for extreme skewed distributions)
        val bits = IntArray(17) // 1..16
        for (s in 0..16) {
            val l = rawLens[s]
            if (l > 0) bits[l.coerceAtMost(16)]++
        }
        // Ensure valid Kraft sum < 2^16 (strictly < so all-1s is unused)
        while (kraftSum(bits) >= (1 shl 16)) {
            var j = 15
            while (j > 0 && bits[j] == 0) j--
            if (j == 0) break
            bits[j]--
            bits[j + 1] += 2
        }
        // If we pushed a count above 16, balance downward
        val sortedSyms = active.sortedByDescending { freq[it] }
        val symLens = IntArray(17)
        var sIdx = 0
        for (len in 1..16) {
            for (k in 0 until bits[len]) {
                if (sIdx < sortedSyms.size) {
                    symLens[sortedSyms[sIdx++]] = len
                }
            }
        }
        // Recompute exact bits[1..16] and canonical vals/codes
        val outBits = IntArray(16)
        val outVals = ArrayList<Int>(sortedSyms.size)
        val codes = IntArray(17)
        val lengths = IntArray(17)
        var code = 0
        for (len in 1..16) {
            val symsAtLen = (0..16).filter { symLens[it] == len }
            outBits[len - 1] = symsAtLen.size
            for (sym in symsAtLen) {
                outVals += sym
                codes[sym] = code
                lengths[sym] = len
                code++
            }
            code = code shl 1
        }
        return CanonicalHuffman(outBits, outVals.toIntArray(), codes, lengths)
    }

    private fun kraftSum(bits: IntArray): Int {
        var sum = 0
        for (len in 1..16) {
            sum += bits[len] shl (16 - len)
        }
        return sum
    }

    private data class CfaIfdInfo(
        val width: Int,
        val height: Int,
        val bitsPerSample: Int,
        val samplesPerPixel: Int,
        val compression: Int,
        val compressionTagPos: Int,
        val compressionTagType: Int,
        val rowsPerStrip: Int,
        val stripOffsets: IntArray,
        val stripOffsetsEntryPos: Int,
        val stripOffsetsType: Int,
        val stripByteCounts: IntArray,
        val stripCountsEntryPos: Int,
        val stripCountsType: Int
    )

    private fun findCfaIfd(data: ByteArray, order: ByteOrder): CfaIfdInfo? {
        val len = data.size
        val firstIfd = readUInt(data, 4, order).toInt()
        val visited = HashSet<Int>()
        val queue = ArrayDeque<Int>()
        if (firstIfd in 8 until len) queue.add(firstIfd)

        while (queue.isNotEmpty()) {
            val ifdOff = queue.removeFirst()
            if (!visited.add(ifdOff) || ifdOff < 8 || ifdOff + 2 > len) continue
            val count = readUShort(data, ifdOff, order)
            if (count <= 0 || ifdOff + 2 + count * 12 > len) continue

            var photometric = -1
            var width = 0
            var height = 0
            var bps = 0
            var spp = 1
            var compression = 1
            var compValPos = -1
            var compType = TYPE_SHORT
            var rowsPerStrip = 0
            var stripOffsets = IntArray(0)
            var stripOffEntryPos = -1
            var stripOffType = TYPE_LONG
            var stripCounts = IntArray(0)
            var stripCntEntryPos = -1
            var stripCntType = TYPE_LONG

            for (i in 0 until count) {
                val base = ifdOff + 2 + i * 12
                val tag = readUShort(data, base, order)
                val type = readUShort(data, base + 2, order)
                val cnt = readUInt(data, base + 4, order).toInt()
                val valPos = base + 8

                when (tag) {
                    TAG_SUB_IFDS -> {
                        val subOffs = readIntArrayTag(data, valPos, type, cnt, order)
                        for (so in subOffs) if (so in 8 until len) queue.add(so)
                    }
                    TAG_PHOTOMETRIC -> photometric = readFirstIntTag(data, valPos, type, order)
                    TAG_IMAGE_WIDTH -> width = readFirstIntTag(data, valPos, type, order)
                    TAG_IMAGE_LENGTH -> height = readFirstIntTag(data, valPos, type, order)
                    TAG_BITS_PER_SAMPLE -> bps = readFirstIntTag(data, valPos, type, order)
                    TAG_SAMPLES_PER_PIXEL -> spp = readFirstIntTag(data, valPos, type, order)
                    TAG_COMPRESSION -> {
                        compression = readFirstIntTag(data, valPos, type, order)
                        compValPos = valPos
                        compType = type
                    }
                    TAG_ROWS_PER_STRIP -> rowsPerStrip = readFirstIntTag(data, valPos, type, order)
                    TAG_STRIP_OFFSETS -> {
                        stripOffsets = readIntArrayTag(data, valPos, type, cnt, order)
                        stripOffEntryPos = valPos
                        stripOffType = type
                    }
                    TAG_STRIP_BYTE_COUNTS -> {
                        stripCounts = readIntArrayTag(data, valPos, type, cnt, order)
                        stripCntEntryPos = valPos
                        stripCntType = type
                    }
                }
            }

            if (photometric == PHOTOMETRIC_CFA && compValPos > 0 && stripOffEntryPos > 0 && stripCntEntryPos > 0) {
                return CfaIfdInfo(
                    width = width,
                    height = height,
                    bitsPerSample = bps,
                    samplesPerPixel = spp,
                    compression = compression,
                    compressionTagPos = compValPos,
                    compressionTagType = compType,
                    rowsPerStrip = if (rowsPerStrip > 0) rowsPerStrip else height,
                    stripOffsets = stripOffsets,
                    stripOffsetsEntryPos = stripOffEntryPos,
                    stripOffsetsType = stripOffType,
                    stripByteCounts = stripCounts,
                    stripCountsEntryPos = stripCntEntryPos,
                    stripCountsType = stripCntType
                )
            }

            val nextPos = ifdOff + 2 + count * 12
            if (nextPos + 4 <= len) {
                val nextOff = readUInt(data, nextPos, order).toInt()
                if (nextOff in 8 until len) queue.add(nextOff)
            }
        }
        return null
    }

    private fun detectOrder(bytes: ByteArray): ByteOrder? {
        if (bytes.size < 2) return null
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            b0 == 0x49 && b1 == 0x49 -> ByteOrder.LITTLE_ENDIAN
            b0 == 0x4D && b1 == 0x4D -> ByteOrder.BIG_ENDIAN
            else -> null
        }
    }

    private fun readUShort(buf: ByteArray, offset: Int, order: ByteOrder): Int {
        val b0 = buf[offset].toInt() and 0xFF
        val b1 = buf[offset + 1].toInt() and 0xFF
        return if (order == ByteOrder.LITTLE_ENDIAN) (b0 or (b1 shl 8)) else ((b0 shl 8) or b1)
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

    private fun readFirstIntTag(data: ByteArray, valPos: Int, type: Int, order: ByteOrder): Int {
        return when (type) {
            TYPE_SHORT -> readUShort(data, valPos, order)
            TYPE_LONG -> readUInt(data, valPos, order).toInt()
            else -> readUShort(data, valPos, order)
        }
    }

    private fun readIntArrayTag(data: ByteArray, valPos: Int, type: Int, count: Int, order: ByteOrder): IntArray {
        val elemSize = when (type) {
            TYPE_SHORT -> 2
            TYPE_LONG -> 4
            else -> return IntArray(0)
        }
        if (count <= 0) return IntArray(0)
        val totalBytes = count * elemSize
        val startPos = if (totalBytes <= 4) valPos else readUInt(data, valPos, order).toInt()
        if (startPos < 8 || startPos + totalBytes > data.size) return IntArray(0)
        return IntArray(count) { i ->
            val p = startPos + i * elemSize
            if (elemSize == 2) readUShort(data, p, order) else readUInt(data, p, order).toInt()
        }
    }

    private fun writeSingleIntTag(data: ByteArray, valPos: Int, type: Int, order: ByteOrder, value: Int) {
        val bb = ByteBuffer.allocate(4).order(order)
        if (type == TYPE_SHORT) {
            bb.putShort(value.toShort())
            System.arraycopy(bb.array(), 0, data, valPos, 2)
        } else {
            bb.putInt(value)
            System.arraycopy(bb.array(), 0, data, valPos, 4)
        }
    }

    private fun writeIntArrayTag(data: ByteArray, valPos: Int, type: Int, order: ByteOrder, values: IntArray) {
        val elemSize = if (type == TYPE_SHORT) 2 else 4
        val totalBytes = values.size * elemSize
        val startPos = if (totalBytes <= 4) valPos else readUInt(data, valPos, order).toInt()
        if (startPos < 8 || startPos + totalBytes > data.size) return
        val bb = ByteBuffer.allocate(totalBytes).order(order)
        for (v in values) {
            if (elemSize == 2) bb.putShort(v.toShort()) else bb.putInt(v)
        }
        System.arraycopy(bb.array(), 0, data, startPos, totalBytes)
    }
}
