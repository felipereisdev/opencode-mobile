package ai.opencode.feature.drawer.board

import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.HostedProject
import ai.opencode.server.model.OpenCodeProject
import ai.opencode.server.model.ProjectMark
import ai.opencode.server.model.RegisteredProject

/**
 * A project a task, an import or a wiki can be of: a registered one, or, on a server that registers
 * none, one of its checkouts.
 */
data class ProjectChoice(
    /** Null for a checkout no project registers. */
    val registeredID: String?,
    val name: String,
    val repositories: List<Repository>,
    /** Where its issues are kept, besides its repositories. */
    val tracker: HostedProject? = null,
) {
    data class Repository(val directory: String, val projectID: String, val name: String)

    constructor(project: RegisteredProject) : this(
        registeredID = project.id,
        name = project.name,
        repositories = project.repositories.map { Repository(it.directory, it.projectID, it.name) },
        tracker = project.tracker,
    )

    constructor(project: OpenCodeProject) : this(
        registeredID = null,
        name = project.name,
        repositories = listOf(Repository(project.directory, project.id, ProjectMark.folderName(project.directory))),
    )

    val id: String get() = registeredID ?: directory

    /** The registered project's ID, or its checkout's on a server that registers none. */
    val wikiID: String? get() = registeredID ?: repositories.firstOrNull()?.projectID

    /** Its first repository's folder. */
    val directory: String get() = repositories.firstOrNull()?.directory.orEmpty()
}

/**
 * The projects the server registers and, for one that registers none, the checkouts it has sessions
 * in.
 */
data class ProjectDirectory(
    val registry: Registry = Registry.Unread,
    /** Home's projects, the one used last first. */
    val used: List<OpenCodeProject> = emptyList(),
) {
    sealed interface Registry {
        data object Unread : Registry
        data class Registered(val projects: List<RegisteredProject>) : Registry
        data object Unsupported : Registry
    }

    val registered: List<RegisteredProject> get() = (registry as? Registry.Registered)?.projects.orEmpty()

    val choices: List<ProjectChoice>
        get() = when (registry) {
            Registry.Unread -> emptyList()
            is Registry.Registered -> registry.projects.map(::ProjectChoice)
            Registry.Unsupported -> used.filter { !it.isHomeFolder }.map(::ProjectChoice)
        }

    /** The project of the checkout used last, else the first. */
    val preferred: ProjectChoice?
        get() {
            val choices = choices
            return used.firstNotNullOfOrNull { project ->
                choices.firstOrNull { choice -> choice.repositories.any { it.projectID == project.id } }
            } ?: choices.firstOrNull()
        }

    fun name(task: BoardTask): String =
        registered.firstOrNull { it.id == task.project }?.name
            ?: used.firstOrNull { it.id == task.projectID || it.directory == task.directory }?.name
            ?: ProjectMark.folderName(task.directory)

    /** Every project with a wiki of its own. */
    val wikis: List<ProjectChoice>
        get() = choices.filter { it.wikiID != null }.distinctBy { it.wikiID }

    fun reading(result: Result<List<RegisteredProject>>): ProjectDirectory = result.fold(
        onSuccess = { copy(registry = Registry.Registered(it)) },
        // What was read stays through a dropped connection.
        onFailure = { if ((it as? OpenCodeClientError)?.isUnsupported == true) copy(registry = Registry.Unsupported) else this },
    )
}
