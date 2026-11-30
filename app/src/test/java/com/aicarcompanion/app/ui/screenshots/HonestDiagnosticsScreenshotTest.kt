package com.aicarcompanion.app.ui.screenshots

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.aicarcompanion.app.ai.AiStatus
import com.aicarcompanion.app.assistant.VoiceState
import com.aicarcompanion.app.dashboard.DashboardKind
import com.aicarcompanion.app.dashboard.DashboardPlanner
import com.aicarcompanion.app.dashboard.DashboardSettings
import com.aicarcompanion.app.data.local.ExplanationLevel
import com.aicarcompanion.app.data.local.ThemeMode
import com.aicarcompanion.app.diagnostics.obd.IgnitionType
import com.aicarcompanion.app.diagnostics.obd.Monitor
import com.aicarcompanion.app.diagnostics.obd.MonitorState
import com.aicarcompanion.app.diagnostics.obd.ObdConnectionState
import com.aicarcompanion.app.diagnostics.obd.ObdTransport
import com.aicarcompanion.app.domain.livedata.GaugeSpec
import com.aicarcompanion.app.domain.livedata.SensorValueState
import com.aicarcompanion.app.domain.model.CodeSetStatus
import com.aicarcompanion.app.domain.model.DataOrigin
import com.aicarcompanion.app.domain.model.DiagnosticTroubleCode
import com.aicarcompanion.app.domain.model.DtcSeverity
import com.aicarcompanion.app.domain.model.DtcStatus
import com.aicarcompanion.app.domain.model.EngineLayout
import com.aicarcompanion.app.domain.model.EngineSpec
import com.aicarcompanion.app.domain.model.ReadinessSnapshot
import com.aicarcompanion.app.domain.model.TroubleCodeRead
import com.aicarcompanion.app.domain.model.Vehicle
import com.aicarcompanion.app.ui.design.PenelopeBackground
import com.aicarcompanion.app.ui.diy.DiyLiveInput
import com.aicarcompanion.app.ui.home.HomeContent
import com.aicarcompanion.app.ui.home.HomeUiState
import com.aicarcompanion.app.ui.results.ReadinessPanel
import com.aicarcompanion.app.ui.theme.CarCompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant

/**
 * Renders the DIY Overview health strip and the Diagnostics readiness panel in the honest states
 * (build/screenshots/p1). Robolectric renders of the real composables with test-fixture data.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w412dp-h2000dp-xhdpi")
class HonestDiagnosticsScreenshotTest(private val shot: Shot) {

    data class Shot(val screen: String, val theme: ThemeMode, val fontScale: Float = 1f) {
        val fileName: String get() = "${screen}_${theme.name.lowercase()}_font${(fontScale * 100).toInt()}.png"
        override fun toString() = fileName
    }

    companion object {
        private val screens = listOf(
            "overview-read-ok", "overview-pending-failed", "overview-nothing-read", "diagnostics-readiness", "diagnostics-readiness-unread",
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun shots(): List<Array<Any>> = buildList {
            for (s in screens) for (t in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) add(Shot(s, t))
            add(Shot("overview-pending-failed", ThemeMode.DARK, 2f))
        }.map { arrayOf<Any>(it) }

        private val NOW: Instant = Instant.parse("2026-11-30T18:00:00Z")
    }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val car = Vehicle(
        id = "bmw", year = 2011, make = "BMW", model = "528i", trim = "F10",
        engine = EngineSpec(3.0, 6, EngineLayout.INLINE, engineCode = "N52B30"), odometerMiles = 98_000,
    )
    private val ecu = ObdConnectionState.Connected(ObdTransport.BLUETOOTH_CLASSIC, "OBDII", "ISO 15765-4 CAN (11 bit, 500 kbaud)", "ELM327 v1.5")
    private val readAt = Instant.parse("2026-11-30T17:52:00Z")
    private val stored = DiagnosticTroubleCode(
        "P0420", "Catalyst system efficiency below threshold (bank 1)", headline = "The catalytic converter may not be working well",
        status = DtcStatus.STORED, severity = DtcSeverity.MODERATE, origin = DataOrigin.OBD_BLUETOOTH,
    )
    private fun read(pending: CodeSetStatus?, permanent: CodeSetStatus?) =
        TroubleCodeRead("r1", "bmw", readAt, DataOrigin.OBD_BLUETOOTH, emptyList(), pending, permanent)
    private val snapshot = ReadinessSnapshot(
        "bmw", readAt, milOn = true, dtcCount = 1, ignition = IgnitionType.SPARK,
        monitors = linkedMapOf(
            Monitor.MISFIRE to MonitorState.COMPLETE, Monitor.FUEL_SYSTEM to MonitorState.COMPLETE, Monitor.COMPONENTS to MonitorState.COMPLETE,
            Monitor.CATALYST to MonitorState.INCOMPLETE, Monitor.HEATED_CATALYST to MonitorState.NOT_SUPPORTED, Monitor.EVAP to MonitorState.INCOMPLETE,
            Monitor.SECONDARY_AIR to MonitorState.NOT_SUPPORTED, Monitor.AC_REFRIGERANT to MonitorState.NOT_SUPPORTED,
            Monitor.OXYGEN_SENSOR to MonitorState.COMPLETE, Monitor.OXYGEN_SENSOR_HEATER to MonitorState.COMPLETE, Monitor.EGR_VVT to MonitorState.NOT_SUPPORTED,
        ),
    )
    private val base = HomeUiState(vehicle = car, vehicles = listOf(car), obdState = ecu, loaded = true)
    private val gauges = listOf(0x0C, 0x05, 0x42, 0x0D).map { GaugeSpec(it) }

    @Test fun render() {
        val s = shot
        compose.setContent {
            CarCompanionTheme(themeMode = s.theme, reduceMotion = true) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(androidx.compose.ui.platform.LocalDensity.current.density, s.fontScale),
                ) {
                    Box(Modifier.requiredSize(412.dp, if (s.screen.startsWith("overview")) 1800.dp else 900.dp).testTag(ROOT)) {
                        PenelopeBackground(waves = false) { Screen(s) }
                    }
                }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onNodeWithTag(ROOT).captureToImage().asAndroidBitmap()
        val dir = File("build/screenshots/p1").apply { mkdirs() }
        File(dir, s.fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable
    private fun Screen(s: Shot) {
        when (s.screen) {
            "diagnostics-readiness" -> Column(Modifier.padding(20.dp)) { ReadinessPanel(snapshot) }
            "diagnostics-readiness-unread" -> Column(Modifier.padding(20.dp)) { ReadinessPanel(null) }
            else -> {
                val ui = when (s.screen) {
                    "overview-read-ok" -> base.copy(codes = listOf(stored), lastRead = read(CodeSetStatus.READ, CodeSetStatus.UNSUPPORTED), readiness = snapshot)
                    "overview-pending-failed" -> base.copy(codes = listOf(stored), lastRead = read(CodeSetStatus.FAILED, CodeSetStatus.FAILED), readiness = snapshot)
                    else -> base
                }
                HomeContent(
                    contentPadding = PaddingValues(bottom = 104.dp), voice = VoiceState.Idle, conversationActive = false, micLevel = 0f,
                    assistantName = "Penelope", greeting = "", ui = ui, photo = null,
                    onMic = {}, onPause = {}, onEnd = {}, onSuggestion = {}, onOpenAppSettings = {},
                    onOpenGarage = {}, onOpenAdapter = {}, onOpenSettings = {}, onOpenResults = {}, onAddVehicle = {},
                    onSelectVehicle = {}, onPhotoPicked = {}, aiStatus = AiStatus.Off,
                    items = DashboardPlanner.itemsFor(ExplanationLevel.DIY, DashboardSettings()), kind = DashboardKind.WORKSHOP, now = NOW,
                    clearCodes = null,
                    diyLive = DiyLiveInput(true, gauges, gauges.associate { it.pid to SensorValueState.Live(1.0, NOW) }), turns = emptyList(),
                    profileName = "Penelope Classic",
                )
            }
        }
    }
}

private const val ROOT = "screenshot_root_p1_honest"
