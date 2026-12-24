package ai.opencode.feature.drawer.board.projects

import ai.opencode.core.R as CoreR
import ai.opencode.core.store.collectState
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.board.WhileOnScreen
import ai.opencode.feature.drawer.board.WorkspaceCloseButton
import ai.opencode.feature.drawer.board.WorkspaceConfirmation
import ai.opencode.feature.drawer.board.WorkspaceController
import ai.opencode.feature.drawer.board.WorkspaceMenu
import ai.opencode.feature.drawer.board.WorkspaceMenuItem
import ai.opencode.feature.drawer.board.WorkspacePlaceholder
import ai.opencode.feature.drawer.board.WorkspaceScaffold
import ai.opencode.feature.drawer.board.WorkspaceSpinner
import ai.opencode.feature.drawer.board.WorkspaceTab
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsRowFrame
import ai.opencode.feature.settings.SettingsRowText
import ai.opencode.feature.settings.footerText
import ai.opencode.feature.settings.settingsSection
import ai.opencode.server.model.RegisteredProject
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

/** The Projects tab: the projects registered on the server. */
@Composable
internal fun ProjectsView(controller: WorkspaceController, close: () -> Unit, newSession: (directory: String) -> Unit, bottomBar: @Composable () -> Unit) {
    val store = controller.projects
    val state by store.collectState()
    WhileOnScreen(store, ProjectsFeature.Action.Appeared, ProjectsFeature.Action.Disappeared)
    LaunchedEffect(state.sessionFolder) {
        val folder = state.sessionFolder ?: return@LaunchedEffect
        store.send(ProjectsFeature.Action.SessionStarted)
        newSession(folder)
    }
    val projects = state.projects
    val footer = stringResource(R.string.drawer_projects_footer)
    WorkspaceScaffold(
        title = WorkspaceTab.projects.title,
        navigation = { WorkspaceCloseButton(close, Modifier.testTag("workspace-close")) },
        actions = {
            OpenCodeIconButton(
                SFSymbol.Plus,
                contentDescription = stringResource(R.string.drawer_projects_new),
                onClick = { controller.projectForm(null) },
                modifier = Modifier.testTag("projects-new"),
                style = OpenCodeIconButtonStyle.Standard,
                enabled = projects != null && !state.isUnsupported,
            )
        },
        bottomBar = bottomBar,
        error = state.error,
        onErrorDismiss = { store.send(ProjectsFeature.Action.ErrorDismissed) },
        isLoading = projects == null && !state.isUnsupported && state.loadError == null,
        placeholder = when {
            state.isUnsupported -> WorkspacePlaceholder(
                SFSymbol.Folder,
                stringResource(R.string.drawer_projects_unsupported_title),
                stringResource(R.string.drawer_projects_unsupported),
            )
            state.loadError != null -> WorkspacePlaceholder(
                SFSymbol.WifiExclamationmark,
                stringResource(R.string.drawer_projects_load_failed_title),
                state.loadError,
                stringResource(CoreR.string.common_try_again),
            ) { store.send(ProjectsFeature.Action.Polled) }
            projects?.isEmpty() == true -> WorkspacePlaceholder(
                SFSymbol.Folder,
                stringResource(R.string.drawer_projects_empty_title),
                stringResource(R.string.drawer_projects_empty),
                stringResource(R.string.drawer_projects_new),
            ) { controller.projectForm(null) }
            else -> null
        },
    ) {
        if (!projects.isNullOrEmpty()) {
            settingsSection(key = "projects", footer = footerText(footer)) {
                projects.forEachIndexed { index, project ->
                    if (index > 0) SettingsDivider()
                    ProjectRow(
                        project,
                        isBusy = project.id in state.busyIDs || state.openingID == project.id,
                        edit = { controller.projectForm(project) },
                        start = { store.send(ProjectsFeature.Action.SessionTapped(project)) },
                        remove = { store.send(ProjectsFeature.Action.RemoveTapped(project)) },
                    )
                }
            }
        }
    }
    state.pendingRemoval?.let { project ->
        WorkspaceConfirmation(
            stringResource(R.string.drawer_projects_remove_title),
            stringResource(R.string.drawer_projects_remove_message, project.name),
            stringResource(CoreR.string.common_remove),
            onConfirm = { store.send(ProjectsFeature.Action.RemoveConfirmed) },
            onDismiss = { store.send(ProjectsFeature.Action.RemoveCancelled) },
        )
    }
}

@Composable
private fun ProjectRow(project: RegisteredProject, isBusy: Boolean, edit: () -> Unit, start: () -> Unit, remove: () -> Unit) =
    SettingsRowFrame(onClick = edit) {
        val summary = listOfNotNull(project.description?.ifBlank { null }, project.repositories.joinToString(", ") { it.name }).joinToString("\n")
        SettingsRowText(project.name, summary, Modifier.weight(1f), summaryLines = 4)
        if (isBusy) {
            WorkspaceSpinner()
        } else {
            WorkspaceMenu("project-more", stringResource(R.string.drawer_projects_actions, project.name)) { dismiss ->
                WorkspaceMenuItem(stringResource(R.string.drawer_projects_new_session), SFSymbol.SquareAndPencil, dismiss, onClick = start)
                WorkspaceMenuItem(stringResource(R.string.drawer_projects_edit), SFSymbol.Pencil, dismiss, onClick = edit)
                WorkspaceMenuItem(stringResource(R.string.drawer_projects_remove), SFSymbol.Trash, dismiss, isDestructive = true, onClick = remove)
            }
        }
    }
