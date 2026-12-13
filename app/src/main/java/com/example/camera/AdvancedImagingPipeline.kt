package com.example.camera

import android.graphics.Bitmap
import android.os.Build
import com.example.model.AdvancedImagingSettings
import com.example.model.FormatNoiseReductionConfig
import com.example.model.NoiseReductionFormat
import com.example.model.NoiseReductionMethod
import com.example.model.PhotoHighlightReconConfig
import com.example.model.PhotoOutputFormat
import com.example.model.RadialEdgeCorrectionConfig
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Memory-bounded (strip/tile-based) Advanced Computational Imaging Engine for PhotonLeitz:
 * 1. Inpaint Opposed (Coloropp) highlight reconstruction + Highlight Threshold & Compression (JPG/JXL)
 * 2. Per-format Spatial Multi-Scale Noise Reduction (Wavelet À-Trous, Bilateral, NLM, Median+Chroma)
 *    for RGB photos (JPG/JXL) AND CFA-preserving 16-bit Bayer RAW (DNG / MCRAW / DNG Sequence)
 * 3. Brown-Conrady Optical Distortion Correction (barrel/pincushion undistortion)
 * 4. Gradual Radial Border Correction (exposure/vignette, contrast, sharpness, luma noise,
 *    chroma noise, texture, clarity, dehaze)
 * 5. Edge-aware halo-free Photo Sharpness for JPG/JXL
 */
object AdvancedImagingPipeline {

    private const val STRIP_H = 48

    private val srgbToLinLut = FloatArray(256) { v ->
        val x = v / 255f
        if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
    }

    private fun linToSrgbByte(v: Float): Int {
        val c = v.coerceIn(0f, 1f)
        val s = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f
        return (s * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val denom = (edge1 - edge0).coerceAtLeast(1e-4f)
        val t = ((x - edge0) / denom).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Pure-JVM testable RGB Inpaint Opposed (Coloropp) highlight reconstruction + soft compression.
     * Reconstructs clipped channel(s) above [config.highlightThreshold] using opponent chrominance
     * offsets `(R-G, B-G)` estimated from unclipped pixels, then smoothly compresses luminance
     * above threshold using [config.highlightCompression].
     *
     * Operates in-place on interleaved linear RGB [rgb] of size `width * height * 3`.
     */
    fun applyInpaintOpposedColoroppLinear(
        rgb: FloatArray,
        width: Int,
        height: Int,
        config: PhotoHighlightReconConfig
    ) {
        if (!config.enabled || width <= 2 || height <= 2) return
        val thresh = config.highlightThreshold.coerceIn(0.65f, 0.99f)
        val comp = config.highlightCompression.coerceIn(0f, 1f)
        val pixelCount = width * height

        // Pass 1: Estimate global & local opponent chrominance offsets (R-G, B-G, R-B) from bright unclipped reference pixels
        var refRG = 0.0
        var refBG = 0.0
        var refCount = 0
        var hasAnyClipped = false

        var p = 0
        while (p < pixelCount) {
            val base = p * 3
            val r = rgb[base]
            val g = rgb[base + 1]
            val b = rgb[base + 2]
            val maxC = max(r, max(g, b))
            if (maxC >= thresh) {
                hasAnyClipped = true
            } else if (maxC >= thresh * 0.65f) {
                refRG += (r - g)
                refBG += (b - g)
                refCount++
            }
            p++
        }

        if (!hasAnyClipped) return

        val globalOppRG = if (refCount > 0) (refRG / refCount).toFloat() else 0f
        val globalOppBG = if (refCount > 0) (refBG / refCount).toFloat() else 0f

        // Pass 2: Inpaint clipped channels via opponent chrominance (local 3x3 unclipped neighbors + global fallback)
        // followed by hue-preserving Highlight Compression shoulder above threshold.
        val outCopy = rgb.copyOf()
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val idx = (rowOff + x) * 3
                var r = outCopy[idx]
                var g = outCopy[idx + 1]
                var b = outCopy[idx + 2]

                val clipR = r >= thresh
                val clipG = g >= thresh
                val clipB = b >= thresh

                if (clipR || clipG || clipB) {
                    // Estimate local opponent offsets from unclipped 5x5 sparse ring around (x, y)
                    var locRG = 0f
                    var locBG = 0f
                    var locW = 0f
                    for (dy in -2..2 step 2) {
                        val ny = (y + dy).coerceIn(0, height - 1)
                        val nRow = ny * width
                        for (dx in -2..2 step 2) {
                            if (dx == 0 && dy == 0) continue
                            val nx = (x + dx).coerceIn(0, width - 1)
                            val nIdx = (nRow + nx) * 3
                            val nr = outCopy[nIdx]
                            val ng = outCopy[nIdx + 1]
                            val nb = outCopy[nIdx + 2]
                            if (nr < thresh && ng < thresh && nb < thresh) {
                                locRG += (nr - ng)
                                locBG += (nb - ng)
                                locW += 1f
                            }
                        }
                    }
                    val oppRG = if (locW >= 1f) (locRG / locW) * 0.75f + globalOppRG * 0.25f else globalOppRG
                    val oppBG = if (locW >= 1f) (locBG / locW) * 0.75f + globalOppBG * 0.25f else globalOppBG

                    // Inpaint Opposed reconstruction: infer clipped channel(s) from unclipped reference channel(s)
                    val clippedCount = (if (clipR) 1 else 0) + (if (clipG) 1 else 0) + (if (clipB) 1 else 0)
                    when (clippedCount) {
                        1 -> {
                            if (clipR) r = max(r, g + oppRG)
                            else if (clipG) g = max(g, 0.5f * ((r - oppRG) + (b - oppBG)))
                            else if (clipB) b = max(b, g + oppBG)
                        }
                        2 -> {
                            if (!clipG) {
                                r = max(r, g + oppRG)
                                b = max(b, g + oppBG)
                            } else if (!clipR) {
                                val gEst = max(g, r - oppRG)
                                g = gEst
                                b = max(b, gEst + oppBG)
                            } else {
                                val gEst = max(g, b - oppBG)
                                g = gEst
                                r = max(r, gEst + oppRG)
                            }
                        }
                        3 -> {
                            // All 3 channels clipped: desaturate gently toward neutral white + local opponent tint
                            val mean = (r + g + b) / 3f
                            r = mean + oppRG * 0.15f
                            g = mean
                            b = mean + oppBG * 0.15f
                        }
                    }

                    // Smooth hue-preserving Highlight Compression shoulder above threshold:
                    // comp=0 -> no compression (identity up to 1.0); higher comp -> progressively stronger roll-off into [thresh, 1.0]
                    if (comp > 0.001f) {
                        val peak = max(r, max(g, b))
                        if (peak > thresh) {
                            val excess = peak - thresh
                            val headroom = (1.0f - thresh).coerceAtLeast(0.02f)
                            val shoulder = headroom * (excess / (excess + headroom * (0.65f + comp * 3.8f)))
                            val uncompressedPeak = peak.coerceAtMost(1.0f)
                            val compressedPeak = (thresh + shoulder).coerceIn(thresh, 1.0f)
                            val targetPeak = uncompressedPeak * (1f - comp) + compressedPeak * comp
                            val scale = targetPeak / peak.coerceAtLeast(1e-5f)
                            r *= scale
                            g *= scale
                            b *= scale
                        }
                    }
                }

                rgb[idx] = r.coerceIn(0f, 1f)
                rgb[idx + 1] = g.coerceIn(0f, 1f)
                rgb[idx + 2] = b.coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Pure-JVM testable CFA-preserving 16-bit Bayer Noise Reduction for RAW DNG, MCRAW & DNG Sequences.
     * Operates STRICTLY within same-color Bayer channels (stride = 2 in X and Y), guaranteeing zero
     * demosaic cross-talk or false-color artifacts while honoring method, strength, details, luma & scales.
     */
    fun denoiseBayer16InPlace(
        bayer16: ShortArray,
        width: Int,
        height: Int,
        blackLevel: Float,
        whiteLevel: Float,
        config: FormatNoiseReductionConfig
    ): Boolean {
        if (!config.enabled || config.method == NoiseReductionMethod.HARDWARE_ISP) return false
        if (config.strength <= 0.01f || width < 8 || height < 8 || bayer16.size < width * height) return false

        val range = (whiteLevel - blackLevel).coerceAtLeast(255f)
        val strength = config.strength.coerceIn(0f, 1f)
        val detail = config.detailPreservation.coerceIn(0f, 1f)
        val lumaFactor = (0.35f + 0.65f * config.lumaWeight.coerceIn(0f, 1f))
        val scales = config.scales.coerceIn(1, 5)
        // Edge threshold shrinks when detailPreservation is high
        val sigmaRange = range * (0.012f + strength * 0.065f) * (1.15f - detail * 0.85f) * lumaFactor
        val invTwoSigmaSq = 1f / (2f * sigmaRange * sigmaRange).coerceAtLeast(1f)
        val blend = (strength * (0.45f + 0.55f * lumaFactor)).coerceIn(0.05f, 0.92f)

        val src = bayer16.copyOf()
        val maxStep = when (config.method) {
            NoiseReductionMethod.WAVELET_ATROUS -> (1 shl (scales - 1).coerceAtMost(3)) * 2
            NoiseReductionMethod.BILATERAL_EDGE -> 2 * scales.coerceAtMost(3)
            NoiseReductionMethod.NON_LOCAL_MEANS -> 4
            NoiseReductionMethod.MEDIAN_CHROMA -> 2
            NoiseReductionMethod.HARDWARE_ISP -> return false
        }

        val neighbors = IntArray(5)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val center = src[rowOff + x].toInt() and 0xFFFF
                if (center <= blackLevel.toInt() + 2 || center >= whiteLevel.toInt() - 4) continue

                val filtered: Float = when (config.method) {
                    NoiseReductionMethod.MEDIAN_CHROMA -> {
                        val ym = (y - 2).coerceAtLeast(y and 1)
                        val yp = (y + 2).coerceAtMost(height - 1 - ((height - 1 - y) and 1))
                        val xm = (x - 2).coerceAtLeast(x and 1)
                        val xp = (x + 2).coerceAtMost(width - 1 - ((width - 1 - x) and 1))
                        neighbors[0] = center
                        neighbors[1] = src[ym * width + x].toInt() and 0xFFFF
                        neighbors[2] = src[yp * width + x].toInt() and 0xFFFF
                        neighbors[3] = src[rowOff + xm].toInt() and 0xFFFF
                        neighbors[4] = src[rowOff + xp].toInt() and 0xFFFF
                        neighbors.sort()
                        neighbors[2].toFloat()
                    }
                    else -> {
                        // Same-CFA 4-tap or multi-scale À-Trous / Bilateral / NLM edge-aware average
                        var sum = center.toFloat()
                        var wSum = 1f
                        var step = 2
                        while (step <= maxStep) {
                            val ym = if (y - step >= 0) y - step else y
                            val yp = if (y + step < height) y + step else y
                            val xm = if (x - step >= 0) x - step else x
                            val xp = if (x + step < width) x + step else x

                            val samples = intArrayOf(
                                src[ym * width + x].toInt() and 0xFFFF,
                                src[yp * width + x].toInt() and 0xFFFF,
                                src[rowOff + xm].toInt() and 0xFFFF,
                                src[rowOff + xp].toInt() and 0xFFFF
                            )
                            val spatialW = 1f / (1f + (step * 0.25f))
                            for (s in samples) {
                                val diff = (s - center).toFloat()
                                val w = spatialW * exp(-diff * diff * invTwoSigmaSq)
                                sum += s * w
                                wSum += w
                            }
                            step *= 2
                        }
                        sum / wSum
                    }
                }
                val merged = (center * (1f - blend) + filtered * blend).roundToInt().coerceIn(0, 65535)
                bayer16[rowOff + x] = merged.toShort()
            }
        }
        return true
    }

    /**
     * Full strip-based post-processing pipeline for JPG & JXL Bitmaps:
     * 1. Optional Brown-Conrady Optical Distortion Correction
     * 2. Optional Inpaint Opposed (Coloropp) Highlight Reconstruction + Threshold + Compression
     * 3. Optional Per-Format Noise Reduction (JPEG vs JXL: method, strength, details, luma, scales)
     * 4. Optional Gradual Radial Border Correction (exposure/vignette, contrast, sharpness,
     *    luma noise, chroma noise, texture, clarity, dehaze)
     * 5. Optional Photo Sharpness Level (0..2)
     *
     * Returns a processed Bitmap (preserving Gainmap on Android 14+ if present) without allocating
     * full-frame FloatArrays!
     */
    fun applyPhotoPostProcessing(
        source: Bitmap,
        outputFormat: PhotoOutputFormat,
        settings: AdvancedImagingSettings,
        focalLengthMm: Int = 23,
        lensDistortionCoeffs: FloatArray? = null,
        skipOpticalDistortionIfHardwareApplied: Boolean = false
    ): Bitmap {
        val nrFormat = if (outputFormat == PhotoOutputFormat.JXL_444) {
            NoiseReductionFormat.JXL
        } else {
            NoiseReductionFormat.JPEG
        }
        val nrCfg = settings.noiseFor(nrFormat)
        val useSoftwareNr = nrCfg.enabled && nrCfg.method != NoiseReductionMethod.HARDWARE_ISP && nrCfg.strength > 0.01f
        val useHighlightRecon = settings.photoHighlightRecon.enabled
        val useRadial = settings.radialEdgeCorrection.hasActiveAdjustments
        val useSharpness = settings.photoSharpnessLevel > 0.01f
        val wantDistortion = if (outputFormat == PhotoOutputFormat.JXL_444) {
            settings.opticalDistortion.correctJxl
        } else {
            settings.opticalDistortion.correctJpeg
        }
        val useSoftwareDistortion = wantDistortion && !skipOpticalDistortionIfHardwareApplied

        if (!useSoftwareNr && !useHighlightRecon && !useRadial && !useSharpness && !useSoftwareDistortion) {
            return source
        }

        val w = source.width
        val h = source.height
        if (w < 8 || h < 8) return source

        // Step 1: Optional Brown-Conrady Optical Distortion Correction (operates cleanly with bilinear sampling)
        var working = if (useSoftwareDistortion) {
            applyBrownConradyUndistort(source, focalLengthMm, lensDistortionCoeffs)
        } else {
            source
        }

        val needPixelStripPass = useSoftwareNr || useHighlightRecon || useRadial || useSharpness
        if (!needPixelStripPass) {
            copyGainmapIfPresent(source, working)
            return working
        }

        val outBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pad = computePaddingRadius(nrCfg, useSoftwareNr, useRadial, useSharpness)
        val maxBandH = STRIP_H + pad * 2
        val bandPixels = IntArray(w * maxBandH)
        val linBand = FloatArray(w * maxBandH * 3)
        val workBand = FloatArray(w * maxBandH * 3)
        val blurSmall = FloatArray(w * maxBandH * 3)
        val blurLarge = FloatArray(w * maxBandH * 3)
        val outStripPx = IntArray(w * STRIP_H)

        val radCfg = settings.radialEdgeCorrection
        val halfW = (w * 0.5f).coerceAtLeast(1f)
        val halfH = (h * 0.5f).coerceAtLeast(1f)
        val maxDist = sqrt(halfW * halfW + halfH * halfH).coerceAtLeast(1f)

        var yStart = 0
        while (yStart < h) {
            val stripH = min(STRIP_H, h - yStart)
            val readTop = (yStart - pad).coerceAtLeast(0)
            val readBottom = (yStart + stripH + pad).coerceAtMost(h)
            val bandH = readBottom - readTop
            val localYOffset = yStart - readTop

            working.getPixels(bandPixels, 0, w, 0, readTop, w, bandH)

            // Convert strip band sRGB -> linear float RGB
            val bandCount = w * bandH
            for (i in 0 until bandCount) {
                val c = bandPixels[i]
                val b = i * 3
                linBand[b] = srgbToLinLut[(c ushr 16) and 0xFF]
                linBand[b + 1] = srgbToLinLut[(c ushr 8) and 0xFF]
                linBand[b + 2] = srgbToLinLut[c and 0xFF]
            }

            // Step 2: Inpaint Opposed (Coloropp) Highlight Reconstruction + Threshold & Compression
            if (useHighlightRecon) {
                applyInpaintOpposedColoroppLinear(linBand, w, bandH, settings.photoHighlightRecon)
            }

            // Step 3: Per-Format Noise Reduction (Wavelet À-Trous / Bilateral / NLM / Median+Chroma)
            if (useSoftwareNr) {
                applyLinearNoiseReductionBand(linBand, workBand, w, bandH, nrCfg)
                System.arraycopy(workBand, 0, linBand, 0, bandCount * 3)
            }

            // Precompute small-radius blur (for Sharpness, Texture, Edge Luma/Chroma NR) and medium-radius blur (Clarity / Dehaze)
            val needSmallBlur = useSharpness || (useRadial && (
                abs(radCfg.sharpness) > 0.005f ||
                    abs(radCfg.texture) > 0.005f ||
                    radCfg.lumaNoise > 0.005f ||
                    radCfg.chromaNoise > 0.005f
                ))
            val needLargeBlur = useRadial && (abs(radCfg.clarity) > 0.005f || abs(radCfg.dehaze) > 0.005f)

            if (needSmallBlur) {
                separableBoxBlur3(linBand, workBand, blurSmall, w, bandH, radius = 1)
            }
            if (needLargeBlur) {
                separableBoxBlur3(linBand, workBand, blurLarge, w, bandH, radius = min(pad, 4).coerceAtLeast(2))
            }

            // Step 4 & 5: Gradual Radial Border Correction + Photo Sharpness -> encode to ARGB strip
            val baseSharpAmt = (settings.photoSharpnessLevel * 0.55f).coerceIn(0f, 1.25f)
            val edgeInner = radCfg.innerRadius.coerceIn(0.15f, 0.85f)
            val edgeOuter = (edgeInner + radCfg.feather.coerceIn(0.10f, 1.0f)).coerceIn(edgeInner + 0.08f, 1.35f)

            for (ly in 0 until stripH) {
                val bandY = localYOffset + ly
                val globalY = yStart + ly
                val dyNorm = (globalY - halfH) / maxDist
                val dySq = dyNorm * dyNorm
                val bandRowOff = bandY * w
                val outRowOff = ly * w

                for (x in 0 until w) {
                    val idx = (bandRowOff + x) * 3
                    var r = linBand[idx]
                    var g = linBand[idx + 1]
                    var b = linBand[idx + 2]

                    // Radial gradual border mask m in [0, 1]
                    var radialMask = 0f
                    if (useRadial) {
                        val dxNorm = (x - halfW) / maxDist
                        val dist = sqrt(dxNorm * dxNorm + dySq) * 1.4142135f // 0 at center, ~1 at corners
                        radialMask = smoothstep(edgeInner, edgeOuter, dist)
                    }

                    if (radialMask > 0.001f) {
                        val sR = if (needSmallBlur) blurSmall[idx] else r
                        val sG = if (needSmallBlur) blurSmall[idx + 1] else g
                        val sB = if (needSmallBlur) blurSmall[idx + 2] else b

                        // 4a. Border Luma & Chroma Noise Reduction
                        if (radCfg.lumaNoise > 0.005f || radCfg.chromaNoise > 0.005f) {
                            val yCur = 0.2126f * r + 0.7152f * g + 0.0722f * b
                            val yBlur = 0.2126f * sR + 0.7152f * sG + 0.0722f * sB
                            val yOut = yCur + (yBlur - yCur) * (radCfg.lumaNoise * radialMask * 0.85f).coerceIn(0f, 0.9f)

                            val cBlend = (radCfg.chromaNoise * radialMask * 0.9f).coerceIn(0f, 0.95f)
                            val crCur = r - yCur
                            val cgCur = g - yCur
                            val cbCur = b - yCur
                            val crBlur = sR - yBlur
                            val cgBlur = sG - yBlur
                            val cbBlur = sB - yBlur
                            r = (yOut + crCur + (crBlur - crCur) * cBlend).coerceAtLeast(0f)
                            g = (yOut + cgCur + (cgBlur - cgCur) * cBlend).coerceAtLeast(0f)
                            b = (yOut + cbCur + (cbBlur - cbCur) * cBlend).coerceAtLeast(0f)
                        }

                        // 4b. Border Dehaze (local veiling glare / haze removal via dark channel lift/cut)
                        if (abs(radCfg.dehaze) > 0.005f) {
                            val lR = blurLarge[idx]
                            val lG = blurLarge[idx + 1]
                            val lB = blurLarge[idx + 2]
                            val dark = min(lR, min(lG, lB))
                            val dh = radCfg.dehaze * radialMask * 0.42f
                            if (dh > 0f) {
                                val t = (1f - dh * dark * 1.4f).coerceIn(0.45f, 1f)
                                r = ((r - dark * dh * 0.55f) / t).coerceAtLeast(0f)
                                g = ((g - dark * dh * 0.55f) / t).coerceAtLeast(0f)
                                b = ((b - dark * dh * 0.55f) / t).coerceAtLeast(0f)
                            } else {
                                val mist = (-dh) * 0.35f
                                r = r * (1f - mist) + mist * 0.65f
                                g = g * (1f - mist) + mist * 0.65f
                                b = b * (1f - mist) + mist * 0.65f
                            }
                        }

                        // 4c. Border Exposure / Vignette (EV)
                        if (abs(radCfg.exposureVignette) > 0.005f) {
                            val evGain = 2.0.pow((radCfg.exposureVignette * radialMask).toDouble()).toFloat()
                            r *= evGain
                            g *= evGain
                            b *= evGain
                        }

                        // 4d. Border Contrast (pivot around 0.18 middle gray in linear space)
                        if (abs(radCfg.contrast) > 0.005f) {
                            val cExp = (1f + radCfg.contrast * radialMask * 0.55f).coerceIn(0.45f, 1.85f)
                            r = (0.18f * (r / 0.18f).coerceAtLeast(1e-6f).pow(cExp))
                            g = (0.18f * (g / 0.18f).coerceAtLeast(1e-6f).pow(cExp))
                            b = (0.18f * (b / 0.18f).coerceAtLeast(1e-6f).pow(cExp))
                        }

                        // 4e. Border Clarity (mid-frequency local contrast)
                        if (abs(radCfg.clarity) > 0.005f && needLargeBlur) {
                            val lR = blurLarge[idx]
                            val lG = blurLarge[idx + 1]
                            val lB = blurLarge[idx + 2]
                            val cl = radCfg.clarity * radialMask * 0.55f
                            r = (r + (r - lR) * cl).coerceAtLeast(0f)
                            g = (g + (g - lG) * cl).coerceAtLeast(0f)
                            b = (b + (b - lB) * cl).coerceAtLeast(0f)
                        }

                        // 4f. Border Texture (fine high-frequency detail enhancement)
                        if (abs(radCfg.texture) > 0.005f && needSmallBlur) {
                            val tx = radCfg.texture * radialMask * 0.50f
                            r = (r + (r - sR) * tx).coerceAtLeast(0f)
                            g = (g + (g - sG) * tx).coerceAtLeast(0f)
                            b = (b + (b - sB) * tx).coerceAtLeast(0f)
                        }
                    }

                    // Step 5: Global Photo Sharpness + Radial Border Sharpness (halo-clamped USM)
                    val totalSharp = baseSharpAmt + (if (useRadial) radCfg.sharpness * radialMask * 0.55f else 0f)
                    if (abs(totalSharp) > 0.005f && needSmallBlur) {
                        val sR = blurSmall[idx]
                        val sG = blurSmall[idx + 1]
                        val sB = blurSmall[idx + 2]
                        val dR = (r - sR).coerceIn(-0.18f, 0.18f)
                        val dG = (g - sG).coerceIn(-0.18f, 0.18f)
                        val dB = (b - sB).coerceIn(-0.18f, 0.18f)
                        r = (r + dR * totalSharp).coerceAtLeast(0f)
                        g = (g + dG * totalSharp).coerceAtLeast(0f)
                        b = (b + dB * totalSharp).coerceAtLeast(0f)
                    }

                    val ri = linToSrgbByte(r)
                    val gi = linToSrgbByte(g)
                    val bi = linToSrgbByte(b)
                    outStripPx[outRowOff + x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
            }

            outBitmap.setPixels(outStripPx, 0, w, 0, yStart, w, stripH)
            yStart += stripH
        }

        copyGainmapIfPresent(source, outBitmap)
        if (working !== source && !working.isRecycled) {
            working.recycle()
        }
        return outBitmap
    }

    /**
     * Brown-Conrady radial optical distortion correction using hardware `LENS_DISTORTION`
     * coefficients when available, or focal-length-calibrated distortion coefficients.
     */
    fun applyBrownConradyUndistort(
        source: Bitmap,
        focalLengthMm: Int,
        hardwareDistortion: FloatArray? = null
    ): Bitmap {
        val w = source.width
        val h = source.height
        if (w < 16 || h < 16) return source

        val k1: Float
        val k2: Float
        if (hardwareDistortion != null && hardwareDistortion.size >= 2 &&
            (abs(hardwareDistortion[0]) > 1e-4f || abs(hardwareDistortion[1]) > 1e-4f)
        ) {
            k1 = hardwareDistortion[0].coerceIn(-0.22f, 0.22f)
            k2 = hardwareDistortion[1].coerceIn(-0.10f, 0.10f)
        } else {
            // Calibrated optical model for Xiaomi 17 Ultra lenses (14mm UW mild barrel, 23mm subtle, 75mm+ minimal)
            when {
                focalLengthMm <= 16 -> {
                    k1 = -0.055f
                    k2 = 0.012f
                }
                focalLengthMm <= 30 -> {
                    k1 = -0.018f
                    k2 = 0.004f
                }
                else -> {
                    k1 = 0.008f
                    k2 = 0.0f
                }
            }
        }
        if (abs(k1) < 1e-4f && abs(k2) < 1e-4f) return source

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val normR = sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
        // Slight scale factor so corrected corners never show black borders
        val cornerScale = (1f / (1f + k1 + k2)).coerceIn(0.92f, 1.04f)

        val srcRowCache = IntArray(w * h)
        source.getPixels(srcRowCache, 0, w, 0, 0, w, h)
        val outRow = IntArray(w)

        for (y in 0 until h) {
            val ny = (y - cy) / normR
            val ny2 = ny * ny
            for (x in 0 until w) {
                val nx = (x - cx) / normR
                val r2 = nx * nx + ny2
                val radial = (1f + k1 * r2 + k2 * r2 * r2) * cornerScale
                val sx = (cx + nx * radial * normR).coerceIn(0f, (w - 1).toFloat())
                val sy = (cy + ny * radial * normR).coerceIn(0f, (h - 1).toFloat())

                val x0 = sx.toInt()
                val y0 = sy.toInt()
                val x1 = min(x0 + 1, w - 1)
                val y1 = min(y0 + 1, h - 1)
                val fx = sx - x0
                val fy = sy - y0

                val c00 = srcRowCache[y0 * w + x0]
                val c10 = srcRowCache[y0 * w + x1]
                val c01 = srcRowCache[y1 * w + x0]
                val c11 = srcRowCache[y1 * w + x1]

                val w00 = (1f - fx) * (1f - fy)
                val w10 = fx * (1f - fy)
                val w01 = (1f - fx) * fy
                val w11 = fx * fy

                val r = (((c00 ushr 16) and 0xFF) * w00 + ((c10 ushr 16) and 0xFF) * w10 +
                    ((c01 ushr 16) and 0xFF) * w01 + ((c11 ushr 16) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
                val g = (((c00 ushr 8) and 0xFF) * w00 + ((c10 ushr 8) and 0xFF) * w10 +
                    ((c01 ushr 8) and 0xFF) * w01 + ((c11 ushr 8) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
                val b = ((c00 and 0xFF) * w00 + (c10 and 0xFF) * w10 +
                    (c01 and 0xFF) * w01 + (c11 and 0xFF) * w11).roundToInt().coerceIn(0, 255)

                outRow[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setPixels(outRow, 0, w, 0, y, w, 1)
        }
        return out
    }

    private fun computePaddingRadius(
        nrCfg: FormatNoiseReductionConfig,
        useSoftwareNr: Boolean,
        useRadial: Boolean,
        useSharpness: Boolean
    ): Int {
        var p = 0
        if (useSharpness) p = max(p, 2)
        if (useRadial) p = max(p, 4)
        if (useSoftwareNr) {
            val nrRad = when (nrCfg.method) {
                NoiseReductionMethod.WAVELET_ATROUS -> (1 shl (nrCfg.scales - 1).coerceIn(0, 3)).coerceAtMost(8)
                NoiseReductionMethod.BILATERAL_EDGE -> nrCfg.scales.coerceIn(1, 4)
                NoiseReductionMethod.NON_LOCAL_MEANS -> 3
                NoiseReductionMethod.MEDIAN_CHROMA -> 2
                NoiseReductionMethod.HARDWARE_ISP -> 0
            }
            p = max(p, nrRad)
        }
        return p.coerceIn(0, 8)
    }

    /**
     * Multi-scale spatial noise reduction in linear RGB with separate Luma & Chroma blending,
     * honoring method (Wavelet À-Trous, Bilateral, NLM, Median+Chroma), strength, detailPreservation,
     * lumaWeight, and scales.
     */
    private fun applyLinearNoiseReductionBand(
        src: FloatArray,
        dst: FloatArray,
        w: Int,
        h: Int,
        cfg: FormatNoiseReductionConfig
    ) {
        val strength = cfg.strength.coerceIn(0f, 1f)
        val detail = cfg.detailPreservation.coerceIn(0f, 1f)
        val lumaW = cfg.lumaWeight.coerceIn(0f, 1f)
        val scales = cfg.scales.coerceIn(1, 5)
        val sigmaLuma = (0.015f + strength * 0.085f) * (1.15f - detail * 0.85f)
        val invTwoSigmaSq = 1f / (2f * sigmaLuma * sigmaLuma).coerceAtLeast(1e-5f)

        val lumaBlend = (strength * lumaW * 0.90f).coerceIn(0f, 0.92f)
        val chromaBlend = (strength * (0.50f + 0.50f * (1f - lumaW * 0.5f))).coerceIn(0f, 0.95f)

        val maxStep = when (cfg.method) {
            NoiseReductionMethod.WAVELET_ATROUS -> (1 shl (scales - 1).coerceAtMost(3))
            NoiseReductionMethod.BILATERAL_EDGE -> scales.coerceAtMost(4)
            NoiseReductionMethod.NON_LOCAL_MEANS -> 2
            NoiseReductionMethod.MEDIAN_CHROMA -> 1
            NoiseReductionMethod.HARDWARE_ISP -> return
        }

        val medR = FloatArray(5)
        val medG = FloatArray(5)
        val medB = FloatArray(5)

        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val cIdx = (rowOff + x) * 3
                val cr = src[cIdx]
                val cg = src[cIdx + 1]
                val cb = src[cIdx + 2]
                val cY = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb

                val fR: Float
                val fG: Float
                val fB: Float

                when (cfg.method) {
                    NoiseReductionMethod.MEDIAN_CHROMA -> {
                        val ym = (y - 1).coerceAtLeast(0)
                        val yp = (y + 1).coerceAtMost(h - 1)
                        val xm = (x - 1).coerceAtLeast(0)
                        val xp = (x + 1).coerceAtMost(w - 1)
                        val pts = intArrayOf(
                            cIdx,
                            (ym * w + x) * 3,
                            (yp * w + x) * 3,
                            (rowOff + xm) * 3,
                            (rowOff + xp) * 3
                        )
                        for (k in 0..4) {
                            val pi = pts[k]
                            medR[k] = src[pi]
                            medG[k] = src[pi + 1]
                            medB[k] = src[pi + 2]
                        }
                        medR.sort(); medG.sort(); medB.sort()
                        fR = medR[2]; fG = medG[2]; fB = medB[2]
                    }

                    NoiseReductionMethod.NON_LOCAL_MEANS -> {
                        // Fast 3x3 patch-similarity Non-Local Means
                        var sumR = cr; var sumG = cg; var sumB = cb; var sumW = 1f
                        for (dy in -maxStep..maxStep) {
                            val ny = (y + dy).coerceIn(0, h - 1)
                            for (dx in -maxStep..maxStep) {
                                if (dx == 0 && dy == 0) continue
                                val nx = (x + dx).coerceIn(0, w - 1)
                                val nIdx = (ny * w + nx) * 3
                                val nr = src[nIdx]; val ng = src[nIdx + 1]; val nb = src[nIdx + 2]
                                // Approximate patch distance using center + horizontal neighbors
                                val d0 = (nr - cr) * (nr - cr) + (ng - cg) * (ng - cg) + (nb - cb) * (nb - cb)
                                val nL = (ny * w + (nx - 1).coerceAtLeast(0)) * 3
                                val cL = (rowOff + (x - 1).coerceAtLeast(0)) * 3
                                val d1 = (src[nL] - src[cL]) * (src[nL] - src[cL]) +
                                    (src[nL + 1] - src[cL + 1]) * (src[nL + 1] - src[cL + 1])
                                val dist = (d0 + d1 * 0.5f) * 0.65f
                                val wgt = exp(-dist * invTwoSigmaSq * 0.7f)
                                sumR += nr * wgt; sumG += ng * wgt; sumB += nb * wgt; sumW += wgt
                            }
                        }
                        fR = sumR / sumW; fG = sumG / sumW; fB = sumB / sumW
                    }

                    else -> {
                        // Wavelet À-Trous multi-scale or Bilateral Edge-Aware
                        var sumR = cr; var sumG = cg; var sumB = cb; var sumW = 1f
                        var step = 1
                        while (step <= maxStep) {
                            val ym = (y - step).coerceAtLeast(0)
                            val yp = (y + step).coerceAtMost(h - 1)
                            val xm = (x - step).coerceAtLeast(0)
                            val xp = (x + step).coerceAtMost(w - 1)
                            val pts = intArrayOf(
                                (ym * w + x) * 3,
                                (yp * w + x) * 3,
                                (rowOff + xm) * 3,
                                (rowOff + xp) * 3
                            )
                            val spatialW = if (cfg.method == NoiseReductionMethod.WAVELET_ATROUS) {
                                0.5f / (1f + step * 0.35f)
                            } else {
                                1f / (1f + step * 0.5f)
                            }
                            for (pi in pts) {
                                val nr = src[pi]; val ng = src[pi + 1]; val nb = src[pi + 2]
                                val nY = 0.2126f * nr + 0.7152f * ng + 0.0722f * nb
                                val diff = nY - cY
                                val wgt = spatialW * exp(-diff * diff * invTwoSigmaSq)
                                sumR += nr * wgt; sumG += ng * wgt; sumB += nb * wgt; sumW += wgt
                            }
                            step = if (cfg.method == NoiseReductionMethod.WAVELET_ATROUS) step * 2 else step + 1
                        }
                        fR = sumR / sumW; fG = sumG / sumW; fB = sumB / sumW
                    }
                }

                // Separate Luma & Chroma blending (preserves crisp luminance edges while cleaning color noise)
                val fY = 0.2126f * fR + 0.7152f * fG + 0.0722f * fB
                val outY = cY + (fY - cY) * lumaBlend
                val outCr = (cr - cY) + ((fR - fY) - (cr - cY)) * chromaBlend
                val outCg = (cg - cY) + ((fG - fY) - (cg - cY)) * chromaBlend
                val outCb = (cb - cY) + ((fB - fY) - (cb - cY)) * chromaBlend

                dst[cIdx] = (outY + outCr).coerceIn(0f, 1f)
                dst[cIdx + 1] = (outY + outCg).coerceIn(0f, 1f)
                dst[cIdx + 2] = (outY + outCb).coerceIn(0f, 1f)
            }
        }
    }

    private fun separableBoxBlur3(
        src: FloatArray,
        temp: FloatArray,
        dst: FloatArray,
        w: Int,
        h: Int,
        radius: Int
    ) {
        val r = radius.coerceIn(1, 6)
        val inv = 1f / (2 * r + 1)
        // Horizontal pass
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                var sr = 0f; var sg = 0f; var sb = 0f
                for (dx in -r..r) {
                    val nx = (x + dx).coerceIn(0, w - 1)
                    val idx = (rowOff + nx) * 3
                    sr += src[idx]; sg += src[idx + 1]; sb += src[idx + 2]
                }
                val oIdx = (rowOff + x) * 3
                temp[oIdx] = sr * inv
                temp[oIdx + 1] = sg * inv
                temp[oIdx + 2] = sb * inv
            }
        }
        // Vertical pass
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                var sr = 0f; var sg = 0f; var sb = 0f
                for (dy in -r..r) {
                    val ny = (y + dy).coerceIn(0, h - 1)
                    val idx = (ny * w + x) * 3
                    sr += temp[idx]; sg += temp[idx + 1]; sb += temp[idx + 2]
                }
                val oIdx = (rowOff + x) * 3
                dst[oIdx] = sr * inv
                dst[oIdx + 1] = sg * inv
                dst[oIdx + 2] = sb * inv
            }
        }
    }

    private fun copyGainmapIfPresent(src: Bitmap, dst: Bitmap) {
        if (src !== dst && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && src.hasGainmap()) {
            runCatching { dst.gainmap = src.gainmap }
        }
    }
}
