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
import ai.opencode.server.explanation
import ai.opencode.server.isRepositoryMissing
import ai.opencode.server.model.BoardIssue
import ai.opencode.server.model.BoardIssueImport
import ai.opencode.server.model.BoardIssuePage
import ai.opencode.server.model.BoardIssueQuery
import ai.opencode.server.model.GitHostConnection
import ai.opencode.server.model.IssueHost
import kotlin.time.Duration.Companion.milliseconds

/**
 * Import Issues: a project's open GitHub, GitLab or Jira issues, picked and made into tasks one at
 * a time.
 */
class IssueImportFeature : Reducer<IssueImportFeature.State, IssueImportFeature.Action> {
    /** Where the issues shown come from. */
    sealed interface Origin {
        /** One of the project's repositories, by its folder. */
        data class Repository(val directory: String) : Origin
        data object Tracker : Origin

        companion object {
            /** A project with a task provider keeps its issues there. */
            fun first(project: ProjectChoice): Origin = if (project.tracker != null) Tracker else Repository(project.directory)
        }
    }

    /** The pages after the ones shown. */
    sealed interface More {
        data object None : More
        data class Next(val page: Int) : More
        data class Loading(val page: Int) : More
    }

    data class Failure(val number: Int, val title: String, val reason: String)

    sealed interface Phase {
        data object Loading : Phase

        data class Listed(val issues: List<BoardIssue>, val picked: Set<Int> = emptySet(), val more: More = More.None) : Phase {
            val importable: List<Int> get() = issues.filter { it.taskID == null }.map { it.number }
            val allPicked: Boolean get() = importable.isNotEmpty() && picked.containsAll(importable)
        }

        /** The project has nothing to import from: it's chosen on its form. */
        data class NoRepository(val message: String) : Phase
        data class Failed(val message: String) : Phase

        /** One issue at a time, in the list's order. */
        data class Importing(
            val current: BoardIssue,
            val waiting: List<BoardIssue>,
            val imported: Int = 0,
            val failures: List<Failure> = emptyList(),
        ) : Phase {
            val done: Int get() = imported + failures.size
            val total: Int get() = done + 1 + waiting.size
        }

        /** Every picked issue was tried, and these couldn't be imported. */
        data class Finished(val imported: Int, val failures: List<Failure>) : Phase
    }

    data class State(
        val server: OpenCodeServer,
        val choices: List<ProjectChoice>,
        val project: ProjectChoice,
        val origin: Origin = Origin.first(project),
        val search: String = "",
        val label: String? = null,
        /** Only issues assigned to the token's user. */
        val assigned: Boolean = false,
        /** Named by the server's first answer. */
        val host: IssueHost? = null,
        val hostProject: String = "",
        val labels: List<String> = emptyList(),
        val connections: List<GitHostConnection> = emptyList(),
        /** Counts the lists asked for, so a late answer to an older filter is dropped. */
        val asked: Int = 0,
        val phase: Phase = Phase.Loading,
        /** How many times the board should read its tasks again: once for each issue that became one. */
        val added: Int = 0,
        val isDone: Boolean = false,
    ) {
        /** The filters can change: not while an import runs or its result shows. */
        val isBrowsing: Boolean get() = phase !is Phase.Importing && phase !is Phase.Finished
        val pickedCount: Int get() = (phase as? Phase.Listed)?.picked?.size ?: 0

        /** How the `Import From` menu names the project's task provider. */
        val trackerTitle: String?
            get() {
                val tracker = project.tracker ?: return null
                val host = connections.firstOrNull { it.id == tracker.connectionID }?.provider
                return host?.let { "${it.title} · ${tracker.project}" } ?: tracker.project
            }

        fun reference(number: Int): String = host?.issueReference(hostProject, number) ?: "#$number"

        fun query(page: Int) = BoardIssueQuery(
            directory = (origin as? Origin.Repository)?.directory ?: project.directory,
            project = project.registeredID,
            tracker = origin == Origin.Tracker,
            search = search,
            label = label,
            assigned = assigned,
            page = page,
        )
    }

    sealed interface Action {
        data object Appeared : Action
        data class ConnectionsLoaded(val result: Result<List<GitHostConnection>>) : Action
        data class ProjectPicked(val project: ProjectChoice) : Action
        data class OriginPicked(val origin: Origin) : Action
        data class LabelPicked(val label: String?) : Action
        data class AssignedChanged(val on: Boolean) : Action
        data class SearchChanged(val text: String) : Action
        data object SearchSettled : Action
        data object RetryTapped : Action
        data object MoreRequested : Action
        data class Listed(val asked: Int, val page: Int, val result: Result<BoardIssuePage>) : Action
        data class Toggled(val number: Int) : Action
        data object AllToggled : Action
        data object ImportTapped : Action
        data class Imported(val number: Int, val error: OpenCodeClientError?) : Action

        /** Stops before the next issue, or closes. */
        data object Closed : Action
    }

    private enum class CancelID { List, Connections, Search, Importing }

    private val board by Dependency(BoardClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val phase = state.phase
        return when (action) {
            Action.Appeared -> {
                if (state.asked != 0) return Reduced(state)
                val client = board
                val next = reload(state)
                val connections = request(Action::ConnectionsLoaded) { client.connections(state.server) }
                    .cancellable(CancelID.Connections, cancelInFlight = true)
                Reduced(next.state, Effect.merge(next.effect, connections))
            }

            is Action.ConnectionsLoaded -> Reduced(state.copy(connections = action.result.getOrDefault(state.connections)))

            is Action.ProjectPicked ->
                if (!state.isBrowsing || action.project == state.project) Reduced(state)
                else turn(state.copy(project = action.project), Origin.first(action.project))

            is Action.OriginPicked ->
                if (!state.isBrowsing || action.origin == state.origin) Reduced(state) else turn(state, action.origin)

            is Action.LabelPicked ->
                if (!state.isBrowsing || action.label == state.label) Reduced(state) else reload(state.copy(label = action.label))

            is Action.AssignedChanged ->
                if (!state.isBrowsing || action.on == state.assigned) Reduced(state) else reload(state.copy(assigned = action.on))

            is Action.SearchChanged ->
                if (!state.isBrowsing || action.text == state.search) Reduced(state)
                else Reduced(state.copy(search = action.text), pollEffect(CancelID.Search, searchDelay, Action.SearchSettled))

            Action.SearchSettled -> if (state.isBrowsing) reload(state) else Reduced(state)

            Action.RetryTapped -> when (phase) {
                is Phase.Failed, is Phase.NoRepository, is Phase.Finished -> reload(state)
                else -> Reduced(state)
            }

            Action.MoreRequested -> {
                val list = phase as? Phase.Listed ?: return Reduced(state)
                val page = (list.more as? More.Next)?.page ?: return Reduced(state)
                val next = state.copy(phase = list.copy(more = More.Loading(page)))
                Reduced(next, read(next, page))
            }

            is Action.Listed -> if (action.asked == state.asked) Reduced(listed(state, action.page, action.result)) else Reduced(state)

            is Action.Toggled -> {
                val list = phase as? Phase.Listed ?: return Reduced(state)
                if (action.number !in list.importable) return Reduced(state)
                haptics.play(Haptic.selection)
                val picked = if (action.number in list.picked) list.picked - action.number else list.picked + action.number
                Reduced(state.copy(phase = list.copy(picked = picked)))
            }

            Action.AllToggled -> {
                val list = phase as? Phase.Listed ?: return Reduced(state)
                haptics.play(Haptic.selection)
                Reduced(state.copy(phase = list.copy(picked = if (list.allPicked) emptySet() else list.importable.toSet())))
            }

            Action.ImportTapped -> {
                val list = phase as? Phase.Listed ?: return Reduced(state)
                val picked = list.issues.filter { it.number in list.picked }
                if (picked.isEmpty()) return Reduced(state)
                haptics.play(Haptic.confirm)
                val run = Phase.Importing(picked.first(), picked.drop(1))
                Reduced(state.copy(phase = run), importIssue(state, run.current.number))
            }

            is Action.Imported -> imported(state, action)

            Action.Closed -> {
                // The issue on its way still becomes a task: the server finishes it.
                val added = if (phase is Phase.Importing) state.added + 1 else state.added
                Reduced(state.copy(isDone = true, added = added), Effect.cancel(CancelID.entries))
            }
        }
    }

    private fun turn(state: State, origin: Origin): Reduced<State, Action> =
        reload(state.copy(origin = origin, label = null, labels = emptyList(), host = null, hostProject = ""))

    private fun reload(state: State): Reduced<State, Action> {
        val next = state.copy(asked = state.asked + 1, phase = Phase.Loading)
        return Reduced(next, Effect.merge(Effect.cancel(CancelID.Search), read(next, 1)))
    }

    private fun read(state: State, page: Int): Effect<Action> {
        val client = board
        val query = state.query(page)
        return request({ Action.Listed(state.asked, page, it) }) { client.issues(state.server, query) }
            .cancellable(CancelID.List, cancelInFlight = true)
    }

    private fun listed(state: State, page: Int, result: Result<BoardIssuePage>): State = result.fold(
        onSuccess = { found ->
            val more = if (found.more) More.Next(page + 1) else More.None
            val list = state.phase as? Phase.Listed
            when {
                page == 1 -> state.copy(
                    host = found.host, hostProject = found.project, labels = found.labels,
                    phase = Phase.Listed(found.issues.distinctBy { it.number }, more = more),
                )
                list == null -> state
                // An issue updated meanwhile moves between pages.
                else -> state.copy(phase = list.copy(issues = (list.issues + found.issues).distinctBy { it.number }, more = more))
            }
        },
        onFailure = {
            val error = it.workspaceError()
            val list = state.phase as? Phase.Listed
            when {
                page > 1 && list != null -> {
                    // The issues shown stay; Load More asks again.
                    haptics.play(Haptic.error)
                    state.copy(phase = list.copy(more = More.Next(page)))
                }
                error.isRepositoryMissing -> state.copy(phase = Phase.NoRepository(error.explanation))
                else -> state.copy(phase = Phase.Failed(error.summary(localized(R.string.drawer_board_import_load_failed))))
            }
        },
    )

    private fun imported(state: State, action: Action.Imported): Reduced<State, Action> {
        val run = state.phase as? Phase.Importing ?: return Reduced(state)
        if (run.current.number != action.number) return Reduced(state)
        val error = action.error
        val counted = if (error == null) {
            run.copy(imported = run.imported + 1)
        } else {
            val reason = error.reason ?: localized(R.string.drawer_board_import_issue_failed)
            run.copy(failures = run.failures + Failure(action.number, run.current.title, reason))
        }
        val next = if (error == null) state.copy(added = state.added + 1) else state
        val following = run.waiting.firstOrNull()
        return when {
            following != null -> Reduced(
                next.copy(phase = counted.copy(current = following, waiting = run.waiting.drop(1))),
                importIssue(next, following.number),
            )
            counted.failures.isEmpty() -> {
                haptics.play(Haptic.success)
                Reduced(next.copy(isDone = true))
            }
            else -> {
                haptics.play(Haptic.warning)
                Reduced(next.copy(phase = Phase.Finished(counted.imported, counted.failures)))
            }
        }
    }

    private fun importIssue(state: State, number: Int): Effect<Action> {
        val client = board
        val query = state.query(1)
        val issue = BoardIssueImport(query.project, query.directory, if (query.tracker) true else null, number)
        return attempt<Action>({ Action.Imported(number, it) }) { client.importIssue(state.server, issue) }
            .cancellable(CancelID.Importing, cancelInFlight = true)
    }

    companion object {
        /** GitHub allows 30 searches a minute. */
        val searchDelay = 450.milliseconds
    }
}
