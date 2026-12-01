@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.aicarcompanion.app.sensors

import com.aicarcompanion.app.diagnostics.FakeElmAdapter
import com.aicarcompanion.app.data.memory.InMemoryHistoryRepository
import com.aicarcompanion.app.diagnostics.obd.AdapterDevice
import com.aicarcompanion.app.diagnostics.obd.AdapterRadio
import com.aicarcompanion.app.diagnostics.obd.CalculatedSensors
import com.aicarcompanion.app.diagnostics.obd.LivePidPoller
import com.aicarcompanion.app.diagnostics.obd.ObdConnectionState
import com.aicarcompanion.app.diagnostics.obd.ObdManager
import com.aicarcompanion.app.diagnostics.obd.ObdPid
import com.aicarcompanion.app.diagnostics.obd.ObdTransport
import com.aicarcompanion.app.diagnostics.obd.PollRead
import com.aicarcompanion.app.diagnostics.obd.ReadOnlyCommandPolicy
import com.aicarcompanion.app.domain.livedata.CalculatedSensorIds
import com.aicarcompanion.app.domain.livedata.LivePollSnapshot
import com.aicarcompanion.app.domain.livedata.LiveSensorCatalog
import com.aicarcompanion.app.domain.livedata.O2Layout
import com.aicarcompanion.app.domain.livedata.PidSample
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Calculated air-fuel ratio and the slow-sensor read cadence. Fakes only; never real hardware. */
class CalculatedAndCadenceTest {
    private val at = Instant.parse("2026-12-01T12:00:00Z")
    private val connected = MutableStateFlow<ObdConnectionState>(
        ObdConnectionState.Connected(ObdTransport.BLUETOOTH_CLASSIC, "OBDII", vehicleProtocol = "ISO 15765-4 CAN"),
    )

    private class Reads {
        val sent = mutableListOf<Pair<Int, Long>>() // pid to virtual time
        fun count(pid: Int) = sent.count { it.first == pid }
        fun times(pid: Int) = sent.filter { it.first == pid }.map { it.second }
    }

    private fun TestScope.poller(
        reads: Reads,
        interval: Long = 1_000,
        gasoline: Boolean = true,
        answer: (ObdPid) -> PollRead = { PollRead.Value(1.0) },
    ) = LivePidPoller(
        scope = backgroundScope, connection = connected, paused = MutableStateFlow(false),
        intervalMillis = { interval }, now = { at },
        read = { pid: ObdPid -> reads.sent += pid.pid to currentTime; answer(pid) },
        isGasoline = { gasoline },
    )

    private fun TestScope.snapshotOf(p: LivePidPoller, pids: Set<Int>, rounds: Int = 2): LivePollSnapshot {
        var last = LivePollSnapshot()
        val job = backgroundScope.launch { p.request(pids).collect { last = it } }
        runCurrent(); advanceTimeBy(rounds * 1_000L - 500)
        job.cancel()
        return last
    }

    // ---- Calculated air-fuel ratio -------------------------------------------------------------

    private fun widebandAt(pid: Int, v: Double): (ObdPid) -> PollRead =
        { if (it.pid == pid) PollRead.Value(v) else PollRead.Unsupported }

    @Test fun `AFR is unsupported when the car reports none of its inputs`() = runTest {
        val s = snapshotOf(poller(Reads(), answer = { PollRead.Unsupported }), setOf(CalculatedSensorIds.AFR_MEASURED, CalculatedSensorIds.AFR_COMMANDED))
        assertEquals(PidSample.Unsupported, s.perPid[CalculatedSensorIds.AFR_MEASURED])
        assertEquals(PidSample.Unsupported, s.perPid[CalculatedSensorIds.AFR_COMMANDED])
    }

    @Test fun `AFR is unsupported for a vehicle that is not known to run on gasoline`() = runTest {
        val reads = Reads()
        val s = snapshotOf(poller(reads, gasoline = false, answer = widebandAt(0x24, 1.0)), setOf(CalculatedSensorIds.AFR_MEASURED, CalculatedSensorIds.AFR_COMMANDED))
        assertEquals(PidSample.Unsupported, s.perPid[CalculatedSensorIds.AFR_MEASURED])
        assertEquals(PidSample.Unsupported, s.perPid[CalculatedSensorIds.AFR_COMMANDED])
    }

    @Test fun `AFR is the equivalence ratio times 14 point 7 for gasoline`() = runTest {
        val s = snapshotOf(poller(Reads(), answer = widebandAt(0x25, 0.9)), setOf(CalculatedSensorIds.AFR_MEASURED))
        assertEquals(0.9 * 14.7, (s.perPid[CalculatedSensorIds.AFR_MEASURED] as PidSample.Ok).value, 0.0001)
        val c = snapshotOf(poller(Reads(), answer = { if (it.pid == 0x44) PollRead.Value(1.0) else PollRead.Unsupported }), setOf(CalculatedSensorIds.AFR_COMMANDED))
        assertEquals(14.7, (c.perPid[CalculatedSensorIds.AFR_COMMANDED] as PidSample.Ok).value, 0.0001)
    }

    @Test fun `commanded AFR comes only from 0x44 and measured AFR never from it`() {
        assertEquals(listOf(0x44), CalculatedSensors.inputsOf(CalculatedSensorIds.AFR_COMMANDED))
        assertFalse(0x44 in CalculatedSensors.inputsOf(CalculatedSensorIds.AFR_MEASURED))
        val onlyCommanded = mapOf(0x44 to PidSample.Ok(1.0, at))
        assertEquals(PollRead.NoAnswer, CalculatedSensors.compute(CalculatedSensorIds.AFR_MEASURED, onlyCommanded, gasoline = true))
    }

    @Test fun `a calculated sensor never sends a command for itself`() = runTest {
        val reads = Reads()
        snapshotOf(poller(reads, answer = widebandAt(0x24, 1.0)), setOf(CalculatedSensorIds.AFR_MEASURED, CalculatedSensorIds.AFR_COMMANDED), rounds = 3)
        assertTrue(reads.sent.isNotEmpty())
        assertTrue("only real PIDs are read", reads.sent.all { it.first <= 0xFF })
        assertEquals(0, reads.count(CalculatedSensorIds.AFR_MEASURED))
        assertEquals(0, reads.count(CalculatedSensorIds.AFR_COMMANDED))
        assertTrue(LiveSensorCatalog.all.filter { it.calculated }.all { it.pid > 0xFF })
    }

    @Test fun `through the manager no command is sent for a calculated sensor and all pass the policy`() = runTest {
        val adapter = FakeElmAdapter()
        val m = ObdManager(backgroundScope, { adapter }, InMemoryHistoryRepository(), now = { at }, reconnectDelaysOverride = listOf(1_000), clearCodesAllowed = { true })
        m.connect(AdapterDevice("OBDII", "00:1D:A5:00:00:01", AdapterRadio.CLASSIC)); runCurrent()
        val job = backgroundScope.launch { m.livePids(setOf(CalculatedSensorIds.AFR_MEASURED, CalculatedSensorIds.AFR_COMMANDED)).collect { } }
        runCurrent(); advanceTimeBy(3_500)
        job.cancel()
        assertTrue(adapter.written.none { it.startsWith("01") && it.length > 4 })
        adapter.written.forEach { assertTrue("$it must pass the policy", ReadOnlyCommandPolicy.isAllowed(it)) }
    }

    // ---- O2 layout read once per link --------------------------------------------------------------

    @Test fun `the O2 layout is read once from 0x1D else 0x13 and never again in the same link`() = runTest {
        val reads = Reads()
        var snap = LivePollSnapshot()
        val p = poller(reads) { if (it.pid == 0x1D) PollRead.Unsupported else PollRead.Value(51.0) }
        val job = backgroundScope.launch { p.request(setOf(0x15)).collect { snap = it } }
        runCurrent(); advanceTimeBy(4_500)
        job.cancel()
        assertEquals(O2Layout(0x13, 51), snap.o2Layout)
        assertEquals(1, reads.count(0x1D))
        assertEquals(1, reads.count(0x13))
        assertEquals(5, reads.count(0x15))
    }

    // ---- Cadence -------------------------------------------------------------------------------------

    @Test fun `slow sensors are read every 4th round and engine speed every round`() = runTest {
        val reads = Reads()
        val job = backgroundScope.launch { poller(reads).request(setOf(0x0C, 0x05, 0x0F, 0x5C)).collect { } }
        runCurrent(); advanceTimeBy(8_500) // rounds 0..8
        job.cancel()
        assertEquals(9, reads.count(0x0C))
        listOf(0x05, 0x0F, 0x5C).forEach { assertEquals(listOf(0L, 4_000L, 8_000L), reads.times(it)) }
    }

    @Test fun `the Home heartbeat reads even a slow sensor every round`() = runTest {
        val reads = Reads()
        val p = poller(reads)
        val job = backgroundScope.launch { p.request(setOf(0x05), everyRound = setOf(0x05)).collect { } }
        runCurrent(); advanceTimeBy(8_500)
        job.cancel()
        assertEquals(9, reads.count(0x05))
    }

    @Test fun `a slow sensor is never older than the stale limit because of its cadence at any poll interval`() {
        val limit = com.aicarcompanion.app.domain.livedata.SensorValueState.STALE_AFTER.toMillis()
        listOf(250L, 500L, 1_000L, 1_500L, 2_000L, 2_500L, 3_000L, 4_000L, 5_000L).forEach { interval ->
            val reads = Reads()
            runTest {
                val job = backgroundScope.launch { poller(reads, interval).request(setOf(0x05)).collect { } }
                runCurrent(); advanceTimeBy(interval * 30)
                job.cancel()
            }
            val times = reads.times(0x05)
            assertTrue("interval $interval: ${times.size} reads", times.size >= 3)
            val worstGap = times.zipWithNext { a, b -> b - a }.max()
            assertTrue("interval $interval: gap $worstGap ms must be under the $limit ms stale limit", worstGap < limit)
            assertTrue("interval $interval: gap $worstGap ms", worstGap <= LivePidPoller.MAX_READ_GAP_MILLIS.coerceAtLeast(interval))
        }
    }

    @Test fun `with a 5 second interval a slow sensor is read every round`() = runTest {
        val reads = Reads()
        val job = backgroundScope.launch { poller(reads, 5_000).request(setOf(0x05, 0x0C)).collect { } }
        runCurrent(); advanceTimeBy(20_500)
        job.cancel()
        assertEquals(reads.count(0x0C), reads.count(0x05))
    }

    // ---- Adapter-level: unsupported never sent, policy ----------------------------------------------------

    @Test fun `unsupported new PIDs are never sent and everything sent passes the policy`() = runTest {
        val adapter = FakeElmAdapter() // supports 0x13 and 0x15 of the new ones, not 0x5C, 0x0A, 0x44 ...
        val m = ObdManager(backgroundScope, { adapter }, InMemoryHistoryRepository(), now = { at }, reconnectDelaysOverride = listOf(1_000), clearCodesAllowed = { true })
        m.connect(AdapterDevice("OBDII", "00:1D:A5:00:00:01", AdapterRadio.CLASSIC)); runCurrent()
        val all = LiveSensorCatalog.all.map { it.pid }.toSet()
        var snap = LivePollSnapshot()
        val job = backgroundScope.launch { m.livePids(all).collect { snap = it } }
        runCurrent(); advanceTimeBy(9_500)
        job.cancel()
        val supported = m.supportedPids.value
        assertTrue(supported.isNotEmpty())
        all.filter { it <= 0xFF && it !in supported }.forEach { pid ->
            assertEquals("0x${pid.toString(16)} is unsupported", 0, adapter.written.count { it == "01%02X".format(pid) })
            assertEquals(PidSample.Unsupported, snap.perPid[pid])
        }
        assertTrue(0x5C !in supported)
        adapter.written.forEach { assertTrue("$it must pass the policy", ReadOnlyCommandPolicy.isAllowed(it)) }
        assertFalse(adapter.written.any { it.startsWith("04") })
    }

    @Test fun `a supported new PID is read and decoded through the manager`() = runTest {
        val adapter = FakeElmAdapter(mapOf("0140" to "41 40 40 00 00 10", "015C" to "41 5C 82", "0113" to "41 13 33", "0115" to "41 15 5A FF"))
        val m = ObdManager(backgroundScope, { adapter }, InMemoryHistoryRepository(), now = { at }, reconnectDelaysOverride = listOf(1_000), clearCodesAllowed = { true })
        m.connect(AdapterDevice("OBDII", "00:1D:A5:00:00:01", AdapterRadio.CLASSIC)); runCurrent()
        var snap = LivePollSnapshot()
        val job = backgroundScope.launch { m.livePids(setOf(0x5C, 0x15)).collect { snap = it } }
        runCurrent(); advanceTimeBy(1_500)
        job.cancel()
        assertEquals(90.0, (snap.perPid[0x5C] as PidSample.Ok).value, 0.001)
        assertEquals(0.45, (snap.perPid[0x15] as PidSample.Ok).value, 0.001)
        assertEquals(O2Layout(0x13, 0x33), snap.o2Layout)
    }
}
