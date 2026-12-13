package com.example.hardware

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import java.io.File
import java.io.FileWriter
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.atan2
import kotlin.math.sqrt

data class GyroSample(
    val timestampNs: Long,
    val gx: Float,
    val gy: Float,
    val gz: Float
)

class GyroTelemetryManager(
    context: Context,
    private val onHorizonUpdate: (rollDeg: Float, pitchDeg: Float) -> Unit,
    private val onAttitude3dUpdate: (yawDeg: Float, pitchDeg: Float, rollDeg: Float) -> Unit = { _, _, _ -> }
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    @Volatile
    private var isLogging = false
    private val recordedSamples = CopyOnWriteArrayList<GyroSample>()
    private var lastUiUpdateMs = 0L
    private var lastAttitudeMs = 0L

    fun start() {
        accelSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        gyroSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        rotationSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
    }

    fun startLoggingSession() {
        recordedSamples.clear()
        isLogging = true
    }

    fun stopLoggingAndExport(targetFile: File?): Int {
        isLogging = false
        val count = recordedSamples.size
        if (targetFile != null && count > 0) {
            runCatching {
                FileWriter(targetFile).use { writer ->
                    writer.appendLine("timestamp_ns,gyro_x_rad_s,gyro_y_rad_s,gyro_z_rad_s")
                    for (s in recordedSamples) {
                        writer.appendLine("${s.timestampNs},${s.gx},${s.gy},${s.gz}")
                    }
                }
            }
        }
        recordedSamples.clear()
        return count
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                if (isLogging && recordedSamples.size < 120_000) {
                    recordedSamples.add(
                        GyroSample(
                            timestampNs = event.timestamp,
                            gx = event.values[0],
                            gy = event.values[1],
                            gz = event.values[2]
                        )
                    )
                }
            }
            Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR -> {
                val now = System.currentTimeMillis()
                if (now - lastAttitudeMs < 30L) return
                lastAttitudeMs = now
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                // Remap so phone held upright looking forward has yaw = azimuth, pitch = tilt up/down, roll = horizon tilt
                SensorManager.remapCoordinateSystem(
                    rotationMatrix,
                    SensorManager.AXIS_X,
                    SensorManager.AXIS_Z,
                    remappedMatrix
                )
                SensorManager.getOrientation(remappedMatrix, orientationAngles)
                val yawDeg = Math.toDegrees(orientationAngles[0].toDouble()).toFloat()
                val pitchDeg = -Math.toDegrees(orientationAngles[1].toDouble()).toFloat()
                val rollDeg = Math.toDegrees(orientationAngles[2].toDouble()).toFloat()
                onAttitude3dUpdate(yawDeg, pitchDeg, rollDeg)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val now = System.currentTimeMillis()
                if (now - lastUiUpdateMs < 50L) return
                lastUiUpdateMs = now
                val ax = event.values[0]
                val ay = event.values[1]
                val az = event.values[2]
                val roll = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
                val pitch = Math.toDegrees(
                    atan2(az.toDouble(), sqrt((ax * ax + ay * ay).toDouble()))
                ).toFloat()
                onHorizonUpdate(roll, pitch)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
