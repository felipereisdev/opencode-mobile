package ai.opencode.feature.drawer.board

import ai.opencode.core.strings.localized
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodePrimaryButton
import ai.opencode.core.ui.OpenCodeRadius
import ai.opencode.core.ui.OpenCodeSecondaryButton
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.server.model.BoardTask
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Android has no ladybug. */
internal val BoardTask.Kind.symbol: SFSymbol
    get() = when (this) {
        BoardTask.Kind.feature -> SFSymbol.Sparkles
        BoardTask.Kind.improvement -> SFSymbol.ArrowUpCircle
        BoardTask.Kind.bug -> SFSymbol.ExclamationmarkCircle
    }

/**
 * A task in a column: its project and title, what it's doing, its pull request, and the one thing
 * it waits for. A hold offers Delete Task.
 */
@Composable
internal fun BoardTaskCard(
    task: BoardTask,
    projectName: String,
    trail: BoardTrail,
    isBusy: Boolean,
    onOpen: () -> Unit,
    onStart: (BoardTask.Run) -> Unit,
    onAct: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = OpenCodeTheme.colors
    var showsMenu by remember { mutableStateOf(false) }
    val deleteLabel = stringResource(R.string.drawer_board_delete_task)
    Surface(
        color = colors.groupedCard,
        shape = RoundedCornerShape(OpenCodeRadius.card),
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column {
            Column(
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(onLongClick = if (task.canDelete) ({ showsMenu = true }) else null, onClick = onOpen)
                    .semantics(mergeDescendants = true) {
                        if (task.canDelete) customActions = listOf(CustomAccessibilityAction(deleteLabel) { onDelete(); true })
                    }
                    .padding(16.dp)
                    .testTag("board-task-${task.id}"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    task.kind?.let { OpenCodeIcon(it.symbol, contentDescription = it.title, size = 16.dp, tint = colors.secondaryText) }
                    Text(
                        projectName,
                        style = OpenCodeTextStyles.footnote,
                        color = colors.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    task.usage?.cardText()?.let { Text(it, style = OpenCodeTextStyles.footnote, color = colors.secondaryText) }
                }
                Text(task.title, style = OpenCodeTextStyles.headline, color = colors.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                BoardTrailView(trail)
                val failed = task.status == BoardTask.Status.failed
                task.error?.let {
                    Text(
                        it,
                        style = OpenCodeTextStyles.footnote,
                        color = if (failed) colors.danger else colors.secondaryText,
                        maxLines = if (failed) 3 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (task.isDescribing) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OpenCodeIcon(SFSymbol.Sparkles, contentDescription = null, size = 16.dp, tint = colors.secondaryText)
                        Text(stringResource(R.string.drawer_board_describing), style = OpenCodeTextStyles.footnote, color = colors.secondaryText)
                    }
                }
                BoardPullRequestBadges(task)
                task.cardReference?.let {
                    Text(it, style = OpenCodeTextStyles.footnote, color = colors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            task.primaryAction?.let { action ->
                BoardActionButton(action, isBusy, onStart, onAct, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
            }
        }
        DropdownMenu(expanded = showsMenu, onDismissRequest = { showsMenu = false }) {
            WorkspaceMenuItem(deleteLabel, SFSymbol.Trash, { showsMenu = false }, isDestructive = true, onClick = onDelete)
        }
    }
}

/** Where the work is: the pull request or branch, and the issue it came from. */
internal val BoardTask.cardReference: String?
    get() {
        val used = repositories.filter { it.selected != false }
        val parts = when {
            repositories.size == 1 -> listOfNotNull(repositories.first().reference)
            used.any { it.reference != null } -> used.mapNotNull { repository -> repository.reference?.let { "${repository.name} $it" } }
            else -> used.map { it.name }
        } + listOfNotNull(source?.let { localized(R.string.drawer_board_issue, it.reference) })
        return parts.joinToString(" · ").ifEmpty { null }
    }

/** The trail's words over a bar for each stage. */
@Composable
internal fun BoardTrailView(trail: BoardTrail) {
    val colors = OpenCodeTheme.colors
    val progress = trail.stages?.let { stringResource(R.string.drawer_board_stages_done, trail.doneCount, it.size) }
    Column(
        Modifier.clearAndSetSemantics {
            contentDescription = trail.text
            if (progress != null) stateDescription = progress
        },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            trail.text,
            style = OpenCodeTextStyles.subheadline.copy(fontWeight = FontWeight.Medium),
            color = trail.tone.color,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        trail.stages?.let { stages ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (stage in stages) {
                    val color = when (stage) {
                        BoardTask.StageState.pending -> colors.text.copy(alpha = 0.1f)
                        BoardTask.StageState.running -> BoardTone.active.color
                        BoardTask.StageState.succeeded -> BoardTone.success.color
                        BoardTask.StageState.failed -> BoardTone.danger.color
                    }
                    Box(Modifier.weight(1f).height(4.dp).background(color, CircleShape))
                }
            }
        }
    }
}

internal data class BoardBadge(val title: String, val symbol: SFSymbol, val tone: BoardTone)

/** What holds a task's open pull requests back. */
internal val BoardTask.pullRequestBadges: List<BoardBadge>
    get() = buildList {
        when (openChecks) {
            BoardTask.PullRequest.Checks.failing -> add(BoardBadge(localized(R.string.drawer_board_checks_failing), SFSymbol.XmarkCircle, BoardTone.danger))
            BoardTask.PullRequest.Checks.pending -> add(BoardBadge(localized(R.string.drawer_board_checks_pending), SFSymbol.Clock, BoardTone.attention))
            BoardTask.PullRequest.Checks.passing -> add(BoardBadge(localized(R.string.drawer_board_checks_passing), SFSymbol.CheckmarkCircle, BoardTone.success))
            BoardTask.PullRequest.Checks.none, null -> Unit
        }
        val open = pullRequests.filter { it.isOpen }
        if (open.any { it.changesRequested == true }) {
            add(BoardBadge(localized(R.string.drawer_board_changes_requested), SFSymbol.ArrowUturnBackward, BoardTone.attention))
        }
        if (open.any { it.needsAttention == true }) {
            add(BoardBadge(localized(R.string.drawer_board_needs_attention), SFSymbol.ExclamationmarkTriangle, BoardTone.attention))
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BoardPullRequestBadges(task: BoardTask) {
    val badges = task.pullRequestBadges
    if (badges.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (badge in badges) WorkspaceBadge(badge.title, badge.tone, badge.symbol)
    }
}

/** The task's next step. Start asks how to run. */
@Composable
internal fun BoardActionButton(
    action: BoardAction,
    isBusy: Boolean,
    onStart: (BoardTask.Run) -> Unit,
    onAct: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isOpen by remember { mutableStateOf(false) }
    val button = Modifier.fillMaxWidth().testTag("board-action")
    val label: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isBusy) WorkspaceSpinner()
            Text(action.title, maxLines = 1)
        }
    }
    Box(modifier) {
        when (action) {
            BoardAction.approvePlan, BoardAction.publish -> OpenCodePrimaryButton(onAct, button, enabled = !isBusy) { label() }
            BoardAction.start -> OpenCodeSecondaryButton({ isOpen = true }, button, enabled = !isBusy) { label() }
            BoardAction.retry, BoardAction.stop -> OpenCodeSecondaryButton(onAct, button, enabled = !isBusy) { label() }
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            for (run in listOf(BoardTask.Run.orchestrated, BoardTask.Run.direct)) {
                val isDirect = run == BoardTask.Run.direct
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(stringResource(if (isDirect) R.string.drawer_board_run_direct else R.string.drawer_board_run_orchestrated))
                            Text(
                                stringResource(if (isDirect) R.string.drawer_board_run_direct_detail else R.string.drawer_board_run_orchestrated_detail),
                                style = OpenCodeTextStyles.caption1,
                                color = OpenCodeTheme.colors.secondaryText,
                            )
                        }
                    },
                    leadingIcon = { OpenCodeIcon(if (isDirect) SFSymbol.ArrowRight else SFSymbol.ListBulletRectangle, contentDescription = null, size = 20.dp) },
                    onClick = {
                        isOpen = false
                        onStart(run)
                    },
                )
            }
        }
    }
}
