package ai.opencode.server.model

import ai.opencode.server.internal.WireJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** A repository on a saved git host, or a Jira project on a saved Jira. */
@Serializable
data class HostedProject(
    val connectionID: String,
    /** `owner/repo`, or a Jira project's key. */
    val project: String,
)

/**
 * A project registered on the server (`/api/experimental/registered-project`): a name and the
 * repositories that make it up. [OpenCodeProject] is one checkout, found from any folder a session
 * opens.
 */
@Serializable
data class RegisteredProject(
    val id: String,
    val name: String,
    val description: String? = null,
    val repositories: List<Repository>,
    val tracker: HostedProject? = null,
    val models: RoleModels = RoleModels(),
    val time: RecordTime,
) {
    @Serializable
    data class Repository(
        val directory: String,
        val projectID: String,
        val name: String,
        /** The branch tasks start from. */
        val base: String? = null,
        /** The repository chosen on a git host; null follows `origin`. */
        val source: HostedProject? = null,
    )
}

data class RegisteredProjectInput(
    val name: String? = null,
    val description: String? = null,
    val repositories: List<Repository>? = null,
    val tracker: FieldChange<HostedProject> = FieldChange.Keep,
    val models: RoleModelChange? = null,
) {
    data class Repository(
        val directory: String,
        val base: String? = null,
        /** Kept for a repository that didn't change: the server checks a new one against its host. */
        val source: FieldChange<HostedProject> = FieldChange.Keep,
    )

    internal fun json(): JsonObject = buildJsonObject {
        name?.let { put("name", JsonPrimitive(it)) }
        description?.let { put("description", JsonPrimitive(it)) }
        repositories?.let { list ->
            put(
                "repositories",
                JsonArray(
                    list.map { repository ->
                        buildJsonObject {
                            put("directory", JsonPrimitive(repository.directory))
                            repository.base?.let { put("base", JsonPrimitive(it)) }
                            putChange("source", repository.source, ::hosted)
                        }
                    },
                ),
            )
        }
        putChange("tracker", tracker, ::hosted)
        models?.let { put("models", it.json()) }
    }

    private fun hosted(project: HostedProject) = WireJson.encodeToJsonElement(HostedProject.serializer(), project)
}

/** What a folder holds, read before it's registered. */
@Serializable
data class RepositoryInspection(
    val directory: String,
    val projectID: String,
    val name: String,
    val git: Boolean,
    /** The suggested one first, then the most recently changed. */
    val branches: List<String> = emptyList(),
    val base: String? = null,
    /** The repository `origin` points at, when its host is saved. */
    val detected: HostedProject? = null,
)
