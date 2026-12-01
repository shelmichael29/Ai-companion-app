package com.aicarcompanion.app.handsfree.android

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.aicarcompanion.app.handsfree.ActionResult
import com.aicarcompanion.app.handsfree.CallTarget
import com.aicarcompanion.app.handsfree.CapabilityStatus
import com.aicarcompanion.app.handsfree.HandsFreeSafety
import com.aicarcompanion.app.handsfree.PlatformRequirement
import com.aicarcompanion.app.handsfree.SmsService
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** The platform half of sending a text, so splitting and refusing without confirmation are testable. */
interface SmsGateway {
    /** Splits [text] into message parts ([SmsManager.divideMessage]). */
    fun divide(text: String): List<String>
    /** Sends every part to [number]; true only if the system accepted all of them. */
    suspend fun send(number: String, parts: List<String>): Boolean
}

/**
 * New text messages with [SmsManager] (needs SEND_SMS). Sends only when [confirmed] is true, i.e.
 * Penelope read the recipient and the full message back and the user said yes. Long messages are
 * divided into parts. The text and number are never logged or stored.
 */
class AndroidSmsService(
    private val gateway: SmsGateway,
    private val granted: () -> Boolean,
) : SmsService {
    override suspend fun send(to: CallTarget, text: String, confirmed: Boolean): ActionResult {
        if (!confirmed) return ActionResult.NeedsConfirmation
        val number = to.number.filter { it.isDigit() || it == '+' }
        if (number.none { it.isDigit() } || text.isBlank()) return ActionResult.Failed(HandsFreeSafety.TEXT_FAILED_TEXT)
        if (!granted()) return ActionResult.Unavailable(CapabilityStatus.NeedsSetup(listOf(PlatformRequirement.SMS_PERMISSION)))
        val parts = gateway.divide(text).ifEmpty { listOf(text) }
        return if (gateway.send(number, parts)) ActionResult.Done else ActionResult.Failed(HandsFreeSafety.TEXT_FAILED_TEXT)
    }

    companion object {
        fun create(context: Context): AndroidSmsService = AndroidSmsService(SystemSmsGateway(context)) {
            context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        }
    }
}

/** Sends through the system [SmsManager] and waits for each part's "sent" result (not delivery). */
class SystemSmsGateway(private val context: Context, private val timeoutMillis: Long = 30_000L) : SmsGateway {
    private val sms: SmsManager
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }

    override fun divide(text: String): List<String> = sms.divideMessage(text)

    override suspend fun send(number: String, parts: List<String>): Boolean {
        val action = "${context.packageName}.SMS_SENT.${UUID.randomUUID()}"
        val remaining = AtomicInteger(parts.size)
        val allOk = java.util.concurrent.atomic.AtomicBoolean(true)
        var receiver: BroadcastReceiver? = null
        try {
            val result = withTimeoutOrNull(timeoutMillis) {
                suspendCancellableCoroutine { cont ->
                    receiver = object : BroadcastReceiver() {
                        override fun onReceive(c: Context?, intent: Intent?) {
                            if (resultCode != Activity.RESULT_OK) allOk.set(false)
                            if (remaining.decrementAndGet() == 0 && cont.isActive) cont.resume(allOk.get())
                        }
                    }
                    ContextCompat.registerReceiver(context, receiver!!, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
                    val intents = ArrayList(
                        parts.indices.map {
                            PendingIntent.getBroadcast(
                                context, it, Intent(action).setPackage(context.packageName),
                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                            )
                        },
                    )
                    try {
                        sms.sendMultipartTextMessage(number, null, ArrayList(parts), intents, null)
                    } catch (_: SecurityException) {
                        cont.resume(false)
                    } catch (_: IllegalArgumentException) {
                        cont.resume(false)
                    }
                }
            }
            return result == true
        } finally {
            receiver?.let { runCatching { context.unregisterReceiver(it) } }
        }
    }
}
