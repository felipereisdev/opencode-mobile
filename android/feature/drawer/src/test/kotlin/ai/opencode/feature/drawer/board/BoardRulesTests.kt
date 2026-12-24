package ai.opencode.feature.drawer.board

import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.BoardTask.PullRequest
import ai.opencode.server.model.BoardTask.Run
import ai.opencode.server.model.BoardTask.Stage
import ai.opencode.server.model.BoardTask.StageState
import ai.opencode.server.model.BoardTask.Status
import ai.opencode.server.model.BoardTask.Subtask
import ai.opencode.server.model.RecordTime
import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

internal fun boardTask(id: String = "t", status: Status = Status.todo, stage: Stage? = null, run: Run? = null) = BoardTask(
    id = id, projectID = "p", directory = "/repo", repositories = listOf(BoardTask.Repository("repo", "/repo", "p")),
    title = id, status = status, stage = stage, run = run, time = RecordTime(1.0, 1.0),
)

class BoardRulesTests {
    @get:Rule val isolation = TestIsolationRule()

    private fun BoardTask.with(vararg states: PullRequest.State?) = copy(
        repositories = states.mapIndexed { index, state ->
            BoardTask.Repository("r$index", "/$index", "$index", pullRequest = PullRequest("https://example.com/pull/7", 7, state = state))
        },
    )

    @Test fun aTaskSitsInTheColumnOfItsStage() {
        val cases = listOf(
            boardTask(status = Status.todo) to BoardColumn.todo,
            boardTask(status = Status.queued, run = Run.direct) to BoardColumn.todo,
            boardTask(status = Status.running, stage = Stage.plan) to BoardColumn.progress,
            boardTask(status = Status.running, stage = Stage.implement, run = Run.direct) to BoardColumn.progress,
            boardTask(status = Status.awaitingPlan, stage = Stage.plan) to BoardColumn.progress,
            boardTask(status = Status.running, stage = Stage.review) to BoardColumn.review,
            boardTask(status = Status.failed, stage = Stage.qa) to BoardColumn.review,
            boardTask(status = Status.failed, stage = Stage.implement) to BoardColumn.progress,
            boardTask(status = Status.awaitingPublish, stage = Stage.qa) to BoardColumn.review,
            boardTask(status = Status.publishing, run = Run.direct) to BoardColumn.review,
            boardTask(status = Status.done, stage = Stage.qa) to BoardColumn.done,
        )
        for ((task, column) in cases) assertEquals("${task.status} ${task.stage}", column, task.column)
    }

    @Test fun anOpenPullRequestKeepsATaskInReview() {
        val done = boardTask(status = Status.done)
        val open = done.with(PullRequest.State.open)
        assertEquals(BoardColumn.review, open.column)
        assertEquals("PR open", open.trail().text)
        val merged = done.with(PullRequest.State.merged)
        assertEquals(BoardColumn.done, merged.column)
        assertEquals("Merged", merged.trail().text)
    }

    @Test fun severalPullRequestsAreMergedOnlyOnceAllAre() {
        val done = boardTask(status = Status.done)
        assertNull(done.with(PullRequest.State.merged, null).pullRequestState)
        assertEquals(PullRequest.State.closed, done.with(PullRequest.State.merged, PullRequest.State.closed).pullRequestState)
        assertEquals(PullRequest.State.merged, done.with(PullRequest.State.merged, PullRequest.State.merged).pullRequestState)
    }

    @Test fun theBoardOpensWhereAPersonIsNeeded() {
        val running = boardTask("r", Status.running, Stage.implement)
        val publish = boardTask("p", Status.awaitingPublish)
        val todo = boardTask("t")
        assertNull(BoardColumn.start(emptyList()))
        assertEquals(BoardColumn.todo, BoardColumn.start(listOf(todo)))
        assertEquals(BoardColumn.progress, BoardColumn.start(listOf(todo, running)))
        assertEquals(BoardColumn.review, BoardColumn.start(listOf(todo, running, publish)))
    }

    @Test fun failureOutranksApproval() {
        val tasks = listOf(boardTask("a", Status.awaitingPlan, Stage.plan), boardTask("b", Status.failed, Stage.implement))
        assertEquals(BoardNeed.failed, BoardColumn.need(BoardColumn.progress, tasks))
        assertNull(BoardColumn.need(BoardColumn.done, tasks))
    }

    @Test fun theTrailNamesTheStageSubtaskAndBlocker() {
        assertEquals("Plan · Running", boardTask(status = Status.running, stage = Stage.plan).trail().text)
        val direct = boardTask(status = Status.running, run = Run.direct).trail()
        assertEquals("Direct · Running", direct.text)
        assertNull(direct.stages)
        val split = boardTask(status = Status.running, stage = Stage.implement).copy(
            stages = BoardTask.Stages(plan = StageState.succeeded),
            subtasks = listOf(
                Subtask("1", "One", Subtask.State.succeeded),
                Subtask("2", "Two", Subtask.State.reviewing),
                Subtask("3", "Three", Subtask.State.pending),
            ),
        ).trail()
        assertEquals("Review 2/3 · Running", split.text)
        assertEquals(1, split.doneCount)
        val waiting = boardTask(status = Status.queued).copy(dependsOn = listOf("gone", "Login"))
        assertEquals("Waiting for Login", waiting.trail(listOf(boardTask("Login"))).text)
        assertEquals("Queued", waiting.trail(listOf(boardTask("Login", Status.done))).text)
    }

    @Test fun usageReadsAsMoneyThenTokens() {
        fun usage(cost: Double, input: Double) = BoardTask.Usage(cost, BoardTask.Usage.Tokens(input = input)).cardText()
        assertNull(usage(0.0, 0.0))
        assertEquals("1 token", usage(0.0, 1.0))
        assertTrue(usage(0.004, 10.0).orEmpty().startsWith("<"))
        assertEquals("two decimals, whatever the region's separator", "124", usage(1.239, 10.0)?.filter(Char::isDigit))
    }

    @Test fun onlyAnIdleTaskCanBeDeleted() {
        assertTrue(boardTask().canDelete)
        assertFalse(boardTask(status = Status.publishing).canDelete)
        assertNull(boardTask(status = Status.publishing).primaryAction)
        assertEquals(BoardAction.publish, boardTask(status = Status.awaitingPublish).primaryAction)
    }

    @Test fun onlyOpenPullRequestsHoldATaskBack() {
        val pull = PullRequest("u", 7, state = PullRequest.State.open, checks = PullRequest.Checks.failing, changesRequested = true)
        fun badges(pull: PullRequest) = boardTask(status = Status.done).copy(repositories = listOf(BoardTask.Repository("r", "/r", "r", pullRequest = pull))).pullRequestBadges.map { it.title }
        assertEquals(listOf("Checks failing", "Changes requested"), badges(pull))
        assertEquals(emptyList<String>(), badges(pull.copy(state = PullRequest.State.merged)))
    }

    @Test fun formattingWrapsWordsAndStartsLines() {
        assertEquals(MarkdownFormat.Edit("a **word**", TextRange(4, 8)), MarkdownFormat.bold.apply("a word", TextRange(2, 6)))
        assertEquals(MarkdownFormat.Edit("- one\n- two", TextRange(3, 9)), MarkdownFormat.list.apply("one\ntwo", TextRange(1, 5)))
        assertEquals(MarkdownFormat.Edit("[site]()", TextRange(7)), MarkdownFormat.link.apply("site", TextRange(0, 4)))
        assertEquals("a stale selection never crashes", "a****", MarkdownFormat.bold.apply("a", TextRange(9, 12)).text)
        assertEquals("a\n![x](y)\nb", MarkdownFormat.insert("![x](y)", "ab", 1).text)
    }

    @Test fun onlyATasksFilesAreBlobsAndOnlyTheWebOpens() {
        assertEquals("blob_1", blobReference("attachments/blob_1/a.png"))
        assertNull(blobReference("https://example.com/attachments/x"))
        assertNull(blobReference("attachments//a.png"))
        assertTrue(opensOutside("https://example.com") && opensOutside("mailto:a@example.com"))
        assertFalse(opensOutside("file:///etc/hosts") || opensOutside("intent://x") || opensOutside("javascript:alert(1)"))
    }
}
