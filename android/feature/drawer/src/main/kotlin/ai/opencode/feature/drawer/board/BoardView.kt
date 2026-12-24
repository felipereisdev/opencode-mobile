package ai.opencode.feature.drawer.board

import ai.opencode.core.R as CoreR
import ai.opencode.core.store.collectState
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The Board tab: a column at a time, the tasks as cards. */
@Composable
internal fun BoardView(controller: WorkspaceController, close: () -> Unit, openProjects: () -> Unit, bottomBar: @Composable () -> Unit) {
    val store = controller.board
    val state by store.collectState()
    WhileOnScreen(store, BoardFeature.Action.Appeared, BoardFeature.Action.Disappeared)
    val column = state.shownColumn
    // Each column scrolls by itself.
    key(column) {
        val tasks = state.tasks(column)
        WorkspaceScaffold(
            title = state.projectID?.let { id -> state.directory.choices.firstOrNull { it.id == id }?.name } ?: WorkspaceTab.board.title,
            navigation = { WorkspaceCloseButton(close, Modifier.testTag("workspace-close")) },
            actions = {
                OpenCodeIconButton(
                    SFSymbol.Plus,
                    contentDescription = stringResource(R.string.drawer_board_new_task),
                    onClick = controller::newTask,
                    modifier = Modifier.testTag("board-new-task"),
                    style = OpenCodeIconButtonStyle.Standard,
                    enabled = state.canCreate,
                )
                BoardMenu(state, controller) { store.send(BoardFeature.Action.ProjectPicked(it)) }
            },
            header = if (state.hasLoaded && !state.isUnsupported) {
                { BoardColumns(state) { store.send(BoardFeature.Action.ColumnPicked(it)) } }
            } else {
                null
            },
            bottomBar = bottomBar,
            listState = rememberLazyListState(),
            error = state.actionError,
            onErrorDismiss = { store.send(BoardFeature.Action.ErrorDismissed) },
            isLoading = !state.hasLoaded && !state.isUnsupported && state.loadError == null,
            placeholder = boardPlaceholder(state, controller, openProjects) { store.send(BoardFeature.Action.RefreshRequested) },
        ) {
            items(tasks, key = { it.id }) { task ->
                BoardTaskCard(
                    task = task,
                    projectName = state.directory.name(task),
                    trail = task.trail(state.tasks),
                    isBusy = task.id in state.busyIDs,
                    onOpen = { controller.openTask(task) },
                    onStart = { store.send(BoardFeature.Action.StartTapped(task.id, it)) },
                    onAct = { store.send(BoardFeature.Action.PrimaryTapped(task.id)) },
                    onDelete = { store.send(BoardFeature.Action.DeleteTapped(task.id)) },
                )
            }
        }
    }
    state.pendingDeletion?.let { task ->
        DeleteTaskConfirmation(
            task.title,
            onConfirm = { store.send(BoardFeature.Action.DeleteConfirmed) },
            onDismiss = { store.send(BoardFeature.Action.DeleteCancelled) },
        )
    }
}

@Composable
internal fun DeleteTaskConfirmation(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) = WorkspaceConfirmation(
    title = stringResource(R.string.drawer_board_delete_title),
    text = stringResource(R.string.drawer_board_delete_message, title),
    confirm = stringResource(CoreR.string.common_delete),
    onConfirm = onConfirm,
    onDismiss = onDismiss,
)

@Composable
private fun boardPlaceholder(
    state: BoardFeature.State,
    controller: WorkspaceController,
    openProjects: () -> Unit,
    retry: () -> Unit,
): WorkspacePlaceholder? = when {
    state.isUnsupported -> WorkspacePlaceholder(
        SFSymbol.SquareStack,
        stringResource(R.string.drawer_board_unsupported_title),
        stringResource(R.string.drawer_board_unsupported),
    )
    state.loadError != null -> WorkspacePlaceholder(
        SFSymbol.WifiExclamationmark,
        stringResource(R.string.drawer_board_load_failed_title),
        state.loadError,
        stringResource(CoreR.string.common_try_again),
        retry,
    )
    !state.hasLoaded -> null
    state.tasks.isEmpty() && state.directory.registry != ProjectDirectory.Registry.Unread && state.directory.choices.isEmpty() -> WorkspacePlaceholder(
        SFSymbol.Folder,
        stringResource(R.string.drawer_projects_empty_title),
        stringResource(R.string.drawer_board_no_projects),
        stringResource(R.string.drawer_projects_open),
        openProjects,
    )
    state.tasks.isEmpty() -> WorkspacePlaceholder(
        SFSymbol.SquareStack,
        stringResource(R.string.drawer_board_no_tasks_title),
        stringResource(R.string.drawer_board_no_tasks),
        if (state.canCreate) stringResource(R.string.drawer_board_new_task) else null,
        controller::newTask,
    )
    state.tasks(state.shownColumn).isEmpty() -> WorkspacePlaceholder(SFSymbol.Tray, state.shownColumn.emptyText)
    else -> null
}

/** The columns, with how many tasks each has and a dot where one needs the person. */
@Composable
private fun BoardColumns(state: BoardFeature.State, onPick: (BoardColumn) -> Unit) {
    val colors = OpenCodeTheme.colors
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (column in BoardColumn.entries) {
            val isSelected = column == state.shownColumn
            Box(
                Modifier
                    .height(48.dp)
                    .selectable(isSelected, role = Role.Tab, onClick = { onPick(column) })
                    .testTag("board-column-${column.name}"),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    Modifier
                        .clip(CircleShape)
                        .background(if (isSelected) colors.text.copy(alpha = 0.08f) else colors.groupedCard)
                        .border(1.dp, if (isSelected) colors.text.copy(alpha = 0.3f) else colors.border, CircleShape)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        column.title,
                        style = OpenCodeTextStyles.subheadline.copy(fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal),
                        color = colors.text,
                    )
                    Text("${state.tasks(column).size}", style = OpenCodeTextStyles.subheadline, color = colors.secondaryText)
                    BoardColumn.need(column, state.shownTasks)?.let { need ->
                        val title = need.title
                        Box(
                            Modifier
                                .size(7.dp)
                                .background(if (need == BoardNeed.failed) colors.danger else colors.warning, CircleShape)
                                .semantics { contentDescription = title },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardMenu(state: BoardFeature.State, controller: WorkspaceController, onProject: (String?) -> Unit) {
    WorkspaceMenu("board-more") { dismiss ->
        if (state.directory.choices.isNotEmpty()) {
            val options = listOf<Pair<String?, String>>(null to stringResource(R.string.drawer_projects_all)) + state.directory.choices.map { it.id to it.name }
            for ((id, name) in options) {
                DropdownMenuItem(
                    text = { Text(name) },
                    leadingIcon = {
                        Box(Modifier.size(20.dp)) { if (id == state.projectID) OpenCodeIcon(SFSymbol.Checkmark, contentDescription = null, size = 18.dp) }
                    },
                    onClick = {
                        dismiss()
                        onProject(id)
                    },
                )
            }
            HorizontalDivider()
        }
        if (state.canImport) {
            WorkspaceMenuItem(stringResource(R.string.drawer_board_import_title), SFSymbol.SquareAndArrowDown, dismiss, onClick = controller::importIssues)
        }
        WorkspaceMenuItem(
            stringResource(R.string.drawer_board_settings_title),
            SFSymbol.Gearshape,
            dismiss,
            enabled = !state.isUnsupported,
            onClick = controller::boardSettings,
        )
    }
}

/** A bar's More button and its menu; [content] gets what closes it. */
@Composable
internal fun WorkspaceMenu(tag: String, contentDescription: String = stringResource(R.string.drawer_workspace_more), content: @Composable (dismiss: () -> Unit) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        OpenCodeIconButton(
            SFSymbol.Ellipsis,
            contentDescription = contentDescription,
            onClick = { isOpen = true },
            modifier = Modifier.testTag(tag),
            style = OpenCodeIconButtonStyle.Standard,
        )
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) { content { isOpen = false } }
    }
}

@Composable
internal fun WorkspaceMenuItem(
    title: String,
    symbol: SFSymbol,
    dismiss: () -> Unit,
    enabled: Boolean = true,
    isDestructive: Boolean = false,
    onClick: () -> Unit,
) {
    val color = if (isDestructive && enabled) OpenCodeTheme.colors.destructive else null
    DropdownMenuItem(
        text = { if (color != null) Text(title, color = color) else Text(title) },
        leadingIcon = { if (color != null) OpenCodeIcon(symbol, contentDescription = null, size = 20.dp, tint = color) else OpenCodeIcon(symbol, contentDescription = null, size = 20.dp) },
        enabled = enabled,
        onClick = {
            dismiss()
            onClick()
        },
    )
}
