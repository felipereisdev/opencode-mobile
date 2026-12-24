package ai.opencode.core.sharing

import kotlinx.serialization.Serializable

/** The last time a person settled or reopened a session, in epoch milliseconds. */
@Serializable
data class SettleMark(
    val action: Action,
    val at: Long,
    /** Settled while it ran: it stays settled until that run, which ends after [idleAt], is over. */
    val duringRun: Boolean = false,
    val idleAt: Long? = null,
) {
    @Suppress("EnumEntryName")
    enum class Action { settled, reopened }
}
