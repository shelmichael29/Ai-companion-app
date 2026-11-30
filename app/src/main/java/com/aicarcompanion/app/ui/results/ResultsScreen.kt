package com.aicarcompanion.app.ui.results

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aicarcompanion.app.assistant.conversation.SpokenFormat
import com.aicarcompanion.app.domain.model.CodeSetStatus
import com.aicarcompanion.app.domain.model.TroubleCodeRead
import com.aicarcompanion.app.ui.AppViewModelProvider
import com.aicarcompanion.app.ui.home.currentReadiness
import com.aicarcompanion.app.ui.design.GlassPanel
import com.aicarcompanion.app.ui.design.GradientButton
import com.aicarcompanion.app.ui.design.PenelopeTopBar
import com.aicarcompanion.app.ui.home.HomeViewModel
import com.aicarcompanion.app.ui.theme.Penelope

/** Car health: each trouble code shown as a beginner-first result card. */
@Composable
fun ResultsScreen(
    onBack: (() -> Unit)?,
    onOpenAdapter: () -> Unit,
    onAsk: () -> Unit,
    onOpenFreezeFrame: () -> Unit = {},
    viewModel: HomeViewModel = viewModel(factory = AppViewModelProvider.Factory),
    /** Extra bottom space when shown as a tab, so the floating nav doesn't cover content. */
    bottomInset: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val t = Penelope.tokens
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val readLabel = ui.lastRead?.let { "checked ${SpokenFormat.dateTime(it.readAt)}" }
    Column(Modifier.fillMaxSize()) {
        PenelopeTopBar("Car health", onBack)
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp + bottomInset),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (ui.codes.isEmpty()) {
                item {
                    GlassPanel {
                        Text(
                            if (ui.lastRead == null) "Not checked yet" else "No warning codes found",
                            style = MaterialTheme.typography.titleLarge, color = t.textPrimary,
                        )
                        Text(
                            if (ui.lastRead == null) {
                                "Plug an OBD-II adapter into your car, turn the ignition on, and connect it here. Then I can check for warning codes and explain them in plain language."
                            } else {
                                "Your car didn't report any warning codes when it was $readLabel." + unreadSets(ui.lastRead) +
                                    " That's good news, though it can't catch every kind of problem. If something feels wrong, tell me about it."
                            },
                            style = MaterialTheme.typography.bodyLarge, color = t.textSecondary,
                            modifier = Modifier.padding(top = 6.dp, bottom = 14.dp),
                        )
                        GradientButton(if (ui.lastRead == null) "Connect adapter" else "Check again", onOpenAdapter)
                    }
                }
            }
            // The frame belongs to one code of the latest read; only the first row with that code links to it.
            val frameKey = ui.codes.firstOrNull { freezeFrameFor(it.code, ui.freezeFrame, ui.lastRead) != null }?.let { it.code + it.status }
            items(ui.codes, key = { it.code + it.status }) { code ->
                DiagnosticResultCard(
                    DiagnosticPresentation.fromCode(code, readLabel),
                    footer = if (code.code + code.status == frameKey) ({ FreezeFrameLink(code.code, onOpenFreezeFrame) }) else null,
                )
            }
            if (ui.codes.isNotEmpty()) {
                item { GradientButton("Ask about this", onAsk) }
            }
            item { ReadinessPanel(currentReadiness(ui.readiness, ui.lastRead)) }
            // DIY and Advanced only; the control hides itself at the Everyday level.
            item { ClearCodesControl() }
        }
    }
}

/** Said plainly when the pending or permanent codes could not be read, so "no codes" never covers them. */
internal fun unreadSets(read: TroubleCodeRead?): String {
    val missing = buildList {
        if (read?.pendingStatus == CodeSetStatus.FAILED) add("pending")
        if (read?.permanentStatus == CodeSetStatus.FAILED) add("permanent")
    }
    return if (missing.isEmpty()) "" else " I couldn't read the ${missing.joinToString(" or ")} codes, so those aren't confirmed."
}
