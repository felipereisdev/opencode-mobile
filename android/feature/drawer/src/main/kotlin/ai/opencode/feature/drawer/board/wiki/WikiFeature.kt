package ai.opencode.feature.drawer.board.wiki

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.board.ProjectChoice
import ai.opencode.feature.drawer.board.ProjectDirectory
import ai.opencode.feature.drawer.board.WorkspacePolling
import ai.opencode.feature.drawer.board.attempt
import ai.opencode.feature.drawer.board.pollEffect
import ai.opencode.feature.drawer.board.request
import ai.opencode.feature.drawer.board.summary
import ai.opencode.feature.drawer.board.workspaceError
import ai.opencode.server.BoardClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.RegisteredProjectClient
import ai.opencode.server.ServerFlag
import ai.opencode.server.WikiClient
import ai.opencode.server.model.RegisteredProject
import ai.opencode.server.model.WikiPageSummary
import ai.opencode.server.model.WikiProposal
import ai.opencode.server.model.WikiScan
import ai.opencode.server.model.WikiSearchHit
import kotlin.time.Duration.Companion.milliseconds

/** A project's wiki: its pages, what agents propose for it, and the scan that proposes the first ones. */
class WikiFeature : Reducer<WikiFeature.State, WikiFeature.Action> {
    @Suppress("EnumEntryName")
    enum class Tab { pages, proposals }

    @Suppress("EnumEntryName")
    enum class Filter { pending, decided }

    /** One project's wiki, read together. */
    data class Contents(
        val pages: List<WikiPageSummary> = emptyList(),
        val proposals: List<WikiProposal> = emptyList(),
        val scan: WikiScan? = null,
    )

    data class State(
        val server: OpenCodeServer,
        val directory: ProjectDirectory = ProjectDirectory(),
        val projectID: String? = null,
        val contents: Contents? = null,
        val isUnsupported: Boolean = false,
        val loadError: String? = null,
        val tab: Tab = Tab.pages,
        val filter: Filter = Filter.pending,
        val query: String = "",
        /** Null until the query's answer arrives. */
        val hits: List<WikiSearchHit>? = null,
        val flags: Set<ServerFlag> = emptySet(),
        val busyIDs: Set<String> = emptySet(),
        val isStartingScan: Boolean = false,
        /** The ended scan whose result was dismissed, by its session. */
        val dismissedScan: String? = null,
        val error: String? = null,
    ) {
        val project: ProjectChoice? get() = projectID?.let { id -> directory.wikis.firstOrNull { it.wikiID == id } }
        val isSearching: Boolean get() = query.isNotBlank()
        val pendingCount: Int get() = contents?.proposals?.count { it.status == WikiProposal.Status.pending } ?: 0
        val shownProposals: List<WikiProposal>
            get() = contents?.proposals.orEmpty().filter { (it.status == WikiProposal.Status.pending) == (filter == Filter.pending) }
        val offersScan: Boolean get() = ServerFlag.proactiveWiki in flags && contents != null
        val isScanning: Boolean get() = contents?.scan?.state == WikiScan.State.running
        val shownScan: WikiScan?
            get() = contents?.scan?.takeIf { it.state == WikiScan.State.running || it.sessionID != dismissedScan }
    }

    sealed interface Action {
        data object Appeared : Action
        data object Disappeared : Action
        data object Polled : Action
        data class ProjectsLoaded(val result: Result<List<RegisteredProject>>) : Action
        data class FlagsLoaded(val result: Result<Set<ServerFlag>>) : Action
        data class ContentsLoaded(val projectID: String, val result: Result<Contents>) : Action
        data class ProjectPicked(val projectID: String) : Action
        data class TabPicked(val tab: Tab) : Action
        data class FilterPicked(val filter: Filter) : Action
        data class QueryChanged(val text: String) : Action
        data object SearchSettled : Action
        data class Searched(val query: String, val result: Result<List<WikiSearchHit>>) : Action
        data object ScanTapped : Action
        data object ScanDismissed : Action
        data class ScanStarted(val result: Result<WikiScan>) : Action
        data class AcceptTapped(val id: String) : Action
        data class RejectTapped(val id: String) : Action
        data class ProposalDecided(val id: String, val failure: String, val error: OpenCodeClientError?) : Action
        data object ErrorDismissed : Action
    }

    private enum class CancelID { Contents, Projects, Flags, Poll, Search }

    private val wiki by Dependency(WikiClient)
    private val board by Dependency(BoardClient)
    private val registry by Dependency(RegisteredProjectClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        return when (action) {
            is Action.QueryChanged -> {
                val next = state.copy(query = action.text, hits = null)
                Reduced(
                    next,
                    if (next.isSearching) pollEffect(CancelID.Search, searchDelay, Action.SearchSettled) else Effect.cancel(CancelID.Search),
                )
            }

            is Action.TabPicked -> Reduced(state.copy(tab = action.tab))
            is Action.FilterPicked -> Reduced(state.copy(filter = action.filter))

            Action.Appeared -> {
                val registry = registry
                val board = board
                Reduced(
                    state,
                    Effect.merge(
                        request(Action::ProjectsLoaded) { registry.projects(server) }.cancellable(CancelID.Projects, cancelInFlight = true),
                        request(Action::FlagsLoaded) { board.flags(server) }.cancellable(CancelID.Flags, cancelInFlight = true),
                        read(state),
                    ),
                )
            }

            Action.Disappeared -> Reduced(state, Effect.cancel(CancelID.entries))

            Action.Polled -> Reduced(state, read(state))

            is Action.ProjectsLoaded -> {
                val directory = state.directory.reading(action.result)
                val next = state.copy(directory = directory)
                val failure = action.result.exceptionOrNull()
                if (directory.registry == ProjectDirectory.Registry.Unread && failure != null) {
                    return Reduced(next.copy(loadError = failure.workspaceError().summary(localized(R.string.drawer_projects_load_failed))))
                }
                val wikis = directory.wikis
                if (state.projectID != null && wikis.any { it.wikiID == state.projectID }) return Reduced(next)
                show(next, directory.preferred?.wikiID ?: wikis.firstOrNull()?.wikiID)
            }

            is Action.FlagsLoaded -> {
                val flags = action.result.getOrDefault(state.flags)
                if (flags == state.flags) return Reduced(state)
                val next = state.copy(flags = flags)
                // The scan is read only once the server is known to have one.
                Reduced(next, if (ServerFlag.proactiveWiki in flags) read(next) else Effect.none())
            }

            is Action.ContentsLoaded -> {
                if (action.projectID != state.projectID) return Reduced(state)
                val next = action.result.fold(
                    onSuccess = { state.copy(contents = it, loadError = null, isUnsupported = false) },
                    onFailure = {
                        val error = it.workspaceError()
                        if (error.isUnsupported) return Reduced(state.copy(isUnsupported = true), Effect.cancel(CancelID.Poll))
                        if (state.contents != null) state else state.copy(loadError = error.summary(localized(R.string.drawer_wiki_load_failed)))
                    },
                )
                Reduced(next, pollEffect(CancelID.Poll, if (next.isScanning) WorkspacePolling.wikiScanning else WorkspacePolling.wiki, Action.Polled))
            }

            is Action.ProjectPicked -> if (action.projectID == state.projectID) Reduced(state) else show(state, action.projectID)

            Action.SearchSettled -> {
                val projectID = state.projectID
                if (projectID == null || !state.isSearching) return Reduced(state)
                val query = state.query
                val client = wiki
                Reduced(
                    state,
                    request({ Action.Searched(query, it) }) { client.search(server, projectID, query) }
                        .cancellable(CancelID.Search, cancelInFlight = true),
                )
            }

            is Action.Searched -> {
                if (action.query != state.query) return Reduced(state)
                Reduced(
                    action.result.fold(
                        onSuccess = { state.copy(hits = it) },
                        onFailure = {
                            state.copy(hits = emptyList(), error = it.workspaceError().summary(localized(R.string.drawer_wiki_search_failed)))
                        },
                    ),
                )
            }

            Action.ScanTapped -> {
                val projectID = state.projectID
                if (projectID == null || state.isStartingScan || state.isScanning) return Reduced(state)
                haptics.play(Haptic.confirm)
                val client = wiki
                Reduced(
                    state.copy(isStartingScan = true, error = null),
                    request(Action::ScanStarted) { client.startScan(server, projectID) },
                )
            }

            Action.ScanDismissed -> Reduced(state.copy(dismissedScan = state.contents?.scan?.sessionID))

            is Action.ScanStarted -> {
                val next = state.copy(isStartingScan = false)
                val started = action.result.fold(
                    onSuccess = { scan -> next.copy(contents = next.contents?.copy(scan = scan)) },
                    onFailure = { failing(next, it.workspaceError().summary(localized(R.string.drawer_wiki_scan_start_failed))) },
                )
                Reduced(started, read(started))
            }

            is Action.AcceptTapped ->
                decide(state, action.id, localized(R.string.drawer_wiki_accept_failed)) { client, project -> client.accept(server, project, action.id) }

            is Action.RejectTapped ->
                decide(state, action.id, localized(R.string.drawer_wiki_reject_failed)) { client, project -> client.reject(server, project, action.id) }

            is Action.ProposalDecided -> {
                val next = state.copy(busyIDs = state.busyIDs - action.id)
                val decided = action.error?.let { failing(next, it.summary(action.failure)) } ?: next
                Reduced(decided, read(decided))
            }

            Action.ErrorDismissed -> Reduced(state.copy(error = null))
        }
    }

    private fun failing(state: State, message: String): State {
        haptics.play(Haptic.error)
        return state.copy(error = message)
    }

    private fun show(state: State, projectID: String?): Reduced<State, Action> {
        val next = state.copy(projectID = projectID, contents = null, loadError = null, query = "", hits = null, error = null)
        return Reduced(next, Effect.merge(Effect.cancel(CancelID.Search), read(next)))
    }

    private fun read(state: State): Effect<Action> {
        val projectID = state.projectID ?: return Effect.cancel(CancelID.Contents)
        val server = state.server
        val client = wiki
        // Only a server that scans by itself has a scan to read.
        val scans = ServerFlag.proactiveWiki in state.flags
        return Effect.merge(
            Effect.cancel(CancelID.Poll),
            request({ Action.ContentsLoaded(projectID, it) }) {
                Contents(
                    pages = client.pages(server, projectID),
                    proposals = client.proposals(server, projectID),
                    scan = if (scans) client.scan(server, projectID) else null,
                )
            }.cancellable(CancelID.Contents, cancelInFlight = true),
        )
    }

    private fun decide(state: State, id: String, failure: String, work: suspend (WikiClient, String) -> Unit): Reduced<State, Action> {
        val projectID = state.projectID
        if (projectID == null || id in state.busyIDs) return Reduced(state)
        haptics.play(Haptic.confirm)
        val client = wiki
        return Reduced(
            state.copy(busyIDs = state.busyIDs + id, error = null),
            attempt({ Action.ProposalDecided(id, failure, it) }) { work(client, projectID) },
        )
    }

    companion object {
        val searchDelay = 300.milliseconds
    }
}
