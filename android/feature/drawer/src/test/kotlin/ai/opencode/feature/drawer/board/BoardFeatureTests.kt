package ai.opencode.feature.drawer.board

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.DependencyValues
import ai.opencode.core.dependencies.TestClock
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.TestStore
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.server.BoardClient
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.BoardIssue
import ai.opencode.server.model.BoardIssuePage
import ai.opencode.server.model.BoardIssueQuery
import ai.opencode.server.model.BoardSettings
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.BoardTask.Stage
import ai.opencode.server.model.BoardTask.Status
import ai.opencode.server.model.BoardUpload
import ai.opencode.server.model.GitHostConnection
import ai.opencode.server.model.HostedProject
import ai.opencode.server.model.IssueHost
import ai.opencode.server.model.RecordTime
import ai.opencode.server.model.RegisteredProject
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

internal val workspaceServer = OpenCodeServer(url = "http://localhost:9", username = "", password = "")
internal val refusal = OpenCodeClientError("HTTP 400", statusCode = 400, answer = OpenCodeClientError.Answer("InvalidRequestError", "The branch already exists."))
internal val shop = RegisteredProject(
    id = "r", name = "Shop",
    repositories = listOf(RegisteredProject.Repository("/web", "web", "web"), RegisteredProject.Repository("/api", "api", "api")),
    tracker = HostedProject("j", "ABC"), time = RecordTime(1.0, 1.0),
)

/** Only what the test reads is asserted. */
internal fun <S, A> CoroutineScope.looseStore(
    state: S,
    reducer: Reducer<S, A>,
    dependencies: DependencyValues.Builder.() -> Unit = {},
): TestStore<S, A> = TestStore(state, reducer, this) {
    this[Clock] = TestClock()
    dependencies()
}.also { it.exhaustive = false }

class BoardFeatureTests {
    @get:Rule val isolation = TestIsolationRule()

    private fun page(vararg numbers: Int, more: Boolean = false, taken: Set<Int> = emptySet()) = BoardIssuePage(
        host = IssueHost.github, project = "o/r",
        issues = numbers.map { BoardIssue(it, "Issue $it", "u", taskID = if (it in taken) "t" else null) },
        labels = listOf("bug"), more = more,
    )

    // region Board

    @Test fun theFirstTasksChooseTheColumnAndAPollNeverMovesIt() = runTest {
        val clock = TestClock()
        var tasks = listOf(boardTask("a", Status.failed, Stage.implement))
        val store = looseStore(BoardFeature.State(workspaceServer), BoardFeature()) {
            this[BoardClient] = BoardClient(tasks = { tasks })
            this[Clock] = clock
        }
        store.send(BoardFeature.Action.Appeared)
        store.receive({ it is BoardFeature.Action.TasksLoaded })
        assertEquals(BoardColumn.progress, store.state.column)
        store.send(BoardFeature.Action.ColumnPicked(BoardColumn.done))
        tasks = listOf(boardTask("b", Status.awaitingPublish))
        clock.advance(WorkspacePolling.boardIdle)
        store.receive({ it is BoardFeature.Action.TasksLoaded })
        assertEquals(BoardColumn.done, store.state.column)
        assertEquals(listOf("b"), store.state.tasks.map { it.id })
        store.send(BoardFeature.Action.Disappeared)
        store.finish()
    }

    @Test fun aServerWithoutABoardIsntPolled() = runTest {
        val store = looseStore(BoardFeature.State(workspaceServer), BoardFeature()) {
            this[BoardClient] = BoardClient(tasks = { throw OpenCodeClientError("HTTP 404", statusCode = 404, isUnsupported = true) })
        }
        store.send(BoardFeature.Action.Appeared)
        store.receive({ it is BoardFeature.Action.TasksLoaded })
        assertTrue(store.state.isUnsupported)
        assertFalse(store.state.canCreate)
        store.exhaustive = true
        store.skipReceivedActions()
        store.finish()
    }

    @Test fun aFirstReadThatFailsSaysSoAndALaterOneKeepsTheTasks() = runTest {
        var fails = true
        val store = looseStore(BoardFeature.State(workspaceServer), BoardFeature()) {
            this[BoardClient] = BoardClient(tasks = { if (fails) throw OpenCodeClientError("HTTP 500", statusCode = 500) else listOf(boardTask("a")) })
        }
        store.send(BoardFeature.Action.RefreshRequested)
        store.receive({ it is BoardFeature.Action.TasksLoaded })
        assertEquals("Couldn’t load tasks", store.state.loadError)
        fails = false
        store.send(BoardFeature.Action.RefreshRequested)
        store.receive({ it is BoardFeature.Action.TasksLoaded })
        assertNull(store.state.loadError)
        fails = true
        store.send(BoardFeature.Action.RefreshRequested)
        store.receive({ it is BoardFeature.Action.TasksLoaded })
        assertNull(store.state.loadError)
        assertEquals(1, store.state.tasks.size)
        store.send(BoardFeature.Action.Disappeared)
    }

    @Test fun anActionFiresOnceAndSaysWhyItFailed() = runTest {
        var starts = 0
        val answer = CompletableDeferred<Unit>()
        val store = looseStore(BoardFeature.State(workspaceServer, tasks = listOf(boardTask("a"))), BoardFeature()) {
            this[BoardClient] = BoardClient(start = { _, _, _ ->
                starts += 1
                answer.await()
                throw refusal
            })
        }
        store.send(BoardFeature.Action.StartTapped("a", BoardTask.Run.direct))
        store.send(BoardFeature.Action.StartTapped("a", BoardTask.Run.direct))
        assertEquals(setOf("a"), store.state.busyIDs)
        answer.complete(Unit)
        store.receive({ it is BoardFeature.Action.ActionFinished })
        assertEquals(1, starts)
        assertTrue(store.state.busyIDs.isEmpty())
        assertEquals("Couldn’t start the task. The branch already exists.", store.state.actionError)
        store.send(BoardFeature.Action.Disappeared)
    }

    @Test fun aProjectFiltersItsTasks() {
        val state = BoardFeature.State(
            workspaceServer,
            directory = ProjectDirectory(ProjectDirectory.Registry.Registered(listOf(shop))),
            tasks = listOf(
                boardTask("mine").copy(project = "r"),
                boardTask("older").copy(projectID = "api"),
                boardTask("other").copy(project = "x", projectID = "api"),
            ),
            projectID = "r",
        )
        assertEquals(setOf("mine", "older"), state.shownTasks.mapTo(HashSet()) { it.id })
        assertEquals("Shop", state.directory.name(state.tasks[0]))
    }

    // endregion

    // region Task

    @Test fun aSentCommentClearsAndARefusedOneStays() = runTest {
        var fails = true
        val sent = CopyOnWriteArrayList<String>()
        val store = looseStore(TaskFeature.State(workspaceServer, boardTask("a"), "Shop", commentText = " Hello "), TaskFeature()) {
            this[BoardClient] = BoardClient(addComment = { _, _, body -> if (fails) throw refusal else sent += body })
        }
        store.send(TaskFeature.Action.CommentSent)
        store.receive({ it is TaskFeature.Action.CommentFinished })
        assertEquals(" Hello ", store.state.commentText)
        assertNotNull(store.state.error)
        fails = false
        store.send(TaskFeature.Action.CommentSent)
        store.receive({ it is TaskFeature.Action.CommentFinished })
        assertEquals("", store.state.commentText)
        assertEquals(listOf("Hello"), sent.toList())
        store.send(TaskFeature.Action.Disappeared)
    }

    @Test fun aTaskDeletedElsewhereIsGone() = runTest {
        val store = looseStore(TaskFeature.State(workspaceServer, boardTask("a"), "Shop"), TaskFeature()) {
            this[BoardClient] = BoardClient(tasks = { listOf(boardTask("b")) }, comments = { _, _ -> throw refusal })
            this[OpenCodeClient] = OpenCodeClient.testValue.copy(modelCatalog = { _, _ -> throw refusal })
        }
        store.send(TaskFeature.Action.Appeared)
        store.receive({ it is TaskFeature.Action.TasksLoaded })
        assertTrue(store.state.isGone)
        store.send(TaskFeature.Action.Disappeared)
    }

    @Test fun aRefusedEditKeepsItsDraft() = runTest {
        val store = looseStore(TaskFeature.State(workspaceServer, boardTask("a"), "Shop"), TaskFeature()) {
            this[BoardClient] = BoardClient(update = { _, _, _ -> throw refusal })
        }
        store.send(TaskFeature.Action.EditTapped)
        store.send(TaskFeature.Action.DraftChanged(TaskFeature.Draft("Mine", "Words")))
        store.send(TaskFeature.Action.EditSaved)
        store.receive({ it is TaskFeature.Action.TaskUpdated })
        assertEquals("Mine", store.state.draft?.title)
        assertFalse(store.state.isSaving)
        assertNotNull(store.state.error)
    }

    // endregion

    // region New task

    private val twoFiles = listOf(BoardUpload("b1", "a.png", "image/png"), BoardUpload("b2", "b.png", "image/png"))

    @Test fun aTaskWithFilesIsDescribedOnlyOnceTheyAreAttached() = runTest {
        val calls = CopyOnWriteArrayList<String>()
        val state = NewTaskFeature.State(workspaceServer, listOf(ProjectChoice(shop)), title = " Login ", notes = twoFiles[0].markdown, files = twoFiles)
        val store = looseStore(state, NewTaskFeature()) {
            this[BoardClient] = BoardClient(
                create = { _, task ->
                    calls += "create ${task.title} ${task.project} describe=${task.describe == true}"
                    boardTask("made")
                },
                attach = { _, id, upload -> calls += "attach $id ${upload.blobID}" },
                describe = { _, id -> calls += "describe $id" },
            )
        }
        store.send(NewTaskFeature.Action.CreateTapped)
        store.receive({ it is NewTaskFeature.Action.CreateFinished })
        assertEquals(listOf("create Login r describe=false", "attach made b1", "describe made"), calls.toList())
        assertEquals("made", store.state.created?.id)
    }

    @Test fun aRefusedTaskKeepsItsForm() = runTest {
        val store = looseStore(NewTaskFeature.State(workspaceServer, listOf(ProjectChoice(shop)), title = "Login"), NewTaskFeature()) {
            this[BoardClient] = BoardClient(create = { _, _ -> throw refusal })
        }
        store.send(NewTaskFeature.Action.CreateTapped)
        store.receive({ it is NewTaskFeature.Action.CreateFinished })
        assertNull(store.state.created)
        assertTrue(store.state.canCreate)
        assertEquals("Couldn’t create the task. The branch already exists.", store.state.error)
    }

    // endregion

    // region Import

    private fun CoroutineScope.importStore(
        importIssue: suspend (Int) -> Unit = {},
        issues: suspend (BoardIssueQuery) -> BoardIssuePage,
    ): TestStore<IssueImportFeature.State, IssueImportFeature.Action> {
        val choice = ProjectChoice(shop)
        return looseStore(IssueImportFeature.State(workspaceServer, listOf(choice), choice), IssueImportFeature()) {
            this[BoardClient] = BoardClient(issues = { _, query -> issues(query) }, importIssue = { _, issue -> importIssue(issue.number) })
        }
    }

    @Test fun aProjectWithATrackerStartsThereAndPagesDontRepeat() = runTest {
        val store = importStore { query ->
            assertTrue(query.tracker)
            if (query.page == 1) page(1, 2, more = true, taken = setOf(2)) else page(2, 3)
        }
        store.send(IssueImportFeature.Action.Appeared)
        store.receive({ it is IssueImportFeature.Action.Listed })
        store.send(IssueImportFeature.Action.Toggled(2))
        assertEquals("one already on the board can't be picked", 0, store.state.pickedCount)
        store.send(IssueImportFeature.Action.MoreRequested)
        store.receive({ it is IssueImportFeature.Action.Listed })
        val list = store.state.phase as IssueImportFeature.Phase.Listed
        assertEquals(listOf(1, 2, 3), list.issues.map { it.number })
        assertEquals(IssueImportFeature.More.None, list.more)
    }

    @Test fun importNamesTheTrackerFromSavedConnectionsAndToleratesFailure() = runTest {
        val ghChoice = ProjectChoice(shop.copy(tracker = HostedProject("gh1", "acme/issues")))
        val jiraChoice = ProjectChoice(shop)
        val plainChoice = ProjectChoice(shop.copy(tracker = null))
        assertNull(IssueImportFeature.State(workspaceServer, listOf(plainChoice), plainChoice).trackerTitle)
        assertEquals(IssueImportFeature.Origin.Repository("/web"), IssueImportFeature.Origin.first(plainChoice))

        val connections = listOf(
            GitHostConnection("gh1", IssueHost.github, "GitHub", "https://github.com", "a"),
            GitHostConnection("j", IssueHost.jira, "Jira", "https://acme.atlassian.net", "a@acme.test"),
        )
        val store = looseStore(IssueImportFeature.State(workspaceServer, listOf(ghChoice, jiraChoice), ghChoice), IssueImportFeature()) {
            this[BoardClient] = BoardClient(connections = { connections }, issues = { _, _ -> page(1) })
        }
        assertEquals("acme/issues", store.state.trackerTitle)
        store.send(IssueImportFeature.Action.Appeared)
        store.finish()
        assertEquals("GitHub · acme/issues", store.state.trackerTitle)
        assertTrue(store.state.phase is IssueImportFeature.Phase.Listed)
        store.send(IssueImportFeature.Action.ProjectPicked(jiraChoice))
        store.receive({ it is IssueImportFeature.Action.Listed })
        assertEquals("Jira · ABC", store.state.trackerTitle)

        // Removed account falls back to just the project text.
        val removed = ProjectChoice(shop.copy(tracker = HostedProject("gone", "acme/other")))
        assertEquals("acme/other", store.state.copy(project = removed).trackerTitle)

        // A failed connections load shows no error and never blocks the list.
        val failing = looseStore(IssueImportFeature.State(workspaceServer, listOf(ghChoice), ghChoice), IssueImportFeature()) {
            this[BoardClient] = BoardClient(connections = { throw OpenCodeClientError("offline") }, issues = { _, _ -> page(1) })
        }
        failing.send(IssueImportFeature.Action.Appeared)
        failing.finish()
        assertEquals("acme/issues", failing.state.trackerTitle)
        assertTrue(failing.state.phase is IssueImportFeature.Phase.Listed)
    }

    @Test fun aLateAnswerToAnOlderFilterIsDropped() = runTest {
        val store = importStore { page(1) }
        store.send(IssueImportFeature.Action.Appeared)
        store.receive({ it is IssueImportFeature.Action.Listed })
        val asked = store.state.asked
        store.send(IssueImportFeature.Action.AssignedChanged(true))
        store.receive({ it is IssueImportFeature.Action.Listed })
        assertEquals(asked + 1, store.state.asked)
        store.send(IssueImportFeature.Action.Listed(asked, 1, Result.success(page(9))))
        assertEquals(listOf(1), (store.state.phase as IssueImportFeature.Phase.Listed).issues.map { it.number })
    }

    @Test fun issuesImportInOrderAndFailuresAreListed() = runTest {
        val tried = CopyOnWriteArrayList<Int>()
        val store = importStore(importIssue = {
            tried += it
            if (it == 1) throw refusal
        }) { page(3, 1, 2) }
        store.send(IssueImportFeature.Action.Appeared)
        store.receive({ it is IssueImportFeature.Action.Listed })
        store.send(IssueImportFeature.Action.AllToggled)
        store.send(IssueImportFeature.Action.ImportTapped)
        assertFalse(store.state.isBrowsing)
        repeat(3) { store.receive({ it is IssueImportFeature.Action.Imported }) }
        assertEquals(listOf(3, 1, 2), tried.toList())
        val failure = IssueImportFeature.Failure(1, "Issue 1", "The branch already exists.")
        assertEquals(IssueImportFeature.Phase.Finished(2, listOf(failure)), store.state.phase)
        assertEquals(2, store.state.added)
        assertFalse(store.state.isDone)
    }

    @Test fun closingAnImportStopsBeforeTheNextIssue() = runTest {
        val tried = CopyOnWriteArrayList<Int>()
        val store = importStore(importIssue = { tried += it }) { page(3, 1, 2) }
        store.send(IssueImportFeature.Action.Appeared)
        store.receive({ it is IssueImportFeature.Action.Listed })
        store.send(IssueImportFeature.Action.AllToggled)
        store.send(IssueImportFeature.Action.ImportTapped)
        store.send(IssueImportFeature.Action.Closed)
        store.finish()
        assertTrue("$tried", tried.size < 3)
        assertFalse(store.state.phase is IssueImportFeature.Phase.Importing && !store.state.isDone)
    }

    @Test fun aProjectWithoutARepositorySaysSo() = runTest {
        val store = importStore {
            throw OpenCodeClientError("HTTP 409", statusCode = 409, answer = OpenCodeClientError.Answer("TaskRepositoryError", "Choose the repository."))
        }
        store.send(IssueImportFeature.Action.Appeared)
        store.receive({ it is IssueImportFeature.Action.Listed })
        assertEquals(IssueImportFeature.Phase.NoRepository("Choose the repository."), store.state.phase)
    }

    // endregion

    // region Settings

    @Test fun aFailedKeyStaysToFixAndASavedOneIsDropped() = runTest {
        var fails = true
        val store = looseStore(BoardSettingsFeature.State(workspaceServer, settings = BoardSettings(), jevKey = "secret"), BoardSettingsFeature()) {
            this[BoardClient] = BoardClient(updateSettings = { _, _ -> if (fails) throw refusal else BoardSettings(hasJevKey = true) })
        }
        store.send(BoardSettingsFeature.Action.KeySaved)
        store.receive({ it is BoardSettingsFeature.Action.SettingSaved })
        assertEquals("secret", store.state.jevKey)
        assertNotNull(store.state.error)
        fails = false
        store.send(BoardSettingsFeature.Action.KeySaved)
        store.receive({ it is BoardSettingsFeature.Action.SettingSaved })
        assertEquals("", store.state.jevKey)
        assertEquals(true, store.state.settings?.hasJevKey)
    }

    @Test fun aConnectionFormAsksForWhatItsHostNeeds() {
        val form = BoardSettingsFeature.ConnectionForm(provider = IssueHost.jira, name = "Jira", url = "http://jira.example", token = "t")
        assertFalse(form.canSave)
        assertTrue(form.isInsecure)
        assertTrue(form.copy(email = "a@example.com").canSave)
        assertTrue("a rename keeps the saved token", BoardSettingsFeature.ConnectionForm(id = "c", name = "Work").canSave)
    }

    @Test fun credentialsStayOutOfDescriptions() {
        val form = BoardSettingsFeature.ConnectionForm(name = "Work", token = "hidden-token")
        val state = BoardSettingsFeature.State(workspaceServer, jevKey = "hidden-key", form = form)
        val texts = listOf(form, state, BoardSettingsFeature.Action.KeyChanged("hidden-key"), BoardSettingsFeature.Action.FormChanged(form)).map { it.toString() }
        assertTrue("$texts", texts.none { "hidden" in it })
    }

    // endregion
}
