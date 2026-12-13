package com.example.camera

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.Surface
import com.example.model.LensProfile
import com.example.model.VendorTagOverride
import java.lang.reflect.Constructor
import java.util.concurrent.Executor

object VendorTagInjector {

    private const val TAG = "VendorTagInjector"

    private val keyConstructor: Constructor<CaptureRequest.Key<*>>? by lazy {
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val ctor = CaptureRequest.Key::class.java.getDeclaredConstructor(
                String::class.java,
                Class::class.java
            ) as Constructor<CaptureRequest.Key<*>>
            ctor.isAccessible = true
            ctor
        }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> createVendorKey(name: String, type: Class<T>): CaptureRequest.Key<T>? {
        return runCatching {
            keyConstructor?.newInstance(name, type) as? CaptureRequest.Key<T>
        }.getOrNull()
    }

    fun isSensorModeTag(keyName: String): Boolean {
        val lower = keyName.lowercase()
        return lower.endsWith("sensor_meta_data.current_mode") ||
            lower.endsWith(".current_mode") ||
            lower.contains("sensor_mode")
    }

    /**
     * Strips CamX `sensor_meta_data.current_mode` (DCG/DSG/DAG) tags when capturing non-RAW
     * computational JPEG pipelines (PHOTO HDR/UltraHDR/MFNR, ASTRO, LONG_EXPOSURE, PANORAMA),
     * preventing the verified `vendor.camx.provider-service` crash while preserving safe tags
     * such as `android.control.zoomRatio`.
     */
    fun filterTagsForMode(
        tags: List<VendorTagOverride>,
        allowSensorModeTags: Boolean
    ): List<VendorTagOverride> {
        return if (allowSensorModeTags) {
            tags
        } else {
            tags.filterNot { isSensorModeTag(it.keyName) }
        }
    }

    /**
     * Injects Qualcomm's official `org.codeaurora.qcamera3.sessionParameters.EnableHDRDCGMode = 1`
     * session key ONLY when the active camera HAL explicitly advertises it in `availableSessionKeys`.
     */
    fun applyOfficialHdrDcgSessionTag(
        builder: CaptureRequest.Builder,
        characteristics: android.hardware.camera2.CameraCharacteristics?
    ): Boolean {
        if (characteristics == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val targetName = "org.codeaurora.qcamera3.sessionParameters.EnableHDRDCGMode"
        val supported = runCatching {
            characteristics.availableSessionKeys?.any { it.name == targetName } == true
        }.getOrDefault(false)
        if (!supported) return false

        return runCatching {
            val keyInt = createVendorKey(targetName, Int::class.javaObjectType)
            if (keyInt != null) {
                builder.set(keyInt, 1)
                return true
            }
            val keyArr = createVendorKey(targetName, IntArray::class.java)
            if (keyArr != null) {
                builder.set(keyArr, intArrayOf(1))
                return true
            }
            false
        }.onFailure {
            Log.d(TAG, "EnableHDRDCGMode session tag skipped: ${it.message}")
        }.getOrDefault(false)
    }

    fun applyVendorTags(
        builder: CaptureRequest.Builder,
        tags: List<VendorTagOverride>
    ): Int {
        var appliedCount = 0
        for (tag in tags) {
            if (tag.keyName.isBlank()) continue
            val ok = applySingleTag(builder, tag)
            if (ok) appliedCount++
        }
        return appliedCount
    }

    private fun applySingleTag(builder: CaptureRequest.Builder, tag: VendorTagOverride): Boolean {
        return runCatching {
            when (tag.valueType.lowercase()) {
                "i32", "int", "int32" -> {
                    val v = tag.value.trim().toIntOrNull() ?: return false
                    val key = createVendorKey(tag.keyName, Int::class.javaObjectType) ?: return false
                    builder.set(key, v)
                    true
                }
                "i32[]", "int[]", "int32[]" -> {
                    val arr = tag.value.split(",")
                        .mapNotNull { it.trim().toIntOrNull() }
                        .toIntArray()
                    if (arr.isEmpty()) return false
                    val key = createVendorKey(tag.keyName, IntArray::class.java) ?: return false
                    builder.set(key, arr)
                    true
                }
                "float", "f32" -> {
                    val v = tag.value.trim().toFloatOrNull() ?: return false
                    if (tag.keyName == "android.control.zoomRatio" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, v)
                        return true
                    }
                    val key = createVendorKey(tag.keyName, Float::class.javaObjectType) ?: return false
                    builder.set(key, v)
                    true
                }
                "float[]", "f32[]" -> {
                    val arr = tag.value.split(",")
                        .mapNotNull { it.trim().toFloatOrNull() }
                        .toFloatArray()
                    if (arr.isEmpty()) return false
                    if (tag.keyName == "android.control.zoomRatio" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, arr[0])
                        return true
                    }
                    val key = createVendorKey(tag.keyName, FloatArray::class.java) ?: return false
                    builder.set(key, arr)
                    true
                }
                "byte", "u8" -> {
                    val v = tag.value.trim().toByteOrNull() ?: return false
                    val key = createVendorKey(tag.keyName, Byte::class.javaObjectType) ?: return false
                    builder.set(key, v)
                    true
                }
                "byte[]", "u8[]" -> {
                    val arr = tag.value.split(",")
                        .mapNotNull { it.trim().toByteOrNull() }
                        .toByteArray()
                    if (arr.isEmpty()) return false
                    val key = createVendorKey(tag.keyName, ByteArray::class.java) ?: return false
                    builder.set(key, arr)
                    true
                }
                else -> {
                    val key = createVendorKey(tag.keyName, String::class.java) ?: return false
                    builder.set(key, tag.value)
                    true
                }
            }
        }.onFailure {
            Log.d(TAG, "Vendor tag ${tag.keyName} skipped on current HAL: ${it.message}")
        }.getOrDefault(false)
    }

    fun createSessionWithVendorOpMode(
        cameraDevice: CameraDevice,
        surfaces: List<Surface>,
        profile: LensProfile,
        sessionRequestBuilder: CaptureRequest.Builder?,
        executor: Executor,
        handler: Handler,
        callback: CameraCaptureSession.StateCallback,
        onOpModeResolved: (Int) -> Unit,
        allowCustomOpMode: Boolean = true
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val desiredOpMode = if (allowCustomOpMode && profile.vendorOverridesEnabled && profile.vendorOpMode > 0) {
                profile.vendorOpMode
            } else {
                SessionConfiguration.SESSION_REGULAR
            }
            val outputConfigs = surfaces.map { OutputConfiguration(it) }

            val configuredWithCustom = if (desiredOpMode != SessionConfiguration.SESSION_REGULAR) {
                runCatching {
                    val cfg = SessionConfiguration(desiredOpMode, outputConfigs, executor, callback)
                    sessionRequestBuilder?.let { cfg.sessionParameters = it.build() }
                    cameraDevice.createCaptureSession(cfg)
                    onOpModeResolved(desiredOpMode)
                    true
                }.onFailure {
                    Log.w(TAG, "Vendor opMode $desiredOpMode rejected by HAL, falling back to REGULAR: ${it.message}")
                }.getOrDefault(false)
            } else {
                false
            }

            if (!configuredWithCustom) {
                val regularCfg = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputConfigs,
                    executor,
                    callback
                )
                runCatching {
                    sessionRequestBuilder?.let { regularCfg.sessionParameters = it.build() }
                }
                cameraDevice.createCaptureSession(regularCfg)
                onOpModeResolved(SessionConfiguration.SESSION_REGULAR)
            }
        } else {
            @Suppress("DEPRECATION")
            cameraDevice.createCaptureSession(surfaces, callback, handler)
            onOpModeResolved(0)
        }
    }
}
