package ai.opencode.server

import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.server.live.act
import ai.opencode.server.live.data
import ai.opencode.server.live.encodedBody
import ai.opencode.server.live.featureList
import ai.opencode.server.live.jsonBody
import ai.opencode.server.live.perform
import ai.opencode.server.live.uploadBlob
import ai.opencode.server.model.BoardAttachment
import ai.opencode.server.model.BoardComment
import ai.opencode.server.model.BoardIssueImport
import ai.opencode.server.model.BoardIssuePage
import ai.opencode.server.model.BoardIssueQuery
import ai.opencode.server.model.BoardSettings
import ai.opencode.server.model.BoardSettingsChange
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.BoardTaskChange
import ai.opencode.server.model.BoardUpload
import ai.opencode.server.model.GitHostConnection
import ai.opencode.server.model.GitHostConnectionChange
import ai.opencode.server.model.NewBoardTask
import ai.opencode.server.model.NewGitHostConnection
import ai.opencode.server.model.json
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.seconds

/** Server flags the board and the wiki follow; one the server doesn't list is off. */
@Suppress("EnumEntryName")
enum class ServerFlag(val rawValue: String) {
    importsIssues("task_import"),
    proactiveWiki("wiki_proactive"),
}

/**
 * The board's routes (`/api/experimental/task`, `/board`, `/blob`): tasks an agent carries to a
 * pull request, their comments and files, the board's settings, and the git hosts issues come from.
 * A server without them answers its list with 404, which reads as `isUnsupported`.
 */
class BoardClient(
    val tasks: suspend (server: OpenCodeServer) -> List<BoardTask> = { emptyList() },
    val task: suspend (server: OpenCodeServer, id: String) -> BoardTask = { _, _ -> throw notStubbed },
    val create: suspend (server: OpenCodeServer, task: NewBoardTask) -> BoardTask = { _, _ -> throw notStubbed },
    val update: suspend (server: OpenCodeServer, id: String, change: BoardTaskChange) -> BoardTask = { _, _, _ -> throw notStubbed },
    val delete: suspend (server: OpenCodeServer, id: String) -> Unit = { _, _ -> },
    /** A null `run` retries the way it was started before. */
    val start: suspend (server: OpenCodeServer, id: String, run: BoardTask.Run?) -> Unit = { _, _, _ -> },
    val approve: suspend (server: OpenCodeServer, id: String) -> Unit = { _, _ -> },
    val stop: suspend (server: OpenCodeServer, id: String) -> Unit = { _, _ -> },
    /** Has an agent write the functional description from the task's notes. */
    val describe: suspend (server: OpenCodeServer, id: String) -> Unit = { _, _ -> },
    val comments: suspend (server: OpenCodeServer, taskID: String) -> List<BoardComment> = { _, _ -> emptyList() },
    val addComment: suspend (server: OpenCodeServer, taskID: String, body: String) -> Unit = { _, _, _ -> },
    val deleteComment: suspend (server: OpenCodeServer, taskID: String, id: String) -> Unit = { _, _, _ -> },
    val attachments: suspend (server: OpenCodeServer, taskID: String) -> List<BoardAttachment> = { _, _ -> emptyList() },
    val attach: suspend (server: OpenCodeServer, taskID: String, upload: BoardUpload) -> Unit = { _, _, _ -> },
    val deleteAttachment: suspend (server: OpenCodeServer, taskID: String, id: String) -> Unit = { _, _, _ -> },
    val upload: suspend (server: OpenCodeServer, data: ByteArray, name: String, mime: String) -> BoardUpload = { _, _, _, _ -> throw notStubbed },
    val blob: suspend (server: OpenCodeServer, id: String) -> ByteArray = { _, _ -> ByteArray(0) },
    val settings: suspend (server: OpenCodeServer) -> BoardSettings = { BoardSettings() },
    val updateSettings: suspend (server: OpenCodeServer, change: BoardSettingsChange) -> BoardSettings = { _, _ -> BoardSettings() },
    val connections: suspend (server: OpenCodeServer) -> List<GitHostConnection> = { emptyList() },
    val addConnection: suspend (server: OpenCodeServer, connection: NewGitHostConnection) -> Unit = { _, _ -> },
    val updateConnection: suspend (server: OpenCodeServer, id: String, change: GitHostConnectionChange) -> Unit = { _, _, _ -> },
    val deleteConnection: suspend (server: OpenCodeServer, id: String) -> Unit = { _, _ -> },
    val issues: suspend (server: OpenCodeServer, query: BoardIssueQuery) -> BoardIssuePage = { _, _ -> throw notStubbed },
    val importIssue: suspend (server: OpenCodeServer, issue: BoardIssueImport) -> Unit = { _, _ -> },
    /** The server's feature flags its clients adapt to (`GET /api/experimental/flag`). */
    val flags: suspend (server: OpenCodeServer) -> Set<ServerFlag> = { emptySet() },
) {
    @Serializable
    private data class RunBody(val run: BoardTask.Run?)

    @Serializable
    private data class CommentBody(val body: String)

    companion object Key : DependencyKey<BoardClient> {
        internal val notStubbed = OpenCodeClientError("Not stubbed")

        private const val TASK = "/api/experimental/task"
        private const val BOARD = "/api/experimental/board"
        private const val BLOB = "/api/experimental/blob"

        override val testValue: BoardClient get() = BoardClient()

        override val liveValue: BoardClient = BoardClient(
            tasks = { featureList(TASK, server = it) },
            task = { server, id -> data("GET", "$TASK/$id", server = server) },
            create = { server, task -> data("POST", TASK, body = encodedBody(task, "task"), timeout = 30.seconds, server = server) },
            update = { server, id, change -> data("PATCH", "$TASK/$id", body = jsonBody(change.json()), timeout = 30.seconds, server = server) },
            delete = { server, id -> act("DELETE", "$TASK/$id", server = server) },
            start = { server, id, run -> act("POST", "$TASK/$id/start", body = encodedBody(RunBody(run)), server = server) },
            approve = { server, id -> act("POST", "$TASK/$id/approve", server = server) },
            stop = { server, id -> act("POST", "$TASK/$id/stop", server = server) },
            describe = { server, id -> act("POST", "$TASK/$id/describe", server = server) },
            comments = { server, id -> data("GET", "$TASK/$id/comment", server = server) },
            addComment = { server, id, body -> act("POST", "$TASK/$id/comment", body = encodedBody(CommentBody(body), "comment"), server = server) },
            deleteComment = { server, id, comment -> act("DELETE", "$TASK/$id/comment/$comment", server = server) },
            attachments = { server, id -> data("GET", "$TASK/$id/attachment", server = server) },
            attach = { server, id, upload -> act("POST", "$TASK/$id/attachment", body = encodedBody(upload, "attachment"), server = server) },
            deleteAttachment = { server, id, attachment -> act("DELETE", "$TASK/$id/attachment/$attachment", server = server) },
            upload = { server, data, name, mime -> uploadBlob(BLOB, data, name, mime, server) },
            blob = { server, id -> perform("$BLOB/$id/content", timeout = 60.seconds, server = server).data },
            settings = { featureList("$BOARD/settings", server = it) },
            updateSettings = { server, change -> data("PATCH", "$BOARD/settings", body = jsonBody(change.json()), timeout = 30.seconds, server = server) },
            connections = { featureList("$BOARD/git-host", server = it) },
            addConnection = { server, connection ->
                act("POST", "$BOARD/git-host", body = encodedBody(connection, "connection"), timeout = 45.seconds, server = server)
            },
            updateConnection = { server, id, change ->
                act("PATCH", "$BOARD/git-host/$id", body = encodedBody(change, "connection"), timeout = 45.seconds, server = server)
            },
            deleteConnection = { server, id -> act("DELETE", "$BOARD/git-host/$id", server = server) },
            issues = { server, query -> data("GET", "$BOARD/issue", query = query.items, timeout = 45.seconds, server = server) },
            // Copies the issue's comments, images and files before it answers.
            importIssue = { server, issue ->
                act("POST", "$BOARD/issue/import", body = encodedBody(issue, "issue"), timeout = 600.seconds, server = server)
            },
            flags = { server ->
                val flags = featureList<Map<String, Boolean>>("/api/experimental/flag", server = server)
                ServerFlag.entries.filterTo(mutableSetOf()) { flags[it.rawValue] == true }
            },
        )
    }
}

/** The project has no repository to import issues from. */
val OpenCodeClientError.isRepositoryMissing: Boolean get() = answer?.tag == "TaskRepositoryError"

/** The page, task or project is gone. */
val OpenCodeClientError.isNotFound: Boolean get() = statusCode == 404 && answer != null

/** The refusal in the server's words, which say what to fix. */
val OpenCodeClientError.explanation: String get() = answer?.message ?: message
