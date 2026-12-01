@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.aicarcompanion.app.diagnostics

import com.aicarcompanion.app.assistant.conversation.CodeReadResult
import com.aicarcompanion.app.data.memory.InMemoryHistoryRepository
import com.aicarcompanion.app.diagnostics.obd.AdapterDevice
import com.aicarcompanion.app.diagnostics.obd.AdapterRadio
import com.aicarcompanion.app.diagnostics.obd.LinkHealth
import com.aicarcompanion.app.diagnostics.obd.ObdConnectionState
import com.aicarcompanion.app.diagnostics.obd.ObdManager
import com.aicarcompanion.app.diagnostics.obd.ReadOnlyCommandPolicy
import com.aicarcompanion.app.domain.livedata.CalculatedSensorIds
import com.aicarcompanion.app.domain.livedata.LiveDataStateMapper
import com.aicarcompanion.app.domain.livedata.LivePollSnapshot
import com.aicarcompanion.app.domain.livedata.LiveSensorCatalog
import com.aicarcompanion.app.domain.livedata.O2SensorLocations
import com.aicarcompanion.app.domain.livedata.PidSample
import com.aicarcompanion.app.domain.livedata.SensorValueState
import com.aicarcompanion.app.domain.model.EngineLayout
import com.aicarcompanion.app.domain.model.EngineSpec
import com.aicarcompanion.app.domain.model.FuelType
import com.aicarcompanion.app.domain.model.Vehicle
import com.aicarcompanion.app.testutil.ReplayElmAdapter
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.abs

/**
 * The real [ObdManager] and live poller against a replay of the owner's 2011 BMW 528i F10 (N52B30)
 * recorded 2026-11-27. TEST-ONLY (owner decision 2026-12-01): see [ReplayElmAdapter] and
 * `app/src/test/resources/replay/`. Never real hardware; nothing here ships.
 */
class F10ReplayTest {
    private val device = AdapterDevice("OBDII", "00:1D:A5:00:00:01", AdapterRadio.CLASSIC)
    private val f10 = Vehicle("f10", 2011, "BMW", "528i", engine = EngineSpec(3.0, 6, EngineLayout.INLINE, FuelType.GASOLINE, engineCode = "N52B30"))

    /** Hard-coded from the recording's parameter list (not derived from the adapter) so the test is independent evidence. */
    private val recordedSet = setOf(
        0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x15, 0x19,
        0x21, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x3C, 0x3D, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47, 0x49, 0x4A,
    )

    /** Half of each encoding's resolution (plus a hair for float noise): the most a round trip may differ. */
    private val tolerance = mapOf(
        0x0C to 0.125, 0x0D to 0.5, 0x05 to 0.5, 0x0F to 0.5, 0x06 to 100.0 / 256, 0x07 to 100.0 / 256,
        0x08 to 100.0 / 256, 0x09 to 100.0 / 256, 0x10 to 0.005, 0x44 to 1.0 / 32768, 0x15 to 0.0025,
        0x19 to 0.0025, 0x42 to 0.0005, 0x04 to 100.0 / 510, 0x11 to 100.0 / 510,
    ).mapValues { it.value + 1e-6 }

    private class Rig(val adapter: ReplayElmAdapter, val manager: ObdManager)

    private fun TestScope.rig(vehicle: Vehicle? = f10): Rig {
        val adapter = ReplayElmAdapter.fromResource("/replay/f10_528i_commute.csv", { testScheduler.currentTime })
        val m = ObdManager(
            backgroundScope, { adapter }, InMemoryHistoryRepository(),
            now = { Instant.parse("2026-12-01T12:00:00Z") }, activeVehicle = { vehicle },
        )
        m.connect(device)
        advanceTimeBy(30_000); runCurrent()
        val s = m.state.value
        assertTrue("not connected: $s", s is ObdConnectionState.Connected && s.vehicleProtocol != null && s.health == LinkHealth.OK)
        return Rig(adapter, m)
    }

    private val everySensor = LiveSensorCatalog.all.map { it.pid }.toSet()

    /** Collects every poll snapshot for [millis] of virtual time, with the time it arrived. */
    private fun TestScope.pollFor(r: Rig, pids: Set<Int>, millis: Long): List<Pair<Long, LivePollSnapshot>> {
        val snaps = mutableListOf<Pair<Long, LivePollSnapshot>>()
        val job = backgroundScope.launch { r.manager.livePids(pids).collect { snaps += currentTime to it } }
        runCurrent(); advanceTimeBy(millis); runCurrent()
        job.cancel()
        return snaps
    }

    @Test fun `supported PIDs equal exactly the recorded set`() = runTest {
        val r = rig()
        assertEquals(recordedSet, r.adapter.recordedPids)
        // The bitmaps also carry the range markers 0x20 and 0x40 (more PIDs follow); nothing else.
        assertEquals(recordedSet + setOf(0x20, 0x40), r.manager.supportedPids.value)
        val s = r.manager.state.value as ObdConnectionState.Connected
        assertTrue(s.vehicleProtocol!!.contains("11-bit"))
    }

    @Test fun `oil temperature fuel pressure and wideband are Unsupported and never requested`() = runTest {
        val r = rig()
        val snaps = pollFor(r, everySensor, 20_000)
        val last = snaps.last().second
        val neverThere = listOf(0x5C, 0x0A, 0x22, 0x23, 0x59, 0x0B) + (0x24..0x2B) + (0x34..0x3B) + listOf(0x14, 0x16, 0x17, 0x18, 0x1A, 0x1B)
        for (pid in neverThere) {
            assertEquals("pid %02X".format(pid), PidSample.Unsupported, last.perPid[pid])
            assertFalse("01%02X was sent".format(pid), "01%02X".format(pid) in r.adapter.written)
        }
        val shown = LiveDataStateMapper.map(setOf(0x5C, 0x0A, 0x24), last, r.manager.state.value, Instant.parse("2026-12-01T12:00:00Z"), demo = false)
        assertTrue(shown.values.all { it == SensorValueState.Unsupported })
    }

    @Test fun `decoded values match the recording within each resolution across the whole drive`() = runTest {
        val r = rig()
        val snaps = pollFor(r, everySensor, 125_000)
        val checkedPids = mutableMapOf<Int, MutableSet<Double>>()
        var previous = emptyMap<Int, PidSample>()
        for ((t, snap) in snaps) {
            for ((pid, sample) in snap.perPid) {
                val ok = sample as? PidSample.Ok ?: continue
                if (previous[pid] == sample) continue // unchanged: already checked when first read
                val tol = tolerance[pid] ?: continue
                // The read happened up to one round (<1 s) before this snapshot; accept either side of a step.
                val expected = listOf(t, t - 800).mapNotNull { r.adapter.recordedValue(pid, it) }
                assertTrue(
                    "pid %02X read %.4f at %d ms, recorded %s".format(pid, ok.value, t, expected),
                    expected.any { abs(it - ok.value) <= tol },
                )
                checkedPids.getOrPut(pid) { mutableSetOf() } += ok.value
            }
            previous = snap.perPid
        }
        for (pid in listOf(0x0C, 0x0D, 0x05, 0x06, 0x07, 0x08, 0x09, 0x10, 0x44, 0x15, 0x19, 0x42, 0x04, 0x11, 0x0F)) {
            assertTrue("pid %02X never verified".format(pid), checkedPids[pid].orEmpty().isNotEmpty())
        }
        // The replay really moves through the drive: idle (~650 rpm, 0 km/h) up to cruise (>100 km/h).
        assertTrue(checkedPids.getValue(0x0D).any { it == 0.0 } && checkedPids.getValue(0x0D).any { it > 100.0 })
        assertTrue(checkedPids.getValue(0x0C).any { it < 800.0 } && checkedPids.getValue(0x0C).any { it > 1_800.0 })
    }

    @Test fun `commanded AFR is available for gasoline and measured AFR is Unsupported`() = runTest {
        val r = rig()
        val snaps = pollFor(r, setOf(CalculatedSensorIds.AFR_COMMANDED, CalculatedSensorIds.AFR_MEASURED, 0x44), 10_000)
        val last = snaps.last().second.perPid
        val afr = last.getValue(CalculatedSensorIds.AFR_COMMANDED) as PidSample.Ok
        val lambda = last.getValue(0x44) as PidSample.Ok
        assertEquals(lambda.value * 14.7, afr.value, 1e-9)
        assertTrue("AFR ${afr.value}", afr.value in 10.0..20.0)
        assertEquals(PidSample.Unsupported, last[CalculatedSensorIds.AFR_MEASURED])
        // Not gasoline-known (no vehicle selected): never invented.
        val unknown = rig(vehicle = null)
        val none = pollFor(unknown, setOf(CalculatedSensorIds.AFR_COMMANDED), 5_000).last().second.perPid
        assertEquals(PidSample.Unsupported, none[CalculatedSensorIds.AFR_COMMANDED])
    }

    @Test fun `O2 locations stay generic because the recording has no 0x13 or 0x1D`() = runTest {
        val r = rig()
        val last = pollFor(r, setOf(0x15, 0x19), 10_000).last().second
        assertNull(last.o2Layout)
        assertTrue(0x13 !in r.manager.supportedPids.value && 0x1D !in r.manager.supportedPids.value)
        assertFalse("0113" in r.adapter.written || "011D" in r.adapter.written)
        val b1s2 = LiveSensorCatalog.find(0x15)!!
        assertEquals(b1s2.label, O2SensorLocations.labelFor(b1s2, last.o2Layout))
        assertNull(O2SensorLocations.locationOf(0x15, last.o2Layout))
        assertTrue(last.perPid[0x15] is PidSample.Ok && last.perPid[0x19] is PidSample.Ok)
    }

    @Test fun `heartbeat polls only engine speed once a round for two minutes`() = runTest {
        val r = rig()
        val before = r.adapter.written.size
        val readings = mutableListOf<Pair<Long, Double>>()
        backgroundScope.launch {
            r.manager.connectionHeartbeat.collect { list -> list.firstOrNull()?.let { readings += currentTime to it.value } }
        }
        runCurrent(); advanceTimeBy(120_000); runCurrent()
        val polled = r.adapter.written.drop(before)
        assertEquals(setOf("010C"), polled.toSet())
        assertTrue("010C x${polled.size}", polled.size in 100..125) // one per ~1.03 s round
        assertTrue(readings.size > 5 && readings.map { it.second }.distinct().size > 3)
        assertTrue(r.manager.state.value.let { it is ObdConnectionState.Connected && it.health == LinkHealth.OK })
    }

    @Test fun `the poll cadence holds over two minutes and slow sensors are read every fourth round`() = runTest {
        val r = rig()
        val before = r.adapter.written.size
        pollFor(r, everySensor, 120_000)
        val polled = r.adapter.written.drop(before)
        val rounds = polled.count { it == "010C" }
        assertTrue("rounds $rounds", rounds in 70..120)
        assertEquals(rounds, polled.count { it == "010D" })
        val coolant = polled.count { it == "0105" }
        assertTrue("coolant $coolant for $rounds rounds", abs(coolant - rounds / 4.0) <= 1.5)
        assertEquals(coolant, polled.count { it == "010F" })
        assertTrue(polled.none { it in setOf("015C", "010A", "010B", "0122", "0123", "0159") })
    }

    @Test fun `every command is read-only and mode 04 is never written`() = runTest {
        val r = rig()
        pollFor(r, everySensor, 30_000)
        val read = r.manager.readTroubleCodes("f10")
        assertTrue("$read", read is CodeReadResult.Read && read.read.codes.isEmpty()) // assumption: replay has no codes
        assertTrue(listOf("03", "07", "0A").all { it in r.adapter.written })
        assertTrue(r.adapter.written.isNotEmpty())
        for (cmd in r.adapter.written) assertTrue("blocked: $cmd", ReadOnlyCommandPolicy.isAllowed(cmd))
        assertFalse("04" in r.adapter.written)
        assertFalse(r.adapter.mode04Written)
    }
}
