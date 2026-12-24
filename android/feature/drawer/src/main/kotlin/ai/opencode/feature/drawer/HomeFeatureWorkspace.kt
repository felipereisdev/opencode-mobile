package ai.opencode.feature.drawer

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.experiments.ExperimentalFeature
import ai.opencode.core.experiments.ExperimentalFeatures
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.feature.drawer.HomeFeature.Action
import ai.opencode.feature.drawer.HomeFeature.State
import ai.opencode.feature.drawer.board.WorkspaceTab

/** Board, Wiki & Projects (experimental): a screen over Home whose pages hold their own stores. */
sealed interface WorkspaceAction {
    data class Opened(val tab: WorkspaceTab) : WorkspaceAction
    data class TabPicked(val tab: WorkspaceTab) : WorkspaceAction
    data object Closed : WorkspaceAction

    /** A task's or a proposal's session, by the ID the server gave it. */
    data class SessionTapped(val sessionID: String) : WorkspaceAction
    data class NewSessionTapped(val directory: String) : WorkspaceAction
}

internal fun HomeFeature.reduceWorkspace(state: State, action: WorkspaceAction): HomeReduced = when (action) {
    is WorkspaceAction.Opened ->
        Reduced(if (dependency(ExperimentalFeatures)(ExperimentalFeature.board)) state.copy(workspace = action.tab) else state)
    is WorkspaceAction.TabPicked -> Reduced(if (state.workspace == null) state else state.copy(workspace = action.tab))
    WorkspaceAction.Closed -> Reduced(state.copy(workspace = null))
    is WorkspaceAction.SessionTapped -> openSessionLink(state.copy(workspace = null).leavingCatchUp(), action.sessionID)
    is WorkspaceAction.NewSessionTapped ->
        Reduced(state.copy(workspace = null), Effect.send(Action.NewSessionInProjectTapped(action.directory)))
}
