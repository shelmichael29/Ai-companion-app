package com.aicarcompanion.app.diagnostics.obd

/** Why a Mode 07 or Mode 0A read gave no list. Never shown as "no codes". */
enum class CodeSetFailure(val words: String) {
    NO_ANSWER("no answer in time"),
    ADAPTER_ERROR("the adapter or vehicle reported an error"),
    UNEXPECTED("an unexpected answer"),
}

/**
 * The outcome of asking for one set of codes (pending via Mode 07, permanent via Mode 0A).
 * An empty [Read] means the car answered and listed none. [Unsupported] and [Failed] never do.
 */
sealed interface CodeSetRead {
    data class Read(val codes: List<String>) : CodeSetRead
    /** The car or adapter doesn't offer this set (the adapter answered "?", NO DATA for Mode 0A, or the bus has no Mode 0A). */
    data object Unsupported : CodeSetRead
    data class Failed(val reason: CodeSetFailure) : CodeSetRead
}
