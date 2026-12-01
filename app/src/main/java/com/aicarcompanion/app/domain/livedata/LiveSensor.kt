package com.aicarcompanion.app.domain.livedata

import com.aicarcompanion.app.diagnostics.obd.ObdPid
import java.time.Duration
import java.time.Instant

/**
 * One standard OBD-II Mode 01 sensor the Live Data workspace can show. [min] and [max] are the
 * gauge scale in [baseUnit]; [warnLow] and [warnHigh] are conventional "look at this" limits, not
 * a diagnosis. The values here describe the sensor only; a value is never invented.
 *
 * [pollEvery] is how many poll rounds pass between reads of a slow-changing sensor (1 = every
 * round). [calculated] sensors have no PID of their own: [pid] is a reserved id from
 * [CalculatedSensorIds], the value is worked out from other sensors, and no command is ever sent
 * for it.
 */
data class LiveSensor(
    val pid: Int,
    val label: String,
    val baseUnit: String,
    val min: Double,
    val max: Double,
    val warnLow: Double? = null,
    val warnHigh: Double? = null,
    val pollEvery: Int = 1,
    val calculated: Boolean = false,
)

/**
 * The one place that reserves ids for calculated sensors. Real Mode 01 PIDs are 0x00-0xFF, so every
 * id above 0xFF belongs to a calculated sensor and can never collide with (or be sent as) a PID.
 */
object CalculatedSensorIds {
    /** Air-fuel ratio from a wideband sensor's equivalence ratio, gasoline only. */
    const val AFR_MEASURED = 0x100

    /** Air-fuel ratio from the commanded equivalence ratio (0x44), gasoline only. Labelled "commanded". */
    const val AFR_COMMANDED = 0x101

    fun isCalculated(id: Int): Boolean = id > 0xFF
}

object LiveSensorCatalog {
    /** Most useful first. The poller reads in this order. */
    val all: List<LiveSensor> = listOf(
        LiveSensor(0x0C, "Engine speed", "rpm", 0.0, 8_000.0, warnHigh = 6_500.0),
        LiveSensor(0x0D, "Vehicle speed", "km/h", 0.0, 260.0),
        LiveSensor(0x05, "Coolant temperature", "°C", 0.0, 130.0, warnHigh = 110.0, pollEvery = SLOW),
        LiveSensor(0x42, "Control module voltage", "V", 8.0, 16.0, warnLow = 11.8, warnHigh = 15.0),
        LiveSensor(0x2F, "Fuel level", "%", 0.0, 100.0, warnLow = 10.0),
        LiveSensor(0x04, "Calculated engine load", "%", 0.0, 100.0),
        LiveSensor(0x11, "Throttle position", "%", 0.0, 100.0),
        LiveSensor(0x0F, "Intake air temperature", "°C", -20.0, 80.0, pollEvery = SLOW),
        LiveSensor(0x06, "Short-term fuel trim (bank 1)", "%", -25.0, 25.0, warnLow = -20.0, warnHigh = 20.0),
        LiveSensor(0x07, "Long-term fuel trim (bank 1)", "%", -25.0, 25.0, warnLow = -20.0, warnHigh = 20.0),
        LiveSensor(0x08, "Short-term fuel trim (bank 2)", "%", -25.0, 25.0, warnLow = -20.0, warnHigh = 20.0),
        LiveSensor(0x09, "Long-term fuel trim (bank 2)", "%", -25.0, 25.0, warnLow = -20.0, warnHigh = 20.0),
        LiveSensor(0x10, "Mass air flow (MAF)", "g/s", 0.0, 250.0),
        LiveSensor(0x0B, "Intake manifold pressure (MAP)", "kPa", 0.0, 255.0),
        // Added in 0.16.0.
        LiveSensor(0x5C, "Engine oil temperature", "°C", 0.0, 160.0, warnHigh = 130.0, pollEvery = SLOW),
        LiveSensor(0x0A, "Fuel pressure (gauge)", "kPa", 0.0, 765.0),
        LiveSensor(0x22, "Fuel rail pressure (relative to manifold vacuum)", "kPa", 0.0, 5_200.0),
        LiveSensor(0x23, "Fuel rail gauge pressure", "kPa", 0.0, 30_000.0),
        LiveSensor(0x59, "Fuel rail absolute pressure", "kPa", 0.0, 30_000.0),
        LiveSensor(0x44, "Commanded equivalence ratio", "λ", 0.0, 2.0),
    ) + o2Sensors(0x14..0x1B, min = 0.0, max = 1.2) +
        o2Sensors(0x24..0x2B, min = 0.0, max = 2.0) +
        o2Sensors(0x34..0x3B, min = 0.0, max = 2.0) + listOf(
        LiveSensor(CalculatedSensorIds.AFR_MEASURED, "Air-fuel ratio (calculated, wideband sensor)", "AFR", 0.0, 30.0, calculated = true),
        LiveSensor(CalculatedSensorIds.AFR_COMMANDED, "Commanded air-fuel ratio (calculated)", "AFR", 0.0, 30.0, calculated = true),
    )

    /** Rounds between reads of a slow-changing sensor (coolant, oil and intake air temperature). */
    const val SLOW = 4

    /** Catalog entries for a run of O2 sensor PIDs, labelled from the PID table (location is not guessed here). */
    private fun o2Sensors(pids: IntRange, min: Double, max: Double): List<LiveSensor> =
        pids.map { pid -> ObdPid.fromPid(pid)!!.let { LiveSensor(it.pid, it.label, it.unit, min, max) } }

    private val byPid = all.associateBy { it.pid }
    fun find(pid: Int): LiveSensor? = byPid[pid]

    /** The gauges a vehicle starts with before the owner changes anything. */
    val defaultPids: List<Int> = listOf(0x0C, 0x0D, 0x05, 0x42)
}

/** What can honestly be said about one sensor right now. Never carries a made-up number. */
sealed interface SensorValueState {
    /** A reading from the vehicle, no older than [STALE_AFTER]. */
    data class Live(val value: Double, val at: Instant) : SensorValueState

    /** The last real reading, older than [STALE_AFTER]. */
    data class Stale(val lastValue: Double, val lastAt: Instant) : SensorValueState

    /** The vehicle does not report this sensor. */
    data object Unsupported : SensorValueState

    /** Supported, but the vehicle gave no usable answer this time (or none yet). */
    data class TemporarilyUnavailable(val reason: String) : SensorValueState

    data object Disconnected : SensorValueState

    /** Polling is held off on purpose, for example while trouble codes are being cleared. */
    data class Paused(val reason: String) : SensorValueState

    /** Built-in demonstration value. Not from any vehicle. */
    data class Sample(val value: Double, val at: Instant) : SensorValueState

    companion object {
        val STALE_AFTER: Duration = Duration.ofSeconds(10)
    }
}
