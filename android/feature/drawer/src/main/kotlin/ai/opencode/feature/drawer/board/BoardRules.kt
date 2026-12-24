package ai.opencode.feature.drawer.board

import ai.opencode.core.strings.localized
import ai.opencode.core.strings.localizedPlural
import ai.opencode.core.ui.appFormattingLocale
import ai.opencode.feature.drawer.R
import ai.opencode.server.model.BoardTask
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Where a task sits on the board, in the order the columns read. */
@Suppress("EnumEntryName")
enum class BoardColumn {
    todo, progress, review, done;

    val title: String
        get() = when (this) {
            todo -> localized(R.string.drawer_board_column_todo)
            progress -> localized(R.string.drawer_board_column_progress)
            review -> localized(R.string.drawer_board_column_review)
            done -> localized(R.string.drawer_board_column_done)
        }

    val emptyText: String
        get() = when (this) {
            todo -> localized(R.string.drawer_board_empty_todo)
            progress -> localized(R.string.drawer_board_empty_progress)
            review -> localized(R.string.drawer_board_empty_review)
            done -> localized(R.string.drawer_board_empty_done)
        }

    companion object {
        /**
         * The column to open on: the one nearest to done where a task needs the person, else where
         * work goes on, else the first with a task.
         */
        fun start(tasks: List<BoardTask>): BoardColumn? =
            listOf(review, progress).firstOrNull { column -> tasks.any { it.column == column && it.need != null } }
                ?: listOf(progress, review, todo, done).firstOrNull { column -> tasks.any { it.column == column } }

        /** The most urgent thing in [column], for its tab. */
        fun need(column: BoardColumn, tasks: List<BoardTask>): BoardNeed? =
            tasks.filter { it.column == column }.mapNotNull { it.need }.maxOrNull()
    }
}

/** What a task needs from the person, the more urgent last. */
@Suppress("EnumEntryName")
enum class BoardNeed {
    /** Its plan or pull request waits for approval. */
    approval,
    failed,
    ;

    val title: String get() = localized(if (this == failed) R.string.drawer_board_status_failed else R.string.drawer_board_needs_you)
}

/** The one thing a task waits for the person to do. */
@Suppress("EnumEntryName")
enum class BoardAction {
    start, retry, approvePlan, publish, stop;

    val title: String
        get() = when (this) {
            start -> localized(R.string.drawer_board_action_start)
            retry -> localized(R.string.drawer_board_action_retry)
            approvePlan -> localized(R.string.drawer_board_action_approve_plan)
            publish -> localized(R.string.drawer_board_action_publish)
            stop -> localized(R.string.drawer_board_action_stop)
        }

    val failure: String
        get() = when (this) {
            start -> localized(R.string.drawer_board_start_failed)
            retry -> localized(R.string.drawer_board_retry_failed)
            approvePlan -> localized(R.string.drawer_board_approve_failed)
            publish -> localized(R.string.drawer_board_publish_failed)
            stop -> localized(R.string.drawer_board_stop_failed)
        }
}

@Suppress("EnumEntryName")
enum class BoardTone { quiet, active, attention, success, danger }

/** What a task is doing in a few words, and its stages when it runs through them. */
data class BoardTrail(
    val text: String,
    val tone: BoardTone,
    /** Null for a direct run, which has no stages. */
    val stages: List<BoardTask.StageState>? = null,
) {
    val doneCount: Int get() = stages?.count { it == BoardTask.StageState.succeeded } ?: 0
}

val BoardTask.Stage.title: String
    get() = when (this) {
        BoardTask.Stage.plan -> localized(R.string.drawer_board_stage_plan)
        BoardTask.Stage.implement -> localized(R.string.drawer_board_stage_implement)
        BoardTask.Stage.review -> localized(R.string.drawer_board_stage_review)
        BoardTask.Stage.qa -> localized(R.string.drawer_board_stage_qa)
    }

val BoardTask.Status.title: String
    get() = when (this) {
        BoardTask.Status.todo -> localized(R.string.drawer_board_status_todo)
        BoardTask.Status.queued -> localized(R.string.drawer_board_status_queued)
        BoardTask.Status.running -> localized(R.string.drawer_board_status_running)
        BoardTask.Status.awaitingPlan -> localized(R.string.drawer_board_status_awaiting_plan)
        BoardTask.Status.awaitingPublish -> localized(R.string.drawer_board_status_awaiting_publish)
        BoardTask.Status.publishing -> localized(R.string.drawer_board_status_publishing)
        BoardTask.Status.failed -> localized(R.string.drawer_board_status_failed)
        BoardTask.Status.done -> localized(R.string.drawer_board_column_done)
    }

val BoardTask.Status.awaitsApproval: Boolean
    get() = this == BoardTask.Status.awaitingPlan || this == BoardTask.Status.awaitingPublish

/** The server is working on it, so its state changes without the person. */
val BoardTask.Status.isActive: Boolean
    get() = this == BoardTask.Status.queued || this == BoardTask.Status.running || this == BoardTask.Status.publishing

val BoardTask.Kind.title: String
    get() = when (this) {
        BoardTask.Kind.feature -> localized(R.string.drawer_board_kind_feature)
        BoardTask.Kind.improvement -> localized(R.string.drawer_board_kind_improvement)
        BoardTask.Kind.bug -> localized(R.string.drawer_board_kind_bug)
    }

val BoardTask.Subtask.State.title: String
    get() = when (this) {
        BoardTask.Subtask.State.pending -> localized(R.string.drawer_board_subtask_pending)
        BoardTask.Subtask.State.implementing -> localized(R.string.drawer_board_subtask_implementing)
        BoardTask.Subtask.State.reviewing -> localized(R.string.drawer_board_column_review)
        BoardTask.Subtask.State.succeeded -> localized(R.string.drawer_board_subtask_succeeded)
        BoardTask.Subtask.State.failed -> localized(R.string.drawer_board_status_failed)
    }

val BoardTask.Subtask.State.tone: BoardTone
    get() = when (this) {
        BoardTask.Subtask.State.pending -> BoardTone.quiet
        BoardTask.Subtask.State.implementing, BoardTask.Subtask.State.reviewing -> BoardTone.active
        BoardTask.Subtask.State.succeeded -> BoardTone.success
        BoardTask.Subtask.State.failed -> BoardTone.danger
    }

val BoardTask.isDescribing: Boolean get() = describe?.state == BoardTask.Describe.State.running

val BoardTask.pullRequests: List<BoardTask.PullRequest> get() = repositories.mapNotNull { it.pullRequest }
val BoardTask.hasOpenPullRequest: Boolean get() = pullRequests.any { it.isOpen }

/** Its pull requests taken together: open while one is, and merged only once every one is known to be. */
val BoardTask.pullRequestState: BoardTask.PullRequest.State?
    get() {
        val pulls = pullRequests
        val states = pulls.mapNotNull { it.state }
        return when {
            BoardTask.PullRequest.State.open in states -> BoardTask.PullRequest.State.open
            BoardTask.PullRequest.State.closed in states -> BoardTask.PullRequest.State.closed
            states.isNotEmpty() && states.size == pulls.size -> BoardTask.PullRequest.State.merged
            else -> null
        }
    }

/** The checks that hold the open pull requests back the most. */
val BoardTask.openChecks: BoardTask.PullRequest.Checks?
    get() {
        val checks = pullRequests.filter { it.isOpen }.mapNotNull { it.checks }
        return listOf(BoardTask.PullRequest.Checks.failing, BoardTask.PullRequest.Checks.pending, BoardTask.PullRequest.Checks.passing)
            .firstOrNull { it in checks }
    }

/**
 * A task with an open pull request stays in review until it merges or closes. A direct run has no
 * stages: it's in progress until it's ready to publish.
 */
val BoardTask.column: BoardColumn
    get() {
        if (hasOpenPullRequest) return BoardColumn.review
        val direct = run == BoardTask.Run.direct
        when (status) {
            BoardTask.Status.done -> return BoardColumn.done
            BoardTask.Status.awaitingPublish, BoardTask.Status.publishing -> return BoardColumn.review
            BoardTask.Status.todo, BoardTask.Status.queued -> if (direct || stages.plan == BoardTask.StageState.pending) return BoardColumn.todo
            else -> Unit
        }
        if (direct || status == BoardTask.Status.awaitingPlan) return BoardColumn.progress
        return when (stage) {
            BoardTask.Stage.review, BoardTask.Stage.qa, null -> BoardColumn.review
            BoardTask.Stage.plan, BoardTask.Stage.implement -> BoardColumn.progress
        }
    }

val BoardTask.need: BoardNeed?
    get() = when {
        status == BoardTask.Status.failed -> BoardNeed.failed
        status.awaitsApproval || pullRequests.any { it.isOpen && it.needsAttention == true } -> BoardNeed.approval
        else -> null
    }

val BoardTask.primaryAction: BoardAction?
    get() = when (status) {
        BoardTask.Status.todo -> BoardAction.start
        BoardTask.Status.failed -> BoardAction.retry
        BoardTask.Status.awaitingPlan -> BoardAction.approvePlan
        BoardTask.Status.awaitingPublish -> BoardAction.publish
        BoardTask.Status.queued, BoardTask.Status.running -> BoardAction.stop
        BoardTask.Status.publishing, BoardTask.Status.done -> null
    }

val BoardTask.canDelete: Boolean get() = !status.isActive

/** The first unfinished task it waits for. */
fun BoardTask.waitingFor(tasks: List<BoardTask>): BoardTask? {
    if (status != BoardTask.Status.queued) return null
    return dependsOn.firstNotNullOfOrNull { id -> tasks.firstOrNull { it.id == id && it.status != BoardTask.Status.done } }
}

/** The subtask a split task is on, counted from 1. */
private val BoardTask.currentSubtask: Pair<Int, BoardTask.Subtask>?
    get() {
        fun index(vararg states: BoardTask.Subtask.State) = subtasks.indexOfFirst { it.state in states }.takeIf { it >= 0 }
        val index = index(BoardTask.Subtask.State.implementing, BoardTask.Subtask.State.reviewing)
            ?: index(BoardTask.Subtask.State.failed)
            ?: index(BoardTask.Subtask.State.pending)
            ?: return null
        return index + 1 to subtasks[index]
    }

fun BoardTask.trail(tasks: List<BoardTask> = emptyList()): BoardTrail {
    val stageStates = if (run == BoardTask.Run.direct) null else BoardTask.Stage.entries.map { stages[it] }
    fun trail(text: String, tone: BoardTone) = BoardTrail(text, tone, stageStates)
    fun step(name: String) = localized(R.string.drawer_board_trail_step, name, status.title)

    if (hasOpenPullRequest && status.isActive) {
        return trail(step(localized(R.string.drawer_board_fixing_pr)), if (status == BoardTask.Status.queued) BoardTone.quiet else BoardTone.active)
    }
    if (status == BoardTask.Status.done) return finishedText.let { (text, tone) -> trail(text, tone) }
    waitingFor(tasks)?.let { return trail(localized(R.string.drawer_board_waiting_for, it.title), BoardTone.quiet) }
    val tone = when (status) {
        BoardTask.Status.failed -> BoardTone.danger
        BoardTask.Status.awaitingPlan, BoardTask.Status.awaitingPublish -> BoardTone.attention
        else -> BoardTone.quiet
    }
    if (run == BoardTask.Run.direct) return trail(step(localized(R.string.drawer_board_run_direct)), tone)
    val stage = stage
    if (stage == null || (status != BoardTask.Status.running && status != BoardTask.Status.failed)) return trail(status.title, tone)
    val subtask = if (stage == BoardTask.Stage.implement) currentSubtask else null
    if (subtask != null) {
        val shown = if (subtask.second.state == BoardTask.Subtask.State.reviewing) BoardTask.Stage.review else BoardTask.Stage.implement
        return trail(step(localized(R.string.drawer_board_trail_subtask, shown.title, subtask.first, subtasks.size)), tone)
    }
    return trail(step(stage.title), tone)
}

private val BoardTask.finishedText: Pair<String, BoardTone>
    get() {
        val pulls = pullRequests
        val isDraft = pulls.isNotEmpty() && pulls.all { it.draft == true }
        return when (pullRequestState) {
            BoardTask.PullRequest.State.closed -> localized(R.string.drawer_board_pr_closed) to BoardTone.danger
            BoardTask.PullRequest.State.merged -> localized(R.string.drawer_board_pr_merged) to BoardTone.success
            BoardTask.PullRequest.State.open ->
                if (isDraft) localized(R.string.drawer_board_pr_draft) to BoardTone.quiet
                else localized(R.string.drawer_board_pr_open) to BoardTone.active
            null -> when {
                !isDraft -> localized(R.string.drawer_board_published)
                pulls.all { it.isMergeRequest } -> localized(R.string.drawer_board_draft_mr_opened)
                else -> localized(R.string.drawer_board_draft_pr_opened)
            } to BoardTone.success
        }
    }

/** How the task runs and who chose it, over the plan. */
val BoardTask.planText: String
    get() {
        if (run == BoardTask.Run.direct) return localized(R.string.drawer_board_plan_direct_run)
        val sizing = sizing ?: return localized(R.string.drawer_board_plan_unsized)
        val mode = localized(
            if (sizing.mode == BoardTask.Sizing.Mode.direct) R.string.drawer_board_plan_direct else R.string.drawer_board_plan_split,
        )
        val detail = sizing.detail
        val author = when {
            sizing.by == BoardTask.Sizing.Author.planner -> localized(R.string.drawer_board_plan_by_planner)
            detail == null -> localized(R.string.drawer_board_plan_by_jev)
            else -> localized(R.string.drawer_board_plan_by_jev_detail, detail)
        }
        return "$mode $author"
    }

/** Its pull request's number, or the branch the task works on. */
val BoardTask.Repository.reference: String? get() = pullRequest?.reference ?: branch

/** “$1.24”, “<$0.01”, or null when it cost nothing. */
fun BoardTask.Usage.costText(locale: Locale = appFormattingLocale()): String? {
    if (!cost.isFinite() || cost <= 0) return null
    val format = NumberFormat.getCurrencyInstance(locale).apply {
        currency = Currency.getInstance("USD")
        minimumFractionDigits = 2
        maximumFractionDigits = 2
    }
    return if (cost < 0.01) "<${format.format(0.01)}" else format.format(cost)
}

/** A card's one figure: the cost, else the tokens; null before any reply. */
fun BoardTask.Usage.cardText(locale: Locale = appFormattingLocale()): String? {
    costText(locale)?.let { return it }
    val total = tokens.total
    if (total <= 0) return null
    return localizedPlural(R.plurals.drawer_board_tokens, if (total == 1.0) 1 else 2, compactCount(total, locale))
}

/** “1.2K”, “3M”: a count short enough for a card. */
internal fun compactCount(value: Double, locale: Locale = appFormattingLocale()): String {
    val (scaled, suffix) = when {
        value >= 999_950_000 -> value / 1e9 to "B"
        value >= 999_950 -> value / 1e6 to "M"
        value >= 1_000 -> value / 1e3 to "K"
        else -> value to ""
    }
    val format = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
    return format.format(scaled) + suffix
}
