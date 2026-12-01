package com.aicarcompanion.app.handsfree.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import com.aicarcompanion.app.handsfree.ActionResult
import com.aicarcompanion.app.handsfree.CallService
import com.aicarcompanion.app.handsfree.CallState
import com.aicarcompanion.app.handsfree.CallTarget
import com.aicarcompanion.app.handsfree.CapabilityStatus
import com.aicarcompanion.app.handsfree.HandsFreeSafety
import com.aicarcompanion.app.handsfree.PlatformRequirement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Answers and ends calls through Telecom. Needs ANSWER_PHONE_CALLS (checked by the caller). */
interface TelecomActions {
    fun acceptRinging()
    /** True if a call was ended (or a ringing call rejected). */
    fun endCall(): Boolean
}

/** Reports the phone's call state ([TelephonyManager] CALL_STATE_* codes). Never carries a number. */
interface CallStateMonitor {
    fun start(onState: (Int) -> Unit)
}

/**
 * Calls on Android:
 * - [dial]: hands a number to the dialer (ACTION_DIAL); the user taps call. Needs no permission.
 * - [place]: ACTION_CALL, only with CALL_PHONE and only after the user said yes. Without the
 *   permission it returns Unavailable so the caller falls back to [dial].
 * - [answer], [decline], [hangUp]: TelecomManager with ANSWER_PHONE_CALLS.
 * - [state]: ringing and in-call, from the phone-state callback (READ_PHONE_STATE on Android 12+).
 *   It never carries a number or name (those need the call-log permission, which Penelope doesn't request).
 */
class AndroidCallService(
    private val context: Context,
    private val telecom: TelecomActions = SystemTelecomActions(context),
    private val monitor: CallStateMonitor = SystemCallStateMonitor(context),
    private val granted: (String) -> Boolean = { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
) : CallService {
    private val _state = MutableStateFlow<CallState>(CallState.Idle)
    override val state: StateFlow<CallState> = _state.asStateFlow()
    @Volatile private var monitoring = false

    /** Starts watching call state if the phone-state permission is held. Safe to call often. */
    fun startMonitoring() {
        if (monitoring || !granted(Manifest.permission.READ_PHONE_STATE)) return
        monitoring = true
        try {
            monitor.start { code ->
                _state.value = when (code) {
                    TelephonyManager.CALL_STATE_RINGING -> CallState.Ringing(null)
                    TelephonyManager.CALL_STATE_OFFHOOK -> CallState.InCall
                    else -> CallState.Idle
                }
            }
        } catch (_: SecurityException) {
            monitoring = false
        }
    }

    override suspend fun dial(target: CallTarget, confirmed: Boolean): ActionResult {
        if (!confirmed) return ActionResult.NeedsConfirmation
        val number = cleanNumber(target) ?: return ActionResult.Failed(HandsFreeSafety.DIAL_FAILED_TEXT)
        return start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    }

    override suspend fun place(target: CallTarget, confirmed: Boolean): ActionResult {
        if (!confirmed) return ActionResult.NeedsConfirmation
        val number = cleanNumber(target) ?: return ActionResult.Failed(HandsFreeSafety.DIAL_FAILED_TEXT)
        if (!granted(Manifest.permission.CALL_PHONE)) return needsPermission()
        return start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)))
    }

    private fun cleanNumber(target: CallTarget): String? =
        target.number.filter { it.isDigit() || it == '+' }.takeIf { n -> n.any { it.isDigit() } }

    private fun start(intent: Intent): ActionResult = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        ActionResult.Requested
    } catch (_: ActivityNotFoundException) {
        ActionResult.Failed("This phone has no dialer app I can open.")
    } catch (_: SecurityException) {
        if (intent.action == Intent.ACTION_CALL) needsPermission() else ActionResult.Failed(HandsFreeSafety.DIAL_FAILED_TEXT)
    }

    private fun needsPermission() = ActionResult.Unavailable(CapabilityStatus.NeedsSetup(listOf(PlatformRequirement.CALL_PERMISSION)))

    override suspend fun answer(): ActionResult {
        if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) return needsPermission()
        if (monitoring && _state.value !is CallState.Ringing) return ActionResult.Failed(HandsFreeSafety.NO_INCOMING_CALL_TEXT)
        return try {
            telecom.acceptRinging()
            ActionResult.Requested
        } catch (_: SecurityException) {
            needsPermission()
        }
    }

    override suspend fun decline(): ActionResult {
        if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) return needsPermission()
        if (monitoring && _state.value !is CallState.Ringing) return ActionResult.Failed(HandsFreeSafety.NO_INCOMING_CALL_TEXT)
        return end()
    }

    override suspend fun hangUp(): ActionResult {
        if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) return needsPermission()
        if (monitoring && _state.value is CallState.Idle) return ActionResult.Failed(HandsFreeSafety.NOT_ON_CALL_TEXT)
        return end()
    }

    private fun end(): ActionResult = try {
        if (telecom.endCall()) ActionResult.Done else ActionResult.Failed(HandsFreeSafety.CALL_CONTROL_FAILED_TEXT)
    } catch (_: SecurityException) {
        needsPermission()
    }
}

/** [TelecomManager] answer and end. Ending a call needs Android 9 or later. */
class SystemTelecomActions(private val context: Context) : TelecomActions {
    private val telecom get() = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager

    @SuppressLint("MissingPermission")
    override fun acceptRinging() = telecom.acceptRingingCall()

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun endCall(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && telecom.endCall()
}

/** Phone state through [TelephonyCallback] (Android 12+, needs READ_PHONE_STATE) or [PhoneStateListener] before that. */
class SystemCallStateMonitor(private val context: Context) : CallStateMonitor {
    @SuppressLint("MissingPermission")
    override fun start(onState: (Int) -> Unit) {
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            telephony.registerTelephonyCallback(context.mainExecutor, StateCallback(onState))
        } else {
            @Suppress("DEPRECATION")
            telephony.listen(
                object : PhoneStateListener() {
                    @Deprecated("Number is deliberately ignored")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) = onState(state)
                },
                PhoneStateListener.LISTEN_CALL_STATE,
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class StateCallback(private val onState: (Int) -> Unit) : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) = onState(state)
    }
}
