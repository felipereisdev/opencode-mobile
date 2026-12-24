package ai.opencode.server

import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.server.live.act
import ai.opencode.server.live.data
import ai.opencode.server.live.featureList
import ai.opencode.server.live.jsonBody
import ai.opencode.server.model.RegisteredProject
import ai.opencode.server.model.RegisteredProjectInput
import ai.opencode.server.model.RepositoryInspection
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.seconds

/** The projects registered on the server (`/api/experimental/registered-project`). */
class RegisteredProjectClient(
    val projects: suspend (server: OpenCodeServer) -> List<RegisteredProject> = { emptyList() },
    val create: suspend (server: OpenCodeServer, input: RegisteredProjectInput) -> RegisteredProject = { _, _ -> throw BoardClient.notStubbed },
    val update: suspend (server: OpenCodeServer, id: String, input: RegisteredProjectInput) -> RegisteredProject = { _, _, _ -> throw BoardClient.notStubbed },
    val delete: suspend (server: OpenCodeServer, id: String) -> Unit = { _, _ -> },
    val inspect: suspend (server: OpenCodeServer, directory: String) -> RepositoryInspection = { _, _ -> throw BoardClient.notStubbed },
    /** The folder that holds every repository of the project, for a session that works on them all. */
    val folder: suspend (server: OpenCodeServer, id: String) -> String = { _, _ -> throw BoardClient.notStubbed },
) {
    /** The folder a session on [project] works in: its repository's, or the one the server makes to hold several. */
    suspend fun sessionFolder(server: OpenCodeServer, project: RegisteredProject): String =
        project.repositories.singleOrNull()?.directory ?: folder(server, project.id)

    @Serializable
    private data class Folder(val directory: String)

    companion object Key : DependencyKey<RegisteredProjectClient> {
        private const val BASE = "/api/experimental/registered-project"

        override val testValue: RegisteredProjectClient get() = RegisteredProjectClient()

        override val liveValue: RegisteredProjectClient = RegisteredProjectClient(
            projects = { featureList(BASE, server = it) },
            create = { server, input -> data("POST", BASE, body = jsonBody(input.json()), timeout = 45.seconds, server = server) },
            update = { server, id, input -> data("PATCH", "$BASE/$id", body = jsonBody(input.json()), timeout = 45.seconds, server = server) },
            delete = { server, id -> act("DELETE", "$BASE/$id", server = server) },
            inspect = { server, directory ->
                data("GET", "$BASE/inspect", query = listOf("directory" to directory), timeout = 30.seconds, server = server)
            },
            folder = { server, id -> data<Folder>("POST", "$BASE/$id/folder", timeout = 45.seconds, server = server).directory },
        )
    }
}
