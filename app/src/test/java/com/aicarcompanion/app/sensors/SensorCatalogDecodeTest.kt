package com.aicarcompanion.app.sensors

import com.aicarcompanion.app.assistant.conversation.SpokenFormat
import com.aicarcompanion.app.diagnostics.obd.Elm327ResponseParser
import com.aicarcompanion.app.diagnostics.obd.ObdPid
import com.aicarcompanion.app.domain.livedata.LiveSensorCatalog
import com.aicarcompanion.app.domain.livedata.O2Layout
import com.aicarcompanion.app.domain.livedata.O2SensorLocations
import com.aicarcompanion.app.domain.livedata.UnitChoice
import com.aicarcompanion.app.domain.livedata.UnitConversion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAE J1979 Mode 01 decode vectors for the PIDs added in 0.16.0, plus labels, units and speech. */
class SensorCatalogDecodeTest {
    private fun d(vararg b: Int) = intArrayOf(*b)

    @Test fun `single value PIDs decode with their SAE formulas`() {
        assertEquals(90.0, ObdPid.ENGINE_OIL_TEMP.decode(d(0x82)), 0.001)
        assertEquals(-40.0, ObdPid.ENGINE_OIL_TEMP.decode(d(0x00)), 0.001)
        assertEquals(96.0, ObdPid.FUEL_PRESSURE_GAUGE.decode(d(0x20)), 0.001) // 3 x A kPa
        assertEquals(7.9, ObdPid.FUEL_RAIL_PRESSURE_VACUUM.decode(d(0x00, 0x64)), 0.001) // 0.079 x (256A+B)
        assertEquals(2_560.0, ObdPid.FUEL_RAIL_PRESSURE_GAUGE.decode(d(0x01, 0x00)), 0.001) // 10 x (256A+B)
        assertEquals(10_000.0, ObdPid.FUEL_RAIL_PRESSURE_ABSOLUTE.decode(d(0x03, 0xE8)), 0.001)
        assertEquals(1.0, ObdPid.COMMANDED_EQUIVALENCE_RATIO.decode(d(0x80, 0x00)), 0.0001) // 2/65536 x (256A+B)
        assertEquals(0.5, ObdPid.COMMANDED_EQUIVALENCE_RATIO.decode(d(0x40, 0x00)), 0.0001)
        assertEquals(0x33.toDouble(), ObdPid.O2_SENSORS_PRESENT.decode(d(0x33)), 0.0)
        assertEquals(0x0F.toDouble(), ObdPid.O2_SENSORS_PRESENT_4_BANKS.decode(d(0x0F)), 0.0)
    }

    @Test fun `narrowband O2 decodes A over 200 volts and the trim from B`() {
        (0x14..0x1B).forEach { pid ->
            val o2 = ObdPid.fromPid(pid)!!
            assertEquals(0.45, o2.decode(d(0x5A, 0x80)), 0.0001)
            assertEquals(0.0, o2.decodeSecondary(d(0x5A, 0x80))!!, 0.0001)
            assertEquals(-100.0, o2.decodeSecondary(d(0x5A, 0x00))!!, 0.0001)
            assertEquals("%", o2.secondaryUnit)
        }
    }

    @Test fun `narrowband O2 trim is null when B is 0xFF because the sensor is not used for trim`() {
        (0x14..0x1B).forEach { pid ->
            val o2 = ObdPid.fromPid(pid)!!
            assertNull(o2.decodeSecondary(d(0x5A, 0xFF)))
            assertEquals(0.45, o2.decode(d(0x5A, 0xFF)), 0.0001) // the voltage is still real
        }
    }

    @Test fun `wideband voltage variant decodes the equivalence ratio and the sensor voltage`() {
        (0x24..0x2B).forEach { pid ->
            val o2 = ObdPid.fromPid(pid)!!
            assertEquals(1.0, o2.decode(d(0x80, 0x00, 0x80, 0x00)), 0.0001)
            assertEquals(4.0, o2.decodeSecondary(d(0x80, 0x00, 0x80, 0x00))!!, 0.0001) // 8/65536 x (256C+D)
            assertEquals(0.0, o2.decodeSecondary(d(0x80, 0x00, 0x00, 0x00))!!, 0.0001)
            assertEquals("V", o2.secondaryUnit)
        }
        assertEquals(1.9999, ObdPid.O2_WB_V_1.decode(d(0xFF, 0xFF, 0x00, 0x00)), 0.001)
    }

    @Test fun `wideband current variant decodes the equivalence ratio and the sensor current`() {
        (0x34..0x3B).forEach { pid ->
            val o2 = ObdPid.fromPid(pid)!!
            assertEquals(1.0, o2.decode(d(0x80, 0x00, 0x80, 0x00)), 0.0001)
            assertEquals(0.0, o2.decodeSecondary(d(0x80, 0x00, 0x80, 0x00))!!, 0.0001) // (256C+D)/256 - 128 mA
            assertEquals(1.0, o2.decodeSecondary(d(0x80, 0x00, 0x81, 0x00))!!, 0.0001)
            assertEquals(-128.0, o2.decodeSecondary(d(0x80, 0x00, 0x00, 0x00))!!, 0.0001)
            assertEquals("mA", o2.secondaryUnit)
        }
    }

    @Test fun `decoding from a raw adapter answer works for the new PIDs`() {
        assertEquals(90.0, Elm327ResponseParser.decodePid("41 5C 82", ObdPid.ENGINE_OIL_TEMP)!!, 0.001)
        assertEquals(1.0, Elm327ResponseParser.decodePid("41 24 80 00 80 00", ObdPid.O2_WB_V_1)!!, 0.0001)
        assertEquals(0.45, Elm327ResponseParser.decodePid("41 14 5A FF", ObdPid.O2_NB_1)!!, 0.0001)
    }

    @Test fun `the new PIDs are DIY level live-only and the original 14 keep the freeze frame catalog`() {
        val added = ObdPid.entries.filter { it.liveOnly }
        assertEquals(32, added.size)
        assertTrue(added.all { it.visibleAt(com.aicarcompanion.app.data.local.ExplanationLevel.DIY) })
        assertFalse(added.any { it.visibleAt(com.aicarcompanion.app.data.local.ExplanationLevel.EVERYDAY) })
        assertEquals(14, ObdPid.freezeFrameCatalog.size)
        assertTrue(ObdPid.freezeFrameCatalog.none { it.liveOnly })
    }

    @Test fun `every command is a plain single PID Mode 01 request`() {
        ObdPid.entries.forEach {
            assertEquals("01%02X".format(it.pid), it.command)
            assertTrue(it.command, com.aicarcompanion.app.diagnostics.obd.ReadOnlyCommandPolicy.isAllowed(it.command))
        }
    }

    // ---- O2 labels ----------------------------------------------------------------------------

    private val sensor2 = LiveSensorCatalog.find(0x15)!!

    @Test fun `O2 labels come from the 0x13 layout, two banks of four`() {
        val layout = O2Layout(O2SensorLocations.LAYOUT_TWO_BANKS, 0x33) // sensors 1,2 and 5,6
        assertEquals("Bank 1 sensor 2", O2SensorLocations.locationOf(0x15, layout))
        assertEquals("Bank 2 sensor 1", O2SensorLocations.locationOf(0x18, layout))
        assertNull("position 3 is not fitted", O2SensorLocations.locationOf(0x16, layout))
        assertTrue(O2SensorLocations.labelFor(sensor2, layout).contains("bank 1 sensor 2"))
    }

    @Test fun `O2 labels come from the 0x1D layout, four banks of two`() {
        val layout = O2Layout(O2SensorLocations.LAYOUT_FOUR_BANKS, 0x0F) // sensors 1-4
        assertEquals("Bank 1 sensor 1", O2SensorLocations.locationOf(0x14, layout))
        assertEquals("Bank 2 sensor 2", O2SensorLocations.locationOf(0x17, layout))
        assertEquals("Bank 2 sensor 1", O2SensorLocations.locationOf(0x26, layout)) // wideband run uses the same positions
        assertTrue(O2SensorLocations.labelFor(LiveSensorCatalog.find(0x17)!!, layout).contains("bank 2 sensor 2"))
    }

    @Test fun `O2 labels stay generic when the car reports no layout or the sensor is not fitted`() {
        assertEquals(sensor2.label, O2SensorLocations.labelFor(sensor2, null))
        assertEquals("O2 sensor 2 voltage", sensor2.label)
        assertEquals(sensor2.label, O2SensorLocations.labelFor(sensor2, O2Layout(O2SensorLocations.LAYOUT_TWO_BANKS, 0x01)))
        assertEquals(sensor2.label, O2SensorLocations.labelFor(sensor2, O2Layout(0x99, 0xFF)))
        val oil = LiveSensorCatalog.find(0x5C)!!
        assertEquals(oil.label, O2SensorLocations.labelFor(oil, O2Layout(O2SensorLocations.LAYOUT_TWO_BANKS, 0xFF)))
    }

    @Test fun `the layout source prefers 0x1D, then 0x13, else none`() {
        assertEquals(0x1D, O2SensorLocations.layoutSource(setOf(0x13, 0x1D)))
        assertEquals(0x13, O2SensorLocations.layoutSource(setOf(0x13)))
        assertNull(O2SensorLocations.layoutSource(setOf(0x0C)))
    }

    // ---- Units --------------------------------------------------------------------------------

    @Test fun `lambda and air-fuel ratio have their own units and precision`() {
        assertEquals(listOf(UnitChoice.LAMBDA), UnitConversion.choicesFor("λ"))
        assertEquals(listOf(UnitChoice.AIR_FUEL_RATIO), UnitConversion.choicesFor("AFR"))
        assertEquals("1.00", UnitConversion.format(1.0, UnitChoice.LAMBDA))
        assertEquals("0.87", UnitConversion.format(0.8704, UnitChoice.LAMBDA))
        assertEquals("14.7", UnitConversion.format(14.7, UnitChoice.AIR_FUEL_RATIO))
    }

    @Test fun `volts under two show two decimals and larger ones one`() {
        assertEquals("0.45", UnitConversion.format(0.45, UnitChoice.VOLTS))
        assertEquals("13.8", UnitConversion.format(13.8, UnitChoice.VOLTS))
        assertEquals("1.99", UnitConversion.format(1.99, UnitChoice.VOLTS))
        assertEquals("2.0", UnitConversion.format(2.0, UnitChoice.VOLTS))
    }

    @Test fun `pressure and temperature conversions still hold for the new sensors`() {
        assertEquals(194.0, UnitConversion.convert(90.0, UnitChoice.FAHRENHEIT), 0.001)
        assertEquals(14.5038, UnitConversion.convert(100.0, UnitChoice.PSI), 0.001)
        assertEquals(1.0, UnitConversion.convert(100.0, UnitChoice.BAR), 0.001)
    }

    // ---- Speech: the original outputs are pinned, the new ones are added -------------------------

    @Test fun `spoken output for the original 14 PIDs is unchanged`() {
        val expected = mapOf(
            ObdPid.COOLANT_TEMP to ("90.0" to "194 degrees Fahrenheit (90 °C)"),
            ObdPid.INTAKE_AIR_TEMP to ("24.0" to "75 degrees Fahrenheit (24 °C)"),
            ObdPid.VEHICLE_SPEED to ("100.0" to "62 miles per hour (100 km/h)"),
            ObdPid.ENGINE_RPM to ("780.4" to "780 RPM"),
            ObdPid.CONTROL_MODULE_VOLTAGE to ("14.14" to "14.1 volts"),
            ObdPid.ENGINE_LOAD to ("22.4" to "22 percent"),
            ObdPid.THROTTLE_POSITION to ("14.0" to "14 percent"),
            ObdPid.FUEL_LEVEL to ("62.0" to "62 percent"),
            ObdPid.SHORT_TERM_FUEL_TRIM_B1 to ("1.6" to "+1.6 percent"),
            ObdPid.LONG_TERM_FUEL_TRIM_B1 to ("-2.3" to "-2.3 percent"),
            ObdPid.SHORT_TERM_FUEL_TRIM_B2 to ("1.2" to "+1.2 percent"),
            ObdPid.LONG_TERM_FUEL_TRIM_B2 to ("-1.9" to "-1.9 percent"),
            ObdPid.MAF_RATE to ("3.94" to "3.9 grams per second"),
            ObdPid.INTAKE_MAP to ("34.2" to "34 kPa"),
        )
        assertEquals(ObdPid.freezeFrameCatalog.toSet(), expected.keys)
        expected.forEach { (pid, case) -> assertEquals(pid.name, case.second, SpokenFormat.liveValue(pid, case.first.toDouble())) }
    }

    @Test fun `oil temperature is spoken like coolant temperature`() {
        assertEquals("221 degrees Fahrenheit (105 °C)", SpokenFormat.liveValue(ObdPid.ENGINE_OIL_TEMP, 105.0))
        assertEquals(SpokenFormat.liveValue(ObdPid.COOLANT_TEMP, 105.0), SpokenFormat.liveValue(ObdPid.ENGINE_OIL_TEMP, 105.0))
    }

    @Test fun `other new PIDs are spoken as a plain value and unit`() {
        assertEquals("96.0 kPa", SpokenFormat.liveValue(ObdPid.FUEL_PRESSURE_GAUGE, 96.0))
        assertEquals("10000.0 kPa", SpokenFormat.liveValue(ObdPid.FUEL_RAIL_PRESSURE_ABSOLUTE, 10_000.0))
        assertEquals("1.00 λ", SpokenFormat.liveValue(ObdPid.COMMANDED_EQUIVALENCE_RATIO, 1.0))
        assertEquals("0.45 V", SpokenFormat.liveValue(ObdPid.O2_NB_1, 0.45))
    }
}
