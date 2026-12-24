package ai.opencode.server.model

import ai.opencode.server.internal.ElementSerializer
import ai.opencode.server.internal.WireJson
import ai.opencode.server.internal.bool
import ai.opencode.server.internal.obj
import ai.opencode.server.internal.opt
import ai.opencode.server.internal.percentEncodePath
import ai.opencode.server.internal.req
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant

/**
 * A change to a field the server treats three ways: absent keeps it, `null` clears it, a value
 * replaces it (`PATCH` bodies of the board, projects and settings routes).
 */
sealed interface FieldChange<out T> {
    data object Keep : FieldChange<Nothing>
    data object Clear : FieldChange<Nothing>
    data class Set<T>(val value: T) : FieldChange<T>

    companion object {
        /** [value], or [Clear] when it's null. */
        fun <T : Any> of(value: T?): FieldChange<T> = if (value == null) Clear else Set(value)
    }
}

internal inline fun <T> JsonObjectBuilder.putChange(key: String, change: FieldChange<T>, encode: (T) -> JsonElement) {
    when (change) {
        FieldChange.Keep -> Unit
        FieldChange.Clear -> put(key, JsonNull)
        is FieldChange.Set -> put(key, encode(change.value))
    }
}

/** The `{created, updated}` milliseconds these routes put under `time`. */
@Serializable
data class RecordTime(val created: Double, val updated: Double) {
    val createdAt: Instant get() = Instant.ofEpochMilli(created.toLong())
    val updatedAt: Instant get() = Instant.ofEpochMilli(updated.toLong())
}

/**
 * A task on the board (`Task.Info`, `/api/experimental/task`): a title and description an agent
 * plans, implements, reviews and checks in a worktree of its own, until its pull request opens.
 */
@Suppress("EnumEntryName")
@Serializable
data class BoardTask(
    val id: String,
    /** The registered project it belongs to. */
    val project: String? = null,
    val projectID: String,
    val directory: String,
    val repositories: List<Repository> = emptyList(),
    val title: String,
    val description: String? = null,
    val kind: Kind? = null,
    val model: OpenCodeModelRef? = null,
    val status: Status,
    val stage: Stage? = null,
    val stages: Stages = Stages(),
    val position: Double = 0.0,
    val sessionID: String? = null,
    val worktree: String? = null,
    val source: Source? = null,
    val error: String? = null,
    val describe: Describe? = null,
    val sizing: Sizing? = null,
    val run: Run? = null,
    val plan: String? = null,
    val subtasks: List<Subtask> = emptyList(),
    val report: String? = null,
    val dependsOn: List<String> = emptyList(),
    val comments: Int = 0,
    val attachments: Int = 0,
    val usage: Usage? = null,
    val time: RecordTime,
) {
    enum class Kind { feature, improvement, bug }

    enum class Stage { plan, implement, review, qa }

    enum class StageState { pending, running, succeeded, failed }

    @Serializable
    data class Stages(
        val plan: StageState = StageState.pending,
        val implement: StageState = StageState.pending,
        val review: StageState = StageState.pending,
        val qa: StageState = StageState.pending,
    ) {
        operator fun get(stage: Stage): StageState = when (stage) {
            Stage.plan -> plan
            Stage.implement -> implement
            Stage.review -> review
            Stage.qa -> qa
        }
    }

    @Serializable
    enum class Status {
        todo,
        queued,
        running,
        publishing,
        done,
        failed,

        @SerialName("awaiting_plan")
        awaitingPlan,

        @SerialName("awaiting_publish")
        awaitingPublish,
    }

    /** How Start runs it: through every stage, or straight to the work. */
    enum class Run { orchestrated, direct }

    @Serializable
    data class Sizing(val mode: Mode, val by: Author, val detail: String? = null) {
        enum class Mode { direct, split }
        enum class Author { jev, planner }
    }

    @Serializable
    data class Subtask(
        val id: String,
        val title: String,
        val state: State,
        val sessionID: String? = null,
        val reviewSessionID: String? = null,
        val rounds: Int? = null,
        val commit: String? = null,
    ) {
        enum class State { pending, implementing, reviewing, succeeded, failed }
    }

    @Serializable
    data class Source(val host: IssueHost, val project: String, val number: Int, val url: String) {
        /** How its host writes the issue: `owner/repo#12`, or Jira's `ABC-12`. */
        val reference: String
            get() = host.issueReference(project, number).let { if (host == IssueHost.jira) it else "$project$it" }
    }

    @Serializable
    data class Describe(val state: State, val error: String? = null) {
        enum class State { running, failed }
    }

    @Serializable
    data class Usage(val cost: Double, val tokens: Tokens) {
        @Serializable
        data class Tokens(
            val input: Double = 0.0,
            val output: Double = 0.0,
            val reasoning: Double = 0.0,
            val cache: Cache = Cache(),
        ) {
            val total: Double get() = input + output + reasoning + cache.read + cache.write
        }

        @Serializable
        data class Cache(val read: Double = 0.0, val write: Double = 0.0)
    }

    @Serializable
    data class PullRequest(
        val url: String,
        val number: Int? = null,
        val draft: Boolean? = null,
        /** Absent means GitHub. */
        val host: IssueHost? = null,
        val state: State? = null,
        val checks: Checks? = null,
        val changesRequested: Boolean? = null,
        val checkedAt: Double? = null,
        val needsAttention: Boolean? = null,
    ) {
        enum class State { open, merged, closed }
        enum class Checks { none, pending, passing, failing }

        val isOpen: Boolean get() = state == State.open
        val isMergeRequest: Boolean get() = host == IssueHost.gitlab

        /** How its host writes it: `#12`, or GitLab's `!12`. */
        val reference: String? get() = number?.let { if (isMergeRequest) "!$it" else "#$it" }
    }

    @Serializable
    data class Repository(
        val name: String,
        val directory: String,
        val projectID: String,
        val base: String? = null,
        val worktree: String? = null,
        val branch: String? = null,
        /** Whether the task changes it; null until the plan says. */
        val selected: Boolean? = null,
        val pullRequest: PullRequest? = null,
    )
}

/** Where issues and repositories are hosted. */
@Suppress("EnumEntryName")
enum class IssueHost(val title: String) {
    github("GitHub"),
    gitlab("GitLab"),
    jira("Jira"),
    ;

    fun issueReference(project: String, number: Int): String = if (this == jira) "$project-$number" else "#$number"
}

@Suppress("EnumEntryName")
enum class BoardAuthor { user, agent, jev, external }

@Serializable
data class BoardComment(
    val id: String,
    val taskID: String,
    val author: BoardAuthor,
    val authorName: String? = null,
    val sessionID: String? = null,
    val body: String,
    val time: RecordTime,
)

@Serializable
data class BoardAttachment(
    val id: String,
    val taskID: String,
    val blobID: String,
    val name: String,
    val mime: String,
    val size: Long,
    val author: BoardAuthor,
    val time: Time,
) {
    @Serializable
    data class Time(val created: Double)

    val isImage: Boolean get() = mime.startsWith("image/")
}

/** A blob uploaded for a task, before or as it's attached. */
@Serializable
data class BoardUpload(val blobID: String, val name: String, val mime: String) {
    /** How task Markdown refers to it; the server resolves the same path. */
    val markdown: String
        get() {
            val link = "[$name](attachments/$blobID/${percentEncodePath(name, keepSlash = false)})"
            return if (mime.startsWith("image/")) "!$link" else link
        }
}

@Serializable
data class NewBoardTask(
    /** The registered project; without one, [directory] finds the repository. */
    val project: String? = null,
    val directory: String? = null,
    val title: String,
    val description: String? = null,
    val kind: BoardTask.Kind? = null,
    val model: OpenCodeModelRef? = null,
    val describe: Boolean? = null,
    val dependsOn: List<String>? = null,
)

data class BoardTaskChange(
    val title: String? = null,
    val description: String? = null,
    val kind: FieldChange<BoardTask.Kind> = FieldChange.Keep,
    val model: FieldChange<OpenCodeModelRef> = FieldChange.Keep,
    val dependsOn: List<String>? = null,
) {
    internal fun json(): JsonObject = buildJsonObject {
        title?.let { put("title", JsonPrimitive(it)) }
        description?.let { put("description", JsonPrimitive(it)) }
        putChange("kind", kind) { JsonPrimitive(it.name) }
        putChange("model", model, OpenCodeModelRef::json)
        dependsOn?.let { ids -> put("dependsOn", JsonArray(ids.map(::JsonPrimitive))) }
    }
}

internal fun OpenCodeModelRef.json(): JsonElement = WireJson.encodeToJsonElement(OpenCodeModelRef.serializer(), this)

/** The agents whose model the board, or one project, chooses. */
@Suppress("EnumEntryName")
enum class BoardRole {
    orchestrator, plan, implement, review, qa, describe, wiki;

    val field: String get() = "${name}Model"
}

/** Models by role, coded as the server's `planModel`, `qaModel`, … fields. */
@Serializable(with = RoleModelsSerializer::class)
data class RoleModels(val models: Map<BoardRole, OpenCodeModelRef> = emptyMap()) {
    operator fun get(role: BoardRole): OpenCodeModelRef? = models[role]
}

internal fun roleModels(element: JsonElement): RoleModels {
    val fields = element.obj()
    return RoleModels(
        buildMap {
            for (role in BoardRole.entries) {
                fields.opt(role.field) { WireJson.decodeFromJsonElement(OpenCodeModelRef.serializer(), it) }?.let { put(role, it) }
            }
        },
    )
}

internal object RoleModelsSerializer : ElementSerializer<RoleModels>(
    decode = ::roleModels,
    encode = { roles -> JsonObject(roles.models.entries.associate { (role, model) -> role.field to model.json() }) },
)

/** One role's new model; a null [model] clears it. */
data class RoleModelChange(val role: BoardRole, val model: OpenCodeModelRef?) {
    internal fun json(): JsonObject = buildJsonObject { putChange(role.field, FieldChange.of(model), OpenCodeModelRef::json) }
}

@Suppress("EnumEntryName")
@Serializable(with = BoardSettingsSerializer::class)
data class BoardSettings(
    val models: RoleModels = RoleModels(),
    val autonomy: Autonomy = Autonomy.off,
    val autoApprovePlan: Boolean = false,
    val autoPublish: Boolean = false,
    /** Whether a key is saved. The key itself is never sent back. */
    val hasJevKey: Boolean = false,
) {
    /** How sure Jev must be to answer or approve. */
    @Serializable
    enum class Autonomy { off, cautious, balanced, high }
}

internal object BoardSettingsSerializer : ElementSerializer<BoardSettings>(
    decode = { element ->
        val fields = element.obj()
        BoardSettings(
            models = roleModels(element),
            autonomy = fields.req("autonomy") { WireJson.decodeFromJsonElement(BoardSettings.Autonomy.serializer(), it) },
            autoApprovePlan = fields.req("autoApprovePlan") { it.bool() },
            autoPublish = fields.req("autoPublish") { it.bool() },
            hasJevKey = fields.req("jevKey") { it.bool() },
        )
    },
    encode = { error("Board settings are only read whole") },
)

/** One change to the board's settings, sent alone so two never undo each other. */
sealed interface BoardSettingsChange {
    data class Model(val role: BoardRole, val model: OpenCodeModelRef?) : BoardSettingsChange
    data class Autonomy(val value: BoardSettings.Autonomy) : BoardSettingsChange
    data class AutoApprovePlan(val value: Boolean) : BoardSettingsChange
    data class AutoPublish(val value: Boolean) : BoardSettingsChange

    /** Null removes the saved key. */
    data class JevKey(val value: String?) : BoardSettingsChange {
        override fun toString(): String = "JevKey(${if (value == null) "removed" else "set"})"
    }
}

internal fun BoardSettingsChange.json(): JsonObject = when (this) {
    is BoardSettingsChange.Model -> RoleModelChange(role, model).json()
    is BoardSettingsChange.Autonomy -> buildJsonObject { put("autonomy", JsonPrimitive(value.name)) }
    is BoardSettingsChange.AutoApprovePlan -> buildJsonObject { put("autoApprovePlan", JsonPrimitive(value)) }
    is BoardSettingsChange.AutoPublish -> buildJsonObject { put("autoPublish", JsonPrimitive(value)) }
    is BoardSettingsChange.JevKey -> buildJsonObject { putChange("jevKey", FieldChange.of(value), ::JsonPrimitive) }
}

/** A saved GitHub, GitLab or Jira connection. The token is never sent back. */
@Serializable
data class GitHostConnection(
    val id: String,
    val provider: IssueHost,
    val name: String,
    val url: String,
    val username: String,
)

@Serializable
data class NewGitHostConnection(
    val provider: IssueHost,
    val name: String,
    val url: String,
    /** The Atlassian account the token belongs to; Jira only. */
    val email: String? = null,
    val token: String,
) {
    override fun toString(): String = "NewGitHostConnection(provider=$provider)"
}

@Serializable
data class GitHostConnectionChange(val name: String? = null, val token: String? = null) {
    override fun toString(): String = "GitHostConnectionChange(name=${name != null}, token=${token != null})"
}

@Serializable
data class BoardIssue(
    val number: Int,
    val title: String,
    val url: String,
    val labels: List<String> = emptyList(),
    val author: String? = null,
    val comments: Int? = null,
    /** The task it was already imported to. */
    val taskID: String? = null,
)

@Serializable
data class BoardIssuePage(
    val host: IssueHost,
    val project: String,
    val issues: List<BoardIssue>,
    /** Only on the first page. */
    val labels: List<String> = emptyList(),
    val more: Boolean,
)

data class BoardIssueQuery(
    val directory: String,
    val project: String? = null,
    /** The registered project's task provider instead of the repository. */
    val tracker: Boolean = false,
    val search: String = "",
    val label: String? = null,
    val assigned: Boolean = false,
    val page: Int = 1,
) {
    internal val items: List<Pair<String, String>>
        get() = buildList {
            add("directory" to directory)
            project?.let { add("project" to it) }
            search.trim().takeIf { it.isNotEmpty() }?.let { add("search" to it) }
            label?.let { add("label" to it) }
            if (assigned) add("assigned" to "true")
            if (tracker) add("tracker" to "true")
            if (page > 1) add("page" to "$page")
        }
}

@Serializable
data class BoardIssueImport(
    val project: String? = null,
    val directory: String,
    val tracker: Boolean? = null,
    val number: Int,
)
