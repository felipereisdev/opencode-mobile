package ai.opencode.feature.drawer.board

import ai.opencode.core.store.Store
import ai.opencode.feature.drawer.board.projects.ProjectFormFeature
import ai.opencode.feature.drawer.board.projects.ProjectsFeature
import ai.opencode.feature.drawer.board.wiki.WikiDeletedFeature
import ai.opencode.feature.drawer.board.wiki.WikiEditorFeature
import ai.opencode.feature.drawer.board.wiki.WikiFeature
import ai.opencode.feature.drawer.board.wiki.WikiPageFeature
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.BoardTask
import ai.opencode.server.model.OpenCodeProject
import ai.opencode.server.model.RegisteredProject
import ai.opencode.server.model.WikiPage
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.retain.RetainObserver

/** A page over the workspace's tabs, with the store it owns. */
@Stable
sealed class WorkspacePage(private val owned: Store<*, *>? = null) {
    class Task(val store: Store<TaskFeature.State, TaskFeature.Action>) : WorkspacePage(store)
    class NewTask(val store: Store<NewTaskFeature.State, NewTaskFeature.Action>) : WorkspacePage(store)
    class ImportIssues(val store: Store<IssueImportFeature.State, IssueImportFeature.Action>) : WorkspacePage(store)
    class BoardSettings(val store: Store<BoardSettingsFeature.State, BoardSettingsFeature.Action>) : WorkspacePage(store)

    /** The form of the settings page under it. */
    class Connection(val store: Store<BoardSettingsFeature.State, BoardSettingsFeature.Action>) : WorkspacePage()
    class ProjectForm(val store: Store<ProjectFormFeature.State, ProjectFormFeature.Action>) : WorkspacePage(store)
    class Wiki(val store: Store<WikiPageFeature.State, WikiPageFeature.Action>) : WorkspacePage(store)

    /** The versions of the wiki page under it. */
    class WikiVersions(val store: Store<WikiPageFeature.State, WikiPageFeature.Action>) : WorkspacePage()
    class WikiDeleted(val store: Store<WikiDeletedFeature.State, WikiDeletedFeature.Action>) : WorkspacePage(store)
    class WikiEditor(
        val store: Store<WikiEditorFeature.State, WikiEditorFeature.Action>,
        /** The page being edited, which shows what was saved. */
        val page: Store<WikiPageFeature.State, WikiPageFeature.Action>?,
    ) : WorkspacePage(store)

    val key: Int = nextKey++

    internal fun close() {
        owned?.close()
    }

    private companion object {
        /** Main thread only. */
        var nextKey = 0
    }
}

/**
 * The workspace's stores and the pages pushed over its tabs, retained while the activity is made
 * again and closed with the workspace.
 */
@Stable
class WorkspaceController(private val server: OpenCodeServer, private val usedProjects: List<OpenCodeProject>) : RetainObserver {
    val pages = mutableStateListOf<WorkspacePage>()

    private val opened = mutableListOf<Store<*, *>>()
    val board by lazy(LazyThreadSafetyMode.NONE) { open(Store(BoardFeature.State.initial(server, usedProjects), BoardFeature())) }
    val wiki by lazy(LazyThreadSafetyMode.NONE) { open(Store(WikiFeature.State(server, ProjectDirectory(used = usedProjects)), WikiFeature())) }
    val projects by lazy(LazyThreadSafetyMode.NONE) { open(Store(ProjectsFeature.State(server), ProjectsFeature())) }

    private fun <S : Store<*, *>> open(store: S): S = store.also { opened += it }

    fun pop(page: WorkspacePage? = pages.lastOrNull()) {
        if (page != null && pages.remove(page)) page.close()
    }

    fun openTask(task: BoardTask) {
        val state = board.state
        pages += WorkspacePage.Task(Store(TaskFeature.State(server, task, state.directory.name(task), state.tasks), TaskFeature()))
    }

    fun newTask() {
        val state = board.state
        val choices = state.directory.choices
        val project = state.projectID ?: state.directory.preferred?.id
        pages += WorkspacePage.NewTask(Store(NewTaskFeature.State(server, choices, project), NewTaskFeature()))
    }

    fun importIssues() {
        val state = board.state
        val choices = state.directory.choices
        val project = choices.firstOrNull { it.id == state.projectID } ?: state.directory.preferred ?: return
        pages += WorkspacePage.ImportIssues(Store(IssueImportFeature.State(server, choices, project), IssueImportFeature()))
    }

    fun boardSettings() {
        val state = board.state
        pages += WorkspacePage.BoardSettings(
            Store(BoardSettingsFeature.State(server, projects = state.directory.registered, flags = state.flags), BoardSettingsFeature()),
        )
    }

    fun connection(store: Store<BoardSettingsFeature.State, BoardSettingsFeature.Action>) {
        pages += WorkspacePage.Connection(store)
    }

    fun projectForm(project: RegisteredProject?) {
        val state = if (project == null) ProjectFormFeature.State(server) else ProjectFormFeature.State(server, project)
        pages += WorkspacePage.ProjectForm(Store(state, ProjectFormFeature()))
    }

    fun wikiPage(slug: String, title: String) {
        val project = wiki.state.projectID ?: return
        pages += WorkspacePage.Wiki(Store(WikiPageFeature.State(server, project, slug, title), WikiPageFeature()))
    }

    fun wikiVersions(store: Store<WikiPageFeature.State, WikiPageFeature.Action>) {
        pages += WorkspacePage.WikiVersions(store)
    }

    fun wikiDeleted() {
        val project = wiki.state.projectID ?: return
        pages += WorkspacePage.WikiDeleted(Store(WikiDeletedFeature.State(server, project), WikiDeletedFeature()))
    }

    /** Writes a page, or edits [page] opened by [store]. */
    fun wikiEditor(page: WikiPage? = null, store: Store<WikiPageFeature.State, WikiPageFeature.Action>? = null) {
        val project = store?.state?.projectID ?: wiki.state.projectID ?: return
        pages += WorkspacePage.WikiEditor(Store(WikiEditorFeature.State(server, project, page), WikiEditorFeature()), store)
    }

    private fun close() {
        pages.forEach { it.close() }
        opened.forEach { it.close() }
    }

    override fun onRetained() = Unit
    override fun onEnteredComposition() = Unit
    override fun onExitedComposition() = Unit
    override fun onRetired() = close()
    override fun onUnused() = close()
}
