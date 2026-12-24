package ai.opencode.server

import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.server.model.BoardIssueQuery
import ai.opencode.server.model.BoardRole
import ai.opencode.server.model.BoardSettings
import ai.opencode.server.model.BoardSettingsChange
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.BoardTaskChange
import ai.opencode.server.model.BoardUpload
import ai.opencode.server.model.FieldChange
import ai.opencode.server.model.RecordTime
import ai.opencode.server.model.RegisteredProject
import ai.opencode.server.model.RegisteredProjectInput
import ai.opencode.server.model.WikiPageChange
import ai.opencode.server.testing.WireFixture
import ai.opencode.server.testing.WireFixture.Reply
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

/** The board's, the wiki's and the registered projects' routes, on answers a real server gave. */
class WorkspaceClientTests {
    @get:Rule val isolation = TestIsolationRule()

    private val board = BoardClient.liveValue
    private val wiki = WikiClient.liveValue
    private val registry = RegisteredProjectClient.liveValue

    private val task =
        """{"id":"tsk_1","project":"rpj_1","projectID":"p","directory":"/a","repositories":[{"name":"a","directory":"/a","projectID":"p","base":"main"}],"title":"Add a login page","description":"**Goal**","kind":"feature","status":"todo","stages":{"plan":"pending","implement":"pending","review":"pending","qa":"pending"},"position":0,"subtasks":[],"dependsOn":[],"comments":0,"attachments":1,"time":{"created":1798126319120,"updated":1798126319120}}"""
    private val settings = """{"data":{"planModel":{"id":"m","providerID":"p"},"autonomy":"cautious","autoApprovePlan":true,"autoPublish":false,"jevKey":true}}"""

    private fun answering(body: String, status: Int = 200, block: suspend (WireFixture) -> Unit) = runTest {
        WireFixture { Reply.Json(status, body) }.use { block(it) }
    }

    private suspend fun failure(work: suspend () -> Unit): OpenCodeClientError {
        try {
            work()
        } catch (error: OpenCodeClientError) {
            return error
        }
        fail("The call succeeded")
        error("unreachable")
    }

    @Test fun aNewTaskDecodesWithoutWhatItHasntGotYet() = answering("""{"data":[$task]}""") { wire ->
        val read = board.tasks(wire.server).single()
        assertEquals("GET /api/experimental/task", wire.requests.single().route)
        assertEquals(BoardTask.Kind.feature, read.kind)
        assertEquals(1, read.attachments)
        assertNull(read.run)
        assertNull(read.usage)
        assertNull(read.stage)
    }

    @Test fun aServerWithoutTheBoardIsUnsupported() = answering("", status = 404) { wire ->
        assertTrue(failure { board.tasks(wire.server) }.isUnsupported)
        assertTrue(failure { registry.projects(wire.server) }.isUnsupported)
    }

    @Test fun aTaskThatIsGoneIsNotAMissingBoard() =
        answering("""{"_tag":"TaskNotFoundError","message":"Task not found: tsk_1"}""", status = 404) { wire ->
            val error = failure { board.task(wire.server, "tsk_1") }
            assertTrue(error.isNotFound)
            assertFalse(error.isUnsupported)
        }

    @Test fun aRefusalKeepsTheServersWords() =
        answering("""{"_tag":"TaskRepositoryError","message":"Choose the repository in Projects."}""", status = 409) { wire ->
            val error = failure { board.issues(wire.server, BoardIssueQuery("/a")) }
            assertTrue(error.isRepositoryMissing)
            assertEquals("Choose the repository in Projects.", error.explanation)
            assertNull(OpenCodeClientError.Answer.of("oops".encodeToByteArray()))
        }

    @Test fun settingsReadModelsByFieldAndAKeyAsAFlag() = answering(settings) { wire ->
        val read = board.settings(wire.server)
        assertEquals("m", read.models[BoardRole.plan]?.id)
        assertNull(read.models[BoardRole.qa])
        assertTrue(read.hasJevKey)
        assertEquals(BoardSettings.Autonomy.cautious, read.autonomy)
    }

    @Test fun aChangeSendsOnlyWhatChangedAndNullToClear() = answering(settings) { wire ->
        board.updateSettings(wire.server, BoardSettingsChange.Model(BoardRole.qa, null))
        board.updateSettings(wire.server, BoardSettingsChange.JevKey(null))
        board.updateSettings(wire.server, BoardSettingsChange.AutoPublish(true))
        assertEquals(listOf("""{"qaModel":null}""", """{"jevKey":null}""", """{"autoPublish":true}"""), wire.requests.map { it.bodyText })
    }

    @Test fun aTaskChangeClearsItsKindWithNull() = answering("""{"data":$task}""") { wire ->
        board.update(wire.server, "tsk_1", BoardTaskChange(kind = FieldChange.Clear))
        board.update(wire.server, "tsk_1", BoardTaskChange(title = "New"))
        assertEquals("PATCH /api/experimental/task/tsk_1", wire.requests.first().route)
        assertEquals(listOf("""{"kind":null}""", """{"title":"New"}"""), wire.requests.map { it.bodyText })
    }

    @Test fun onlyTheFlagsAServerTurnsOnAreRead() = answering("""{"data":{"task_import":true,"wiki_proactive":false,"other":true}}""") { wire ->
        assertEquals(setOf(ServerFlag.importsIssues), board.flags(wire.server))
    }

    @Test fun issuesAreAskedForWithTheirFilters() =
        answering("""{"data":{"host":"jira","project":"ABC","issues":[{"number":12,"title":"One","url":"u","labels":[]}],"more":false}}""") { wire ->
            val page = board.issues(wire.server, BoardIssueQuery("/a", project = "rpj_1", tracker = true, search = " x ", assigned = true, page = 2))
            assertEquals("ABC-12", page.host.issueReference(page.project, page.issues.single().number))
            val request = wire.requests.single()
            assertEquals(listOf("/a", "rpj_1", "true", "x", "true", "2"), listOf("directory", "project", "tracker", "search", "assigned", "page").map(request::queryValue))
            assertNull(request.queryValue("label"))
        }

    @Test fun aFileIsSentRawWithItsType() = answering("""{"data":{"id":"blob_1"}}""") { wire ->
        val data = byteArrayOf(1, 2, 3)
        val upload = board.upload(wire.server, data, "a b.png", "image/png")
        val request = wire.requests.single()
        assertArrayEquals(data, request.body)
        assertEquals("image/png", request.header("Content-Type"))
        assertEquals("blob_1", upload.blobID)
        assertEquals("![a b.png](attachments/blob_1/a%20b.png)", BoardUpload("blob_1", "a b.png", "image/png").markdown)
    }

    @Test fun aWikiNeverScannedHasNoScan() = answering("""{"data":null}""") { wire ->
        assertNull(wiki.scan(wire.server, "p"))
        assertEquals("GET /api/experimental/wiki/p/scan", wire.requests.single().route)
    }

    @Test fun aScanCarriesMoreThanItsRead() =
        answering("""{"data":{"state":"running","sessionID":"s","proposals":2,"time":{"created":1,"updated":1}}}""") { wire ->
            assertEquals(2, wiki.scan(wire.server, "p")?.proposals)
        }

    @Test fun anOldEditIsRefusedInTheServersWords() = answering(
        """{"_tag":"InvalidRequestError","message":"The page changed since you opened it (now v2, yours is v1); reload it","kind":"wiki"}""",
        status = 400,
    ) { wire ->
        val error = failure { wiki.update(wire.server, "p", "build", WikiPageChange("T", "S", "C", 1)) }
        assertEquals(400, error.statusCode)
        assertTrue(error.explanation.startsWith("The page changed since you opened it"))
        assertEquals("1", wire.requests.single().json()["baseVersion"].toString())
    }

    @Test fun aRepositorysHostIsClearedWithNullAndKeptByLeavingItOut() =
        answering("""{"data":{"id":"r","name":"A","repositories":[],"models":{},"time":{"created":1,"updated":1}}}""") { wire ->
            fun input(source: FieldChange<Nothing>) = RegisteredProjectInput(name = "A", repositories = listOf(RegisteredProjectInput.Repository("/a", "main", source)))
            registry.update(wire.server, "r", input(FieldChange.Clear))
            registry.update(wire.server, "r", input(FieldChange.Keep))
            assertEquals(
                listOf(
                    """{"name":"A","repositories":[{"directory":"/a","base":"main","source":null}]}""",
                    """{"name":"A","repositories":[{"directory":"/a","base":"main"}]}""",
                ),
                wire.requests.map { it.bodyText },
            )
        }

    @Test fun aSessionOnSeveralRepositoriesOpensInTheFolderTheServerMakes() = answering("""{"data":{"directory":"/made/r"}}""") { wire ->
        val one = RegisteredProject.Repository("/web", "web", "web")
        val project = RegisteredProject("r", "Shop", repositories = listOf(one), time = RecordTime(1.0, 1.0))
        assertEquals("/web", registry.sessionFolder(wire.server, project))
        assertTrue(wire.requests.isEmpty())
        assertEquals("/made/r", registry.sessionFolder(wire.server, project.copy(repositories = listOf(one, one.copy(directory = "/api")))))
        assertEquals("POST /api/experimental/registered-project/r/folder", wire.requests.single().route)
    }
}
