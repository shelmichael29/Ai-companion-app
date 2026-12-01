package com.aicarcompanion.app.domain.livedata

/**
 * Which oxygen sensors the engine computer says are fitted, read from Mode 01 PID 0x13 (two banks of
 * up to four sensors) or 0x1D (four banks of up to two). [source] is that PID, [present] its bitmask.
 */
data class O2Layout(val source: Int, val present: Int)

/**
 * Names for the O2 sensor PIDs (0x14-0x1B, 0x24-0x2B, 0x34-0x3B). The n-th PID of each run is the
 * n-th sensor position of the layout. A location is only named when the car reported a layout and
 * that position is marked as fitted; otherwise the generic "O2 sensor n" stays. Never guessed.
 */
object O2SensorLocations {
    const val LAYOUT_TWO_BANKS = 0x13
    const val LAYOUT_FOUR_BANKS = 0x1D

    /** Which layout PID to read: 0x1D when the car supports it, else 0x13 when supported, else none. */
    fun layoutSource(supported: Set<Int>): Int? = when {
        LAYOUT_FOUR_BANKS in supported -> LAYOUT_FOUR_BANKS
        LAYOUT_TWO_BANKS in supported -> LAYOUT_TWO_BANKS
        else -> null
    }

    /** 0-7 for an O2 sensor PID, or null when [pid] is not one. */
    fun positionOf(pid: Int): Int? = when (pid) {
        in 0x14..0x1B -> pid - 0x14
        in 0x24..0x2B -> pid - 0x24
        in 0x34..0x3B -> pid - 0x34
        else -> null
    }

    /** "Bank 1 sensor 2", or null when the location is not known for certain. */
    fun locationOf(pid: Int, layout: O2Layout?): String? {
        val position = positionOf(pid) ?: return null
        layout ?: return null
        if (layout.present and (1 shl position) == 0) return null
        val perBank = when (layout.source) {
            LAYOUT_TWO_BANKS -> 4
            LAYOUT_FOUR_BANKS -> 2
            else -> return null
        }
        return "Bank ${position / perBank + 1} sensor ${position % perBank + 1}"
    }

    /** The catalog label with "O2 sensor n" replaced by the location when known, else unchanged. */
    fun labelFor(sensor: LiveSensor, layout: O2Layout?): String {
        val position = positionOf(sensor.pid) ?: return sensor.label
        val generic = "O2 sensor ${position + 1}"
        val location = locationOf(sensor.pid, layout) ?: return sensor.label
        return sensor.label.replaceFirst(generic, "O2 sensor ${location.replaceFirstChar { it.lowercase() }}")
    }
}
