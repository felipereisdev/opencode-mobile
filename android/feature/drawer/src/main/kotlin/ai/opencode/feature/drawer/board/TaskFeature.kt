package ai.opencode.feature.drawer.board

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.server.BoardClient
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.BoardAttachment
import ai.opencode.server.model.BoardComment
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.BoardTaskChange
import ai.opencode.server.model.BoardUpload
import ai.opencode.server.model.FieldChange
import ai.opencode.server.model.OpenCodeModelCatalog
import ai.opencode.server.model.OpenCodeModelRef

/**
 * One task's page: what it's doing, its description, plan, comments and files, and the actions on
 * it. It reads the board's list, which also has the tasks this one waits for.
 */
class TaskFeature : Reducer<TaskFeature.State, TaskFeature.Action> {
    @Suppress("EnumEntryName")
    enum class Tab { description, plan, comments, attachments }

    data class Draft(val title: String, val description: String)

    data class Thread(val comments: List<BoardComment>, val attachments: List<BoardAttachment>)

    data class State(
        val server: OpenCodeServer,
        val task: BoardTask,
        val projectName: String,
        /** The board's tasks, for the ones this one waits for. */
        val tasks: List<BoardTask> = emptyList(),
        val tab: Tab = Tab.description,
        val comments: List<BoardComment> = emptyList(),
        val attachments: List<BoardAttachment> = emptyList(),
        val threadLoaded: Boolean = false,
        val models: ModelChoices = ModelChoices(),
        val draft: Draft? = null,
        val isSaving: Boolean = false,
        val commentText: String = "",
        val isCommenting: Boolean = false,
        val uploads: Int = 0,
        val insertion: MarkdownInsertion? = null,
        val isBusy: Boolean = false,
        val busyItemIDs: Set<String> = emptySet(),
        val error: String? = null,
        val isGone: Boolean = false,
        val isConfirmingDelete: Boolean = false,
    ) {
        val trail: BoardTrail get() = task.trail(tasks)

        /** The titles of the tasks it waits for. */
        val dependencies: List<String> get() = task.dependsOn.mapNotNull { id -> tasks.firstOrNull { it.id == id }?.title }

        /** The project's other tasks, which this one can wait for. */
        val dependencyChoices: List<BoardTask>
            get() = tasks.filter { other ->
                other.id != task.id && other.project == task.project && (other.project != null || other.projectID == task.projectID) &&
                    (other.id in task.dependsOn || other.status != BoardTask.Status.done)
            }

        val canSaveDraft: Boolean get() = draft != null && !isSaving && uploads == 0 && draft.title.isNotBlank()
        val canComment: Boolean get() = !isCommenting && commentText.isNotBlank()
    }

    sealed interface Action {
        data object Appeared : Action
        data object Disappeared : Action
        data object Polled : Action
        data object ThreadPolled : Action
        data class TasksLoaded(val result: Result<List<BoardTask>>) : Action
        data class ThreadLoaded(val result: Result<Thread>) : Action
        data class ModelsLoaded(val result: Result<OpenCodeModelCatalog>) : Action
        data class TabPicked(val tab: Tab) : Action
        data class StartTapped(val run: BoardTask.Run) : Action
        data object PrimaryTapped : Action
        data object DescribeTapped : Action
        data class KindPicked(val kind: BoardTask.Kind?) : Action
        data class ModelPicked(val model: OpenCodeModelRef?) : Action
        data class DependencyToggled(val taskID: String) : Action
        data object EditTapped : Action
        data class DraftChanged(val draft: Draft) : Action
        data object EditCancelled : Action
        data object EditSaved : Action
        data class TaskUpdated(val failure: String, val result: Result<BoardTask>) : Action
        data class ActionFinished(val failure: String, val error: OpenCodeClientError?) : Action
        data class CommentChanged(val text: String) : Action
        data object CommentSent : Action
        data class CommentFinished(val error: OpenCodeClientError?) : Action
        data class CommentDeleted(val id: String) : Action
        data class FilePicked(val file: BoardFile) : Action
        data class FileUploaded(val result: Result<BoardUpload>) : Action
        data class AttachmentTapped(val id: String) : Action
        data class AttachmentOpened(val id: String, val error: OpenCodeClientError?) : Action
        data class AttachmentDeleted(val id: String) : Action
        data class ItemFinished(val id: String, val failure: String, val error: OpenCodeClientError?) : Action
        data object DeleteTapped : Action
        data object DeleteCancelled : Action
        data object DeleteConfirmed : Action
        data class DeleteFinished(val error: OpenCodeClientError?) : Action
        data object ErrorDismissed : Action
    }

    private enum class CancelID { Tasks, Thread, Poll, ThreadPoll, Models }

    private val board by Dependency(BoardClient)
    private val openCodeClient by Dependency(OpenCodeClient)
    private val files by Dependency(BoardFilesClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val server = state.server
        val id = state.task.id
        return when (action) {
            Action.Appeared -> {
                val client = openCodeClient
                val models = if (state.models.models.isEmpty()) {
                    request(Action::ModelsLoaded) { client.modelCatalog(server, null) }.cancellable(CancelID.Models, cancelInFlight = true)
                } else {
                    Effect.none()
                }
                if (state.isGone) Reduced(state) else Reduced(state, Effect.merge(readTasks(state), readThread(state), models))
            }

            Action.Disappeared -> Reduced(state, Effect.cancel(CancelID.entries))

            Action.Polled -> Reduced(state, readTasks(state))

            Action.ThreadPolled -> Reduced(state, readThread(state))

            is Action.TasksLoaded -> {
                val tasks = action.result.getOrElse { return Reduced(state, pollEffect(CancelID.Poll, WorkspacePolling.boardIdle, Action.Polled)) }
                val task = tasks.firstOrNull { it.id == id } ?: return gone(state.copy(tasks = tasks))
                val next = state.copy(tasks = tasks, task = task)
                val interval = if (task.status.isActive || task.isDescribing) WorkspacePolling.boardActive else WorkspacePolling.boardIdle
                val poll = pollEffect<Action>(CancelID.Poll, interval, Action.Polled)
                val threadChanged = task.comments != state.task.comments || task.attachments != state.task.attachments
                Reduced(next, if (threadChanged) Effect.merge(poll, readThread(next)) else poll)
            }

            is Action.ThreadLoaded -> {
                val poll = pollEffect<Action>(CancelID.ThreadPoll, WorkspacePolling.taskThread, Action.ThreadPolled)
                val thread = action.result.getOrElse { return Reduced(state, poll) }
                Reduced(state.copy(comments = thread.comments, attachments = thread.attachments, threadLoaded = true), poll)
            }

            is Action.ModelsLoaded -> Reduced(action.result.fold({ state.copy(models = ModelChoices(it.models)) }, { state }))

            is Action.TabPicked -> Reduced(state.copy(tab = action.tab))

            is Action.StartTapped -> act(state, BoardAction.start.failure, Haptic.confirm) { it.start(server, id, action.run) }

            Action.PrimaryTapped -> when (val primary = state.task.primaryAction) {
                null, BoardAction.start -> Reduced(state)
                else -> act(state, primary.failure, if (primary == BoardAction.stop) Haptic.cancel else Haptic.confirm) { it.perform(primary, server, id) }
            }

            Action.DescribeTapped ->
                if (state.task.isDescribing) Reduced(state)
                else act(state, localized(R.string.drawer_board_describe_failed), Haptic.tap) { it.describe(server, id) }

            is Action.ActionFinished -> {
                val next = failing(state.copy(isBusy = false), action.error?.summary(action.failure))
                Reduced(next, readTasks(next))
            }

            is Action.KindPicked ->
                if (action.kind == state.task.kind) Reduced(state)
                else pick(state, BoardTaskChange(kind = FieldChange.of(action.kind)), localized(R.string.drawer_board_kind_failed))

            is Action.ModelPicked ->
                if (action.model == state.task.model) Reduced(state)
                else pick(state, BoardTaskChange(model = FieldChange.of(action.model)), localized(R.string.drawer_board_model_failed))

            is Action.DependencyToggled -> {
                val current = state.task.dependsOn
                val next = if (action.taskID in current) current - action.taskID else current + action.taskID
                pick(state, BoardTaskChange(dependsOn = next), localized(R.string.drawer_board_dependency_failed))
            }

            Action.EditTapped -> Reduced(
                state.copy(draft = Draft(state.task.title, state.task.description.orEmpty()), insertion = null, error = null),
            )

            is Action.DraftChanged -> Reduced(if (state.draft == null) state else state.copy(draft = action.draft))

            Action.EditCancelled -> Reduced(state.copy(draft = null))

            Action.EditSaved -> {
                val draft = state.draft
                if (draft == null || !state.canSaveDraft) {
                    Reduced(state)
                } else {
                    Reduced(
                        state.copy(isSaving = true),
                        update(state, BoardTaskChange(title = draft.title.trim(), description = draft.description), localized(R.string.drawer_board_save_failed)),
                    )
                }
            }

            is Action.TaskUpdated -> {
                val wasSaving = state.isSaving
                val saved = state.copy(isSaving = false)
                val next = action.result.fold(
                    onSuccess = { saved.copy(task = it, draft = if (wasSaving) null else saved.draft) },
                    // A failed save keeps the words being written.
                    onFailure = { failing(saved, it.workspaceError().summary(action.failure)) },
                )
                Reduced(next, readTasks(next))
            }

            is Action.CommentChanged -> Reduced(state.copy(commentText = action.text))

            Action.CommentSent -> {
                if (!state.canComment) return Reduced(state)
                haptics.play(Haptic.tap)
                val client = board
                val body = state.commentText.trim()
                Reduced(state.copy(isCommenting = true), attempt(Action::CommentFinished) { client.addComment(server, id, body) })
            }

            is Action.CommentFinished -> {
                val next = state.copy(isCommenting = false)
                if (action.error != null) {
                    Reduced(failing(next, action.error.summary(localized(R.string.drawer_board_comment_failed))))
                } else {
                    Reduced(next.copy(commentText = ""), readThread(next))
                }
            }

            is Action.CommentDeleted ->
                actOnItem(state, action.id, localized(R.string.drawer_board_comment_delete_failed)) { it.deleteComment(server, id, action.id) }

            is Action.FilePicked -> {
                val client = board
                val file = action.file
                // Attached as it arrives: the task exists, whatever happens to an edit.
                Reduced(
                    state.copy(uploads = state.uploads + 1),
                    request(Action::FileUploaded) {
                        client.upload(server, file.data, file.name, file.mime).also { client.attach(server, id, it) }
                    },
                )
            }

            is Action.FileUploaded -> {
                val next = state.copy(uploads = maxOf(0, state.uploads - 1))
                action.result.fold(
                    onSuccess = {
                        val inserted = if (next.draft == null) next else next.copy(insertion = MarkdownInsertion.after(next.insertion, it.markdown))
                        Reduced(inserted, readThread(inserted))
                    },
                    onFailure = { Reduced(failing(next, it.workspaceError().summary(localized(R.string.drawer_board_attach_failed)))) },
                )
            }

            is Action.AttachmentTapped -> {
                val attachment = state.attachments.firstOrNull { it.id == action.id }
                if (attachment == null || action.id in state.busyItemIDs) return Reduced(state)
                val client = board
                val opener = files
                Reduced(
                    state.copy(busyItemIDs = state.busyItemIDs + action.id),
                    attempt({ Action.AttachmentOpened(action.id, it) }) { opener.open(client.blob(server, attachment.blobID), attachment) },
                )
            }

            is Action.AttachmentOpened -> Reduced(
                failing(state.copy(busyItemIDs = state.busyItemIDs - action.id), action.error?.summary(localized(R.string.drawer_board_file_open_failed))),
            )

            is Action.AttachmentDeleted ->
                actOnItem(state, action.id, localized(R.string.drawer_board_attachment_remove_failed)) { it.deleteAttachment(server, id, action.id) }

            is Action.ItemFinished -> {
                val next = failing(state.copy(busyItemIDs = state.busyItemIDs - action.id), action.error?.summary(action.failure))
                Reduced(next, readThread(next))
            }

            Action.DeleteTapped -> Reduced(if (state.task.canDelete && !state.isBusy) state.copy(isConfirmingDelete = true) else state)

            Action.DeleteCancelled -> Reduced(state.copy(isConfirmingDelete = false))

            Action.DeleteConfirmed -> {
                if (state.isBusy) return Reduced(state)
                haptics.play(Haptic.confirm)
                val client = board
                Reduced(state.copy(isConfirmingDelete = false, isBusy = true), attempt(Action::DeleteFinished) { client.delete(server, id) })
            }

            is Action.DeleteFinished -> {
                val next = state.copy(isBusy = false)
                if (action.error == null) {
                    gone(next)
                } else {
                    val failed = failing(next, action.error.summary(localized(R.string.drawer_board_delete_failed)))
                    Reduced(failed, readTasks(failed))
                }
            }

            Action.ErrorDismissed -> Reduced(state.copy(error = null))
        }
    }

    private fun gone(state: State): Reduced<State, Action> =
        Reduced(state.copy(isGone = true, isConfirmingDelete = false), Effect.cancel(listOf(CancelID.Poll, CancelID.ThreadPoll, CancelID.Thread)))

    /** [state] saying [message], or unchanged without one. */
    private fun failing(state: State, message: String?): State {
        if (message == null) return state
        haptics.play(Haptic.error)
        return state.copy(error = message)
    }

    private fun act(state: State, failure: String, haptic: Haptic, work: suspend (BoardClient) -> Unit): Reduced<State, Action> {
        if (state.isBusy) return Reduced(state)
        haptics.play(haptic)
        val client = board
        return Reduced(state.copy(isBusy = true, error = null), attempt({ Action.ActionFinished(failure, it) }) { work(client) })
    }

    private fun actOnItem(state: State, item: String, failure: String, work: suspend (BoardClient) -> Unit): Reduced<State, Action> {
        if (item in state.busyItemIDs) return Reduced(state)
        haptics.play(Haptic.tap)
        val client = board
        return Reduced(
            state.copy(busyItemIDs = state.busyItemIDs + item),
            attempt({ Action.ItemFinished(item, failure, it) }) { work(client) },
        )
    }

    private fun pick(state: State, change: BoardTaskChange, failure: String): Reduced<State, Action> {
        haptics.play(Haptic.selection)
        return Reduced(state, update(state, change, failure))
    }

    private fun update(state: State, change: BoardTaskChange, failure: String): Effect<Action> {
        val client = board
        return request({ Action.TaskUpdated(failure, it) }) { client.update(state.server, state.task.id, change) }
    }

    private fun readTasks(state: State): Effect<Action> {
        val client = board
        return Effect.merge(
            Effect.cancel(CancelID.Poll),
            request(Action::TasksLoaded) { client.tasks(state.server) }.cancellable(CancelID.Tasks, cancelInFlight = true),
        )
    }

    private fun readThread(state: State): Effect<Action> {
        val client = board
        val id = state.task.id
        return Effect.merge(
            Effect.cancel(CancelID.ThreadPoll),
            request(Action::ThreadLoaded) { Thread(client.comments(state.server, id), client.attachments(state.server, id)) }
                .cancellable(CancelID.Thread, cancelInFlight = true),
        )
    }
}
