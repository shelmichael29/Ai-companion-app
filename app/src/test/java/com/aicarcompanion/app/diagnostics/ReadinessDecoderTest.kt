package com.aicarcompanion.app.diagnostics

import com.aicarcompanion.app.diagnostics.obd.CodeSetFailure
import com.aicarcompanion.app.diagnostics.obd.CodeSetRead
import com.aicarcompanion.app.diagnostics.obd.Elm327ResponseParser
import com.aicarcompanion.app.diagnostics.obd.IgnitionType
import com.aicarcompanion.app.diagnostics.obd.Monitor
import com.aicarcompanion.app.diagnostics.obd.MonitorState
import com.aicarcompanion.app.diagnostics.obd.ReadinessDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAE J1979 Mode 01 PID 01 / PID 41 byte vectors. Pure decoding, no adapter. */
class ReadinessDecoderTest {
    private fun msg(vararg b: Int) = b

    @Test fun `spark ignition with an incomplete EVAP monitor and the light on`() {
        // A=0x82: MIL on, 2 codes. B=0x07: spark, misfire/fuel/components supported and complete.
        // C=0x65: catalyst, EVAP, O2 sensor, O2 heater supported. D=0x04: EVAP not complete.
        val s = ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x82, 0x07, 0x65, 0x04))!!
        assertTrue(s.milOn)
        assertEquals(2, s.dtcCount)
        assertEquals(IgnitionType.SPARK, s.ignition)
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.MISFIRE])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.FUEL_SYSTEM])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.COMPONENTS])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.CATALYST])
        assertEquals(MonitorState.INCOMPLETE, s.monitors[Monitor.EVAP])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.OXYGEN_SENSOR])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.OXYGEN_SENSOR_HEATER])
        assertEquals(listOf(Monitor.EVAP), s.incompleteMonitors)
        assertFalse(Monitor.NMHC_CATALYST in s.monitors)
    }

    @Test fun `unsupported monitors are never reported as complete even when their incomplete bit is clear or set`() {
        // Nothing supported (C=0, B supports none); D all ones and zeros must not matter.
        for (d in listOf(0x00, 0xFF)) {
            val s = ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x00, 0x00, 0x00, d))!!
            assertTrue(s.monitors.values.all { it == MonitorState.NOT_SUPPORTED })
            assertEquals(0, s.completeCount)
            assertTrue(s.supportedMonitors.isEmpty())
        }
        // Continuous incomplete bits set while the monitor is unsupported stay unsupported.
        val s = ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x00, 0x70, 0x00, 0x00))!!
        assertEquals(MonitorState.NOT_SUPPORTED, s.monitors[Monitor.MISFIRE])
    }

    @Test fun `the light is off with zero codes and the count is masked from bit 7`() {
        val off = ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x00, 0x07, 0x00, 0x00))!!
        assertFalse(off.milOn)
        assertEquals(0, off.dtcCount)
        val on = ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0xFF, 0x07, 0x00, 0x00))!!
        assertTrue(on.milOn)
        assertEquals(127, on.dtcCount)
        // Light on with no stored count is possible and reported as is.
        assertTrue(ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x80, 0x07, 0x00, 0x00))!!.milOn)
    }

    @Test fun `compression ignition uses the diesel monitor set`() {
        // B=0x4F: compression (bit 3), all continuous supported, components incomplete (bit 6).
        // C=0xEB: NMHC, NOx/SCR, boost, exhaust gas, PM filter, EGR supported. D=0x02: NOx/SCR incomplete.
        val s = ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x01, 0x4F, 0xEB, 0x02))!!
        assertEquals(IgnitionType.COMPRESSION, s.ignition)
        assertFalse(s.milOn)
        assertEquals(MonitorState.INCOMPLETE, s.monitors[Monitor.COMPONENTS])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.MISFIRE])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.NMHC_CATALYST])
        assertEquals(MonitorState.INCOMPLETE, s.monitors[Monitor.NOX_AFTERTREATMENT])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.BOOST_PRESSURE])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.PM_FILTER])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.EGR_VVT])
        assertFalse(Monitor.CATALYST in s.monitors) // the gasoline-only monitors don't exist here
        assertFalse(Monitor.EVAP in s.monitors)
    }

    @Test fun `a fresh clear leaves every supported monitor incomplete`() {
        val s = ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x00, 0x77, 0xFF, 0xFF))!!
        assertEquals(0, s.completeCount)
        assertEquals(11, s.incompleteMonitors.size)
    }

    @Test fun `short or foreign messages decode to nothing`() {
        assertNull(ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x82, 0x07, 0x65)))
        assertNull(ReadinessDecoder.decodeStatus(msg(0x41, 0x05, 0x82, 0x07, 0x65, 0x04)))
        assertNull(ReadinessDecoder.decodeStatus(msg(0x43, 0x01, 0x82, 0x07, 0x65, 0x04)))
        assertNull(ReadinessDecoder.decodeStatus(emptyList()))
        assertNull(ReadinessDecoder.decodeDriveCycle(msg(0x41, 0x01, 0x00, 0x07, 0x00, 0x00)))
    }

    @Test fun `several ECUs combine conservatively`() {
        val engine = msg(0x41, 0x01, 0x81, 0x07, 0x65, 0x00) // all complete, light on, 1 code
        val other = msg(0x41, 0x01, 0x00, 0x07, 0x61, 0x01) // catalyst incomplete, no EVAP/O2 heater
        val s = ReadinessDecoder.decodeStatus(listOf(engine, other))!!
        assertTrue(s.milOn)
        assertEquals(1, s.dtcCount)
        assertEquals(MonitorState.INCOMPLETE, s.monitors[Monitor.CATALYST])
        assertEquals(MonitorState.COMPLETE, s.monitors[Monitor.EVAP]) // only one ECU supports it, and it is complete
    }

    @Test fun `the drive cycle answer decodes with the same layout`() {
        val c = ReadinessDecoder.decodeDriveCycle(msg(0x41, 0x41, 0x00, 0x07, 0x65, 0x65))!!
        assertEquals(IgnitionType.SPARK, c.ignition)
        assertEquals(MonitorState.INCOMPLETE, c.monitors[Monitor.CATALYST])
        assertEquals(MonitorState.NOT_SUPPORTED, c.monitors[Monitor.HEATED_CATALYST])
    }

    @Test fun `stored text round trips and drops what it does not know`() {
        val s = ReadinessDecoder.decodeStatus(msg(0x41, 0x01, 0x82, 0x07, 0x65, 0x04))!!
        assertEquals(s.monitors, ReadinessDecoder.decodeStored(ReadinessDecoder.encode(s.monitors)))
        assertEquals(mapOf(Monitor.EVAP to MonitorState.INCOMPLETE), ReadinessDecoder.decodeStored("EVAP:I,BOGUS:C,CATALYST:Z,junk"))
        assertTrue(ReadinessDecoder.decodeStored(null).isEmpty())
    }

    @Test fun `a real adapter line decodes through the response parser`() {
        val raw = "41 01 82 07 65 04"
        val messages = (Elm327ResponseParser.messages(raw) as Elm327ResponseParser.Result.Messages).messages
        assertTrue(ReadinessDecoder.decodeStatus(messages)!!.milOn)
    }

    // ---- Mode 07 / 0A classification: a failure is never an empty list ------------------------

    @Test fun `no answer is a failure not an empty list`() {
        assertEquals(CodeSetRead.Failed(CodeSetFailure.NO_ANSWER), Elm327ResponseParser.decodeCodeSet(null, 0x07, true))
        assertEquals(CodeSetRead.Failed(CodeSetFailure.NO_ANSWER), Elm327ResponseParser.decodeCodeSet(null, 0x0A, true))
    }

    @Test fun `an adapter question mark is unsupported and a bus error is a failure`() {
        assertEquals(CodeSetRead.Unsupported, Elm327ResponseParser.decodeCodeSet("?", 0x0A, true))
        assertEquals(CodeSetRead.Unsupported, Elm327ResponseParser.decodeCodeSet("?", 0x07, true))
        assertEquals(CodeSetRead.Failed(CodeSetFailure.ADAPTER_ERROR), Elm327ResponseParser.decodeCodeSet("CAN ERROR", 0x07, true))
        assertEquals(CodeSetRead.Failed(CodeSetFailure.ADAPTER_ERROR), Elm327ResponseParser.decodeCodeSet("UNABLE TO CONNECT", 0x0A, true))
    }

    @Test fun `NO DATA is unsupported for permanent codes and an empty read for pending codes`() {
        assertEquals(CodeSetRead.Unsupported, Elm327ResponseParser.decodeCodeSet("NO DATA", 0x0A, true))
        assertEquals(CodeSetRead.Read(emptyList()), Elm327ResponseParser.decodeCodeSet("NO DATA", 0x07, true))
    }

    @Test fun `a real answer is read including an empty one`() {
        assertEquals(CodeSetRead.Read(emptyList()), Elm327ResponseParser.decodeCodeSet("4A 00", 0x0A, true))
        assertEquals(CodeSetRead.Read(listOf("P0420")), Elm327ResponseParser.decodeCodeSet("4A 01 04 20", 0x0A, true))
        assertEquals(CodeSetRead.Read(listOf("P0455")), Elm327ResponseParser.decodeCodeSet("47 01 04 55", 0x07, true))
        // A stored-codes answer is not a permanent-codes answer.
        assertEquals(CodeSetRead.Failed(CodeSetFailure.UNEXPECTED), Elm327ResponseParser.decodeCodeSet("43 01 01 71", 0x0A, true))
    }
}
