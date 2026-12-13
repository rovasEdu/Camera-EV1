package com.example.hardware

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import com.example.model.InputDeviceNode
import com.example.model.RootStatusInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

data class PhysicalRingEvent(
    val deltaSteps: Int,
    val rawCode: String,
    val devicePath: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class RawRingPacketLog(
    val devicePath: String,
    val summary: String,
    val detectedEvent: PhysicalRingEvent? = null
)

/**
 * Stateful Linux evdev binary packet decoder supporting:
 * - EV_REL (0x02): REL_WHEEL, REL_DIAL, REL_HWHEEL, REL_X/Y/Z, REL_MISC, REL_WHEEL_HI_RES (0x0b), vendor codes
 * - EV_ABS (0x03): Optical/Hall-effect camera rings reporting absolute angle/position with wrap-around delta tracking
 * - EV_MSC (0x04): Vendor MCU packets (MSC_RAW / MSC_SCAN)
 * - EV_KEY (0x01): CW/CCW detent keycodes
 */
class EvdevPacketDecoder(
    @Volatile var sensitivityDivisor: Int = 8
) {
    companion object {
        const val EV_SYN = 0x00
        const val EV_KEY = 0x01
        const val EV_REL = 0x02
        const val EV_ABS = 0x03
        const val EV_MSC = 0x04

        const val REL_WHEEL_HI_RES = 0x0b
        const val REL_HWHEEL_HI_RES = 0x0c

        const val KEY_VOLUMEUP = 115
        const val KEY_VOLUMEDOWN = 114
        const val KEY_UP = 103
        const val KEY_DOWN = 108
        const val KEY_LEFT = 105
        const val KEY_RIGHT = 106
        const val KEY_ZOOMIN = 0x1a2
        const val KEY_ZOOMOUT = 0x1a3
    }

    private val lastAbsByCode = HashMap<Int, Int>()
    private val absRangeByCode = HashMap<Int, Pair<Int, Int>>()
    private val absMaxObserved = HashMap<Int, Int>()
    private val accumByKey = HashMap<Int, Int>()

    // Track only confirmed active streams so a static/status axis can NEVER lock out the real rotating ring!
    private var hasSeenRelWheelHiRes = false
    private var hasSeenRelHWheelHiRes = false
    private var hasEmittedRelOrAbsStep = false
    private var activeAbsCode: Int? = null
    private var lastAbsStepTimeMs: Long = 0L

    fun reset() {
        lastAbsByCode.clear()
        absMaxObserved.clear()
        accumByKey.clear()
        hasSeenRelWheelHiRes = false
        hasSeenRelHWheelHiRes = false
        hasEmittedRelOrAbsStep = false
        activeAbsCode = null
        lastAbsStepTimeMs = 0L
    }

    fun setAbsAxisRange(code: Int, minVal: Int, maxVal: Int) {
        if (maxVal > minVal) {
            absRangeByCode[code] = minVal to maxVal
        }
    }

    fun decode(type: Int, code: Int, value: Int, devicePath: String): RawRingPacketLog? {
        if (type == EV_SYN) return null

        val div = sensitivityDivisor.coerceAtLeast(1)
        val typeHex = "0x%02x".format(type)
        val codeHex = "0x%02x".format(code)

        return when (type) {
            EV_REL -> {
                if (value == 0) return null

                // Only suppress paired legacy wheel codes when their HI_RES twin is actively present
                if (code == REL_WHEEL_HI_RES) {
                    hasSeenRelWheelHiRes = true
                    accumByKey.remove((EV_REL shl 16) or 0x08)
                } else if (code == REL_HWHEEL_HI_RES) {
                    hasSeenRelHWheelHiRes = true
                    accumByKey.remove((EV_REL shl 16) or 0x06)
                } else if ((code == 0x08 && hasSeenRelWheelHiRes) || (code == 0x06 && hasSeenRelHWheelHiRes)) {
                    return RawRingPacketLog(
                        devicePath = devicePath,
                        summary = "REL($codeHex) v=$value [pareado HI_RES]",
                        detectedEvent = null
                    )
                }

                val key = (EV_REL shl 16) or code
                val threshold = if (code == REL_WHEEL_HI_RES || code == REL_HWHEEL_HI_RES) {
                    (120 * div).coerceAtLeast(60)
                } else {
                    div
                }
                val prevAcc = accumByKey[key] ?: 0
                val baseAcc = if ((prevAcc > 0 && value < 0) || (prevAcc < 0 && value > 0)) 0 else prevAcc
                val acc = baseAcc + value
                val steps = acc / threshold
                val ev = if (steps != 0) {
                    accumByKey[key] = 0
                    hasEmittedRelOrAbsStep = true
                    PhysicalRingEvent(
                        deltaSteps = if (steps > 0) 1 else -1,
                        rawCode = "EV_REL/$codeHex",
                        devicePath = devicePath
                    )
                } else {
                    accumByKey[key] = acc
                    null
                }
                RawRingPacketLog(
                    devicePath = devicePath,
                    summary = "REL($codeHex) v=$value${if (ev != null) " → ${if (ev.deltaSteps > 0) "+" else ""}${ev.deltaSteps}" else ""}",
                    detectedEvent = ev
                )
            }

            EV_ABS -> {
                val nowMs = System.currentTimeMillis()
                // Only suppress a secondary EV_ABS axis while a confirmed rotating EV_ABS axis is actively moving
                val currentActiveAbs = activeAbsCode
                if (currentActiveAbs != null && currentActiveAbs != code && (nowMs - lastAbsStepTimeMs) < 1200L) {
                    lastAbsByCode[code] = value
                    return RawRingPacketLog(
                        devicePath = devicePath,
                        summary = "ABS($codeHex) v=$value [eixo secundário]",
                        detectedEvent = null
                    )
                }

                val prev = lastAbsByCode[code]
                lastAbsByCode[code] = value
                val knownRange = absRangeByCode[code]
                val observedMax = maxOf(absMaxObserved[code] ?: 0, abs(value))
                absMaxObserved[code] = observedMax

                if (prev == null) {
                    return RawRingPacketLog(
                        devicePath = devicePath,
                        summary = "ABS($codeHex) base=$value",
                        detectedEvent = null
                    )
                }

                var delta = value - prev
                if (delta == 0) return null

                if (knownRange != null) {
                    val wrapSpan = (knownRange.second - knownRange.first + 1).coerceAtLeast(2)
                    if (abs(delta) > wrapSpan / 2) {
                        delta = if (delta > 0) delta - wrapSpan else delta + wrapSpan
                    }
                } else if (observedMax >= 300) {
                    val wrapSpan = when {
                        observedMax in 300..400 -> 360
                        observedMax in 3500..3700 -> 3600
                        observedMax in 4000..4200 -> 4096
                        else -> observedMax
                    }
                    if (abs(delta) > wrapSpan / 2) {
                        delta = if (delta > 0) delta - wrapSpan else delta + wrapSpan
                    }
                }

                val key = (EV_ABS shl 16) or code
                val prevAcc = accumByKey[key] ?: 0
                val baseAcc = if ((prevAcc > 0 && delta < 0) || (prevAcc < 0 && delta > 0)) 0 else prevAcc
                val acc = baseAcc + delta
                val steps = acc / div

                val ev = if (steps != 0) {
                    accumByKey[key] = 0
                    hasEmittedRelOrAbsStep = true
                    activeAbsCode = code
                    lastAbsStepTimeMs = nowMs
                    PhysicalRingEvent(
                        deltaSteps = if (steps > 0) 1 else -1,
                        rawCode = "EV_ABS/$codeHex",
                        devicePath = devicePath
                    )
                } else {
                    accumByKey[key] = acc
                    null
                }
                RawRingPacketLog(
                    devicePath = devicePath,
                    summary = "ABS($codeHex) v=$value Δ=$delta${if (ev != null) " → ${if (ev.deltaSteps > 0) "+" else ""}${ev.deltaSteps}" else ""}",
                    detectedEvent = ev
                )
            }

            EV_MSC -> {
                if (value == 0) return null
                // Decode MSC_RAW (0x03) unless EV_REL / EV_ABS has already confirmed real step output
                val ev = if (code == 0x03 && !hasEmittedRelOrAbsStep) {
                    val key = (EV_MSC shl 16) or code
                    val prevAcc = accumByKey[key] ?: 0
                    val baseAcc = if ((prevAcc > 0 && value < 0) || (prevAcc < 0 && value > 0)) 0 else prevAcc
                    val acc = baseAcc + value
                    val steps = acc / div
                    if (steps != 0) {
                        accumByKey[key] = 0
                        PhysicalRingEvent(
                            deltaSteps = if (steps > 0) 1 else -1,
                            rawCode = "EV_MSC/$codeHex",
                            devicePath = devicePath
                        )
                    } else {
                        accumByKey[key] = acc
                        null
                    }
                } else null
                RawRingPacketLog(
                    devicePath = devicePath,
                    summary = "MSC($codeHex) v=$value${if (ev != null) " → ${if (ev.deltaSteps > 0) "+" else ""}${ev.deltaSteps}" else ""}",
                    detectedEvent = ev
                )
            }

            EV_KEY -> {
                if (value != 1 && value != 2) return null
                val delta = when (code) {
                    KEY_VOLUMEUP, KEY_ZOOMIN, KEY_RIGHT, KEY_UP -> 1
                    KEY_VOLUMEDOWN, KEY_ZOOMOUT, KEY_LEFT, KEY_DOWN -> -1
                    else -> 0
                }
                val ev = if (delta != 0 && !hasEmittedRelOrAbsStep) {
                    PhysicalRingEvent(deltaSteps = delta, rawCode = "EV_KEY/$codeHex", devicePath = devicePath)
                } else null
                RawRingPacketLog(
                    devicePath = devicePath,
                    summary = "KEY($codeHex) v=$value${if (ev != null) " → ${if (ev.deltaSteps > 0) "+" else ""}${ev.deltaSteps}" else ""}",
                    detectedEvent = ev
                )
            }

            else -> RawRingPacketLog(
                devicePath = devicePath,
                summary = "T=$typeHex C=$codeHex v=$value",
                detectedEvent = null
            )
        }
    }
}

class RootHardwareBridge(
    private val context: Context,
    private val packageName: String,
    val shellManager: RootShellManager = RootShellManager.shared
) {
    private val _ringEvents = MutableSharedFlow<PhysicalRingEvent>(extraBufferCapacity = 64)
    val ringEvents: SharedFlow<PhysicalRingEvent> = _ringEvents.asSharedFlow()

    private val _rawPacketLogs = MutableSharedFlow<RawRingPacketLog>(extraBufferCapacity = 64)
    val rawPacketLogs: SharedFlow<RawRingPacketLog> = _rawPacketLogs.asSharedFlow()

    private val packetDecoder = EvdevPacketDecoder(sensitivityDivisor = 8)
    private val is64BitKernel: Boolean = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()

    private var ringMonitorJob: Job? = null
    private var ringProcess: Process? = null
    private var snifferJob: Job? = null
    private val snifferProcesses = mutableListOf<Process>()

    private var sensorManager: SensorManager? = null
    private var vendorSensorListener: SensorEventListener? = null
    private val lastSensorValByType = HashMap<Int, Float>()
    private val sensorAccumByType = HashMap<Int, Float>()

    @Volatile
    private var lastEvdevRingEventMs: Long = 0L

    fun isEvdevActivelyEmitting(): Boolean =
        lastEvdevRingEventMs > 0L && (System.currentTimeMillis() - lastEvdevRingEventMs) < 600L

    fun setSensitivityDivisor(divisor: Int) {
        packetDecoder.sensitivityDivisor = divisor.coerceIn(1, 64)
    }

    suspend fun probeHardwareAndRoot(): RootStatusInfo = withContext(Dispatchers.IO) {
        val logs = mutableListOf<String>()
        val model = Build.MODEL ?: ""
        val manufacturer = Build.MANUFACTURER ?: ""
        val device = Build.DEVICE ?: ""
        val isXiaomi17Ultra = model.contains("2512BPNDAI", ignoreCase = true) ||
            model.contains("25128PNA1C", ignoreCase = true) ||
            model.contains("Leitz", ignoreCase = true) ||
            model.contains("17 Ultra", ignoreCase = true) ||
            device.equals("nezha", ignoreCase = true)
        logs += "Dispositivo: $manufacturer $model (${if (is64BitKernel) "arm64 evdev 24B" else "arm32 evdev 16B"})"

        val suPath = shellManager.findSuBinaryPath(forceRefresh = true)
        if (suPath != null) {
            logs += "Binário su encontrado: $suPath"
        } else {
            logs += "Binário su não encontrado nos diretórios padrão"
        }

        val idResult = if (suPath != null) {
            shellManager.executeRoot("id", timeoutMs = 2500L)
        } else {
            ShellCommandResult(-1, "", "su ausente")
        }
        val hasRoot = idResult.isSuccess && idResult.stdout.contains("uid=0")
        logs += if (hasRoot) "Root (su) confirmado: uid=0" else "Root indisponível — usando modo padrão sem root"

        val selinux = if (hasRoot) {
            shellManager.executeRoot("getenforce", timeoutMs = 1500L).stdout.trim().ifBlank { "Desconhecido" }
        } else {
            "Restrito (sem su)"
        }

        val auxProp = shellManager.getSystemProperty(
            key = "vendor.camera.aux.packagelist",
            useRoot = hasRoot,
            timeoutMs = 1500L
        )
        if (auxProp.isNotBlank()) {
            logs += "HAL aux packagelist: ${auxProp.take(64)}"
        }

        val inputDevices = if (hasRoot) {
            scanInputDevicesRoot(logs)
        } else {
            emptyList()
        }

        val vendorSensors = discoverVendorRingSensors(logs)
        val preferredRing = inputDevices.firstOrNull { it.isLikelyCameraRing }?.path

        RootStatusInfo(
            isRootAvailable = hasRoot,
            deviceModel = model,
            manufacturer = manufacturer,
            isXiaomi17Ultra = isXiaomi17Ultra,
            selinuxMode = selinux,
            auxPackageListProp = auxProp,
            detectedInputDevices = inputDevices,
            detectedVendorSensors = vendorSensors.map { "${it.name} (${it.stringType.ifBlank { "type=${it.type}" }})" },
            selectedRingDevicePath = preferredRing,
            isRingDaemonActive = ringMonitorJob?.isActive == true,
            lastRingEventSummary = if (preferredRing != null) {
                "Nó $preferredRing pronto (modo binário sem buffer) — gire o anel ou use Detectar"
            } else {
                "Controles Pro virtuais ativos — conecte root ou gire anel rotativo"
            },
            diagnosticLog = logs.takeLast(18)
        )
    }

    /**
     * Scans Android SensorManager for Xiaomi / Qualcomm Snapdragon Sensor Core vendor sensors
     * that drive optical/Hall camera rings (waking the MCU when registered).
     */
    private fun discoverVendorRingSensors(logs: MutableList<String>): List<Sensor> {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return emptyList()
        sensorManager = sm
        val all = sm.getSensorList(Sensor.TYPE_ALL).orEmpty()
        // Include Xiaomi optical/Hall camera ring sensors (which also wake the ring MCU when registered),
        // while excluding unrelated flip-cover/hinge/proximity/ambient-light/SAR sensors.
        val keywords = listOf("ring", "hall", "leica", "leitz", "rotary", "wheel", "dial", "knob", "crown", "optic", "encoder", "camera_ring")
        val excluded = listOf("proximity", "light", "als", "sar", "palm", "cover", "flip", "hinge", "fold", "flicker", "color_temp")
        val matched = all.filter { s ->
            val combined = "${s.name} ${s.stringType} ${s.vendor}".lowercase()
            keywords.any { kw -> combined.contains(kw) } && excluded.none { ex -> combined.contains(ex) }
        }
        if (matched.isNotEmpty()) {
            logs += "Sensores vendor candidatos (${matched.size}): ${matched.joinToString { "${it.name}[${it.type}]" }.take(96)}"
        }
        return matched
    }

    fun startVendorSensorRingMonitor(): Int {
        stopVendorSensorRingMonitor()
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return 0
        sensorManager = sm
        val candidates = discoverVendorRingSensors(mutableListOf())
        if (candidates.isEmpty()) return 0

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                if (event == null || event.values.isEmpty()) return
                // Suppress duplicate delta emissions ONLY while evdev is actively emitting ring steps,
                // keeping the SensorEventListener registered so Xiaomi's ring MCU never goes back to sleep!
                if (isEvdevActivelyEmitting()) return

                val v = event.values[0]
                val type = event.sensor.type
                val prev = lastSensorValByType[type]
                lastSensorValByType[type] = v

                val summary = "SENSOR[${event.sensor.name}] v=${event.values.take(3).joinToString(",") { "%.2f".format(it) }}"
                if (prev == null) {
                    _rawPacketLogs.tryEmit(RawRingPacketLog("sensor:$type", "$summary (base)"))
                    return
                }
                val diff = v - prev
                if (abs(diff) < 0.05f) return

                val threshold = (packetDecoder.sensitivityDivisor / 2f).coerceAtLeast(1f)
                val prevAcc = sensorAccumByType[type] ?: 0f
                val baseAcc = if ((prevAcc > 0f && diff < 0f) || (prevAcc < 0f && diff > 0f)) 0f else prevAcc
                val acc = baseAcc + diff
                val steps = (acc / threshold).toInt()

                val ringEv = if (steps != 0) {
                    sensorAccumByType[type] = 0f
                    PhysicalRingEvent(
                        deltaSteps = if (steps > 0) 1 else -1,
                        rawCode = "SENSOR/${event.sensor.name.take(12)}",
                        devicePath = "sensor:${event.sensor.name}"
                    )
                } else {
                    sensorAccumByType[type] = acc
                    null
                }
                _rawPacketLogs.tryEmit(RawRingPacketLog("sensor:$type", "$summary Δ=${"%.2f".format(diff)}", ringEv))
                if (ringEv != null) {
                    _ringEvents.tryEmit(ringEv)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        vendorSensorListener = listener
        var count = 0
        candidates.forEach { s ->
            if (sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_FASTEST)) {
                count++
            }
        }
        return count
    }

    fun stopVendorSensorRingMonitor() {
        vendorSensorListener?.let { listener ->
            runCatching { sensorManager?.unregisterListener(listener) }
        }
        vendorSensorListener = null
        lastSensorValByType.clear()
        sensorAccumByType.clear()
    }

    /**
     * Deeply inspects /dev/input/eventX via root (getevent -i + sysfs attributes) and attempts
     * to wake any sleeping Hall/Optical encoder MCU sysfs gates (enable/active/power_enable/inhibited).
     */
    suspend fun inspectAndWakeInputDevice(devicePath: String): List<String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val eventName = devicePath.substringAfterLast("/")
        out += "=== Inspeção Profunda $devicePath ==="

        val infoRes = shellManager.executeRoot("getevent -i ${RootShellManager.shellQuote(devicePath)}", 2500L)
        if (infoRes.stdout.isNotBlank()) {
            // Parse kernel ABS axis min/max bounds (e.g. "0008 : value 12, min 0, max 3600") for exact wrap-around
            val absRangeRegex = Regex("""([0-9a-fA-F]{4})\s*:\s*value\s+-?\d+,\s*min\s+(-?\d+),\s*max\s+(-?\d+)""")
            infoRes.stdout.lines().forEach { raw ->
                val m = absRangeRegex.find(raw)
                if (m != null) {
                    val axisCode = m.groupValues[1].toIntOrNull(16)
                    val minV = m.groupValues[2].toIntOrNull()
                    val maxV = m.groupValues[3].toIntOrNull()
                    if (axisCode != null && minV != null && maxV != null && maxV > minV) {
                        packetDecoder.setAbsAxisRange(axisCode, minV, maxV)
                    }
                }
            }
            infoRes.stdout.lines()
                .map { it.trim() }
                .filter { it.isNotBlank() && !it.startsWith("add device") }
                .take(10)
                .forEach { out += it }
        } else {
            out += "getevent -i vazio (${infoRes.stderr.ifBlank { "sem saída" }})"
        }

        val sysDir = "/sys/class/input/$eventName/device"
        val lsRes = shellManager.executeRoot("ls ${RootShellManager.shellQuote(sysDir)} 2>/dev/null", 1500L)
        if (lsRes.stdout.isNotBlank()) {
            val attrs = lsRes.stdout.trim().split(Regex("\\s+"))
            out += "sysfs ($eventName): ${attrs.take(14).joinToString(", ")}"

            val wakeCandidates = listOf("enable", "active", "power_enable", "ring_enable", "work_mode", "poll_enable")
            wakeCandidates.forEach { attr ->
                if (attr in attrs) {
                    val nodePath = "$sysDir/$attr"
                    val before = shellManager.readSysfsNode(nodePath, 1000L).orEmpty()
                    if (before == "0" || before.equals("false", ignoreCase = true) || before.equals("off", ignoreCase = true)) {
                        val wr = shellManager.writeSysfsNode(nodePath, "1", 1000L)
                        out += "Wakeup $attr ($before -> 1): ${if (wr.isSuccess) "OK" else "NEGADO"}"
                    } else if (before.isNotBlank()) {
                        out += "sysfs $attr = $before"
                    }
                }
            }
            if ("inhibited" in attrs) {
                val inhPath = "$sysDir/inhibited"
                val inh = shellManager.readSysfsNode(inhPath, 1000L).orEmpty()
                if (inh == "1") {
                    shellManager.writeSysfsNode(inhPath, "0", 1000L)
                    out += "Desinibido: inhibited 1 -> 0"
                }
            }
        }

        // Also check vendor-specific Xiaomi ring/hall/rotary sysfs paths
        val xiaomiSys = shellManager.executeRoot(
            "find /sys/devices /sys/class/sensors /sys/bus/i2c/devices -maxdepth 3 -iname '*ring*' -o -iname '*rotary*' -o -iname '*leica*' 2>/dev/null | head -n 8",
            2500L
        )
        if (xiaomiSys.stdout.isNotBlank()) {
            out += "Nós sysfs Xiaomi Ring:"
            xiaomiSys.stdout.lines().filter { it.isNotBlank() }.forEach { out += "  $it" }
        }
        out
    }

    /**
     * Unbuffered raw binary evdev reader using `su -c "cat /dev/input/eventX"`.
     * Avoids Android `getevent` 4KB stdio pipe buffering completely!
     */
    fun startLeitzRingMonitor(scope: CoroutineScope, devicePath: String): Boolean {
        stopLeitzRingMonitor()
        packetDecoder.reset()
        val packetSize = if (is64BitKernel) 24 else 16

        ringMonitorJob = scope.launch(Dispatchers.IO) {
            runCatching {
                val proc = shellManager.startRootProcess("cat ${RootShellManager.shellQuote(devicePath)}")
                    ?: return@runCatching
                ringProcess = proc
                val stream = proc.inputStream
                val buf = ByteArray(packetSize)
                val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

                while (isActive) {
                    readFully(stream, buf, packetSize)
                    val typeOffset = if (packetSize == 24) 16 else 8
                    val type = bb.getShort(typeOffset).toInt() and 0xFFFF
                    val code = bb.getShort(typeOffset + 2).toInt() and 0xFFFF
                    val value = bb.getInt(typeOffset + 4)

                    val decoded = packetDecoder.decode(type, code, value, devicePath)
                    if (decoded != null) {
                        _rawPacketLogs.tryEmit(decoded)
                        decoded.detectedEvent?.let { ev ->
                            lastEvdevRingEventMs = System.currentTimeMillis()
                            _ringEvents.tryEmit(ev)
                        }
                    }
                }
            }
        }
        return true
    }

    /**
     * Live Multi-Node Sniffer: listens to ALL candidate /dev/input/event* nodes (excluding touch/power)
     * in unbuffered binary mode for 10 seconds while the user rotates the physical Leica ring,
     * immediately reporting which exact node fires and what packets it emits!
     */
    fun startAllDevicesSniffer(
        scope: CoroutineScope,
        nodes: List<InputDeviceNode>,
        onActiveNodeDiscovered: (path: String, summary: String) -> Unit,
        onSnifferFinished: () -> Unit
    ) {
        stopAllDevicesSniffer()
        val filtered = nodes.filter { n ->
            val lower = n.name.lowercase()
            !lower.contains("touch") &&
                !lower.contains("ts") &&
                !lower.contains("goodix") &&
                !lower.contains("fts") &&
                !lower.contains("headset") &&
                !lower.contains("jack")
        }.take(12)

        val packetSize = if (is64BitKernel) 24 else 16

        snifferJob = scope.launch(Dispatchers.IO) {
            val childJobs = filtered.map { node ->
                launch(Dispatchers.IO) {
                    val localDecoder = EvdevPacketDecoder(sensitivityDivisor = 1)
                    runCatching {
                        val proc = shellManager.startRootProcess("cat ${RootShellManager.shellQuote(node.path)}")
                            ?: return@runCatching
                        synchronized(snifferProcesses) { snifferProcesses += proc }
                        val stream = proc.inputStream
                        val buf = ByteArray(packetSize)
                        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

                        while (isActive) {
                            readFully(stream, buf, packetSize)
                            val typeOffset = if (packetSize == 24) 16 else 8
                            val type = bb.getShort(typeOffset).toInt() and 0xFFFF
                            val code = bb.getShort(typeOffset + 2).toInt() and 0xFFFF
                            val value = bb.getInt(typeOffset + 4)

                            val decoded = localDecoder.decode(type, code, value, node.path)
                            if (decoded != null) {
                                _rawPacketLogs.tryEmit(decoded)
                                onActiveNodeDiscovered(node.path, "${node.name}: ${decoded.summary}")
                            }
                        }
                    }
                }
            }
            delay(10_000L)
            childJobs.forEach { it.cancel() }
            destroySnifferProcesses()
            onSnifferFinished()
        }
    }

    fun stopAllDevicesSniffer() {
        snifferJob?.cancel()
        snifferJob = null
        destroySnifferProcesses()
    }

    private fun destroySnifferProcesses() {
        synchronized(snifferProcesses) {
            snifferProcesses.forEach { runCatching { it.destroyForcibly() } }
            snifferProcesses.clear()
        }
    }

    fun stopLeitzRingMonitor() {
        ringMonitorJob?.cancel()
        ringMonitorJob = null
        runCatching { ringProcess?.destroyForcibly() }
        ringProcess = null
    }

    fun releaseAll() {
        stopLeitzRingMonitor()
        stopAllDevicesSniffer()
        stopVendorSensorRingMonitor()
        shellManager.closePersistentSession()
    }

    suspend fun enableAuxCameraWhitelistViaRoot(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val currentAux = shellManager.getSystemProperty("vendor.camera.aux.packagelist", useRoot = true, timeoutMs = 2000L)
        val updatedAux = when {
            currentAux.contains(packageName) -> currentAux
            currentAux.isBlank() -> packageName
            else -> "$currentAux,$packageName"
        }
        val currentPriv = shellManager.getSystemProperty("persist.vendor.camera.privapp.list", useRoot = true, timeoutMs = 2000L)
        val updatedPriv = when {
            currentPriv.contains(packageName) -> currentPriv
            currentPriv.isBlank() -> packageName
            else -> "$currentPriv,$packageName"
        }
        val r1 = shellManager.setSystemProperty("vendor.camera.aux.packagelist", updatedAux, 2500L)
        val r2 = shellManager.setSystemProperty("persist.vendor.camera.privapp.list", updatedPriv, 2500L)
        val r3 = shellManager.setSystemProperty("persist.vendor.camera.expose.aux", "1", 2500L)
        if (r1.isSuccess || r2.isSuccess || r3.isSuccess) {
            true to "HAL auxiliar & privapp atualizados com $packageName"
        } else {
            false to "Não foi possível alterar propriedades HAL (${r1.stderr.ifBlank { "requer root" }})"
        }
    }

    suspend fun inspectCameraSensorSysfs(
        basePath: String = CommandExecutor.DEFAULT_CAMERA_SYSFS_PATH
    ): ExecutionOutcome<CameraSysfsReport> {
        return CommandExecutor.inspectCameraSysfs(basePath = basePath)
    }

    suspend fun dumpXiaomiCameraProps(): List<String> = withContext(Dispatchers.IO) {
        val propsOutcome = CommandExecutor.executeAndParse(
            command = "getprop | grep -iE 'camera|xiaomi|qcamera|dcg|lofic|ring|rotary|leica' | head -n 16",
            useRoot = true,
            timeoutMs = 2500L
        ) { stdout ->
            stdout.lines().filter { it.isNotBlank() }
        }
        val lines = mutableListOf<String>()
        when (propsOutcome) {
            is ExecutionOutcome.Success -> lines += propsOutcome.data
            is ExecutionOutcome.Failure -> Unit
        }
        val sysfsOutcome = CommandExecutor.inspectCameraSysfs(maxDepth = 2, maxNodes = 16, timeoutMs = 2500L)
        if (sysfsOutcome is ExecutionOutcome.Success && sysfsOutcome.data.sensorParameters.isNotEmpty()) {
            lines += "--- /sys/class/camera (${sysfsOutcome.data.entries.size} nós) ---"
            sysfsOutcome.data.sensorParameters.entries.take(10).forEach { (k, v) ->
                lines += "$k = ${v.take(64)}"
            }
        }
        if (lines.isNotEmpty()) {
            lines
        } else {
            listOf("Nenhuma propriedade Chi-CDK/Xiaomi retornada pelo shell.")
        }
    }

    private fun scanInputDevicesRoot(logs: MutableList<String>): List<InputDeviceNode> {
        val res = shellManager.executeRootBlocking("getevent -lp", timeoutMs = 3000L)
        if (!res.isSuccess || res.stdout.isBlank()) return emptyList()

        val nodes = mutableListOf<InputDeviceNode>()
        var currentPath: String? = null
        var currentName = ""
        var hasRotaryOrAbsCapability = false

        fun flush() {
            val path = currentPath ?: return
            val lower = currentName.lowercase()
            val isTouchscreen = lower.contains("touch") || lower.contains("fts") || lower.contains("goodix")
            val likely = !isTouchscreen && (
                hasRotaryOrAbsCapability ||
                    lower.contains("ring") ||
                    lower.contains("leitz") ||
                    lower.contains("leica") ||
                    lower.contains("camera") ||
                    lower.contains("rotary") ||
                    lower.contains("knob") ||
                    lower.contains("dial") ||
                    lower.contains("hall") ||
                    lower.contains("encoder") ||
                    lower.contains("zoom") ||
                    lower.contains("crown")
                )
            nodes += InputDeviceNode(
                path = path,
                name = currentName.ifBlank { path },
                isLikelyCameraRing = likely
            )
        }

        res.stdout.lines().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("add device") -> {
                    flush()
                    currentPath = trimmed.substringAfter(":").trim()
                    currentName = ""
                    hasRotaryOrAbsCapability = false
                }
                trimmed.startsWith("name:") -> {
                    currentName = trimmed.substringAfter("name:").trim().trim('"')
                }
                trimmed.contains("REL_WHEEL") ||
                    trimmed.contains("REL_DIAL") ||
                    trimmed.contains("REL_HWHEEL") ||
                    trimmed.contains("REL_MISC") ||
                    trimmed.contains("ABS_WHEEL") ||
                    trimmed.contains("ABS_MISC") ||
                    trimmed.contains("ABS_RZ") -> {
                    hasRotaryOrAbsCapability = true
                }
            }
        }
        flush()

        logs += "Nós /dev/input mapeados: ${nodes.size} (${nodes.count { it.isLikelyCameraRing }} candidatos a anel)"
        return nodes.sortedByDescending { it.isLikelyCameraRing }
    }

    private fun readFully(stream: InputStream, buffer: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val read = stream.read(buffer, offset, length - offset)
            if (read < 0) throw EOFException("evdev EOF")
            offset += read
        }
    }
}
