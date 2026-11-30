@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.aicarcompanion.app.diagnostics

import com.aicarcompanion.app.assistant.conversation.CodeReadResult
import com.aicarcompanion.app.data.local.ExplanationLevel
import com.aicarcompanion.app.data.memory.InMemoryHistoryRepository
import com.aicarcompanion.app.diagnostics.obd.AdapterDevice
import com.aicarcompanion.app.diagnostics.obd.AdapterRadio
import com.aicarcompanion.app.diagnostics.obd.ClearCodesTokenResult
import com.aicarcompanion.app.diagnostics.obd.CodeSetRead
import com.aicarcompanion.app.diagnostics.obd.Monitor
import com.aicarcompanion.app.diagnostics.obd.MonitorState
import com.aicarcompanion.app.diagnostics.obd.ObdManager
import com.aicarcompanion.app.diagnostics.obd.ReadOnlyCommandPolicy
import com.aicarcompanion.app.domain.model.CodeSetStatus
import com.aicarcompanion.app.domain.model.DtcStatus
import com.aicarcompanion.app.domain.model.TroubleCodeRead
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Pending (07), permanent (0A) and the check-engine light / readiness (0101, 0141) are read and
 * reported honestly: a failed or unsupported read is never shown as "none". Fake adapter only.
 */
class HonestDiagnosticsTest {
    private val device = AdapterDevice("OBDII", "00:1D:A5:00:00:01", AdapterRadio.CLASSIC)
    private val history = InMemoryHistoryRepository()
    private val vehicle = "bmw"

    private fun TestScope.manager(adapter: FakeElmAdapter) = ObdManager(
        backgroundScope, { adapter }, history,
        now = { Instant.parse("2026-11-30T12:00:00Z") }, reconnectDelaysOverride = listOf(1_000),
        clearCodesAllowed = { true },
    )

    private suspend fun TestScope.read(adapter: FakeElmAdapter): Pair<ObdManager, TroubleCodeRead> {
        val m = manager(adapter)
        m.connect(device); runCurrent()
        val result = m.readTroubleCodes(vehicle)
        return m to (result as CodeReadResult.Read).read
    }

    private fun engineOff(extra: Map<String, String> = emptyMap()) = FakeElmAdapter(mapOf("010C" to "41 0C 00 00") + extra)

    // ---- Bug 1: a failed pending read is not "no pending codes" ---------------------------------

    @Test fun `a pending read that times out is failed and never an empty list`() = runTest {
        val adapter = engineOff()
        adapter.timeouts["07"] = 10
        val (_, r) = read(adapter)
        assertEquals(CodeSetStatus.FAILED, r.pendingStatus)
        assertTrue(r.codes.none { it.status == DtcStatus.PENDING })
        assertEquals(listOf("P0171"), r.codes.map { it.code }) // the stored read is unaffected
    }

    @Test fun `a pending read the adapter does not understand is unsupported`() = runTest {
        val (_, unsupported) = read(engineOff(mapOf("07" to "?")))
        assertEquals(CodeSetStatus.UNSUPPORTED, unsupported.pendingStatus)
    }

    @Test fun `an empty pending answer is a real none`() = runTest {
        val (_, none) = read(engineOff(mapOf("07" to "47 00")))
        assertEquals(CodeSetStatus.READ, none.pendingStatus)
    }

    @Test fun `pending codes that were read are saved as pending`() = runTest {
        val (_, r) = read(engineOff(mapOf("07" to "47 01 04 55")))
        assertEquals(CodeSetStatus.READ, r.pendingStatus)
        assertEquals(listOf("P0171" to DtcStatus.STORED, "P0455" to DtcStatus.PENDING), r.codes.map { it.code to it.status })
    }

    // ---- Bug 2: permanent codes are read, and unknown is never zero -----------------------------

    @Test fun `mode 0A is sent and unsupported when the adapter answers a question mark`() = runTest {
        val adapter = engineOff() // the fake answers "?" to commands it does not know
        val (_, r) = read(adapter)
        assertTrue("0A" in adapter.written)
        assertEquals(CodeSetStatus.UNSUPPORTED, r.permanentStatus)
        assertTrue(r.codes.none { it.status == DtcStatus.PERMANENT })
    }

    @Test fun `NO DATA for permanent codes is unsupported not zero`() = runTest {
        val (_, r) = read(engineOff(mapOf("0A" to "NO DATA")))
        assertEquals(CodeSetStatus.UNSUPPORTED, r.permanentStatus)
    }

    @Test fun `a permanent read that times out is failed`() = runTest {
        val adapter = engineOff(mapOf("0A" to "4A 00"))
        adapter.timeouts["0A"] = 10
        val (_, r) = read(adapter)
        assertEquals(CodeSetStatus.FAILED, r.permanentStatus)
    }

    @Test fun `permanent codes are read and kept as permanent even when also stored`() = runTest {
        val (_, r) = read(engineOff(mapOf("03" to "43 01 04 20", "0A" to "4A 01 04 20")))
        assertEquals(CodeSetStatus.READ, r.permanentStatus)
        assertEquals(setOf("P0420" to DtcStatus.STORED, "P0420" to DtcStatus.PERMANENT), r.codes.map { it.code to it.status }.toSet())
    }

    @Test fun `an empty permanent answer is a real zero`() = runTest {
        val (_, r) = read(engineOff(mapOf("0A" to "4A 00")))
        assertEquals(CodeSetStatus.READ, r.permanentStatus)
    }

    @Test fun `on a known pre-CAN bus mode 0A is not sent and is unsupported`() = runTest {
        // ATDPN A3 = ISO 9141-2: no Mode 0A exists there.
        val adapter = engineOff(mapOf("ATDPN" to "A3", "03" to "43 01 71 00 00 00 00", "07" to "47 00 00 00 00 00 00"))
        val (_, r) = read(adapter)
        assertFalse("0A" in adapter.written)
        assertEquals(CodeSetStatus.UNSUPPORTED, r.permanentStatus)
    }

    // ---- Bug 3: the light comes from 0101, not from the counts ----------------------------------

    @Test fun `the light is taken from the car even when no codes are stored`() = runTest {
        val adapter = engineOff(mapOf("03" to "43 00", "0101" to "41 01 80 07 65 04"))
        read(adapter)
        val snapshot = history.latestReadiness(vehicle).first()!!
        assertTrue(snapshot.milOn)
        assertEquals(0, snapshot.dtcCount)
        assertEquals(MonitorState.INCOMPLETE, snapshot.monitors[Monitor.EVAP])
    }

    @Test fun `the light is off when the car says so even with a stored code`() = runTest {
        val adapter = engineOff(mapOf("0101" to "41 01 00 07 65 00"))
        val (_, r) = read(adapter)
        assertEquals(1, r.codes.size)
        assertFalse(history.latestReadiness(vehicle).first()!!.milOn)
    }

    @Test fun `when 0101 cannot be read nothing is saved and the light is not guessed`() = runTest {
        val adapter = engineOff() // 0101 is unscripted: "?"
        read(adapter)
        assertNull(history.latestReadiness(vehicle).first())
        val timing = engineOff(mapOf("0101" to "41 01 82 07 65 04"))
        timing.timeouts["0101"] = 10
        read(timing)
        assertNull(history.latestReadiness(vehicle).first())
    }


    @Test fun `0141 is not requested when the car does not list it`() = runTest {
        val unsupported = engineOff(mapOf("0101" to "41 01 00 07 65 00", "0141" to "41 41 00 07 65 65"))
        read(unsupported)
        assertFalse("0141" in unsupported.written)
        assertNull(history.latestReadiness(vehicle).first()!!.driveCycle)
    }

    @Test fun `0141 is requested and kept when the car lists it as supported`() = runTest {
        val supported = engineOff(
            mapOf("0140" to "41 40 C0 00 00 00", "0101" to "41 01 00 07 65 00", "0141" to "41 41 00 07 65 65"),
        )
        read(supported)
        assertTrue("0141" in supported.written)
        assertEquals(MonitorState.INCOMPLETE, history.latestReadiness(vehicle).first()!!.driveCycle!![Monitor.CATALYST])
    }

    // ---- Safety: the Clear-codes gate and the read-only policy ------------------------------------

    @Test fun `a failed pending and permanent read still behaves exactly like before for the gate`() = runTest {
        val adapter = engineOff()
        adapter.timeouts["07"] = 10
        adapter.timeouts["0A"] = 10
        val (m, r) = read(adapter)
        assertEquals(CodeSetStatus.FAILED, r.pendingStatus)
        // Same as before this change: the stored codes (Mode 03) were answered, so there is a fresh read.
        assertNotNull(m.codeReadSession.value)
        assertEquals(r.sessionId, m.codeReadSession.value!!.sessionId)
        assertTrue(m.issueClearCodesToken(vehicle) is ClearCodesTokenResult.Issued)
        assertFalse("04" in adapter.written)
    }

    @Test fun `an unanswered stored read still gives no fresh read and sends nothing else`() = runTest {
        val adapter = engineOff()
        adapter.timeouts["03"] = 10
        val m = manager(adapter)
        m.connect(device); runCurrent()
        assertTrue(m.readTroubleCodes(vehicle) is CodeReadResult.NoResponse)
        assertNull(m.codeReadSession.value)
        assertFalse("07" in adapter.written)
        assertFalse("0A" in adapter.written)
    }

    @Test fun `every command of a full read passes the read-only policy and mode 04 is never sent`() = runTest {
        val adapter = engineOff(mapOf("0A" to "4A 00", "0101" to "41 01 00 07 65 00", "0140" to "41 40 C0 00 00 00", "0141" to "41 41 00 07 65 65"))
        read(adapter)
        assertTrue(adapter.written.isNotEmpty())
        adapter.written.forEach { assertTrue("$it must be allowed", ReadOnlyCommandPolicy.isAllowed(it)) }
        assertFalse("04" in adapter.written)
        assertTrue(listOf("03", "07", "0A", "0101").all { it in adapter.written })
    }

    @Test fun `a read cut by a dropped link cannot authorize a clear after the reconnect`() = runTest {
        // Mode 03 succeeds, then the link drops before 0A. The reconnect must not inherit that read.
        val first = engineOff()
        val second = engineOff()
        val queue = ArrayDeque(listOf(first, second))
        val m = ObdManager(
            backgroundScope, { queue.removeFirstOrNull() ?: throw java.io.IOException("adapter not found") }, history,
            now = { Instant.parse("2026-11-30T12:00:00Z") }, reconnectDelaysOverride = listOf(1_000),
            clearCodesAllowed = { true },
        )
        m.connect(device); runCurrent()
        first.onCommand = { if (it == "07") first.closed = true }
        m.readTroubleCodes(vehicle)
        assertNull("the dropped read must not stand", m.codeReadSession.value)
        advanceTimeBy(1_001); runCurrent()
        assertTrue(m.state.value is com.aicarcompanion.app.diagnostics.obd.ObdConnectionState.Connected)
        assertNull(m.codeReadSession.value)
        assertEquals(
            ClearCodesTokenResult.Refused(com.aicarcompanion.app.diagnostics.obd.ClearCodesRefusal.CODES_NOT_READ),
            m.issueClearCodesToken(vehicle),
        )
        assertFalse("04" in first.written || "04" in second.written)
    }

    @Test fun `an older snapshot is not current when the latest 0101 fails`() = runTest {
        var clock = Instant.parse("2026-11-30T12:00:00Z")
        val good = engineOff(mapOf("0101" to "41 01 80 07 65 04"))
        val m = ObdManager(
            backgroundScope, { good }, history, now = { clock }, reconnectDelaysOverride = listOf(1_000), clearCodesAllowed = { true },
        )
        m.connect(device); runCurrent()
        m.readTroubleCodes(vehicle)
        clock = clock.plusSeconds(60)
        good.timeouts["0101"] = 10
        val second = (m.readTroubleCodes(vehicle) as CodeReadResult.Read).read
        val snapshot = history.latestReadiness(vehicle).first()!!
        assertTrue("the old snapshot is still stored", snapshot.readAt.isBefore(second.readAt))
        assertEquals("Not read", com.aicarcompanion.app.ui.home.milCell(snapshot, second))
    }

    @Test fun `a negative answer to permanent codes means unsupported`() {
        assertEquals(CodeSetRead.Unsupported, com.aicarcompanion.app.diagnostics.obd.Elm327ResponseParser.decodeCodeSet("7F 0A 11", 0x0A, true))
        assertEquals(CodeSetRead.Unsupported, com.aicarcompanion.app.diagnostics.obd.Elm327ResponseParser.decodeCodeSet("7F 0A 12", 0x0A, true))
        assertTrue(com.aicarcompanion.app.diagnostics.obd.Elm327ResponseParser.decodeCodeSet("7F 0A 22", 0x0A, true) is CodeSetRead.Failed)
    }

    @Test fun `only frames for the asked mode are decoded`() {
        val raw = "43 01 01 71\r4A 01 04 20"
        assertEquals(CodeSetRead.Read(listOf("P0420")), com.aicarcompanion.app.diagnostics.obd.Elm327ResponseParser.decodeCodeSet(raw, 0x0A, true))
        assertEquals(CodeSetRead.Read(listOf("P0171")), com.aicarcompanion.app.diagnostics.obd.Elm327ResponseParser.decodeCodeSet(raw, 0x03, true))
    }
}
