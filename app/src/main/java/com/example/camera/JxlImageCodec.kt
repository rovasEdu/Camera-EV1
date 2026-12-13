package com.example.camera

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.util.Half
import android.util.Log
import com.awxkee.jxlcoder.JxlChannelsConfiguration
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.JxlCompressionOption
import com.awxkee.jxlcoder.JxlDecodingSpeed
import com.awxkee.jxlcoder.JxlEffort
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * High-precision JPEG XL (ISO/IEC 18181) Chroma 4:4:4 encoder & decoder powered by `libjxl`
 * (`io.github.awxkee:jxl-coder`).
 *
 * - **Photo Mode**: encodes in **Chroma 4:4:4 at 16 bits/channel** (`Bitmap.Config.RGBA_F16` +
 *   `JxlChannelsConfiguration.RGB` + lossless/modular 4:4:4 precision).
 * - **RAW Companion Mode**: encodes in **Chroma 4:4:4 matching the exact RAW bit depth per channel**
 *   (10 / 12 / 14 / 16 bits/ch from [DngMetadataPatcher.CalibratedRgbFrame]) with zero chroma subsampling.
 * - **Gallery Viewer**: decodes `.jxl` files back into displayable Android [Bitmap]s.
 */
object JxlImageCodec {

    private const val TAG = "JxlImageCodec"

    /**
     * Encodes an Android [Bitmap] into a **Chroma 4:4:4 16-bit/channel** JPEG XL file (Photo Mode).
     * Automatically promotes 8-bit `ARGB_8888` bitmaps to `RGBA_F16` (16-bit/channel) on API 26+.
     */
    fun encodeBitmapToJxl16Bit444File(
        bitmap: Bitmap,
        outFile: File,
        lossless: Boolean = true
    ): Boolean {
        return runCatching {
            val encoded = encodeBitmapToJxl16Bit444Bytes(bitmap, lossless) ?: return false
            FileOutputStream(outFile).use { fos ->
                fos.write(encoded)
                fos.flush()
            }
            true
        }.onFailure {
            Log.w(TAG, "JXL 16-bit 4:4:4 file write failed: ${it.message}")
        }.getOrDefault(false)
    }

    fun encodeBitmapToJxl16Bit444Bytes(
        bitmap: Bitmap,
        lossless: Boolean = true
    ): ByteArray? {
        return runCatching {
            val f16Bitmap = promoteToRgbaF16(bitmap)
            val shouldRecycle = f16Bitmap !== bitmap
            try {
                encodeInternal(f16Bitmap, lossless)
            } finally {
                if (shouldRecycle && !f16Bitmap.isRecycled) f16Bitmap.recycle()
            }
        }.onFailure {
            Log.w(TAG, "JXL 16-bit 4:4:4 encode failed: ${it.message}")
        }.getOrNull()
    }

    /**
     * Encodes a color-calibrated [DngMetadataPatcher.CalibratedRgbFrame] (already quantized to the
     * exact RAW bit depth per channel: 10 / 12 / 14 / 16 bits/ch) into a **Chroma 4:4:4** JPEG XL file.
     */
    fun encodeCalibratedRgbToJxlFile(
        frame: DngMetadataPatcher.CalibratedRgbFrame,
        outFile: File,
        lossless: Boolean = true
    ): Boolean {
        return runCatching {
            val encoded = encodeCalibratedRgbToJxlBytes(frame, lossless) ?: return false
            FileOutputStream(outFile).use { fos ->
                fos.write(encoded)
                fos.flush()
            }
            true
        }.onFailure {
            Log.w(TAG, "RAW companion JXL (${frame.bitsPerChannel}-bit/ch 4:4:4) write failed: ${it.message}")
        }.getOrDefault(false)
    }

    fun encodeCalibratedRgbToJxlBytes(
        frame: DngMetadataPatcher.CalibratedRgbFrame,
        lossless: Boolean = true
    ): ByteArray? {
        return runCatching {
            val bitmap = createBitmapFromCalibratedRgb(frame)
            try {
                encodeInternal(bitmap, lossless)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }.onFailure {
            Log.w(TAG, "RAW companion JXL encode failed: ${it.message}")
        }.getOrNull()
    }

    /**
     * Decodes a `.jxl` file into an Android [Bitmap] scaled within [maxDimension] for fast gallery preview.
     */
    fun decodeJxlFile(file: File, maxDimension: Int = 2048): Bitmap? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size < 4) return null
            val size = runCatching { JxlCoder.getSize(bytes) }.getOrNull()
            if (size != null && (size.width > maxDimension || size.height > maxDimension)) {
                val scale = maxDimension.toFloat() / maxOf(size.width, size.height).toFloat()
                val targetW = (size.width * scale).toInt().coerceAtLeast(1)
                val targetH = (size.height * scale).toInt().coerceAtLeast(1)
                JxlCoder.decodeSampled(bytes, targetW, targetH)
            } else {
                JxlCoder.decode(bytes)
            }
        }.onFailure {
            Log.w(TAG, "JXL decode failed for ${file.name}: ${it.message}")
        }.getOrNull()
    }

    private fun encodeInternal(bitmap: Bitmap, lossless: Boolean): ByteArray {
        return JxlCoder.encode(
            bitmap = bitmap,
            channelsConfiguration = JxlChannelsConfiguration.RGB,
            compressionOption = if (lossless) JxlCompressionOption.LOSSLESS else JxlCompressionOption.LOSSY,
            effort = JxlEffort.FALCON,
            decodingSpeed = JxlDecodingSpeed.FASTEST
        )
    }

    /**
     * Converts any [Bitmap] into `Bitmap.Config.RGBA_F16` (16 bits per channel, sRGB) on API 26+
     * so `libjxl` encodes full 16-bit per channel RGB 4:4:4 without 8-bit truncation.
     */
    private fun promoteToRgbaF16(src: Bitmap): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return src
        if (src.config == Bitmap.Config.RGBA_F16) return src

        val w = src.width
        val h = src.height
        val argb = IntArray(w * h)
        src.getPixels(argb, 0, w, 0, 0, w, h)

        val dst = Bitmap.createBitmap(
            w,
            h,
            Bitmap.Config.RGBA_F16,
            false,
            ColorSpace.get(ColorSpace.Named.SRGB)
        )
        val halfBytes = ByteBuffer.allocateDirect(w * h * 8).order(ByteOrder.LITTLE_ENDIAN)
        val oneHalf = Half.toHalf(1.0f)
        val inv255 = 1.0f / 255.0f
        for (i in argb.indices) {
            val px = argb[i]
            val r = ((px ushr 16) and 0xFF) * inv255
            val g = ((px ushr 8) and 0xFF) * inv255
            val b = (px and 0xFF) * inv255
            halfBytes.putShort(Half.toHalf(r))
            halfBytes.putShort(Half.toHalf(g))
            halfBytes.putShort(Half.toHalf(b))
            halfBytes.putShort(oneHalf)
        }
        halfBytes.rewind()
        dst.copyPixelsFromBuffer(halfBytes)
        return dst
    }

    /**
     * Packs a calibrated [DngMetadataPatcher.CalibratedRgbFrame] directly into a 16-bit/ch
     * `RGBA_F16` [Bitmap] (preserving exact 10/12/14/16-bit quantization steps) on API 26+,
     * or `ARGB_8888` on API 24–25.
     */
    private fun createBitmapFromCalibratedRgb(frame: DngMetadataPatcher.CalibratedRgbFrame): Bitmap {
        val w = frame.width
        val h = frame.height
        val count = w * h

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val dst = Bitmap.createBitmap(
                w,
                h,
                Bitmap.Config.RGBA_F16,
                false,
                ColorSpace.get(ColorSpace.Named.SRGB)
            )
            val buf = ByteBuffer.allocateDirect(count * 8).order(ByteOrder.LITTLE_ENDIAN)
            val oneHalf = Half.toHalf(1.0f)
            for (i in 0 until count) {
                buf.putShort(Half.toHalf(frame.r[i].coerceIn(0f, 1f)))
                buf.putShort(Half.toHalf(frame.g[i].coerceIn(0f, 1f)))
                buf.putShort(Half.toHalf(frame.b[i].coerceIn(0f, 1f)))
                buf.putShort(oneHalf)
            }
            buf.rewind()
            dst.copyPixelsFromBuffer(buf)
            return dst
        }

        val argb = IntArray(count)
        for (i in 0 until count) {
            val r8 = (frame.r[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
            val g8 = (frame.g[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
            val b8 = (frame.b[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
            argb[i] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(argb, 0, w, 0, 0, w, h)
        }
    }
}
