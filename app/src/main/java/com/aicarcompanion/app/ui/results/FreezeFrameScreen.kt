package com.aicarcompanion.app.ui.results

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aicarcompanion.app.assistant.conversation.SpokenFormat
import com.aicarcompanion.app.diagnostics.obd.ObdPid
import com.aicarcompanion.app.domain.livedata.DashboardLayout
import com.aicarcompanion.app.domain.livedata.UnitChoice
import com.aicarcompanion.app.domain.livedata.UnitConversion
import com.aicarcompanion.app.domain.model.FreezeFrame
import com.aicarcompanion.app.domain.model.FreezeFrameReadState
import com.aicarcompanion.app.domain.model.FreezeFrameReading
import com.aicarcompanion.app.domain.model.TroubleCodeRead
import com.aicarcompanion.app.domain.repository.DashboardRepository
import com.aicarcompanion.app.domain.repository.VehicleHistoryRepository
import com.aicarcompanion.app.domain.repository.VehicleRepository
import com.aicarcompanion.app.ui.AppViewModelProvider
import com.aicarcompanion.app.ui.design.GlassPanel
import com.aicarcompanion.app.ui.design.PenelopeTopBar
import com.aicarcompanion.app.ui.theme.Penelope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

const val FREEZE_FRAME_TAG = "freeze_frame"
const val NOT_REPORTED = "Not reported"
const val NOT_READ = "Not read"
const val WITHHELD_NOTICE = "Several control units answered, so these values can't be matched to this code safely."

/**
 * The freeze frame belongs to [code] only when it was stored for exactly that code and saved with the
 * code read on screen. A frame from an older read, or for another code, is never shown.
 */
fun freezeFrameFor(code: String, frame: FreezeFrame?, lastRead: TroubleCodeRead?): FreezeFrame? =
    frame?.takeIf { lastRead != null && it.sessionId == lastRead.sessionId && it.dtc == code }

/** Key (code + status) of the one trouble-code row that links to the frame: the first row with the code it reports. */
fun freezeFrameLinkKey(codes: List<com.aicarcompanion.app.domain.model.DiagnosticTroubleCode>, frame: FreezeFrame?, lastRead: TroubleCodeRead?): String? =
    codes.firstOrNull { freezeFrameFor(it.code, frame, lastRead) != null }?.let { it.code + it.status }

/** One line of the detail screen. [value] is the shown text; a reading the car didn't report says [NOT_REPORTED]. */
data class FreezeFrameRow(val label: String, val value: String, val unit: String, val spoken: String)

/** Rows for [frame] in the user's chosen units ([unitFor] gives the unit set for a PID, or null for the default). */
fun freezeFrameRows(frame: FreezeFrame, unitFor: (Int) -> UnitChoice?): List<FreezeFrameRow> = frame.readings.mapNotNull { r ->
    val pid = ObdPid.fromPid(r.pid) ?: return@mapNotNull null
    rowFor(pid, r, unitFor(r.pid))
}

private fun rowFor(pid: ObdPid, r: FreezeFrameReading, chosen: UnitChoice?): FreezeFrameRow {
    val unit = chosen?.takeIf { it.baseUnit == pid.unit } ?: UnitConversion.defaultFor(pid.unit)
    val raw = r.value ?: return if (r.state == FreezeFrameReadState.NOT_READ) {
        FreezeFrameRow(pid.label, NOT_READ, "", "${pid.label}: not read")
    } else {
        FreezeFrameRow(pid.label, NOT_REPORTED, "", "${pid.label}: not reported")
    }
    val text = unit?.let { UnitConversion.format(raw, it) } ?: "%.1f".format(raw)
    val symbol = unit?.symbol ?: pid.unit
    return FreezeFrameRow(pid.label, text, symbol, "${pid.label}: $text ${unit?.spoken ?: pid.unit}")
}

@OptIn(ExperimentalCoroutinesApi::class)
class FreezeFrameViewModel(
    vehicles: VehicleRepository,
    history: VehicleHistoryRepository,
    dashboards: DashboardRepository,
) : ViewModel() {
    data class State(val frame: FreezeFrame? = null, val read: TroubleCodeRead? = null, val units: Map<Int, UnitChoice> = emptyMap())

    val state: StateFlow<State> = vehicles.activeVehicleId.flatMapLatest { id ->
        if (id == null) {
            flowOf(State())
        } else {
            combine(
                history.latestFreezeFrame(id), history.latestTroubleCodeRead(id), dashboards.layouts(id), dashboards.activeLayoutId(id),
            ) { frame, read, layouts, active ->
                val layout: DashboardLayout? = layouts.firstOrNull { it.id == active } ?: layouts.firstOrNull()
                State(frame, read, layout?.gauges.orEmpty().mapNotNull { g -> g.unit?.let { g.pid to it } }.toMap())
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), State())
}

/** Detail screen opened from the "Freeze frame" link on a trouble-code row. */
@Composable
fun FreezeFrameScreen(
    onBack: () -> Unit,
    viewModel: FreezeFrameViewModel = viewModel(factory = AppViewModelProvider.Factory),
) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val frame = s.frame?.takeIf { s.read != null && it.sessionId == s.read?.sessionId }
    Column(Modifier.fillMaxSize()) {
        PenelopeTopBar("Freeze frame", onBack)
        FreezeFrameContent(frame, frame?.let { f -> freezeFrameRows(f) { s.units[it] } }.orEmpty())
    }
}

@Composable
fun FreezeFrameContent(frame: FreezeFrame?, rows: List<FreezeFrameRow>, modifier: Modifier = Modifier) {
    val t = Penelope.tokens
    LazyColumn(
        modifier.testTag(FREEZE_FRAME_TAG),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            GlassPanel(Modifier.fillMaxWidth()) {
                if (frame == null) {
                    Text("No freeze frame", style = MaterialTheme.typography.titleLarge, color = t.textPrimary, modifier = Modifier.semantics { heading() })
                    Text(
                        "There is no freeze frame for the latest code read. Read the codes again with the ignition on.",
                        style = MaterialTheme.typography.bodyMedium, color = t.textSecondary, modifier = Modifier.padding(top = 6.dp),
                    )
                } else {
                    Text("Freeze frame for ${frame.dtc}", style = MaterialTheme.typography.titleLarge, color = t.textPrimary, modifier = Modifier.semantics { heading() })
                    Text(
                        "Captured when the code was stored: these are the readings the car saved at that moment. " +
                            "Read from your car ${SpokenFormat.dateTime(frame.readAt)}.",
                        style = MaterialTheme.typography.bodyMedium, color = t.textSecondary, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        if (frame != null && rows.isEmpty()) {
            item {
                Text(
                    if (frame.valuesWithheld) WITHHELD_NOTICE else "The car didn't list any readings this app can show for this frame.",
                    style = MaterialTheme.typography.bodyMedium, color = t.textSecondary,
                )
            }
        }
        items(rows.size) { i ->
            val r = rows[i]
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = r.spoken },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(r.label, style = MaterialTheme.typography.bodyLarge, color = t.textPrimary, modifier = Modifier.weight(1f))
                Text(
                    if (r.unit.isEmpty()) r.value else "${r.value} ${r.unit}",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (r.unit.isEmpty()) t.textSecondary else t.textPrimary,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

/** The "Freeze frame" link on a trouble-code row: at least 48 dp tall, with a TalkBack label naming the code. */
@Composable
fun FreezeFrameLink(code: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClickLabel = "Open freeze frame for $code", onClick = onClick)
            .semantics { role = Role.Button; contentDescription = "Freeze frame for $code" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Freeze frame", style = MaterialTheme.typography.labelLarge, color = Penelope.tokens.brandColors[1])
    }
}
