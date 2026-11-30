package com.aicarcompanion.app.ui.screenshots

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.aicarcompanion.app.data.local.ThemeMode
import com.aicarcompanion.app.domain.model.DataOrigin
import com.aicarcompanion.app.domain.model.DiagnosticTroubleCode
import com.aicarcompanion.app.domain.model.DtcSeverity
import com.aicarcompanion.app.domain.model.DtcStatus
import com.aicarcompanion.app.domain.model.FreezeFrame
import com.aicarcompanion.app.domain.model.FreezeFrameReading
import com.aicarcompanion.app.ui.design.PenelopeBackground
import com.aicarcompanion.app.ui.results.DiagnosticPresentation
import com.aicarcompanion.app.ui.results.DiagnosticResultCard
import com.aicarcompanion.app.ui.results.FreezeFrameContent
import com.aicarcompanion.app.ui.results.FreezeFrameLink
import com.aicarcompanion.app.ui.results.freezeFrameRows
import com.aicarcompanion.app.ui.theme.CarCompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant

/** Renders the trouble-code row with its Freeze frame link and the detail screen (build/screenshots/p2), light and dark, 100% and 200% font. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w412dp-h2000dp-xhdpi")
class FreezeFrameScreenshotTest(private val shot: Shot) {

    data class Shot(val screen: String, val theme: ThemeMode, val fontScale: Float) {
        val fileName: String get() = "${screen}_${theme.name.lowercase()}_font${(fontScale * 100).toInt()}.png"
        override fun toString() = fileName
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun shots(): List<Array<Any>> = buildList {
            for (s in listOf("code-row-with-link", "freeze-frame-detail")) for (t in ThemeMode.entries.filter { it != ThemeMode.SYSTEM }) for (f in listOf(1f, 2f)) add(Shot(s, t, f))
        }.map { arrayOf<Any>(it) }
    }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val at = Instant.parse("2026-11-30T17:52:00Z")
    private val code = DiagnosticTroubleCode(
        "P0420", "Catalyst system efficiency below threshold (bank 1)", headline = "The catalytic converter may not be working well",
        status = DtcStatus.STORED, severity = DtcSeverity.MODERATE, origin = DataOrigin.OBD_BLUETOOTH,
    )
    private val frame = FreezeFrame(
        "s1", "bmw", "P0420", at,
        listOf(
            FreezeFrameReading(0x04, 33.3, "%"), FreezeFrameReading(0x05, 90.0, "°C"), FreezeFrameReading(0x0B, null, "kPa"),
            FreezeFrameReading(0x0C, 800.0, "rpm"), FreezeFrameReading(0x0D, 0.0, "km/h"), FreezeFrameReading(0x42, 14.1, "V"),
        ),
    )

    @Test fun render() {
        val s = shot
        compose.setContent {
            CarCompanionTheme(themeMode = s.theme, reduceMotion = true) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(androidx.compose.ui.platform.LocalDensity.current.density, s.fontScale),
                ) {
                    Box(Modifier.requiredSize(412.dp, if (s.fontScale > 1f) 1900.dp else 1100.dp).testTag(ROOT)) {
                        PenelopeBackground(waves = false) {
                            if (s.screen == "code-row-with-link") {
                                Column(Modifier.padding(20.dp)) {
                                    DiagnosticResultCard(DiagnosticPresentation.fromCode(code, "checked Nov 30, 5:52 PM"), footer = { FreezeFrameLink("P0420", {}) })
                                }
                            } else {
                                FreezeFrameContent(frame, freezeFrameRows(frame) { null })
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onNodeWithTag(ROOT).captureToImage().asAndroidBitmap()
        val dir = File("build/screenshots/p2").apply { mkdirs() }
        File(dir, s.fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

private const val ROOT = "screenshot_root_p2_freeze"
