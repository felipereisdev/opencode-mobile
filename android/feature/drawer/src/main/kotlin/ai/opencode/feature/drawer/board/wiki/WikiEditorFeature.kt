package ai.opencode.feature.drawer.board.wiki

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.board.request
import ai.opencode.feature.drawer.board.summary
import ai.opencode.feature.drawer.board.workspaceError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.WikiClient
import ai.opencode.server.model.NewWikiPage
import ai.opencode.server.model.WikiPage
import ai.opencode.server.model.WikiPageChange

/** A new wiki page, or an edit that a newer version can refuse. */
class WikiEditorFeature : Reducer<WikiEditorFeature.State, WikiEditorFeature.Action> {
    data class State(
        val server: OpenCodeServer,
        val projectID: String,
        /** The page as it was opened; null writes a new one. */
        val page: WikiPage? = null,
        val title: String = page?.title.orEmpty(),
        val slug: String = "",
        val summary: String = page?.summary.orEmpty(),
        val content: String = page?.content.orEmpty(),
        val isSaving: Boolean = false,
        /** The server refused an edit: the page may have changed since it was opened, which its words say. */
        val offersReload: Boolean = false,
        val error: String? = null,
        val saved: WikiPage? = null,
    ) {
        val canSave: Boolean
            get() = !isSaving && title.isNotBlank() && summary.isNotBlank() && summary.length <= SUMMARY_LIMIT

        val hasChanges: Boolean
            get() = title != page?.title.orEmpty() || summary != page?.summary.orEmpty() ||
                content != page?.content.orEmpty() || slug.isNotEmpty()
    }

    sealed interface Action {
        data class TitleChanged(val text: String) : Action
        data class SlugChanged(val text: String) : Action
        data class SummaryChanged(val text: String) : Action
        data class ContentChanged(val text: String) : Action
        data object SaveTapped : Action
        data class SaveFinished(val result: Result<WikiPage>) : Action

        /** Puts the latest version in the editor in place of the edit. */
        data object ReloadTapped : Action
        data class Reloaded(val result: Result<WikiPage>) : Action
    }

    private val wiki by Dependency(WikiClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        val project = state.projectID
        val client = wiki
        return when (action) {
            is Action.TitleChanged -> Reduced(state.copy(title = action.text))
            is Action.SlugChanged -> Reduced(state.copy(slug = action.text))
            // Agents read the summary as one line.
            is Action.SummaryChanged -> Reduced(state.copy(summary = action.text.replace('\n', ' ')))
            is Action.ContentChanged -> Reduced(state.copy(content = action.text))

            Action.SaveTapped -> {
                if (!state.canSave) return Reduced(state)
                haptics.play(Haptic.confirm)
                val title = state.title.trim()
                val summary = state.summary.trim()
                val page = state.page
                Reduced(
                    state.copy(isSaving = true, error = null),
                    request(Action::SaveFinished) {
                        if (page != null) {
                            client.update(server, project, page.slug, WikiPageChange(title, summary, state.content, page.version))
                        } else {
                            client.create(server, project, NewWikiPage(state.slug.trim().ifEmpty { null }, title, summary, state.content))
                        }
                    },
                )
            }

            is Action.SaveFinished -> action.result.fold(
                onSuccess = { Reduced(state.copy(isSaving = false, saved = it)) },
                onFailure = {
                    val error = it.workspaceError()
                    haptics.play(Haptic.error)
                    Reduced(
                        state.copy(
                            isSaving = false,
                            offersReload = state.page != null && error.answer != null,
                            error = error.summary(localized(R.string.drawer_wiki_page_save_failed)),
                        ),
                    )
                },
            )

            Action.ReloadTapped -> {
                val slug = state.page?.slug
                if (slug == null || state.isSaving) return Reduced(state)
                Reduced(state.copy(isSaving = true), request(Action::Reloaded) { client.page(server, project, slug) })
            }

            is Action.Reloaded -> Reduced(
                action.result.fold(
                    onSuccess = { State(server, project, it) },
                    onFailure = {
                        state.copy(isSaving = false, error = it.workspaceError().summary(localized(R.string.drawer_wiki_page_load_failed)))
                    },
                ),
            )
        }
    }

    companion object {
        const val SUMMARY_LIMIT = 240
    }
}
