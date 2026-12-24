package ai.opencode.feature.drawer.board

import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.feature.drawer.board.projects.ProjectFormFeature
import ai.opencode.feature.drawer.board.projects.ProjectsFeature
import ai.opencode.feature.drawer.board.wiki.WikiEditorFeature
import ai.opencode.feature.drawer.board.wiki.WikiFeature
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.RegisteredProjectClient
import ai.opencode.server.ServerFlag
import ai.opencode.server.WikiClient
import ai.opencode.server.model.FieldChange
import ai.opencode.server.model.GitHostConnection
import ai.opencode.server.model.HostedProject
import ai.opencode.server.model.IssueHost
import ai.opencode.server.model.OpenCodeProject
import ai.opencode.server.model.RecordTime
import ai.opencode.server.model.RegisteredProject
import ai.opencode.server.model.RepositoryInspection
import ai.opencode.server.model.WikiPage
import ai.opencode.server.model.WikiScan
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WikiAndProjectsTests {
    @get:Rule val isolation = TestIsolationRule()

    private val time = RecordTime(1.0, 1.0)

    private fun page(version: Int) = WikiPage("w", "p", "build", "Build", "How", version, time, "v$version")

    private fun inspection(directory: String, projectID: String, detected: HostedProject? = null) =
        RepositoryInspection(directory, projectID, directory.substringAfterLast('/'), git = true, branches = listOf("main", "dev"), base = "main", detected = detected)

    // region Wiki

    @Test fun anEditOfAPageThatChangedOffersToReloadIt() = runTest {
        val state = WikiEditorFeature.State(workspaceServer, "p", page(1)).copy(content = "mine")
        val store = looseStore(state, WikiEditorFeature()) {
            this[WikiClient] = WikiClient(
                update = { _, _, _, change ->
                    assertEquals(1, change.baseVersion)
                    throw OpenCodeClientError("HTTP 400", statusCode = 400, answer = OpenCodeClientError.Answer("InvalidRequestError", "The page changed since you opened it."))
                },
                page = { _, _, _ -> page(2) },
            )
        }
        store.send(WikiEditorFeature.Action.SaveTapped)
        store.receive({ it is WikiEditorFeature.Action.SaveFinished })
        assertTrue(store.state.offersReload && store.state.canSave)
        assertEquals("mine", store.state.content)
        assertNull(store.state.saved)
        store.send(WikiEditorFeature.Action.ReloadTapped)
        store.receive({ it is WikiEditorFeature.Action.Reloaded })
        assertEquals("v2", store.state.content)
        assertEquals(2, store.state.page?.version)
        assertFalse(store.state.offersReload)
    }

    @Test fun aSummaryOverTheLimitCantBeSaved() {
        val state = WikiEditorFeature.State(workspaceServer, "p", null).copy(title = "Build", summary = "a".repeat(241))
        assertFalse(state.canSave)
        assertTrue(state.copy(summary = "a".repeat(240)).canSave)
    }

    @Test fun theScanIsReadOnlyFromAServerThatScans() = runTest {
        var scans = 0
        val state = WikiFeature.State(workspaceServer, ProjectDirectory(ProjectDirectory.Registry.Unsupported), projectID = "p")
        val store = looseStore(state, WikiFeature()) {
            this[WikiClient] = WikiClient(scan = { _, _ ->
                scans += 1
                WikiScan(WikiScan.State.running, "s", 0)
            })
        }
        store.send(WikiFeature.Action.Polled)
        store.receive({ it is WikiFeature.Action.ContentsLoaded })
        assertEquals(0, scans)
        assertFalse(store.state.offersScan)
        store.send(WikiFeature.Action.FlagsLoaded(Result.success(setOf(ServerFlag.proactiveWiki))))
        store.receive({ it is WikiFeature.Action.ContentsLoaded })
        assertEquals(1, scans)
        assertTrue(store.state.isScanning)
        store.send(WikiFeature.Action.Disappeared)
    }

    @Test fun anAnswerForAnotherProjectIsDropped() = runTest {
        val store = looseStore(WikiFeature.State(workspaceServer, projectID = "p"), WikiFeature())
        store.exhaustive = true
        store.send(WikiFeature.Action.ContentsLoaded("old", Result.success(WikiFeature.Contents())))
        store.finish()
    }

    @Test fun theWikiDefaultsToPreferredKeepsSelectionAndFallsBackWhenGone() = runTest {
        val readIDs = mutableListOf<String>()
        val used = listOf(OpenCodeProject(id = "api", name = "api", directory = "/api"))
        val other = RegisteredProject("o", "Other", repositories = listOf(RegisteredProject.Repository("/other", "other", "other")), time = time)
        val store = looseStore(WikiFeature.State(workspaceServer, ProjectDirectory(used = used)), WikiFeature()) {
            this[WikiClient] = WikiClient(pages = { _, id ->
                readIDs += id
                emptyList()
            })
        }
        store.send(WikiFeature.Action.ProjectsLoaded(Result.success(listOf(other, shop))))
        store.receive({ it is WikiFeature.Action.ContentsLoaded })
        assertEquals("r", store.state.projectID)
        assertEquals("Shop", store.state.project?.name)
        assertEquals(listOf("r"), readIDs)

        store.send(WikiFeature.Action.ProjectPicked("o"))
        store.receive({ it is WikiFeature.Action.ContentsLoaded })
        assertEquals("o", store.state.projectID)
        assertEquals(listOf("r", "o"), readIDs)

        // A selection that is still offered stays without reloading.
        store.send(WikiFeature.Action.ProjectsLoaded(Result.success(listOf(other, shop))))
        assertEquals("o", store.state.projectID)
        assertEquals(listOf("r", "o"), readIDs)

        // One that is no longer offered falls back to the default.
        store.send(WikiFeature.Action.ProjectsLoaded(Result.success(listOf(shop))))
        store.receive({ it is WikiFeature.Action.ContentsLoaded })
        assertEquals("r", store.state.projectID)
        assertEquals(listOf("r", "o", "r"), readIDs)
        store.send(WikiFeature.Action.Disappeared)
    }

    @Test fun aServerWithoutRegisteredProjectsReadsTheCheckoutsWiki() = runTest {
        val readIDs = mutableListOf<String>()
        val used = listOf(OpenCodeProject(id = "web", name = "Web", directory = "/web"))
        val store = looseStore(WikiFeature.State(workspaceServer, ProjectDirectory(used = used)), WikiFeature()) {
            this[WikiClient] = WikiClient(pages = { _, id ->
                readIDs += id
                emptyList()
            })
        }
        store.send(WikiFeature.Action.ProjectsLoaded(Result.failure(OpenCodeClientError("HTTP 404", statusCode = 404, isUnsupported = true))))
        store.receive({ it is WikiFeature.Action.ContentsLoaded })
        assertEquals("web", store.state.projectID)
        assertEquals("Web", store.state.project?.name)
        assertEquals(listOf("web"), readIDs)
        store.send(WikiFeature.Action.Disappeared)
    }

    // endregion

    // region Projects

    @Test fun aServerThatRegistersNoneOffersItsCheckouts() {
        val used = listOf(OpenCodeProject(id = "web", name = "web", directory = "/web"), OpenCodeProject(id = "api", name = "api", directory = "/api"))
        val directory = ProjectDirectory(ProjectDirectory.Registry.Unsupported, used)
        assertEquals(listOf("/web", "/api"), directory.choices.map { it.directory })
        assertEquals(listOf("web", "api"), directory.wikis.map { it.wikiID })
        assertEquals(listOf("web", "api"), directory.wikis.map { it.name })
        val project = RegisteredProject(
            "r", "Shop", repositories = listOf(RegisteredProject.Repository("/api", "api", "api"), RegisteredProject.Repository("/db", "db", "db")), time = time,
        )
        val registered = directory.reading(
            Result.success(listOf(RegisteredProject("o", "Other", repositories = emptyList(), time = time), project, project)),
        )
        assertEquals("the project of the checkout used last", "r", registered.preferred?.id)
        assertEquals("r", registered.preferred?.wikiID)
        assertEquals(listOf("o", "r"), registered.wikis.map { it.wikiID })
        assertEquals(listOf("Other", "Shop"), registered.wikis.map { it.name })
        assertEquals("a dropped connection keeps what was read", registered, registered.reading(Result.failure(OpenCodeClientError("offline"))))
    }

    @Test fun aFormSuggestsTheBaseAndRefusesARepositoryTwice() = runTest {
        val store = looseStore(ProjectFormFeature.State(workspaceServer), ProjectFormFeature()) {
            this[RegisteredProjectClient] = RegisteredProjectClient(inspect = { _, _ -> inspection("/web", "web") })
        }
        store.send(ProjectFormFeature.Action.FolderPicked("/web"))
        assertFalse("its folder isn't read yet", store.state.canSave)
        store.receive({ it is ProjectFormFeature.Action.Inspected })
        assertTrue(store.state.canSave)
        assertEquals("main", store.state.entries[0].base)
        assertEquals("web", store.state.suggestedName)
        store.send(ProjectFormFeature.Action.FolderPicked("/web/src"))
        store.receive({ it is ProjectFormFeature.Action.Inspected })
        assertEquals(1, store.state.entries.size)
        assertEquals("web is already in this project", store.state.error)
    }

    @Test fun anUntouchedRepositoryKeepsItsSourceEvenWithoutItsFolder() = runTest {
        val saved = RegisteredProject(
            "r", "Shop", repositories = listOf(RegisteredProject.Repository("/web", "web", "web", "main", HostedProject("g", "o/web"))), time = time,
        )
        val store = looseStore(ProjectFormFeature.State(workspaceServer, saved), ProjectFormFeature()) {
            this[RegisteredProjectClient] = RegisteredProjectClient(inspect = { _, _ -> throw OpenCodeClientError("gone") })
        }
        store.send(ProjectFormFeature.Action.Appeared)
        store.receive({ it is ProjectFormFeature.Action.Inspected })
        assertTrue(store.state.canSave)
        assertEquals(FieldChange.Keep, store.state.input.repositories?.single()?.source)
        assertEquals(FieldChange.Keep, store.state.input.tracker)
        store.send(ProjectFormFeature.Action.OriginTapped(0))
        assertFalse("a change needs the folder", store.state.canSave)
        assertEquals(FieldChange.Clear, store.state.input.repositories?.single()?.source)
    }

    @Test fun anotherRepositoryStartsFromOriginsAndTaskProviderTransitionsWork() = runTest {
        val entry = ProjectFormFeature.Entry(0, "/web").copy(
            folder = ProjectFormFeature.Entry.Folder.Read(inspection("/web", "web", HostedProject("g", "o/web"))),
        )
        val connections = listOf(
            GitHostConnection("j1", IssueHost.jira, "Work Jira", "https://acme.atlassian.net", "a@acme.test"),
            GitHostConnection("gl1", IssueHost.gitlab, "GitLab", "https://gitlab.com", "a"),
            GitHostConnection("gh1", IssueHost.github, "GitHub One", "https://github.com", "a"),
            GitHostConnection("gh2", IssueHost.github, "GitHub Two", "https://github.com", "b"),
        )
        val store = looseStore(
            ProjectFormFeature.State(workspaceServer, entries = listOf(entry), savedTracker = HostedProject("j1", "OLD"), connections = connections),
            ProjectFormFeature(),
        )
        assertEquals(listOf(IssueHost.github, IssueHost.gitlab, IssueHost.jira), store.state.trackerProviders)
        assertEquals(listOf("gl1", "gh1", "gh2"), store.state.gitHosts.map { it.id })

        store.send(ProjectFormFeature.Action.HostPicked(0, "x"))
        assertEquals(ProjectFormFeature.Entry.Source.Chosen("g", "o/web"), store.state.entries[0].source)

        store.send(ProjectFormFeature.Action.TrackerProviderPicked(IssueHost.github))
        assertEquals(HostedProject("gh1", ""), store.state.tracker)
        assertFalse(store.state.canSave)
        assertEquals(listOf("gh1", "gh2"), store.state.trackerAccounts.map { it.id })

        store.send(ProjectFormFeature.Action.TrackerEdited(" acme/issues "))
        assertTrue(store.state.canSave)
        assertEquals(FieldChange.Set(HostedProject("gh1", "acme/issues")), store.state.input.tracker)

        // Picking another account of the same provider keeps the written text.
        store.send(ProjectFormFeature.Action.TrackerAccountPicked("gh2"))
        assertEquals(HostedProject("gh2", " acme/issues "), store.state.tracker)

        // Picking the provider already chosen changes nothing.
        store.send(ProjectFormFeature.Action.TrackerProviderPicked(IssueHost.github))
        assertEquals(HostedProject("gh2", " acme/issues "), store.state.tracker)

        // Picking another provider links its first account and starts with empty text.
        store.send(ProjectFormFeature.Action.TrackerProviderPicked(IssueHost.jira))
        assertEquals(HostedProject("j1", ""), store.state.tracker)
        assertFalse(store.state.canSave)
        store.send(ProjectFormFeature.Action.TrackerEdited(" ABC "))
        assertTrue(store.state.canSave)
        assertEquals(FieldChange.Set(HostedProject("j1", "ABC")), store.state.input.tracker)

        // Picking None unlinks and clears a saved tracker.
        store.send(ProjectFormFeature.Action.TrackerProviderPicked(null))
        assertNull(store.state.tracker)
        assertTrue(store.state.canSave)
        assertEquals(FieldChange.Clear, store.state.input.tracker)
    }

    @Test fun unreadConnectionsAndRemovedAccountsStayHonest() = runTest {
        val saved = shop.copy(tracker = HostedProject("gone", "acme/issues"))
        val linked = looseStore(ProjectFormFeature.State(workspaceServer, saved), ProjectFormFeature())
        assertFalse(linked.state.hasReadConnections)
        assertEquals(ProjectFormFeature.ProviderChoice.Unread, linked.state.trackerChoice)
        assertFalse(linked.state.isTrackerRemoved)
        assertFalse(linked.state.hasNoConnections)
        assertEquals(HostedProject("gone", "acme/issues"), linked.state.tracker)

        linked.send(ProjectFormFeature.Action.ConnectionsLoaded(Result.failure(OpenCodeClientError("offline"))))
        assertFalse(linked.state.hasReadConnections)
        assertEquals(ProjectFormFeature.ProviderChoice.Unread, linked.state.trackerChoice)
        assertFalse(linked.state.isTrackerRemoved)
        assertFalse(linked.state.hasNoConnections)

        val gh = GitHostConnection("gh1", IssueHost.github, "GitHub", "https://github.com", "a")
        linked.send(ProjectFormFeature.Action.ConnectionsLoaded(Result.success(listOf(gh))))
        assertTrue(linked.state.hasReadConnections)
        assertEquals(ProjectFormFeature.ProviderChoice.Removed, linked.state.trackerChoice)
        assertTrue(linked.state.isTrackerRemoved)
        assertNull(linked.state.trackerProvider)
        assertTrue(linked.state.trackerAccounts.isEmpty())
        assertFalse(linked.state.hasNoConnections)
        assertEquals(HostedProject("gone", "acme/issues"), linked.state.tracker)

        linked.send(ProjectFormFeature.Action.TrackerProviderPicked(null))
        assertNull(linked.state.tracker)
        assertEquals(ProjectFormFeature.ProviderChoice.None, linked.state.trackerChoice)
        assertFalse(linked.state.isTrackerRemoved)
        assertEquals(FieldChange.Clear, linked.state.input.tracker)

        // Unlinking still works even when connections were never read.
        val unread = looseStore(ProjectFormFeature.State(workspaceServer, saved), ProjectFormFeature())
        assertEquals(ProjectFormFeature.ProviderChoice.Unread, unread.state.trackerChoice)
        unread.send(ProjectFormFeature.Action.TrackerProviderPicked(null))
        assertNull(unread.state.tracker)
        assertEquals(ProjectFormFeature.ProviderChoice.None, unread.state.trackerChoice)
        assertEquals(FieldChange.Clear, unread.state.input.tracker)

        val empty = looseStore(ProjectFormFeature.State(workspaceServer), ProjectFormFeature())
        assertEquals(ProjectFormFeature.ProviderChoice.None, empty.state.trackerChoice)
        assertFalse(empty.state.hasNoConnections)
        empty.send(ProjectFormFeature.Action.ConnectionsLoaded(Result.failure(OpenCodeClientError("offline"))))
        assertFalse(empty.state.hasNoConnections)
        empty.send(ProjectFormFeature.Action.ConnectionsLoaded(Result.success(emptyList())))
        assertTrue(empty.state.hasNoConnections)
    }

    @Test fun aRefusedProjectKeepsItsForm() = runTest {
        val entry = ProjectFormFeature.Entry(0, "/web").copy(folder = ProjectFormFeature.Entry.Folder.Read(inspection("/web", "web")))
        val store = looseStore(ProjectFormFeature.State(workspaceServer, name = "Shop", entries = listOf(entry)), ProjectFormFeature()) {
            this[RegisteredProjectClient] = RegisteredProjectClient(create = { _, _ -> throw refusal })
        }
        store.send(ProjectFormFeature.Action.SaveTapped)
        store.receive({ it is ProjectFormFeature.Action.SaveFinished })
        assertNull(store.state.saved)
        assertTrue(store.state.canSave)
        assertEquals("Couldn’t save the project. The branch already exists.", store.state.error)
    }

    @Test fun aSessionStartsInTheFolderTheServerMakes() = runTest {
        var fails = true
        val store = looseStore(ProjectsFeature.State(workspaceServer, projects = listOf(shop)), ProjectsFeature()) {
            this[RegisteredProjectClient] = RegisteredProjectClient(folder = { _, id -> if (fails) throw refusal else "/made/$id" })
        }
        store.send(ProjectsFeature.Action.SessionTapped(shop))
        store.receive({ it is ProjectsFeature.Action.SessionFolderReady })
        assertNotNull(store.state.error)
        assertNull(store.state.openingID)
        fails = false
        store.send(ProjectsFeature.Action.SessionTapped(shop))
        store.receive({ it is ProjectsFeature.Action.SessionFolderReady })
        assertEquals("/made/r", store.state.sessionFolder)
        store.send(ProjectsFeature.Action.SessionStarted)
        assertNull(store.state.sessionFolder)
    }

    // endregion
}
