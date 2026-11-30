package com.aicarcompanion.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.aicarcompanion.app.diagnostics.obd.IgnitionType
import com.aicarcompanion.app.diagnostics.obd.ObdConnectionState
import com.aicarcompanion.app.domain.model.CodeSetStatus
import com.aicarcompanion.app.domain.model.DataOrigin
import com.aicarcompanion.app.domain.model.DtcSeverity
import com.aicarcompanion.app.domain.model.ReadinessSnapshot
import com.aicarcompanion.app.domain.model.TroubleCodeRead
import com.aicarcompanion.app.ui.home.codeSetCell
import com.aicarcompanion.app.ui.home.everydayHealth
import com.aicarcompanion.app.ui.home.healthSummary
import com.aicarcompanion.app.ui.home.milCell
import com.aicarcompanion.app.domain.model.DiagnosticTroubleCode
import com.aicarcompanion.app.domain.model.DtcStatus
import com.aicarcompanion.app.domain.model.EngineLayout
import com.aicarcompanion.app.domain.model.EngineSpec
import com.aicarcompanion.app.domain.model.SensorReading
import com.aicarcompanion.app.domain.model.Vehicle
import com.aicarcompanion.app.ui.home.AdvancedTokens
import com.aicarcompanion.app.ui.home.codeCounts
import com.aicarcompanion.app.ui.home.displayPid
import com.aicarcompanion.app.ui.home.proVehicleLine
import com.aicarcompanion.app.ui.home.relevantReadings
import com.aicarcompanion.app.ui.home.spokenReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class HomeLiveTest {
    private val t = Instant.parse("2026-11-16T21:40:00Z")
    private fun car(layout: EngineLayout, cyl: Int? = 6, code: String? = "N52B30") =
        Vehicle("v", 2011, "BMW", "528i", engine = EngineSpec(3.0, cyl, layout, engineCode = code))

    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test fun vehicleLineNamesTheInlineSixAndNeverGuessesV6() {
        assertEquals("2011 BMW 528i · N52B30 inline-6", proVehicleLine(car(EngineLayout.INLINE)))
        assertEquals("2011 BMW 528i · N52B30 6-cyl", proVehicleLine(car(EngineLayout.UNKNOWN)))
        assertFalse(proVehicleLine(car(EngineLayout.UNKNOWN)).contains("V6"))
        assertEquals("2011 BMW 528i · N52B30 V6", proVehicleLine(car(EngineLayout.V)))
        assertEquals("2011 BMW 528i", proVehicleLine(car(EngineLayout.UNKNOWN, cyl = null, code = null)))
        assertEquals("No vehicle selected", proVehicleLine(null))
    }

    @Test fun spokenReadingNamesValueUnitAndPid() {
        val r = SensorReading("Coolant temperature", 92.0, "°C", t, DataOrigin.OBD_BLUETOOTH, "0105")
        assertEquals("Coolant temperature, 92 degrees Celsius, PID 05", spokenReading(r))
        assertEquals("05", displayPid("0105"))
        assertEquals("Coolant temperature, 90 degrees Celsius, sample data", spokenReading(r.copy(value = 90.0, origin = DataOrigin.SAMPLE, pid = null)))
    }

    @Test fun relevantReadingsAreLimitedAndOrderedByUsefulness() {
        val names = listOf(
            "Fuel level" to "012F", "Vehicle speed" to "010D", "Control module voltage" to "0142", "Engine speed" to "010C",
            "Coolant temperature" to "0105", "Throttle position" to "0111", "Intake air temperature" to "010F",
        )
        val readings = names.map { (n, p) -> SensorReading(n, 1.0, "", t, DataOrigin.OBD_BLUETOOTH, p) }
        val top = relevantReadings(readings, 6)
        assertEquals(6, top.size)
        assertEquals(listOf("Engine speed", "Coolant temperature", "Control module voltage"), top.take(3).map { it.name })
    }

    @Test fun codeCountsSplitByStatus() {
        fun c(s: DtcStatus) = DiagnosticTroubleCode("P0171", "x", status = s, origin = DataOrigin.OBD_BLUETOOTH)
        val counts = codeCounts(listOf(c(DtcStatus.STORED), c(DtcStatus.PENDING), c(DtcStatus.PENDING)))
        assertEquals(1, counts.stored)
        assertEquals(2, counts.pending)
        assertEquals(0, counts.permanent)
        assertTrue(counts.milLikely)
        assertFalse(codeCounts(listOf(c(DtcStatus.PENDING))).milLikely)
    }

    @Test fun aSetThatWasNotReadIsNeverANumber() {
        assertEquals("Couldn't read", codeSetCell(CodeSetStatus.FAILED, 0))
        assertEquals("Not supported", codeSetCell(CodeSetStatus.UNSUPPORTED, 0))
        assertEquals("Not read", codeSetCell(null, 0)) // unknown (older read): not zero
        assertEquals("0", codeSetCell(CodeSetStatus.READ, 0)) // only a real read may say zero
        assertEquals("2", codeSetCell(CodeSetStatus.READ, 2))
        assertEquals("1", codeSetCell(null, 1)) // codes that exist are never hidden
    }

    @Test fun theLightIsTheCarsAnswerAndNothingElse() {
        fun snap(mil: Boolean) = ReadinessSnapshot("v", t, mil, 0, IgnitionType.SPARK, emptyMap())
        val read = TroubleCodeRead("s", "v", t, DataOrigin.OBD_BLUETOOTH, emptyList())
        assertEquals("Not read", milCell(null, read))
        assertEquals("On", milCell(snap(true), read))
        assertEquals("Off", milCell(snap(false), read))
        // A snapshot from an earlier read is not the current light, and with no read there is none.
        assertEquals("Not read", milCell(snap(true), read.copy(readAt = t.plusSeconds(60))))
        assertEquals("Not read", milCell(snap(true), null))
    }

    private val noActions = com.aicarcompanion.app.ui.home.ProDashboardActions(
        {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
    )

    @Test fun partlyCheckedReadsNeverSayAllClearOrNoCodes() {
        val read = TroubleCodeRead("s", "v", t, DataOrigin.OBD_BLUETOOTH, emptyList(), permanentStatus = CodeSetStatus.FAILED)
        val health = everydayHealth(car(EngineLayout.INLINE), emptyList(), read, ObdConnectionState.Disconnected)
        assertEquals("No stored codes", health.headline)
        assertEquals(com.aicarcompanion.app.ui.home.HealthTone.UNKNOWN, health.tone)
        assertTrue(health.detail.contains("couldn't be read"))
        val ok = everydayHealth(car(EngineLayout.INLINE), emptyList(), read.copy(permanentStatus = CodeSetStatus.READ), ObdConnectionState.Disconnected)
        assertEquals("All clear", ok.headline)
        assertTrue(com.aicarcompanion.app.ui.home.partlyChecked(read))
    }

    @Test fun theCarHealthShortcutSaysPartlyCheckedAndCountsOneFaultOnce() {
        fun shortcut(ui: com.aicarcompanion.app.ui.home.HomeUiState) = com.aicarcompanion.app.ui.home.homeShortcuts(
            listOf(com.aicarcompanion.app.dashboard.DashboardItem.CAR_HEALTH), ui, noActions,
        ).single().detail
        val partly = TroubleCodeRead("s", "v", t, DataOrigin.OBD_BLUETOOTH, emptyList(), pendingStatus = CodeSetStatus.FAILED)
        assertEquals("Partly checked", shortcut(com.aicarcompanion.app.ui.home.HomeUiState(lastRead = partly)))
        assertEquals("No codes", shortcut(com.aicarcompanion.app.ui.home.HomeUiState(lastRead = partly.copy(pendingStatus = CodeSetStatus.READ))))
        fun c(s: DtcStatus) = DiagnosticTroubleCode("P0420", "x", status = s, origin = DataOrigin.OBD_BLUETOOTH)
        assertEquals("1 code", shortcut(com.aicarcompanion.app.ui.home.HomeUiState(codes = listOf(c(DtcStatus.STORED), c(DtcStatus.PERMANENT)), lastRead = partly)))
    }

    @Test fun aFaultThatIsBothStoredAndPermanentCountsOnceForEveryday() {
        fun c(s: DtcStatus) = DiagnosticTroubleCode("P0420", "x", status = s, severity = DtcSeverity.MODERATE, origin = DataOrigin.OBD_BLUETOOTH)
        val codes = listOf(c(DtcStatus.STORED), c(DtcStatus.PERMANENT))
        assertEquals("1 thing to look at", healthSummary(codes, null).title)
        val health = everydayHealth(car(EngineLayout.INLINE), codes, null, ObdConnectionState.Disconnected)
        assertTrue(health.detail, health.detail.contains("1 warning code"))
    }

    @Test fun anAllClearSaysWhenSomeCodesCouldNotBeRead() {
        val read = TroubleCodeRead("s", "v", t, DataOrigin.OBD_BLUETOOTH, emptyList(), pendingStatus = CodeSetStatus.FAILED)
        val health = everydayHealth(car(EngineLayout.INLINE), emptyList(), read, ObdConnectionState.Disconnected)
        assertTrue(health.detail, health.detail.contains("couldn't be read"))
        val clean = everydayHealth(car(EngineLayout.INLINE), emptyList(), read.copy(pendingStatus = null), ObdConnectionState.Disconnected)
        assertFalse(clean.detail, clean.detail.contains("couldn't be read"))
    }

    @Test fun advancedPaletteIsAccessibleInBothThemes() {
        for (k in listOf(AdvancedTokens.Dark, AdvancedTokens.Light)) {
            for (surface in listOf(k.background, k.panel)) {
                for (text in listOf(k.primary, k.secondary, k.tertiary, k.ok, k.warn, k.fault)) {
                    assertTrue("contrast ${contrast(text, surface)}", contrast(text, surface) >= 4.5)
                }
            }
            assertTrue(contrast(k.primary, k.raised) >= 4.5)
        }
    }

    @Test fun advancedPaletteHasNoPurpleAndKeepsTheOwnerColors() {
        assertEquals(Color(0xFF0A0A0A), AdvancedTokens.Dark.background)
        assertEquals(Color(0xFF4ADE80), AdvancedTokens.Dark.ok)
        assertEquals(Color(0xFFFBBF24), AdvancedTokens.Dark.warn)
        assertEquals(Color(0xFFF87171), AdvancedTokens.Dark.fault)
        listOf(AdvancedTokens.Dark.background, AdvancedTokens.Dark.panel, AdvancedTokens.Dark.raised, AdvancedTokens.Dark.hairline,
            AdvancedTokens.Dark.primary, AdvancedTokens.Dark.secondary, AdvancedTokens.Dark.tertiary).forEach {
            assertTrue("neutral", it.red == it.green && it.green == it.blue)
        }
    }
}
