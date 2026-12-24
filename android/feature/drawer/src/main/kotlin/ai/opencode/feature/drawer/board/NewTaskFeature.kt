package ai.opencode.feature.drawer.board

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.log.AppLog
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.server.BoardClient
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.BoardUpload
import ai.opencode.server.model.NewBoardTask
import ai.opencode.server.model.OpenCodeModelCatalog
import ai.opencode.server.model.OpenCodeModelRef

/** New Task: a project, a title and notes, which an agent can turn into a functional description. */
class NewTaskFeature : Reducer<NewTaskFeature.State, NewTaskFeature.Action> {
    data class State(
        val server: OpenCodeServer,
        val choices: List<ProjectChoice>,
        val projectID: String? = choices.firstOrNull()?.id,
        val title: String = "",
        val notes: String = "",
        val kind: BoardTask.Kind? = null,
        val model: OpenCodeModelRef? = null,
        /** An agent writes the functional description from the notes. */
        val describes: Boolean = true,
        val models: ModelChoices = ModelChoices(),
        val files: List<BoardUpload> = emptyList(),
        val uploads: Int = 0,
        val insertion: MarkdownInsertion? = null,
        val isCreating: Boolean = false,
        val error: String? = null,
        /** The task exists; the form closes. */
        val created: BoardTask? = null,
    ) {
        val project: ProjectChoice? get() = choices.firstOrNull { it.id == projectID }
        val canCreate: Boolean get() = project != null && !isCreating && uploads == 0 && title.isNotBlank()
        val hasContent: Boolean get() = title.isNotEmpty() || notes.isNotEmpty() || files.isNotEmpty()

        /** The files the notes still name: one whose reference was deleted stays off the task. */
        val referencedFiles: List<BoardUpload> get() = files.filter { "attachments/${it.blobID}/" in notes }
    }

    sealed interface Action {
        data object Appeared : Action
        data class ModelsLoaded(val result: Result<OpenCodeModelCatalog>) : Action
        data class ProjectPicked(val id: String) : Action
        data class TitleChanged(val text: String) : Action
        data class NotesChanged(val text: String) : Action
        data class KindPicked(val kind: BoardTask.Kind?) : Action
        data class ModelPicked(val model: OpenCodeModelRef?) : Action
        data class DescribesChanged(val on: Boolean) : Action
        data class FilePicked(val file: BoardFile) : Action
        data class FileUploaded(val result: Result<BoardUpload>) : Action
        data object CreateTapped : Action
        data class CreateFinished(val result: Result<BoardTask>) : Action
        data object ErrorDismissed : Action
    }

    private val board by Dependency(BoardClient)
    private val openCodeClient by Dependency(OpenCodeClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        return when (action) {
            Action.Appeared -> {
                val client = openCodeClient
                if (state.models.models.isNotEmpty()) Reduced(state)
                else Reduced(state, request(Action::ModelsLoaded) { client.modelCatalog(server, null) })
            }

            is Action.ModelsLoaded -> Reduced(action.result.fold({ state.copy(models = ModelChoices(it.models)) }, { state }))
            is Action.ProjectPicked -> Reduced(state.copy(projectID = action.id))
            is Action.TitleChanged -> Reduced(state.copy(title = action.text))
            is Action.NotesChanged -> Reduced(state.copy(notes = action.text))
            is Action.KindPicked -> Reduced(state.copy(kind = action.kind))
            is Action.ModelPicked -> Reduced(state.copy(model = action.model))
            is Action.DescribesChanged -> Reduced(state.copy(describes = action.on))

            is Action.FilePicked -> {
                val client = board
                val file = action.file
                Reduced(
                    state.copy(uploads = state.uploads + 1, error = null),
                    request(Action::FileUploaded) { client.upload(server, file.data, file.name, file.mime) },
                )
            }

            is Action.FileUploaded -> {
                val next = state.copy(uploads = maxOf(0, state.uploads - 1))
                Reduced(
                    action.result.fold(
                        onSuccess = { next.copy(files = next.files + it, insertion = MarkdownInsertion.after(next.insertion, it.markdown)) },
                        onFailure = {
                            haptics.play(Haptic.error)
                            next.copy(error = it.workspaceError().summary(localized(R.string.drawer_board_upload_failed)))
                        },
                    ),
                )
            }

            Action.CreateTapped -> create(state)

            is Action.CreateFinished -> {
                val next = state.copy(isCreating = false)
                Reduced(
                    action.result.fold(
                        onSuccess = { next.copy(created = it) },
                        onFailure = {
                            haptics.play(Haptic.error)
                            next.copy(error = it.workspaceError().summary(localized(R.string.drawer_board_create_failed)))
                        },
                    ),
                )
            }

            Action.ErrorDismissed -> Reduced(state.copy(error = null))
        }
    }

    private fun create(state: State): Reduced<State, Action> {
        val project = state.project
        if (!state.canCreate || project == null) return Reduced(state)
        haptics.play(Haptic.confirm)
        val client = board
        val server = state.server
        val files = state.referencedFiles
        val describes = state.describes
        val task = NewBoardTask(
            project = project.registeredID,
            directory = if (project.registeredID == null) project.directory else null,
            title = state.title.trim(),
            description = state.notes.trim().ifEmpty { null },
            kind = state.kind,
            model = state.model,
            // The agent reads the files too, so with some it's asked once they're on the task.
            describe = if (describes && files.isEmpty()) true else null,
        )
        return Reduced(
            state.copy(isCreating = true, error = null),
            request(Action::CreateFinished) {
                val created = client.create(server, task)
                // The task is made: a file that fails never makes it again.
                for (file in files) {
                    logging("Task file not attached") { client.attach(server, created.id, file) }
                }
                if (describes && files.isNotEmpty()) logging("Task description not asked for") { client.describe(server, created.id) }
                created
            },
        )
    }

    private suspend fun logging(failure: String, work: suspend () -> Unit) {
        try {
            work()
        } catch (error: OpenCodeClientError) {
            AppLog.network.notice { "$failure: ${error.logSummary}" }
        }
    }
}
