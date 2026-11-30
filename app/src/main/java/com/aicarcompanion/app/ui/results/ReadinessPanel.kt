package com.aicarcompanion.app.ui.results

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aicarcompanion.app.diagnostics.obd.IgnitionType
import com.aicarcompanion.app.diagnostics.obd.Monitor
import com.aicarcompanion.app.diagnostics.obd.MonitorState
import com.aicarcompanion.app.domain.model.ReadinessSnapshot
import com.aicarcompanion.app.ui.design.GlassPanel
import com.aicarcompanion.app.ui.design.StatusBadge
import com.aicarcompanion.app.ui.theme.Penelope

const val READINESS_PANEL_TAG = "readiness_panel"

/** One monitor chip: the mark, the monitor, and the words TalkBack reads (never color alone). */
internal data class MonitorChip(val monitor: Monitor, val state: MonitorState) {
    val mark: String get() = when (state) {
        MonitorState.COMPLETE -> "✓"
        MonitorState.INCOMPLETE -> "○"
        MonitorState.NOT_SUPPORTED -> "–"
    }
    val stateWords: String get() = when (state) {
        MonitorState.COMPLETE -> "complete"
        MonitorState.INCOMPLETE -> "incomplete"
        MonitorState.NOT_SUPPORTED -> "not supported"
    }
    val spoken: String get() = "${monitor.label}: $stateWords"
}

/** What the readiness summary line says. Supported monitors only; unsupported ones are never counted as complete. */
internal fun readinessSummary(r: ReadinessSnapshot): String {
    val supported = r.monitors.values.count { it != MonitorState.NOT_SUPPORTED }
    val complete = r.monitors.values.count { it == MonitorState.COMPLETE }
    return when {
        supported == 0 -> "The car lists no emissions monitors."
        complete == supported -> "All $supported supported monitors are complete."
        else -> "$complete of $supported supported monitors are complete."
    }
}

/**
 * Emissions readiness as the car reports it (Mode 01 PID 01): the check-engine light, the number of
 * emissions codes it counts, and each monitor as complete, incomplete or not supported. Generic
 * wording only; what a given inspection requires depends on where the car is registered.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadinessPanel(readiness: ReadinessSnapshot?, modifier: Modifier = Modifier) {
    val t = Penelope.tokens
    GlassPanel(modifier.testTag(READINESS_PANEL_TAG)) {
        Text(
            "Emissions readiness", style = MaterialTheme.typography.titleLarge, color = t.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        if (readiness == null) {
            Text(
                "Not read yet. Read the codes with the ignition on and I'll show the check-engine light and the emissions monitors as your car reports them.",
                style = MaterialTheme.typography.bodyMedium, color = t.textSecondary, modifier = Modifier.padding(top = 6.dp),
            )
            return@GlassPanel
        }
        val light = if (readiness.milOn) "on" else "off"
        Text(
            "Check engine light: $light, as reported by the car. The car counts ${readiness.dtcCount} emissions " +
                if (readiness.dtcCount == 1) "code." else "codes.",
            style = MaterialTheme.typography.bodyMedium, color = t.textPrimary, modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            (if (readiness.ignition == IgnitionType.SPARK) "Gasoline (spark ignition) monitors. " else "Diesel (compression ignition) monitors. ") + readinessSummary(readiness),
            style = MaterialTheme.typography.bodyMedium, color = t.textSecondary, modifier = Modifier.padding(top = 4.dp),
        )
        FlowRow(
            Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            readiness.monitors.forEach { (monitor, state) ->
                val chip = MonitorChip(monitor, state)
                val color: Color = when (state) {
                    MonitorState.COMPLETE -> t.success
                    MonitorState.INCOMPLETE -> t.warning
                    MonitorState.NOT_SUPPORTED -> t.textSecondary
                }
                StatusBadge("${chip.mark} ${monitor.label}", color, Modifier.semantics { contentDescription = chip.spoken })
            }
        }
        Text(
            "✓ complete   ○ incomplete   – not supported by this car",
            style = MaterialTheme.typography.labelMedium, color = t.textSecondary, modifier = Modifier.padding(top = 10.dp),
        )
        readiness.driveCycle?.let { cycle ->
            val enabled = cycle.values.count { it != MonitorState.NOT_SUPPORTED }
            val done = cycle.values.count { it == MonitorState.COMPLETE }
            Text(
                "This drive cycle: $done of $enabled enabled monitors complete.",
                style = MaterialTheme.typography.labelMedium, color = t.textSecondary, modifier = Modifier.padding(top = 4.dp),
            )
        }
        Text(
            "Incomplete is normal after codes were cleared or the battery was disconnected; monitors finish during normal driving. " +
                "What an inspection requires depends on where the car is registered, so check your local rules.",
            style = MaterialTheme.typography.bodySmall, color = t.textSecondary, modifier = Modifier.padding(top = 8.dp),
        )
    }
}
