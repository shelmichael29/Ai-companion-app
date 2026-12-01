package com.aicarcompanion.app.diagnostics.obd

import com.aicarcompanion.app.domain.livedata.CalculatedSensorIds
import com.aicarcompanion.app.domain.livedata.PidSample

/**
 * Sensors worked out from other sensors (ids in [CalculatedSensorIds]). No command is ever sent for
 * a calculated sensor; it can only be as available as its inputs, and it is never invented.
 */
object CalculatedSensors {
    /** Stoichiometric air-fuel ratio of gasoline. Other fuels (diesel, flex-fuel, ...) have no AFR here. */
    const val STOICH_GASOLINE = 14.7

    private val WIDEBAND_RATIO_PIDS: List<Int> = (0x24..0x2B).toList() + (0x34..0x3B).toList()
    private const val COMMANDED_RATIO_PID = 0x44

    /** The real PIDs [id] is calculated from; the poller reads them even when no screen shows them. */
    fun inputsOf(id: Int): List<Int> = when (id) {
        CalculatedSensorIds.AFR_MEASURED -> WIDEBAND_RATIO_PIDS
        CalculatedSensorIds.AFR_COMMANDED -> listOf(COMMANDED_RATIO_PID)
        else -> emptyList()
    }

    /**
     * The value of calculated sensor [id] from the latest [samples], as a poll result.
     * Unsupported when the fuel is not known to be gasoline or every input is unsupported.
     * Uses the first input the car reports; never mixes in another one.
     */
    fun compute(id: Int, samples: Map<Int, PidSample>, gasoline: Boolean): PollRead {
        val inputs = inputsOf(id)
        if (inputs.isEmpty() || !gasoline) return PollRead.Unsupported
        val first = inputs.firstOrNull { samples[it] != PidSample.Unsupported } ?: return PollRead.Unsupported
        return when (val s = samples[first]) {
            is PidSample.Ok -> PollRead.Value(s.value * STOICH_GASOLINE)
            else -> PollRead.NoAnswer
        }
    }
}
