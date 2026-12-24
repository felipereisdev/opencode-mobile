package ai.opencode.feature.drawer.board

import ai.opencode.core.R as CoreR
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.files.AttachmentFileType
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.collectState
import ai.opencode.core.strings.localized
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.media.OpenURLClient
import ai.opencode.feature.settings.SettingsButtonRow
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsDropdownChevron
import ai.opencode.feature.settings.SettingsMenuOption
import ai.opencode.feature.settings.SettingsMenuRow
import ai.opencode.feature.settings.SettingsRowFrame
import ai.opencode.feature.settings.SettingsRowText
import ai.opencode.feature.settings.SettingsSection
import ai.opencode.feature.settings.SettingsText
import ai.opencode.feature.settings.SettingsValueRow
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.BoardAttachment
import ai.opencode.server.model.BoardAuthor
import ai.opencode.server.model.BoardComment
import ai.opencode.server.model.BoardTask
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private typealias TaskStore = StoreOf<TaskFeature.State, TaskFeature.Action>

/** One task's page. */
@Composable
internal fun TaskView(store: TaskStore, back: () -> Unit, openSession: (String) -> Unit) {
    val state by store.collectState()
    WhileOnScreen(store, TaskFeature.Action.Appeared, TaskFeature.Action.Disappeared)
    var isDiscarding by rememberSaveable { mutableStateOf(false) }
    var deletingComment by rememberSaveable { mutableStateOf<String?>(null) }
    val task = state.task
    val draft = state.draft
    val cancelEdit = {
        when {
            state.isSaving -> Unit
            draft == TaskFeature.Draft(task.title, task.description.orEmpty()) -> store.send(TaskFeature.Action.EditCancelled)
            else -> isDiscarding = true
        }
    }
    BackHandler(enabled = draft != null, onBack = cancelEdit)
    WorkspaceScaffold(
        title = state.projectName,
        navigation = { if (draft != null) WorkspaceCloseButton(cancelEdit, enabled = !state.isSaving) else WorkspaceBackButton(back) },
        actions = {
            if (draft != null) {
                WorkspaceSubmitButton(stringResource(CoreR.string.common_save), state.isSaving, state.canSaveDraft) { store.send(TaskFeature.Action.EditSaved) }
            } else if (!state.isGone) {
                TaskMenu(state, store)
            }
        },
        error = state.error,
        onErrorDismiss = { store.send(TaskFeature.Action.ErrorDismissed) },
        placeholder = if (state.isGone) WorkspacePlaceholder(SFSymbol.Trash, stringResource(R.string.drawer_board_task_gone)) else null,
    ) {
        if (state.isGone) return@WorkspaceScaffold
        if (draft != null) {
            item(key = "editing") { TaskEditor(state, draft, store) }
            return@WorkspaceScaffold
        }
        item(key = "header") { TaskHeader(state, store, openSession) }
        item(key = "tabs") { TaskTabs(state) { store.send(TaskFeature.Action.TabPicked(it)) } }
        when (state.tab) {
            TaskFeature.Tab.description -> {
                item(key = "description") { TaskDescription(task, state.server) }
                item(key = "details") { TaskDetails(state, store) }
                item(key = "repositories") { TaskRepositories(task) }
                if (task.usage?.cardText() != null) item(key = "usage") { TaskUsage(task) }
            }
            TaskFeature.Tab.plan -> taskPlan(task, state.server, openSession)
            TaskFeature.Tab.comments -> taskComments(state, store, openSession) { deletingComment = it }
            TaskFeature.Tab.attachments -> taskFiles(state, store)
        }
    }
    if (isDiscarding) {
        WorkspaceDiscardConfirmation(
            stringResource(R.string.drawer_workspace_discard_changes),
            onDiscard = {
                isDiscarding = false
                store.send(TaskFeature.Action.EditCancelled)
            },
            onDismiss = { isDiscarding = false },
        )
    }
    if (state.isConfirmingDelete) {
        DeleteTaskConfirmation(
            task.title,
            onConfirm = { store.send(TaskFeature.Action.DeleteConfirmed) },
            onDismiss = { store.send(TaskFeature.Action.DeleteCancelled) },
        )
    }
    deletingComment?.let { id ->
        WorkspaceConfirmation(
            stringResource(R.string.drawer_board_comment_delete_title),
            text = null,
            confirm = stringResource(CoreR.string.common_delete),
            onConfirm = {
                deletingComment = null
                store.send(TaskFeature.Action.CommentDeleted(id))
            },
            onDismiss = { deletingComment = null },
        )
    }
}

@Composable
private fun TaskMenu(state: TaskFeature.State, store: TaskStore) = WorkspaceMenu("task-more") { dismiss ->
    WorkspaceMenuItem(stringResource(CoreR.string.common_edit), SFSymbol.Pencil, dismiss) { store.send(TaskFeature.Action.EditTapped) }
    WorkspaceMenuItem(stringResource(R.string.drawer_board_describe), SFSymbol.Sparkles, dismiss, enabled = !state.task.isDescribing && !state.isBusy) {
        store.send(TaskFeature.Action.DescribeTapped)
    }
    WorkspaceMenuItem(
        stringResource(R.string.drawer_board_delete_task),
        SFSymbol.Trash,
        dismiss,
        enabled = state.task.canDelete && !state.isBusy,
        isDestructive = true,
    ) { store.send(TaskFeature.Action.DeleteTapped) }
}

@Composable
private fun TaskHeader(state: TaskFeature.State, store: TaskStore, openSession: (String) -> Unit) {
    val colors = OpenCodeTheme.colors
    val task = state.task
    SettingsSection {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            task.kind?.let { WorkspaceBadge(it.title, symbol = it.symbol) }
            SelectionContainer { Text(task.title, style = OpenCodeTextStyles.title2.copy(fontWeight = FontWeight.SemiBold), color = colors.text) }
            BoardTrailView(state.trail)
            task.error?.let {
                SelectionContainer {
                    Text(it, style = OpenCodeTextStyles.footnote, color = if (task.status == BoardTask.Status.failed) colors.danger else colors.secondaryText)
                }
            }
            BoardPullRequestBadges(task)
            task.primaryAction?.let { action ->
                BoardActionButton(
                    action,
                    state.isBusy,
                    onStart = { store.send(TaskFeature.Action.StartTapped(it)) },
                    onAct = { store.send(TaskFeature.Action.PrimaryTapped) },
                )
            }
        }
        task.sessionID?.let { id ->
            SettingsDivider()
            SettingsButtonRow(
                stringResource(R.string.drawer_board_open_session),
                onClick = { openSession(id) },
                modifier = Modifier.testTag("task-open-session"),
                symbol = SFSymbol.BubbleLeftAndTextBubbleRight,
            )
        }
        TaskPullRequestLinks(task)
        task.source?.let { source ->
            SettingsDivider()
            LinkRow(stringResource(R.string.drawer_board_issue, source.reference), SFSymbol.SmallcircleFilledCircle, source.url)
        }
    }
}

/** One link, or a menu when the task opened several. */
@Composable
private fun TaskPullRequestLinks(task: BoardTask) {
    val links = task.repositories.mapNotNull { repository -> repository.pullRequest?.let { repository.name to it } }
    val only = links.singleOrNull()
    if (only != null) {
        SettingsDivider()
        val title = stringResource(if (only.second.isMergeRequest) R.string.drawer_board_open_mr else R.string.drawer_board_open_pr)
        LinkRow(title, SFSymbol.ArrowTrianglePull, only.second.url)
    } else if (links.size > 1) {
        val scope = rememberCoroutineScope()
        var isOpen by remember { mutableStateOf(false) }
        SettingsDivider()
        Box {
            SettingsButtonRow(stringResource(R.string.drawer_board_open_prs), onClick = { isOpen = true }, symbol = SFSymbol.ArrowTrianglePull)
            DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
                for ((name, pull) in links) {
                    DropdownMenuItem(
                        text = { Text(listOfNotNull(name, pull.reference).joinToString(" ")) },
                        onClick = {
                            isOpen = false
                            scope.launch { openLink(pull.url) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkRow(title: String, symbol: SFSymbol, url: String) {
    val scope = rememberCoroutineScope()
    SettingsButtonRow(title, onClick = { scope.launch { openLink(url) } }, symbol = symbol)
}

/** The server names the address: only the web opens. */
private suspend fun openLink(url: String) {
    if (opensOutside(url)) dependency(OpenURLClient).open(url)
}

@Composable
private fun TaskTabs(state: TaskFeature.State, onPick: (TaskFeature.Tab) -> Unit) {
    val colors = OpenCodeTheme.colors
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (tab in TaskFeature.Tab.entries) {
            val isSelected = tab == state.tab
            Box(
                Modifier.height(48.dp).selectable(isSelected, role = Role.Tab, onClick = { onPick(tab) }).testTag("task-tab-${tab.name}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tabTitle(tab, state.task),
                    style = OpenCodeTextStyles.subheadline.copy(fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (isSelected) colors.text else colors.secondaryText,
                    modifier = Modifier
                        .background(if (isSelected) colors.text.copy(alpha = 0.08f) else colors.groupedCanvas, CircleShape)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun tabTitle(tab: TaskFeature.Tab, task: BoardTask): String = when (tab) {
    TaskFeature.Tab.description -> stringResource(R.string.drawer_board_description)
    TaskFeature.Tab.plan -> stringResource(R.string.drawer_board_stage_plan)
    TaskFeature.Tab.comments ->
        if (task.comments > 0) stringResource(R.string.drawer_board_comments_count, task.comments) else stringResource(R.string.drawer_board_comments)
    TaskFeature.Tab.attachments ->
        if (task.attachments > 0) stringResource(R.string.drawer_board_files_count, task.attachments) else stringResource(R.string.drawer_board_files)
}

@Composable
private fun TaskEditor(state: TaskFeature.State, draft: TaskFeature.Draft, store: TaskStore) {
    val currentDraft = { store.state.draft ?: draft }
    SettingsSection {
        WorkspaceField(
            stringResource(R.string.drawer_board_task_title),
            draft.title,
            { store.send(TaskFeature.Action.DraftChanged(currentDraft().copy(title = it))) },
            enabled = !state.isSaving,
            singleLine = false,
        )
    }
    SettingsSection(header = stringResource(R.string.drawer_board_description)) {
        MarkdownEditor(
            label = stringResource(R.string.drawer_board_description),
            placeholder = stringResource(R.string.drawer_board_description_prompt),
            text = draft.description,
            onTextChange = { store.send(TaskFeature.Action.DraftChanged(currentDraft().copy(description = it))) },
            server = state.server,
            enabled = !state.isSaving,
            minLines = 12,
            isUploading = state.uploads > 0,
            attach = { store.send(TaskFeature.Action.FilePicked(it)) },
            insertion = state.insertion,
        )
    }
}

@Composable
private fun TaskDescription(task: BoardTask, server: OpenCodeServer) = SettingsSection {
    when (task.describe?.state) {
        BoardTask.Describe.State.running -> WorkspaceTextRow(stringResource(R.string.drawer_board_describing_detail), isBusy = true)
        BoardTask.Describe.State.failed -> WorkspaceTextRow(
            listOfNotNull(stringResource(R.string.drawer_board_describe_ended), task.describe?.error).joinToString(" "),
            color = OpenCodeTheme.colors.danger,
        )
        null -> Unit
    }
    val text = task.description
    if (text.isNullOrBlank()) {
        WorkspaceTextRow(stringResource(R.string.drawer_board_description_empty))
    } else {
        WorkspaceMarkdown(text, server, Modifier.padding(16.dp))
    }
}

/** The kind, the model and the tasks this one waits for. */
@Composable
private fun TaskDetails(state: TaskFeature.State, store: TaskStore) = SettingsSection(header = stringResource(R.string.drawer_board_details)) {
    KindRow(state.task.kind) { store.send(TaskFeature.Action.KindPicked(it)) }
    SettingsDivider()
    RoleModelRow(
        stringResource(R.string.drawer_board_model),
        stringResource(R.string.drawer_board_model_board_default),
        state.task.model,
        state.models,
        onPick = { store.send(TaskFeature.Action.ModelPicked(it)) },
    )
    val choices = state.dependencyChoices
    if (choices.isNotEmpty()) {
        var isOpen by remember { mutableStateOf(false) }
        SettingsDivider()
        Box {
            SettingsRowFrame(onClick = { isOpen = true }) {
                SettingsRowText(
                    stringResource(R.string.drawer_board_depends_on),
                    state.dependencies.joinToString(", ").ifEmpty { stringResource(R.string.drawer_board_none) },
                    Modifier.weight(1f),
                )
                SettingsDropdownChevron()
            }
            DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
                for (other in choices) {
                    DropdownMenuItem(
                        text = { Text(other.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = {
                            Box(Modifier.size(20.dp)) {
                                if (other.id in state.task.dependsOn) OpenCodeIcon(SFSymbol.Checkmark, contentDescription = null, size = 18.dp)
                            }
                        },
                        onClick = {
                            isOpen = false
                            store.send(TaskFeature.Action.DependencyToggled(other.id))
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun KindRow(kind: BoardTask.Kind?, onPick: (BoardTask.Kind?) -> Unit) {
    val none = stringResource(R.string.drawer_board_none)
    SettingsMenuRow(
        title = stringResource(R.string.drawer_board_kind),
        value = kind?.title ?: none,
        selection = kind,
        options = listOf(SettingsMenuOption<BoardTask.Kind?>(null, none)) + BoardTask.Kind.entries.map { SettingsMenuOption<BoardTask.Kind?>(it, it.title) },
        onSelect = onPick,
    )
}

@Composable
private fun TaskRepositories(task: BoardTask) = SettingsSection(header = stringResource(R.string.drawer_projects_repositories)) {
    task.repositories.forEachIndexed { index, repository ->
        if (index > 0) SettingsDivider()
        val branch = repository.branch
        val detail = when {
            repository.selected == false -> stringResource(R.string.drawer_board_repository_unchanged)
            branch != null -> listOfNotNull(branch, repository.pullRequest?.reference).joinToString(" · ")
            repository.selected == null -> stringResource(R.string.drawer_board_repository_undecided)
            else -> stringResource(R.string.drawer_board_repository_no_branch)
        }
        SettingsRowFrame { SettingsRowText(repository.name, detail, Modifier.weight(1f)) }
    }
}

@Composable
private fun TaskUsage(task: BoardTask) {
    val usage = task.usage ?: return
    SettingsSection(header = stringResource(R.string.drawer_board_usage)) {
        SettingsValueRow(stringResource(R.string.drawer_board_usage_total), usage.cardText().orEmpty())
        for ((title, count) in usage.breakdown) {
            SettingsDivider()
            SettingsValueRow(title, compactCount(count))
        }
    }
}

private val BoardTask.Usage.breakdown: List<Pair<String, Double>>
    get() = listOf(
        localized(R.string.drawer_board_usage_input) to tokens.input,
        localized(R.string.drawer_board_usage_output) to tokens.output,
        localized(R.string.drawer_board_usage_reasoning) to tokens.reasoning,
        localized(R.string.drawer_board_usage_cache_read) to tokens.cache.read,
        localized(R.string.drawer_board_usage_cache_write) to tokens.cache.write,
    ).filter { it.second > 0 }

/** The plan, and the subtasks it was split into. */
private fun LazyListScope.taskPlan(task: BoardTask, server: OpenCodeServer, openSession: (String) -> Unit) {
    item(key = "plan-text") { SettingsSection { WorkspaceTextRow(task.planText) } }
    if (task.subtasks.isNotEmpty()) {
        item(key = "subtasks") {
            val done = task.subtasks.count { it.state == BoardTask.Subtask.State.succeeded }
            SettingsSection(header = stringResource(R.string.drawer_board_subtasks, done, task.subtasks.size)) {
                task.subtasks.forEachIndexed { index, subtask ->
                    if (index > 0) SettingsDivider()
                    SubtaskRow(subtask, openSession)
                }
            }
        }
    }
    if (task.run != BoardTask.Run.direct) {
        item(key = "plan") {
            SettingsSection(header = stringResource(R.string.drawer_board_stage_plan)) {
                val plan = task.plan
                if (plan.isNullOrBlank()) WorkspaceTextRow(stringResource(R.string.drawer_board_plan_empty)) else WorkspaceMarkdown(plan, server, Modifier.padding(16.dp))
            }
        }
    }
    val report = task.report
    if (!report.isNullOrBlank()) {
        item(key = "report") {
            SettingsSection(header = stringResource(R.string.drawer_board_report)) { WorkspaceMarkdown(report, server, Modifier.padding(16.dp)) }
        }
    }
}

@Composable
private fun SubtaskRow(subtask: BoardTask.Subtask, openSession: (String) -> Unit) {
    val rounds = subtask.rounds?.takeIf { it > 1 }?.let { stringResource(R.string.drawer_board_subtask_round, it) }
    val status = listOfNotNull(subtask.state.title, rounds, subtask.commit?.take(7)).joinToString(" · ")
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(subtask.title, style = SettingsText.title, color = OpenCodeTheme.colors.text)
        Text(status, style = SettingsText.summary, color = subtask.state.tone.color)
        if (subtask.sessionID != null || subtask.reviewSessionID != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                subtask.sessionID?.let { id -> TextButton(onClick = { openSession(id) }) { Text(stringResource(R.string.drawer_board_open_session)) } }
                subtask.reviewSessionID?.let { id -> TextButton(onClick = { openSession(id) }) { Text(stringResource(R.string.drawer_board_open_review)) } }
            }
        }
    }
}

private val BoardComment.authorTitle: String
    get() = when (author) {
        BoardAuthor.user -> localized(R.string.drawer_board_author_you)
        BoardAuthor.agent -> localized(R.string.drawer_board_author_agent)
        BoardAuthor.jev -> localized(R.string.drawer_board_author_jev)
        BoardAuthor.external -> authorName ?: localized(R.string.drawer_board_author_external)
    }

private fun LazyListScope.taskComments(state: TaskFeature.State, store: TaskStore, openSession: (String) -> Unit, onDelete: (String) -> Unit) {
    if (state.comments.isEmpty()) {
        item(key = "comments-empty") {
            SettingsSection {
                WorkspaceTextRow(
                    stringResource(if (state.threadLoaded) R.string.drawer_board_comments_empty else R.string.drawer_board_comments_loading),
                    isBusy = !state.threadLoaded,
                )
            }
        }
    }
    items(state.comments, key = { it.id }) { comment ->
        SettingsSection {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(comment.authorTitle, style = SettingsText.title, color = OpenCodeTheme.colors.text, modifier = Modifier.weight(1f))
                    Text(relativeTime(comment.time.createdAt), style = SettingsText.summary, color = OpenCodeTheme.colors.secondaryText)
                    DeleteButton(stringResource(R.string.drawer_board_comment_delete), comment.id in state.busyItemIDs) { onDelete(comment.id) }
                }
                WorkspaceMarkdown(comment.body, state.server, Modifier.padding(end = 16.dp))
                comment.sessionID?.let { id -> TextButton(onClick = { openSession(id) }) { Text(stringResource(R.string.drawer_board_open_session)) } }
            }
        }
    }
    item(key = "comment-editor") {
        SettingsSection {
            MarkdownEditor(
                label = stringResource(R.string.drawer_board_comment),
                placeholder = stringResource(R.string.drawer_board_comment_prompt),
                text = state.commentText,
                onTextChange = { store.send(TaskFeature.Action.CommentChanged(it)) },
                server = state.server,
                enabled = !state.isCommenting,
                minLines = 3,
            )
            SettingsDivider()
            SettingsButtonRow(
                stringResource(R.string.drawer_board_comment),
                onClick = { store.send(TaskFeature.Action.CommentSent) },
                modifier = Modifier.testTag("task-comment-send"),
                enabled = state.canComment,
            )
        }
    }
}

@Composable
private fun DeleteButton(label: String, isBusy: Boolean, onClick: () -> Unit) {
    if (isBusy) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { WorkspaceSpinner() }
    } else {
        OpenCodeIconButton(
            SFSymbol.Trash,
            contentDescription = label,
            onClick = onClick,
            style = OpenCodeIconButtonStyle.Standard,
            iconSize = 20.dp,
            tint = OpenCodeTheme.colors.secondaryText,
        )
    }
}

private fun LazyListScope.taskFiles(state: TaskFeature.State, store: TaskStore) = item(key = "files") {
    SettingsSection {
        if (state.attachments.isEmpty()) {
            WorkspaceTextRow(
                stringResource(if (state.threadLoaded) R.string.drawer_board_files_empty else R.string.drawer_board_files_loading),
                isBusy = !state.threadLoaded,
            )
        }
        state.attachments.forEachIndexed { index, file ->
            if (index > 0) SettingsDivider()
            FileRow(file, file.id in state.busyItemIDs, store)
        }
        SettingsDivider()
        SettingsRowFrame {
            Text(
                stringResource(if (state.uploads > 0) R.string.drawer_board_uploading else R.string.drawer_board_file_add),
                style = SettingsText.title,
                color = OpenCodeTheme.colors.secondaryText,
                modifier = Modifier.weight(1f),
            )
            BoardFileButton(isUploading = state.uploads > 0, enabled = true) { store.send(TaskFeature.Action.FilePicked(it)) }
        }
    }
}

@Composable
private fun FileRow(file: BoardAttachment, isBusy: Boolean, store: TaskStore) =
    SettingsRowFrame(onClick = { store.send(TaskFeature.Action.AttachmentTapped(file.id)) }, enabled = !isBusy) {
        OpenCodeIcon(AttachmentFileType.symbolName(file.name, file.mime), contentDescription = null, tint = OpenCodeTheme.colors.secondaryText)
        SettingsRowText(file.name, AttachmentFileType.subtitle(file.name, file.mime, file.size), Modifier.weight(1f))
        DeleteButton(stringResource(R.string.drawer_board_attachment_remove, file.name), isBusy) { store.send(TaskFeature.Action.AttachmentDeleted(file.id)) }
    }
