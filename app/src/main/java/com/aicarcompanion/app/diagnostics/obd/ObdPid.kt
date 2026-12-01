package com.aicarcompanion.app.diagnostics.obd

import com.aicarcompanion.app.data.local.ExplanationLevel

/**
 * Standard SAE J1979 mode 01 PIDs and their decoding formulas. `A`, `B` are the data bytes
 * that follow the `41 <pid>` header in the response. Not every vehicle supports every PID;
 * only PIDs the vehicle reports as supported are ever requested.
 *
 * [friendlyName] is what beginners see; [minLevel] is the explanation level at which the
 * reading is shown by default (everyone can still ask for it).
 */
enum class ObdPid(
    val pid: Int,
    val label: String,
    val friendlyName: String,
    val unit: String,
    val dataBytes: Int,
    val minLevel: ExplanationLevel,
    private val formula: (IntArray) -> Double,
    /**
     * Live-data only: not offered by the freeze-frame reader ([freezeFrameCatalog]), so Mode 02
     * traffic stays what it was before these readings were added.
     */
    val liveOnly: Boolean = false,
    /** The unit of [decodeSecondary], when this response carries a second value. */
    val secondaryUnit: String? = null,
    private val secondary: ((IntArray) -> Double?)? = null,
) {
    ENGINE_LOAD(0x04, "Calculated engine load", "How hard the engine is working", "%", 1, ExplanationLevel.DIY, { it[0] * 100.0 / 255 }),
    COOLANT_TEMP(0x05, "Coolant temperature", "Engine temperature", "°C", 1, ExplanationLevel.EVERYDAY, { it[0] - 40.0 }),
    SHORT_TERM_FUEL_TRIM_B1(0x06, "Short-term fuel trim (bank 1)", "Fuel adjustment right now", "%", 1, ExplanationLevel.DIY, ::trim),
    LONG_TERM_FUEL_TRIM_B1(0x07, "Long-term fuel trim (bank 1)", "Learned fuel adjustment", "%", 1, ExplanationLevel.DIY, ::trim),
    SHORT_TERM_FUEL_TRIM_B2(0x08, "Short-term fuel trim (bank 2)", "Fuel adjustment right now (bank 2)", "%", 1, ExplanationLevel.DIY, ::trim),
    LONG_TERM_FUEL_TRIM_B2(0x09, "Long-term fuel trim (bank 2)", "Learned fuel adjustment (bank 2)", "%", 1, ExplanationLevel.DIY, ::trim),
    INTAKE_MAP(0x0B, "Intake manifold pressure (MAP)", "Intake pressure", "kPa", 1, ExplanationLevel.DIY, { it[0].toDouble() }),
    ENGINE_RPM(0x0C, "Engine speed", "Engine speed", "rpm", 2, ExplanationLevel.EVERYDAY, { (it[0] * 256 + it[1]) / 4.0 }),
    VEHICLE_SPEED(0x0D, "Vehicle speed", "Speed", "km/h", 1, ExplanationLevel.EVERYDAY, { it[0].toDouble() }),
    INTAKE_AIR_TEMP(0x0F, "Intake air temperature", "Air temperature going into the engine", "°C", 1, ExplanationLevel.DIY, { it[0] - 40.0 }),
    MAF_RATE(0x10, "Mass air flow (MAF)", "Air flowing into the engine", "g/s", 2, ExplanationLevel.DIY, { (it[0] * 256 + it[1]) / 100.0 }),
    THROTTLE_POSITION(0x11, "Throttle position", "Gas pedal / throttle opening", "%", 1, ExplanationLevel.DIY, { it[0] * 100.0 / 255 }),
    FUEL_LEVEL(0x2F, "Fuel level", "Fuel level", "%", 1, ExplanationLevel.EVERYDAY, { it[0] * 100.0 / 255 }),
    CONTROL_MODULE_VOLTAGE(0x42, "Control module voltage", "Battery / charging voltage", "V", 2, ExplanationLevel.EVERYDAY, { (it[0] * 256 + it[1]) / 1000.0 }),

    // ---- Added in 0.16.0 (SAE J1979 Mode 01). All DIY level and live-data only. ----
    FUEL_PRESSURE_GAUGE(0x0A, "Fuel pressure (gauge)", "Fuel pressure", "kPa", 1, ExplanationLevel.DIY, { it[0] * 3.0 }, liveOnly = true),
    O2_SENSORS_PRESENT(0x13, "O2 sensors present (2 banks)", "Which oxygen sensors are fitted", "bitmask", 1, ExplanationLevel.DIY, { it[0].toDouble() }, liveOnly = true),
    O2_SENSORS_PRESENT_4_BANKS(0x1D, "O2 sensors present (4 banks)", "Which oxygen sensors are fitted", "bitmask", 1, ExplanationLevel.DIY, { it[0].toDouble() }, liveOnly = true),
    FUEL_RAIL_PRESSURE_VACUUM(0x22, "Fuel rail pressure (relative to manifold vacuum)", "Fuel rail pressure", "kPa", 2, ExplanationLevel.DIY, { (it[0] * 256 + it[1]) * 0.079 }, liveOnly = true),
    FUEL_RAIL_PRESSURE_GAUGE(0x23, "Fuel rail gauge pressure", "Fuel rail pressure", "kPa", 2, ExplanationLevel.DIY, { (it[0] * 256 + it[1]) * 10.0 }, liveOnly = true),
    COMMANDED_EQUIVALENCE_RATIO(0x44, "Commanded equivalence ratio", "Air-fuel mixture the engine computer is asking for", "λ", 2, ExplanationLevel.DIY, ::equivalenceRatio, liveOnly = true),
    FUEL_RAIL_PRESSURE_ABSOLUTE(0x59, "Fuel rail absolute pressure", "Fuel rail pressure", "kPa", 2, ExplanationLevel.DIY, { (it[0] * 256 + it[1]) * 10.0 }, liveOnly = true),
    ENGINE_OIL_TEMP(0x5C, "Engine oil temperature", "Oil temperature", "°C", 1, ExplanationLevel.DIY, { it[0] - 40.0 }, liveOnly = true),

    // Narrowband O2 sensors 0x14-0x1B: A/200 V (primary) and short-term fuel trim from B (secondary).
    O2_NB_1(0x14, "O2 sensor 1 voltage", "Oxygen sensor 1", "V", 2, ExplanationLevel.DIY, ::o2Voltage, true, "%", ::o2Trim),
    O2_NB_2(0x15, "O2 sensor 2 voltage", "Oxygen sensor 2", "V", 2, ExplanationLevel.DIY, ::o2Voltage, true, "%", ::o2Trim),
    O2_NB_3(0x16, "O2 sensor 3 voltage", "Oxygen sensor 3", "V", 2, ExplanationLevel.DIY, ::o2Voltage, true, "%", ::o2Trim),
    O2_NB_4(0x17, "O2 sensor 4 voltage", "Oxygen sensor 4", "V", 2, ExplanationLevel.DIY, ::o2Voltage, true, "%", ::o2Trim),
    O2_NB_5(0x18, "O2 sensor 5 voltage", "Oxygen sensor 5", "V", 2, ExplanationLevel.DIY, ::o2Voltage, true, "%", ::o2Trim),
    O2_NB_6(0x19, "O2 sensor 6 voltage", "Oxygen sensor 6", "V", 2, ExplanationLevel.DIY, ::o2Voltage, true, "%", ::o2Trim),
    O2_NB_7(0x1A, "O2 sensor 7 voltage", "Oxygen sensor 7", "V", 2, ExplanationLevel.DIY, ::o2Voltage, true, "%", ::o2Trim),
    O2_NB_8(0x1B, "O2 sensor 8 voltage", "Oxygen sensor 8", "V", 2, ExplanationLevel.DIY, ::o2Voltage, true, "%", ::o2Trim),

    // Wideband O2 sensors 0x24-0x2B: equivalence ratio (primary) and sensor voltage (secondary).
    O2_WB_V_1(0x24, "O2 sensor 1 equivalence ratio (wideband)", "Oxygen sensor 1 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "V", ::widebandVoltage),
    O2_WB_V_2(0x25, "O2 sensor 2 equivalence ratio (wideband)", "Oxygen sensor 2 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "V", ::widebandVoltage),
    O2_WB_V_3(0x26, "O2 sensor 3 equivalence ratio (wideband)", "Oxygen sensor 3 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "V", ::widebandVoltage),
    O2_WB_V_4(0x27, "O2 sensor 4 equivalence ratio (wideband)", "Oxygen sensor 4 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "V", ::widebandVoltage),
    O2_WB_V_5(0x28, "O2 sensor 5 equivalence ratio (wideband)", "Oxygen sensor 5 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "V", ::widebandVoltage),
    O2_WB_V_6(0x29, "O2 sensor 6 equivalence ratio (wideband)", "Oxygen sensor 6 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "V", ::widebandVoltage),
    O2_WB_V_7(0x2A, "O2 sensor 7 equivalence ratio (wideband)", "Oxygen sensor 7 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "V", ::widebandVoltage),
    O2_WB_V_8(0x2B, "O2 sensor 8 equivalence ratio (wideband)", "Oxygen sensor 8 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "V", ::widebandVoltage),

    // Wideband O2 sensors 0x34-0x3B: equivalence ratio (primary) and sensor current (secondary).
    O2_WB_C_1(0x34, "O2 sensor 1 equivalence ratio (wideband, current)", "Oxygen sensor 1 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "mA", ::widebandCurrent),
    O2_WB_C_2(0x35, "O2 sensor 2 equivalence ratio (wideband, current)", "Oxygen sensor 2 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "mA", ::widebandCurrent),
    O2_WB_C_3(0x36, "O2 sensor 3 equivalence ratio (wideband, current)", "Oxygen sensor 3 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "mA", ::widebandCurrent),
    O2_WB_C_4(0x37, "O2 sensor 4 equivalence ratio (wideband, current)", "Oxygen sensor 4 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "mA", ::widebandCurrent),
    O2_WB_C_5(0x38, "O2 sensor 5 equivalence ratio (wideband, current)", "Oxygen sensor 5 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "mA", ::widebandCurrent),
    O2_WB_C_6(0x39, "O2 sensor 6 equivalence ratio (wideband, current)", "Oxygen sensor 6 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "mA", ::widebandCurrent),
    O2_WB_C_7(0x3A, "O2 sensor 7 equivalence ratio (wideband, current)", "Oxygen sensor 7 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "mA", ::widebandCurrent),
    O2_WB_C_8(0x3B, "O2 sensor 8 equivalence ratio (wideband, current)", "Oxygen sensor 8 mixture", "λ", 4, ExplanationLevel.DIY, ::equivalenceRatio, true, "mA", ::widebandCurrent),
    ;

    /** The ELM327 command to request this PID, e.g. "010C". */
    val command: String get() = "01%02X".format(pid)

    fun decode(data: IntArray): Double {
        require(data.size >= dataBytes) { "$name needs $dataBytes data bytes, got ${data.size}" }
        return formula(data)
    }

    /**
     * The second value some responses carry (narrowband short-term trim in %, wideband voltage in V,
     * wideband current in mA), or null when this response has none or reports it as "not used".
     */
    fun decodeSecondary(data: IntArray): Double? {
        val f = secondary ?: return null
        require(data.size >= dataBytes) { "$name needs $dataBytes data bytes, got ${data.size}" }
        return f(data)
    }

    fun visibleAt(level: ExplanationLevel) = level.ordinal >= minLevel.ordinal

    companion object {
        fun fromPid(pid: Int): ObdPid? = entries.firstOrNull { it.pid == pid }
        fun fromCommand(command: String?): ObdPid? = entries.firstOrNull { it.command == command }

        /** What the freeze-frame reader asks for by default: the readings that existed before [liveOnly] ones. */
        val freezeFrameCatalog: List<ObdPid> get() = entries.filterNot { it.liveOnly }
    }
}

/** Fuel trim percentage: (A − 128) × 100 / 128. Positive = adding fuel (lean), negative = removing fuel (rich). */
private fun trim(data: IntArray): Double = (data[0] - 128) * 100.0 / 128

/** Equivalence ratio (lambda): 2 / 65536 × (256A + B). 1.0 is stoichiometric. */
private fun equivalenceRatio(data: IntArray): Double = 2.0 * (data[0] * 256 + data[1]) / 65536

/** Narrowband O2 sensor voltage: A / 200 volts. */
private fun o2Voltage(data: IntArray): Double = data[0] / 200.0

/** Narrowband O2 short-term fuel trim: (B − 128) × 100 / 128 %. B = 0xFF means the sensor is not used for trim. */
private fun o2Trim(data: IntArray): Double? = if (data[1] == 0xFF) null else (data[1] - 128) * 100.0 / 128

/** Wideband O2 sensor voltage: 8 / 65536 × (256C + D) volts. */
private fun widebandVoltage(data: IntArray): Double = 8.0 * (data[2] * 256 + data[3]) / 65536

/** Wideband O2 sensor current: (256C + D) / 256 − 128 milliamps. */
private fun widebandCurrent(data: IntArray): Double = (data[2] * 256 + data[3]) / 256.0 - 128.0
