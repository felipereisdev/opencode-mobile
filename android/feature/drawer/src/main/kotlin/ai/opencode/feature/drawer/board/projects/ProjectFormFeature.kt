package ai.opencode.feature.drawer.board.projects

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.board.request
import ai.opencode.feature.drawer.board.summary
import ai.opencode.feature.drawer.board.workspaceError
import ai.opencode.server.BoardClient
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.RegisteredProjectClient
import ai.opencode.server.model.FieldChange
import ai.opencode.server.model.GitHostConnection
import ai.opencode.server.model.HostedProject
import ai.opencode.server.model.IssueHost
import ai.opencode.server.model.ProjectMark
import ai.opencode.server.model.RegisteredProject
import ai.opencode.server.model.RegisteredProjectInput
import ai.opencode.server.model.RepositoryInspection

/**
 * A project's form, new or saved: its name, its repositories, the branch tasks start from in each,
 * and where its issues are.
 */
class ProjectFormFeature : Reducer<ProjectFormFeature.State, ProjectFormFeature.Action> {
    /** One repository of the form. */
    data class Entry(
        val id: Int,
        val directory: String,
        val name: String = ProjectMark.folderName(directory),
        val folder: Folder = Folder.Reading,
        val base: String? = null,
        val source: Source = Source.Origin,
        val saved: RegisteredProject.Repository? = null,
    ) {
        sealed interface Folder {
            data object Reading : Folder
            data class Read(val inspection: RepositoryInspection) : Folder
            data class Failed(val message: String) : Folder
        }

        /** The repository on a git host its issues and pull requests are of. */
        sealed interface Source {
            /** The one `origin` points at. */
            data object Origin : Source

            /** One the person writes, on a saved host. */
            data class Chosen(val connectionID: String, val project: String) : Source
        }

        constructor(id: Int, saved: RegisteredProject.Repository) : this(
            id = id,
            directory = saved.directory,
            name = saved.name,
            base = saved.base,
            source = saved.source?.let { Source.Chosen(it.connectionID, it.project) } ?: Source.Origin,
            saved = saved,
        )

        val inspection: RepositoryInspection? get() = (folder as? Folder.Read)?.inspection

        val chosen: HostedProject?
            get() {
                val source = source as? Source.Chosen ?: return null
                val path = source.project.trim()
                return if (path.isEmpty() || source.connectionID.isEmpty()) null else HostedProject(source.connectionID, path)
            }

        /** As the server has it, so its folder needn't be there to save. */
        val isUntouched: Boolean get() = saved != null && saved.base == base && saved.source == chosen
        val isReady: Boolean get() = inspection != null || isUntouched

        val input: RegisteredProjectInput.Repository
            get() = RegisteredProjectInput.Repository(directory, base, if (isUntouched) FieldChange.Keep else FieldChange.of(chosen))
    }

    /** What the Provider menu shows for the project's task provider. */
    sealed interface ProviderChoice {
        data object None : ProviderChoice
        data class Provider(val host: IssueHost) : ProviderChoice
        data object Removed : ProviderChoice
        data object Unread : ProviderChoice
    }

    data class State(
        val server: OpenCodeServer,
        /** Null adds a project. */
        val projectID: String? = null,
        val name: String = "",
        val description: String = "",
        val entries: List<Entry> = emptyList(),
        val tracker: HostedProject? = null,
        val savedTracker: HostedProject? = null,
        /** Null until the server's saved connections have been read. */
        val connections: List<GitHostConnection>? = null,
        val isSaving: Boolean = false,
        val error: String? = null,
        val saved: RegisteredProject? = null,
        val nextID: Int = entries.size,
    ) {
        constructor(server: OpenCodeServer, project: RegisteredProject) : this(
            server = server,
            projectID = project.id,
            name = project.name,
            description = project.description.orEmpty(),
            entries = project.repositories.mapIndexed { index, repository -> Entry(index, repository) },
            tracker = project.tracker,
            savedTracker = project.tracker,
        )

        /** What a new project is called when no name is written. */
        val suggestedName: String? get() = entries.firstOrNull()?.name

        val canSave: Boolean
            get() = !isSaving && (projectID == null || name.isNotBlank()) && tracker?.project?.isBlank() != true &&
                entries.isNotEmpty() && entries.all { it.isReady }

        val hasReadConnections: Boolean get() = connections != null
        val gitHosts: List<GitHostConnection> get() = connections.orEmpty().filter { it.provider != IssueHost.jira }

        /** Providers that have at least one saved connection, in menu order. */
        val trackerProviders: List<IssueHost>
            get() {
                val saved = connections ?: return emptyList()
                return IssueHost.entries.filter { provider -> saved.any { it.provider == provider } }
            }

        val trackerConnection: GitHostConnection?
            get() = tracker?.let { linked -> connections?.firstOrNull { it.id == linked.connectionID } }

        val trackerProvider: IssueHost? get() = trackerConnection?.provider

        /** Saved accounts of the linked tracker's provider. */
        val trackerAccounts: List<GitHostConnection>
            get() {
                val provider = trackerProvider ?: return emptyList()
                return connections.orEmpty().filter { it.provider == provider }
            }

        /** What the Provider menu currently shows. */
        val trackerChoice: ProviderChoice
            get() = when {
                tracker == null -> ProviderChoice.None
                !hasReadConnections -> ProviderChoice.Unread
                else -> trackerProvider?.let(ProviderChoice::Provider) ?: ProviderChoice.Removed
            }

        /** Linked to a connection that is no longer among the ones read from the server. */
        val isTrackerRemoved: Boolean get() = trackerChoice == ProviderChoice.Removed

        /** Connections were read, none is saved, and nothing is linked. */
        val hasNoConnections: Boolean get() = connections != null && connections.isEmpty() && tracker == null

        val input: RegisteredProjectInput
            get() {
                val tracker = tracker?.let { it.copy(project = it.project.trim()) }
                return RegisteredProjectInput(
                    name = name.trim(),
                    description = description.trim(),
                    repositories = entries.map { it.input },
                    tracker = if (tracker == savedTracker) FieldChange.Keep else FieldChange.of(tracker),
                )
            }
    }

    sealed interface Action {
        data object Appeared : Action
        data class ConnectionsLoaded(val result: Result<List<GitHostConnection>>) : Action
        data class NameChanged(val text: String) : Action
        data class DescriptionChanged(val text: String) : Action
        data class FolderPicked(val directory: String) : Action
        data class Inspected(val id: Int, val result: Result<RepositoryInspection>) : Action
        data class RetryTapped(val id: Int) : Action
        data class RemoveTapped(val id: Int) : Action
        data class BasePicked(val id: Int, val branch: String) : Action
        data class HostPicked(val id: Int, val connectionID: String) : Action
        data class SourceEdited(val id: Int, val project: String) : Action
        data class OriginTapped(val id: Int) : Action
        data class TrackerProviderPicked(val provider: IssueHost?) : Action
        data class TrackerAccountPicked(val connectionID: String) : Action
        data class TrackerEdited(val project: String) : Action
        data object SaveTapped : Action
        data class SaveFinished(val result: Result<RegisteredProject>) : Action
        data object ErrorDismissed : Action
    }

    private val registry by Dependency(RegisteredProjectClient)
    private val board by Dependency(BoardClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        when (action) {
            Action.Appeared -> {
                val client = board
                val reads = state.entries.filter { it.folder == Entry.Folder.Reading }.map { inspect(it, server) }
                val connections = request(Action::ConnectionsLoaded) { client.connections(server) }
                return Reduced(state, Effect.merge(*(reads + connections).toTypedArray()))
            }
            is Action.ConnectionsLoaded -> return Reduced(
                action.result.fold(
                    onSuccess = { state.copy(connections = it) },
                    onFailure = { state },
                ),
            )
            is Action.Inspected -> return Reduced(inspected(state, action.id, action.result))
            is Action.SaveFinished -> return Reduced(
                action.result.fold(
                    onSuccess = { state.copy(isSaving = false, saved = it) },
                    onFailure = {
                        haptics.play(Haptic.error)
                        state.copy(isSaving = false, error = it.workspaceError().summary(localized(R.string.drawer_projects_save_failed)))
                    },
                ),
            )
            else -> Unit
        }
        // What is being saved stays as it was sent.
        if (state.isSaving) return Reduced(state)
        return when (action) {
            is Action.NameChanged -> Reduced(state.copy(name = action.text))
            is Action.DescriptionChanged -> Reduced(state.copy(description = action.text))

            is Action.FolderPicked -> {
                val entry = Entry(state.nextID, action.directory)
                Reduced(state.copy(entries = state.entries + entry, nextID = state.nextID + 1, error = null), inspect(entry, server))
            }

            is Action.RetryTapped -> {
                val entry = state.entries.firstOrNull { it.id == action.id } ?: return Reduced(state)
                Reduced(edit(state, action.id) { it.copy(folder = Entry.Folder.Reading) }, inspect(entry, server))
            }

            is Action.RemoveTapped -> Reduced(state.copy(entries = state.entries.filter { it.id != action.id }, error = null))

            is Action.BasePicked -> Reduced(edit(state, action.id) { it.copy(base = action.branch) })

            is Action.HostPicked -> Reduced(
                edit(state, action.id) { entry ->
                    val source = entry.source
                    val detected = entry.inspection?.detected
                    entry.copy(
                        source = when {
                            source is Entry.Source.Chosen -> source.copy(connectionID = action.connectionID)
                            // Writing starts from the repository `origin` points at.
                            detected != null -> Entry.Source.Chosen(detected.connectionID, detected.project)
                            else -> Entry.Source.Chosen(action.connectionID, "")
                        },
                    )
                },
            )

            is Action.SourceEdited -> Reduced(
                edit(state, action.id) { entry ->
                    (entry.source as? Entry.Source.Chosen)?.let { entry.copy(source = it.copy(project = action.project)) } ?: entry
                },
            )

            is Action.OriginTapped -> Reduced(edit(state, action.id) { it.copy(source = Entry.Source.Origin) })

            is Action.TrackerProviderPicked -> when (val provider = action.provider) {
                null -> Reduced(state.copy(tracker = null))
                state.trackerProvider -> Reduced(state)
                else -> {
                    val first = state.connections.orEmpty().firstOrNull { it.provider == provider } ?: return Reduced(state)
                    Reduced(state.copy(tracker = HostedProject(first.id, "")))
                }
            }

            is Action.TrackerAccountPicked -> {
                val tracker = state.tracker ?: return Reduced(state)
                Reduced(state.copy(tracker = tracker.copy(connectionID = action.connectionID)))
            }

            is Action.TrackerEdited -> Reduced(state.copy(tracker = state.tracker?.copy(project = action.project)))
            Action.ErrorDismissed -> Reduced(state.copy(error = null))

            Action.SaveTapped -> {
                if (!state.canSave) return Reduced(state)
                haptics.play(Haptic.confirm)
                val client = registry
                val input = state.input
                val id = state.projectID
                Reduced(
                    state.copy(isSaving = true, error = null),
                    request(Action::SaveFinished) { if (id != null) client.update(server, id, input) else client.create(server, input) },
                )
            }

            Action.Appeared, is Action.ConnectionsLoaded, is Action.Inspected, is Action.SaveFinished -> Reduced(state)
        }
    }

    private fun edit(state: State, id: Int, change: (Entry) -> Entry): State =
        state.copy(entries = state.entries.map { if (it.id == id) change(it) else it })

    private fun inspected(state: State, id: Int, result: Result<RepositoryInspection>): State {
        if (state.entries.none { it.id == id }) return state
        val inspection = result.getOrElse { error ->
            val message = error.workspaceError().summary(localized(R.string.drawer_projects_folder_failed))
            return edit(state, id) { it.copy(folder = Entry.Folder.Failed(message)) }
        }
        val isRepeated = state.entries.any {
            it.id != id && (it.inspection?.projectID ?: it.saved?.projectID ?: it.directory) == inspection.projectID
        }
        if (isRepeated) {
            haptics.play(Haptic.warning)
            return state.copy(
                entries = state.entries.filter { it.id != id },
                error = localized(R.string.drawer_projects_repeated, inspection.name),
            )
        }
        return edit(state, id) { entry ->
            entry.copy(
                directory = inspection.directory,
                name = if (entry.saved == null) inspection.name else entry.name,
                // The branch saved with the project stays, whatever the folder suggests.
                base = entry.base ?: inspection.base,
                folder = Entry.Folder.Read(inspection),
            )
        }
    }

    private fun inspect(entry: Entry, server: OpenCodeServer): Effect<Action> {
        val client = registry
        return request({ Action.Inspected(entry.id, it) }) { client.inspect(server, entry.directory) }
    }
}
