@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.aicarcompanion.app.diagnostics

import com.aicarcompanion.app.assistant.conversation.CodeReadResult
import com.aicarcompanion.app.data.memory.InMemoryHistoryRepository
import com.aicarcompanion.app.diagnostics.obd.AdapterDevice
import com.aicarcompanion.app.diagnostics.obd.AdapterRadio
import com.aicarcompanion.app.diagnostics.obd.ClearCodesTokenResult
import com.aicarcompanion.app.diagnostics.obd.ObdManager
import com.aicarcompanion.app.diagnostics.obd.ReadOnlyCommandPolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The freeze frame is read with the code read, saved for that read only, and never touches the Clear-codes gate. */
class FreezeFrameReadTest {
    private val device = AdapterDevice("OBDII", "00:1D:A5:00:00:01", AdapterRadio.CLASSIC)
    private val history = InMemoryHistoryRepository()
    private val vehicle = "bmw"
    private var clock = Instant.parse("2026-11-30T12:00:00Z")

    private fun TestScope.manager(adapter: FakeElmAdapter) = ObdManager(
        backgroundScope, { adapter }, history, now = { clock }, reconnectDelaysOverride = listOf(1_000), clearCodesAllowed = { true },
    )

    private val frame = mapOf(
        "020200" to "42 02 00 01 71", "020000" to "42 00 00 18 18 00 00",
        "020400" to "42 04 00 33", "020500" to "42 05 00 5A", "020C00" to "42 0C 00 0C 80", "020D00" to "42 0D 00 3C",
    )

    private fun engineOff(extra: Map<String, String> = emptyMap()) = FakeElmAdapter(mapOf("010C" to "41 0C 00 00", "04" to "44") + frame + extra)

    private suspend fun TestScope.connectAndRead(adapter: FakeElmAdapter): ObdManager {
        val m = manager(adapter)
        m.connect(device); runCurrent()
        assertTrue(m.readTroubleCodes(vehicle) is CodeReadResult.Read)
        return m
    }

    @Test fun `the frame is read after the codes and saved for that code read`() = runTest {
        val adapter = engineOff()
        connectAndRead(adapter)
        val saved = history.latestFreezeFrame(vehicle).first()!!
        assertEquals(history.latestTroubleCodeRead(vehicle).first()!!.sessionId, saved.sessionId)
        assertEquals("P0171", saved.dtc)
        assertEquals(listOf(0x04, 0x05, 0x0C, 0x0D), saved.readings.map { it.pid })
        assertEquals(800.0, saved.readings.first { it.pid == 0x0C }.value!!, 0.0)
        assertTrue(adapter.written.indexOf("020200") > adapter.written.indexOf("0101"))
    }

    @Test fun `every command sent passes the read-only policy and no write is sent`() = runTest {
        val adapter = engineOff()
        connectAndRead(adapter)
        adapter.written.forEach { assertTrue(it, ReadOnlyCommandPolicy.isAllowed(it)) }
        assertFalse("04" in adapter.written)
        assertEquals(6, adapter.written.count { it.startsWith("02") })
    }

    @Test fun `no frame saves nothing and a car without freeze frames saves nothing`() = runTest {
        connectAndRead(engineOff(mapOf("020200" to "42 02 00 00 00")))
        assertNull(history.latestFreezeFrame(vehicle).first())
        connectAndRead(engineOff(mapOf("020200" to "7F 02 12")))
        assertNull(history.latestFreezeFrame(vehicle).first())
    }

    @Test fun `with no codes nothing is requested`() = runTest {
        val adapter = engineOff(mapOf("03" to "43 00"))
        connectAndRead(adapter)
        assertTrue(adapter.written.none { it.startsWith("02") })
    }

    @Test fun `a frame from an older read is not the frame of a newer read`() = runTest {
        val first = engineOff()
        val m = connectAndRead(first)
        val oldSession = history.latestTroubleCodeRead(vehicle).first()!!.sessionId
        first.responses["020200"] = "42 02 00 00 00" // the car now holds no frame
        clock = clock.plusSeconds(60)
        assertTrue(m.readTroubleCodes(vehicle) is CodeReadResult.Read)
        val newSession = history.latestTroubleCodeRead(vehicle).first()!!.sessionId
        assertTrue(oldSession != newSession)
        assertEquals(oldSession, history.latestFreezeFrame(vehicle).first()!!.sessionId) // kept, but tagged with the old read
    }

    @Test fun `a freeze frame failure leaves the clear token behaviour unchanged`() = runTest {
        val adapter = engineOff()
        adapter.timeouts["020200"] = 10
        val m = connectAndRead(adapter)
        assertNull(history.latestFreezeFrame(vehicle).first())
        assertNotNull(m.codeReadSession.value)
        assertTrue(m.issueClearCodesToken(vehicle) is ClearCodesTokenResult.Issued)
        assertFalse("04" in adapter.written)
    }

    @Test fun `a freeze frame read in the middle that times out does not drop the read session`() = runTest {
        val adapter = engineOff()
        adapter.timeouts["020C00"] = 10
        val m = connectAndRead(adapter)
        assertEquals(history.latestTroubleCodeRead(vehicle).first()!!.sessionId, m.codeReadSession.value!!.sessionId)
        assertTrue(history.latestFreezeFrame(vehicle).first()!!.readings.all { it.value == null || it.pid != 0x0C })
    }
}
