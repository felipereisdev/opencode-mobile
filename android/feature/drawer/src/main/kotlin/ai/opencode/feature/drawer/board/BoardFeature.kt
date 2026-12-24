package ai.opencode.feature.drawer.board

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.server.BoardClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.RegisteredProjectClient
import ai.opencode.server.ServerFlag
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.OpenCodeProject
import ai.opencode.server.model.RegisteredProject
import kotlin.time.Duration

/** The board: every project's tasks in four columns, read again while the page is on screen. */
class BoardFeature : Reducer<BoardFeature.State, BoardFeature.Action> {
    data class State(
        val server: OpenCodeServer,
        val directory: ProjectDirectory = ProjectDirectory(),
        val tasks: List<BoardTask> = emptyList(),
        val hasLoaded: Boolean = false,
        val isUnsupported: Boolean = false,
        /** Nothing could be read yet. */
        val loadError: String? = null,
        /**
         * The first tasks choose it ([BoardColumn.start]); then only the person moves it, never a
         * poll.
         */
        val column: BoardColumn? = null,
        /** The one project shown, or every one. */
        val projectID: String? = null,
        /** Tasks with an action in flight, so nothing fires twice. */
        val busyIDs: Set<String> = emptySet(),
        val actionError: String? = null,
        val flags: Set<ServerFlag> = emptySet(),
        val pendingDeletion: BoardTask? = null,
    ) {
        val shownColumn: BoardColumn get() = column ?: BoardColumn.todo

        val shownTasks: List<BoardTask>
            get() {
                val choice = projectID?.let { id -> directory.choices.firstOrNull { it.id == id } } ?: return tasks
                val checkouts = choice.repositories.mapTo(HashSet()) { it.projectID }
                return tasks.filter { task -> task.project?.let { it == choice.registeredID } ?: (task.projectID in checkouts) }
            }

        fun tasks(column: BoardColumn): List<BoardTask> = shownTasks.filter { it.column == column }
            .sortedWith(compareBy<BoardTask> { it.position }.thenByDescending { it.time.created })

        val canCreate: Boolean get() = hasLoaded && !isUnsupported && directory.choices.isNotEmpty()
        val canImport: Boolean get() = canCreate && ServerFlag.importsIssues in flags

        val pollInterval: Duration
            get() = if (tasks.any { it.status.isActive || it.isDescribing }) WorkspacePolling.boardActive else WorkspacePolling.boardIdle

        companion object {
            fun initial(server: OpenCodeServer, usedProjects: List<OpenCodeProject>) =
                State(server, ProjectDirectory(used = usedProjects))
        }
    }

    sealed interface Action {
        data object Appeared : Action
        data object Disappeared : Action
        data object RefreshRequested : Action
        data class TasksLoaded(val result: Result<List<BoardTask>>) : Action
        data class ProjectsLoaded(val result: Result<List<RegisteredProject>>) : Action
        data class FlagsLoaded(val result: Result<Set<ServerFlag>>) : Action
        data class ColumnPicked(val column: BoardColumn) : Action
        data class ProjectPicked(val id: String?) : Action
        data class StartTapped(val taskID: String, val run: BoardTask.Run) : Action
        data class PrimaryTapped(val taskID: String) : Action
        data class DeleteTapped(val taskID: String) : Action
        data object DeleteConfirmed : Action
        data object DeleteCancelled : Action
        data class ActionFinished(val taskID: String, val failure: String, val error: OpenCodeClientError?) : Action
        data object ErrorDismissed : Action

        /** A task was made or imported. */
        data object TasksAdded : Action
    }

    private enum class CancelID { Tasks, Projects, Flags, Poll }

    private val board by Dependency(BoardClient)
    private val registry by Dependency(RegisteredProjectClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        return when (action) {
            Action.Appeared -> {
                val client = board
                Reduced(
                    state,
                    Effect.merge(
                        readTasks(state),
                        readProjects(state),
                        request(Action::FlagsLoaded) { client.flags(server) }.cancellable(CancelID.Flags, cancelInFlight = true),
                    ),
                )
            }

            Action.Disappeared -> Reduced(state, Effect.cancel(CancelID.entries))

            Action.RefreshRequested -> Reduced(state, Effect.merge(readTasks(state), readProjects(state)))

            Action.TasksAdded -> Reduced(state, readTasks(state))

            is Action.TasksLoaded -> action.result.fold(
                onSuccess = { tasks ->
                    val next = state.copy(
                        tasks = tasks, hasLoaded = true, isUnsupported = false, loadError = null,
                        column = state.column ?: BoardColumn.start(tasks),
                    )
                    Reduced(next, poll(next))
                },
                onFailure = {
                    val error = it.workspaceError()
                    when {
                        error.isUnsupported -> Reduced(state.copy(isUnsupported = true, loadError = null), Effect.cancel(CancelID.Poll))
                        state.hasLoaded -> Reduced(state, poll(state))
                        else -> Reduced(state.copy(loadError = error.summary(localized(R.string.drawer_board_load_failed))), poll(state))
                    }
                },
            )

            is Action.ProjectsLoaded -> {
                val directory = state.directory.reading(action.result)
                val isGone = state.projectID != null && directory.registry != ProjectDirectory.Registry.Unread &&
                    directory.choices.none { it.id == state.projectID }
                Reduced(state.copy(directory = directory, projectID = if (isGone) null else state.projectID))
            }

            is Action.FlagsLoaded -> Reduced(state.copy(flags = action.result.getOrDefault(state.flags)))

            is Action.ColumnPicked -> Reduced(state.copy(column = action.column))

            is Action.ProjectPicked -> Reduced(state.copy(projectID = action.id))

            is Action.StartTapped -> act(state, action.taskID, BoardAction.start) { it.start(server, action.taskID, action.run) }

            is Action.PrimaryTapped -> {
                val id = action.taskID
                when (val primary = state.tasks.firstOrNull { it.id == id }?.primaryAction) {
                    // Start asks how to run first.
                    null, BoardAction.start -> Reduced(state)
                    else -> act(state, id, primary) { it.perform(primary, server, id) }
                }
            }

            is Action.DeleteTapped -> {
                val task = state.tasks.firstOrNull { it.id == action.taskID }
                if (task == null || !task.canDelete || task.id in state.busyIDs) Reduced(state)
                else Reduced(state.copy(pendingDeletion = task))
            }

            Action.DeleteCancelled -> Reduced(state.copy(pendingDeletion = null))

            Action.DeleteConfirmed -> {
                val id = state.pendingDeletion?.id ?: return Reduced(state)
                act(state.copy(pendingDeletion = null), id, localized(R.string.drawer_board_delete_failed), Haptic.confirm) { it.delete(server, id) }
            }

            is Action.ActionFinished -> {
                if (action.error != null) haptics.play(Haptic.error)
                val next = state.copy(
                    busyIDs = state.busyIDs - action.taskID,
                    actionError = action.error?.summary(action.failure) ?: state.actionError,
                )
                Reduced(next, readTasks(next))
            }

            Action.ErrorDismissed -> Reduced(state.copy(actionError = null))
        }
    }

    private fun readTasks(state: State): Effect<Action> {
        val client = board
        return Effect.merge(
            Effect.cancel(CancelID.Poll),
            request(Action::TasksLoaded) { client.tasks(state.server) }.cancellable(CancelID.Tasks, cancelInFlight = true),
        )
    }

    private fun readProjects(state: State): Effect<Action> {
        val client = registry
        return request(Action::ProjectsLoaded) { client.projects(state.server) }.cancellable(CancelID.Projects, cancelInFlight = true)
    }

    private fun poll(state: State): Effect<Action> = pollEffect(CancelID.Poll, state.pollInterval, Action.RefreshRequested)

    private fun act(state: State, id: String, action: BoardAction, work: suspend (BoardClient) -> Unit): Reduced<State, Action> =
        act(state, id, action.failure, if (action == BoardAction.stop) Haptic.cancel else Haptic.confirm, work)

    private fun act(state: State, id: String, failure: String, haptic: Haptic, work: suspend (BoardClient) -> Unit): Reduced<State, Action> {
        if (id in state.busyIDs) return Reduced(state)
        haptics.play(haptic)
        val client = board
        return Reduced(
            state.copy(busyIDs = state.busyIDs + id, actionError = null),
            attempt({ Action.ActionFinished(id, failure, it) }) { work(client) },
        )
    }
}

/** Runs the one thing a task waits for; Start goes through [BoardClient.start] with a run instead. */
internal suspend fun BoardClient.perform(action: BoardAction, server: OpenCodeServer, id: String) = when (action) {
    BoardAction.start, BoardAction.retry -> start(server, id, null)
    BoardAction.approvePlan, BoardAction.publish -> approve(server, id)
    BoardAction.stop -> stop(server, id)
}
