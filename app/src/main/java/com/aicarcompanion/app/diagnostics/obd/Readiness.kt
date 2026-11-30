package com.aicarcompanion.app.diagnostics.obd

/** Spark ignition (gasoline) or compression ignition (diesel); decides what the monitor bits mean. */
enum class IgnitionType { SPARK, COMPRESSION }

/** What one emissions monitor reports. [NOT_SUPPORTED] is never the same as [COMPLETE]. */
enum class MonitorState { NOT_SUPPORTED, INCOMPLETE, COMPLETE }

/** The monitors defined by SAE J1979 for Mode 01 PID 01 and PID 41. */
enum class Monitor(val label: String) {
    MISFIRE("Misfire"),
    FUEL_SYSTEM("Fuel system"),
    COMPONENTS("Components"),
    CATALYST("Catalyst"),
    HEATED_CATALYST("Heated catalyst"),
    EVAP("Evaporative system"),
    SECONDARY_AIR("Secondary air"),
    AC_REFRIGERANT("A/C refrigerant"),
    OXYGEN_SENSOR("Oxygen sensor"),
    OXYGEN_SENSOR_HEATER("Oxygen sensor heater"),
    EGR_VVT("EGR / VVT"),
    NMHC_CATALYST("NMHC catalyst"),
    NOX_AFTERTREATMENT("NOx / SCR aftertreatment"),
    BOOST_PRESSURE("Boost pressure"),
    EXHAUST_GAS_SENSOR("Exhaust gas sensor"),
    PM_FILTER("Particulate filter"),
}

/**
 * A decoded Mode 01 PID 01 answer. Nothing is inferred: every field comes from the four data
 * bytes. [monitors] holds exactly the monitors that exist for [ignition], in J1979 order.
 */
data class ReadinessStatus(
    val milOn: Boolean,
    val dtcCount: Int,
    val ignition: IgnitionType,
    val monitors: Map<Monitor, MonitorState>,
) {
    val supportedMonitors: List<Monitor> get() = monitors.filterValues { it != MonitorState.NOT_SUPPORTED }.keys.toList()
    val incompleteMonitors: List<Monitor> get() = monitors.filterValues { it == MonitorState.INCOMPLETE }.keys.toList()
    val completeCount: Int get() = monitors.values.count { it == MonitorState.COMPLETE }
}

/**
 * Monitor status since the last code clear (PID 01) and for the current drive cycle (PID 41).
 * For PID 41 [MonitorState.NOT_SUPPORTED] means "not enabled this drive cycle".
 */
data class MonitorSet(val ignition: IgnitionType, val monitors: Map<Monitor, MonitorState>)

/**
 * Pure SAE J1979 decoder for Mode 01 PID 01 (monitor status since DTCs cleared) and PID 41
 * (monitor status this drive cycle). No Android types, no I/O.
 *
 * Layout of the four data bytes A B C D (after `41 01`):
 * - A: bit 7 = MIL on, bits 0-6 = number of confirmed emissions-related DTCs.
 * - B: bit 3 = 0 spark / 1 compression ignition; bits 0-2 = misfire, fuel system, components
 *   supported; bits 4-6 = the same three NOT complete (1 = incomplete).
 * - C: bit set = non-continuous monitor supported. D: bit set = that monitor NOT complete.
 *   Spark: 0 catalyst, 1 heated catalyst, 2 EVAP, 3 secondary air, 4 A/C refrigerant, 5 O2 sensor,
 *   6 O2 sensor heater, 7 EGR/VVT. Compression: 0 NMHC catalyst, 1 NOx/SCR, 3 boost pressure,
 *   5 exhaust gas sensor, 6 PM filter, 7 EGR/VVT (bits 2 and 4 are reserved).
 */
object ReadinessDecoder {
    private val SPARK_BITS = listOf(
        0 to Monitor.CATALYST, 1 to Monitor.HEATED_CATALYST, 2 to Monitor.EVAP, 3 to Monitor.SECONDARY_AIR,
        4 to Monitor.AC_REFRIGERANT, 5 to Monitor.OXYGEN_SENSOR, 6 to Monitor.OXYGEN_SENSOR_HEATER, 7 to Monitor.EGR_VVT,
    )
    private val COMPRESSION_BITS = listOf(
        0 to Monitor.NMHC_CATALYST, 1 to Monitor.NOX_AFTERTREATMENT, 3 to Monitor.BOOST_PRESSURE,
        5 to Monitor.EXHAUST_GAS_SENSOR, 6 to Monitor.PM_FILTER, 7 to Monitor.EGR_VVT,
    )
    private val CONTINUOUS = listOf(0 to Monitor.MISFIRE, 1 to Monitor.FUEL_SYSTEM, 2 to Monitor.COMPONENTS)

    /** Decodes one message `41 01 A B C D`; null if it is not a complete PID 01 answer. */
    fun decodeStatus(message: IntArray): ReadinessStatus? {
        if (message.size < 6 || message[0] != 0x41 || message[1] != 0x01) return null
        val a = message[2]
        val set = decodeMonitors(message[3], message[4], message[5])
        return ReadinessStatus(a and 0x80 != 0, a and 0x7F, set.ignition, set.monitors)
    }

    /** Decodes one message `41 41 A B C D` (this drive cycle); null if it is not a complete PID 41 answer. */
    fun decodeDriveCycle(message: IntArray): MonitorSet? {
        if (message.size < 6 || message[0] != 0x41 || message[1] != 0x41) return null
        return decodeMonitors(message[3], message[4], message[5])
    }

    private fun decodeMonitors(b: Int, c: Int, d: Int): MonitorSet {
        val ignition = if (b and 0x08 != 0) IgnitionType.COMPRESSION else IgnitionType.SPARK
        val monitors = linkedMapOf<Monitor, MonitorState>()
        for ((bit, monitor) in CONTINUOUS) monitors[monitor] = state(b and (1 shl bit) != 0, b and (1 shl (bit + 4)) != 0)
        val bits = if (ignition == IgnitionType.SPARK) SPARK_BITS else COMPRESSION_BITS
        for ((bit, monitor) in bits) monitors[monitor] = state(c and (1 shl bit) != 0, d and (1 shl bit) != 0)
        return MonitorSet(ignition, monitors)
    }

    private fun state(supported: Boolean, incomplete: Boolean) = when {
        !supported -> MonitorState.NOT_SUPPORTED
        incomplete -> MonitorState.INCOMPLETE
        else -> MonitorState.COMPLETE
    }

    /**
     * Combines the answers of several ECUs conservatively: the light is on if any ECU says so, counts
     * add up, a monitor is supported if any ECU supports it, and complete only if every ECU that
     * supports it reports it complete. Null when [messages] holds no PID 01 answer.
     */
    fun decodeStatus(messages: List<IntArray>): ReadinessStatus? {
        val all = messages.mapNotNull { decodeStatus(it) }
        if (all.isEmpty()) return null
        val first = all.first()
        // An ECU whose ignition type differs from the first answer (a mixed-fuel oddity) is left out of
        // the monitor merge, because its bits mean different monitors; the light and count still include it.
        val same = all.filter { it.ignition == first.ignition }
        return ReadinessStatus(
            milOn = all.any { it.milOn },
            dtcCount = all.sumOf { it.dtcCount },
            ignition = first.ignition,
            monitors = merge(same.map { it.monitors }),
        )
    }

    /** Same conservative merge for PID 41. */
    fun decodeDriveCycle(messages: List<IntArray>): MonitorSet? {
        val all = messages.mapNotNull { decodeDriveCycle(it) }
        if (all.isEmpty()) return null
        val first = all.first()
        return MonitorSet(first.ignition, merge(all.filter { it.ignition == first.ignition }.map { it.monitors }))
    }

    private fun merge(maps: List<Map<Monitor, MonitorState>>): Map<Monitor, MonitorState> {
        val result = linkedMapOf<Monitor, MonitorState>()
        for (monitor in maps.first().keys) {
            val states = maps.mapNotNull { it[monitor] }.filter { it != MonitorState.NOT_SUPPORTED }
            result[monitor] = when {
                states.isEmpty() -> MonitorState.NOT_SUPPORTED
                states.any { it == MonitorState.INCOMPLETE } -> MonitorState.INCOMPLETE
                else -> MonitorState.COMPLETE
            }
        }
        return result
    }

    /** Stable text form for storage: `MISFIRE:C,EVAP:I,CATALYST:N`. */
    fun encode(monitors: Map<Monitor, MonitorState>): String =
        monitors.entries.joinToString(",") { (m, s) -> "${m.name}:${s.name.first()}" }

    /** Inverse of [encode]; unknown entries are dropped rather than guessed. */
    fun decodeStored(text: String?): Map<Monitor, MonitorState> {
        if (text.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<Monitor, MonitorState>()
        for (part in text.split(',')) {
            val (name, code) = part.split(':').takeIf { it.size == 2 } ?: continue
            val monitor = Monitor.entries.firstOrNull { it.name == name } ?: continue
            val state = MonitorState.entries.firstOrNull { it.name.first().toString() == code } ?: continue
            result[monitor] = state
        }
        return result
    }
}
