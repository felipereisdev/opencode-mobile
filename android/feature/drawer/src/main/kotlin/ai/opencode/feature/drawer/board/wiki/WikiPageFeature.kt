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
import ai.opencode.feature.drawer.board.WorkspacePolling
import ai.opencode.feature.drawer.board.attempt
import ai.opencode.feature.drawer.board.pollEffect
import ai.opencode.feature.drawer.board.request
import ai.opencode.feature.drawer.board.summary
import ai.opencode.feature.drawer.board.workspaceError
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.WikiClient
import ai.opencode.server.isNotFound
import ai.opencode.server.model.WikiPage
import ai.opencode.server.model.WikiVersion

/** One wiki page: read, edited, deleted, and the versions before it. */
class WikiPageFeature : Reducer<WikiPageFeature.State, WikiPageFeature.Action> {
    data class State(
        val server: OpenCodeServer,
        val projectID: String,
        val slug: String,
        val title: String,
        val page: WikiPage? = null,
        val loadError: String? = null,
        val isGone: Boolean = false,
        /** Null while closed. */
        val versions: Versions? = null,
        val isBusy: Boolean = false,
        val isConfirmingDelete: Boolean = false,
        val error: String? = null,
    )

    sealed interface Versions {
        data object Loading : Versions
        data class Loaded(val versions: List<WikiVersion>) : Versions
        data class Failed(val message: String) : Versions
    }

    sealed interface Action {
        data object Appeared : Action
        data object Disappeared : Action
        data object Polled : Action
        data class PageLoaded(val result: Result<WikiPage>) : Action

        /** The editor saved it. */
        data class PageSaved(val page: WikiPage) : Action
        data object HistoryTapped : Action
        data object HistoryClosed : Action
        data class VersionsLoaded(val result: Result<List<WikiVersion>>) : Action
        data class RestoreTapped(val versionID: String) : Action
        data class Restored(val error: OpenCodeClientError?) : Action
        data object DeleteTapped : Action
        data object DeleteCancelled : Action
        data object DeleteConfirmed : Action
        data class Deleted(val error: OpenCodeClientError?) : Action
        data object ErrorDismissed : Action
    }

    private enum class CancelID { Page, Versions, Poll }

    private val wiki by Dependency(WikiClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        val project = state.projectID
        val client = wiki
        return when (action) {
            Action.Appeared, Action.Polled -> Reduced(state, if (state.isGone) Effect.none() else read(state))

            Action.Disappeared -> Reduced(state, Effect.cancel(CancelID.entries))

            is Action.PageLoaded -> {
                val next = action.result.fold(
                    onSuccess = { state.copy(page = it, title = it.title, loadError = null) },
                    onFailure = {
                        val error = it.workspaceError()
                        if (error.isNotFound) return Reduced(state.copy(isGone = true), Effect.cancel(CancelID.Poll))
                        if (state.page != null) state else state.copy(loadError = error.summary(localized(R.string.drawer_wiki_page_load_failed)))
                    },
                )
                Reduced(next, pollEffect(CancelID.Poll, WorkspacePolling.wiki, Action.Polled))
            }

            is Action.PageSaved -> Reduced(state.copy(page = action.page, title = action.page.title))

            Action.HistoryTapped -> Reduced(
                state.copy(versions = Versions.Loading),
                request(Action::VersionsLoaded) { client.versions(server, project, state.slug) }
                    .cancellable(CancelID.Versions, cancelInFlight = true),
            )

            Action.HistoryClosed -> Reduced(state.copy(versions = null), Effect.cancel(CancelID.Versions))

            is Action.VersionsLoaded -> {
                if (state.versions == null) return Reduced(state)
                Reduced(state.copy(versions = action.result.versions(R.string.drawer_wiki_versions_failed)))
            }

            is Action.RestoreTapped -> {
                if (state.isBusy) return Reduced(state)
                haptics.play(Haptic.confirm)
                Reduced(state.copy(isBusy = true), attempt(Action::Restored) { client.restore(server, project, action.versionID) })
            }

            is Action.Restored -> {
                val next = state.copy(isBusy = false)
                if (action.error != null) return Reduced(failing(next, action.error.summary(localized(R.string.drawer_wiki_restore_failed))))
                Reduced(next.copy(versions = null), read(next))
            }

            Action.DeleteTapped -> Reduced(state.copy(isConfirmingDelete = true))
            Action.DeleteCancelled -> Reduced(state.copy(isConfirmingDelete = false))

            Action.DeleteConfirmed -> {
                if (state.isBusy) return Reduced(state)
                haptics.play(Haptic.confirm)
                Reduced(
                    state.copy(isConfirmingDelete = false, isBusy = true),
                    attempt(Action::Deleted) { client.delete(server, project, state.slug) },
                )
            }

            is Action.Deleted -> {
                val next = state.copy(isBusy = false)
                if (action.error != null) return Reduced(failing(next, action.error.summary(localized(R.string.drawer_wiki_delete_failed))))
                Reduced(next.copy(isGone = true), Effect.cancel(listOf(CancelID.Poll, CancelID.Page)))
            }

            Action.ErrorDismissed -> Reduced(state.copy(error = null))
        }
    }

    private fun failing(state: State, message: String): State {
        haptics.play(Haptic.error)
        return state.copy(error = message)
    }

    private fun read(state: State): Effect<Action> {
        val client = wiki
        return Effect.merge(
            Effect.cancel(CancelID.Poll),
            request(Action::PageLoaded) { client.page(state.server, state.projectID, state.slug) }
                .cancellable(CancelID.Page, cancelInFlight = true),
        )
    }
}

private fun Result<List<WikiVersion>>.versions(failure: Int): WikiPageFeature.Versions = fold(
    onSuccess = { WikiPageFeature.Versions.Loaded(it) },
    onFailure = { WikiPageFeature.Versions.Failed(it.workspaceError().summary(localized(failure))) },
)

/** The pages that were deleted, to bring one back. */
class WikiDeletedFeature : Reducer<WikiDeletedFeature.State, WikiDeletedFeature.Action> {
    data class State(
        val server: OpenCodeServer,
        val projectID: String,
        val pages: WikiPageFeature.Versions = WikiPageFeature.Versions.Loading,
        val busyID: String? = null,
        val error: String? = null,
    )

    sealed interface Action {
        data object Appeared : Action
        data class Loaded(val result: Result<List<WikiVersion>>) : Action
        data class RestoreTapped(val versionID: String) : Action
        data class Restored(val error: OpenCodeClientError?) : Action
        data object ErrorDismissed : Action
    }

    private val wiki by Dependency(WikiClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val client = wiki
        return when (action) {
            Action.Appeared -> Reduced(state, request(Action::Loaded) { client.deleted(state.server, state.projectID) })

            is Action.Loaded -> Reduced(state.copy(pages = action.result.versions(R.string.drawer_wiki_deleted_load_failed)))

            is Action.RestoreTapped -> {
                if (state.busyID != null) return Reduced(state)
                haptics.play(Haptic.confirm)
                Reduced(
                    state.copy(busyID = action.versionID, error = null),
                    attempt(Action::Restored) { client.restore(state.server, state.projectID, action.versionID) },
                )
            }

            is Action.Restored -> {
                val next = state.copy(busyID = null)
                if (action.error == null) return Reduced(next, Effect.send(Action.Appeared))
                haptics.play(Haptic.error)
                Reduced(next.copy(error = action.error.summary(localized(R.string.drawer_wiki_page_restore_failed))))
            }

            Action.ErrorDismissed -> Reduced(state.copy(error = null))
        }
    }
}
