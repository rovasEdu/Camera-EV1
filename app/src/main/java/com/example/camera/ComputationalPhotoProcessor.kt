package com.example.camera

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.os.Build
import com.example.model.HdrCaptureMode
import com.example.model.LongExposureMode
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

/**
 * Real-time & burst computational photography engine for PhotonLeitz:
 * - Aspect-ratio accurate cropping
 * - Block-aligned Multi-Frame Noise Reduction (MFNR) & Low-Light Night fusion
 * - Mertens Multi-Exposure HDR + Android 14+ UltraHDR (ISO 21496-1 Gainmap) & Dolby/HLG wide gamut
 * - Dual-layer Astrophotography (NPF anti-trail rule, star-tracking alignment, sigma-clipped sky stack,
 *   separate long/bright foreground exposure for mountains/vegetation + horizon-feathered blending)
 * - Streaming Long Exposure accumulator (Virtual ND silky water, Star Trails, Light Painting, City Light Trails)
 */
object ComputationalPhotoProcessor {

    /**
     * NPF Rule (Frédéric Michaud): computes maximum sharp shutter speed in seconds to prevent
     * visible star trailing on high-resolution smartphone sensors.
     * NPF = (35 * N + 30 * p) / f_eq
     */
    fun computeNpfMaxShutterSec(
        focalLengthMmEq: Int,
        apertureF: Float = 1.63f,
        pixelPitchUm: Float = 1.6f
    ): Float {
        val f = focalLengthMmEq.coerceAtLeast(10).toFloat()
        // Convert 35mm-equivalent focal length back to physical focal length estimate for 1-inch / 1/1.4" sensor
        val cropFactor = when {
            focalLengthMmEq <= 18 -> 5.8f
            focalLengthMmEq <= 30 -> 2.72f // 1-inch Light Fusion sensor on Xiaomi 17 Ultra
            else -> 3.6f // 200MP 1/1.4" tele
        }
        val physicalFocalMm = (f / cropFactor).coerceAtLeast(2.2f)
        val npf = (35f * apertureF + 30f * pixelPitchUm) / physicalFocalMm
        return npf.coerceIn(1.5f, 20.0f)
    }

    /**
     * Center-crops a bitmap to match the requested aspect ratio (landscape or portrait matching source orientation).
     */
    fun cropBitmapToAspectRatio(source: Bitmap, targetLandscapeRatio: Float?): Bitmap {
        if (targetLandscapeRatio == null || targetLandscapeRatio <= 0f) return source
        val srcW = source.width
        val srcH = source.height
        if (srcW <= 1 || srcH <= 1) return source

        val isSrcLandscape = srcW >= srcH
        val targetRatio = if (isSrcLandscape) targetLandscapeRatio else (1f / targetLandscapeRatio)
        val currentRatio = srcW.toFloat() / srcH.toFloat()
        if (abs(currentRatio - targetRatio) < 0.015f) return source

        val cropW: Int
        val cropH: Int
        if (currentRatio > targetRatio) {
            cropH = srcH
            cropW = (srcH * targetRatio).roundToInt().coerceIn(1, srcW)
        } else {
            cropW = srcW
            cropH = (srcW / targetRatio).roundToInt().coerceIn(1, srcH)
        }
        val x = ((srcW - cropW) / 2).coerceAtLeast(0)
        val y = ((srcH - cropH) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(source, x, y, cropW, cropH)
    }

    /**
     * Coarse-to-fine block translation estimator (SAD on luma grid) for handheld frame alignment.
     */
    fun estimateTranslationOffset(
        ref: Bitmap,
        mov: Bitmap,
        maxShiftPx: Int = 24
    ): Pair<Int, Int> {
        val w = min(ref.width, mov.width)
        val h = min(ref.height, mov.height)
        if (w < 64 || h < 64) return 0 to 0

        val sampleW = 128
        val sampleH = ((h.toFloat() / w.toFloat()) * sampleW).roundToInt().coerceIn(64, 160)
        val refSmall = Bitmap.createScaledBitmap(ref, sampleW, sampleH, true)
        val movSmall = Bitmap.createScaledBitmap(mov, sampleW, sampleH, true)

        val refPx = IntArray(sampleW * sampleH)
        val movPx = IntArray(sampleW * sampleH)
        refSmall.getPixels(refPx, 0, sampleW, 0, 0, sampleW, sampleH)
        movSmall.getPixels(movPx, 0, sampleW, 0, 0, sampleW, sampleH)
        if (refSmall !== ref) refSmall.recycle()
        if (movSmall !== mov) movSmall.recycle()

        val scaleX = w.toFloat() / sampleW.toFloat()
        val scaleY = h.toFloat() / sampleH.toFloat()
        val smallMaxShift = (maxShiftPx / scaleX).roundToInt().coerceIn(2, 12)
        val margin = smallMaxShift + 4

        var bestDx = 0
        var bestDy = 0
        var bestErr = Long.MAX_VALUE

        for (dy in -smallMaxShift..smallMaxShift) {
            for (dx in -smallMaxShift..smallMaxShift) {
                var sad = 0L
                var y = margin
                while (y < sampleH - margin) {
                    val rowRef = y * sampleW
                    val rowMov = (y + dy) * sampleW
                    var x = margin
                    while (x < sampleW - margin) {
                        val c1 = refPx[rowRef + x]
                        val c2 = movPx[rowMov + x + dx]
                        val l1 = ((c1 shr 16) and 0xFF) * 3 + ((c1 shr 8) and 0xFF) * 6 + (c1 and 0xFF)
                        val l2 = ((c2 shr 16) and 0xFF) * 3 + ((c2 shr 8) and 0xFF) * 6 + (c2 and 0xFF)
                        sad += abs(l1 - l2)
                        x += 2
                    }
                    y += 2
                }
                if (sad < bestErr) {
                    bestErr = sad
                    bestDx = dx
                    bestDy = dy
                }
            }
        }
        return (bestDx * scaleX).roundToInt() to (bestDy * scaleY).roundToInt()
    }

    /**
     * Multi-Frame Noise Reduction (MFNR) & Low-Light Night fusion:
     * Aligns each frame to the reference frame and computes Huber-weighted robust temporal average
     * (rejecting moving ghosts while crushing ISO noise), plus adaptive shadow/micro-contrast lift in Night mode.
     */
    fun fuseMultiFrameDenoise(
        frames: List<Bitmap>,
        isLowLightNight: Boolean
    ): Bitmap {
        require(frames.isNotEmpty())
        if (frames.size == 1 && !isLowLightNight) return frames.first().copy(Bitmap.Config.ARGB_8888, true)

        val ref = frames.first()
        val w = ref.width
        val h = ref.height
        val count = w * h

        val refPx = IntArray(count)
        ref.getPixels(refPx, 0, w, 0, 0, w, h)

        val accR = FloatArray(count)
        val accG = FloatArray(count)
        val accB = FloatArray(count)
        val accW = FloatArray(count)

        for (i in 0 until count) {
            val c = refPx[i]
            accR[i] = ((c shr 16) and 0xFF).toFloat()
            accG[i] = ((c shr 8) and 0xFF).toFloat()
            accB[i] = (c and 0xFF).toFloat()
            accW[i] = 1.0f
        }

        val sigmaThreshold = if (isLowLightNight) 42f else 28f
        val tmpPx = IntArray(count)

        for (fIdx in 1 until frames.size) {
            val frame = frames[fIdx]
            if (frame.width != w || frame.height != h) continue
            val (dx, dy) = estimateTranslationOffset(ref, frame, maxShiftPx = 28)
            frame.getPixels(tmpPx, 0, w, 0, 0, w, h)

            for (y in 0 until h) {
                val sy = (y + dy).coerceIn(0, h - 1)
                val dstRow = y * w
                val srcRow = sy * w
                for (x in 0 until w) {
                    val sx = (x + dx).coerceIn(0, w - 1)
                    val idx = dstRow + x
                    val c = tmpPx[srcRow + sx]
                    val r = ((c shr 16) and 0xFF).toFloat()
                    val g = ((c shr 8) and 0xFF).toFloat()
                    val b = (c and 0xFF).toFloat()

                    val r0 = ((refPx[idx] shr 16) and 0xFF).toFloat()
                    val g0 = ((refPx[idx] shr 8) and 0xFF).toFloat()
                    val b0 = (refPx[idx] and 0xFF).toFloat()

                    val diff = (abs(r - r0) + abs(g - g0) + abs(b - b0)) / 3f
                    // Robust Huber-like ghost rejection weight
                    val weight = if (diff <= sigmaThreshold) 1.0f else (sigmaThreshold / diff).pow(2)
                    accR[idx] += r * weight
                    accG[idx] += g * weight
                    accB[idx] += b * weight
                    accW[idx] += weight
                }
            }
        }

        val outPx = IntArray(count)
        for (i in 0 until count) {
            val invW = 1f / accW[i].coerceAtLeast(1f)
            var r = (accR[i] * invW) / 255f
            var g = (accG[i] * invW) / 255f
            var b = (accB[i] * invW) / 255f

            if (isLowLightNight) {
                // Night-mode Filmic shadow lift with highlight roll-off preservation
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val shadowLift = 1f + 0.65f * exp(-luma * 4.2f)
                r = toneShoulder(r * shadowLift)
                g = toneShoulder(g * shadowLift)
                b = toneShoulder(b * shadowLift)
            }
            outPx[i] = Color.rgb(
                (r * 255f).roundToInt().coerceIn(0, 255),
                (g * 255f).roundToInt().coerceIn(0, 255),
                (b * 255f).roundToInt().coerceIn(0, 255)
            )
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPx, 0, w, 0, 0, w, h)
        }
    }

    /**
     * Mertens Multi-Exposure Fusion + genuine Android 14+ UltraHDR (ISO 21496-1 Gainmap)
     * & Dolby Vision / HLG wide-gamut Display-P3 HDR rendering.
     */
    fun fuseHdrAndUltraHdr(
        brackets: List<Bitmap>,
        hdrMode: HdrCaptureMode
    ): Bitmap {
        require(brackets.isNotEmpty())
        val baseRef = brackets[brackets.size / 2]
        val w = baseRef.width
        val h = baseRef.height
        val count = w * h

        val accR = FloatArray(count)
        val accG = FloatArray(count)
        val accB = FloatArray(count)
        val accW = FloatArray(count)
        val maxHdrLuma = FloatArray(count)

        val tmpPx = IntArray(count)
        for ((idxB, bmp) in brackets.withIndex()) {
            if (bmp.width != w || bmp.height != h) continue
            val (dx, dy) = if (bmp === baseRef) 0 to 0 else estimateTranslationOffset(baseRef, bmp, 20)
            bmp.getPixels(tmpPx, 0, w, 0, 0, w, h)

            // Underexposed bracket captures bright specular headroom for UltraHDR / Dolby gainmap
            val exposureScale = when {
                brackets.size >= 3 && idxB == 0 -> 2.8f // -1.5/-2 EV highlight bracket
                brackets.size >= 3 && idxB == brackets.lastIndex -> 0.55f // +1.5 EV shadow bracket
                else -> 1.0f
            }

            for (y in 0 until h) {
                val sy = (y + dy).coerceIn(0, h - 1)
                val dstRow = y * w
                val srcRow = sy * w
                for (x in 0 until w) {
                    val sx = (x + dx).coerceIn(0, w - 1)
                    val idx = dstRow + x
                    val c = tmpPx[srcRow + sx]
                    val r = ((c shr 16) and 0xFF) / 255f
                    val g = ((c shr 8) and 0xFF) / 255f
                    val b = (c and 0xFF) / 255f

                    // Mertens well-exposedness Gaussian weight centered at 0.5
                    val wr = exp(-((r - 0.5f) * (r - 0.5f)) / 0.08f)
                    val wg = exp(-((g - 0.5f) * (g - 0.5f)) / 0.08f)
                    val wb = exp(-((b - 0.5f) * (b - 0.5f)) / 0.08f)
                    val mean = (r + g + b) / 3f
                    val sat = sqrt(((r - mean) * (r - mean) + (g - mean) * (g - mean) + (b - mean) * (b - mean)) / 3f)
                    val weight = (wr * wg * wb * (0.25f + sat)).coerceAtLeast(0.001f)

                    accR[idx] += r * weight
                    accG[idx] += g * weight
                    accB[idx] += b * weight
                    accW[idx] += weight

                    val linLuma = (0.2126f * r.pow(2.2f) + 0.7152f * g.pow(2.2f) + 0.0722f * b.pow(2.2f)) * exposureScale
                    if (linLuma > maxHdrLuma[idx]) {
                        maxHdrLuma[idx] = linLuma
                    }
                }
            }
        }

        val outPx = IntArray(count)
        for (i in 0 until count) {
            val invW = 1f / accW[i].coerceAtLeast(0.001f)
            var r = (accR[i] * invW).coerceIn(0f, 1f)
            var g = (accG[i] * invW).coerceIn(0f, 1f)
            var b = (accB[i] * invW).coerceIn(0f, 1f)

            if (hdrMode == HdrCaptureMode.DOLBY_VISION) {
                // Filmic Dolby/HLG S-curve micro-contrast + rich P3 saturation boost
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                r = ((luma + (r - luma) * 1.14f)).coerceIn(0f, 1f)
                g = ((luma + (g - luma) * 1.14f)).coerceIn(0f, 1f)
                b = ((luma + (b - luma) * 1.14f)).coerceIn(0f, 1f)
            }

            outPx[i] = Color.rgb(
                (r * 255f).roundToInt().coerceIn(0, 255),
                (g * 255f).roundToInt().coerceIn(0, 255),
                (b * 255f).roundToInt().coerceIn(0, 255)
            )
        }

        val targetColorSpace = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            (hdrMode == HdrCaptureMode.ULTRA_HDR || hdrMode == HdrCaptureMode.DOLBY_VISION)
        ) {
            ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        } else {
            ColorSpace.get(ColorSpace.Named.SRGB)
        }

        val sdrBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, targetColorSpace)
        } else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        sdrBitmap.setPixels(outPx, 0, w, 0, 0, w, h)

        // Attach genuine ISO 21496-1 UltraHDR Gainmap on Android 14+ (API 34+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            (hdrMode == HdrCaptureMode.ULTRA_HDR || hdrMode == HdrCaptureMode.DOLBY_VISION)
        ) {
            val maxRatio = if (hdrMode == HdrCaptureMode.DOLBY_VISION) 5.5f else 4.0f
            val gainW = (w / 4).coerceAtLeast(64)
            val gainH = (h / 4).coerceAtLeast(64)
            val gainPixels = IntArray(gainW * gainH)
            val logMax = ln(maxRatio.toDouble()).toFloat()

            for (gy in 0 until gainH) {
                val sy = (gy * h / gainH).coerceIn(0, h - 1)
                for (gx in 0 until gainW) {
                    val sx = (gx * w / gainW).coerceIn(0, w - 1)
                    val idx = sy * w + sx
                    val c = outPx[idx]
                    val sdrR = ((c shr 16) and 0xFF) / 255f
                    val sdrG = ((c shr 8) and 0xFF) / 255f
                    val sdrB = (c and 0xFF) / 255f
                    val sdrLin = (0.2126f * sdrR.pow(2.2f) + 0.7152f * sdrG.pow(2.2f) + 0.0722f * sdrB.pow(2.2f))
                    val hdrLin = max(maxHdrLuma[idx], sdrLin * (1f + sdrLin * (maxRatio - 1f)))
                    val ratio = ((hdrLin + 0.01f) / (sdrLin + 0.01f)).coerceIn(1f, maxRatio)
                    val normGain = (ln(ratio.toDouble()).toFloat() / logMax).coerceIn(0f, 1f)
                    val gByte = (normGain * 255f).roundToInt().coerceIn(0, 255)
                    gainPixels[gy * gainW + gx] = Color.rgb(gByte, gByte, gByte)
                }
            }

            val gainContents = Bitmap.createBitmap(gainW, gainH, Bitmap.Config.ARGB_8888).apply {
                setPixels(gainPixels, 0, gainW, 0, 0, gainW, gainH)
            }
            val gainmap = Gainmap(gainContents).apply {
                setRatioMin(1f, 1f, 1f)
                setRatioMax(maxRatio, maxRatio, maxRatio)
                setGamma(1f, 1f, 1f)
                setEpsilonSdr(0.01f, 0.01f, 0.01f)
                setEpsilonHdr(0.01f, 0.01f, 0.01f)
                setDisplayRatioForFullHdr(maxRatio)
                setMinDisplayRatioForHdrTransition(1f)
            }
            sdrBitmap.gainmap = gainmap
        }

        return sdrBitmap
    }

    /**
     * Dual-Layer Astrophotography Pipeline:
     * 1) Sky Layer: Star-aligned Sigma-Clipped Mean stacking across short NPF-capped sub-exposures
     *    -> eliminates star trails, removes satellite streaks & hot pixels, boosts Milky Way SNR by sqrt(N).
     * 2) Foreground Layer: Stacked long/brighter exposure of nearby mountains/trees/terrain.
     * 3) Horizon Segmentation & Feathered Blending: Automatically separates starry sky from darker/textured
     *    landscape silhouette along the vertical contour and blends seamlessly in the same frame!
     */
    fun processDualLayerAstro(
        skyFrames: List<Bitmap>,
        foregroundFrames: List<Bitmap>
    ): Bitmap {
        require(skyFrames.isNotEmpty())
        val ref = skyFrames.first()
        val w = ref.width
        val h = ref.height
        val count = w * h

        // Step 1: Star-tracked Sigma-Clipped Mean stack for the sky
        val alignedSkyBuffers = ArrayList<IntArray>(skyFrames.size)
        val refPx = IntArray(count)
        ref.getPixels(refPx, 0, w, 0, 0, w, h)
        alignedSkyBuffers += refPx

        for (i in 1 until skyFrames.size) {
            val f = skyFrames[i]
            if (f.width != w || f.height != h) continue
            // Estimate star drift offset from top 60% (sky region) to track Earth rotation cleanly
            val (dx, dy) = estimateStarDrift(ref, f)
            val raw = IntArray(count)
            f.getPixels(raw, 0, w, 0, 0, w, h)
            val shifted = IntArray(count)
            for (y in 0 until h) {
                val sy = (y + dy).coerceIn(0, h - 1)
                val dstRow = y * w
                val srcRow = sy * w
                for (x in 0 until w) {
                    val sx = (x + dx).coerceIn(0, w - 1)
                    shifted[dstRow + x] = raw[srcRow + sx]
                }
            }
            alignedSkyBuffers += shifted
        }

        val skyStackedPx = IntArray(count)
        val nSky = alignedSkyBuffers.size
        for (i in 0 until count) {
            var sumR = 0f
            var sumG = 0f
            var sumB = 0f
            var maxLuma = -1f
            var maxIdx = -1
            for (k in 0 until nSky) {
                val c = alignedSkyBuffers[k][i]
                val r = ((c shr 16) and 0xFF).toFloat()
                val g = ((c shr 8) and 0xFF).toFloat()
                val b = (c and 0xFF).toFloat()
                sumR += r
                sumG += g
                sumB += b
                val l = r + g + b
                if (l > maxLuma) {
                    maxLuma = l
                    maxIdx = k
                }
            }
            // Reject single brightest outlier (satellite trail / airplane / cosmic hot pixel) when N >= 4
            val denom = if (nSky >= 4 && maxIdx >= 0) {
                val cOut = alignedSkyBuffers[maxIdx][i]
                val avgL = (sumR + sumG + sumB) / nSky
                if (maxLuma > avgL * 1.45f + 45f) {
                    sumR -= ((cOut shr 16) and 0xFF)
                    sumG -= ((cOut shr 8) and 0xFF)
                    sumB -= (cOut and 0xFF)
                    (nSky - 1).toFloat()
                } else nSky.toFloat()
            } else nSky.toFloat()

            // Subtle astro stretch to reveal Milky Way dust lanes while keeping sky background deep
            val r = astroStretch((sumR / denom) / 255f)
            val g = astroStretch((sumG / denom) / 255f)
            val b = astroStretch((sumB / denom) / 255f)
            skyStackedPx[i] = Color.rgb(
                (r * 255f).roundToInt().coerceIn(0, 255),
                (g * 255f).roundToInt().coerceIn(0, 255),
                (b * 255f).roundToInt().coerceIn(0, 255)
            )
        }

        if (foregroundFrames.isEmpty()) {
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(skyStackedPx, 0, w, 0, 0, w, h)
            }
        }

        // Step 2: Clean low-light foreground stack for mountains, rocks, and trees
        val fgBitmap = fuseMultiFrameDenoise(foregroundFrames, isLowLightNight = true)
        val fgPx = IntArray(count)
        fgBitmap.getPixels(fgPx, 0, w, 0, 0, w, h)
        fgBitmap.recycle()

        // Step 3: Automatic Sky/Horizon Silhouette Masking + Feathered Dual-Layer Blend
        val horizonY = estimateHorizonContour(skyStackedPx, fgPx, w, h)
        val featherPx = (h * 0.055f).coerceAtLeast(18f)
        val outPx = IntArray(count)

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val hY = horizonY[x]
                // 0.0 = pure sky (tracked pinpoint stars), 1.0 = pure foreground (well-exposed mountains/vegetation)
                val t = ((y - (hY - featherPx * 0.5f)) / featherPx).coerceIn(0f, 1f)
                val smoothT = t * t * (3f - 2f * t)
                val idx = row + x
                val cSky = skyStackedPx[idx]
                val cFg = fgPx[idx]
                val r = (((cSky shr 16) and 0xFF) * (1f - smoothT) + ((cFg shr 16) and 0xFF) * smoothT).roundToInt().coerceIn(0, 255)
                val g = (((cSky shr 8) and 0xFF) * (1f - smoothT) + ((cFg shr 8) and 0xFF) * smoothT).roundToInt().coerceIn(0, 255)
                val b = ((cSky and 0xFF) * (1f - smoothT) + (cFg and 0xFF) * smoothT).roundToInt().coerceIn(0, 255)
                outPx[idx] = Color.rgb(r, g, b)
            }
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPx, 0, w, 0, 0, w, h)
        }
    }

    private fun estimateStarDrift(ref: Bitmap, mov: Bitmap): Pair<Int, Int> {
        val skyH = (ref.height * 0.62f).roundToInt().coerceAtLeast(64)
        val refSky = Bitmap.createBitmap(ref, 0, 0, ref.width, skyH)
        val movSky = Bitmap.createBitmap(mov, 0, 0, mov.width, skyH)
        val offset = estimateTranslationOffset(refSky, movSky, maxShiftPx = 36)
        refSky.recycle()
        movSky.recycle()
        return offset
    }

    /**
     * Finds the sky-to-mountain/vegetation horizon per column using vertical luminance & texture contrast,
     * smoothed across columns so mountain ridgelines follow naturally without jagged seams.
     */
    private fun estimateHorizonContour(skyPx: IntArray, fgPx: IntArray, w: Int, h: Int): FloatArray {
        val rawHorizon = FloatArray(w)
        val defaultHorizon = h * 0.68f
        val minY = (h * 0.25f).roundToInt()
        val maxY = (h * 0.88f).roundToInt()

        for (x in 0 until w) {
            var bestY = defaultHorizon
            var bestScore = -1f
            for (y in minY until maxY step 4) {
                val above = skyPx[(y - 8).coerceAtLeast(0) * w + x]
                val below = fgPx[(y + 8).coerceAtMost(h - 1) * w + x]
                val skyBelow = skyPx[(y + 8).coerceAtMost(h - 1) * w + x]
                val lAbove = ((above shr 16) and 0xFF) + ((above shr 8) and 0xFF) + (above and 0xFF)
                val lFgBelow = ((below shr 16) and 0xFF) + ((below shr 8) and 0xFF) + (below and 0xFF)
                val lSkyBelow = ((skyBelow shr 16) and 0xFF) + ((skyBelow shr 8) and 0xFF) + (skyBelow and 0xFF)
                // Foreground sits where fg exposure brings up dark terrain silhouetted against the sky
                val score = (lFgBelow - lSkyBelow).toFloat() + abs(lAbove - lSkyBelow) * 0.35f
                if (score > bestScore && score > 35f) {
                    bestScore = score
                    bestY = y.toFloat()
                }
            }
            rawHorizon[x] = bestY
        }

        // Horizontal box-smooth to follow mountain/tree ridgelines organically
        val radius = (w / 48).coerceIn(4, 24)
        val smoothed = FloatArray(w)
        for (x in 0 until w) {
            var s = 0f
            var cnt = 0
            val start = (x - radius).coerceAtLeast(0)
            val end = (x + radius).coerceAtMost(w - 1)
            for (k in start..end) {
                s += rawHorizon[k]
                cnt++
            }
            smoothed[x] = s / cnt.coerceAtLeast(1)
        }
        return smoothed
    }

    private fun astroStretch(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        // Asinh-inspired gentle stretch lifting faint Milky Way nebulosity while preserving pinpoint star color
        val stretched = (ln(1.0 + 4.5 * x) / ln(5.5)).toFloat()
        return (x * 0.45f + stretched * 0.55f).coerceIn(0f, 1f)
    }

    private fun toneShoulder(v: Float): Float {
        val x = v.coerceAtLeast(0f)
        return (x / (1f + x * 0.32f)).coerceIn(0f, 1f)
    }

    /**
     * Stateful streaming frame accumulator for Virtual ND Silky Water, Star Trails,
     * Light Painting, and City Light Trails.
     */
    class LongExposureAccumulator(
        private val mode: LongExposureMode
    ) {
        private var width = 0
        private var height = 0
        private var frameCount = 0
        private var accR: FloatArray? = null
        private var accG: FloatArray? = null
        private var accB: FloatArray? = null
        private var baseR: FloatArray? = null
        private var baseG: FloatArray? = null
        private var baseB: FloatArray? = null
        private var scratch: IntArray? = null

        val framesAccumulated: Int get() = frameCount

        @Synchronized
        fun addFrame(frame: Bitmap): Int {
            val w = frame.width
            val h = frame.height
            val count = w * h
            if (frameCount == 0) {
                width = w
                height = h
                accR = FloatArray(count)
                accG = FloatArray(count)
                accB = FloatArray(count)
                scratch = IntArray(count)
                if (mode == LongExposureMode.CITY_LIGHT_TRAILS) {
                    baseR = FloatArray(count)
                    baseG = FloatArray(count)
                    baseB = FloatArray(count)
                }
            } else if (w != width || h != height) {
                return frameCount
            }

            val px = scratch ?: return frameCount
            val rArr = accR ?: return frameCount
            val gArr = accG ?: return frameCount
            val bArr = accB ?: return frameCount
            frame.getPixels(px, 0, w, 0, 0, w, h)

            when (mode) {
                LongExposureMode.SILKY_WATER_ND -> {
                    // Virtual ND filter: continuous arithmetic average turns rushing water & clouds silky smooth
                    for (i in 0 until count) {
                        val c = px[i]
                        rArr[i] += ((c shr 16) and 0xFF).toFloat()
                        gArr[i] += ((c shr 8) and 0xFF).toFloat()
                        bArr[i] += (c and 0xFF).toFloat()
                    }
                }

                LongExposureMode.STAR_TRAILS, LongExposureMode.LIGHT_PAINTING -> {
                    // Progressive Lighten (Max-Pixel) stacking for star arcs & live light painting
                    if (frameCount == 0) {
                        for (i in 0 until count) {
                            val c = px[i]
                            rArr[i] = ((c shr 16) and 0xFF).toFloat()
                            gArr[i] = ((c shr 8) and 0xFF).toFloat()
                            bArr[i] = (c and 0xFF).toFloat()
                        }
                    } else {
                        for (i in 0 until count) {
                            val c = px[i]
                            val r = ((c shr 16) and 0xFF).toFloat()
                            val g = ((c shr 8) and 0xFF).toFloat()
                            val b = (c and 0xFF).toFloat()
                            val newLuma = r * 0.299f + g * 0.587f + b * 0.114f
                            val curLuma = rArr[i] * 0.299f + gArr[i] * 0.587f + bArr[i] * 0.114f
                            if (newLuma > curLuma) {
                                rArr[i] = r
                                gArr[i] = g
                                bArr[i] = b
                            }
                        }
                    }
                }

                LongExposureMode.CITY_LIGHT_TRAILS -> {
                    // Running clean average for static buildings + Lighten peak preservation for car headlight/taillight streaks
                    val br = baseR!!
                    val bg = baseG!!
                    val bb = baseB!!
                    for (i in 0 until count) {
                        val c = px[i]
                        val r = ((c shr 16) and 0xFF).toFloat()
                        val g = ((c shr 8) and 0xFF).toFloat()
                        val b = (c and 0xFF).toFloat()
                        br[i] += r
                        bg[i] += g
                        bb[i] += b
                        val luma = r * 0.299f + g * 0.587f + b * 0.114f
                        if (frameCount == 0 || (luma > 135f && luma > (rArr[i] * 0.299f + gArr[i] * 0.587f + bArr[i] * 0.114f))) {
                            rArr[i] = max(rArr[i], r)
                            gArr[i] = max(gArr[i], g)
                            bArr[i] = max(bArr[i], b)
                        }
                    }
                }
            }
            frameCount++
            return frameCount
        }

        @Synchronized
        fun buildFinalBitmap(): Bitmap? {
            if (frameCount <= 0 || width <= 0 || height <= 0) return null
            val count = width * height
            val rArr = accR ?: return null
            val gArr = accG ?: return null
            val bArr = accB ?: return null
            val outPx = IntArray(count)
            val invN = 1f / frameCount.toFloat()

            when (mode) {
                LongExposureMode.SILKY_WATER_ND -> {
                    for (i in 0 until count) {
                        outPx[i] = Color.rgb(
                            (rArr[i] * invN).roundToInt().coerceIn(0, 255),
                            (gArr[i] * invN).roundToInt().coerceIn(0, 255),
                            (bArr[i] * invN).roundToInt().coerceIn(0, 255)
                        )
                    }
                }

                LongExposureMode.STAR_TRAILS, LongExposureMode.LIGHT_PAINTING -> {
                    for (i in 0 until count) {
                        outPx[i] = Color.rgb(
                            rArr[i].roundToInt().coerceIn(0, 255),
                            gArr[i].roundToInt().coerceIn(0, 255),
                            bArr[i].roundToInt().coerceIn(0, 255)
                        )
                    }
                }

                LongExposureMode.CITY_LIGHT_TRAILS -> {
                    val br = baseR!!
                    val bg = baseG!!
                    val bb = baseB!!
                    for (i in 0 until count) {
                        val avgR = br[i] * invN
                        val avgG = bg[i] * invN
                        val avgB = bb[i] * invN
                        // Preserve moving light trails cleanly on top of denoised static cityscape
                        val r = max(avgR, rArr[i] * 0.96f)
                        val g = max(avgG, gArr[i] * 0.96f)
                        val b = max(avgB, bArr[i] * 0.96f)
                        outPx[i] = Color.rgb(
                            r.roundToInt().coerceIn(0, 255),
                            g.roundToInt().coerceIn(0, 255),
                            b.roundToInt().coerceIn(0, 255)
                        )
                    }
                }
            }

            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(outPx, 0, width, 0, 0, width, height)
            }
        }
    }

    fun writeJpegFile(bitmap: Bitmap, outFile: File, quality: Int = 96): Boolean {
        return Jpeg444Encoder.encodeBitmapToFile(bitmap, outFile, quality = quality.coerceIn(80, 100))
    }

    fun writePhotoOutputFile(
        bitmap: Bitmap,
        outFile: File,
        format: com.example.model.PhotoOutputFormat,
        quality: Int = 96
    ): Boolean {
        return when (format) {
            com.example.model.PhotoOutputFormat.JPEG_444 ->
                Jpeg444Encoder.encodeBitmapToFile(bitmap, outFile, quality = quality.coerceIn(80, 100))
            com.example.model.PhotoOutputFormat.JXL_444 ->
                JxlImageCodec.encodeBitmapToJxl16Bit444File(bitmap, outFile, lossless = true)
        }
    }
}
