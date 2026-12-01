package com.aicarcompanion.app.diagnostics.obd

import com.aicarcompanion.app.diagnostics.dtc.DtcDecoder

/**
 * One reading stored in a freeze frame. [value] null means it has no value; it is never shown as 0.
 * [requested] false means the request was never sent because an earlier answer was missing ("Not read"),
 * as opposed to asked and not reported by the car ("Not reported").
 */
data class FreezeFrameValue(val pid: ObdPid, val value: Double?, val requested: Boolean = true)

/**
 * The outcome of asking for the freeze frame (SAE J1979 Mode 02, frame 0).
 * [NoFrame], [Unsupported] and [Failed] never carry values, and none of them is ever shown as a zero reading.
 */
sealed interface FreezeFrameRead {
    /**
     * The car stored a frame for [dtc]. [values] holds only readings that were asked for because the frame lists them.
     * [valuesWithheld] is true when several ECUs answered: with headers off their answers can't be matched to the
     * ECU that stored the code, so no value is requested or shown ([values] is empty).
     */
    data class Frame(val dtc: String, val values: List<FreezeFrameValue>, val valuesWithheld: Boolean = false) : FreezeFrameRead
    /** The car answered that it holds no frame (PID 02 answered `00 00`). */
    data object NoFrame : FreezeFrameRead
    /** The car or adapter doesn't offer freeze frames (`7F 02 11/12`, "?" or NO DATA). */
    data object Unsupported : FreezeFrameRead
    data class Failed(val reason: CodeSetFailure) : FreezeFrameRead
}

/** Which of several answering ECUs reported the frame's code: its position among them, and how many answered. */
data class FrameSource(val index: Int, val count: Int)

/**
 * What the answer to `0202 00` (the code that stored the frame) says. A NO DATA or "?" answer is treated as
 * [Unsupported] (many ECUs stay silent when they hold no frame); it is never turned into a frame or a value.
 */
sealed interface FrameDtcAnswer {
    data class Stored(val dtc: String, val source: FrameSource) : FrameDtcAnswer
    data object NoFrame : FrameDtcAnswer
    data object Unsupported : FrameDtcAnswer
    data class Failed(val reason: CodeSetFailure) : FrameDtcAnswer
}

/**
 * Pure SAE J1979 Mode 02 decoder. No Android types, no I/O. A Mode 02 answer is `42 <PID> <frame> <data...>`;
 * only frame 0 is ever asked for. The adapter runs with headers off, so ECUs can't be told apart and the order
 * in which they answer isn't guaranteed. Values are therefore only requested and decoded when exactly one ECU
 * answered `0202 00`; when several did, [read] withholds every value ([FreezeFrameRead.Frame.valuesWithheld]).
 * The Mode 01 decoders in [ObdPid] are reused for the values.
 */
object FreezeFrameDecoder {
    const val DTC_PID = 0x02
    private const val RESPONSE = 0x42
    private const val FRAME = 0

    /** The request for [pid] in frame 0, e.g. `020C00`. Always inside [ReadOnlyCommandPolicy]. */
    fun command(pid: Int): String = "02%02X%02X".format(pid, FRAME)

    private sealed interface Answer {
        data class Frames(val messages: List<IntArray>) : Answer
        data object Unsupported : Answer
        data class Failed(val reason: CodeSetFailure) : Answer
    }

    private fun classify(raw: String?): Answer {
        if (raw == null) return Answer.Failed(CodeSetFailure.NO_ANSWER)
        return when (val r = Elm327ResponseParser.messages(raw)) {
            is Elm327ResponseParser.Result.Status -> when (val status = r.response) {
                ObdResponse.NoData -> Answer.Unsupported
                is ObdResponse.Error -> if (status.message.trim() == "?") Answer.Unsupported else Answer.Failed(CodeSetFailure.ADAPTER_ERROR)
                is ObdResponse.Data -> Answer.Failed(CodeSetFailure.UNEXPECTED)
            }
            is Elm327ResponseParser.Result.Messages -> when {
                r.messages.any { it.isNotEmpty() && it[0] == RESPONSE } -> Answer.Frames(r.messages)
                // 7F 02 11 (service not supported) or 7F 02 12 (sub-function not supported).
                r.messages.any { it.size >= 3 && it[0] == 0x7F && it[1] == 0x02 && (it[2] == 0x11 || it[2] == 0x12) } -> Answer.Unsupported
                else -> Answer.Failed(CodeSetFailure.UNEXPECTED)
            }
        }
    }

    /** Frame-0 answers for [pid] that carry at least [dataBytes] data bytes, in the order the ECUs answered. */
    private fun answersFor(messages: List<IntArray>, pid: Int, dataBytes: Int) =
        messages.filter { it.size >= 3 + dataBytes && it[0] == RESPONSE && it[1] == pid && it[2] == FRAME }

    private fun pick(candidates: List<IntArray>, source: FrameSource): IntArray? =
        if (candidates.size == source.count) candidates.getOrNull(source.index) else null

    /** Decodes the answer to `0202 00`: the code that stored the frame, none (`00 00`), or why it is unknown. */
    fun decodeDtc(raw: String?): FrameDtcAnswer = when (val a = classify(raw)) {
        is Answer.Unsupported -> FrameDtcAnswer.Unsupported
        is Answer.Failed -> FrameDtcAnswer.Failed(a.reason)
        is Answer.Frames -> {
            val candidates = answersFor(a.messages, DTC_PID, 2)
            when {
                candidates.isEmpty() -> FrameDtcAnswer.Failed(CodeSetFailure.UNEXPECTED)
                else -> {
                    val index = candidates.indexOfFirst { it[3] != 0 || it[4] != 0 }
                    val code = if (index < 0) null else DtcDecoder.decodePayload(intArrayOf(candidates[index][3], candidates[index][4])).firstOrNull()
                    if (code == null) FrameDtcAnswer.NoFrame else FrameDtcAnswer.Stored(code, FrameSource(index, candidates.size))
                }
            }
        }
    }

    /**
     * Decodes a "PIDs supported in the freeze frame" answer (`0200 00`, `0220 00`, `0240 00`) from the ECU
     * at [source]. Null when that ECU's answer is missing or unusable.
     */
    fun decodeSupported(raw: String?, base: Int, source: FrameSource): Set<Int>? {
        val a = classify(raw) as? Answer.Frames ?: return null
        val m = pick(answersFor(a.messages, base, 4), source) ?: return null
        val bits = (m[3].toLong() shl 24) or (m[4].toLong() shl 16) or (m[5].toLong() shl 8) or m[6].toLong()
        return (0 until 32).filter { bits and (1L shl (31 - it)) != 0L }.map { base + it + 1 }.toSet()
    }

    /** Decodes one catalog reading from the ECU at [source] with the Mode 01 formula; null when not reported. */
    fun decodeValue(raw: String?, pid: ObdPid, source: FrameSource): Double? {
        val a = classify(raw) as? Answer.Frames ?: return null
        val m = pick(answersFor(a.messages, pid.pid, pid.dataBytes), source) ?: return null
        return pid.decode(m.copyOfRange(3, 3 + pid.dataBytes))
    }

    /**
     * Reads the freeze frame through [send], which returns the adapter's cleaned answer or null when none came
     * in time. Asks `0202 00`, then `0200 00` (and `0220 00`, `0240 00` only when the previous bitmap signals
     * them and a catalog reading lives there), then one request per supported reading that [catalog] can decode.
     * Readings outside [catalog] are never requested. A missing answer ends the value requests; the rest are
     * marked as not requested ("Not read").
     */
    suspend fun read(send: suspend (String) -> String?, catalog: List<ObdPid> = ObdPid.freezeFrameCatalog): FreezeFrameRead {
        val stored = when (val answer = decodeDtc(send(command(DTC_PID)))) {
            FrameDtcAnswer.NoFrame -> return FreezeFrameRead.NoFrame
            FrameDtcAnswer.Unsupported -> return FreezeFrameRead.Unsupported
            is FrameDtcAnswer.Failed -> return FreezeFrameRead.Failed(answer.reason)
            is FrameDtcAnswer.Stored -> answer
        }
        // Several ECUs answered: their order can differ between requests, so a value could belong to another
        // module. Keep the code, ask for nothing else.
        if (stored.source.count > 1) return FreezeFrameRead.Frame(stored.dtc, emptyList(), valuesWithheld = true)
        val supported = mutableSetOf<Int>()
        var base = 0x00
        while (true) {
            val bitmap = decodeSupported(send(command(base)), base, stored.source) ?: break
            supported += bitmap
            val next = base + 0x20
            if (next !in bitmap || catalog.none { it.pid > next }) break
            base = next
        }
        val values = mutableListOf<FreezeFrameValue>()
        var answering = true
        for (pid in catalog.filter { it.pid in supported && it.pid != DTC_PID }.sortedBy { it.pid }) {
            val raw = if (answering) send(command(pid.pid)) else null
            if (raw == null) answering = false
            values += FreezeFrameValue(pid, decodeValue(raw, pid, stored.source), requested = raw != null)
        }
        return FreezeFrameRead.Frame(stored.dtc, values)
    }
}
