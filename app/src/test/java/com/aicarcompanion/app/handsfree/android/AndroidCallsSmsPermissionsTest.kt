package com.aicarcompanion.app.handsfree.android

import android.Manifest
import android.app.Application
import android.content.Intent
import android.telephony.TelephonyManager
import com.aicarcompanion.app.handsfree.ActionResult
import com.aicarcompanion.app.handsfree.CallState
import com.aicarcompanion.app.handsfree.CallTarget
import com.aicarcompanion.app.handsfree.CapabilityStatus
import com.aicarcompanion.app.handsfree.HandsFreeCapability
import com.aicarcompanion.app.handsfree.HandsFreePermission
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AndroidCallsSmsPermissionsTest {
    private val app = RuntimeEnvironment.getApplication()

    private class FakeTelecom : TelecomActions {
        var accepted = 0
        var ended = 0
        var endResult = true
        override fun acceptRinging() { accepted++ }
        override fun endCall(): Boolean { ended++; return endResult }
    }

    private class FakeMonitor : CallStateMonitor {
        var push: ((Int) -> Unit)? = null
        override fun start(onState: (Int) -> Unit) { push = onState }
    }

    private val telecom = FakeTelecom()
    private val monitor = FakeMonitor()
    private val held = mutableSetOf<String>()
    private fun service() = AndroidCallService(app, telecom, monitor) { it in held }

    // ---- Place a call ----------------------------------------------------------------------------

    @Test fun `place needs confirmation, then uses ACTION_CALL with the permission`() = runTest {
        held += Manifest.permission.CALL_PHONE
        val s = service()
        assertEquals(ActionResult.NeedsConfirmation, s.place(CallTarget("Sam", "5550100"), confirmed = false))
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(ActionResult.Requested, s.place(CallTarget(null, "(555) 010-0123"), confirmed = true))
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CALL, intent.action)
        assertEquals("tel:5550100123", intent.dataString)
    }

    @Test fun `place without the call permission starts nothing and reports Unavailable so the dialer can be used`() = runTest {
        val r = service().place(CallTarget(null, "5550100"), confirmed = true)
        assertTrue(r is ActionResult.Unavailable)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    // ---- Answer, decline, hang up ----------------------------------------------------------------

    @Test fun `answer, decline and hang up need the answer-calls permission and touch nothing without it`() = runTest {
        val s = service()
        assertTrue(s.answer() is ActionResult.Unavailable)
        assertTrue(s.decline() is ActionResult.Unavailable)
        assertTrue(s.hangUp() is ActionResult.Unavailable)
        assertEquals(0, telecom.accepted + telecom.ended)
    }

    @Test fun `with the permission they reach Telecom`() = runTest {
        held += Manifest.permission.ANSWER_PHONE_CALLS
        val s = service()
        assertEquals(ActionResult.Requested, s.answer())
        assertEquals(1, telecom.accepted)
        assertEquals(ActionResult.Done, s.decline())
        assertEquals(ActionResult.Done, s.hangUp())
        assertEquals(2, telecom.ended)
        telecom.endResult = false
        assertTrue(s.hangUp() is ActionResult.Failed)
    }

    @Test fun `once call state is known, answer and hang up say when there is nothing to act on`() = runTest {
        held += Manifest.permission.ANSWER_PHONE_CALLS
        held += Manifest.permission.READ_PHONE_STATE
        val s = service()
        s.startMonitoring()
        monitor.push!!(TelephonyManager.CALL_STATE_IDLE)
        assertTrue(s.answer() is ActionResult.Failed)
        assertTrue(s.decline() is ActionResult.Failed)
        assertTrue(s.hangUp() is ActionResult.Failed)
        assertEquals(0, telecom.accepted + telecom.ended)

        monitor.push!!(TelephonyManager.CALL_STATE_RINGING)
        assertTrue(s.state.value is CallState.Ringing)
        assertEquals(ActionResult.Requested, s.answer())
        monitor.push!!(TelephonyManager.CALL_STATE_OFFHOOK)
        assertEquals(CallState.InCall, s.state.value)
        assertEquals(ActionResult.Done, s.hangUp())
        monitor.push!!(TelephonyManager.CALL_STATE_IDLE)
        assertEquals(CallState.Idle, s.state.value)
    }

    @Test fun `call state is not watched without the phone-state permission, and ringing carries no number`() {
        val s = service()
        s.startMonitoring()
        assertNull(monitor.push)
        assertEquals("Ringing(redacted)", CallState.Ringing("Someone").toString())
        assertNull((CallState.Ringing(null)).callerDisplayName)
    }

    // ---- Capabilities ----------------------------------------------------------------------------

    @Test fun `call control and new texts are available only on phones with telephony`() {
        val tablet = AndroidHandsFreeCapabilities()
        val phone = AndroidHandsFreeCapabilities(smsAvailable = { true }, callControlAvailable = { true })
        assertEquals(CapabilityStatus.NotImplemented, tablet.status(HandsFreeCapability.ANSWER_CALLS))
        assertEquals(CapabilityStatus.Available, phone.status(HandsFreeCapability.ANSWER_CALLS))
        assertTrue(tablet.status(HandsFreeCapability.SEND_MESSAGES) is CapabilityStatus.NeedsSetup)
        assertEquals(CapabilityStatus.Available, phone.status(HandsFreeCapability.SEND_MESSAGES))
        assertTrue("reading messages still needs notification access", phone.status(HandsFreeCapability.READ_MESSAGES) is CapabilityStatus.NeedsSetup)
    }

    // ---- SMS -------------------------------------------------------------------------------------

    private class FakeGateway(var ok: Boolean = true) : SmsGateway {
        val sentParts = mutableListOf<Pair<String, List<String>>>()
        override fun divide(text: String) = text.chunked(160)
        override suspend fun send(number: String, parts: List<String>): Boolean { sentParts += number to parts; return ok }
    }

    @Test fun `an unconfirmed text is refused and sends nothing`() = runTest {
        val g = FakeGateway()
        assertEquals(ActionResult.NeedsConfirmation, AndroidSmsService(g) { true }.send(CallTarget("Mom", "5550100"), "hi", confirmed = false))
        assertTrue(g.sentParts.isEmpty())
    }

    @Test fun `a confirmed text is sent once to the cleaned number`() = runTest {
        val g = FakeGateway()
        assertEquals(ActionResult.Done, AndroidSmsService(g) { true }.send(CallTarget("Mom", "(555) 010-0100"), "I'm on my way", confirmed = true))
        assertEquals(listOf("5550100100" to listOf("I'm on my way")), g.sentParts)
    }

    @Test fun `a long text is split into parts and every part is sent`() = runTest {
        val g = FakeGateway()
        val long = "a".repeat(400)
        AndroidSmsService(g) { true }.send(CallTarget(null, "5550100"), long, confirmed = true)
        val parts = g.sentParts.single().second
        assertEquals(3, parts.size)
        assertEquals(long, parts.joinToString(""))
    }

    @Test fun `without the SMS permission, with a failed send or bad input nothing false is reported`() = runTest {
        val g = FakeGateway()
        assertTrue(AndroidSmsService(g) { false }.send(CallTarget(null, "5550100"), "hi", confirmed = true) is ActionResult.Unavailable)
        assertTrue(AndroidSmsService(g) { true }.send(CallTarget(null, "abc"), "hi", confirmed = true) is ActionResult.Failed)
        assertTrue(AndroidSmsService(g) { true }.send(CallTarget(null, "5550100"), "  ", confirmed = true) is ActionResult.Failed)
        assertTrue(g.sentParts.isEmpty())
        val failing = FakeGateway(ok = false)
        assertTrue(AndroidSmsService(failing) { true }.send(CallTarget(null, "5550100"), "hi", confirmed = true) is ActionResult.Failed)
    }

    // ---- Permissions -----------------------------------------------------------------------------

    @Test fun `each feature maps to the permissions it needs, and nothing is asked when constructed`() {
        assertEquals(listOf(Manifest.permission.READ_CONTACTS), AndroidHandsFreePermissions.manifestPermissions(HandsFreePermission.CONTACTS))
        assertEquals(listOf(Manifest.permission.CALL_PHONE), AndroidHandsFreePermissions.manifestPermissions(HandsFreePermission.CALL_PHONE))
        assertEquals(listOf(Manifest.permission.SEND_SMS), AndroidHandsFreePermissions.manifestPermissions(HandsFreePermission.SEND_SMS))
        assertEquals(
            listOf(Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE),
            AndroidHandsFreePermissions.manifestPermissions(HandsFreePermission.CALL_CONTROL),
        )
        val perms = AndroidHandsFreePermissions(app, PermissionRequestBridge())
        HandsFreePermission.entries.forEach { assertFalse(perms.isGranted(it)) }
        assertNull(perms.blocked.value) // constructing and checking never prompt or mark anything
    }

    @Test fun `a request with no visible screen fails at once and marks the permission blocked`() = runTest {
        val perms = AndroidHandsFreePermissions(app, PermissionRequestBridge())
        assertFalse(perms.isGranted(HandsFreePermission.CONTACTS))
        assertFalse(perms.request(HandsFreePermission.CONTACTS))
        assertEquals(HandsFreePermission.CONTACTS, perms.blocked.value)
    }

    @Test fun `a request is shown with its rationale and a grant clears the block and starts the feature`() = runTest {
        val bridge = PermissionRequestBridge()
        val granted = mutableListOf<HandsFreePermission>()
        val perms = AndroidHandsFreePermissions(app, bridge, { "Jasmine Carter" }) { granted += it }
        var rationale: String? = null
        val watcher = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            bridge.requests.collect { request ->
                rationale = request.rationale
                shadowOf(app).grantPermissions(*request.permissions.toTypedArray())
                request.result.complete(true)
            }
        }
        assertTrue(perms.request(HandsFreePermission.SEND_SMS))
        watcher.cancel()
        assertEquals(HandsFreePermission.SEND_SMS.rationale("Jasmine Carter"), rationale)
        assertTrue("the user's assistant name is used", rationale!!.startsWith("Jasmine Carter "))
        assertNull(perms.blocked.value)
        assertEquals(listOf(HandsFreePermission.SEND_SMS), granted)
    }

    @Test fun `contacts are empty without the permission`() = runTest {
        assertTrue(AndroidContactsProvider(app).all().isEmpty())
    }
}
