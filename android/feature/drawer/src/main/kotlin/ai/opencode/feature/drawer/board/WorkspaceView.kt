package ai.opencode.feature.drawer.board

import ai.opencode.core.motion.PageTransitions
import ai.opencode.core.motion.rememberReduceMotion
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.observe
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.composer.OpenCodeSheetHost
import ai.opencode.feature.drawer.HomeFeature
import ai.opencode.feature.drawer.HomeViewState
import ai.opencode.feature.drawer.WorkspaceAction
import ai.opencode.feature.drawer.board.projects.ProjectFormView
import ai.opencode.feature.drawer.board.projects.ProjectsView
import ai.opencode.feature.drawer.board.wiki.WikiDeletedView
import ai.opencode.feature.drawer.board.wiki.WikiEditorView
import ai.opencode.feature.drawer.board.wiki.WikiPageVersionsView
import ai.opencode.feature.drawer.board.wiki.WikiPageView
import ai.opencode.feature.drawer.board.wiki.WikiView
import ai.opencode.feature.settings.SettingsPresentation
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay

/** Where the workspace's pages lead outside it. */
@Stable
internal class WorkspaceExits(
    val openSession: (sessionID: String) -> Unit,
    val newSession: (directory: String) -> Unit,
    val close: () -> Unit,
    val pickTab: (WorkspaceTab) -> Unit,
)

/**
 * The board, the wiki and the projects of the server over Home, which stays as it was beneath
 * them.
 */
@Composable
internal fun WorkspacePresentation(
    store: StoreOf<HomeFeature.State, HomeFeature.Action>,
    view: HomeViewState,
    floating: Boolean,
    content: @Composable () -> Unit,
) {
    val tab by store.observe { it.workspace }
    // The tab shown last, drawn while the workspace leaves.
    val lastTab = remember { arrayOf(WorkspaceTab.board) }
    tab?.let { lastTab[0] = it }
    var controller by remember { mutableStateOf<WorkspaceController?>(null) }
    val exits = remember(store, view) {
        WorkspaceExits(
            openSession = view::openWorkspaceSession,
            newSession = view::startWorkspaceSession,
            close = { store.send(HomeFeature.Action.Workspace(WorkspaceAction.Closed)) },
            pickTab = { store.send(HomeFeature.Action.Workspace(WorkspaceAction.TabPicked(it))) },
        )
    }
    SettingsPresentation(
        isShown = tab != null,
        atRoot = controller?.pages?.isEmpty() ?: true,
        onClose = exits.close,
        floating = floating,
        settings = {
            val shown = retain { store.state.let { WorkspaceController(it.server, it.projectsByRecency) } }
            DisposableEffect(shown) {
                controller = shown
                onDispose { controller = null }
            }
            OpenCodeSheetHost { WorkspaceView(shown, tab ?: lastTab[0], exits) }
        },
        content = content,
    )
    // A subagent pushed beneath registers its Back after the presentation's: this one, new each
    // time the workspace opens, comes last.
    val pushedBeneath by store.observe { it.subagentStack.isNotEmpty() }
    key(tab != null) {
        BackHandler(enabled = tab != null && pushedBeneath && controller?.pages?.isEmpty() != false, onBack = exits.close)
    }
}

@Composable
internal fun WorkspaceView(controller: WorkspaceController, tab: WorkspaceTab, exits: WorkspaceExits) {
    val reduceMotion = rememberReduceMotion()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val slidePx = with(LocalDensity.current) { PageTransitions.SlideDistance.roundToPx() }
    // The display keeps an entry's content while its key stays, so what changes is read inside it.
    val currentTab by rememberUpdatedState(tab)
    val backStack: List<WorkspacePage?> = listOf<WorkspacePage?>(null) + controller.pages
    Box(Modifier.fillMaxSize().testTag("workspace")) {
        NavDisplay(
            backStack = backStack.map { WorkspaceRoute(it) },
            onBack = { controller.pop() },
            transitionSpec = { PageTransitions.forward(slidePx, rtl, reduceMotion) },
            popTransitionSpec = { PageTransitions.backward(slidePx, rtl, reduceMotion) },
            predictivePopTransitionSpec = { PageTransitions.predictiveBack(slidePx, rtl, reduceMotion) },
            entryProvider = { route ->
                NavEntry(route, contentKey = route.key) {
                    val page = route.page
                    if (page == null) WorkspaceTabs(controller, currentTab, exits) else WorkspacePageContent(controller, page, exits)
                }
            },
        )
    }
}

/** A page of the stack; the tabs when [page] is null. */
private data class WorkspaceRoute(val page: WorkspacePage?) {
    val key: String get() = page?.let { "page-${it.key}" } ?: "tabs"
}

@Composable
private fun WorkspaceTabs(controller: WorkspaceController, tab: WorkspaceTab, exits: WorkspaceExits) {
    val saved = rememberSaveableStateHolder()
    val bar: @Composable () -> Unit = { WorkspaceTabBar(tab, exits.pickTab) }
    val openProjects = { exits.pickTab(WorkspaceTab.projects) }
    saved.SaveableStateProvider(tab.name) {
        when (tab) {
            WorkspaceTab.board -> BoardView(controller, exits.close, openProjects, bar)
            WorkspaceTab.wiki -> WikiView(controller, exits.close, exits.openSession, openProjects, bar)
            WorkspaceTab.projects -> ProjectsView(controller, exits.close, exits.newSession, bar)
        }
    }
}

@Composable
private fun WorkspaceTabBar(selected: WorkspaceTab, onPick: (WorkspaceTab) -> Unit) {
    val colors = OpenCodeTheme.colors
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = colors.text,
        selectedTextColor = colors.text,
        indicatorColor = colors.text.copy(alpha = 0.08f),
        unselectedIconColor = colors.secondaryText,
        unselectedTextColor = colors.secondaryText,
    )
    NavigationBar(containerColor = colors.groupedCard) {
        for (tab in WorkspaceTab.entries) {
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onPick(tab) },
                icon = { OpenCodeIcon(tab.symbol, contentDescription = null) },
                label = { Text(tab.title) },
                colors = itemColors,
                modifier = Modifier.testTag("workspace-tab-${tab.name}"),
            )
        }
    }
}

private val WorkspaceTab.symbol: SFSymbol
    get() = when (this) {
        WorkspaceTab.board -> SFSymbol.SquareStack
        WorkspaceTab.wiki -> SFSymbol.BookClosed
        WorkspaceTab.projects -> SFSymbol.Folder
    }

@Composable
private fun WorkspacePageContent(controller: WorkspaceController, page: WorkspacePage, exits: WorkspaceExits) {
    val leave = { controller.pop(page) }
    when (page) {
        is WorkspacePage.Task -> TaskView(page.store, leave, exits.openSession)
        is WorkspacePage.NewTask -> NewTaskView(page.store, leave) {
            controller.board.send(BoardFeature.Action.ColumnPicked(BoardColumn.todo))
            controller.board.send(BoardFeature.Action.TasksAdded)
        }
        is WorkspacePage.ImportIssues -> IssueImportView(
            page.store,
            leave,
            openProjects = {
                leave()
                exits.pickTab(WorkspaceTab.projects)
            },
            onAdded = {
                controller.board.send(BoardFeature.Action.ColumnPicked(BoardColumn.todo))
                controller.board.send(BoardFeature.Action.TasksAdded)
            },
        )
        is WorkspacePage.BoardSettings -> BoardSettingsView(page.store, leave) { controller.connection(page.store) }
        is WorkspacePage.Connection -> ConnectionFormView(page.store, leave)
        is WorkspacePage.ProjectForm -> ProjectFormView(page.store, leave)
        is WorkspacePage.Wiki -> WikiPageView(
            page.store,
            leave,
            edit = { controller.wikiEditor(page.store.state.page, page.store) },
            showVersions = { controller.wikiVersions(page.store) },
        )
        is WorkspacePage.WikiVersions -> WikiPageVersionsView(page.store, leave)
        is WorkspacePage.WikiDeleted -> WikiDeletedView(page.store, leave)
        is WorkspacePage.WikiEditor -> WikiEditorView(page.store, page.page, leave)
    }
}

/** Reads while the page is on screen: [appeared] as it shows, [disappeared] as it goes, whichever way. */
@Composable
internal fun <A> WhileOnScreen(store: StoreOf<*, A>, appeared: A, disappeared: A? = null) {
    LifecycleStartEffect(store) {
        store.send(appeared)
        onStopOrDispose { if (disappeared != null) store.send(disappeared) }
    }
}
