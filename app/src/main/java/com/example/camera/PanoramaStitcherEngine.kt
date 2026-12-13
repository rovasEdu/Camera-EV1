package com.example.camera

import android.graphics.Bitmap
import android.graphics.Color
import com.example.model.PanoramaProjection
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class PanoramaTile(
    val bitmap: Bitmap,
    val yawDeg: Float,
    val pitchDeg: Float,
    val rollDeg: Float
)

/**
 * Omnidirectional Gyroscope-Guided Panorama Engine:
 * - Captures in ANY sweep direction (Left->Right, Right->Left, Up->Down, Down->Up, Diagonal, Multi-Row 360°)
 * - Supports 3 real geometric projections:
 *   1) RECTILINEAR_LOW_DISTORTION: gnomonic tangent-plane warp preserving straight vertical & horizontal lines
 *   2) CYLINDRICAL_WIDE: wide sweeping landscape projection up to 180°+
 *   3) SPHERICAL_360: full 2:1 equirectangular 360°×180° spherical panorama
 * - Smooth cosine feathering + per-tile exposure gain equalization for seamless joins
 */
class PanoramaStitcherEngine {

    private val tiles = mutableListOf<PanoramaTile>()
    private var projection: PanoramaProjection = PanoramaProjection.RECTILINEAR_LOW_DISTORTION
    private var horizontalFovDeg: Float = 66f
    private var verticalFovDeg: Float = 52f
    private var originYawDeg: Float = 0f
    private var originPitchDeg: Float = 0f
    private var minRelYaw: Float = 0f
    private var maxRelYaw: Float = 0f
    private var minRelPitch: Float = 0f
    private var maxRelPitch: Float = 0f

    @Synchronized
    fun startSession(
        projection: PanoramaProjection,
        focalLengthMmEq: Int,
        startYawDeg: Float,
        startPitchDeg: Float
    ) {
        clear()
        this.projection = projection
        // Compute true horizontal/vertical FOV from 35mm equivalent focal length
        val fEq = focalLengthMmEq.coerceIn(12, 200).toFloat()
        horizontalFovDeg = Math.toDegrees(2.0 * atan(18.0 / fEq)).toFloat().coerceIn(18f, 112f)
        verticalFovDeg = (horizontalFovDeg * 0.75f).coerceIn(14f, 92f)
        originYawDeg = startYawDeg
        originPitchDeg = startPitchDeg
    }

    @Synchronized
    fun shouldCaptureTile(yawDeg: Float, pitchDeg: Float): Boolean {
        if (tiles.isEmpty()) return true
        if (tiles.size >= 48) return false
        val relYaw = wrapAngleDeg(yawDeg - originYawDeg)
        val relPitch = (pitchDeg - originPitchDeg).coerceIn(-89f, 89f)

        // Check spherical angular distance to ALL previously captured tiles so omnidirectional sweeps never duplicate!
        val minAngularDist = tiles.minOf { t ->
            val dy = wrapAngleDeg(relYaw - t.yawDeg) * cos(Math.toRadians(relPitch.toDouble())).toFloat().coerceAtLeast(0.25f)
            val dp = relPitch - t.pitchDeg
            hypot(dy.toDouble(), dp.toDouble()).toFloat()
        }
        return minAngularDist >= projection.stepAngleDeg
    }

    @Synchronized
    fun addTile(bitmap: Bitmap, yawDeg: Float, pitchDeg: Float, rollDeg: Float): Triple<Int, Float, Float> {
        val relYaw = wrapAngleDeg(yawDeg - originYawDeg)
        val relPitch = (pitchDeg - originPitchDeg).coerceIn(-89f, 89f)

        // Downscale each tile cleanly to a fast stitching working resolution (~960px long edge)
        val maxDim = 960
        val scale = (maxDim.toFloat() / max(bitmap.width, bitmap.height).toFloat()).coerceAtMost(1f)
        val tileBmp = if (scale < 0.99f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).roundToInt().coerceAtLeast(64),
                (bitmap.height * scale).roundToInt().coerceAtLeast(64),
                true
            )
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }

        tiles += PanoramaTile(tileBmp, relYaw, relPitch, rollDeg)
        minRelYaw = min(minRelYaw, relYaw)
        maxRelYaw = max(maxRelYaw, relYaw)
        minRelPitch = min(minRelPitch, relPitch)
        maxRelPitch = max(maxRelPitch, relPitch)

        val sweptH = (maxRelYaw - minRelYaw).coerceIn(0f, 360f)
        val sweptV = (maxRelPitch - minRelPitch).coerceIn(0f, 180f)
        return Triple(tiles.size, sweptH, sweptV)
    }

    @Synchronized
    fun tileCount(): Int = tiles.size

    @Synchronized
    fun stitchFinalBitmap(): Bitmap? {
        if (tiles.isEmpty()) return null
        if (tiles.size == 1) {
            return tiles.first().bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }

        val captured = tiles.toList()
        val halfHfovRad = Math.toRadians(horizontalFovDeg * 0.5).toFloat()
        val halfVfovRad = Math.toRadians(verticalFovDeg * 0.5).toFloat()
        val tanHalfH = tan(halfHfovRad.toDouble()).toFloat()
        val tanHalfV = tan(halfVfovRad.toDouble()).toFloat()

        val outW: Int
        val outH: Int
        val yawMinDeg: Float
        val yawMaxDeg: Float
        val pitchMinDeg: Float
        val pitchMaxDeg: Float

        when (projection) {
            PanoramaProjection.SPHERICAL_360 -> {
                yawMinDeg = -180f
                yawMaxDeg = 180f
                pitchMinDeg = -90f
                pitchMaxDeg = 90f
                outW = 3600
                outH = 1800
            }

            PanoramaProjection.CYLINDRICAL_WIDE -> {
                yawMinDeg = (minRelYaw - horizontalFovDeg * 0.52f).coerceAtLeast(-180f)
                yawMaxDeg = (maxRelYaw + horizontalFovDeg * 0.52f).coerceAtMost(180f)
                pitchMinDeg = (minRelPitch - verticalFovDeg * 0.52f).coerceAtLeast(-82f)
                pitchMaxDeg = (maxRelPitch + verticalFovDeg * 0.52f).coerceAtMost(82f)
                val spanYaw = (yawMaxDeg - yawMinDeg).coerceAtLeast(horizontalFovDeg)
                val spanPitch = (pitchMaxDeg - pitchMinDeg).coerceAtLeast(verticalFovDeg)
                val pxPerDeg = min(24f, 4096f / max(spanYaw, spanPitch))
                outW = (spanYaw * pxPerDeg).roundToInt().coerceIn(640, 4096)
                outH = (spanPitch * pxPerDeg).roundToInt().coerceIn(480, 2400)
            }

            PanoramaProjection.RECTILINEAR_LOW_DISTORTION -> {
                // Clamp rectilinear FOV to <= 118° to preserve distortion-free straight lines
                yawMinDeg = (minRelYaw - horizontalFovDeg * 0.5f).coerceAtLeast(-59f)
                yawMaxDeg = (maxRelYaw + horizontalFovDeg * 0.5f).coerceAtMost(59f)
                pitchMinDeg = (minRelPitch - verticalFovDeg * 0.5f).coerceAtLeast(-52f)
                pitchMaxDeg = (maxRelPitch + verticalFovDeg * 0.5f).coerceAtMost(52f)
                val tanMinX = tan(Math.toRadians(yawMinDeg.toDouble())).toFloat()
                val tanMaxX = tan(Math.toRadians(yawMaxDeg.toDouble())).toFloat()
                val tanMinY = tan(Math.toRadians(pitchMinDeg.toDouble())).toFloat()
                val tanMaxY = tan(Math.toRadians(pitchMaxDeg.toDouble())).toFloat()
                val spanX = (tanMaxX - tanMinX).coerceAtLeast(0.4f)
                val spanY = (tanMaxY - tanMinY).coerceAtLeast(0.3f)
                val scale = min(3600f / spanX, 2400f / spanY)
                outW = (spanX * scale).roundToInt().coerceIn(640, 3600)
                outH = (spanY * scale).roundToInt().coerceIn(480, 2400)
            }
        }

        val totalPx = outW * outH
        val accR = FloatArray(totalPx)
        val accG = FloatArray(totalPx)
        val accB = FloatArray(totalPx)
        val accW = FloatArray(totalPx)

        // Pre-extract pixel arrays and compute mean luminance for exposure gain equalization across tiles
        val tileBuffers = captured.map { tile ->
            val tw = tile.bitmap.width
            val th = tile.bitmap.height
            val px = IntArray(tw * th)
            tile.bitmap.getPixels(px, 0, tw, 0, 0, tw, th)
            var sumL = 0.0
            var samples = 0
            var i = 0
            while (i < px.size) {
                val c = px[i]
                sumL += (((c shr 16) and 0xFF) * 0.299 + ((c shr 8) and 0xFF) * 0.587 + (c and 0xFF) * 0.114)
                samples++
                i += 16
            }
            val meanL = (sumL / samples.coerceAtLeast(1)).toFloat().coerceAtLeast(12f)
            Triple(tile, px, meanL)
        }
        val globalMeanL = (tileBuffers.map { it.third }.average()).toFloat().coerceAtLeast(12f)

        val tanMinXRect = tan(Math.toRadians(yawMinDeg.toDouble())).toFloat()
        val tanMaxXRect = tan(Math.toRadians(yawMaxDeg.toDouble())).toFloat()
        val tanMinYRect = tan(Math.toRadians(pitchMinDeg.toDouble())).toFloat()
        val tanMaxYRect = tan(Math.toRadians(pitchMaxDeg.toDouble())).toFloat()

        // Inverse-map every output pixel onto unit sphere ray (rx, ry, rz), then project into each tile's camera frame
        for (oy in 0 until outH) {
            val vNorm = oy.toFloat() / (outH - 1).coerceAtLeast(1)
            val rowOffset = oy * outW
            for (ox in 0 until outW) {
                val uNorm = ox.toFloat() / (outW - 1).coerceAtLeast(1)

                val rx: Float
                val ry: Float
                val rz: Float
                when (projection) {
                    PanoramaProjection.RECTILINEAR_LOW_DISTORTION -> {
                        val pxPlane = tanMinXRect + uNorm * (tanMaxXRect - tanMinXRect)
                        val pyPlane = tanMaxYRect - vNorm * (tanMaxYRect - tanMinYRect)
                        val norm = sqrt(pxPlane * pxPlane + pyPlane * pyPlane + 1f)
                        rx = pxPlane / norm
                        ry = pyPlane / norm
                        rz = 1f / norm
                    }

                    PanoramaProjection.CYLINDRICAL_WIDE -> {
                        val yawRad = Math.toRadians((yawMinDeg + uNorm * (yawMaxDeg - yawMinDeg)).toDouble()).toFloat()
                        val pitchRad = Math.toRadians((pitchMaxDeg - vNorm * (pitchMaxDeg - pitchMinDeg)).toDouble()).toFloat()
                        val cp = cos(pitchRad)
                        rx = sin(yawRad) * cp
                        ry = sin(pitchRad)
                        rz = cos(yawRad) * cp
                    }

                    PanoramaProjection.SPHERICAL_360 -> {
                        val yawRad = ((uNorm - 0.5f) * 2.0 * PI).toFloat()
                        val pitchRad = ((0.5f - vNorm) * PI).toFloat()
                        val cp = cos(pitchRad)
                        rx = sin(yawRad) * cp
                        ry = sin(pitchRad)
                        rz = cos(yawRad) * cp
                    }
                }

                for ((tile, px, meanL) in tileBuffers) {
                    val yawT = Math.toRadians(tile.yawDeg.toDouble()).toFloat()
                    val pitchT = Math.toRadians(tile.pitchDeg.toDouble()).toFloat()
                    val rollT = Math.toRadians(tile.rollDeg.toDouble()).toFloat()

                    // Rotate world ray into tile camera frame (inverse yaw -> inverse pitch -> inverse roll)
                    val cy = cos(-yawT)
                    val sy = sin(-yawT)
                    val x1 = rx * cy + rz * sy
                    val y1 = ry
                    val z1 = -rx * sy + rz * cy

                    val cp = cos(-pitchT)
                    val sp = sin(-pitchT)
                    val x2 = x1
                    val y2 = y1 * cp - z1 * sp
                    val z2 = y1 * sp + z1 * cp
                    if (z2 <= 0.15f) continue

                    val cr = cos(-rollT)
                    val sr = sin(-rollT)
                    val cx = x2 * cr - y2 * sr
                    val cy2 = x2 * sr + y2 * cr

                    val uTile = 0.5f + (cx / z2) / (2f * tanHalfH)
                    val vTile = 0.5f - (cy2 / z2) / (2f * tanHalfV)
                    if (uTile < 0.005f || uTile > 0.995f || vTile < 0.005f || vTile > 0.995f) continue

                    val tw = tile.bitmap.width
                    val th = tile.bitmap.height
                    val tx = (uTile * (tw - 1)).roundToInt().coerceIn(0, tw - 1)
                    val ty = (vTile * (th - 1)).roundToInt().coerceIn(0, th - 1)
                    val c = px[ty * tw + tx]

                    // Smooth cosine feathering weight peaking at tile center -> invisible overlap transitions!
                    val edgeX = sin(uTile * PI).toFloat().coerceAtLeast(0.001f)
                    val edgeY = sin(vTile * PI).toFloat().coerceAtLeast(0.001f)
                    val weight = (edgeX * edgeY).let { it * it }
                    val gain = (globalMeanL / meanL).coerceIn(0.75f, 1.35f)

                    val idx = rowOffset + ox
                    accR[idx] += ((c shr 16) and 0xFF) * gain * weight
                    accG[idx] += ((c shr 8) and 0xFF) * gain * weight
                    accB[idx] += (c and 0xFF) * gain * weight
                    accW[idx] += weight
                }
            }
        }

        val outPixels = IntArray(totalPx)
        for (i in 0 until totalPx) {
            val wSum = accW[i]
            if (wSum > 0.0001f) {
                val inv = 1f / wSum
                outPixels[i] = Color.rgb(
                    (accR[i] * inv).roundToInt().coerceIn(0, 255),
                    (accG[i] * inv).roundToInt().coerceIn(0, 255),
                    (accB[i] * inv).roundToInt().coerceIn(0, 255)
                )
            } else {
                outPixels[i] = Color.rgb(8, 9, 11)
            }
        }

        return Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, outW, 0, 0, outW, outH)
        }
    }

    @Synchronized
    fun clear() {
        tiles.forEach { runCatching { it.bitmap.recycle() } }
        tiles.clear()
        minRelYaw = 0f
        maxRelYaw = 0f
        minRelPitch = 0f
        maxRelPitch = 0f
    }

    companion object {
        fun wrapAngleDeg(deg: Float): Float {
            var a = deg % 360f
            if (a > 180f) a -= 360f
            if (a < -180f) a += 360f
            return a
        }

        fun describeSweepDirection(relYaw: Float, relPitch: Float): String {
            val ay = abs(relYaw)
            val ap = abs(relPitch)
            return when {
                ay < 5f && ap < 5f -> "Mova em qualquer direção (← → ↑ ↓ ou 360°)"
                ay >= ap * 1.4f -> if (relYaw > 0f) "Varrendo para a Direita (${ay.roundToInt()}°)" else "Varrendo para a Esquerda (${ay.roundToInt()}°)"
                ap >= ay * 1.4f -> if (relPitch > 0f) "Varrendo para Cima (${ap.roundToInt()}°)" else "Varrendo para Baixo (${ap.roundToInt()}°)"
                else -> "Varredura 3D Livre (${ay.roundToInt()}° × ${ap.roundToInt()}°)"
            }
        }
    }
}
