package com.example.hardware

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SensorStateMonitorTest {

    @Test
    fun `parseCameraSysfsReport parses sensor gain, analog and digital gains, LOFIC status, and DCG modes`() {
        val report = CameraSysfsReport(
            basePath = "/sys/class/camera",
            entries = emptyList(),
            sensorParameters = mapOf(
                "rear_caminfo.SENSOR" to "OV50X",
                "rear_gain.analog_gain" to "2.50x",
                "rear_gain.digital_gain" to "2.0",
                "rear_gain.dcg_ratio" to "8.0",
                "rear_lofic.lofic_status" to "active",
                "rear_dcg.dcg_mode" to "14bit_dcg_lofic"
            ),
            detectedSensors = listOf("OV50X")
        )

        val parsed = SensorStateMonitor.parseCameraSysfsReport(report, isMonitoring = true, timestampMs = 1234L)
        assertTrue(parsed.isSysfsAvailable)
        assertTrue(parsed.hasLiveHardwareMetrics)
        assertEquals("OV50X", parsed.activeSensorName)
        assertEquals(2.5f, parsed.analogGain ?: 0f, 0.001f)
        assertEquals(2.0f, parsed.digitalGain ?: 0f, 0.001f)
        assertEquals(5.0f, parsed.sensorGain ?: 0f, 0.001f) // analog * digital when explicit sensor_gain omitted
        assertEquals(8.0f, parsed.dcgGainRatio ?: 0f, 0.001f)
        assertEquals(LoficHardwareStatus.ACTIVE, parsed.loficStatus)
        assertEquals(DcgHardwareMode.DUAL_CONVERSION_LOFIC, parsed.dcgMode)
        assertEquals("5.00x", parsed.formattedGain)

        // Verify dB gain conversion (20 dB = 10.0x linear gain)
        val dbGain = SensorStateMonitor.parseGainFloat("20.0dB")
        assertNotNull(dbGain)
        assertEquals(10.0f, dbGain ?: 0f, 0.01f)

        // Verify remaining enum states
        assertEquals(LoficHardwareStatus.STANDBY, SensorStateMonitor.parseLoficStatus("standby"))
        assertEquals(LoficHardwareStatus.INACTIVE, SensorStateMonitor.parseLoficStatus("0"))
        assertEquals(DcgHardwareMode.DUAL_CONVERSION_HIGH_LOW, SensorStateMonitor.parseDcgMode("1", LoficHardwareStatus.INACTIVE))
        assertEquals(DcgHardwareMode.HIGH_CONVERSION_GAIN, SensorStateMonitor.parseDcgMode("hcg"))
        assertEquals(DcgHardwareMode.LOW_CONVERSION_GAIN, SensorStateMonitor.parseDcgMode("lcg"))
        assertEquals(DcgHardwareMode.DISABLED, SensorStateMonitor.parseDcgMode("off"))
    }

    @Test
    fun `observeSensorState emits deduplicated real-time updates when gain, LOFIC, or DCG change`() = runTest {
        val snapshots = listOf(
            // Tick 0: Linear mode, gain 1.0x, LOFIC off, DCG off
            mapOf("rear.sensor_gain" to "1.0", "rear.lofic_status" to "0", "rear.dcg_mode" to "off"),
            // Tick 1: Duplicate snapshot -> must be deduplicated by Flow!
            mapOf("rear.sensor_gain" to "1.0", "rear.lofic_status" to "0", "rear.dcg_mode" to "off"),
            // Tick 2: DCG Dual active, gain 3.2x, LOFIC standby
            mapOf("rear.sensor_gain" to "3.2", "rear.lofic_status" to "standby", "rear.dcg_mode" to "dual"),
            // Tick 3: Full DCG+LOFIC active, gain 6.4x
            mapOf("rear.sensor_gain" to "6.4", "rear.lofic_status" to "1", "rear.dcg_mode" to "dcg_lofic")
        )
        val idx = AtomicInteger(0)

        val monitor = SensorStateMonitor(
            basePath = "/sys/class/camera",
            pollIntervalMs = 150L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            inspector = { path, _, _ ->
                val cur = snapshots[idx.getAndIncrement().coerceAtMost(snapshots.lastIndex)]
                ExecutionOutcome.Success(
                    data = CameraSysfsReport(
                        basePath = path,
                        entries = emptyList(),
                        sensorParameters = cur,
                        detectedSensors = listOf("OV50X")
                    ),
                    rawOutput = "",
                    durationMs = 1L
                )
            }
        )

        val emitted = withTimeout(5000L) {
            monitor.observeSensorState(intervalMs = 150L, enableFileObserver = false)
                .take(3)
                .toList()
        }

        assertEquals(3, emitted.size)
        // Snapshot 1
        assertEquals(1.0f, emitted[0].sensorGain ?: 0f, 0.001f)
        assertEquals(LoficHardwareStatus.INACTIVE, emitted[0].loficStatus)
        assertEquals(DcgHardwareMode.DISABLED, emitted[0].dcgMode)
        // Snapshot 2 (duplicate skipped)
        assertEquals(3.2f, emitted[1].sensorGain ?: 0f, 0.001f)
        assertEquals(LoficHardwareStatus.STANDBY, emitted[1].loficStatus)
        assertEquals(DcgHardwareMode.DUAL_CONVERSION_HIGH_LOW, emitted[1].dcgMode)
        // Snapshot 3
        assertEquals(6.4f, emitted[2].sensorGain ?: 0f, 0.001f)
        assertEquals(LoficHardwareStatus.ACTIVE, emitted[2].loficStatus)
        assertEquals(DcgHardwareMode.DUAL_CONVERSION_LOFIC, emitted[2].dcgMode)
    }

    @Test
    fun `start and stop manage StateFlow lifecycle and emit SensorStateDelta with changed field names`() = runTest {
        val tick = AtomicInteger(0)
        val monitor = SensorStateMonitor(
            basePath = "/sys/class/camera",
            pollIntervalMs = 150L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            inspector = { path, _, _ ->
                val params = if (tick.getAndIncrement() == 0) {
                    mapOf("sensor_gain" to "1.5", "lofic_enable" to "0", "dcg_enable" to "0")
                } else {
                    mapOf("sensor_gain" to "4.0", "lofic_enable" to "1", "dcg_enable" to "1")
                }
                ExecutionOutcome.Success(
                    data = CameraSysfsReport(path, emptyList(), params, listOf("OV50X")),
                    rawOutput = "",
                    durationMs = 1L
                )
            }
        )

        val deltas = mutableListOf<SensorStateDelta>()
        val collectorJob = launch {
            monitor.deltas.collect { deltas += it }
        }

        monitor.start(this, intervalMs = 150L)

        // Wait until second state (LOFIC ACTIVE + gain 4.0) is observed
        val finalState = withTimeout(5000L) {
            monitor.state.first { it.loficStatus == LoficHardwareStatus.ACTIVE && it.sensorGain == 4.0f }
        }

        assertEquals(DcgHardwareMode.DUAL_CONVERSION_LOFIC, finalState.dcgMode)
        assertTrue(finalState.isMonitoring)

        monitor.stop()
        collectorJob.cancel()

        assertFalse(monitor.state.value.isMonitoring)
        assertTrue(deltas.any { "sensorGain" in it.changedFields && "loficStatus" in it.changedFields && "dcgMode" in it.changedFields })
    }

    @Test
    fun `sampleOnce reports unavailable state gracefully when sysfs inspection fails`() = runTest {
        val monitor = SensorStateMonitor(
            basePath = "/sys/class/camera",
            inspector = { _, _, _ ->
                ExecutionOutcome.Failure(
                    reason = ExecutionErrorReason.SU_BINARY_MISSING,
                    message = "Superuser binary 'su' not found on device."
                )
            }
        )

        val snapshot = monitor.sampleOnce(isMonitoring = true)
        assertFalse(snapshot.isSysfsAvailable)
        assertFalse(snapshot.hasLiveHardwareMetrics)
        assertEquals(LoficHardwareStatus.UNKNOWN, snapshot.loficStatus)
        assertEquals(DcgHardwareMode.UNKNOWN, snapshot.dcgMode)
        assertEquals("--", snapshot.formattedGain)
        assertTrue(snapshot.lastError?.contains("su") == true)
    }
}
