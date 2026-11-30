@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.aicarcompanion.app.diagnostics

import com.aicarcompanion.app.diagnostics.obd.CodeSetFailure
import com.aicarcompanion.app.diagnostics.obd.FrameDtcAnswer
import com.aicarcompanion.app.diagnostics.obd.FrameSource
import com.aicarcompanion.app.diagnostics.obd.FreezeFrameDecoder
import com.aicarcompanion.app.diagnostics.obd.FreezeFrameRead
import com.aicarcompanion.app.diagnostics.obd.ObdPid
import com.aicarcompanion.app.diagnostics.obd.ReadOnlyCommandPolicy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAE J1979 Mode 02 frame 0, pure parsing and the request sequence. No adapter, no vehicle. */
class FreezeFrameDecoderTest {
    private val one = FrameSource(0, 1)

    private fun script(answers: Map<String, String?>, sent: MutableList<String> = mutableListOf()): suspend (String) -> String? = { c ->
        sent += c
        if (c in answers) answers[c] else "?"
    }

    // 0200: PIDs 04, 05, 0C, 0D supported in the frame (0x18 and 0x18) and 20 not signalled.
    private val bitmap = "42 00 00 18 18 00 00"

    @Test fun `a frame names the code that stored it`() {
        assertEquals(FrameDtcAnswer.Stored("P0171", FrameSource(0, 1)), FreezeFrameDecoder.decodeDtc("42 02 00 01 71"))
    }

    @Test fun `00 00 means no frame and is never a code`() {
        assertEquals(FrameDtcAnswer.NoFrame, FreezeFrameDecoder.decodeDtc("42 02 00 00 00"))
    }

    @Test fun `negative answers 11 and 12 and a question mark are unsupported`() {
        assertEquals(FrameDtcAnswer.Unsupported, FreezeFrameDecoder.decodeDtc("7F 02 11"))
        assertEquals(FrameDtcAnswer.Unsupported, FreezeFrameDecoder.decodeDtc("7F 02 12"))
        assertEquals(FrameDtcAnswer.Unsupported, FreezeFrameDecoder.decodeDtc("?"))
    }

    @Test fun `timeouts and other failures are failed and never a frame`() {
        assertEquals(FrameDtcAnswer.Failed(CodeSetFailure.NO_ANSWER), FreezeFrameDecoder.decodeDtc(null))
        assertEquals(FrameDtcAnswer.Failed(CodeSetFailure.ADAPTER_ERROR), FreezeFrameDecoder.decodeDtc("CAN ERROR"))
        assertEquals(FrameDtcAnswer.Failed(CodeSetFailure.UNEXPECTED), FreezeFrameDecoder.decodeDtc("7F 02 22"))
        assertEquals(FrameDtcAnswer.Failed(CodeSetFailure.UNEXPECTED), FreezeFrameDecoder.decodeDtc("41 02 00 01 71"))
    }

    @Test fun `multi ECU keeps the ECU that reports the frame code`() {
        val answer = FreezeFrameDecoder.decodeDtc("42 02 00 00 00\r42 02 00 04 20")
        assertEquals(FrameDtcAnswer.Stored("P0420", FrameSource(1, 2)), answer)
        // Values come from the same ECU (second answer), not the first.
        val raw = "42 0C 00 00 00\r42 0C 00 0C 80"
        assertEquals(800.0, FreezeFrameDecoder.decodeValue(raw, ObdPid.ENGINE_RPM, FrameSource(1, 2))!!, 0.0)
        assertEquals(0.0, FreezeFrameDecoder.decodeValue(raw, ObdPid.ENGINE_RPM, FrameSource(0, 2))!!, 0.0)
    }

    @Test fun `when the number of answering ECUs differs the value is not reported`() {
        assertNull(FreezeFrameDecoder.decodeValue("42 0C 00 0C 80", ObdPid.ENGINE_RPM, FrameSource(1, 2)))
    }

    @Test fun `values use the Mode 01 decoders with the 42 header`() {
        assertEquals(50.0, FreezeFrameDecoder.decodeValue("42 05 00 5A", ObdPid.COOLANT_TEMP, one)!!, 0.0)
        assertNull("a 41 answer is not a freeze frame", FreezeFrameDecoder.decodeValue("41 05 5A", ObdPid.COOLANT_TEMP, one))
        assertNull("frame 1 is not frame 0", FreezeFrameDecoder.decodeValue("42 05 01 5A", ObdPid.COOLANT_TEMP, one))
        assertNull("too short", FreezeFrameDecoder.decodeValue("42 0C 00 0C", ObdPid.ENGINE_RPM, one))
    }

    @Test fun `supported bitmap lists the PIDs`() {
        assertEquals(setOf(0x04, 0x05, 0x0C, 0x0D), FreezeFrameDecoder.decodeSupported(bitmap, 0x00, one))
        assertNull(FreezeFrameDecoder.decodeSupported("NO DATA", 0x00, one))
    }

    @Test fun `a full read asks only for supported catalog PIDs`() = runTest {
        val sent = mutableListOf<String>()
        val r = FreezeFrameDecoder.read(
            script(mapOf("020200" to "42 02 00 01 71", "020000" to bitmap, "020400" to "42 04 00 33", "020500" to "42 05 00 5A", "020C00" to "42 0C 00 0C 80", "020D00" to "42 0D 00 3C"), sent),
        ) as FreezeFrameRead.Frame
        assertEquals("P0171", r.dtc)
        assertEquals(listOf("020200", "020000", "020400", "020500", "020C00", "020D00"), sent)
        assertEquals(listOf(20.0, 50.0, 800.0, 60.0), r.values.map { it.value!!.let { v -> if (it.pid == ObdPid.ENGINE_LOAD) Math.round(v).toDouble() else v } })
    }

    @Test fun `a supported PID that is not in the catalog is never requested`() = runTest {
        val sent = mutableListOf<String>()
        // 0x0E (ignition timing) is signalled by the car but has no decoder in the catalog.
        val bits = "42 00 00 04 04 00 00" // 0x0E? bit positions: byte2 0x04 -> PID 0x06; byte3 0x04 -> PID 0x0E
        FreezeFrameDecoder.read(script(mapOf("020200" to "42 02 00 01 71", "020000" to bits, "020600" to "42 06 00 80"), sent))
        assertTrue("020E00" !in sent)
        assertTrue("020600" in sent)
    }

    @Test fun `the 20 and 40 bitmaps are asked only when signalled and needed`() = runTest {
        val noChain = mutableListOf<String>()
        FreezeFrameDecoder.read(script(mapOf("020200" to "42 02 00 01 71", "020000" to "42 00 00 18 18 00 00"), noChain))
        assertTrue("020020" !in noChain && "022000" !in noChain)
        val chain = mutableListOf<String>()
        FreezeFrameDecoder.read(
            script(mapOf("020200" to "42 02 00 01 71", "020000" to "42 00 00 00 00 00 01", "022000" to "42 20 00 00 00 00 01", "024000" to "42 40 00 40 00 00 00", "024200" to "42 42 00 37 14"), chain),
        )
        assertEquals(listOf("020200", "020000", "022000", "024000", "024200"), chain.take(5))
    }

    @Test fun `a PID the car lists but does not answer is not reported and never zero`() = runTest {
        val r = FreezeFrameDecoder.read(
            script(mapOf("020200" to "42 02 00 01 71", "020000" to bitmap, "020400" to "NO DATA", "020500" to "42 05 00 5A", "020C00" to "42 0C 00 0C 80", "020D00" to "42 0D 00 3C")),
        ) as FreezeFrameRead.Frame
        assertNull(r.values.first { it.pid == ObdPid.ENGINE_LOAD }.value)
        assertEquals(50.0, r.values.first { it.pid == ObdPid.COOLANT_TEMP }.value!!, 0.0)
    }

    @Test fun `no frame stops after one request`() = runTest {
        val sent = mutableListOf<String>()
        assertEquals(FreezeFrameRead.NoFrame, FreezeFrameDecoder.read(script(mapOf("020200" to "42 02 00 00 00"), sent)))
        assertEquals(listOf("020200"), sent)
    }

    @Test fun `unsupported and failed reads carry no values`() = runTest {
        assertEquals(FreezeFrameRead.Unsupported, FreezeFrameDecoder.read(script(mapOf("020200" to "7F 02 12"))))
        assertEquals(FreezeFrameRead.Failed(CodeSetFailure.NO_ANSWER), FreezeFrameDecoder.read(script(mapOf("020200" to null))))
    }

    @Test fun `a timeout in the middle stops asking and lists the rest as not reported`() = runTest {
        val sent = mutableListOf<String>()
        val r = FreezeFrameDecoder.read(script(mapOf("020200" to "42 02 00 01 71", "020000" to bitmap, "020400" to null), sent)) as FreezeFrameRead.Frame
        assertEquals(listOf("020200", "020000", "020400"), sent)
        assertTrue(r.values.all { it.value == null })
        assertEquals(4, r.values.size)
    }

    @Test fun `every command the reader can build passes the read-only policy and none is a write`() {
        val all = listOf(0x02) + (0x00..0xFF).toList()
        for (pid in all) {
            val c = FreezeFrameDecoder.command(pid)
            assertTrue(c, ReadOnlyCommandPolicy.isAllowed(c))
            assertTrue(c, c.startsWith("02"))
        }
    }

    // ---- Several ECUs: values are withheld, never matched by position -----------------------------

    private val twoEcus = "42 02 00 00 00\r42 02 00 04 20"

    @Test fun `when two ECUs answer 0202 no value is requested and none is shown`() = runTest {
        val sent = mutableListOf<String>()
        val r = FreezeFrameDecoder.read(
            script(mapOf("020200" to twoEcus, "020000" to bitmap, "020C00" to "42 0C 00 00 00\r42 0C 00 0C 80"), sent),
        ) as FreezeFrameRead.Frame
        assertEquals("P0420", r.dtc)
        assertTrue(r.valuesWithheld)
        assertTrue(r.values.isEmpty())
        assertEquals(listOf("020200"), sent) // not even the supported bitmap, and never 020C00
    }

    @Test fun `the order the ECUs answer a value request cannot change what is shown`() = runTest {
        for (order in listOf("42 0C 00 00 00\r42 0C 00 0C 80", "42 0C 00 0C 80\r42 0C 00 00 00")) {
            val sent = mutableListOf<String>()
            val r = FreezeFrameDecoder.read(script(mapOf("020200" to twoEcus, "020000" to bitmap, "020C00" to order), sent)) as FreezeFrameRead.Frame
            assertTrue(r.valuesWithheld)
            assertTrue("no 800 and no 0 rpm", r.values.none { it.value != null })
            assertTrue("020C00" !in sent)
        }
    }

    @Test fun `a single ECU still reads its values and is not withheld`() = runTest {
        val r = FreezeFrameDecoder.read(
            script(mapOf("020200" to "42 02 00 04 20", "020000" to bitmap, "020400" to "42 04 00 33", "020500" to "42 05 00 5A", "020C00" to "42 0C 00 0C 80", "020D00" to "42 0D 00 3C")),
        ) as FreezeFrameRead.Frame
        assertTrue(!r.valuesWithheld)
        assertEquals(800.0, r.values.first { it.pid == ObdPid.ENGINE_RPM }.value!!, 0.0)
    }

    @Test fun `readings never asked for after a missing answer are marked not requested`() = runTest {
        val r = FreezeFrameDecoder.read(script(mapOf("020200" to "42 02 00 01 71", "020000" to bitmap, "020400" to "42 04 00 33", "020500" to null))) as FreezeFrameRead.Frame
        assertEquals(listOf(true, false, false, false), r.values.map { it.requested })
        assertTrue(r.values.drop(1).all { it.value == null })
    }
}
