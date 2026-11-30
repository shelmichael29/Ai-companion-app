package com.aicarcompanion.app.ui.results

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.aicarcompanion.app.data.local.ThemeMode
import com.aicarcompanion.app.domain.livedata.UnitChoice
import com.aicarcompanion.app.domain.model.DataOrigin
import com.aicarcompanion.app.domain.model.DiagnosticTroubleCode
import com.aicarcompanion.app.domain.model.DtcSeverity
import com.aicarcompanion.app.domain.model.DtcStatus
import com.aicarcompanion.app.domain.model.FreezeFrame
import com.aicarcompanion.app.domain.model.FreezeFrameReading
import com.aicarcompanion.app.domain.model.TroubleCodeRead
import com.aicarcompanion.app.ui.theme.CarCompanionTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h900dp")
class FreezeFrameUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val at = Instant.parse("2026-11-30T12:00:00Z")
    private fun read(session: String) = TroubleCodeRead(session, "bmw", at, DataOrigin.OBD_BLUETOOTH, emptyList())
    private val frame = FreezeFrame(
        "s2", "bmw", "P0420", at,
        listOf(FreezeFrameReading(0x05, 90.0, "°C"), FreezeFrameReading(0x0C, 800.0, "rpm"), FreezeFrameReading(0x0D, null, "km/h")),
    )
    private fun code(c: String, s: DtcStatus = DtcStatus.STORED) =
        DiagnosticTroubleCode(c, "d", headline = "h", status = s, severity = DtcSeverity.MODERATE, origin = DataOrigin.OBD_BLUETOOTH)

    @Test fun `the frame attaches only to the code it reports`() {
        assertEquals(frame, freezeFrameFor("P0420", frame, read("s2")))
        assertNull("another code shows no link", freezeFrameFor("P0171", frame, read("s2")))
        assertEquals("P0420STORED", freezeFrameLinkKey(listOf(code("P0171"), code("P0420"), code("P0420", DtcStatus.PERMANENT)), frame, read("s2")))
        assertNull(freezeFrameLinkKey(listOf(code("P0171")), frame, read("s2")))
    }

    @Test fun `an older read's frame is not shown for a newer read`() {
        assertNull(freezeFrameFor("P0420", frame, read("s3")))
        assertNull(freezeFrameLinkKey(listOf(code("P0420")), frame, read("s3")))
        assertNull(freezeFrameFor("P0420", frame, null))
        assertNull(freezeFrameFor("P0420", null, read("s2")))
    }

    @Test fun `rows say not reported and never zero, and use the unit the user chose`() {
        val plain = freezeFrameRows(frame) { null }
        assertEquals(listOf("90 °C", "800 rpm", NOT_REPORTED), plain.map { if (it.unit.isEmpty()) it.value else "${it.value} ${it.unit}" })
        val fahrenheit = freezeFrameRows(frame) { if (it == 0x05) UnitChoice.FAHRENHEIT else null }
        assertEquals("194 °F", fahrenheit[0].let { "${it.value} ${it.unit}" })
        assertEquals("Vehicle speed: not reported", plain[2].spoken)
        // a unit for a different quantity is ignored
        assertEquals("90", freezeFrameRows(frame) { UnitChoice.MPH }[0].value)
    }

    private fun show(f: FreezeFrame?, mode: ThemeMode = ThemeMode.DARK) = compose.setContent {
        CarCompanionTheme(themeMode = mode, reduceMotion = true) { FreezeFrameContent(f, f?.let { x -> freezeFrameRows(x) { null } }.orEmpty()) }
    }

    @Test fun `the detail screen lists name, value and unit and says when it was captured`() {
        show(frame)
        compose.onNodeWithText("Freeze frame for P0420").assertExists()
        compose.onNodeWithText("Captured when the code was stored", substring = true).assertExists()
        compose.onNodeWithText("90 °C").assertExists()
        compose.onNodeWithText("800 rpm").assertExists()
        compose.onNodeWithText(NOT_REPORTED).assertExists()
        compose.onNodeWithContentDescription("Vehicle speed: not reported").assertExists()
        compose.onNodeWithContentDescription("Coolant temperature: 90 degrees Celsius").assertExists()
    }

    @Test fun `without a frame the screen says so and invents nothing`() {
        show(null, ThemeMode.LIGHT)
        compose.onNodeWithText("No freeze frame").assertExists()
        compose.onNodeWithText(NOT_REPORTED).assertDoesNotExist()
    }

    @Test fun `the link is a labelled 48dp button that opens the screen`() {
        var opened = 0
        compose.setContent { CarCompanionTheme(themeMode = ThemeMode.LIGHT, reduceMotion = true) { FreezeFrameLink("P0420", { opened++ }) } }
        compose.onNodeWithContentDescription("Freeze frame for P0420").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, opened)
    }

    @Test fun `withheld values say why and a not-read row says not read`() {
        show(FreezeFrame("s2", "bmw", "P0420", at, emptyList(), valuesWithheld = true))
        compose.onNodeWithText(WITHHELD_NOTICE).assertExists()
        compose.onNodeWithText(NOT_REPORTED).assertDoesNotExist()
        val notRead = FreezeFrame("s2", "bmw", "P0420", at, listOf(FreezeFrameReading(0x0C, null, "rpm", com.aicarcompanion.app.domain.model.FreezeFrameReadState.NOT_READ)))
        assertEquals(NOT_READ, freezeFrameRows(notRead) { null }.single().value)
    }
}
