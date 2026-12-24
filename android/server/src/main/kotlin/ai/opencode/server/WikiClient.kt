package ai.opencode.server

import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.server.live.EMPTY_JSON_OBJECT
import ai.opencode.server.live.act
import ai.opencode.server.live.data
import ai.opencode.server.live.encodedBody
import ai.opencode.server.live.featureList
import ai.opencode.server.model.NewWikiPage
import ai.opencode.server.model.WikiPage
import ai.opencode.server.model.WikiPageChange
import ai.opencode.server.model.WikiPageSummary
import ai.opencode.server.model.WikiProposal
import ai.opencode.server.model.WikiScan
import ai.opencode.server.model.WikiSearchHit
import ai.opencode.server.model.WikiSettings
import ai.opencode.server.model.WikiVersion
import kotlin.time.Duration.Companion.seconds

/**
 * A project's wiki (`/api/experimental/wiki`). `projectID` is the registered project's ID, or the
 * checkout's `OpenCodeProject.id` when the repository is in no registered project.
 */
class WikiClient(
    val pages: suspend (server: OpenCodeServer, projectID: String) -> List<WikiPageSummary> = { _, _ -> emptyList() },
    val page: suspend (server: OpenCodeServer, projectID: String, slug: String) -> WikiPage = { _, _, _ -> throw BoardClient.notStubbed },
    val create: suspend (server: OpenCodeServer, projectID: String, page: NewWikiPage) -> WikiPage = { _, _, _ -> throw BoardClient.notStubbed },
    /** A page changed since `baseVersion` answers 409. */
    val update: suspend (server: OpenCodeServer, projectID: String, slug: String, change: WikiPageChange) -> WikiPage = { _, _, _, _ -> throw BoardClient.notStubbed },
    val delete: suspend (server: OpenCodeServer, projectID: String, slug: String) -> Unit = { _, _, _ -> },
    val search: suspend (server: OpenCodeServer, projectID: String, query: String) -> List<WikiSearchHit> = { _, _, _ -> emptyList() },
    val versions: suspend (server: OpenCodeServer, projectID: String, slug: String) -> List<WikiVersion> = { _, _, _ -> emptyList() },
    val deleted: suspend (server: OpenCodeServer, projectID: String) -> List<WikiVersion> = { _, _ -> emptyList() },
    val restore: suspend (server: OpenCodeServer, projectID: String, versionID: String) -> Unit = { _, _, _ -> },
    val proposals: suspend (server: OpenCodeServer, projectID: String) -> List<WikiProposal> = { _, _ -> emptyList() },
    val accept: suspend (server: OpenCodeServer, projectID: String, proposalID: String) -> Unit = { _, _, _ -> },
    val reject: suspend (server: OpenCodeServer, projectID: String, proposalID: String) -> Unit = { _, _, _ -> },
    /** The last scan, null before the first. */
    val scan: suspend (server: OpenCodeServer, projectID: String) -> WikiScan? = { _, _ -> null },
    val startScan: suspend (server: OpenCodeServer, projectID: String) -> WikiScan = { _, _ -> throw BoardClient.notStubbed },
    val settings: suspend (server: OpenCodeServer) -> WikiSettings = { WikiSettings(autoCurate = true) },
    val updateSettings: suspend (server: OpenCodeServer, settings: WikiSettings) -> WikiSettings = { _, settings -> settings },
) {
    companion object Key : DependencyKey<WikiClient> {
        private const val BASE = "/api/experimental/wiki"
        private const val SEARCH_LIMIT = 10

        override val testValue: WikiClient get() = WikiClient()

        override val liveValue: WikiClient = WikiClient(
            pages = { server, project -> featureList("$BASE/$project/page", server = server) },
            page = { server, project, slug -> data("GET", "$BASE/$project/page/$slug", server = server) },
            create = { server, project, page ->
                data("POST", "$BASE/$project/page", body = encodedBody(page, "page"), timeout = 30.seconds, server = server)
            },
            update = { server, project, slug, change ->
                data("PATCH", "$BASE/$project/page/$slug", body = encodedBody(change, "page"), timeout = 30.seconds, server = server)
            },
            delete = { server, project, slug -> act("DELETE", "$BASE/$project/page/$slug", server = server) },
            search = { server, project, query ->
                data("GET", "$BASE/$project/search", query = listOf("query" to query, "limit" to "$SEARCH_LIMIT"), server = server)
            },
            versions = { server, project, slug -> data("GET", "$BASE/$project/page/$slug/version", server = server) },
            deleted = { server, project -> data("GET", "$BASE/$project/deleted", server = server) },
            restore = { server, project, version -> act("POST", "$BASE/$project/version/$version/restore", server = server) },
            proposals = { server, project -> data("GET", "$BASE/$project/proposal", server = server) },
            accept = { server, project, proposal -> act("POST", "$BASE/$project/proposal/$proposal/accept", server = server) },
            reject = { server, project, proposal ->
                act("POST", "$BASE/$project/proposal/$proposal/reject", body = EMPTY_JSON_OBJECT, server = server)
            },
            scan = { server, project -> data("GET", "$BASE/$project/scan", server = server) },
            startScan = { server, project -> data("POST", "$BASE/$project/scan", timeout = 30.seconds, server = server) },
            settings = { featureList("$BASE/settings", server = it) },
            updateSettings = { server, settings -> data("PATCH", "$BASE/settings", body = encodedBody(settings, "setting"), server = server) },
        )
    }
}
