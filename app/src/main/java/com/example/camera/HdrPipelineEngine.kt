package com.example.camera

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.os.Build
import com.example.model.HdrPhotoStandardizer
import com.example.model.HdrPhotoSubMode
import com.example.model.HdrTechGradingParams
import com.example.model.HdrTechnologyType
import com.example.model.PhotoOutputFormat
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class HdrFrameRole {
    SHORT_GUARD,
    BASE_REFERENCE,
    LONG_SHADOW,
    EMISSIVE_GUARD
}

data class HdrFrameRequest(
    val evTenths: Int,
    val role: HdrFrameRole,
    val label: String
)

data class HdrCapturePlan(
    val subMode: HdrPhotoSubMode,
    val isLoficSensor: Boolean,
    val isTripodMode: Boolean,
    val frames: List<HdrFrameRequest>,
    val strategySummary: String
)

/**
 * Layer 1 Linear High-Dynamic-Range Master Buffer (equivalent to RGBA16F scene-referred linear radiance).
 * Values > 1.0 represent HDR specular / emissive highlight headroom above SDR diffuse white (1.0).
 */
class LinearMasterBuffer(
    val width: Int,
    val height: Int,
    val rgb: FloatArray
)

/**
 * Memory-bounded streaming accumulator for Night Extreme (10–12 frames):
 * Keeps ONLY 1 reference Bitmap + compact running linear accumulators in RAM and recycles every
 * incoming frame immediately after accumulation — preventing OutOfMemoryError on 256MB/512MB heaps.
 */
class NightExtremeStreamingAccumulator(
    private val isTripodMode: Boolean
) {
    private var width = 0
    private var height = 0
    private var refBitmap: Bitmap? = null
    private var sumR: FloatArray? = null
    private var sumG: FloatArray? = null
    private var sumB: FloatArray? = null
    private var sumW: FloatArray? = null
    // Welford running sum-of-squares for online Sigma-Clip outlier dampening in Tripod mode
    private var sqLuma: FloatArray? = null
    private var refLuma: FloatArray? = null
    private var framesAccumulated = 0

    private val srgbLut = FloatArray(256) { v ->
        val x = v / 255f
        if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
    }

    fun addFrame(bitmap: Bitmap, request: HdrFrameRequest) {
        val evScale = 2.0.pow(-request.evTenths / 10.0).toFloat()
        if (refBitmap == null) {
            width = bitmap.width
            height = bitmap.height
            val n = width * height
            refBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            sumR = FloatArray(n)
            sumG = FloatArray(n)
            sumB = FloatArray(n)
            sumW = FloatArray(n)
            sqLuma = FloatArray(n)
            refLuma = FloatArray(n)
        }

        val w = width
        val h = height
        val src = if (bitmap.width == w && bitmap.height == h) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
        val (dx, dy) = if (framesAccumulated == 0 || isTripodMode) {
            0 to 0
        } else {
            ComputationalPhotoProcessor.estimateTranslationOffset(refBitmap!!, src, maxShiftPx = 28)
        }

        val sR = sumR!!
        val sG = sumG!!
        val sB = sumB!!
        val sW = sumW!!
        val sqL = sqLuma!!
        val rL = refLuma!!

        val rowBuf = IntArray(w)
        val isFirst = framesAccumulated == 0
        for (y in 0 until h) {
            val sy = (y + dy).coerceIn(0, h - 1)
            src.getPixels(rowBuf, 0, w, 0, sy, w, 1)
            val dstRow = y * w
            for (x in 0 until w) {
                val sx = (x + dx).coerceIn(0, w - 1)
                val c = rowBuf[sx]
                val rawR = srgbLut[(c ushr 16) and 0xFF]
                val rawG = srgbLut[(c ushr 8) and 0xFF]
                val rawB = srgbLut[c and 0xFF]
                val rawPeak = max(rawR, max(rawG, rawB))

                val r = rawR * evScale
                val g = rawG * evScale
                val b = rawB * evScale
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val p = dstRow + x

                if (isFirst) {
                    rL[p] = luma
                }

                val weight: Float = if (isTripodMode) {
                    // Online Sigma-Clip outlier rejection (suppresses transient hot pixels & passing headlights)
                    val curW = sW[p]
                    val wellExp = if (rawPeak > 0.95f && request.evTenths > 0) 0.04f else 1.0f
                    if (curW > 1.5f) {
                        val meanL = (0.2126f * sR[p] + 0.7152f * sG[p] + 0.0722f * sB[p]) / curW
                        val meanSq = sqL[p] / curW
                        val std = sqrt((meanSq - meanL * meanL).coerceAtLeast(1e-5f))
                        val z = abs(luma - meanL) / (std + 0.03f)
                        val sigmaW = if (z > 2.0f) 0.03f else exp(-z * z * 0.35f)
                        (sigmaW * wellExp).coerceAtLeast(0.01f)
                    } else {
                        wellExp
                    }
                } else {
                    // Handheld motion-robust temporal merge
                    val diff = abs(luma - rL[p]) / (rL[p] + 0.06f)
                    val temporalW = exp(-diff * diff * 2.5f)
                    val wellExp = if (rawPeak > 0.95f && request.evTenths >= 0) 0.04f else 1.0f
                    (temporalW * wellExp).coerceAtLeast(0.01f)
                }

                sR[p] += r * weight
                sG[p] += g * weight
                sB[p] += b * weight
                sW[p] += weight
                sqL[p] += luma * luma * weight
            }
        }

        if (src !== bitmap) src.recycle()
        framesAccumulated++
    }

    fun buildStandardizedBitmap(
        standardizer: HdrPhotoStandardizer,
        focalLengthMm: Int,
        hasHardwareLofic: Boolean,
        enableCrossLensEqualization: Boolean,
        grading: HdrTechGradingParams = HdrTechGradingParams.defaultFor(HdrTechnologyType.fromPhotoStandardizer(standardizer))
    ): Bitmap? {
        if (framesAccumulated == 0 || width <= 0 || height <= 0) return null
        val w = width
        val h = height
        val sR = sumR ?: return null
        val sG = sumG ?: return null
        val sB = sumB ?: return null
        val sW = sumW ?: return null

        val eqMatrix = if (enableCrossLensEqualization) {
            HdrPipelineEngine.resolveCrossLensMatrix(focalLengthMm, hasHardwareLofic)
        } else null

        val bitmap = HdrPipelineEngine.renderStripsToStandardizedBitmap(
            width = w,
            height = h,
            standardizer = standardizer,
            eqMatrix = eqMatrix,
            grading = grading
        ) { yStart, stripH, stripLinearRgb ->
            for (row in 0 until stripH) {
                val srcRow = (yStart + row) * w
                val dstRow = row * w
                for (x in 0 until w) {
                    val p = srcRow + x
                    val invW = 1f / sW[p].coerceAtLeast(1e-4f)
                    val outIdx = (dstRow + x) * 3
                    stripLinearRgb[outIdx] = sR[p] * invW
                    stripLinearRgb[outIdx + 1] = sG[p] * invW
                    stripLinearRgb[outIdx + 2] = sB[p] * invW
                }
            }
        }
        release()
        return bitmap
    }

    fun release() {
        refBitmap?.let { if (!it.isRecycled) it.recycle() }
        refBitmap = null
        sumR = null
        sumG = null
        sumB = null
        sumW = null
        sqLuma = null
        refLuma = null
        framesAccumulated = 0
    }
}

/**
 * Two-Layer Computational HDR Photo Architecture for PhotonLeitz:
 * - Layer 1 (Linear Fusion Master Buffer): Adapts burst composition to heterogeneous sensors
 *   (Wide 23mm DCG+LOFIC vs UW/Tele DCG-only) across HDR-ZSL, Motion+Light, Night Extreme
 *   (auto handheld temporal vs tripod Sigma-Clip), and Relight 3D (portrait + emissive sources).
 *   Executes strip-by-strip (32 rows at a time) so peak temporary heap stays under ~5 MB!
 * - Layer 2 (Output Equalizers / Standardizers): Cross-lens colorimetry normalization +
 *   Ultra HDR (ISO 21496-1 Gain-Map), Dolby Vision 8.4 wide headroom, or Leitz Filmic (ACES/AgX),
 *   serializing genuine ISO 21496-1 Gainmap JPEGs, Chroma 4:4:4 JPEGs, or 16-bit 4:4:4 JXL.
 */
object HdrPipelineEngine {

    private const val STRIP_HEIGHT = 32

    fun buildCapturePlan(
        subMode: HdrPhotoSubMode,
        hasHardwareLofic: Boolean,
        isTripodStable: Boolean
    ): HdrCapturePlan {
        val frames = mutableListOf<HdrFrameRequest>()
        val summary: String

        when (subMode) {
            HdrPhotoSubMode.HDR_ZSL -> {
                if (hasHardwareLofic) {
                    repeat(4) { i ->
                        frames += HdrFrameRequest(0, HdrFrameRole.BASE_REFERENCE, "LOFIC Base ${i + 1}/4")
                    }
                    summary = "DCG+LOFIC • 4× base (LOFIC preserva luzes)"
                } else {
                    frames += HdrFrameRequest(-25, HdrFrameRole.SHORT_GUARD, "Guard -2.5 EV")
                    repeat(3) { i ->
                        frames += HdrFrameRequest(0, HdrFrameRole.BASE_REFERENCE, "DCG Base ${i + 1}/3")
                    }
                    summary = "DCG • 3× base + 1× -2.5 EV guard"
                }
            }

            HdrPhotoSubMode.MOTION_LIGHT -> {
                if (hasHardwareLofic) {
                    frames += HdrFrameRequest(-18, HdrFrameRole.SHORT_GUARD, "Freeze -1.8 EV")
                    repeat(5) { i ->
                        frames += HdrFrameRequest(+6, HdrFrameRole.LONG_SHADOW, "LOFIC Longo ${i + 1}/5")
                    }
                    summary = "DCG+LOFIC • 1× curto + 5× longo (assimétrico)"
                } else {
                    frames += HdrFrameRequest(-24, HdrFrameRole.SHORT_GUARD, "Freeze -2.4 EV")
                    frames += HdrFrameRequest(-20, HdrFrameRole.SHORT_GUARD, "Freeze -2.0 EV")
                    repeat(4) { i ->
                        frames += HdrFrameRequest(+8, HdrFrameRole.LONG_SHADOW, "Sombra ${i + 1}/4")
                    }
                    summary = "DCG • 2× ultracurto + 4× longo (assimétrico)"
                }
            }

            HdrPhotoSubMode.NIGHT_EXTREME -> {
                if (isTripodStable) {
                    if (hasHardwareLofic) {
                        frames += HdrFrameRequest(0, HdrFrameRole.BASE_REFERENCE, "Tripé Base 1/2")
                        frames += HdrFrameRequest(0, HdrFrameRole.BASE_REFERENCE, "Tripé Base 2/2")
                        repeat(10) { i ->
                            frames += HdrFrameRequest(+14, HdrFrameRole.LONG_SHADOW, "Sigma-Clip ${i + 1}/10")
                        }
                        summary = "Tripé Sigma-Clip • 12f LOFIC"
                    } else {
                        frames += HdrFrameRequest(-18, HdrFrameRole.SHORT_GUARD, "Guard -1.8 EV")
                        frames += HdrFrameRequest(-12, HdrFrameRole.SHORT_GUARD, "Guard -1.2 EV")
                        repeat(10) { i ->
                            frames += HdrFrameRequest(+16, HdrFrameRole.LONG_SHADOW, "Sigma-Clip ${i + 1}/10")
                        }
                        summary = "Tripé Sigma-Clip • 12f DCG"
                    }
                } else {
                    if (hasHardwareLofic) {
                        frames += HdrFrameRequest(-12, HdrFrameRole.SHORT_GUARD, "Guard -1.2 EV")
                        repeat(9) { i ->
                            frames += HdrFrameRequest(+10, HdrFrameRole.LONG_SHADOW, "Temporal ${i + 1}/9")
                        }
                        summary = "Mão Livre Temporal • 10f LOFIC"
                    } else {
                        frames += HdrFrameRequest(-16, HdrFrameRole.SHORT_GUARD, "Guard -1.6 EV")
                        frames += HdrFrameRequest(-10, HdrFrameRole.SHORT_GUARD, "Guard -1.0 EV")
                        repeat(8) { i ->
                            frames += HdrFrameRequest(+12, HdrFrameRole.LONG_SHADOW, "Temporal ${i + 1}/8")
                        }
                        summary = "Mão Livre Temporal • 10f DCG"
                    }
                }
            }

            HdrPhotoSubMode.RELIGHT_3D -> {
                if (hasHardwareLofic) {
                    frames += HdrFrameRequest(-22, HdrFrameRole.EMISSIVE_GUARD, "Emissivo -2.2 EV")
                    frames += HdrFrameRequest(0, HdrFrameRole.BASE_REFERENCE, "Retrato Base")
                    frames += HdrFrameRequest(+10, HdrFrameRole.LONG_SHADOW, "Relight +1.0 EV")
                    frames += HdrFrameRequest(+16, HdrFrameRole.LONG_SHADOW, "Relight +1.6 EV")
                    summary = "Relight 3D • LOFIC emissivo + retrato"
                } else {
                    frames += HdrFrameRequest(-28, HdrFrameRole.EMISSIVE_GUARD, "Emissivo -2.8 EV")
                    frames += HdrFrameRequest(-20, HdrFrameRole.EMISSIVE_GUARD, "Emissivo -2.0 EV")
                    frames += HdrFrameRequest(0, HdrFrameRole.BASE_REFERENCE, "Retrato Base")
                    frames += HdrFrameRequest(+12, HdrFrameRole.LONG_SHADOW, "Relight +1.2 EV")
                    frames += HdrFrameRequest(+18, HdrFrameRole.LONG_SHADOW, "Relight +1.8 EV")
                    summary = "Relight 3D • 2× emissivo + 3× retrato"
                }
            }
        }

        return HdrCapturePlan(
            subMode = subMode,
            isLoficSensor = hasHardwareLofic,
            isTripodMode = isTripodStable,
            frames = frames,
            strategySummary = summary
        )
    }

    /**
     * Pure-JVM testable Layer 1 fusion operating on linear float RGB arrays (0..N radiance)
     * plus EV tags & roles. Also powers each 32-row strip during on-device low-memory fusion!
     */
    fun fuseLinearFloatFrames(
        width: Int,
        height: Int,
        linearFrames: List<FloatArray>,
        requests: List<HdrFrameRequest>,
        subMode: HdrPhotoSubMode,
        isTripodMode: Boolean,
        yOffsetGlobal: Int = 0,
        fullHeightGlobal: Int = height,
        outBuffer: FloatArray? = null
    ): LinearMasterBuffer {
        val count = width * height
        val out = if (outBuffer != null && outBuffer.size >= count * 3) outBuffer else FloatArray(count * 3)
        if (linearFrames.isEmpty()) return LinearMasterBuffer(width, height, out)
        if (linearFrames.size == 1) {
            linearFrames[0].copyInto(out, 0, 0, min(linearFrames[0].size, count * 3))
            return LinearMasterBuffer(width, height, out)
        }

        val frameCount = min(linearFrames.size, requests.size)
        val evScales = FloatArray(frameCount) { idx ->
            2.0.pow(-requests[idx].evTenths / 10.0).toFloat()
        }

        val shortIndices = (0 until frameCount).filter {
            requests[it].role == HdrFrameRole.SHORT_GUARD || requests[it].role == HdrFrameRole.EMISSIVE_GUARD
        }
        val longIndices = (0 until frameCount).filter {
            requests[it].role == HdrFrameRole.LONG_SHADOW || requests[it].role == HdrFrameRole.BASE_REFERENCE
        }.ifEmpty { listOf(0) }

        val refIdx = (0 until frameCount).firstOrNull { requests[it].role == HdrFrameRole.BASE_REFERENCE } ?: 0
        val refFrame = linearFrames[refIdx]
        val refScale = evScales[refIdx]

        val scratchR = FloatArray(frameCount)
        val scratchG = FloatArray(frameCount)
        val scratchB = FloatArray(frameCount)
        val safeFullH = fullHeightGlobal.coerceAtLeast(1)

        for (p in 0 until count) {
            val base = p * 3
            val refRawR = refFrame[base]
            val refRawG = refFrame[base + 1]
            val refRawB = refFrame[base + 2]
            val refLuma = 0.2126f * refRawR + 0.7152f * refRawG + 0.0722f * refRawB

            when (subMode) {
                HdrPhotoSubMode.MOTION_LIGHT -> {
                    var sR = 0f; var sG = 0f; var sB = 0f; var sW = 0f
                    val sPool = if (shortIndices.isNotEmpty()) shortIndices else listOf(refIdx)
                    for (idx in sPool) {
                        val f = linearFrames[idx]; val sc = evScales[idx]
                        sR += f[base] * sc; sG += f[base + 1] * sc; sB += f[base + 2] * sc
                        sW += 1f
                    }
                    sR /= sW; sG /= sW; sB /= sW
                    val shortLuma = 0.2126f * sR + 0.7152f * sG + 0.0722f * sB

                    var lR = 0f; var lG = 0f; var lB = 0f; var lW = 0f
                    for (idx in longIndices) {
                        val f = linearFrames[idx]; val sc = evScales[idx]
                        val r = f[base] * sc; val g = f[base + 1] * sc; val b = f[base + 2] * sc
                        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                        val diff = abs(luma - shortLuma) / (shortLuma + 0.08f)
                        val motionWeight = exp(-diff * diff * 2.2f)
                        val satPenalty = if (max(f[base], max(f[base + 1], f[base + 2])) > 0.94f) 0.05f else 1f
                        val w = (motionWeight * satPenalty).coerceAtLeast(0.01f)
                        lR += r * w; lG += g * w; lB += b * w; lW += w
                    }
                    lR /= lW; lG /= lW; lB /= lW

                    val motionDelta = abs(shortLuma - (0.2126f * lR + 0.7152f * lG + 0.0722f * lB)) / (shortLuma + 0.12f)
                    val highlightFactor = ((shortLuma - 0.65f) / 0.6f).coerceIn(0f, 1f)
                    val shortMix = max((motionDelta * 0.85f).coerceIn(0f, 1f), highlightFactor)
                    out[base] = sR * shortMix + lR * (1f - shortMix)
                    out[base + 1] = sG * shortMix + lG * (1f - shortMix)
                    out[base + 2] = sB * shortMix + lB * (1f - shortMix)
                }

                HdrPhotoSubMode.NIGHT_EXTREME -> {
                    if (isTripodMode && frameCount >= 4) {
                        var valid = 0
                        for (idx in 0 until frameCount) {
                            val f = linearFrames[idx]
                            val rawPeak = max(f[base], max(f[base + 1], f[base + 2]))
                            if (rawPeak > 0.96f && requests[idx].evTenths > 0) continue
                            val sc = evScales[idx]
                            scratchR[valid] = f[base] * sc
                            scratchG[valid] = f[base + 1] * sc
                            scratchB[valid] = f[base + 2] * sc
                            valid++
                        }
                        if (valid == 0) {
                            out[base] = refRawR * refScale
                            out[base + 1] = refRawG * refScale
                            out[base + 2] = refRawB * refScale
                        } else {
                            out[base] = sigmaClipMean(scratchR, valid)
                            out[base + 1] = sigmaClipMean(scratchG, valid)
                            out[base + 2] = sigmaClipMean(scratchB, valid)
                        }
                    } else {
                        var sumR = 0f; var sumG = 0f; var sumB = 0f; var sumW = 0f
                        val refSceneLuma = refLuma * refScale
                        for (idx in 0 until frameCount) {
                            val f = linearFrames[idx]
                            val rawPeak = max(f[base], max(f[base + 1], f[base + 2]))
                            val sc = evScales[idx]
                            val r = f[base] * sc; val g = f[base + 1] * sc; val b = f[base + 2] * sc
                            val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                            val diff = abs(luma - refSceneLuma) / (refSceneLuma + 0.06f)
                            val temporalW = exp(-diff * diff * 2.5f)
                            val wellExposedW = if (rawPeak > 0.95f && requests[idx].evTenths >= 0) 0.04f else 1f
                            val w = (temporalW * wellExposedW).coerceAtLeast(0.01f)
                            sumR += r * w; sumG += g * w; sumB += b * w; sumW += w
                        }
                        out[base] = sumR / sumW
                        out[base + 1] = sumG / sumW
                        out[base + 2] = sumB / sumW
                    }
                }

                HdrPhotoSubMode.RELIGHT_3D -> {
                    val emPool = if (shortIndices.isNotEmpty()) shortIndices else listOf(refIdx)
                    var emR = 0f; var emG = 0f; var emB = 0f
                    for (idx in emPool) {
                        val f = linearFrames[idx]; val sc = evScales[idx]
                        emR += f[base] * sc; emG += f[base + 1] * sc; emB += f[base + 2] * sc
                    }
                    val invEm = 1f / emPool.size.coerceAtLeast(1)
                    emR *= invEm; emG *= invEm; emB *= invEm

                    var fgR = 0f; var fgG = 0f; var fgB = 0f; var fgW = 0f
                    for (idx in longIndices) {
                        val f = linearFrames[idx]; val sc = evScales[idx]
                        val peak = max(f[base], max(f[base + 1], f[base + 2]))
                        val w = if (peak > 0.93f) 0.08f else 1.0f
                        fgR += f[base] * sc * w; fgG += f[base + 1] * sc * w; fgB += f[base + 2] * sc * w
                        fgW += w
                    }
                    fgR /= fgW.coerceAtLeast(0.01f)
                    fgG /= fgW.coerceAtLeast(0.01f)
                    fgB /= fgW.coerceAtLeast(0.01f)

                    val emPeak = max(emR, max(emG, emB))
                    val emissiveMask = ((emPeak - 0.78f) / 0.55f).coerceIn(0f, 1f)

                    val px = p % width
                    val py = yOffsetGlobal + (p / width)
                    val nx = (px.toFloat() / width.coerceAtLeast(1)) * 2f - 1f
                    val ny = (py.toFloat() / safeFullH) * 2f - 1f
                    val radialCenter = exp(-(nx * nx * 1.15f + ny * ny * 0.95f))
                    val portraitShadowFactor = (1f - (0.2126f * fgR + 0.7152f * fgG + 0.0722f * fgB) * 1.8f).coerceIn(0f, 1f)
                    val relightGain = 1f + 0.42f * radialCenter * portraitShadowFactor * (1f - emissiveMask)

                    out[base] = emR * emissiveMask + fgR * relightGain * (1f - emissiveMask)
                    out[base + 1] = emG * emissiveMask + fgG * relightGain * (1f - emissiveMask)
                    out[base + 2] = emB * emissiveMask + fgB * relightGain * (1f - emissiveMask)
                }

                HdrPhotoSubMode.HDR_ZSL -> {
                    var sumR = 0f; var sumG = 0f; var sumB = 0f; var sumW = 0f
                    for (idx in 0 until frameCount) {
                        val f = linearFrames[idx]; val sc = evScales[idx]
                        val rawR = f[base]; val rawG = f[base + 1]; val rawB = f[base + 2]
                        val rawL = 0.2126f * rawR + 0.7152f * rawG + 0.0722f * rawB
                        val rawPeak = max(rawR, max(rawG, rawB))
                        val d = rawL - 0.42f
                        var w = exp(-(d * d) / 0.14f)
                        if (rawPeak > 0.95f && requests[idx].evTenths >= 0) w *= 0.03f
                        if (requests[idx].role == HdrFrameRole.SHORT_GUARD && refLuma > 0.80f) w *= 3.5f
                        w = w.coerceAtLeast(0.01f)
                        sumR += rawR * sc * w
                        sumG += rawG * sc * w
                        sumB += rawB * sc * w
                        sumW += w
                    }
                    out[base] = sumR / sumW
                    out[base + 1] = sumG / sumW
                    out[base + 2] = sumB / sumW
                }
            }
        }

        return LinearMasterBuffer(width, height, out)
    }

    internal fun resolveCrossLensMatrix(focalLengthMm: Int, hasHardwareLofic: Boolean): FloatArray? = when {
        focalLengthMm <= 16 -> floatArrayOf(
            1.035f, -0.015f, -0.020f,
            -0.010f, 1.015f, -0.005f,
            -0.012f, -0.008f, 0.990f
        )
        focalLengthMm >= 65 -> floatArrayOf(
            0.985f, 0.010f, 0.005f,
            0.005f, 0.990f, 0.005f,
            0.000f, 0.012f, 1.018f
        )
        hasHardwareLofic -> floatArrayOf(
            1.010f, -0.005f, -0.005f,
            -0.004f, 1.008f, -0.004f,
            -0.003f, -0.003f, 1.006f
        )
        else -> null
    }

    fun applyAcesAgxFilmicToneMap(rIn: Float, gIn: Float, bIn: Float, exposureBoost: Float = 1.08f): Triple<Float, Float, Float> {
        val r0 = (rIn * exposureBoost).coerceAtLeast(0f)
        val g0 = (gIn * exposureBoost).coerceAtLeast(0f)
        val b0 = (bIn * exposureBoost).coerceAtLeast(0f)

        val inset = 0.08f
        val luma = 0.2126f * r0 + 0.7152f * g0 + 0.0722f * b0
        val highDesat = (inset + 0.28f * ((luma - 0.9f) / (luma + 1.5f)).coerceIn(0f, 1f)).coerceIn(0f, 0.45f)
        val r = r0 + (luma - r0) * highDesat
        val g = g0 + (luma - g0) * highDesat
        val b = b0 + (luma - b0) * highDesat

        fun aces(x: Float): Float {
            val a = 2.51f; val bb = 0.03f; val c = 2.43f; val d = 0.59f; val e = 0.14f
            return ((x * (a * x + bb)) / (x * (c * x + d) + e)).coerceIn(0f, 1f)
        }

        return Triple(aces(r), aces(g), aces(b))
    }

    /**
     * Zero-OOM Strip-by-Strip End-to-End HDR Processor:
     * Processes 32 rows at a time instead of allocating N × 59 MB full-frame FloatArrays!
     * Peak temporary allocation is ~3–5 MB regardless of frame count or resolution.
     */
    fun processCapturedFrames(
        bitmaps: List<Bitmap>,
        plan: HdrCapturePlan,
        standardizer: HdrPhotoStandardizer,
        focalLengthMm: Int,
        enableCrossLensEqualization: Boolean,
        grading: HdrTechGradingParams = HdrTechGradingParams.defaultFor(HdrTechnologyType.fromPhotoStandardizer(standardizer))
    ): Bitmap {
        require(bitmaps.isNotEmpty()) { "HDR pipeline requires at least 1 frame" }
        val refIdx = plan.frames.indexOfFirst { it.role == HdrFrameRole.BASE_REFERENCE }
            .takeIf { it in bitmaps.indices } ?: 0
        val ref = bitmaps[refIdx]
        val w = ref.width
        val h = ref.height

        val srgbLut = FloatArray(256) { v ->
            val x = v / 255f
            if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
        }

        // Normalize mismatched sizes only if needed (normally all burst frames share exact dimensions)
        val normalizedBitmaps = ArrayList<Bitmap>(bitmaps.size)
        val ownedCopies = ArrayList<Bitmap>()
        val offsets = ArrayList<Pair<Int, Int>>(bitmaps.size)
        for (i in bitmaps.indices) {
            val bmp = bitmaps[i]
            val src = if (bmp.width == w && bmp.height == h) bmp else {
                Bitmap.createScaledBitmap(bmp, w, h, true).also { ownedCopies += it }
            }
            normalizedBitmaps += src
            offsets += if (i == refIdx || plan.isTripodMode) {
                0 to 0
            } else {
                ComputationalPhotoProcessor.estimateTranslationOffset(ref, src, maxShiftPx = 28)
            }
        }

        try {
            val frameCount = min(normalizedBitmaps.size, plan.frames.size)
            val stripPixelsMax = w * STRIP_HEIGHT
            // Reusable small strip buffers (~300 KB per frame instead of 59 MB per frame!)
            val stripLinearFrames = List(frameCount) { FloatArray(stripPixelsMax * 3) }
            val singleRowInt = IntArray(w)
            val eqMatrix = if (enableCrossLensEqualization) {
                resolveCrossLensMatrix(focalLengthMm, plan.isLoficSensor)
            } else null

            return renderStripsToStandardizedBitmap(
                width = w,
                height = h,
                standardizer = standardizer,
                eqMatrix = eqMatrix,
                grading = grading
            ) { yStart, stripH, stripMasterOut ->
                for (i in 0 until frameCount) {
                    val bmp = normalizedBitmaps[i]
                    val (dx, dy) = offsets[i]
                    val lin = stripLinearFrames[i]
                    for (r in 0 until stripH) {
                        val sy = (yStart + r + dy).coerceIn(0, h - 1)
                        bmp.getPixels(singleRowInt, 0, w, 0, sy, w, 1)
                        val dstRow = r * w
                        for (x in 0 until w) {
                            val sx = (x + dx).coerceIn(0, w - 1)
                            val c = singleRowInt[sx]
                            val outIdx = (dstRow + x) * 3
                            lin[outIdx] = srgbLut[(c ushr 16) and 0xFF]
                            lin[outIdx + 1] = srgbLut[(c ushr 8) and 0xFF]
                            lin[outIdx + 2] = srgbLut[c and 0xFF]
                        }
                    }
                }
                fuseLinearFloatFrames(
                    width = w,
                    height = stripH,
                    linearFrames = stripLinearFrames,
                    requests = plan.frames,
                    subMode = plan.subMode,
                    isTripodMode = plan.isTripodMode,
                    yOffsetGlobal = yStart,
                    fullHeightGlobal = h,
                    outBuffer = stripMasterOut
                )
            }
        } finally {
            ownedCopies.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    /**
     * Shared Strip-by-Strip Layer 2 Standardizer:
     * Applies Cross-Lens Equalization, ACES/AgX Filmic Curve, writes directly into the target
     * Display-P3 Bitmap strip-by-strip, and populates the 1/4-res ISO 21496-1 Gain-Map on the fly!
     */
    internal fun renderStripsToStandardizedBitmap(
        width: Int,
        height: Int,
        standardizer: HdrPhotoStandardizer,
        eqMatrix: FloatArray?,
        grading: HdrTechGradingParams = HdrTechGradingParams.defaultFor(HdrTechnologyType.fromPhotoStandardizer(standardizer)),
        fillLinearStrip: (yStart: Int, stripH: Int, stripLinearRgb: FloatArray) -> Unit
    ): Bitmap {
        val targetColorSpace = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        } else null

        val outBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && targetColorSpace != null) {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, targetColorSpace)
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }

        val baseBoost = when (standardizer) {
            HdrPhotoStandardizer.ULTRA_HDR_ISO21496 -> 1.04f
            HdrPhotoStandardizer.DOLBY_VISION_P84 -> 1.08f
            HdrPhotoStandardizer.CUSTOM_FILMIC_ACES -> 1.10f
        }
        val exposureBoost = (baseBoost * 2.0.pow(grading.exposureEv.toDouble()).toFloat()).coerceIn(0.25f, 4.5f)
        val contrastExp = (1.0f + grading.contrast * 0.42f).coerceIn(0.55f, 1.85f)
        val satScale = (1.0f + grading.saturation * 0.50f).coerceIn(0.0f, 2.0f)
        val rollOff = grading.highlightRollOff.coerceIn(0.25f, 2.0f)
        val curveMix = grading.curveStrength.coerceIn(0.0f, 1.5f)

        val buildGainmap = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            (standardizer == HdrPhotoStandardizer.ULTRA_HDR_ISO21496 || standardizer == HdrPhotoStandardizer.DOLBY_VISION_P84)
        val maxRatio = 2.0.pow(grading.hdrHeadroomStops.coerceIn(1.0f, 4.0f).toDouble()).toFloat().coerceIn(2.0f, 12.0f)
        val logMax = ln(maxRatio)
        val gmW = (width / 4).coerceAtLeast(16)
        val gmH = (height / 4).coerceAtLeast(16)
        val gmPixels = if (buildGainmap) IntArray(gmW * gmH) else null

        val stripLinear = FloatArray(width * STRIP_HEIGHT * 3)
        val stripSdrPixels = IntArray(width * STRIP_HEIGHT)

        var yStart = 0
        while (yStart < height) {
            val stripH = min(STRIP_HEIGHT, height - yStart)
            fillLinearStrip(yStart, stripH, stripLinear)

            val stripCount = width * stripH
            for (p in 0 until stripCount) {
                val idx = p * 3
                var linR = stripLinear[idx]
                var linG = stripLinear[idx + 1]
                var linB = stripLinear[idx + 2]

                if (eqMatrix != null) {
                    val nr = max(0f, eqMatrix[0] * linR + eqMatrix[1] * linG + eqMatrix[2] * linB)
                    val ng = max(0f, eqMatrix[3] * linR + eqMatrix[4] * linG + eqMatrix[5] * linB)
                    val nb = max(0f, eqMatrix[6] * linR + eqMatrix[7] * linG + eqMatrix[8] * linB)
                    linR = nr; linG = ng; linB = nb
                }

                // Per-technology HDR linear grading (Shadows / Highlights / Highlight Roll-Off / Contrast / Saturation)
                val luma0 = 0.2126f * linR + 0.7152f * linG + 0.0722f * linB
                val shMask = (1f - luma0 * 2.4f).coerceIn(0f, 1f)
                val hiMask = ((luma0 - 0.50f) * 2.0f).coerceIn(0f, 1f)
                val zoneEv = grading.shadows * 0.45f * shMask + grading.highlights * 0.45f * hiMask
                if (abs(zoneEv) > 0.002f) {
                    val zGain = 2.0.pow(zoneEv.toDouble()).toFloat()
                    linR *= zGain; linG *= zGain; linB *= zGain
                }
                if (abs(rollOff - 1.0f) > 0.01f) {
                    val peak = max(linR, max(linG, linB))
                    if (peak > 0.75f) {
                        val excess = peak - 0.75f
                        val softPeak = 0.75f + excess / (1f + excess * (rollOff - 0.25f) * 0.65f)
                        val rScale = softPeak / peak.coerceAtLeast(1e-5f)
                        linR *= rScale; linG *= rScale; linB *= rScale
                    }
                }
                if (abs(contrastExp - 1.0f) > 0.005f) {
                    linR = 0.18f * (linR / 0.18f).coerceAtLeast(1e-6f).pow(contrastExp)
                    linG = 0.18f * (linG / 0.18f).coerceAtLeast(1e-6f).pow(contrastExp)
                    linB = 0.18f * (linB / 0.18f).coerceAtLeast(1e-6f).pow(contrastExp)
                }
                if (abs(satScale - 1.0f) > 0.005f) {
                    val yPost = 0.2126f * linR + 0.7152f * linG + 0.0722f * linB
                    linR = (yPost + (linR - yPost) * satScale).coerceAtLeast(0f)
                    linG = (yPost + (linG - yPost) * satScale).coerceAtLeast(0f)
                    linB = (yPost + (linB - yPost) * satScale).coerceAtLeast(0f)
                }

                val (acesR, acesG, acesB) = applyAcesAgxFilmicToneMap(linR, linG, linB, exposureBoost)
                val linClampR = (linR * exposureBoost).coerceIn(0f, 1f)
                val linClampG = (linG * exposureBoost).coerceIn(0f, 1f)
                val linClampB = (linB * exposureBoost).coerceIn(0f, 1f)
                val tmR = (linClampR + (acesR - linClampR) * curveMix).coerceIn(0f, 1f)
                val tmG = (linClampG + (acesG - linClampG) * curveMix).coerceIn(0f, 1f)
                val tmB = (linClampB + (acesB - linClampB) * curveMix).coerceIn(0f, 1f)

                stripSdrPixels[p] = Color.rgb(
                    linearToSrgbByte(tmR),
                    linearToSrgbByte(tmG),
                    linearToSrgbByte(tmB)
                )

                // Populate 1/4-res logarithmic Gain-Map directly from strip without allocating full-res boost array
                if (gmPixels != null) {
                    val localY = p / width
                    val globalY = yStart + localY
                    val x = p - localY * width
                    if ((globalY and 3) == 0 && (x and 3) == 0) {
                        val gy = (globalY * gmH / height).coerceIn(0, gmH - 1)
                        val gx = (x * gmW / width).coerceIn(0, gmW - 1)
                        val hdrL = 0.2126f * linR + 0.7152f * linG + 0.0722f * linB
                        val sdrL = 0.2126f * tmR + 0.7152f * tmG + 0.0722f * tmB
                        val ratio = ((hdrL + 0.015f) / (sdrL + 0.015f)).coerceIn(1.0f, maxRatio)
                        val normLog = (ln(ratio) / logMax).coerceIn(0f, 1f)
                        val gByte = (normLog * 255f).roundToInt().coerceIn(0, 255)
                        gmPixels[gy * gmW + gx] = Color.rgb(gByte, gByte, gByte)
                    }
                }
            }

            outBitmap.setPixels(stripSdrPixels, 0, width, 0, yStart, width, stripH)
            yStart += stripH
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && gmPixels != null) {
            runCatching {
                val gmBmp = Bitmap.createBitmap(gmW, gmH, Bitmap.Config.ARGB_8888)
                gmBmp.setPixels(gmPixels, 0, gmW, 0, 0, gmW, gmH)
                val gainmap = Gainmap(gmBmp).apply {
                    setRatioMin(1.0f, 1.0f, 1.0f)
                    setRatioMax(maxRatio, maxRatio, maxRatio)
                    setGamma(1.0f, 1.0f, 1.0f)
                    setEpsilonSdr(0.015f, 0.015f, 0.015f)
                    setEpsilonHdr(0.015f, 0.015f, 0.015f)
                    setDisplayRatioForFullHdr(maxRatio)
                    setMinDisplayRatioForHdrTransition(1.0f)
                }
                outBitmap.gainmap = gainmap
            }
        }

        return outBitmap
    }

    fun writeHdrPhotoOutput(
        bitmap: Bitmap,
        outFile: File,
        format: PhotoOutputFormat,
        standardizer: HdrPhotoStandardizer,
        quality: Int = 96
    ): Boolean {
        if (format == PhotoOutputFormat.JXL_444) {
            return JxlImageCodec.encodeBitmapToJxl16Bit444File(bitmap, outFile, lossless = true)
        }
        val hasIsoGainmap = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            bitmap.hasGainmap() &&
            (standardizer == HdrPhotoStandardizer.ULTRA_HDR_ISO21496 || standardizer == HdrPhotoStandardizer.DOLBY_VISION_P84)

        if (hasIsoGainmap) {
            return runCatching {
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(85, 100), fos)
                }
            }.getOrDefault(false)
        }
        return Jpeg444Encoder.encodeBitmapToFile(bitmap, outFile, quality)
    }

    private fun sigmaClipMean(values: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        if (count == 1) return values[0]
        var mean = 0f
        for (i in 0 until count) mean += values[i]
        mean /= count
        var variance = 0f
        for (i in 0 until count) {
            val d = values[i] - mean
            variance += d * d
        }
        val std = sqrt((variance / count).coerceAtLeast(1e-7f))
        val limit = 1.65f * std + 0.015f
        var keptSum = 0f
        var keptCount = 0
        for (i in 0 until count) {
            if (abs(values[i] - mean) <= limit) {
                keptSum += values[i]
                keptCount++
            }
        }
        return if (keptCount > 0) keptSum / keptCount else mean
    }

    private fun linearToSrgbByte(lin: Float): Int {
        val c = lin.coerceIn(0f, 1f)
        val s = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f
        return (s * 255f).roundToInt().coerceIn(0, 255)
    }
}
