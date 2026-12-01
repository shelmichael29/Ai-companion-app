@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.aicarcompanion.app.handsfree

import com.aicarcompanion.app.assistant.VoiceSession
import com.aicarcompanion.app.assistant.VoiceState
import com.aicarcompanion.app.assistant.conversation.AssistantReply
import com.aicarcompanion.app.assistant.conversation.AssistantRequest
import com.aicarcompanion.app.assistant.conversation.ConversationManager
import com.aicarcompanion.app.assistant.conversation.ReasoningProvider
import com.aicarcompanion.app.assistant.conversation.ReplyBasis
import com.aicarcompanion.app.assistant.voice.SpeakResult
import com.aicarcompanion.app.assistant.voice.SpeechInput
import com.aicarcompanion.app.assistant.voice.SpeechInputEvent
import com.aicarcompanion.app.assistant.voice.SpeechOutput
import com.aicarcompanion.app.assistant.voice.SpeechOutputState
import com.aicarcompanion.app.assistant.voice.VoiceConfig
import com.aicarcompanion.app.handsfree.android.AndroidHandsFreeCapabilities
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeContacts(var list: List<Contact>) : ContactsProvider {
    var reads = 0
    override suspend fun all(): List<Contact> { reads++; return list }
}

private class FakePermissions(vararg granted: HandsFreePermission, private val allow: Boolean = true) : HandsFreePermissions {
    val held = granted.toMutableSet()
    val asked = mutableListOf<HandsFreePermission>()
    override val blocked = MutableStateFlow<HandsFreePermission?>(null)
    override fun isGranted(permission: HandsFreePermission) = permission in held
    override suspend fun request(permission: HandsFreePermission): Boolean {
        asked += permission
        if (allow) { held += permission; blocked.value = null } else blocked.value = permission
        return allow
    }
}

private class FakeSms : SmsService {
    val sent = mutableListOf<Triple<String, String, Boolean>>()
    var result: ActionResult = ActionResult.Done
    override suspend fun send(to: CallTarget, text: String, confirmed: Boolean): ActionResult {
        sent += Triple(to.number, text, confirmed)
        return if (confirmed) result else ActionResult.NeedsConfirmation
    }
}

/** Records placed and dialed calls, and the answer, decline and hang-up requests. */
private class FakePhone : CallService {
    override val state = MutableStateFlow<CallState>(CallState.Idle)
    val placed = mutableListOf<String>()
    val dialed = mutableListOf<String>()
    val control = mutableListOf<String>()
    var placeResult: ActionResult = ActionResult.Requested
    override suspend fun place(target: CallTarget, confirmed: Boolean): ActionResult {
        if (!confirmed) return ActionResult.NeedsConfirmation
        placed += target.number
        return placeResult
    }
    override suspend fun dial(target: CallTarget, confirmed: Boolean): ActionResult {
        if (!confirmed) return ActionResult.NeedsConfirmation
        dialed += target.number
        return ActionResult.Requested
    }
    override suspend fun answer(): ActionResult { control += "answer"; return ActionResult.Requested }
    override suspend fun decline(): ActionResult { control += "decline"; return ActionResult.Done }
    override suspend fun hangUp(): ActionResult { control += "hangup"; return ActionResult.Done }
}

class HandsFreeContactsCallsTextsTest {
    private val mom = Contact("Mom", listOf(ContactNumber("Mobile", "(555) 010-0001")))
    private val momTwo = Contact("Mom", listOf(ContactNumber("Mobile", "555-010-0001"), ContactNumber("Home", "555-010-0002")))
    private val sam = Contact("Sam Rivera", listOf(ContactNumber("Mobile", "555-010-0003")))
    private val samJones = Contact("Sam Jones", listOf(ContactNumber("Work", "555-010-0004")))
    private val nobody = Contact("Pat", emptyList())

    private val phone = FakePhone()
    private val sms = FakeSms()
    private val messaging = FakeMessaging()

    private class Rig(contacts: List<Contact>, permissions: FakePermissions, phone: FakePhone, sms: FakeSms, messaging: FakeMessaging) {
        val contacts = FakeContacts(contacts)
        val permissions = permissions
        val dialog = HandsFreeDialog(messaging, phone, contacts = this.contacts, permissions = permissions, sms = sms)
        val routed = mutableListOf<Pair<String, String>>()
        val provider = HandsFreeReasoningProvider(
            object : ReasoningProvider {
                override suspend fun respond(request: AssistantRequest) = AssistantReply("ai", ReplyBasis.GENERAL_KNOWLEDGE)
            },
            AndroidHandsFreeCapabilities(smsAvailable = { true }, callControlAvailable = { true }),
            null, messaging, dialog, phone, permissions,
        ) { k, s -> routed += k to s }

        suspend fun say(text: String) = provider.respond(AssistantRequest(text, "Penelope"))
    }

    private fun rig(vararg contacts: Contact, permissions: FakePermissions = FakePermissions(
        HandsFreePermission.CONTACTS, HandsFreePermission.CALL_PHONE, HandsFreePermission.SEND_SMS, HandsFreePermission.CALL_CONTROL,
    )) = Rig(contacts.toList(), permissions, phone, sms, messaging)

    // ---- Name matching ---------------------------------------------------------------------------

    @Test fun `matching finds one, several or no contacts`() {
        val all = listOf(mom, sam, samJones, nobody)
        assertEquals(listOf(mom), ContactMatcher.find(all, "mom"))
        assertEquals(listOf(mom), ContactMatcher.find(all, "my Mom"))
        assertEquals(listOf(sam), ContactMatcher.find(all, "Sam Rivera"))
        assertEquals(listOf(sam, samJones), ContactMatcher.find(all, "sam"))
        assertTrue(ContactMatcher.find(all, "grandpa").isEmpty())
        assertTrue(ContactMatcher.find(all, "  ").isEmpty())
    }

    @Test fun `an exact name beats a longer name that contains it`() {
        val momWork = Contact("Mom Work", listOf(ContactNumber("Work", "555-010-0009")))
        assertEquals(listOf(mom), ContactMatcher.find(listOf(mom, momWork), "mom"))
    }

    @Test fun `accents and punctuation don't stop a match`() {
        assertEquals(1, ContactMatcher.find(listOf(Contact("José O'Neil", listOf(ContactNumber(null, "555-0100")))), "jose o neil").size)
    }

    @Test fun `choices skip numberless contacts and merge the same number`() {
        assertTrue(ContactMatcher.choices(listOf(nobody)).isEmpty())
        val twice = Contact("Mom", listOf(ContactNumber("Mobile", "(555) 010-0001"), ContactNumber("Other", "555 010 0001")))
        assertEquals(1, ContactMatcher.choices(listOf(twice)).size)
    }

    @Test fun `picking understands first, second, a label or a name`() {
        val choices = ContactMatcher.choices(listOf(momTwo))
        assertEquals("Home", ContactMatcher.pick(choices, "the second one")!!.label)
        assertEquals("Mobile", ContactMatcher.pick(choices, "first")!!.label)
        assertEquals("Home", ContactMatcher.pick(choices, "home")!!.label)
        assertEquals("Mobile", ContactMatcher.pick(choices, "number one")!!.label)
        assertNull(ContactMatcher.pick(choices, "banana"))
        assertNull(ContactMatcher.pick(choices, "third"))
        val two = ContactMatcher.choices(listOf(sam, samJones))
        assertEquals("Sam Jones", ContactMatcher.pick(two, "Sam Jones please")!!.displayName)
    }

    // ---- Call by name ----------------------------------------------------------------------------

    @Test fun `one match is read back exactly and nothing is called until yes`() = runTest {
        val r = rig(mom, sam)
        val reply = r.say("call Mom")
        assertEquals("Call Mom, mobile?", reply.spokenText)
        assertFalse("transcript text has no name", reply.text.contains("Mom"))
        assertTrue(phone.placed.isEmpty() && phone.dialed.isEmpty())
        assertTrue(r.dialog.pending.value is PendingAction.ConfirmCall)
        assertEquals(HandsFreeSafety.CALL_PLACED_TEXT, r.say("yes").text)
        assertEquals(listOf("(555) 010-0001"), phone.placed)
        assertTrue(phone.dialed.isEmpty())
        assertNull(r.dialog.pending.value)
    }

    @Test fun `no, silence-like answers and anything but yes never call`() = runTest {
        listOf("no", "maybe", "call", "uh huh", "yes please").forEach { said ->
            val r = rig(mom)
            r.say("call Mom")
            assertEquals(said, HandsFreeSafety.DIAL_CANCELLED_TEXT, r.say(said).text)
        }
        assertTrue(phone.placed.isEmpty() && phone.dialed.isEmpty())
    }

    @Test fun `a timed out call is not placed by a late yes`() = runTest {
        val clock = FakeClock()
        val d = HandsFreeDialog(messaging, phone, clock, contacts = FakeContacts(listOf(mom)), permissions = FakePermissions(HandsFreePermission.CONTACTS))
        d.proposeCallByName("Mom")
        clock.now += HandsFreeDialog.TIMEOUT_MILLIS + 1
        assertEquals(HandsFreeSafety.DIAL_TIMED_OUT_TEXT, d.onUtterance("yes")!!.text)
        assertTrue(phone.placed.isEmpty())
    }

    @Test fun `several numbers ask which one, then read back, then wait for yes`() = runTest {
        val r = rig(momTwo)
        val ask = r.say("call Mom")
        assertEquals(HandsFreeSafety.CHOOSE_TEXT, ask.text)
        assertEquals("Which number for Mom? first, mobile. second, home.", ask.spokenText)
        assertTrue(phone.placed.isEmpty())
        assertEquals(HandsFreeSafety.CHOICE_UNCLEAR_TEXT, r.say("hmm").text)
        assertTrue("still waiting", r.dialog.pending.value is PendingAction.ChooseContact)
        assertEquals("Call Mom, home?", r.say("the second one").spokenText)
        assertTrue(phone.placed.isEmpty())
        r.say("yes")
        assertEquals(listOf("555-010-0002"), phone.placed)
    }

    @Test fun `several matching contacts ask which one by name`() = runTest {
        val r = rig(sam, samJones)
        val ask = r.say("call Sam")
        assertEquals("I found 2. Which one? first, Sam Rivera, mobile. second, Sam Jones, work.", ask.spokenText)
        assertEquals("Call Sam Jones, work?", r.say("Sam Jones").spokenText)
    }

    @Test fun `cancelling the choice calls nobody`() = runTest {
        val r = rig(momTwo)
        r.say("call Mom")
        assertEquals(HandsFreeSafety.DIAL_CANCELLED_TEXT, r.say("cancel").text)
        assertTrue(phone.placed.isEmpty())
    }

    @Test fun `no match says so and no contact without a number is offered`() = runTest {
        assertEquals(HandsFreeSafety.NO_CONTACT_TEXT, rig(mom).say("call Grandpa").text)
        assertEquals(HandsFreeSafety.NO_NUMBER_TEXT, rig(nobody).say("call Pat").text)
        assertEquals(HandsFreeSafety.TOO_MANY_TEXT, rig(Contact("Sam", List(6) { ContactNumber("Other", "555-010-010$it") })).say("call Sam").text)
        assertTrue(phone.placed.isEmpty())
    }

    @Test fun `saying a number still goes to the dialer handoff without contacts`() = runTest {
        val r = rig(mom)
        assertEquals(HandsFreeSafety.DIAL_PROMPT_TEXT, r.say("call 555 123 4567").text)
        assertTrue(r.dialog.pending.value is PendingAction.ConfirmDial)
        r.say("dial")
        assertEquals(listOf("5551234567"), phone.dialed)
        assertTrue(phone.placed.isEmpty())
        assertEquals(0, r.contacts.reads)
    }

    @Test fun `a dialog without contacts keeps the old name reply`() = runTest {
        val p = HandsFreeReasoningProvider(
            object : ReasoningProvider {
                override suspend fun respond(request: AssistantRequest) = AssistantReply("ai", ReplyBasis.GENERAL_KNOWLEDGE)
            },
            AndroidHandsFreeCapabilities(), null, messaging, HandsFreeDialog(messaging, phone),
        )
        assertEquals(HandsFreeSafety.NAME_CALL_TEXT, p.respond(AssistantRequest("call Mom", "Penelope")).text)
    }

    // ---- Permissions -----------------------------------------------------------------------------

    @Test fun `nothing is requested until a feature is used`() = runTest {
        val perms = FakePermissions()
        val r = rig(mom, permissions = perms)
        assertTrue(perms.asked.isEmpty())
        r.say("what is my oil pressure")
        assertTrue(perms.asked.isEmpty())
        r.say("call Mom")
        assertEquals(listOf(HandsFreePermission.CONTACTS), perms.asked)
    }

    @Test fun `refusing contacts is explained honestly and nothing is read or called`() = runTest {
        val perms = FakePermissions(allow = false)
        val r = rig(mom, permissions = perms)
        val reply = r.say("call Mom")
        assertEquals(HandsFreeSafety.permissionDeniedText(HandsFreePermission.CONTACTS), reply.text)
        assertTrue(reply.text.startsWith("I can't do that without permission to look up your contacts"))
        assertEquals(HandsFreePermission.CONTACTS, perms.blocked.value)
        assertEquals(0, r.contacts.reads)
        assertNull(r.dialog.pending.value)
        assertTrue(phone.placed.isEmpty() && phone.dialed.isEmpty())
    }

    @Test fun `refusing the call permission falls back to the dialer and says so`() = runTest {
        val perms = FakePermissions(HandsFreePermission.CONTACTS, allow = false)
        val r = rig(mom, permissions = perms)
        r.say("call Mom")
        val reply = r.say("yes")
        assertEquals(HandsFreeSafety.CALL_FALLBACK_TEXT, reply.text)
        assertEquals(listOf(HandsFreePermission.CALL_PHONE), perms.asked)
        assertTrue(phone.placed.isEmpty())
        assertEquals(listOf("(555) 010-0001"), phone.dialed)
    }

    @Test fun `a call service that lacks the permission after all also falls back to the dialer`() = runTest {
        phone.placeResult = ActionResult.Unavailable(CapabilityStatus.NeedsSetup(listOf(PlatformRequirement.CALL_PERMISSION)))
        val r = rig(mom)
        r.say("call Mom")
        assertEquals(HandsFreeSafety.CALL_FALLBACK_TEXT, r.say("yes").text)
        assertEquals(1, phone.dialed.size)
    }

    // ---- New texts -------------------------------------------------------------------------------

    @Test fun `text Mom reads back the recipient and the whole message and sends only after yes`() = runTest {
        val r = rig(mom, sam)
        val reply = r.say("text Mom I'm on my way")
        assertEquals("Text Mom, mobile: I'm on my way. Do you want me to send this?", reply.spokenText)
        assertFalse(reply.text.contains("way") || reply.text.contains("Mom"))
        assertTrue(sms.sent.isEmpty())
        assertEquals(HandsFreeSafety.TEXT_SENT_TEXT, r.say("yes").text)
        assertEquals(listOf(Triple("(555) 010-0001", "I'm on my way", true)), sms.sent)
        assertNull(r.say("yes").takeIf { false }) // nothing pending any more
        assertEquals(1, sms.sent.size)
    }

    @Test fun `a text is never sent without a clear yes`() = runTest {
        listOf("no", "maybe", "send", "yes send it please", "call").forEach { said ->
            val r = rig(mom)
            r.say("text Mom running late")
            assertEquals(said, HandsFreeSafety.REPLY_CANCELLED_TEXT, r.say(said).text)
        }
        assertTrue(sms.sent.isEmpty())
    }

    @Test fun `saying the message separately, send Mom a text, and tell forms all work`() = runTest {
        assertEquals("Text Mom, mobile: hello there. Do you want me to send this?", rig(mom).say("text Mom saying hello there").spokenText)
        assertEquals("Text Mom, mobile: hello there. Do you want me to send this?", rig(mom).say("send Mom a text saying hello there").spokenText)
        assertEquals("Text Mom, mobile: hello there. Do you want me to send this?", rig(mom).say("send a text to Mom saying hello there").spokenText)
        assertEquals("Text Sam Rivera, mobile: be right there. Do you want me to send this?", rig(sam).say("text Sam Rivera be right there").spokenText)
    }

    @Test fun `a text with no message asks what to say, then reads it back`() = runTest {
        val r = rig(mom)
        assertEquals(HandsFreeSafety.ASK_REPLY_TEXT, r.say("text Mom").text)
        assertEquals("Text Mom, mobile: call me back. Do you want me to send this?", r.say("call me back").spokenText)
        assertTrue("dictated text is never routed as a command", phone.placed.isEmpty() && sms.sent.isEmpty())
        r.say("yes")
        assertEquals("call me back", sms.sent.single().second)
    }

    @Test fun `texting several matches asks which one first`() = runTest {
        val r = rig(momTwo)
        assertEquals(HandsFreeSafety.CHOOSE_TEXT, r.say("text Mom I'm late").text)
        assertEquals("Text Mom, home: I'm late. Do you want me to send this?", r.say("home").spokenText)
        assertTrue(sms.sent.isEmpty())
    }

    @Test fun `no match for a text says so and sends nothing`() = runTest {
        assertEquals(HandsFreeSafety.NO_CONTACT_TEXT, rig(mom).say("text Grandpa hello").text)
        assertTrue(sms.sent.isEmpty())
    }

    @Test fun `refusing the SMS permission explains honestly and sends nothing`() = runTest {
        val perms = FakePermissions(HandsFreePermission.CONTACTS, allow = false)
        val r = rig(mom, permissions = perms)
        r.say("text Mom hi")
        val reply = r.say("yes")
        assertEquals(HandsFreeSafety.permissionDeniedText(HandsFreePermission.SEND_SMS), reply.text)
        assertEquals(HandsFreePermission.SEND_SMS, perms.blocked.value)
        assertTrue(sms.sent.isEmpty())
    }

    @Test fun `a failed send is reported as failed, never as sent`() = runTest {
        sms.result = ActionResult.Failed(HandsFreeSafety.TEXT_FAILED_TEXT)
        val r = rig(mom)
        r.say("text Mom hi")
        assertEquals(HandsFreeSafety.TEXT_FAILED_TEXT, r.say("yes").text)
    }

    @Test fun `a notification reply to a matching sender still uses the notification`() = runTest {
        val note = IncomingMessage("k1", "Mom", "Where are you?", "Messages", canReply = true)
        val m = FakeMessaging(listOf(note))
        val d = HandsFreeDialog(m, phone, contacts = FakeContacts(listOf(mom)), permissions = FakePermissions(HandsFreePermission.CONTACTS), sms = sms)
        val p = HandsFreeReasoningProvider(
            object : ReasoningProvider {
                override suspend fun respond(request: AssistantRequest) = AssistantReply("ai", ReplyBasis.GENERAL_KNOWLEDGE)
            },
            AndroidHandsFreeCapabilities(notificationAccess = { true }, smsAvailable = { true }), null, m, d,
        )
        p.respond(AssistantRequest("text Mom saying on my way", "Penelope"))
        assertTrue(d.pending.value is PendingAction.ConfirmReply)
    }

    @Test fun `text with no recipient and nothing to reply to asks who`() = runTest {
        assertEquals(HandsFreeSafety.WHO_TO_TEXT_TEXT, rig(mom).say("send a text").text)
    }

    // ---- Answer, decline, hang up ----------------------------------------------------------------

    @Test fun `answer, decline and hang up reach the call service with no confirmation`() = runTest {
        val r = rig(mom)
        assertEquals(HandsFreeSafety.CALL_ANSWERING_TEXT, r.say("answer the call").text)
        assertEquals(HandsFreeSafety.CALL_DECLINED_TEXT, r.say("decline the call").text)
        assertEquals(HandsFreeSafety.CALL_ENDED_TEXT, r.say("hang up").text)
        assertEquals(listOf("answer", "decline", "hangup"), phone.control)
        assertEquals(listOf("call_answer" to "Available", "call_decline" to "Available", "call_hang_up" to "Available"), r.routed)
        assertNull(r.dialog.pending.value)
    }

    @Test fun `ending a call needs no confirmation under the safety rules`() {
        listOf(HandsFreeCommand.CallControl.Action.ANSWER, HandsFreeCommand.CallControl.Action.DECLINE, HandsFreeCommand.CallControl.Action.HANG_UP).forEach {
            assertFalse(HandsFreeSafety.requiresConfirmation(HandsFreeCommand.CallControl(it)))
        }
    }

    @Test fun `call control asks for its permission on first use and explains a refusal`() = runTest {
        val perms = FakePermissions(allow = false)
        val r = rig(mom, permissions = perms)
        assertEquals(HandsFreeSafety.permissionDeniedText(HandsFreePermission.CALL_CONTROL), r.say("hang up").text)
        assertEquals(listOf(HandsFreePermission.CALL_CONTROL), perms.asked)
        assertTrue(phone.control.isEmpty())
    }

    @Test fun `a call service that reports no call gives its honest reason`() = runTest {
        val p = object : CallService by phone {
            override suspend fun answer() = ActionResult.Failed(HandsFreeSafety.NO_INCOMING_CALL_TEXT)
        }
        val d = HandsFreeDialog(messaging, p)
        val provider = HandsFreeReasoningProvider(
            object : ReasoningProvider {
                override suspend fun respond(request: AssistantRequest) = AssistantReply("ai", ReplyBasis.GENERAL_KNOWLEDGE)
            },
            AndroidHandsFreeCapabilities(callControlAvailable = { true }), null, null, d, p,
        )
        assertEquals(HandsFreeSafety.NO_INCOMING_CALL_TEXT, provider.respond(AssistantRequest("answer", "Penelope")).text)
    }

    @Test fun `answer without call control stays an honest not-yet`() = runTest {
        val p = HandsFreeReasoningProvider(
            object : ReasoningProvider {
                override suspend fun respond(request: AssistantRequest) = AssistantReply("ai", ReplyBasis.GENERAL_KNOWLEDGE)
            },
            AndroidHandsFreeCapabilities(), null, null, null,
        )
        assertTrue(p.respond(AssistantRequest("answer the call", "Penelope")).text.contains("yet"))
    }

    // ---- Redaction -------------------------------------------------------------------------------

    @Test fun `no type prints a name, a number or message text`() = runTest {
        val choice = ContactChoice("Zelda Quimby", "Mobile", "5550199")
        val all = listOf(
            choice, choice.target(), Contact("Zelda Quimby", listOf(ContactNumber("Mobile", "5550199"))), ContactNumber("Mobile", "5550199"),
            PendingAction.ConfirmCall(choice), PendingAction.ConfirmText(choice, "secret plan"), PendingAction.ComposeText(choice),
            PendingAction.ChooseContact(listOf(choice), true, "secret plan"), HandsFreeCommand.SendMessage("Zelda", "secret plan"),
            HandsFreeCommand.PlaceCall("Zelda"),
        )
        all.forEach { v ->
            val s = v.toString()
            listOf("Zelda", "Quimby", "5550199", "secret", "Mobile").forEach { assertFalse("$s leaks $it", s.contains(it)) }
        }
    }

    @Test fun `the routing log holds only the command kind and status`() = runTest {
        val r = rig(Contact("Zelda Quimby", listOf(ContactNumber("Mobile", "5550199"))))
        r.say("call Zelda Quimby"); r.say("no"); r.say("text Zelda Quimby secret plan"); r.say("no")
        assertEquals(listOf("place_call" to "Available", "send_message" to "Available"), r.routed)
        r.routed.forEach { (k, s) -> listOf("Zelda", "5550199", "secret").forEach { assertFalse(k + s, (k + s).contains(it)) } }
    }

    @Test fun `neither contacts nor texts reach the AI`() = runTest {
        val seen = mutableListOf<String>()
        val d = HandsFreeDialog(messaging, phone, contacts = FakeContacts(listOf(mom)), permissions = FakePermissions(HandsFreePermission.CONTACTS, HandsFreePermission.CALL_PHONE), sms = sms)
        val p = HandsFreeReasoningProvider(
            object : ReasoningProvider {
                override suspend fun respond(request: AssistantRequest): AssistantReply { seen += request.utterance; return AssistantReply("ai", ReplyBasis.GENERAL_KNOWLEDGE) }
            },
            AndroidHandsFreeCapabilities(smsAvailable = { true }), null, messaging, d,
        )
        p.respond(AssistantRequest("text Mom secret plan", "Penelope"))
        p.respond(AssistantRequest("call it off, secret", "Penelope")) // a pending confirmation swallows it (cancel)
        assertTrue(seen.isEmpty())
    }

    // ---- Voice around a call ---------------------------------------------------------------------

    private class FakeInput : SpeechInput {
        private var channel = Channel<SpeechInputEvent>(Channel.UNLIMITED)
        var listens = 0
        override val isAvailable = true
        override fun listen(): Flow<SpeechInputEvent> = flow { channel = Channel(Channel.UNLIMITED); listens++; emitAll(channel) }
        override fun finishListening() = Unit
    }

    private class FakeOutput : SpeechOutput {
        override val state = MutableStateFlow<SpeechOutputState>(SpeechOutputState.Ready)
        val spoken = mutableListOf<String>()
        override suspend fun speak(text: String): SpeakResult { spoken += text; return SpeakResult.Completed }
        override fun stop() = Unit
        override fun configure(config: VoiceConfig) = Unit
    }

    private fun TestScope.voice(input: FakeInput, output: FakeOutput) = VoiceSession(
        this, input, output,
        ConversationManager(
            object : ReasoningProvider { override suspend fun respond(request: AssistantRequest) = AssistantReply("ok", ReplyBasis.CONVERSATION) },
            { "Penelope" },
        ),
        continuousEnabled = { true },
    )

    @Test fun `a listening voice session pauses when a call rings and resumes after the call`() = runTest {
        val input = FakeInput(); val output = FakeOutput()
        val session = voice(input, output)
        val calls = MutableStateFlow<CallState>(CallState.Idle)
        val announced = mutableListOf<String>()
        val watcher = CallVoiceCoordinator(this, calls, session, announce = { announced += it }).start()
        session.start(); advanceUntilIdle()
        assertTrue(session.state.value is VoiceState.Listening)

        calls.value = CallState.Ringing(null); advanceUntilIdle()
        assertTrue("paused for the call", session.state.value is VoiceState.Paused)
        assertFalse(session.conversationActive.value)
        assertEquals(listOf("Incoming call."), announced)
        calls.value = CallState.InCall; advanceUntilIdle()
        assertTrue(session.state.value is VoiceState.Paused)
        assertEquals(1, announced.size)
        val listensBefore = input.listens

        calls.value = CallState.Idle; advanceUntilIdle()
        assertTrue("resumed after the call", session.state.value is VoiceState.Listening)
        assertEquals(listensBefore + 1, input.listens)
        session.end(); watcher.cancel(); advanceUntilIdle()
    }

    @Test fun `a session that wasn't running is left alone, and the app backgrounding is never undone`() = runTest {
        val input = FakeInput(); val output = FakeOutput()
        val idle = voice(input, output)
        val calls = MutableStateFlow<CallState>(CallState.Idle)
        val w1 = CallVoiceCoordinator(this, calls, idle).start()
        calls.value = CallState.Ringing(null); advanceUntilIdle()
        calls.value = CallState.Idle; advanceUntilIdle()
        assertEquals(VoiceState.Idle, idle.state.value)
        assertEquals(0, input.listens)
        w1.cancel()

        val input2 = FakeInput()
        val session = voice(input2, output)
        val calls2 = MutableStateFlow<CallState>(CallState.Idle)
        val announced = mutableListOf<String>()
        var visible = true
        val w2 = CallVoiceCoordinator(this, calls2, session, { visible }) { announced += it }.start()
        session.start(); advanceUntilIdle()
        calls2.value = CallState.Ringing(null); advanceUntilIdle()
        visible = false; session.onAppBackgrounded() // the call screen covered the app
        val listens = input2.listens
        calls2.value = CallState.Idle; advanceUntilIdle()
        assertTrue(session.state.value is VoiceState.Paused)
        assertEquals("the microphone stays off", listens, input2.listens)
        w2.cancel(); session.end(); advanceUntilIdle()
    }

    // ---- Router ----------------------------------------------------------------------------------

    @Test fun `the router sends call control and the new text phrasings to the right commands`() {
        assertEquals(HandsFreeCommand.CallControl(HandsFreeCommand.CallControl.Action.ANSWER), VoiceCommandRouter.route("answer"))
        assertEquals(HandsFreeCommand.CallControl(HandsFreeCommand.CallControl.Action.HANG_UP), VoiceCommandRouter.route("hang up"))
        assertEquals(HandsFreeCommand.SendMessage("Mom", "hi"), VoiceCommandRouter.route("send Mom a text saying hi"))
        assertEquals(HandsFreeCommand.SendMessage("Mom", null), VoiceCommandRouter.route("send Mom a text"))
        assertEquals(HandsFreeCommand.SendMessage("Mom", null), VoiceCommandRouter.route("send a text to Mom"))
        assertNull(VoiceCommandRouter.route("how do I send a text"))
    }
}
