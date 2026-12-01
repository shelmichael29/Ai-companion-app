package com.aicarcompanion.app.assistant.persona

import com.aicarcompanion.app.data.local.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Owner decision 2026-12-01: the "janay_latrice" profile is shown and introduces itself as
 * "Jasmine Carter". Only the name changed: the stored id, voice, voice slot and personality stay.
 */
class JasmineCarterRenameTest {
    private val p = AssistantProfiles.all.single { it.id == "janay_latrice" }

    @Test fun `the profile keeps its id, voice and personality and only changes its name`() {
        assertEquals("Jasmine Carter", p.name)
        assertEquals(VoiceGender.FEMALE, p.voiceGender)
        assertEquals(1, p.voiceSlot)
        assertEquals("Affectionate, reassuring, playful", p.summary)
        assertEquals("Be affectionate and reassuring, with a playful touch; make the user feel looked after.", p.instruction)
        assertEquals(ReplyLength.STANDARD, p.length)
        assertEquals(Humor.PLAYFUL, p.humor)
    }

    @Test fun `a user who already chose this profile keeps it and now hears the new name`() {
        val s = AppSettings(assistantProfileId = "janay_latrice")
        assertEquals("janay_latrice", s.profile.id)
        assertEquals("Jasmine Carter", s.assistantName)
    }

    @Test fun `a custom name the user typed is never replaced`() {
        assertEquals("Janay-Latrice", AppSettings(assistantProfileId = "janay_latrice", customName = "Janay-Latrice").assistantName)
    }
}
