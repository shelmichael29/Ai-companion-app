package com.aicarcompanion.app.handsfree

import com.aicarcompanion.app.assistant.conversation.AssistantReply
import com.aicarcompanion.app.assistant.conversation.ReplyBasis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Something waiting for the user's yes. Names, numbers and message text never appear in toString. */
sealed interface PendingAction {
    /** Waiting for the user to say what to reply. */
    data class Reply(
        val messageId: String,
        val recipient: String,
        val appName: String?,
        val conversationId: String? = null,
        val groupTitle: String? = null,
    ) : PendingAction {
        override fun toString() = "PendingAction.Reply(redacted)"
    }
    /** Read back; waiting for yes or no. */
    data class ConfirmReply(
        val messageId: String,
        val recipient: String,
        val text: String,
        val appName: String? = null,
        val conversationId: String? = null,
        val groupTitle: String? = null,
    ) : PendingAction {
        override fun toString() = "PendingAction.ConfirmReply(redacted)"
    }
    data class ConfirmDial(val target: CallTarget) : PendingAction {
        override fun toString() = "PendingAction.ConfirmDial(redacted)"
    }
    /** Several matches or numbers: waiting for the user to say which. [text] is the dictated message for a text. */
    data class ChooseContact(val choices: List<ContactChoice>, val forText: Boolean, val text: String? = null) : PendingAction {
        override fun toString() = "PendingAction.ChooseContact(redacted)"
    }
    /** "Call Mom, mobile?" Waiting for yes. Placing the call needs the call permission (else the dialer opens). */
    data class ConfirmCall(val choice: ContactChoice) : PendingAction {
        override fun toString() = "PendingAction.ConfirmCall(redacted)"
    }
    /** A new text to [choice]: waiting for the user to say what to write. */
    data class ComposeText(val choice: ContactChoice) : PendingAction {
        override fun toString() = "PendingAction.ComposeText(redacted)"
    }
    /** The new text, read back in full; waiting for yes. */
    data class ConfirmText(val choice: ContactChoice, val text: String) : PendingAction {
        override fun toString() = "PendingAction.ConfirmText(redacted)"
    }
}

/**
 * The one confirmation state machine for sending a reply or dialing. Voice ("yes") and the Drive
 * screen's Send/Cancel buttons both go through it, so nothing is sent without a clear yes, and
 * only once. Anything that isn't a clear yes cancels. It has no Android code.
 *
 * A confirmation that times out is remembered for a short while, so a late "yes" gets "that timed
 * out" instead of being treated as ordinary speech (which would reach the AI).
 */
class HandsFreeDialog(
    private val messaging: MessagingService,
    private val calls: CallService,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMillis: Long = TIMEOUT_MILLIS,
    private val contacts: ContactsProvider? = null,
    private val permissions: HandsFreePermissions? = null,
    private val sms: SmsService? = null,
) {
    /** Calling or texting someone by name needs contacts and the permission flow. */
    val canLookUpContacts: Boolean get() = contacts != null && permissions != null
    val canText: Boolean get() = canLookUpContacts && sms != null

    private val lock = Any()
    private val _pending = MutableStateFlow<PendingAction?>(null)
    val pending: StateFlow<PendingAction?> = _pending.asStateFlow()
    private var proposedAt = 0L
    private var askPromptWords: Set<String> = emptySet()
    private var expired: PendingAction? = null
    private var expiredAt = 0L

    /** Starts a dial confirmation. Returns what Penelope says. */
    fun proposeDial(target: CallTarget): AssistantReply {
        set(PendingAction.ConfirmDial(target))
        return reply(HandsFreeSafety.DIAL_PROMPT_TEXT, HandsFreeSafety.dialPrompt(target))
    }

    /** Starts a reply. With [text] it goes straight to the read-back; without, Penelope asks what to say. */
    fun proposeReply(message: IncomingMessage, text: String?): AssistantReply {
        if (text.isNullOrBlank()) {
            val ask = HandsFreeSafety.askReplyPrompt(message.senderDisplayName, message.groupTitle)
            set(PendingAction.Reply(message.id, message.senderDisplayName, message.appName, message.conversationId, message.groupTitle), ask)
            return reply(HandsFreeSafety.ASK_REPLY_TEXT, ask)
        }
        val clean = text.trim()
        set(PendingAction.ConfirmReply(message.id, message.senderDisplayName, clean, message.appName, message.conversationId, message.groupTitle))
        return reply(HandsFreeSafety.CONFIRM_REPLY_TEXT, HandsFreeSafety.confirmReplyPrompt(message.senderDisplayName, clean, message.groupTitle))
    }

    /** "Call Mom": asks for the contacts permission on first use, then matches the name. Returns what Penelope says. */
    suspend fun proposeCallByName(spoken: String): AssistantReply {
        val matches = lookUp(spoken) ?: return deniedOr(HandsFreePermission.CONTACTS)
        return resolve(matches, forText = false, text = null)
    }

    /**
     * "Text Mom I'm on my way": the contact is the longest leading run of words that matches a
     * name (up to four words); the rest is the message, unless [body] was dictated separately.
     */
    suspend fun proposeTextByName(phrase: String, body: String?): AssistantReply {
        if (permissions?.isGranted(HandsFreePermission.CONTACTS) != true && permissions?.request(HandsFreePermission.CONTACTS) != true) {
            return deniedOr(HandsFreePermission.CONTACTS)
        }
        val all = contacts?.all().orEmpty()
        val words = phrase.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val maxName = if (body != null) words.size else minOf(words.size, MAX_NAME_WORDS)
        for (k in maxName downTo 1) {
            val matches = ContactMatcher.find(all, words.take(k).joinToString(" "))
            if (matches.isEmpty()) continue
            val text = (body ?: words.drop(k).joinToString(" ")).trim().ifBlank { null }
            return resolve(matches, forText = true, text = text)
        }
        return reply(HandsFreeSafety.NO_CONTACT_TEXT)
    }

    private suspend fun lookUp(spoken: String): List<Contact>? {
        val p = permissions ?: return null
        if (!p.isGranted(HandsFreePermission.CONTACTS) && !p.request(HandsFreePermission.CONTACTS)) return null
        return ContactMatcher.find(contacts?.all().orEmpty(), spoken)
    }

    private fun deniedOr(permission: HandsFreePermission) = reply(HandsFreeSafety.permissionDeniedText(permission))

    private fun resolve(matches: List<Contact>, forText: Boolean, text: String?): AssistantReply {
        if (matches.isEmpty()) return reply(HandsFreeSafety.NO_CONTACT_TEXT)
        val choices = ContactMatcher.choices(matches)
        return when {
            choices.isEmpty() -> reply(HandsFreeSafety.NO_NUMBER_TEXT)
            choices.size > ContactMatcher.MAX_CHOICES -> reply(HandsFreeSafety.TOO_MANY_TEXT)
            choices.size == 1 -> proceed(choices.single(), forText, text)
            else -> {
                val prompt = HandsFreeSafety.choosePrompt(choices)
                set(PendingAction.ChooseContact(choices, forText, text), prompt)
                reply(HandsFreeSafety.CHOOSE_TEXT, prompt)
            }
        }
    }

    private fun proceed(choice: ContactChoice, forText: Boolean, text: String?): AssistantReply = when {
        !forText -> {
            set(PendingAction.ConfirmCall(choice))
            reply(HandsFreeSafety.CALL_PROMPT_TEXT, HandsFreeSafety.callPrompt(choice.displayName, choice.label))
        }
        text.isNullOrBlank() -> {
            val ask = HandsFreeSafety.askReplyPrompt(choice.displayName)
            set(PendingAction.ComposeText(choice), ask)
            reply(HandsFreeSafety.ASK_REPLY_TEXT, ask)
        }
        else -> confirmText(choice, text.trim())
    }

    private fun confirmText(choice: ContactChoice, text: String): AssistantReply {
        set(PendingAction.ConfirmText(choice, text))
        return reply(HandsFreeSafety.CONFIRM_REPLY_TEXT, HandsFreeSafety.textPrompt(choice.displayName, choice.label, text))
    }

    /**
     * Handles what the user said while something is pending (or just timed out). Returns null if
     * nothing is pending (the utterance is for the normal router). While pending, nothing reaches the AI.
     */
    suspend fun onUtterance(utterance: String): AssistantReply? {
        val (current, timedOut) = synchronized(lock) {
            expireLocked()
            val c = _pending.value
            val late = if (c == null && expired != null && clock() - expiredAt <= EXPIRED_WINDOW_MILLIS) expired else null
            expired = null
            c to late
        }
        if (current == null) {
            return timedOut?.let { reply(if (isCall(it)) HandsFreeSafety.DIAL_TIMED_OUT_TEXT else HandsFreeSafety.REPLY_TIMED_OUT_TEXT) }
        }
        return when (current) {
            is PendingAction.Reply -> {
                if (HandsFreeSafety.isCancel(utterance)) return cancel()
                val text = utterance.trim()
                // Penelope hearing her own question ("What would you like to say to Sarah?") isn't a reply.
                if (words(text).all { it in askPromptWords }) {
                    return reply(HandsFreeSafety.NEED_REPLY_WORDS_TEXT, HandsFreeSafety.askReplyPrompt(current.recipient, current.groupTitle))
                        .also { set(current, keepWords = true) }
                }
                set(PendingAction.ConfirmReply(current.messageId, current.recipient, text, current.appName, current.conversationId, current.groupTitle))
                reply(HandsFreeSafety.CONFIRM_REPLY_TEXT, HandsFreeSafety.confirmReplyPrompt(current.recipient, text, current.groupTitle))
            }
            is PendingAction.ConfirmReply -> if (HandsFreeSafety.isAffirmative(utterance, forDial = false)) confirm() else cancel()
            is PendingAction.ConfirmDial -> if (HandsFreeSafety.isAffirmative(utterance, forDial = true)) confirm() else cancel()
            is PendingAction.ConfirmCall -> if (HandsFreeSafety.isAffirmative(utterance, forDial = true)) confirm() else cancel()
            is PendingAction.ConfirmText -> if (HandsFreeSafety.isAffirmative(utterance, forDial = false)) confirm() else cancel()
            is PendingAction.ChooseContact -> {
                if (HandsFreeSafety.isCancel(utterance)) return cancel()
                val picked = ContactMatcher.pick(current.choices, utterance)
                    ?: return reply(HandsFreeSafety.CHOICE_UNCLEAR_TEXT).also { set(current, keepWords = true) }
                proceed(picked, current.forText, current.text)
            }
            is PendingAction.ComposeText -> {
                if (HandsFreeSafety.isCancel(utterance)) return cancel()
                val text = utterance.trim()
                if (words(text).all { it in askPromptWords }) {
                    return reply(HandsFreeSafety.NEED_REPLY_WORDS_TEXT, HandsFreeSafety.askReplyPrompt(current.choice.displayName))
                        .also { set(current, keepWords = true) }
                }
                confirmText(current.choice, text)
            }
        }
    }

    /** The user confirmed (said yes or tapped Send/Dial). Calls the service once, then clears. */
    suspend fun confirm(): AssistantReply {
        val action = take() ?: return reply(HandsFreeSafety.NOTHING_PENDING_TEXT)
        return when (action) {
            is PendingAction.Reply -> reply(HandsFreeSafety.NOTHING_PENDING_TEXT)
            is PendingAction.ConfirmDial -> when (val r = calls.dial(action.target, confirmed = true)) {
                ActionResult.Requested, ActionResult.Done -> reply(HandsFreeSafety.DIAL_OPENED_TEXT)
                is ActionResult.Failed -> reply(r.reason)
                else -> reply(HandsFreeSafety.DIAL_FAILED_TEXT)
            }
            is PendingAction.ChooseContact, is PendingAction.ComposeText -> reply(HandsFreeSafety.NOTHING_PENDING_TEXT)
            is PendingAction.ConfirmCall -> placeCall(action.choice)
            is PendingAction.ConfirmText -> sendText(action.choice, action.text)
            is PendingAction.ConfirmReply -> {
                // Only the same conversation: the notification under this key may now be someone else's.
                val message = messaging.unread().firstOrNull {
                    it.id == action.messageId && it.canReply && (action.conversationId == null || it.conversationId == action.conversationId)
                } ?: return reply(HandsFreeSafety.REPLY_GONE_TEXT)
                when (val r = messaging.reply(message, action.text, confirmed = true)) {
                    ActionResult.Requested, ActionResult.Done -> reply(HandsFreeSafety.replySentText(action.appName))
                    is ActionResult.Failed -> reply(r.reason)
                    else -> reply(HandsFreeSafety.REPLY_GONE_TEXT)
                }
            }
        }
    }

    /** Calls the person; without the call permission the dialer opens instead, and Penelope says so. */
    private suspend fun placeCall(choice: ContactChoice): AssistantReply {
        val target = choice.target()
        val allowed = permissions == null || permissions.isGranted(HandsFreePermission.CALL_PHONE) || permissions.request(HandsFreePermission.CALL_PHONE)
        if (allowed) {
            when (val r = calls.place(target, confirmed = true)) {
                ActionResult.Requested, ActionResult.Done -> return reply(HandsFreeSafety.CALL_PLACED_TEXT)
                is ActionResult.Failed -> return reply(r.reason)
                else -> Unit // no permission after all: fall back below
            }
        }
        return when (val r = calls.dial(target, confirmed = true)) {
            ActionResult.Requested, ActionResult.Done -> reply(HandsFreeSafety.CALL_FALLBACK_TEXT)
            is ActionResult.Failed -> reply(r.reason)
            else -> reply(HandsFreeSafety.DIAL_FAILED_TEXT)
        }
    }

    private suspend fun sendText(choice: ContactChoice, text: String): AssistantReply {
        val service = sms ?: return reply(HandsFreeSafety.TEXT_FAILED_TEXT)
        if (permissions != null && !permissions.isGranted(HandsFreePermission.SEND_SMS) && !permissions.request(HandsFreePermission.SEND_SMS)) {
            return deniedOr(HandsFreePermission.SEND_SMS)
        }
        return when (val r = service.send(choice.target(), text, confirmed = true)) {
            ActionResult.Requested, ActionResult.Done -> reply(HandsFreeSafety.TEXT_SENT_TEXT)
            is ActionResult.Failed -> reply(r.reason)
            is ActionResult.Unavailable -> deniedOr(HandsFreePermission.SEND_SMS)
            ActionResult.NeedsConfirmation -> reply(HandsFreeSafety.TEXT_FAILED_TEXT)
        }
    }

    /** The user said no or tapped Cancel. */
    fun cancel(): AssistantReply {
        val action = take() ?: return reply(HandsFreeSafety.NOTHING_PENDING_TEXT)
        return reply(
            when (action) {
                is PendingAction.ConfirmDial, is PendingAction.ConfirmCall -> HandsFreeSafety.DIAL_CANCELLED_TEXT
                is PendingAction.ChooseContact -> if (action.forText) HandsFreeSafety.REPLY_CANCELLED_TEXT else HandsFreeSafety.DIAL_CANCELLED_TEXT
                else -> HandsFreeSafety.REPLY_CANCELLED_TEXT
            },
        )
    }

    /** Drops a pending action that has waited too long. Safe to call often. */
    fun expireIfStale() = synchronized(lock) { expireLocked() }

    /** Clears everything (a new conversation, or the app leaving the foreground). */
    fun reset() = synchronized(lock) {
        _pending.value = null
        expired = null
    }

    private fun expireLocked() {
        val current = _pending.value
        if (current != null && clock() - proposedAt > timeoutMillis) {
            _pending.value = null
            expired = current
            expiredAt = clock()
        }
    }

    private fun set(action: PendingAction, askPrompt: String? = null, keepWords: Boolean = false) = synchronized(lock) {
        _pending.value = action
        proposedAt = clock()
        expired = null
        if (!keepWords) askPromptWords = askPrompt?.let(::words).orEmpty()
    }

    private fun take(): PendingAction? = synchronized(lock) {
        expireLocked()
        val current = _pending.value
        _pending.value = null
        current
    }

    private fun isCall(a: PendingAction) =
        a is PendingAction.ConfirmDial || a is PendingAction.ConfirmCall || (a is PendingAction.ChooseContact && !a.forText)

    private fun words(text: String): Set<String> =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }.toSet()

    private fun reply(text: String, spoken: String = text) = AssistantReply(text, ReplyBasis.CONVERSATION, spokenText = spoken)

    companion object {
        const val TIMEOUT_MILLIS = 30_000L
        /** How long after a timeout a late "yes" still gets "that timed out". */
        const val EXPIRED_WINDOW_MILLIS = 60_000L
        private const val MAX_NAME_WORDS = 4
    }
}
