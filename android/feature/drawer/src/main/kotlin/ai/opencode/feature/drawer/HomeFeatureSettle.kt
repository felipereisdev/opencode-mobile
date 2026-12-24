package ai.opencode.feature.drawer

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.DateClient
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.experiments.ExperimentalFeature
import ai.opencode.core.experiments.ExperimentalFeatures
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.sharing.SettleMark
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.cancellable
import ai.opencode.feature.drawer.HomeFeature.Action
import ai.opencode.feature.drawer.HomeFeature.State
import ai.opencode.feature.drawer.icons.resolved
import ai.opencode.server.model.OpenCodeProject
import ai.opencode.server.model.OpenCodeSession
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/*
 * Settle Sessions (experimental): a settled session leaves the drawer's list for the Settled page
 * and comes back when something newer happens in it. One nobody touched for a week settles by
 * itself. The marks stay on this phone.
 */

sealed interface SettleAction {
    data class SettleTapped(val sessionIDs: List<String>) : SettleAction
    data class ReopenTapped(val sessionIDs: List<String>) : SettleAction
    data object UndoTapped : SettleAction
    data object UndoExpired : SettleAction
    data object DeleteAllTapped : SettleAction
    data object DeleteAllCancelled : SettleAction
    data object DeleteAllConfirmed : SettleAction
}

/** What Undo puts back. */
data class SettleUndo(
    val title: String,
    /** The sessions' marks before, by session ID; null had none. */
    val marks: Map<String, SettleMark?>,
    /** The pins before. */
    val pins: List<String>,
    /** The settled session that was open. */
    val shownID: String?,
)

/** The rules, apart from Home so they read on their own. */
object SettleRules {
    val settlesAfterMilliseconds: Long = 7.days.inWholeMilliseconds

    fun isSettled(mark: SettleMark?, session: OpenCodeSession, isRunning: Boolean, needsInput: Boolean, now: Long): Boolean {
        if (needsInput) return false
        val activity = session.updatedAt.toEpochMilli()
        if (mark?.action == SettleMark.Action.settled) {
            if (activity <= mark.at) return true
            // Activity moves all through a run, so one settled mid-run waits for that run to end.
            if (isRunning && mark.duringRun && session.idleMilliseconds == mark.idleAt) return true
        }
        if (isRunning) return false
        val since = if (mark?.action == SettleMark.Action.reopened) maxOf(activity, mark.at) else activity
        return now - since >= settlesAfterMilliseconds
    }
}

/** The sessions the drawer lists under Settled; none while the experiment is off. A pinned one stays put. */
fun State.settledSessionIDs(): Set<String> {
    if (!dependency(ExperimentalFeatures)(ExperimentalFeature.settleSessions)) return emptySet()
    // Search finds a settled session too, as it does a hidden one.
    if (search.isNotEmpty()) return emptySet()
    val now = dependency(DateClient).now().toEpochMilli()
    val status = statusSnapshot()
    return sessions.filter { session ->
        session.parentID == null && !isPinned(session.id) &&
            SettleRules.isSettled(
                mark = settleMarks[sessionKey(session.id)],
                session = session,
                isRunning = session.id in status.busy,
                needsInput = session.id in status.attention,
                now = now,
            )
    }.mapTo(HashSet()) { it.id }
}

/** The Settled page's rows, newest first. */
fun State.settledRows(): List<InboxSidebarRow> {
    val settled = settledSessionIDs()
    if (settled.isEmpty()) return emptyList()
    val archiving = inboxSidebarStatus.archivedIDs
    val status = statusSnapshot()
    return visibleSessions.filter { it.id in settled && it.id !in archiving }
        .sortedByDescending { it.updatedAt }
        .map { session ->
            InboxSidebarRow(
                id = session.id,
                title = session.title,
                project = OpenCodeProject.resolved(session, projects).name.ifEmpty { null },
                line = if (status.indicator(session) == State.Indicator.running) InboxSidebarRow.Line.Working else InboxSidebarRow.Line.None,
                unread = status.isUnread(session) && !status.isMuted(session.id),
                updatedAt = session.updatedAt,
            )
        }
}

/**
 * Whether every page still to read holds only sessions a week old: they belong on the Settled page,
 * so the drawer's list stops there instead of reading through them all.
 */
internal val State.settlesOlderPages: Boolean
    get() {
        if (search.isNotEmpty() || !dependency(ExperimentalFeatures)(ExperimentalFeature.settleSessions)) return false
        val adopted = sessionPages.adoptedIDs
        val oldest = sessions.filter { it.parentID == null && it.id !in adopted }.minOfOrNull { it.updatedAt } ?: return false
        return dependency(DateClient).now().toEpochMilli() - oldest.toEpochMilli() >= SettleRules.settlesAfterMilliseconds
    }

/** What Delete All takes: not a session that runs, by itself or through a subagent. */
internal val State.deletableSettledIDs: List<String>
    get() {
        val busy = busySessionIDs
        return settledRows().map { it.id }.filter { it !in busy && it !in activeSessionIDs }
    }

internal fun HomeFeature.reduceSettle(state: State, action: SettleAction): HomeReduced {
    val haptics = dependency(HapticsClient)
    return when (action) {
        is SettleAction.SettleTapped -> {
            // A session that waits for the person is never put away.
            val sessions = action.sessionIDs.filter { it !in state.attentionSessionIDs }
                .mapNotNull { id -> state.sessions.firstOrNull { it.id == id } }
            if (sessions.isEmpty()) return Reduced(state)
            haptics.play(Haptic.confirm)
            val now = dependency(DateClient).now().toEpochMilli()
            val busy = state.busySessionIDs
            val shown = state.sessionDetail?.familyRootID?.takeIf { root -> sessions.any { it.id == root } }
            val undo = SettleUndo(
                title = sessions.first().title,
                marks = sessions.associate { it.id to state.settleMarks[state.sessionKey(it.id)] },
                pins = state.pinnedSessionKeys,
                shownID = shown,
            )
            val order = state.drawerSessions.let { it.pinned + it.recents }.map { it.id }
            val keys = sessions.mapTo(HashSet()) { state.sessionKey(it.id) }
            val s = state
                .updatingSettleMarks { marks -> marks + sessions.associate { state.sessionKey(it.id) to settledMark(it, now, it.id in busy) } }
                .updatingPinnedSessionKeys { pins -> pins.filterNot { it in keys } }
                .copy(settleUndo = undo)
            val clock = dependency(Clock)
            val expiry = Effect.run<Action> { send ->
                clock.sleep(HomeFeature.settleUndoOffer)
                send(Action.Settle(SettleAction.UndoExpired))
            }.cancellable(HomeFeature.CancelID.SettleUndo, cancelInFlight = true)
            Reduced(s, if (shown == null) expiry else Effect.merge(expiry, movingOn(order, shown, sessions.map { it.id }.toSet())))
        }

        is SettleAction.ReopenTapped -> {
            val sessions = action.sessionIDs.mapNotNull { id -> state.sessions.firstOrNull { it.id == id } }
            if (sessions.isEmpty()) return Reduced(state)
            haptics.play(Haptic.selection)
            val now = dependency(DateClient).now().toEpochMilli()
            Reduced(
                state.updatingSettleMarks { marks ->
                    marks + sessions.associate {
                        state.sessionKey(it.id) to SettleMark(SettleMark.Action.reopened, maxOf(now, it.updatedAt.toEpochMilli()))
                    }
                },
            )
        }

        SettleAction.UndoTapped -> {
            val undo = state.settleUndo ?: return Reduced(state)
            haptics.play(Haptic.selection)
            val keys = undo.marks.keys.mapTo(HashSet()) { state.sessionKey(it) }
            val s = state
                .updatingSettleMarks { marks ->
                    undo.marks.entries.fold(marks) { all, (id, mark) ->
                        val key = state.sessionKey(id)
                        if (mark == null) all - key else all + (key to mark)
                    }
                }
                .updatingPinnedSessionKeys { pins ->
                    // Exactly as they were, unless the pins changed since; then at the end.
                    if (pins == undo.pins.filterNot { it in keys }) undo.pins else pins + undo.pins.filter { it in keys && it !in pins }
                }
                .copy(settleUndo = null)
            val cancel = Effect.cancel(HomeFeature.CancelID.SettleUndo)
            Reduced(s, if (undo.shownID == null) cancel else Effect.merge(cancel, Effect.send(Action.SessionTapped(undo.shownID))))
        }

        SettleAction.UndoExpired -> Reduced(state.copy(settleUndo = null))

        SettleAction.DeleteAllTapped -> Reduced(state.copy(pendingSettledDeletion = state.deletableSettledIDs.ifEmpty { null }))

        SettleAction.DeleteAllCancelled -> Reduced(state.copy(pendingSettledDeletion = null))

        SettleAction.DeleteAllConfirmed -> {
            // One may have started again since the question.
            val ids = state.pendingSettledDeletion.orEmpty().filter { it in state.deletableSettledIDs }
            Reduced(
                state.copy(pendingSettledDeletion = null),
                Effect.concatenate(ids.flatMap { listOf(Effect.send(Action.DeleteSessionTapped(it)), Effect.send(Action.DeleteSessionConfirmed)) }),
            )
        }
    }
}

/** A server's clock can run ahead of the phone's: never before the session's own activity. */
private fun settledMark(session: OpenCodeSession, now: Long, isRunning: Boolean) = SettleMark(
    action = SettleMark.Action.settled,
    at = maxOf(now, session.updatedAt.toEpochMilli()),
    duringRun = isRunning,
    idleAt = if (isRunning) session.idleMilliseconds else null,
)

/** From the open session, just settled, to the one after it in the list, the one before, or a new session. */
private fun movingOn(order: List<String>, shown: String, settled: Set<String>): Effect<Action> {
    val index = order.indexOf(shown)
    val next = order.drop(index + 1).firstOrNull { it !in settled } ?: order.take(maxOf(index, 0)).lastOrNull { it !in settled }
    return Effect.send(if (next != null) Action.SessionTapped(next) else Action.NewSessionTapped)
}
