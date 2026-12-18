package com.aicarcompanion.app.testutil

import com.aicarcompanion.app.diagnostics.obd.ElmLink
import kotlinx.coroutines.delay
import java.io.IOException
import kotlin.math.roundToInt

/**
 * TEST-ONLY "replay car": an [ElmLink] that answers like a healthy ELM327 on CAN 11-bit/500k
 * (protocol 6) connected to the owner's 2011 BMW 528i F10 (N52B30), using numbers recorded on
 * 2026-11-27 (`replay/f10_528i_commute.csv`). Owner decision 2026-12-01: ENET recordings may be used
 * for testing only. Only recorded numbers live here, never ENET code. Removable by deleting
 * `app/src/test/resources/replay/`, this class and `F10ReplayTest`.
 *
 * - Supported PIDs (0100/0120/0140/0160) come ONLY from parameters present in the recording.
 * - A Mode 01 answer ENCODES the recorded value back into J1979 bytes (the inverse of the app's
 *   decoders), rounded to the encoding's resolution. The recording is stepped through in time by
 *   [clockMillis] (hold the latest recorded value; the last one is held after the end).
 * - Any Mode 01 PID not in the recording answers `NO DATA`.
 * - ASSUMPTION (the recording has no code data): Mode 03 / 07 / 0A answer "no codes".
 * - Mode 04 is NEVER answered: writing it throws [AssertionError] (and is kept in [written]).
 */
class ReplayElmAdapter(
    private val samples: Map<String, List<Sample>>,
    /** Virtual time source, e.g. `{ testScheduler.currentTime }`. */
    private val clockMillis: () -> Long,
    /** How long every answer takes, like a real adapter on the bus (virtual time). */
    private val answerDelayMillis: Long = 28,
    private val startAtMillis: Long = clockMillis(),
) : ElmLink {

    data class Sample(val atMillis: Long, val value: Double?, val text: String?)

    /** How one recorded parameter maps to one Mode 01 PID and its bytes (inverse of the app's decoder). */
    private class Encoding(val pid: Int, val parameter: String, val encode: (Double) -> IntArray)

    val written = mutableListOf<String>()
    var closed = false
    var mode04Written = false
        private set

    /** The Mode 01 PIDs the recording proves this car answers (the bitmap's marker bits 0x20/0x40 excluded). */
    val recordedPids: Set<Int> = (ENCODINGS.filter { it.parameter in samples }.map { it.pid } +
        listOfNotNull(FUEL_SYSTEM_PID.takeIf { FUEL_SYSTEM_PARAMETER in samples })).toSet()

    private val byPid = ENCODINGS.associateBy { it.pid }
    private var pending: String? = null
    private var searched = false

    /** The recorded value of [pid] at replay time [atMillis] (since start), or null if not in the recording. */
    fun recordedValue(pid: Int, atMillis: Long): Double? {
        val enc = byPid[pid] ?: return null
        val list = samples[enc.parameter] ?: return null
        return holdAt(list, atMillis)?.value
    }

    /** Milliseconds since the replay started. */
    fun replayTime(): Long = clockMillis() - startAtMillis

    private fun holdAt(list: List<Sample>, at: Long): Sample? =
        list.lastOrNull { it.atMillis <= at } ?: list.firstOrNull()

    override suspend fun write(text: String) {
        if (closed) throw IOException("closed")
        val cmd = text.trim().uppercase().filterNot { it.isWhitespace() }
        written += cmd
        if (cmd == "04") {
            mode04Written = true
            throw AssertionError("Mode 04 (clear codes) was written to the replay car; it is never answered.")
        }
        pending = answer(cmd)
    }

    override suspend fun readUntilPrompt(timeoutMillis: Long): String {
        if (answerDelayMillis > 0) delay(answerDelayMillis)
        val r = pending ?: throw IOException("nothing pending")
        pending = null
        return "$r\r\r>"
    }

    override fun close() { closed = true }

    private fun answer(cmd: String): String {
        val at = replayTime()
        return when {
            cmd == "ATZ" -> "\r\rELM327 v1.5"
            cmd == "ATE0" -> "ATE0\rOK"
            cmd in setOf("ATL0", "ATS0", "ATS1", "ATH0", "ATAT1", "ATAT2", "ATSP0", "ATSP6") -> "OK"
            cmd == "ATDPN" -> "A6"
            cmd == "ATRV" -> recordedValue(0x42, at)?.let { "%.1fV".format(it) } ?: "12.4V"
            cmd == "AT@1" -> "OBDII to RS232 Interpreter"
            cmd.startsWith("AT") -> "?"
            // ASSUMPTION: no code data in the recording, so a healthy car with no codes (CAN: count byte 00).
            cmd == "03" -> "43 00"
            cmd == "07" -> "47 00"
            cmd == "0A" -> "4A 00"
            cmd.length == 4 && cmd.startsWith("01") -> mode01(cmd.substring(2).toInt(16), at)
            else -> "NO DATA"
        }
    }

    private fun mode01(pid: Int, at: Long): String {
        if (pid % 0x20 == 0) return bitmap(pid)
        if (pid == FUEL_SYSTEM_PID) {
            // Fuel system status (text in the recording): A = system 1, B = system 2 (the recording shows both equal).
            val status = samples[FUEL_SYSTEM_PARAMETER]?.let { holdAt(it, at) }?.text?.let(FUEL_SYSTEM_STATUS::get) ?: return "NO DATA"
            return "41 03 %02X %02X".format(status, status)
        }
        val enc = byPid[pid] ?: return "NO DATA"
        val s = samples[enc.parameter]?.let { holdAt(it, at) } ?: return "NO DATA"
        val value = s.value ?: return "NO DATA"
        return "41 %02X %s".format(pid, enc.encode(value).joinToString(" ") { "%02X".format(it) })
    }

    /** 32-bit "supported PIDs" bitmap for the range starting after [base], from the recorded PIDs only. */
    private fun bitmap(base: Int): String {
        var bits = 0L
        for (i in 0 until 32) {
            val p = base + i + 1
            val supported = p in recordedPids || (p % 0x20 == 0 && recordedPids.any { it > p })
            if (supported) bits = bits or (1L shl (31 - i))
        }
        val first = if (searched) "" else "SEARCHING...\r".also { searched = true }
        return first + "41 %02X %02X %02X %02X %02X".format(base, (bits shr 24) and 0xFF, (bits shr 16) and 0xFF, (bits shr 8) and 0xFF, bits and 0xFF)
    }

    companion object {
        private fun b(v: Double, max: Int = 255) = v.roundToInt().coerceIn(0, max)
        private fun one(v: Int) = intArrayOf(v.coerceIn(0, 255))
        private fun two(v: Int) = v.coerceIn(0, 65535).let { intArrayOf(it shr 8, it and 0xFF) }
        private fun percent(v: Double) = one((v * 255 / 100).roundToInt())
        private fun temp(v: Double) = one(v.roundToInt() + 40)
        private fun trim(v: Double) = one((v * 128 / 100).roundToInt() + 128)

        private val ENCODINGS = listOf(
            Encoding(0x04, "Calculated load", ::percent),
            Encoding(0x06, "Short trim bank 1", ::trim),
            Encoding(0x07, "Long trim bank 1", ::trim),
            Encoding(0x08, "Short trim bank 2", ::trim),
            Encoding(0x09, "Long trim bank 2", ::trim),
            Encoding(0x05, "Coolant", ::temp),
            Encoding(0x0C, "Engine speed") { two((it * 4).roundToInt()) },
            Encoding(0x0D, "Vehicle speed") { one(b(it)) },
            Encoding(0x0E, "Ignition timing advance") { one((it * 2).roundToInt() + 128) },
            Encoding(0x0F, "Intake air", ::temp),
            Encoding(0x10, "Mass airflow") { two((it * 100).roundToInt()) },
            Encoding(0x11, "Throttle", ::percent),
            // B1S2 / B2S2 narrowband voltage = A/200 V; B = 0xFF (sensor not used for trim). Positions assume the
            // 2-bank layout (4 sensors per bank): 0x15 = bank 1 sensor 2, 0x19 = bank 2 sensor 2. The car's
            // layout PID 0x13 is not in the recording, so the app must NOT name these locations.
            Encoding(0x15, "Bank 1 sensor 2 conventional voltage") { intArrayOf(b(it * 200), 0xFF) },
            Encoding(0x19, "Bank 2 sensor 2 conventional voltage") { intArrayOf(b(it * 200), 0xFF) },
            Encoding(0x21, "Distance with MIL on") { two(it.roundToInt()) },
            Encoding(0x2E, "Commanded evaporative purge", ::percent),
            Encoding(0x2F, "Fuel level", ::percent),
            Encoding(0x30, "Warm-ups since codes cleared") { one(b(it)) },
            Encoding(0x31, "Distance since codes cleared") { two(it.roundToInt()) },
            Encoding(0x33, "Barometric pressure") { one(b(it)) },
            Encoding(0x3C, "Catalyst temperature bank 1 sensor 1") { two(((it + 40) * 10).roundToInt()) },
            Encoding(0x3D, "Catalyst temperature bank 2 sensor 1") { two(((it + 40) * 10).roundToInt()) },
            Encoding(0x42, "Control module voltage") { two((it * 1000).roundToInt()) },
            Encoding(0x43, "Absolute load", { two((it * 255 / 100).roundToInt()) }),
            Encoding(0x44, "Commanded equivalence ratio") { two((it * 32768).roundToInt()) },
            Encoding(0x45, "Relative throttle position", ::percent),
            Encoding(0x46, "Ambient air temperature", ::temp),
            Encoding(0x47, "Absolute throttle position B", ::percent),
            Encoding(0x49, "Accelerator pedal D", ::percent),
            Encoding(0x4A, "Accelerator pedal E", ::percent),
        )

        private const val FUEL_SYSTEM_PID = 0x03
        private const val FUEL_SYSTEM_PARAMETER = "Fuel control"

        /** Fuel system status text -> J1979 PID 0x03 byte; texts as written by the recorder. */
        private val FUEL_SYSTEM_STATUS = mapOf(
            "Closed loop: normal oxygen-sensor feedback" to 0x02,
            "Open loop: operating conditions (e.g. power enrichment, deceleration fuel cut)" to 0x04,
        )

        /** Loads the recording from the test classpath (e.g. `/replay/f10_528i_commute.csv`). */
        fun fromResource(path: String, clockMillis: () -> Long, answerDelayMillis: Long = 28): ReplayElmAdapter =
            ReplayElmAdapter(load(path), clockMillis, answerDelayMillis)

        fun load(path: String): Map<String, List<Sample>> {
            val stream = requireNotNull(ReplayElmAdapter::class.java.getResourceAsStream(path)) { "missing test resource $path" }
            val out = LinkedHashMap<String, MutableList<Sample>>()
            stream.bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith("#") }.drop(1).forEach { line ->
                    val f = splitCsv(line) // elapsed_ms, parameter, unit, value, validity, response_ms
                    if (f[4] != "valid") return@forEach
                    out.getOrPut(f[1]) { mutableListOf() } += Sample(f[0].toLong(), f[3].toDoubleOrNull(), f[3])
                }
            }
            return out
        }

        private fun splitCsv(line: String): List<String> {
            val fields = mutableListOf<String>()
            val cur = StringBuilder()
            var quoted = false
            for (c in line) when {
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { fields += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
            return fields + cur.toString()
        }
    }
}
