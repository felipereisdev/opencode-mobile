package ai.opencode.feature.drawer.board.projects

import ai.opencode.core.R as CoreR
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.Store
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.collectState
import ai.opencode.core.store.scope
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.composer.OpenCodeBottomSheet
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.board.WorkspaceCloseButton
import ai.opencode.feature.drawer.board.WorkspaceDiscardConfirmation
import ai.opencode.feature.drawer.board.WorkspaceField
import ai.opencode.feature.drawer.board.WorkspaceScaffold
import ai.opencode.feature.drawer.board.WorkspaceSubmitButton
import ai.opencode.feature.drawer.board.WorkspaceTextRow
import ai.opencode.feature.session.FolderBrowserFeature
import ai.opencode.feature.session.FolderBrowserView
import ai.opencode.feature.settings.SettingsButtonRow
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsMenuOption
import ai.opencode.feature.settings.SettingsMenuRow
import ai.opencode.feature.settings.SettingsRowFrame
import ai.opencode.feature.settings.SettingsRowText
import ai.opencode.feature.settings.SettingsSection
import ai.opencode.feature.settings.SettingsValueRow
import ai.opencode.feature.settings.footerText
import ai.opencode.feature.settings.settingsSection
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.IssueHost
import ai.opencode.server.model.RepositoryInspection
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization

private typealias ProjectFormStore = StoreOf<ProjectFormFeature.State, ProjectFormFeature.Action>

private val PlainKeyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)

@Composable
internal fun ProjectFormView(store: ProjectFormStore, back: () -> Unit) {
    val state by store.collectState()
    var isPickingFolder by rememberSaveable { mutableStateOf(false) }
    var isDiscarding by rememberSaveable { mutableStateOf(false) }
    // Read once: coming back from a rotation must not read every folder again.
    LaunchedEffect(store) { if (store.state.entries.any { it.folder == ProjectFormFeature.Entry.Folder.Reading } || !store.state.hasReadConnections) store.send(ProjectFormFeature.Action.Appeared) }
    LaunchedEffect(state.saved) { if (state.saved != null) back() }
    val opened = rememberSaveable { store.state.fingerprint }
    val leave = { if (state.isSaving) Unit else if (state.fingerprint != opened) isDiscarding = true else back() }
    BackHandler(enabled = state.isSaving || state.fingerprint != opened, onBack = leave)
    val isNew = state.projectID == null
    val addFooter = stringResource(R.string.drawer_projects_add_repository_footer)
    WorkspaceScaffold(
        title = stringResource(if (isNew) R.string.drawer_projects_new else R.string.drawer_projects_edit),
        navigation = { WorkspaceCloseButton(leave, enabled = !state.isSaving) },
        actions = {
            WorkspaceSubmitButton(
                if (isNew) stringResource(R.string.drawer_workspace_create) else stringResource(CoreR.string.common_save),
                state.isSaving,
                state.canSave,
                Modifier.testTag("project-form-save"),
            ) { store.send(ProjectFormFeature.Action.SaveTapped) }
        },
    ) {
        state.error?.let { error ->
            item(key = "error") { SettingsSection { WorkspaceTextRow(error, color = OpenCodeTheme.colors.danger) } }
        }
        settingsSection(key = "name") {
            WorkspaceField(
                stringResource(R.string.drawer_workspace_name),
                state.name,
                { store.send(ProjectFormFeature.Action.NameChanged(it)) },
                placeholder = if (isNew) state.suggestedName ?: stringResource(R.string.drawer_projects_name_prompt) else null,
                enabled = !state.isSaving,
            )
            WorkspaceField(
                stringResource(R.string.drawer_projects_description),
                state.description,
                { store.send(ProjectFormFeature.Action.DescriptionChanged(it)) },
                placeholder = stringResource(R.string.drawer_projects_description_prompt),
                enabled = !state.isSaving,
                singleLine = false,
            )
        }
        items(state.entries, key = { "entry-${it.id}" }) { entry -> RepositorySection(state, entry, store) }
        settingsSection(key = "add", footer = footerText(addFooter)) {
            SettingsButtonRow(
                stringResource(R.string.drawer_projects_add_repository),
                onClick = { isPickingFolder = true },
                modifier = Modifier.testTag("project-add-repository"),
                symbol = SFSymbol.Plus,
                enabled = !state.isSaving,
            )
        }
        item(key = "tracker") { TrackerSection(state, store) }
    }
    if (isPickingFolder) {
        FolderPickerSheet(state.server, onDismiss = { isPickingFolder = false }) {
            isPickingFolder = false
            store.send(ProjectFormFeature.Action.FolderPicked(it))
        }
    }
    if (isDiscarding) {
        WorkspaceDiscardConfirmation(
            stringResource(R.string.drawer_workspace_discard_changes),
            onDiscard = {
                isDiscarding = false
                back()
            },
            onDismiss = { isDiscarding = false },
        )
    }
}

/** What the person can change, to tell whether they did. The branch a folder suggests isn't theirs. */
private val ProjectFormFeature.State.fingerprint: String
    get() = listOf(name, description, entries.map { it.directory to it.source }, tracker).toString()

@Composable
private fun RepositorySection(state: ProjectFormFeature.State, entry: ProjectFormFeature.Entry, store: ProjectFormStore) = SettingsSection {
    SettingsRowFrame { SettingsRowText(entry.name, entry.directory, Modifier.weight(1f)) }
    SettingsDivider()
    when (val folder = entry.folder) {
        ProjectFormFeature.Entry.Folder.Reading -> WorkspaceTextRow(stringResource(R.string.drawer_projects_folder_reading), isBusy = true)
        is ProjectFormFeature.Entry.Folder.Failed -> {
            WorkspaceTextRow(folder.message, color = OpenCodeTheme.colors.danger)
            SettingsDivider()
            SettingsButtonRow(stringResource(CoreR.string.common_try_again), onClick = { store.send(ProjectFormFeature.Action.RetryTapped(entry.id)) })
        }
        is ProjectFormFeature.Entry.Folder.Read ->
            if (!folder.inspection.git) {
                WorkspaceTextRow(stringResource(R.string.drawer_projects_no_git))
            } else {
                BaseBranchRow(entry, folder.inspection, store)
                SettingsDivider()
                GitHostRows(state, entry, folder.inspection, store)
            }
    }
    SettingsDivider()
    SettingsButtonRow(
        stringResource(R.string.drawer_projects_remove_repository),
        onClick = { store.send(ProjectFormFeature.Action.RemoveTapped(entry.id)) },
        destructive = true,
        enabled = !state.isSaving,
    )
}

@Composable
private fun BaseBranchRow(entry: ProjectFormFeature.Entry, inspection: RepositoryInspection, store: ProjectFormStore) {
    val base = entry.base
    // The saved branch may be gone from the folder.
    val branches = if (base == null || base in inspection.branches) inspection.branches else listOf(base) + inspection.branches
    SettingsMenuRow(
        title = stringResource(R.string.drawer_projects_base),
        value = base ?: stringResource(R.string.drawer_projects_base_choose),
        selection = base,
        options = branches.map { SettingsMenuOption<String?>(it, it) },
        onSelect = { branch -> if (branch != null) store.send(ProjectFormFeature.Action.BasePicked(entry.id, branch)) },
    )
}

@Composable
private fun GitHostRows(state: ProjectFormFeature.State, entry: ProjectFormFeature.Entry, inspection: RepositoryInspection, store: ProjectFormStore) {
    val host = stringResource(R.string.drawer_projects_host)
    when (val source = entry.source) {
        ProjectFormFeature.Entry.Source.Origin -> {
            val detected = inspection.detected
            SettingsValueRow(
                host,
                if (detected != null) stringResource(R.string.drawer_projects_host_origin, detected.project) else stringResource(R.string.drawer_projects_host_unknown),
            )
            SettingsDivider()
            val connection = state.gitHosts.firstOrNull()
            if (connection != null) {
                SettingsButtonRow(
                    stringResource(R.string.drawer_projects_host_other),
                    onClick = { store.send(ProjectFormFeature.Action.HostPicked(entry.id, connection.id)) },
                )
            } else {
                WorkspaceTextRow(stringResource(R.string.drawer_projects_host_none))
            }
        }
        is ProjectFormFeature.Entry.Source.Chosen -> {
            val connection = state.gitHosts.firstOrNull { it.id == source.connectionID }
            SettingsMenuRow(
                title = host,
                value = connection?.name ?: stringResource(R.string.drawer_projects_host_removed),
                selection = source.connectionID,
                options = state.gitHosts.map { SettingsMenuOption(it.id, it.name) },
                onSelect = { store.send(ProjectFormFeature.Action.HostPicked(entry.id, it)) },
            )
            WorkspaceField(
                stringResource(R.string.drawer_projects_repository),
                source.project,
                { store.send(ProjectFormFeature.Action.SourceEdited(entry.id, it)) },
                placeholder = stringResource(R.string.drawer_projects_repository_prompt),
                enabled = !state.isSaving,
                keyboardOptions = PlainKeyboard,
            )
            SettingsDivider()
            SettingsButtonRow(
                stringResource(R.string.drawer_projects_host_use_origin),
                onClick = { store.send(ProjectFormFeature.Action.OriginTapped(entry.id)) },
            )
        }
    }
}

@Composable
private fun TrackerSection(state: ProjectFormFeature.State, store: ProjectFormStore) {
    val tracker = state.tracker
    SettingsSection(
        header = stringResource(R.string.drawer_projects_tracker),
        footer = if (state.hasNoConnections) null else footerText(stringResource(R.string.drawer_projects_tracker_footer)),
    ) {
        if (state.hasNoConnections) {
            WorkspaceTextRow(stringResource(R.string.drawer_projects_tracker_none))
            return@SettingsSection
        }
        val none = stringResource(R.string.drawer_board_none)
        val choice = state.trackerChoice
        val value = when (choice) {
            ProjectFormFeature.ProviderChoice.None -> none
            ProjectFormFeature.ProviderChoice.Unread -> stringResource(R.string.drawer_projects_tracker_unread)
            ProjectFormFeature.ProviderChoice.Removed -> stringResource(R.string.drawer_projects_tracker_removed)
            is ProjectFormFeature.ProviderChoice.Provider -> choice.host.title
        }
        val options = listOf(SettingsMenuOption<ProjectFormFeature.ProviderChoice>(ProjectFormFeature.ProviderChoice.None, none)) +
            state.trackerProviders.map { SettingsMenuOption<ProjectFormFeature.ProviderChoice>(ProjectFormFeature.ProviderChoice.Provider(it), it.title) }
        SettingsMenuRow(
            title = stringResource(R.string.drawer_projects_tracker_provider),
            value = value,
            selection = choice,
            options = options,
            onSelect = { picked ->
                when (picked) {
                    ProjectFormFeature.ProviderChoice.None -> store.send(ProjectFormFeature.Action.TrackerProviderPicked(null))
                    is ProjectFormFeature.ProviderChoice.Provider -> store.send(ProjectFormFeature.Action.TrackerProviderPicked(picked.host))
                    ProjectFormFeature.ProviderChoice.Removed, ProjectFormFeature.ProviderChoice.Unread -> Unit
                }
            },
        )
        if (tracker != null) {
            val provider = state.trackerProvider
            if (provider != null) {
                SettingsDivider()
                SettingsMenuRow(
                    title = stringResource(R.string.drawer_projects_tracker_account),
                    value = state.trackerConnection?.name.orEmpty(),
                    selection = tracker.connectionID,
                    options = state.trackerAccounts.map { SettingsMenuOption(it.id, it.name) },
                    onSelect = { store.send(ProjectFormFeature.Action.TrackerAccountPicked(it)) },
                )
            }
            val isJira = provider == IssueHost.jira
            WorkspaceField(
                stringResource(if (isJira) R.string.drawer_projects_tracker_project else R.string.drawer_projects_repository),
                tracker.project,
                { store.send(ProjectFormFeature.Action.TrackerEdited(it)) },
                placeholder = stringResource(if (isJira) R.string.drawer_projects_tracker_project_prompt else R.string.drawer_projects_repository_prompt),
                enabled = !state.isSaving,
                keyboardOptions = PlainKeyboard,
            )
        }
    }
}

/** The server's folders, with the browser the Project sheet uses. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderPickerSheet(server: OpenCodeServer, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val store = remember(server) { Store(FolderPickerFeature.State(FolderBrowserFeature.State(server, routes = listOf(FolderBrowserFeature.Route(null)))), FolderPickerFeature()) }
    DisposableEffect(store) { onDispose { store.close() } }
    val state by store.collectState()
    LaunchedEffect(state.picked) { state.picked?.let(onPick) }
    // Back from the first folder leaves the browser.
    LaunchedEffect(state.browser.routes.isEmpty()) { if (state.browser.routes.isEmpty()) onDismiss() }
    val browser = remember(store) { store.scope<FolderPickerFeature.State, FolderBrowserFeature.Action, FolderBrowserFeature.State, FolderBrowserFeature.Action>(state = { it.browser }, action = { it }) }
    OpenCodeBottomSheet(onDismiss, rememberModalBottomSheetState(skipPartiallyExpanded = true), Modifier.imePadding()) {
        BackHandler { browser.send(FolderBrowserFeature.Action.RoutesChanged(state.browser.routes.dropLast(1))) }
        state.browser.routes.lastOrNull()?.let { route -> key(route) { FolderBrowserView(browser, route) } }
    }
}

/** The folder browser, and the folder chosen in it. */
internal class FolderPickerFeature : Reducer<FolderPickerFeature.State, FolderBrowserFeature.Action> {
    data class State(val browser: FolderBrowserFeature.State, val picked: String? = null)

    private val browser = FolderBrowserFeature()

    override fun reduce(state: State, action: FolderBrowserFeature.Action): Reduced<State, FolderBrowserFeature.Action> {
        val chosen = ((action as? FolderBrowserFeature.Action.Delegate)?.delegate as? FolderBrowserFeature.Delegate.Selected)?.directory
        val next = browser.reduce(state.browser, action)
        return Reduced(State(next.state, chosen ?: state.picked), next.effect)
    }
}
