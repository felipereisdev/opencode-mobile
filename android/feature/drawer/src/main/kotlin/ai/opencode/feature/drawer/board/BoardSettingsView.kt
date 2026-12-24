package ai.opencode.feature.drawer.board

import ai.opencode.core.R as CoreR
import ai.opencode.core.diagnostics.HidesFromScreenshots
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.collectState
import ai.opencode.core.strings.localized
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.settings.SettingsButtonRow
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsFooterText
import ai.opencode.feature.settings.SettingsMenuOption
import ai.opencode.feature.settings.SettingsMenuRow
import ai.opencode.feature.settings.SettingsRowFrame
import ai.opencode.feature.settings.SettingsRowText
import ai.opencode.feature.settings.SettingsSection
import ai.opencode.feature.settings.SettingsSegmentedControl
import ai.opencode.feature.settings.SettingsToggleRow
import ai.opencode.feature.settings.SettingsValueRow
import ai.opencode.feature.settings.footerText
import ai.opencode.server.model.BoardRole
import ai.opencode.server.model.BoardSettings
import ai.opencode.server.model.GitHostConnection
import ai.opencode.server.model.IssueHost
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

private typealias BoardSettingsStore = StoreOf<BoardSettingsFeature.State, BoardSettingsFeature.Action>

@Suppress("EnumEntryName")
private enum class SettingsTab { models, autopilot, connections }

private val SettingsTab.title: String
    get() = when (this) {
        SettingsTab.models -> localized(R.string.drawer_board_settings_models)
        SettingsTab.autopilot -> localized(R.string.drawer_board_settings_autopilot)
        SettingsTab.connections -> localized(R.string.drawer_board_settings_connections)
    }

@Composable
internal fun BoardSettingsView(store: BoardSettingsStore, back: () -> Unit, openForm: () -> Unit) {
    val state by store.collectState()
    var tab by rememberSaveable { mutableStateOf(SettingsTab.models) }
    LaunchedEffect(store) { if (store.state.settings == null) store.send(BoardSettingsFeature.Action.Appeared) }
    val settings = state.settings
    WorkspaceScaffold(
        title = stringResource(R.string.drawer_board_settings_title),
        navigation = { WorkspaceBackButton(back) },
        header = {
            SettingsSegmentedControl(SettingsTab.entries, tab, { it.title }, { tab = it }, Modifier.padding(horizontal = 16.dp))
        },
        error = state.error,
        onErrorDismiss = { store.send(BoardSettingsFeature.Action.ErrorDismissed) },
        isLoading = tab != SettingsTab.connections && settings == null && state.loadError == null,
    ) {
        when {
            tab == SettingsTab.connections -> item(key = "connections") { Connections(state, store, openForm) }
            settings == null -> state.loadError?.let { error -> item(key = "retry") { SettingsSection { Retry(error, store) } } }
            tab == SettingsTab.models -> {
                if (state.projects.isNotEmpty()) item(key = "scope") { ModelScope(state, store) }
                item(key = "models") { Models(state, store) }
            }
            else -> item(key = "autopilot") { Autopilot(state, settings, store) }
        }
    }
    state.pendingRemoval?.let { connection ->
        WorkspaceConfirmation(
            stringResource(R.string.drawer_board_connection_remove_title),
            stringResource(R.string.drawer_board_connection_remove_message, connection.name),
            stringResource(CoreR.string.common_remove),
            onConfirm = { store.send(BoardSettingsFeature.Action.RemoveConnectionConfirmed) },
            onDismiss = { store.send(BoardSettingsFeature.Action.RemoveConnectionCancelled) },
        )
    }
}

@Composable
private fun Retry(error: String, store: BoardSettingsStore) {
    WorkspaceTextRow(error, color = OpenCodeTheme.colors.danger)
    SettingsDivider()
    SettingsButtonRow(stringResource(CoreR.string.common_try_again), onClick = { store.send(BoardSettingsFeature.Action.RetryTapped) })
}

@Composable
private fun ModelScope(state: BoardSettingsFeature.State, store: BoardSettingsStore) =
    SettingsSection(footer = footerText(stringResource(R.string.drawer_board_settings_scope_footer))) {
        val all = stringResource(R.string.drawer_projects_all)
        SettingsMenuRow(
            title = stringResource(R.string.drawer_board_settings_scope),
            value = state.scope?.name ?: all,
            selection = state.scopeID,
            options = listOf(SettingsMenuOption<String?>(null, all)) + state.projects.map { SettingsMenuOption<String?>(it.id, it.name) },
            onSelect = { store.send(BoardSettingsFeature.Action.ScopePicked(it)) },
        )
    }

@Composable
private fun Models(state: BoardSettingsFeature.State, store: BoardSettingsStore) = SettingsSection {
    state.roles.forEachIndexed { index, role ->
        if (index > 0) SettingsDivider()
        RoleModelRow(
            title = role.title,
            emptyTitle = state.emptyTitle(role),
            selection = state.model(role),
            choices = state.models,
            onPick = { store.send(BoardSettingsFeature.Action.ModelPicked(role, it)) },
            hint = if (state.scopeID == null) role.hint else null,
            enabled = role.name !in state.saving,
        )
    }
}

@Composable
private fun Autopilot(state: BoardSettingsFeature.State, settings: BoardSettings, store: BoardSettingsStore) {
    val savesKey = BoardSettingsFeature.KEY_SETTING in state.saving
    SettingsSection(footer = footerText(stringResource(R.string.drawer_board_jev_key_footer))) {
        if (settings.hasJevKey) {
            SettingsValueRow(stringResource(R.string.drawer_board_jev_key), stringResource(R.string.drawer_board_jev_key_saved))
            SettingsDivider()
            SettingsButtonRow(
                stringResource(R.string.drawer_board_jev_key_remove),
                onClick = { store.send(BoardSettingsFeature.Action.KeyRemoved) },
                destructive = true,
                enabled = !savesKey,
            )
            SettingsDivider()
        }
        // The key is a credential.
        if (state.jevKey.isNotEmpty()) HidesFromScreenshots()
        WorkspaceField(
            stringResource(R.string.drawer_board_jev_key),
            state.jevKey,
            { store.send(BoardSettingsFeature.Action.KeyChanged(it)) },
            placeholder = stringResource(if (settings.hasJevKey) R.string.drawer_board_jev_key_replace_prompt else R.string.drawer_board_jev_key_prompt),
            enabled = !savesKey,
            keyboardOptions = SecretKeyboard,
            visualTransformation = PasswordVisualTransformation(),
        )
        if (state.jevKey.isNotEmpty()) {
            SettingsDivider()
            SettingsButtonRow(
                stringResource(if (state.isTestingKey) R.string.drawer_board_jev_key_testing else R.string.drawer_board_jev_key_save),
                onClick = { store.send(BoardSettingsFeature.Action.KeySaved) },
                enabled = !savesKey,
            )
        }
    }
    SettingsSection(footer = footerText(stringResource(R.string.drawer_board_autonomy_footer))) {
        SettingsMenuRow(
            title = stringResource(R.string.drawer_board_autonomy),
            value = settings.autonomy.title,
            selection = settings.autonomy,
            options = BoardSettings.Autonomy.entries.map { SettingsMenuOption(it, it.title) },
            onSelect = { store.send(BoardSettingsFeature.Action.AutonomyPicked(it)) },
        )
    }
    SettingsSection(footer = footerText(stringResource(R.string.drawer_board_approve_plans_footer))) {
        SettingsToggleRow(
            stringResource(R.string.drawer_board_approve_plans),
            settings.autoApprovePlan,
            { store.send(BoardSettingsFeature.Action.ApprovesPlansChanged(it)) },
            enabled = "autoApprovePlan" !in state.saving,
        )
    }
    SettingsSection(footer = footerText(stringResource(R.string.drawer_board_auto_publish_footer))) {
        SettingsToggleRow(
            stringResource(R.string.drawer_board_auto_publish),
            settings.autoPublish,
            { store.send(BoardSettingsFeature.Action.PublishesChanged(it)) },
            enabled = "autoPublish" !in state.saving,
        )
    }
    state.wiki?.let { wiki ->
        val footer = stringResource(if (settings.hasJevKey) R.string.drawer_board_curate_footer else R.string.drawer_board_curate_footer_no_key)
        SettingsSection(footer = footerText(footer)) {
            SettingsToggleRow(
                stringResource(R.string.drawer_board_curate),
                wiki.autoCurate && settings.hasJevKey,
                { store.send(BoardSettingsFeature.Action.CuratesChanged(it)) },
                enabled = settings.hasJevKey && BoardSettingsFeature.CURATE_SETTING !in state.saving,
            )
        }
    }
}

@Composable
private fun Connections(state: BoardSettingsFeature.State, store: BoardSettingsStore, openForm: () -> Unit) =
    SettingsSection(footer = footerText(stringResource(R.string.drawer_board_connections_footer))) {
        val connections = state.connections
        val error = state.connectionsError
        when {
            connections != null -> {
                if (connections.isEmpty()) WorkspaceTextRow(stringResource(R.string.drawer_board_connections_empty))
                connections.forEachIndexed { index, connection ->
                    if (index > 0) SettingsDivider()
                    ConnectionRow(connection, connection.id in state.saving, store, openForm)
                }
                SettingsDivider()
                SettingsButtonRow(
                    stringResource(R.string.drawer_board_connection_add),
                    onClick = {
                        store.send(BoardSettingsFeature.Action.AddConnectionTapped)
                        openForm()
                    },
                    symbol = SFSymbol.Plus,
                )
            }
            error != null -> Retry(error, store)
            else -> WorkspaceTextRow(stringResource(R.string.drawer_board_connections_loading), isBusy = true)
        }
    }

@Composable
private fun ConnectionRow(connection: GitHostConnection, isBusy: Boolean, store: BoardSettingsStore, openForm: () -> Unit) = SettingsRowFrame {
    SettingsRowText(connection.name, "${connection.provider.title} · ${connection.username} · ${connection.url}", Modifier.weight(1f))
    if (isBusy) {
        WorkspaceSpinner()
    } else {
        WorkspaceMenu("connection-more", stringResource(R.string.drawer_board_connection_actions, connection.name)) { dismiss ->
            WorkspaceMenuItem(stringResource(R.string.drawer_board_connection_change), SFSymbol.Pencil, dismiss) {
                store.send(BoardSettingsFeature.Action.EditConnectionTapped(connection))
                openForm()
            }
            WorkspaceMenuItem(stringResource(CoreR.string.common_remove), SFSymbol.Trash, dismiss, isDestructive = true) {
                store.send(BoardSettingsFeature.Action.RemoveConnectionTapped(connection))
            }
        }
    }
}

private val SecretKeyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password)

/** A connection being added, or a saved one being renamed or given a new token. */
@Composable
internal fun ConnectionFormView(store: BoardSettingsStore, back: () -> Unit) {
    val state by store.collectState()
    val form = state.form
    // Saved or cancelled: the form is gone.
    LaunchedEffect(form == null) { if (form == null) back() }
    val leave = { if (store.state.form?.isSaving != true) store.send(BoardSettingsFeature.Action.ConnectionCancelled) }
    BackHandler(onBack = leave)
    val shown = form ?: BoardSettingsFeature.ConnectionForm()
    val edit = { change: BoardSettingsFeature.ConnectionForm.() -> BoardSettingsFeature.ConnectionForm ->
        store.state.form?.let { store.send(BoardSettingsFeature.Action.FormChanged(it.change())) }
        Unit
    }
    if (shown.token.isNotEmpty()) HidesFromScreenshots()
    val isNew = shown.id == null
    val enabled = !shown.isSaving
    WorkspaceScaffold(
        title = stringResource(if (isNew) R.string.drawer_board_connection_add else R.string.drawer_board_connection_edit),
        navigation = { WorkspaceCloseButton(leave, enabled = enabled) },
        actions = {
            WorkspaceSubmitButton(stringResource(CoreR.string.common_save), shown.isSaving, shown.canSave) {
                store.send(BoardSettingsFeature.Action.ConnectionSubmitted)
            }
        },
    ) {
        item(key = "form") {
            shown.error?.let { Text(it, color = OpenCodeTheme.colors.danger, modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp)) }
            SettingsSection(
                footer = if (shown.isInsecure) {
                    { Text(stringResource(R.string.drawer_board_connection_insecure), color = OpenCodeTheme.colors.warning) }
                } else {
                    null
                },
            ) {
                if (isNew) {
                    SettingsMenuRow(
                        title = stringResource(R.string.drawer_board_connection_provider),
                        value = shown.provider.title,
                        selection = shown.provider,
                        options = IssueHost.entries.map { SettingsMenuOption(it, it.title) },
                        onSelect = { store.send(BoardSettingsFeature.Action.ProviderPicked(it)) },
                    )
                    SettingsDivider()
                }
                WorkspaceField(
                    stringResource(R.string.drawer_workspace_name),
                    shown.name,
                    { text -> edit { copy(name = text) } },
                    placeholder = shown.provider.title,
                    enabled = enabled,
                )
                if (isNew) {
                    WorkspaceField(
                        stringResource(R.string.drawer_board_connection_address),
                        shown.url,
                        { text -> edit { copy(url = text) } },
                        placeholder = shown.provider.addressPrompt,
                        enabled = enabled,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    )
                    if (shown.provider == IssueHost.jira) {
                        WorkspaceField(
                            stringResource(R.string.drawer_board_connection_email),
                            shown.email,
                            { text -> edit { copy(email = text) } },
                            placeholder = stringResource(R.string.drawer_board_connection_email_prompt),
                            enabled = enabled,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Email),
                        )
                    }
                }
            }
            SettingsSection(footer = { SettingsFooterText(shown.provider.tokenHint) }) {
                WorkspaceField(
                    stringResource(R.string.drawer_board_connection_token),
                    shown.token,
                    { text -> edit { copy(token = text) } },
                    placeholder = if (isNew) shown.provider.tokenPrompt else stringResource(R.string.drawer_board_connection_token_keep),
                    enabled = enabled,
                    keyboardOptions = SecretKeyboard,
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        }
    }
}

internal val BoardRole.title: String
    get() = localized(
        when (this) {
            BoardRole.orchestrator -> R.string.drawer_board_role_orchestrator
            BoardRole.plan -> R.string.drawer_board_stage_plan
            BoardRole.implement -> R.string.drawer_board_stage_implement
            BoardRole.review -> R.string.drawer_board_stage_review
            BoardRole.qa -> R.string.drawer_board_stage_qa
            BoardRole.describe -> R.string.drawer_board_role_describe
            BoardRole.wiki -> R.string.drawer_board_role_wiki
        },
    )

internal val BoardRole.hint: String
    get() = localized(
        when (this) {
            BoardRole.orchestrator -> R.string.drawer_board_role_orchestrator_hint
            BoardRole.plan -> R.string.drawer_board_role_plan_hint
            BoardRole.implement -> R.string.drawer_board_role_implement_hint
            BoardRole.review -> R.string.drawer_board_role_review_hint
            BoardRole.qa -> R.string.drawer_board_role_qa_hint
            BoardRole.describe -> R.string.drawer_board_role_describe_hint
            BoardRole.wiki -> R.string.drawer_board_role_wiki_hint
        },
    )
