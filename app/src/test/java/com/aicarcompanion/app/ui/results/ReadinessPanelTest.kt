package com.aicarcompanion.app.ui.results

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.aicarcompanion.app.data.local.ThemeMode
import com.aicarcompanion.app.diagnostics.obd.IgnitionType
import com.aicarcompanion.app.diagnostics.obd.Monitor
import com.aicarcompanion.app.diagnostics.obd.MonitorState
import com.aicarcompanion.app.domain.model.ReadinessSnapshot
import com.aicarcompanion.app.ui.theme.CarCompanionTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class ReadinessPanelTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val snapshot = ReadinessSnapshot(
        "bmw", Instant.parse("2026-11-30T12:00:00Z"), milOn = true, dtcCount = 2, ignition = IgnitionType.SPARK,
        monitors = linkedMapOf(
            Monitor.MISFIRE to MonitorState.COMPLETE,
            Monitor.EVAP to MonitorState.INCOMPLETE,
            Monitor.SECONDARY_AIR to MonitorState.NOT_SUPPORTED,
        ),
    )

    private fun show(r: ReadinessSnapshot?, mode: ThemeMode = ThemeMode.DARK) =
        compose.setContent { CarCompanionTheme(themeMode = mode, reduceMotion = true) { ReadinessPanel(r) } }

    @Test fun `before any read it says not read and invents nothing`() {
        show(null)
        compose.onNodeWithText("Not read yet", substring = true).assertExists()
        compose.onNodeWithContentDescription("Misfire: complete").assertDoesNotExist()
    }

    @Test fun `each monitor is complete, incomplete or not supported in words as well as marks`() {
        show(snapshot)
        compose.onNodeWithContentDescription("Misfire: complete").assertExists()
        compose.onNodeWithContentDescription("Evaporative system: incomplete").assertExists()
        compose.onNodeWithContentDescription("Secondary air: not supported").assertExists()
        compose.onNodeWithText("✓ Misfire").assertExists()
        compose.onNodeWithText("○ Evaporative system").assertExists()
        compose.onNodeWithText("– Secondary air").assertExists()
    }

    @Test fun `the light and count are the cars, and unsupported monitors are not counted as complete`() {
        show(snapshot)
        compose.onNodeWithText("Check engine light: on, as reported by the car", substring = true).assertExists()
        compose.onNodeWithText("1 of 2 supported monitors are complete.", substring = true).assertExists()
        assertEquals("1 of 2 supported monitors are complete.", readinessSummary(snapshot))
    }

    @Test fun `wording is generic with no state specific limits`() {
        show(snapshot, ThemeMode.LIGHT)
        compose.onNodeWithTag(READINESS_PANEL_TAG).assertExists()
        compose.onNodeWithText("depends on where the car is registered", substring = true).assertExists()
        assertFalse(readinessSummary(snapshot).contains("pass", ignoreCase = true))
    }

    @Test fun `no supported monitors reads as none listed, not as ready`() {
        val none = snapshot.copy(monitors = mapOf(Monitor.EVAP to MonitorState.NOT_SUPPORTED))
        assertEquals("The car lists no emissions monitors.", readinessSummary(none))
    }

    @Test fun `all supported complete is said plainly`() {
        val done = snapshot.copy(monitors = mapOf(Monitor.EVAP to MonitorState.COMPLETE, Monitor.MISFIRE to MonitorState.COMPLETE))
        assertEquals("All 2 supported monitors are complete.", readinessSummary(done))
    }
}
