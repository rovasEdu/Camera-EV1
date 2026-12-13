package com.example.camera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface
import com.example.model.HdrVideoStandard
import com.example.model.LogTransferCurve
import com.example.model.VideoCodecPreset
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

class DirectLogEncoder {

    companion object {
        private const val TAG = "DirectLogEncoder"

        fun is8k30EncoderSupported(): Boolean {
            return runCatching {
                val list = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                list.any { info ->
                    if (!info.isEncoder) return@any false
                    info.supportedTypes.any { mime ->
                        if (mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) ||
                            mime.equals("video/apv", ignoreCase = true)
                        ) {
                            val caps = runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
                            caps?.isSizeSupported(7680, 4320) == true
                        } else false
                    }
                }
            }.getOrDefault(false)
        }
    }

    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var drainThread: Thread? = null
    private var videoTrackIndex = -1
    private var muxerStarted = false

    private val isRunning = AtomicBoolean(false)
    private val encodedFrames = AtomicInteger(0)
    private val bytesWritten = AtomicLong(0L)

    var inputSurface: Surface? = null
        private set

    var activeCodecName: String = ""
        private set

    var resolvedWidth: Int = 1920
        private set

    var resolvedHeight: Int = 1440
        private set

    var resolvedFps: Int = 30
        private set

    fun start(
        outputFile: File,
        width: Int,
        height: Int,
        fps: Int,
        preset: VideoCodecPreset?,
        logBitDepth: Int,
        transferCurve: LogTransferCurve,
        hdrVideoStandard: HdrVideoStandard? = null,
        onProgress: (frames: Int, bytes: Long) -> Unit
    ): Boolean {
        stop()
        val effectiveBitDepth = if (hdrVideoStandard != null) 10 else logBitDepth
        val effectiveCurve = hdrVideoStandard?.transferCurve ?: transferCurve
        val candidateMime = when {
            hdrVideoStandard != null -> MediaFormat.MIMETYPE_VIDEO_HEVC
            effectiveBitDepth >= 12 -> "video/apv"
            preset?.videoCodec?.contains("APV", ignoreCase = true) == true -> "video/apv"
            preset?.videoCodec?.contains("H264", ignoreCase = true) == true -> MediaFormat.MIMETYPE_VIDEO_AVC
            else -> MediaFormat.MIMETYPE_VIDEO_HEVC
        }

        val (mime, chosenInfo) = resolveHardwareEncoder(
            preferredName = if (hdrVideoStandard != null) null else preset?.codecName,
            preferredMime = candidateMime,
            logBitDepth = effectiveBitDepth
        )
        val (safeW, safeH) = clampToCodecCapabilities(chosenInfo, mime, width, height)
        val safeFps = if (safeW >= 7000) fps.coerceIn(24, 30) else fps.coerceIn(24, 60)
        val requestedMbps = preset?.bitrateMbps ?: if (safeW >= 7000) 260 else if (mime == "video/apv") 280 else 150
        val bitrateBps = (requestedMbps.coerceIn(20, 480)) * 1_000_000
        val keyFrameSec = ((preset?.keyFrameInterval ?: 30) / safeFps.coerceAtLeast(1)).coerceAtLeast(1)

        resolvedWidth = safeW
        resolvedHeight = safeH
        resolvedFps = safeFps

        return runCatching {
            fun buildFormat(includeProfile: Boolean): MediaFormat =
                MediaFormat.createVideoFormat(mime, safeW, safeH).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                    setInteger(MediaFormat.KEY_FRAME_RATE, safeFps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyFrameSec)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
                        when (effectiveCurve) {
                            LogTransferCurve.HLG -> {
                                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                            }
                            LogTransferCurve.PQ -> {
                                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_ST2084)
                            }
                            LogTransferCurve.APPLE_LOG, LogTransferCurve.ACES_CCT -> {
                                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                            }
                            else -> {
                                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                            }
                        }
                    }
                    if (includeProfile) {
                        resolveSupportedProfile(
                            info = chosenInfo,
                            mime = mime,
                            preset = if (hdrVideoStandard != null) null else preset,
                            logBitDepth = effectiveBitDepth,
                            transferCurve = effectiveCurve,
                            hdrVideoStandard = hdrVideoStandard
                        )?.let { prof ->
                            runCatching { setInteger(MediaFormat.KEY_PROFILE, prof) }
                        }
                    }
                }

            fun instantiateCodec(): MediaCodec = if (chosenInfo != null) {
                runCatching { MediaCodec.createByCodecName(chosenInfo.name) }
                    .getOrElse { MediaCodec.createEncoderByType(mime) }
            } else {
                MediaCodec.createEncoderByType(mime)
            }

            var configuredCodec: MediaCodec? = null
            // Attempt 1: Full hardware codec with validated 10/12-bit profile
            runCatching {
                val c1 = instantiateCodec()
                try {
                    c1.configure(buildFormat(includeProfile = true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    configuredCodec = c1
                } catch (e: Exception) {
                    runCatching { c1.release() }
                    throw e
                }
            }.onFailure { firstErr ->
                Log.w(TAG, "Primary config ($mime ${safeW}x${safeH} w/ profile) failed: ${firstErr.message}, retrying same HW codec without KEY_PROFILE")
                // Attempt 2: Retry the SAME hardware APV / HEVC codec without explicit KEY_PROFILE
                runCatching {
                    val c2 = instantiateCodec()
                    try {
                        c2.configure(buildFormat(includeProfile = false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        configuredCodec = c2
                    } catch (e: Exception) {
                        runCatching { c2.release() }
                        throw e
                    }
                }.onFailure { secondErr ->
                    Log.w(TAG, "Retry ($mime) failed: ${secondErr.message}, falling back to HW AVC")
                    // Attempt 3: Last-resort clamped AVC fallback
                    val (_, avcInfo) = resolveHardwareEncoder(null, MediaFormat.MIMETYPE_VIDEO_AVC, 8)
                    val (fbW, fbH) = clampToCodecCapabilities(avcInfo, MediaFormat.MIMETYPE_VIDEO_AVC, safeW, safeH)
                    resolvedWidth = fbW
                    resolvedHeight = fbH
                    val fallbackFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, fbW, fbH).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps.coerceAtMost(80_000_000))
                        setInteger(MediaFormat.KEY_FRAME_RATE, safeFps.coerceAtMost(30))
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    }
                    val avcCodec = if (avcInfo != null) {
                        runCatching { MediaCodec.createByCodecName(avcInfo.name) }
                            .getOrElse { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }
                    } else {
                        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    }
                    avcCodec.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    configuredCodec = avcCodec
                }
            }

            val activeCodec = configuredCodec ?: return false
            codec = activeCodec
            activeCodecName = activeCodec.name
            inputSurface = activeCodec.createInputSurface()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoTrackIndex = -1
            muxerStarted = false
            encodedFrames.set(0)
            bytesWritten.set(0L)

            activeCodec.start()
            isRunning.set(true)

            drainThread = Thread({
                drainLoop(activeCodec, onProgress)
            }, "PhotonLeitzDirectLogDrain").apply { start() }

            true
        }.onFailure {
            Log.e(TAG, "DirectLogEncoder start error: ${it.message}")
            stop()
        }.getOrDefault(false)
    }

    /**
     * Injects live SMPTE ST 2094-40 (HDR10+) ITU-T T.35 dynamic metadata into the running
     * hardware HEVC Main10 encoder via MediaCodec.PARAMETER_KEY_HDR10_PLUS_INFO (API 29+).
     */
    fun pushHdr10PlusDynamicMetadata(seiPayload: ByteArray): Boolean {
        if (!isRunning.get() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val active = codec ?: return false
        return runCatching {
            val params = Bundle().apply {
                putByteArray(MediaCodec.PARAMETER_KEY_HDR10_PLUS_INFO, seiPayload)
            }
            active.setParameters(params)
            true
        }.getOrDefault(false)
    }

    private fun clampToCodecCapabilities(
        info: MediaCodecInfo?,
        mime: String,
        reqW: Int,
        reqH: Int
    ): Pair<Int, Int> {
        var w = ((reqW / 16) * 16).coerceAtLeast(320)
        var h = ((reqH / 16) * 16).coerceAtLeast(240)
        val caps = runCatching { info?.getCapabilitiesForType(mime)?.videoCapabilities }.getOrNull() ?: return w to h

        if (caps.isSizeSupported(w, h)) return w to h

        val maxW = caps.supportedWidths.upper
        val maxH = caps.supportedHeights.upper
        val scale = min(maxW.toDouble() / w.toDouble(), maxH.toDouble() / h.toDouble()).coerceAtMost(1.0)
        val alignW = caps.widthAlignment.coerceAtLeast(2)
        val alignH = caps.heightAlignment.coerceAtLeast(2)
        w = (((w * scale).toInt() / alignW) * alignW).coerceIn(caps.supportedWidths.lower, maxW)
        h = (((h * scale).toInt() / alignH) * alignH).coerceIn(caps.supportedHeights.lower, maxH)

        // Ensure combined area/size is supported (aspect ratio preserved!)
        var factor = 0.95
        while (!caps.isSizeSupported(w, h) && factor > 0.2) {
            w = (((w * factor).toInt() / alignW) * alignW).coerceAtLeast(caps.supportedWidths.lower)
            h = (((h * factor).toInt() / alignH) * alignH).coerceAtLeast(caps.supportedHeights.lower)
            factor -= 0.1
        }
        return w to h
    }

    private fun drainLoop(activeCodec: MediaCodec, onProgress: (Int, Long) -> Unit) {
        val bufferInfo = MediaCodec.BufferInfo()
        while (isRunning.get()) {
            val outIndex = runCatching { activeCodec.dequeueOutputBuffer(bufferInfo, 12_000L) }
                .getOrDefault(MediaCodec.INFO_TRY_AGAIN_LATER)
            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val m = muxer
                    if (m != null && !muxerStarted) {
                        videoTrackIndex = m.addTrack(activeCodec.outputFormat)
                        m.start()
                        muxerStarted = true
                    }
                }
                outIndex >= 0 -> {
                    val outBuf = activeCodec.getOutputBuffer(outIndex)
                    if (outBuf != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0) {
                        if (muxerStarted && videoTrackIndex >= 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            runCatching { muxer?.writeSampleData(videoTrackIndex, outBuf, bufferInfo) }
                            val f = encodedFrames.incrementAndGet()
                            val b = bytesWritten.addAndGet(bufferInfo.size.toLong())
                            onProgress(f, b)
                        }
                    }
                    runCatching { activeCodec.releaseOutputBuffer(outIndex, false) }
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }
    }

    fun stop(): Pair<Int, Long> {
        val wasRunning = isRunning.getAndSet(false)
        if (wasRunning) {
            runCatching { codec?.signalEndOfInputStream() }
        }
        runCatching { drainThread?.join(1500L) }
        drainThread = null

        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null

        runCatching { inputSurface?.release() }
        inputSurface = null

        if (muxerStarted) {
            runCatching { muxer?.stop() }
        }
        runCatching { muxer?.release() }
        muxer = null
        muxerStarted = false
        videoTrackIndex = -1

        return encodedFrames.get() to bytesWritten.get()
    }

    private fun resolveSupportedProfile(
        info: MediaCodecInfo?,
        mime: String,
        preset: VideoCodecPreset?,
        logBitDepth: Int,
        transferCurve: LogTransferCurve,
        hdrVideoStandard: HdrVideoStandard? = null
    ): Int? {
        val supportedProfiles = runCatching {
            info?.getCapabilitiesForType(mime)?.profileLevels?.map { it.profile }?.toSet()
        }.getOrNull().orEmpty()

        val requestedPresetProfile = preset?.hardwareProfile
        if (requestedPresetProfile != null && (supportedProfiles.isEmpty() || requestedPresetProfile in supportedProfiles)) {
            return requestedPresetProfile
        }

        if (mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) && logBitDepth >= 10) {
            val preferred = when {
                hdrVideoStandard == HdrVideoStandard.HDR10_PLUS_ST2094 -> buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        add(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus)
                    }
                    add(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10)
                    add(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                }
                transferCurve == LogTransferCurve.PQ -> listOf(
                    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10,
                    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
                )
                else -> listOf(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
            }
            val match = preferred.firstOrNull { it in supportedProfiles }
            if (match != null) return match
            if (supportedProfiles.isEmpty()) return MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
        }

        // For video/apv (e.g. c2.qti.apv.encoder on Xiaomi 17 Ultra / Android 16), let HAL pick
        // its default 10/12-bit 4:2:2 profile when preset profile isn't explicitly advertised.
        return null
    }

    private fun resolveHardwareEncoder(
        preferredName: String?,
        preferredMime: String,
        logBitDepth: Int
    ): Pair<String, MediaCodecInfo?> {
        val list = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos

        fun findHwByMime(targetMime: String): MediaCodecInfo? = list.firstOrNull { info ->
            info.isEncoder &&
                info.supportedTypes.any { it.equals(targetMime, ignoreCase = true) } &&
                !info.name.startsWith("c2.android.") &&
                !info.name.startsWith("OMX.google.")
        }

        // 1. Exact codec name if present on this device (matches c2.qti.* or vendor codecs)
        if (!preferredName.isNullOrBlank()) {
            val exact = list.firstOrNull { it.isEncoder && it.name.equals(preferredName, ignoreCase = true) }
            if (exact != null) {
                val mime = exact.supportedTypes.firstOrNull { it.equals(preferredMime, ignoreCase = true) }
                    ?: exact.supportedTypes.firstOrNull()
                    ?: preferredMime
                return mime to exact
            }
        }

        // 2. Honor preferred MIME (e.g. "video/apv" -> c2.qti.apv.encoder even if JSON preset listed legacy OMX.qcom.video.encoder.apv)
        val hwPreferredMime = findHwByMime(preferredMime)
        if (hwPreferredMime != null) {
            return preferredMime to hwPreferredMime
        }

        // 3. If 12-bit requested and APV unavailable, try hardware HEVC Main10 next
        val hevcHw = findHwByMime(MediaFormat.MIMETYPE_VIDEO_HEVC)
        if (hevcHw != null) return MediaFormat.MIMETYPE_VIDEO_HEVC to hevcHw

        val avcHw = findHwByMime(MediaFormat.MIMETYPE_VIDEO_AVC)
            ?: list.firstOrNull { info ->
                info.isEncoder &&
                    info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
            }
        return if (avcHw != null) {
            MediaFormat.MIMETYPE_VIDEO_AVC to avcHw
        } else {
            MediaFormat.MIMETYPE_VIDEO_AVC to null
        }
    }
}
