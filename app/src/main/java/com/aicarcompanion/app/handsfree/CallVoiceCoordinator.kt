package com.aicarcompanion.app.handsfree

import com.aicarcompanion.app.assistant.VoiceSession
import com.aicarcompanion.app.assistant.VoiceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Keeps Penelope's voice out of a phone call. When a call starts ringing or connects while a
 * voice conversation is running, the session is paused (microphone and speech off, audio focus
 * released through the existing pause path), and when the call ends it resumes, but only if
 * nothing else paused it in the meantime (for example the app going to the background, which
 * must never turn the microphone back on, so a call that ended while the app was hidden leaves
 * the session paused for the user to resume). It adds no code to [VoiceSession]: it uses the public
 * [VoiceSession.pause] and [VoiceSession.start].
 *
 * It announces only "Incoming call." (never a number or name), and only when it paused a running
 * conversation.
 */
class CallVoiceCoordinator(
    private val scope: CoroutineScope,
    private val callStates: Flow<CallState>,
    private val session: VoiceSession,
    /** The app is visible. The microphone is never turned back on while it isn't (the call screen often covers the app). */
    private val appInForeground: () -> Boolean = { true },
    private val announce: suspend (String) -> Unit = {},
) {
    private var pausedByCall: VoiceState.Paused? = null

    fun start(): Job =
        scope.launch { callStates.distinctUntilChanged().collect(::onState) }

    internal suspend fun onState(state: CallState) {
        when (state) {
            is CallState.Ringing, CallState.InCall -> pauseForCall(announceIncoming = state is CallState.Ringing)
            CallState.Idle -> resumeAfterCall()
        }
    }

    private suspend fun pauseForCall(announceIncoming: Boolean) {
        val wasActive = pausedByCall == null && (session.conversationActive.value || session.state.value.let {
            it is VoiceState.Listening || it is VoiceState.Processing || it is VoiceState.Speaking
        })
        if (wasActive) {
            session.pause(PAUSED_FOR_CALL)
            pausedByCall = session.state.value as? VoiceState.Paused
            if (announceIncoming) announce(HandsFreeSafety.INCOMING_CALL_TEXT)
        }
    }

    private fun resumeAfterCall() {
        val paused = pausedByCall ?: return
        pausedByCall = null
        // Still the pause we made: nobody (the user, the app going to the background) changed it since.
        if (appInForeground() && session.state.value === paused) session.start()
    }

    companion object {
        const val PAUSED_FOR_CALL = "Paused for a phone call. I'll continue when it ends."
    }
}
