package com.example.hardware

import android.os.Build
import android.os.FileObserver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Hardware state of the sensor's Lateral Overflow Integration Capacitor (LOFIC) pipeline.
 */
enum class LoficHardwareStatus(val label: String) {
    ACTIVE("LOFIC ON"),
    STANDBY("LOFIC STBY"),
    INACTIVE("LOFIC OFF"),
    UNKNOWN("LOFIC N/A")
}

/**
 * Hardware state of the sensor's Dual Conversion Gain (DCG) readout mode.
 */
enum class DcgHardwareMode(val label: String) {
    DUAL_CONVERSION_LOFIC("DCG+LOFIC"),
    DUAL_CONVERSION_HIGH_LOW("DCG DUAL"),
    HIGH_CONVERSION_GAIN("HCG"),
    LOW_CONVERSION_GAIN("LCG"),
    DISABLED("DCG OFF"),
    UNKNOWN("DCG N/A")
}

/**
 * Snapshot of live camera sensor hardware parameters parsed from `/sys/class/camera/`.
 */
data class SensorHardwareState(
    val isMonitoring: Boolean = false,
    val isSysfsAvailable: Boolean = false,
    val activeSensorName: String? = null,
    val sensorGain: Float? = null,
    val analogGain: Float? = null,
    val digitalGain: Float? = null,
    val dcgGainRatio: Float? = null,
    val loficStatus: LoficHardwareStatus = LoficHardwareStatus.UNKNOWN,
    val dcgMode: DcgHardwareMode = DcgHardwareMode.UNKNOWN,
    val rawParameters: Map<String, String> = emptyMap(),
    val watchedBasePath: String = CommandExecutor.DEFAULT_CAMERA_SYSFS_PATH,
    val lastUpdatedMs: Long = 0L,
    val lastError: String? = null
) {
    val hasLiveHardwareMetrics: Boolean
        get() = isSysfsAvailable && (
            sensorGain != null ||
                loficStatus != LoficHardwareStatus.UNKNOWN ||
                dcgMode != DcgHardwareMode.UNKNOWN
            )

    val formattedGain: String
        get() = sensorGain?.let { "%.2fx".format(it) } ?: "--"

    /**
     * Compares only hardware telemetry fields (ignoring [lastUpdatedMs]) so collectors
     * only react when real sensor hardware state changes.
     */
    fun hasSameHardwareValuesAs(other: SensorHardwareState): Boolean {
        return isMonitoring == other.isMonitoring &&
            isSysfsAvailable == other.isSysfsAvailable &&
            activeSensorName == other.activeSensorName &&
            sensorGain == other.sensorGain &&
            analogGain == other.analogGain &&
            digitalGain == other.digitalGain &&
            dcgGainRatio == other.dcgGainRatio &&
            loficStatus == other.loficStatus &&
            dcgMode == other.dcgMode &&
            lastError == other.lastError
    }
}

/**
 * Event emitted whenever a tracked hardware attribute changes between sysfs snapshots.
 */
data class SensorStateDelta(
    val previous: SensorHardwareState,
    val current: SensorHardwareState,
    val changedFields: Set<String>
)

/**
 * Real-time observer for `/sys/class/camera/` kernel sysfs directories.
 *
 * Combines kernel [FileObserver] notifications (when directory visibility permits) with
 * superuser sysfs inspection via [CommandExecutor] to expose reactive Kotlin [Flow] / [StateFlow]
 * streams tracking live sensor gain, LOFIC status, and DCG mode for UI telemetry.
 */
class SensorStateMonitor(
    private val basePath: String = CommandExecutor.DEFAULT_CAMERA_SYSFS_PATH,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val maxDepth: Int = 3,
    private val maxNodes: Int = 64,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val inspector: suspend (basePath: String, maxDepth: Int, maxNodes: Int) -> ExecutionOutcome<CameraSysfsReport> =
        { path, depth, nodes ->
            CommandExecutor.inspectCameraSysfs(
                basePath = path,
                maxDepth = depth,
                maxNodes = nodes,
                timeoutMs = 2500L
            )
        }
) {
    companion object {
        const val DEFAULT_POLL_INTERVAL_MS: Long = 3000L
        const val MIN_POLL_INTERVAL_MS: Long = 150L
        const val MAX_BACKOFF_INTERVAL_MS: Long = 30_000L

        private val NUMBER_REGEX = Regex("""[-+]?\d+(?:\.\d+)?""")

        /**
         * Parses a [CameraSysfsReport] from `/sys/class/camera/` into a typed [SensorHardwareState]
         * containing sensor gain, analog/digital gains, DCG ratio, LOFIC status, and DCG mode.
         */
        fun parseCameraSysfsReport(
            report: CameraSysfsReport,
            isMonitoring: Boolean = true,
            timestampMs: Long = System.currentTimeMillis()
        ): SensorHardwareState {
            val params = report.sensorParameters

            val analogGain = extractFloatByKey(
                params,
                exactPriority = listOf("analog_gain", "again", "a_gain", "sensor_again"),
                containsAny = listOf("analog_gain", "again")
            )
            val digitalGain = extractFloatByKey(
                params,
                exactPriority = listOf("digital_gain", "dgain", "d_gain", "sensor_dgain"),
                containsAny = listOf("digital_gain", "dgain")
            )
            val dcgRatio = extractFloatByKey(
                params,
                exactPriority = listOf("dcg_ratio", "dcg_gain_ratio", "gain_ratio", "hcg_lcg_ratio"),
                containsAny = listOf("dcg_ratio", "gain_ratio", "hcg_lcg")
            )
            val explicitGain = extractFloatByKey(
                params,
                exactPriority = listOf("sensor_gain", "total_gain", "real_gain", "gain", "iso_gain"),
                containsAny = listOf("sensor_gain", "total_gain", "real_gain")
            )
            val resolvedGain = explicitGain ?: when {
                analogGain != null && digitalGain != null -> analogGain * digitalGain
                analogGain != null -> analogGain
                digitalGain != null -> digitalGain
                else -> null
            }

            val loficRaw = extractStringByKey(
                params,
                exactPriority = listOf("lofic_status", "lofic_mode", "lofic_enable", "lofic", "hdr_lofic"),
                containsAny = listOf("lofic", "overflow_cap")
            )
            val loficStatus = parseLoficStatus(loficRaw)

            val dcgRaw = extractStringByKey(
                params,
                exactPriority = listOf("dcg_mode", "dcg_status", "dcg_enable", "dcg", "hdr_dcg", "conversion_gain"),
                containsAny = listOf("dcg_mode", "dcg_status", "dcg_enable", "conversion_gain", "dual_gain", "hdr_dcg")
            ) ?: extractStringByKey(params, exactPriority = listOf("dcg"), containsAny = listOf(".dcg"))

            val dcgMode = parseDcgMode(dcgRaw, loficStatus)

            val activeSensor = report.detectedSensors.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: extractStringByKey(
                    params,
                    exactPriority = listOf("sensor", "sensor_name", "ic_name", "rear_camtype"),
                    containsAny = listOf("sensor_name", "camtype", "module")
                )

            return SensorHardwareState(
                isMonitoring = isMonitoring,
                isSysfsAvailable = true,
                activeSensorName = activeSensor,
                sensorGain = resolvedGain,
                analogGain = analogGain,
                digitalGain = digitalGain,
                dcgGainRatio = dcgRatio,
                loficStatus = loficStatus,
                dcgMode = dcgMode,
                rawParameters = params,
                watchedBasePath = report.basePath,
                lastUpdatedMs = timestampMs,
                lastError = null
            )
        }

        fun parseLoficStatus(rawValue: String?): LoficHardwareStatus {
            val normalized = rawValue?.trim()?.lowercase().orEmpty()
            if (normalized.isEmpty()) return LoficHardwareStatus.UNKNOWN
            return when {
                normalized in setOf("1", "true", "on", "active", "enable", "enabled", "running", "lofic_on") ||
                    normalized.contains("active") || normalized.contains("enabled") -> LoficHardwareStatus.ACTIVE
                normalized in setOf("2", "standby", "ready", "armed", "idle") ||
                    normalized.contains("standby") || normalized.contains("ready") -> LoficHardwareStatus.STANDBY
                normalized in setOf("0", "false", "off", "inactive", "disable", "disabled", "none") ||
                    normalized.contains("disable") || normalized.contains("off") -> LoficHardwareStatus.INACTIVE
                else -> LoficHardwareStatus.UNKNOWN
            }
        }

        fun parseDcgMode(
            rawValue: String?,
            loficStatus: LoficHardwareStatus = LoficHardwareStatus.UNKNOWN
        ): DcgHardwareMode {
            val normalized = rawValue?.trim()?.lowercase().orEmpty()
            if (normalized.isEmpty()) {
                return if (loficStatus == LoficHardwareStatus.ACTIVE) {
                    DcgHardwareMode.DUAL_CONVERSION_LOFIC
                } else {
                    DcgHardwareMode.UNKNOWN
                }
            }
            return when {
                normalized.contains("lofic") || normalized.contains("14bit_dcg") || normalized.contains("dcg_hdr_lofic") ->
                    DcgHardwareMode.DUAL_CONVERSION_LOFIC
                normalized in setOf("0", "false", "off", "disabled", "disable", "none", "linear") ||
                    normalized.contains("disable") || normalized == "off" ->
                    DcgHardwareMode.DISABLED
                normalized == "hcg" || normalized.contains("high_gain") || normalized.contains("high_conversion") ->
                    DcgHardwareMode.HIGH_CONVERSION_GAIN
                normalized == "lcg" || normalized.contains("low_gain") || normalized.contains("low_conversion") ->
                    DcgHardwareMode.LOW_CONVERSION_GAIN
                normalized in setOf("1", "true", "on", "enabled", "enable", "active", "dual", "dcg", "dcg_dual", "hcg_lcg") ||
                    normalized.contains("dual") || normalized.contains("dcg") ->
                    if (loficStatus == LoficHardwareStatus.ACTIVE) {
                        DcgHardwareMode.DUAL_CONVERSION_LOFIC
                    } else {
                        DcgHardwareMode.DUAL_CONVERSION_HIGH_LOW
                    }
                else -> DcgHardwareMode.UNKNOWN
            }
        }

        fun parseGainFloat(rawValue: String?): Float? {
            if (rawValue.isNullOrBlank()) return null
            val trimmed = rawValue.trim()
            val match = NUMBER_REGEX.find(trimmed) ?: return null
            val numeric = match.value.toFloatOrNull() ?: return null
            if (!numeric.isFinite() || numeric < 0f) return null
            // Convert decibel gain if explicitly suffixed with dB (gain = 10^(dB/20))
            if (trimmed.endsWith("db", ignoreCase = true)) {
                return Math.pow(10.0, (numeric / 20.0)).toFloat()
            }
            return numeric
        }

        fun computeChangedFields(
            previous: SensorHardwareState,
            current: SensorHardwareState
        ): Set<String> {
            val changed = LinkedHashSet<String>()
            if (previous.isSysfsAvailable != current.isSysfsAvailable) changed += "isSysfsAvailable"
            if (previous.activeSensorName != current.activeSensorName) changed += "activeSensorName"
            if (previous.sensorGain != current.sensorGain) changed += "sensorGain"
            if (previous.analogGain != current.analogGain) changed += "analogGain"
            if (previous.digitalGain != current.digitalGain) changed += "digitalGain"
            if (previous.dcgGainRatio != current.dcgGainRatio) changed += "dcgGainRatio"
            if (previous.loficStatus != current.loficStatus) changed += "loficStatus"
            if (previous.dcgMode != current.dcgMode) changed += "dcgMode"
            return changed
        }

        private fun extractStringByKey(
            params: Map<String, String>,
            exactPriority: List<String>,
            containsAny: List<String>
        ): String? {
            if (params.isEmpty()) return null
            val normalizedEntries = params.entries.map { (k, v) ->
                val lower = k.lowercase()
                val leaf = lower.substringAfterLast('.')
                Triple(lower, leaf, v.trim())
            }.filter { it.third.isNotEmpty() }

            for (target in exactPriority) {
                normalizedEntries.firstOrNull { it.second == target || it.first == target }
                    ?.let { return it.third }
            }
            for (needle in containsAny) {
                normalizedEntries.firstOrNull { it.first.contains(needle) || it.second.contains(needle) }
                    ?.let { return it.third }
            }
            return null
        }

        private fun extractFloatByKey(
            params: Map<String, String>,
            exactPriority: List<String>,
            containsAny: List<String>
        ): Float? {
            val raw = extractStringByKey(params, exactPriority, containsAny)
            return parseGainFloat(raw)
        }
    }

    private val _state = MutableStateFlow(SensorHardwareState(watchedBasePath = basePath))
    val state: StateFlow<SensorHardwareState> = _state.asStateFlow()

    private val _deltas = MutableSharedFlow<SensorStateDelta>(extraBufferCapacity = 32)
    val deltas: SharedFlow<SensorStateDelta> = _deltas.asSharedFlow()

    private val refreshSignal = Channel<Unit>(Channel.CONFLATED)

    private var monitorJob: Job? = null
    private var fileObserver: FileObserver? = null

    /**
     * Performs a single immediate snapshot of [basePath] and returns the parsed [SensorHardwareState].
     */
    suspend fun sampleOnce(isMonitoring: Boolean = monitorJob?.isActive == true): SensorHardwareState {
        val now = System.currentTimeMillis()
        return when (val outcome = inspector(basePath, maxDepth, maxNodes)) {
            is ExecutionOutcome.Success -> parseCameraSysfsReport(
                report = outcome.data,
                isMonitoring = isMonitoring,
                timestampMs = now
            )
            is ExecutionOutcome.Failure -> SensorHardwareState(
                isMonitoring = isMonitoring,
                isSysfsAvailable = false,
                watchedBasePath = basePath,
                lastUpdatedMs = now,
                lastError = outcome.message
            )
        }
    }

    /**
     * Cold reactive [Flow] emitting deduplicated [SensorHardwareState] updates as `/sys/class/camera/`
     * sensor gain, LOFIC status, or DCG mode changes in real time.
     */
    fun observeSensorState(
        intervalMs: Long = pollIntervalMs,
        enableFileObserver: Boolean = true
    ): Flow<SensorHardwareState> = flow {
        val safeInterval = intervalMs.coerceAtLeast(MIN_POLL_INTERVAL_MS)
        val localSignal = Channel<Unit>(Channel.CONFLATED)
        val observer = if (enableFileObserver) createDirectoryObserver(basePath, localSignal) else null
        observer?.startWatching()

        var consecutiveFailures = 0
        try {
            while (currentCoroutineContext().isActive) {
                val snapshot = sampleOnce(isMonitoring = true)
                emit(snapshot)

                if (snapshot.isSysfsAvailable) {
                    consecutiveFailures = 0
                } else {
                    consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(6)
                }

                val waitMs = if (consecutiveFailures == 0) {
                    safeInterval
                } else {
                    (safeInterval * (1L shl (consecutiveFailures - 1).coerceAtMost(3)))
                        .coerceAtMost(MAX_BACKOFF_INTERVAL_MS)
                }

                // Wait for either a FileObserver wakeup, an explicit manual refresh, or the polling interval
                withTimeoutOrNull(waitMs) {
                    localSignal.receive()
                }
            }
        } finally {
            runCatching { observer?.stopWatching() }
            localSignal.close()
        }
    }
        .distinctUntilChanged { old, new -> old.hasSameHardwareValuesAs(new) }
        .flowOn(ioDispatcher)

    /**
     * Starts real-time background monitoring inside [scope], updating [state] and emitting [deltas].
     */
    fun start(scope: CoroutineScope, intervalMs: Long = pollIntervalMs) {
        stop()
        val safeInterval = intervalMs.coerceAtLeast(MIN_POLL_INTERVAL_MS)
        fileObserver = createDirectoryObserver(basePath, refreshSignal)?.also {
            runCatching { it.startWatching() }
        }
        _state.value = _state.value.copy(isMonitoring = true)

        monitorJob = scope.launch(ioDispatcher) {
            var consecutiveFailures = 0
            while (isActive) {
                val next = sampleOnce(isMonitoring = true)
                publishSnapshot(next)

                if (next.isSysfsAvailable) {
                    consecutiveFailures = 0
                } else {
                    consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(6)
                }

                val waitMs = if (consecutiveFailures == 0) {
                    safeInterval
                } else {
                    (safeInterval * (1L shl (consecutiveFailures - 1).coerceAtMost(3)))
                        .coerceAtMost(MAX_BACKOFF_INTERVAL_MS)
                }

                withTimeoutOrNull(waitMs) {
                    refreshSignal.receive()
                }
            }
        }
    }

    /**
     * Triggers an immediate out-of-band sysfs sample if monitoring is active.
     */
    fun requestImmediateRefresh() {
        refreshSignal.trySend(Unit)
    }

    /**
     * Stops real-time monitoring and releases any native [FileObserver] watch descriptors.
     */
    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
        runCatching { fileObserver?.stopWatching() }
        fileObserver = null
        _state.value = _state.value.copy(isMonitoring = false)
    }

    private fun publishSnapshot(next: SensorHardwareState) {
        val prev = _state.value
        if (!prev.hasSameHardwareValuesAs(next)) {
            _state.value = next
            val changedFields = computeChangedFields(prev, next)
            if (changedFields.isNotEmpty()) {
                _deltas.tryEmit(
                    SensorStateDelta(
                        previous = prev,
                        current = next,
                        changedFields = changedFields
                    )
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createDirectoryObserver(path: String, signal: Channel<Unit>): FileObserver? {
        val dir = File(path)
        if (!dir.exists() || !dir.isDirectory || !dir.canRead()) return null
        val mask = FileObserver.MODIFY or FileObserver.CLOSE_WRITE or FileObserver.ATTRIB or FileObserver.CREATE
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                object : FileObserver(dir, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        signal.trySend(Unit)
                    }
                }
            } else {
                object : FileObserver(dir.absolutePath, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        signal.trySend(Unit)
                    }
                }
            }
        }.getOrNull()
    }
}
