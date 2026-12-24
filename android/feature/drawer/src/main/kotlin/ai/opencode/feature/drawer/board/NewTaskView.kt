package ai.opencode.feature.drawer.board

import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.collectState
import ai.opencode.feature.drawer.R
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsMenuOption
import ai.opencode.feature.settings.SettingsMenuRow
import ai.opencode.feature.settings.SettingsToggleRow
import ai.opencode.feature.settings.footerText
import ai.opencode.feature.settings.settingsSection
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

@Composable
internal fun NewTaskView(store: StoreOf<NewTaskFeature.State, NewTaskFeature.Action>, back: () -> Unit, onCreated: () -> Unit) {
    val state by store.collectState()
    var isDiscarding by rememberSaveable { mutableStateOf(false) }
    val title = remember { FocusRequester() }
    LaunchedEffect(store) {
        store.send(NewTaskFeature.Action.Appeared)
        if (!store.state.hasContent) title.requestFocus()
    }
    LaunchedEffect(state.created) {
        if (state.created == null) return@LaunchedEffect
        onCreated()
        back()
    }
    val leave = { if (state.isCreating) Unit else if (state.hasContent) isDiscarding = true else back() }
    BackHandler(enabled = state.hasContent || state.isCreating, onBack = leave)
    val names = state.project?.repositories?.map { it.name }.orEmpty()
    val repositories = if (names.size > 1) stringResource(R.string.drawer_board_new_task_repositories, names.joinToString(", ")) else null
    val notes = stringResource(R.string.drawer_board_notes)
    val describes = stringResource(R.string.drawer_board_new_task_describe_detail)
    WorkspaceScaffold(
        title = stringResource(R.string.drawer_board_new_task),
        navigation = { WorkspaceCloseButton(leave, enabled = !state.isCreating) },
        actions = {
            WorkspaceSubmitButton(stringResource(R.string.drawer_workspace_create), state.isCreating, state.canCreate, Modifier.testTag("new-task-create")) {
                store.send(NewTaskFeature.Action.CreateTapped)
            }
        },
        error = state.error,
        onErrorDismiss = { store.send(NewTaskFeature.Action.ErrorDismissed) },
    ) {
        settingsSection(key = "task", footer = repositories?.let(::footerText)) {
            WorkspaceField(
                stringResource(R.string.drawer_board_task_title),
                state.title,
                { store.send(NewTaskFeature.Action.TitleChanged(it)) },
                Modifier.focusRequester(title).testTag("new-task-title"),
                enabled = !state.isCreating,
                singleLine = false,
            )
            SettingsDivider()
            SettingsMenuRow(
                title = stringResource(R.string.drawer_board_project),
                value = state.project?.name.orEmpty(),
                selection = state.projectID.orEmpty(),
                options = state.choices.map { SettingsMenuOption(it.id, it.name) },
                onSelect = { store.send(NewTaskFeature.Action.ProjectPicked(it)) },
            )
        }
        settingsSection(key = "notes", header = notes) {
            MarkdownEditor(
                label = notes,
                placeholder = stringResource(R.string.drawer_board_description_prompt),
                text = state.notes,
                onTextChange = { store.send(NewTaskFeature.Action.NotesChanged(it)) },
                server = state.server,
                enabled = !state.isCreating,
                isUploading = state.uploads > 0,
                attach = { store.send(NewTaskFeature.Action.FilePicked(it)) },
                insertion = state.insertion,
            )
        }
        settingsSection(key = "describes", footer = footerText(describes)) {
            SettingsToggleRow(
                stringResource(R.string.drawer_board_new_task_describe),
                state.describes,
                { store.send(NewTaskFeature.Action.DescribesChanged(it)) },
                enabled = !state.isCreating,
            )
        }
        settingsSection(key = "options") {
            KindRow(state.kind) { store.send(NewTaskFeature.Action.KindPicked(it)) }
            SettingsDivider()
            RoleModelRow(
                stringResource(R.string.drawer_board_model),
                stringResource(R.string.drawer_board_model_board_default),
                state.model,
                state.models,
                onPick = { store.send(NewTaskFeature.Action.ModelPicked(it)) },
            )
        }
    }
    if (isDiscarding) {
        WorkspaceDiscardConfirmation(
            stringResource(R.string.drawer_board_new_task_discard),
            onDiscard = {
                isDiscarding = false
                back()
            },
            onDismiss = { isDiscarding = false },
        )
    }
}
