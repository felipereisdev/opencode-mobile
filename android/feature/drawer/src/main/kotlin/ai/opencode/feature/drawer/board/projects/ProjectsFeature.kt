package ai.opencode.feature.drawer.board.projects

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.board.WorkspacePolling
import ai.opencode.feature.drawer.board.attempt
import ai.opencode.feature.drawer.board.pollEffect
import ai.opencode.feature.drawer.board.request
import ai.opencode.feature.drawer.board.summary
import ai.opencode.feature.drawer.board.workspaceError
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.RegisteredProjectClient
import ai.opencode.server.model.RegisteredProject

/** The projects registered on the server. */
class ProjectsFeature : Reducer<ProjectsFeature.State, ProjectsFeature.Action> {
    data class State(
        val server: OpenCodeServer,
        val projects: List<RegisteredProject>? = null,
        val isUnsupported: Boolean = false,
        val loadError: String? = null,
        val busyIDs: Set<String> = emptySet(),
        val pendingRemoval: RegisteredProject? = null,
        val error: String? = null,
        /** The project whose folder a session is being opened in. */
        val openingID: String? = null,
        /** The folder a new session starts in, until the page takes it. */
        val sessionFolder: String? = null,
    )

    sealed interface Action {
        data object Appeared : Action
        data object Disappeared : Action
        data object Polled : Action
        data class Loaded(val result: Result<List<RegisteredProject>>) : Action
        data class RemoveTapped(val project: RegisteredProject) : Action
        data object RemoveCancelled : Action
        data object RemoveConfirmed : Action
        data class Removed(val id: String, val error: OpenCodeClientError?) : Action
        data class SessionTapped(val project: RegisteredProject) : Action
        data class SessionFolderReady(val result: Result<String>) : Action
        data object SessionStarted : Action
        data object ErrorDismissed : Action
    }

    private enum class CancelID { List, Poll }

    private val registry by Dependency(RegisteredProjectClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        return when (action) {
            Action.Appeared, Action.Polled -> Reduced(state, read(server))

            Action.Disappeared -> Reduced(state, Effect.cancel(CancelID.entries))

            is Action.Loaded -> action.result.fold(
                onSuccess = { Reduced(state.copy(projects = it, loadError = null, isUnsupported = false), poll()) },
                onFailure = {
                    val error = it.workspaceError()
                    when {
                        error.isUnsupported -> Reduced(state.copy(isUnsupported = true), Effect.cancel(CancelID.Poll))
                        state.projects != null -> Reduced(state, poll())
                        else -> Reduced(state.copy(loadError = error.summary(localized(R.string.drawer_projects_load_failed))), poll())
                    }
                },
            )

            is Action.RemoveTapped -> Reduced(state.copy(pendingRemoval = action.project))

            Action.RemoveCancelled -> Reduced(state.copy(pendingRemoval = null))

            Action.RemoveConfirmed -> {
                val id = state.pendingRemoval?.id ?: return Reduced(state)
                val next = state.copy(pendingRemoval = null)
                if (id in state.busyIDs) return Reduced(next)
                haptics.play(Haptic.confirm)
                val client = registry
                Reduced(
                    next.copy(busyIDs = next.busyIDs + id, error = null),
                    attempt({ Action.Removed(id, it) }) { client.delete(server, id) },
                )
            }

            is Action.Removed -> {
                val next = state.copy(busyIDs = state.busyIDs - action.id)
                if (action.error == null) return Reduced(next.copy(projects = next.projects?.filter { it.id != action.id }), read(server))
                haptics.play(Haptic.error)
                Reduced(next.copy(error = action.error.summary(localized(R.string.drawer_projects_remove_failed))), read(server))
            }

            is Action.SessionTapped -> {
                if (state.openingID != null) return Reduced(state)
                haptics.play(Haptic.tap)
                val client = registry
                Reduced(
                    state.copy(openingID = action.project.id, error = null),
                    request(Action::SessionFolderReady) { client.sessionFolder(server, action.project) },
                )
            }

            is Action.SessionFolderReady -> action.result.fold(
                onSuccess = { Reduced(state.copy(openingID = null, sessionFolder = it)) },
                onFailure = {
                    haptics.play(Haptic.error)
                    Reduced(state.copy(openingID = null, error = it.workspaceError().summary(localized(R.string.drawer_projects_open_failed))))
                },
            )

            Action.SessionStarted -> Reduced(state.copy(sessionFolder = null))

            Action.ErrorDismissed -> Reduced(state.copy(error = null))
        }
    }

    private fun poll(): Effect<Action> = pollEffect(CancelID.Poll, WorkspacePolling.projects, Action.Polled)

    private fun read(server: OpenCodeServer): Effect<Action> {
        val client = registry
        return Effect.merge(
            Effect.cancel(CancelID.Poll),
            request(Action::Loaded) { client.projects(server) }.cancellable(CancelID.List, cancelInFlight = true),
        )
    }
}
