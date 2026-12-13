package com.example.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.media.Image
import android.util.Log
import com.example.model.FormatNoiseReductionConfig
import com.example.model.LensProfile
import com.example.model.NoiseReductionMethod
import com.example.model.RawBitDepth
import com.example.model.RawVideoContainer
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private data class QueuedRawFrame(
    val frameIndex: Int,
    val timestampNs: Long,
    val iso: Int,
    val exposureNs: Long,
    val width: Int,
    val height: Int,
    val sourceFormat: Int,
    val rawBytes: ByteArray
)

class RawVideoRecorder {

    companion object {
        private const val TAG = "RawVideoRecorder"
        private const val QUEUE_CAPACITY = 24

        /**
         * Determines the sensor's native LSB-aligned bit depth from its profile white level.
         * Verified on Xiaomi 17 Ultra: 16383 -> 14-bit LSB, 4095 -> 12-bit LSB, 1023 -> 10-bit LSB.
         */
        fun resolveSourceEffectiveBits(customWhiteLevel: Float): Int = when {
            customWhiteLevel >= 32768f -> 16
            customWhiteLevel >= 8192f -> 14
            customWhiteLevel >= 2048f -> 12
            else -> 10
        }

        /**
         * LSB-aware Bayer bit-depth packer for unpacked 16-bit `ImageFormat.RAW_SENSOR` frames.
         * Shifts down ONLY by `(sourceEffectiveBits - bitDepth.bits).coerceAtLeast(0)` and clamps
         * instead of wrapping or assuming MSB-aligned 16-bit input (preventing the 4–6 stop
         * dynamic range loss observed on LSB-aligned Qualcomm CamX RAW_SENSOR streams).
         */
        fun packBayerBits(
            src16: ByteArray,
            bitDepth: RawBitDepth,
            sourceEffectiveBits: Int = 14
        ): ByteArray {
            if (bitDepth == RawBitDepth.BIT_16 || src16.size < 8) return src16
            val pixelCount = src16.size / 2
            val shiftDown = (sourceEffectiveBits.coerceIn(10, 16) - bitDepth.bits).coerceAtLeast(0)

            return when (bitDepth) {
                RawBitDepth.BIT_12 -> {
                    val outSize = (pixelCount * 3) / 2
                    val dst = ByteArray(outSize)
                    var si = 0
                    var di = 0
                    while (si + 3 < src16.size && di + 2 < dst.size) {
                        val raw0 = (src16[si].toInt() and 0xFF) or ((src16[si + 1].toInt() and 0xFF) shl 8)
                        val raw1 = (src16[si + 2].toInt() and 0xFF) or ((src16[si + 3].toInt() and 0xFF) shl 8)
                        val p0 = (raw0 shr shiftDown).coerceIn(0, 0x0FFF)
                        val p1 = (raw1 shr shiftDown).coerceIn(0, 0x0FFF)
                        dst[di] = (p0 and 0xFF).toByte()
                        dst[di + 1] = (((p0 shr 8) and 0x0F) or ((p1 and 0x0F) shl 4)).toByte()
                        dst[di + 2] = ((p1 shr 4) and 0xFF).toByte()
                        si += 4
                        di += 3
                    }
                    dst
                }

                RawBitDepth.BIT_10 -> {
                    val outSize = (pixelCount * 5) / 4
                    val dst = ByteArray(outSize)
                    var si = 0
                    var di = 0
                    while (si + 7 < src16.size && di + 4 < dst.size) {
                        val p0 = (((src16[si].toInt() and 0xFF) or ((src16[si + 1].toInt() and 0xFF) shl 8)) shr shiftDown).coerceIn(0, 0x03FF)
                        val p1 = (((src16[si + 2].toInt() and 0xFF) or ((src16[si + 3].toInt() and 0xFF) shl 8)) shr shiftDown).coerceIn(0, 0x03FF)
                        val p2 = (((src16[si + 4].toInt() and 0xFF) or ((src16[si + 5].toInt() and 0xFF) shl 8)) shr shiftDown).coerceIn(0, 0x03FF)
                        val p3 = (((src16[si + 6].toInt() and 0xFF) or ((src16[si + 7].toInt() and 0xFF) shl 8)) shr shiftDown).coerceIn(0, 0x03FF)
                        dst[di] = (p0 shr 2).toByte()
                        dst[di + 1] = (p1 shr 2).toByte()
                        dst[di + 2] = (p2 shr 2).toByte()
                        dst[di + 3] = (p3 shr 2).toByte()
                        dst[di + 4] = ((p0 and 0x3) or ((p1 and 0x3) shl 2) or ((p2 and 0x3) shl 4) or ((p3 and 0x3) shl 6)).toByte()
                        si += 8
                        di += 5
                    }
                    dst
                }

                RawBitDepth.BIT_14 -> {
                    val outSize = (pixelCount * 7) / 4
                    val dst = ByteArray(outSize)
                    var si = 0
                    var di = 0
                    while (si + 7 < src16.size && di + 6 < dst.size) {
                        val p0 = (((src16[si].toInt() and 0xFF) or ((src16[si + 1].toInt() and 0xFF) shl 8)) shr shiftDown).coerceIn(0, 0x3FFF)
                        val p1 = (((src16[si + 2].toInt() and 0xFF) or ((src16[si + 3].toInt() and 0xFF) shl 8)) shr shiftDown).coerceIn(0, 0x3FFF)
                        val p2 = (((src16[si + 4].toInt() and 0xFF) or ((src16[si + 5].toInt() and 0xFF) shl 8)) shr shiftDown).coerceIn(0, 0x3FFF)
                        val p3 = (((src16[si + 6].toInt() and 0xFF) or ((src16[si + 7].toInt() and 0xFF) shl 8)) shr shiftDown).coerceIn(0, 0x3FFF)
                        val packed: Long = p0.toLong() or
                            (p1.toLong() shl 14) or
                            (p2.toLong() shl 28) or
                            (p3.toLong() shl 42)
                        for (b in 0..6) dst[di + b] = ((packed shr (b * 8)) and 0xFFL).toByte()
                        si += 8
                        di += 7
                    }
                    dst
                }

                RawBitDepth.BIT_16 -> src16
            }
        }
    }

    private val isRecording = AtomicBoolean(false)
    private val capturedCount = AtomicInteger(0)
    private val droppedCount = AtomicInteger(0)
    private val totalBytesWritten = AtomicLong(0L)

    private val queue = ArrayBlockingQueue<QueuedRawFrame>(QUEUE_CAPACITY)
    private var writerThread: Thread? = null
    private var startTimeMs = 0L

    private var activeContainer = RawVideoContainer.MCRAW
    private var activeBitDepth = RawBitDepth.BIT_16
    private var activeProfile: LensProfile? = null
    private var sourceEffectiveBits = 14
    private var dngOutputDir: File? = null
    private var mcrawFile: File? = null
    private var activeDenoiseConfig: FormatNoiseReductionConfig = FormatNoiseReductionConfig()

    fun startMcraw(
        outputFile: File,
        profile: LensProfile,
        streamWidth: Int,
        streamHeight: Int,
        streamFps: Int,
        bitDepth: RawBitDepth,
        cfaPattern: Int,
        denoiseConfig: FormatNoiseReductionConfig = FormatNoiseReductionConfig(),
        onStats: (captured: Int, dropped: Int, bytes: Long, mbps: Float, bufPct: Int) -> Unit
    ): Boolean {
        stop()
        activeContainer = RawVideoContainer.MCRAW
        activeBitDepth = bitDepth
        activeProfile = profile
        activeDenoiseConfig = denoiseConfig
        sourceEffectiveBits = resolveSourceEffectiveBits(profile.blackWhiteLevels.customWhiteLevel)
        mcrawFile = outputFile
        capturedCount.set(0)
        droppedCount.set(0)
        totalBytesWritten.set(0L)
        queue.clear()
        startTimeMs = System.currentTimeMillis()
        isRecording.set(true)

        val effectiveSrcBits = sourceEffectiveBits
        writerThread = Thread({
            runCatching {
                DataOutputStream(BufferedOutputStream(FileOutputStream(outputFile), 1024 * 1024)).use { out ->
                    // MCRAW001 Header with actual Open Gate / 8K stream dimensions
                    out.writeBytes("MCRAW001")
                    out.writeInt(streamWidth)
                    out.writeInt(streamHeight)
                    out.writeInt(bitDepth.bits)
                    out.writeInt(cfaPattern)
                    out.writeInt(streamFps)
                    val blacks = profile.blackWhiteLevels.customBlackLevel
                    for (i in 0..3) out.writeFloat(blacks.getOrElse(i) { 1024f })
                    out.writeFloat(profile.blackWhiteLevels.customWhiteLevel)
                    val nameBytes = profile.name.toByteArray(Charsets.UTF_8)
                    out.writeInt(nameBytes.size)
                    out.write(nameBytes)
                    val headerSize = 8 + 20 + 20 + 4 + nameBytes.size
                    totalBytesWritten.addAndGet(headerSize.toLong())

                    val applyMcrawNr = denoiseConfig.enabled &&
                        denoiseConfig.method != NoiseReductionMethod.HARDWARE_ISP &&
                        denoiseConfig.strength > 0.01f
                    val avgBlack = blacks.average().toFloat()
                    val whiteLvl = profile.blackWhiteLevels.customWhiteLevel

                    while (isRecording.get() || queue.isNotEmpty()) {
                        val frame = queue.poll(50L, TimeUnit.MILLISECONDS) ?: continue
                        val preparedBytes = if (applyMcrawNr && frame.sourceFormat == ImageFormat.RAW_SENSOR && frame.rawBytes.size >= frame.width * frame.height * 2) {
                            val pixelCount = frame.width * frame.height
                            val bayer16 = ShortArray(pixelCount)
                            var bi = 0
                            for (i in 0 until pixelCount) {
                                val v = (frame.rawBytes[bi].toInt() and 0xFF) or ((frame.rawBytes[bi + 1].toInt() and 0xFF) shl 8)
                                bayer16[i] = v.toShort()
                                bi += 2
                            }
                            AdvancedImagingPipeline.denoiseBayer16InPlace(
                                bayer16 = bayer16,
                                width = frame.width,
                                height = frame.height,
                                blackLevel = avgBlack,
                                whiteLevel = whiteLvl,
                                config = denoiseConfig
                            )
                            val outBytes = ByteArray(frame.rawBytes.size)
                            bi = 0
                            for (i in 0 until pixelCount) {
                                val v = bayer16[i].toInt() and 0xFFFF
                                outBytes[bi] = (v and 0xFF).toByte()
                                outBytes[bi + 1] = ((v ushr 8) and 0xFF).toByte()
                                bi += 2
                            }
                            outBytes
                        } else {
                            frame.rawBytes
                        }
                        // Only bit-pack unpacked 16-bit RAW_SENSOR frames; preserve RAW10/RAW12/fallback verbatim!
                        val packed = if (frame.sourceFormat == ImageFormat.RAW_SENSOR) {
                            packBayerBits(preparedBytes, bitDepth, effectiveSrcBits)
                        } else {
                            preparedBytes
                        }
                        out.writeInt(frame.frameIndex)
                        out.writeLong(frame.timestampNs)
                        out.writeInt(frame.iso)
                        out.writeLong(frame.exposureNs)
                        out.writeInt(packed.size)
                        out.write(packed)

                        val bytes = totalBytesWritten.addAndGet(28L + packed.size)
                        val elapsedSec = ((System.currentTimeMillis() - startTimeMs) / 1000f).coerceAtLeast(0.1f)
                        val mbPerSec = (bytes / (1024f * 1024f)) / elapsedSec
                        val bufPct = ((queue.size.toFloat() / QUEUE_CAPACITY) * 100f).toInt()
                        onStats(capturedCount.get(), droppedCount.get(), bytes, mbPerSec, bufPct)
                    }
                    out.flush()
                }
            }.onFailure {
                Log.e(TAG, "MCRAW writer error: ${it.message}")
            }
        }, "PhotonLeitzMcrawWriter").apply { start() }
        return true
    }

    fun startDngSequence(
        outputDir: File,
        profile: LensProfile,
        bitDepth: RawBitDepth,
        denoiseConfig: FormatNoiseReductionConfig = FormatNoiseReductionConfig()
    ): Boolean {
        stop()
        activeContainer = RawVideoContainer.DNG_SEQUENCE
        activeBitDepth = bitDepth
        activeProfile = profile
        activeDenoiseConfig = denoiseConfig
        sourceEffectiveBits = resolveSourceEffectiveBits(profile.blackWhiteLevels.customWhiteLevel)
        dngOutputDir = outputDir
        capturedCount.set(0)
        droppedCount.set(0)
        totalBytesWritten.set(0L)
        startTimeMs = System.currentTimeMillis()
        isRecording.set(true)
        return true
    }

    fun enqueueRawImage(
        image: Image,
        characteristics: CameraCharacteristics?,
        captureResult: CaptureResult?,
        onDngStats: (captured: Int, dropped: Int, bytes: Long, mbps: Float, bufPct: Int) -> Unit
    ) {
        if (!isRecording.get()) return
        val idx = capturedCount.incrementAndGet()
        val iso = captureResult?.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100
        val exp = captureResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 10_000_000L

        if (activeContainer == RawVideoContainer.DNG_SEQUENCE) {
            val dir = dngOutputDir ?: return
            if (characteristics != null && captureResult != null) {
                runCatching {
                    val outFile = File(dir, "frame_%06d.dng".format(idx))
                    FileOutputStream(outFile).use { fos ->
                        DngCreator(characteristics, captureResult).use { creator ->
                            creator.writeImage(fos, image)
                        }
                    }
                    // Patch stale HAL WhiteLevel=1023 -> 16383/4095 & BlackLevel on DCG/DSG/DAG profiles
                    val patchStats = DngMetadataPatcher.patchDngFile(outFile, activeProfile, captureResult)
                    if (activeDenoiseConfig.enabled && activeDenoiseConfig.method != NoiseReductionMethod.HARDWARE_ISP) {
                        val bLvl = patchStats?.appliedBlackLevels?.average()?.toFloat()
                            ?: activeProfile?.blackWhiteLevels?.customBlackLevel?.average()?.toFloat() ?: 64f
                        val wLvl = (patchStats?.appliedWhiteLevel
                            ?: activeProfile?.blackWhiteLevels?.customWhiteLevel?.toInt() ?: 16383).toFloat()
                        DngMetadataPatcher.denoiseUncompressedDngInPlace(outFile, bLvl, wLvl, activeDenoiseConfig)
                    }
                    val bytes = totalBytesWritten.addAndGet(outFile.length())
                    val elapsedSec = ((System.currentTimeMillis() - startTimeMs) / 1000f).coerceAtLeast(0.1f)
                    onDngStats(idx, droppedCount.get(), bytes, (bytes / (1024f * 1024f)) / elapsedSec, 15)
                }.onFailure {
                    droppedCount.incrementAndGet()
                }
            }
            return
        }

        val plane: ByteBuffer = image.planes[0].buffer
        val rawCopy = ByteArray(plane.remaining())
        plane.get(rawCopy)
        val item = QueuedRawFrame(
            frameIndex = idx,
            timestampNs = image.timestamp,
            iso = iso,
            exposureNs = exp,
            width = image.width,
            height = image.height,
            sourceFormat = image.format,
            rawBytes = rawCopy
        )
        if (!queue.offer(item)) {
            droppedCount.incrementAndGet()
        }
    }

    fun enqueueFallbackFrame(
        width: Int,
        height: Int,
        iso: Int,
        exposureNs: Long,
        payload: ByteArray
    ) {
        if (!isRecording.get() || activeContainer != RawVideoContainer.MCRAW) return
        val idx = capturedCount.incrementAndGet()
        val item = QueuedRawFrame(
            frameIndex = idx,
            timestampNs = System.nanoTime(),
            iso = iso,
            exposureNs = exposureNs,
            width = width,
            height = height,
            sourceFormat = ImageFormat.YUV_420_888,
            rawBytes = payload
        )
        if (!queue.offer(item)) {
            droppedCount.incrementAndGet()
        }
    }

    fun stop(): Triple<Int, Int, Long> {
        isRecording.set(false)
        runCatching { writerThread?.join(2500L) }
        writerThread = null
        queue.clear()
        return Triple(capturedCount.get(), droppedCount.get(), totalBytesWritten.get())
    }
}
