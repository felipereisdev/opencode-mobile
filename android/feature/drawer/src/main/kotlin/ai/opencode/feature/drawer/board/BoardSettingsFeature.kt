package ai.opencode.feature.drawer.board

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.server.BoardClient
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.RegisteredProjectClient
import ai.opencode.server.ServerFlag
import ai.opencode.server.WikiClient
import ai.opencode.server.model.BoardRole
import ai.opencode.server.model.BoardSettings
import ai.opencode.server.model.BoardSettingsChange
import ai.opencode.server.model.GitHostConnection
import ai.opencode.server.model.GitHostConnectionChange
import ai.opencode.server.model.IssueHost
import ai.opencode.server.model.NewGitHostConnection
import ai.opencode.server.model.OpenCodeModelCatalog
import ai.opencode.server.model.OpenCodeModelRef
import ai.opencode.server.model.RegisteredProject
import ai.opencode.server.model.RegisteredProjectInput
import ai.opencode.server.model.RoleModelChange
import ai.opencode.server.model.WikiSettings

/**
 * The board's settings: the model of each role, for every project or for one; the autopilot; and
 * the hosts issues and pull requests are on.
 */
class BoardSettingsFeature : Reducer<BoardSettingsFeature.State, BoardSettingsFeature.Action> {
    /** A connection being added, or a saved one being renamed or given a new token. */
    data class ConnectionForm(
        /** Null adds one. */
        val id: String? = null,
        val provider: IssueHost = IssueHost.github,
        val name: String = "",
        val url: String = IssueHost.github.defaultAddress,
        val email: String = "",
        val token: String = "",
        val isSaving: Boolean = false,
        val error: String? = null,
    ) {
        /** The token would travel unencrypted. */
        val isInsecure: Boolean get() = url.trim().startsWith("http://", ignoreCase = true)

        val canSave: Boolean
            get() = !isSaving && name.isNotBlank() &&
                (id != null || (url.isNotBlank() && token.isNotBlank() && (provider != IssueHost.jira || email.isNotBlank())))

        override fun toString(): String = "ConnectionForm(id=$id, provider=$provider, isSaving=$isSaving)"
    }

    data class State(
        val server: OpenCodeServer,
        val projects: List<RegisteredProject> = emptyList(),
        val flags: Set<ServerFlag> = emptySet(),
        val settings: BoardSettings? = null,
        val wiki: WikiSettings? = null,
        val connections: List<GitHostConnection>? = null,
        val models: ModelChoices = ModelChoices(),
        /** Null sets every project's models. */
        val scopeID: String? = null,
        val loadError: String? = null,
        val connectionsError: String? = null,
        val error: String? = null,
        /** The key being pasted; dropped once it's saved. */
        val jevKey: String = "",
        val isTestingKey: Boolean = false,
        /** Changes in flight, by what they change. */
        val saving: Set<String> = emptySet(),
        val form: ConnectionForm? = null,
        val pendingRemoval: GitHostConnection? = null,
    ) {
        val scope: RegisteredProject? get() = projects.firstOrNull { it.id == scopeID }

        /** The wiki's agent runs only on a server that proposes pages by itself. */
        val roles: List<BoardRole>
            get() = BoardRole.entries.filter { it != BoardRole.wiki || ServerFlag.proactiveWiki in flags }

        fun model(role: BoardRole): OpenCodeModelRef? =
            if (scopeID == null) settings?.models?.get(role) else scope?.models?.get(role)

        /** What no model means for the role: a project follows every project's. */
        fun emptyTitle(role: BoardRole): String {
            if (scopeID == null) return localized(R.string.drawer_board_model_default)
            return settings?.models?.get(role)?.let { localized(R.string.drawer_board_settings_inherits, models.title(it)) }
                ?: localized(R.string.drawer_board_settings_inherits_default)
        }

        override fun toString(): String = "BoardSettingsFeature.State(saving=$saving)"
    }

    sealed interface Action {
        data object Appeared : Action
        data object RetryTapped : Action
        data class SettingsLoaded(val result: Result<BoardSettings>) : Action
        data class WikiLoaded(val result: Result<WikiSettings>) : Action
        data class ModelsLoaded(val result: Result<OpenCodeModelCatalog>) : Action
        data class ConnectionsLoaded(val result: Result<List<GitHostConnection>>) : Action
        data class ScopePicked(val projectID: String?) : Action
        data class ModelPicked(val role: BoardRole, val model: OpenCodeModelRef?) : Action
        data class ProjectSaved(val role: BoardRole, val result: Result<RegisteredProject>) : Action
        data class AutonomyPicked(val autonomy: BoardSettings.Autonomy) : Action
        data class ApprovesPlansChanged(val on: Boolean) : Action
        data class PublishesChanged(val on: Boolean) : Action
        data class CuratesChanged(val on: Boolean) : Action
        data class KeyChanged(val text: String) : Action {
            override fun toString(): String = "KeyChanged"
        }
        data object KeySaved : Action
        data object KeyRemoved : Action
        data class SettingSaved(val key: String, val result: Result<BoardSettings>) : Action
        data class CurateSaved(val result: Result<WikiSettings>) : Action
        data object AddConnectionTapped : Action
        data class EditConnectionTapped(val connection: GitHostConnection) : Action
        data class ProviderPicked(val provider: IssueHost) : Action

        /** The form's fields, as written; its provider changes through [ProviderPicked]. */
        data class FormChanged(val form: ConnectionForm) : Action
        data object ConnectionCancelled : Action
        data object ConnectionSubmitted : Action
        data class ConnectionSaved(val error: OpenCodeClientError?) : Action
        data class RemoveConnectionTapped(val connection: GitHostConnection) : Action
        data object RemoveConnectionCancelled : Action
        data object RemoveConnectionConfirmed : Action
        data class ConnectionRemoved(val id: String, val error: OpenCodeClientError?) : Action
        data object ErrorDismissed : Action
    }

    private val board by Dependency(BoardClient)
    private val wikiClient by Dependency(WikiClient)
    private val registry by Dependency(RegisteredProjectClient)
    private val openCodeClient by Dependency(OpenCodeClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        return when (action) {
            Action.Appeared, Action.RetryTapped -> {
                val board = board
                val wiki = wikiClient
                val catalog = openCodeClient
                Reduced(
                    state.copy(loadError = null, connectionsError = null),
                    Effect.merge(
                        request(Action::SettingsLoaded) { board.settings(server) },
                        request(Action::WikiLoaded) { wiki.settings(server) },
                        request(Action::ModelsLoaded) { catalog.modelCatalog(server, null) },
                        readConnections(server),
                    ),
                )
            }

            is Action.SettingsLoaded -> Reduced(
                action.result.fold(
                    onSuccess = { state.copy(settings = it) },
                    onFailure = { state.copy(loadError = it.workspaceError().summary(localized(R.string.drawer_board_settings_load_failed))) },
                ),
            )

            is Action.WikiLoaded -> Reduced(state.copy(wiki = action.result.getOrDefault(state.wiki)))

            is Action.ModelsLoaded -> Reduced(action.result.fold({ state.copy(models = ModelChoices(it.models)) }, { state }))

            is Action.ConnectionsLoaded -> Reduced(
                action.result.fold(
                    onSuccess = { state.copy(connections = it, connectionsError = null) },
                    onFailure = { state.copy(connectionsError = it.workspaceError().summary(localized(R.string.drawer_board_connections_load_failed))) },
                ),
            )

            is Action.ScopePicked -> Reduced(state.copy(scopeID = action.projectID))

            is Action.ModelPicked -> {
                if (action.model == state.model(action.role)) return Reduced(state)
                val scope = state.scope ?: return save(state, BoardSettingsChange.Model(action.role, action.model), action.role.name)
                if (action.role.name in state.saving) return Reduced(state)
                haptics.play(Haptic.selection)
                val client = registry
                val input = RegisteredProjectInput(models = RoleModelChange(action.role, action.model))
                Reduced(
                    state.copy(saving = state.saving + action.role.name, error = null),
                    request({ Action.ProjectSaved(action.role, it) }) { client.update(server, scope.id, input) },
                )
            }

            is Action.ProjectSaved -> {
                val next = state.copy(saving = state.saving - action.role.name)
                Reduced(
                    action.result.fold(
                        onSuccess = { saved -> next.copy(projects = next.projects.map { if (it.id == saved.id) saved else it }) },
                        onFailure = { failing(next, it, R.string.drawer_board_model_save_failed) },
                    ),
                )
            }

            is Action.AutonomyPicked ->
                if (action.autonomy == state.settings?.autonomy) Reduced(state)
                else save(state, BoardSettingsChange.Autonomy(action.autonomy), "autonomy")

            is Action.ApprovesPlansChanged -> save(state, BoardSettingsChange.AutoApprovePlan(action.on), "autoApprovePlan")
            is Action.PublishesChanged -> save(state, BoardSettingsChange.AutoPublish(action.on), "autoPublish")

            is Action.CuratesChanged -> {
                if (CURATE_SETTING in state.saving) return Reduced(state)
                haptics.play(Haptic.selection)
                val client = wikiClient
                Reduced(
                    state.copy(saving = state.saving + CURATE_SETTING, error = null),
                    request(Action::CurateSaved) { client.updateSettings(server, WikiSettings(autoCurate = action.on)) },
                )
            }

            is Action.CurateSaved -> {
                val next = state.copy(saving = state.saving - CURATE_SETTING)
                Reduced(action.result.fold({ next.copy(wiki = it) }, { failing(next, it, R.string.drawer_board_wiki_setting_failed) }))
            }

            is Action.KeyChanged -> Reduced(state.copy(jevKey = action.text))

            Action.KeySaved -> {
                val key = state.jevKey.trim()
                if (key.isEmpty()) Reduced(state)
                else save(state.copy(isTestingKey = true), BoardSettingsChange.JevKey(key), KEY_SETTING)
            }

            Action.KeyRemoved -> save(state, BoardSettingsChange.JevKey(null), KEY_SETTING)

            is Action.SettingSaved -> {
                val isKey = action.key == KEY_SETTING
                val next = state.copy(saving = state.saving - action.key, isTestingKey = state.isTestingKey && !isKey)
                Reduced(
                    action.result.fold(
                        onSuccess = { next.copy(settings = it, jevKey = if (isKey) "" else next.jevKey) },
                        onFailure = { failing(next, it, if (isKey) R.string.drawer_board_key_failed else R.string.drawer_board_settings_save_failed) },
                    ),
                )
            }

            Action.AddConnectionTapped -> Reduced(state.copy(form = ConnectionForm()))

            is Action.EditConnectionTapped -> Reduced(
                state.copy(form = action.connection.let { ConnectionForm(it.id, it.provider, name = it.name, url = it.url) }),
            )

            is Action.ProviderPicked -> {
                val form = state.form
                if (form == null || form.id != null || form.provider == action.provider) return Reduced(state)
                // An address the person wrote stays.
                val url = if (form.url.isEmpty() || form.url == form.provider.defaultAddress) action.provider.defaultAddress else form.url
                Reduced(state.copy(form = form.copy(provider = action.provider, url = url, error = null)))
            }

            is Action.FormChanged -> Reduced(if (state.form?.isSaving != false) state else state.copy(form = action.form))

            Action.ConnectionCancelled -> Reduced(state.copy(form = null))

            Action.ConnectionSubmitted -> submit(state)

            is Action.ConnectionSaved -> {
                val error = action.error ?: return Reduced(state.copy(form = null), readConnections(server))
                haptics.play(Haptic.error)
                val message = error.summary(localized(R.string.drawer_board_connection_save_failed))
                Reduced(state.copy(form = state.form?.copy(isSaving = false, error = message)))
            }

            is Action.RemoveConnectionTapped -> Reduced(state.copy(pendingRemoval = action.connection))
            Action.RemoveConnectionCancelled -> Reduced(state.copy(pendingRemoval = null))

            Action.RemoveConnectionConfirmed -> {
                val id = state.pendingRemoval?.id ?: return Reduced(state)
                val next = state.copy(pendingRemoval = null)
                if (id in state.saving) return Reduced(next)
                haptics.play(Haptic.confirm)
                val client = board
                Reduced(
                    next.copy(saving = next.saving + id, error = null),
                    attempt({ Action.ConnectionRemoved(id, it) }) { client.deleteConnection(server, id) },
                )
            }

            is Action.ConnectionRemoved -> {
                val next = state.copy(saving = state.saving - action.id)
                Reduced(
                    action.error?.let { failing(next, it, R.string.drawer_board_connection_remove_failed) } ?: next,
                    readConnections(server),
                )
            }

            Action.ErrorDismissed -> Reduced(state.copy(error = null))
        }
    }

    private fun failing(state: State, error: Throwable, failure: Int): State {
        haptics.play(Haptic.error)
        return state.copy(error = error.workspaceError().summary(localized(failure)))
    }

    private fun save(state: State, change: BoardSettingsChange, key: String): Reduced<State, Action> {
        if (key in state.saving) return Reduced(state)
        haptics.play(Haptic.selection)
        val client = board
        return Reduced(
            state.copy(saving = state.saving + key, error = null),
            request({ Action.SettingSaved(key, it) }) { client.updateSettings(state.server, change) },
        )
    }

    private fun submit(state: State): Reduced<State, Action> {
        val form = state.form
        if (form == null || !form.canSave) return Reduced(state)
        haptics.play(Haptic.confirm)
        val client = board
        val server = state.server
        val token = form.token.trim()
        return Reduced(
            state.copy(form = form.copy(isSaving = true, error = null)),
            attempt(Action::ConnectionSaved) {
                if (form.id != null) {
                    client.updateConnection(server, form.id, GitHostConnectionChange(name = form.name.trim(), token = token.ifEmpty { null }))
                } else {
                    client.addConnection(
                        server,
                        NewGitHostConnection(
                            provider = form.provider,
                            name = form.name.trim(),
                            url = form.url.trim(),
                            email = if (form.provider == IssueHost.jira) form.email.trim() else null,
                            token = token,
                        ),
                    )
                }
            },
        )
    }

    private fun readConnections(server: OpenCodeServer): Effect<Action> {
        val client = board
        return request(Action::ConnectionsLoaded) { client.connections(server) }
    }

    companion object {
        const val KEY_SETTING = "jevKey"
        const val CURATE_SETTING = "curate"
    }
}

/** Where most people's account is; the other hosts have none. */
val IssueHost.defaultAddress: String get() = if (this == IssueHost.github) "https://github.com" else ""

val IssueHost.addressPrompt: String
    get() = when (this) {
        IssueHost.github -> "https://github.com"
        IssueHost.gitlab -> "https://gitlab.example.com"
        IssueHost.jira -> "https://acme.atlassian.net"
    }

val IssueHost.tokenPrompt: String
    get() = when (this) {
        IssueHost.github -> "ghp_… / github_pat_…"
        IssueHost.gitlab -> "glpat-…"
        IssueHost.jira -> "ATATT…"
    }

val IssueHost.tokenHint: String
    get() = localized(
        when (this) {
            IssueHost.github -> R.string.drawer_board_token_hint_github
            IssueHost.gitlab -> R.string.drawer_board_token_hint_gitlab
            IssueHost.jira -> R.string.drawer_board_token_hint_jira
        },
    )

val BoardSettings.Autonomy.title: String
    get() = localized(
        when (this) {
            BoardSettings.Autonomy.off -> R.string.drawer_board_autonomy_off
            BoardSettings.Autonomy.cautious -> R.string.drawer_board_autonomy_cautious
            BoardSettings.Autonomy.balanced -> R.string.drawer_board_autonomy_balanced
            BoardSettings.Autonomy.high -> R.string.drawer_board_autonomy_high
        },
    )
