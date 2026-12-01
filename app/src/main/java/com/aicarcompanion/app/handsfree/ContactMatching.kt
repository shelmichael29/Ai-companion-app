package com.aicarcompanion.app.handsfree

import java.text.Normalizer

/** One number Penelope could call or text. Name, label and number stay in memory only. */
data class ContactChoice(val displayName: String, val label: String?, val number: String) {
    override fun toString() = "ContactChoice(redacted)"
    fun target() = CallTarget(displayName, number)
}

/**
 * Matches what the user said against contact display names, and which of several matches they
 * meant. Pure Kotlin. Nothing here logs or keeps names.
 */
object ContactMatcher {
    const val MAX_CHOICES = 5

    private val ORDINALS = mapOf(
        "first" to 0, "second" to 1, "third" to 2, "fourth" to 3, "fifth" to 4,
        "1" to 0, "2" to 1, "3" to 2, "4" to 3, "5" to 4,
        "two" to 1, "three" to 2, "four" to 3, "five" to 4,
    )

    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** An exact name match wins; otherwise every contact whose name contains all the spoken words. */
    fun find(contacts: List<Contact>, spoken: String): List<Contact> {
        val query = normalize(spoken).removePrefix("my ").trim()
        if (query.isEmpty()) return emptyList()
        val exact = contacts.filter { normalize(it.displayName) == query }
        if (exact.isNotEmpty()) return exact
        val words = query.split(' ')
        return contacts.filter { c -> normalize(c.displayName).split(' ').toSet().containsAll(words) }
    }

    /** Every number of every matching contact (same number twice for one contact counts once). */
    fun choices(matches: List<Contact>): List<ContactChoice> = matches.flatMap { c ->
        c.numbers.filter { n -> n.number.any(Char::isDigit) }
            .distinctBy { n -> n.number.filter(Char::isDigit) }
            .map { n -> ContactChoice(c.displayName, n.label?.takeIf(String::isNotBlank), n.number) }
    }

    /** Which choice the user meant ("the second one", "mobile", "Mom Smith"), or null if unclear. */
    fun pick(choices: List<ContactChoice>, utterance: String): ContactChoice? {
        val said = normalize(utterance)
        val words = said.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val ordinal = words.firstNotNullOfOrNull { ORDINALS[it] }
            ?: if ("one" in words) 0 else null
        if (ordinal != null) return choices.getOrNull(ordinal)
        var left = choices
        var narrowed = false
        val byName = left.filter { said.contains(normalize(it.displayName)) }
        if (byName.isNotEmpty() && byName.size < left.size) { left = byName; narrowed = true }
        val byLabel = left.filter { c -> c.label != null && normalize(c.label).split(' ').all { it in words } }
        if (byLabel.isNotEmpty() && byLabel.size < left.size) { left = byLabel; narrowed = true }
        return left.singleOrNull()?.takeIf { narrowed }
    }
}
