package ai.opencode.feature.drawer.board.wiki

import ai.opencode.core.R as CoreR
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.collectState
import ai.opencode.core.strings.localized
import ai.opencode.core.strings.localizedPlural
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.OpenCodePrimaryButton
import ai.opencode.core.ui.OpenCodeSearchField
import ai.opencode.core.ui.OpenCodeSecondaryButton
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.board.BoardTone
import ai.opencode.feature.drawer.board.ProjectDirectory
import ai.opencode.feature.drawer.board.WhileOnScreen
import ai.opencode.feature.drawer.board.WorkspaceBadge
import ai.opencode.feature.drawer.board.WorkspaceCloseButton
import ai.opencode.feature.drawer.board.WorkspaceController
import ai.opencode.feature.drawer.board.WorkspaceMarkdown
import ai.opencode.feature.drawer.board.WorkspaceMenu
import ai.opencode.feature.drawer.board.WorkspaceMenuItem
import ai.opencode.feature.drawer.board.WorkspacePlaceholder
import ai.opencode.feature.drawer.board.WorkspaceScaffold
import ai.opencode.feature.drawer.board.WorkspaceSpinner
import ai.opencode.feature.drawer.board.WorkspaceTab
import ai.opencode.feature.drawer.board.WorkspaceTextRow
import ai.opencode.feature.drawer.board.relativeTime
import ai.opencode.feature.settings.SettingsButtonRow
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsMenuOption
import ai.opencode.feature.settings.SettingsMenuRow
import ai.opencode.feature.settings.SettingsRowFrame
import ai.opencode.feature.settings.SettingsRowText
import ai.opencode.feature.settings.SettingsSection
import ai.opencode.feature.settings.SettingsSegmentedControl
import ai.opencode.feature.settings.SettingsText
import ai.opencode.feature.settings.settingsSection
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.WikiClient
import ai.opencode.server.model.WikiPage
import ai.opencode.server.model.WikiProposal
import ai.opencode.server.model.WikiScan
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

private typealias WikiStore = StoreOf<WikiFeature.State, WikiFeature.Action>

/** The Wiki tab: a project's pages and the changes agents propose. */
@Composable
internal fun WikiView(
    controller: WorkspaceController,
    close: () -> Unit,
    openSession: (String) -> Unit,
    openProjects: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    val store = controller.wiki
    val state by store.collectState()
    WhileOnScreen(store, WikiFeature.Action.Appeared, WikiFeature.Action.Disappeared)
    val contents = state.contents
    val hasNoProjects = state.directory.registry != ProjectDirectory.Registry.Unread && state.directory.wikis.isEmpty()
    WorkspaceScaffold(
        title = state.project?.name ?: WorkspaceTab.wiki.title,
        navigation = { WorkspaceCloseButton(close, Modifier.testTag("workspace-close")) },
        actions = {
            OpenCodeIconButton(
                SFSymbol.Plus,
                contentDescription = stringResource(R.string.drawer_wiki_new_page),
                onClick = { controller.wikiEditor() },
                modifier = Modifier.testTag("wiki-new-page"),
                style = OpenCodeIconButtonStyle.Standard,
                enabled = contents != null,
            )
            if (contents != null) WikiMenu(state, store, controller)
        },
        header = if (contents != null && !state.isUnsupported) {
            { WikiHeader(state, store) }
        } else {
            null
        },
        bottomBar = bottomBar,
        error = state.error,
        onErrorDismiss = { store.send(WikiFeature.Action.ErrorDismissed) },
        isLoading = contents == null && !state.isUnsupported && state.loadError == null && !hasNoProjects,
        placeholder = wikiPlaceholder(state, store, controller, hasNoProjects, openProjects),
    ) {
        if (contents == null || state.isUnsupported) return@WorkspaceScaffold
        val scan = state.shownScan
        if (state.offersScan && scan != null) item(key = "scan") { ScanSection(state, scan, store, openSession) }
        when (state.tab) {
            WikiFeature.Tab.pages -> pages(state, contents, controller)
            WikiFeature.Tab.proposals -> proposals(state, store, openSession)
        }
    }
}

@Composable
private fun WikiHeader(state: WikiFeature.State, store: WikiStore) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
    val pages = stringResource(R.string.drawer_wiki_pages)
    val proposals = if (state.pendingCount > 0) stringResource(R.string.drawer_wiki_proposals_count, state.pendingCount) else stringResource(R.string.drawer_wiki_proposals)
    SettingsSegmentedControl(
        WikiFeature.Tab.entries,
        state.tab,
        { if (it == WikiFeature.Tab.pages) pages else proposals },
        { store.send(WikiFeature.Action.TabPicked(it)) },
    )
    if (state.tab == WikiFeature.Tab.pages) {
        OpenCodeSearchField(
            state.query,
            { store.send(WikiFeature.Action.QueryChanged(it)) },
            stringResource(R.string.drawer_wiki_search),
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )
    }
}

@Composable
private fun WikiMenu(state: WikiFeature.State, store: WikiStore, controller: WorkspaceController) = WorkspaceMenu("wiki-more") { dismiss ->
    val wikis = state.directory.wikis
    if (wikis.size > 1) {
        for (project in wikis) {
            val id = project.wikiID ?: continue
            DropdownMenuItem(
                text = { Text(project.name) },
                leadingIcon = {
                    Box(Modifier.size(20.dp)) {
                        if (id == state.projectID) OpenCodeIcon(SFSymbol.Checkmark, contentDescription = null, size = 18.dp)
                    }
                },
                onClick = {
                    dismiss()
                    store.send(WikiFeature.Action.ProjectPicked(id))
                },
            )
        }
        HorizontalDivider()
    }
    if (state.offersScan) {
        WorkspaceMenuItem(
            stringResource(R.string.drawer_wiki_scan),
            SFSymbol.DocTextMagnifyingglass,
            dismiss,
            enabled = !state.isStartingScan && !state.isScanning,
        ) { store.send(WikiFeature.Action.ScanTapped) }
    }
    WorkspaceMenuItem(stringResource(R.string.drawer_wiki_deleted), SFSymbol.Trash, dismiss, onClick = controller::wikiDeleted)
}

private fun LazyListScope.pages(state: WikiFeature.State, contents: WikiFeature.Contents, controller: WorkspaceController) {
    if (state.isSearching) {
        settingsSection(key = "hits") {
            val hits = state.hits
            when {
                hits == null -> WorkspaceTextRow(stringResource(R.string.drawer_wiki_searching), isBusy = true)
                hits.isEmpty() -> WorkspaceTextRow(stringResource(R.string.drawer_wiki_no_match))
                else -> hits.forEachIndexed { index, hit ->
                    if (index > 0) SettingsDivider()
                    val title = hit.section?.let { "${hit.title} › $it" } ?: hit.title
                    SettingsRowFrame(onClick = { controller.wikiPage(hit.slug, hit.title) }) {
                        SettingsRowText(title, hit.snippet, Modifier.weight(1f), summaryLines = 3)
                    }
                }
            }
        }
    } else if (contents.pages.isNotEmpty()) {
        settingsSection(key = "pages") {
            contents.pages.forEachIndexed { index, page ->
                if (index > 0) SettingsDivider()
                SettingsRowFrame(onClick = { controller.wikiPage(page.slug, page.title) }) {
                    SettingsRowText(page.title, page.summary, Modifier.weight(1f))
                }
            }
        }
    }
}

private fun LazyListScope.proposals(state: WikiFeature.State, store: WikiStore, openSession: (String) -> Unit) {
    settingsSection(key = "filter") {
        val pending = stringResource(R.string.drawer_wiki_pending)
        val decided = stringResource(R.string.drawer_wiki_decided)
        val title = { filter: WikiFeature.Filter -> if (filter == WikiFeature.Filter.pending) pending else decided }
        SettingsMenuRow(
            title = stringResource(R.string.drawer_wiki_filter),
            value = title(state.filter),
            selection = state.filter,
            options = WikiFeature.Filter.entries.map { SettingsMenuOption(it, title(it)) },
            onSelect = { store.send(WikiFeature.Action.FilterPicked(it)) },
        )
        if (state.shownProposals.isEmpty()) {
            SettingsDivider()
            WorkspaceTextRow(
                stringResource(if (state.filter == WikiFeature.Filter.pending) R.string.drawer_wiki_pending_empty else R.string.drawer_wiki_decided_empty),
            )
        }
    }
    items(state.shownProposals, key = { it.id }) { proposal ->
        ProposalCard(
            proposal,
            projectID = state.projectID.orEmpty(),
            server = state.server,
            isBusy = proposal.id in state.busyIDs,
            openSession = openSession,
            accept = { store.send(WikiFeature.Action.AcceptTapped(proposal.id)) },
            reject = { store.send(WikiFeature.Action.RejectTapped(proposal.id)) },
        )
    }
}

@Composable
private fun ScanSection(state: WikiFeature.State, scan: WikiScan, store: WikiStore, openSession: (String) -> Unit) = SettingsSection {
    val isRunning = scan.state == WikiScan.State.running
    SettingsRowFrame {
        if (isRunning) WorkspaceSpinner()
        Text(scan.message, style = SettingsText.title, color = OpenCodeTheme.colors.text, modifier = Modifier.weight(1f))
        if (!isRunning) {
            OpenCodeIconButton(
                SFSymbol.Xmark,
                contentDescription = stringResource(CoreR.string.common_dismiss),
                onClick = { store.send(WikiFeature.Action.ScanDismissed) },
                style = OpenCodeIconButtonStyle.Standard,
                iconSize = 18.dp,
            )
        }
    }
    if (scan.proposals > 0 && state.tab == WikiFeature.Tab.pages) {
        SettingsDivider()
        SettingsButtonRow(
            stringResource(R.string.drawer_wiki_see_proposals),
            onClick = { store.send(WikiFeature.Action.TabPicked(WikiFeature.Tab.proposals)) },
        )
    }
    SettingsDivider()
    SettingsButtonRow(stringResource(R.string.drawer_board_open_session), onClick = { openSession(scan.sessionID) })
}

internal val WikiScan.message: String
    get() {
        val count = localizedPlural(R.plurals.drawer_wiki_scan_proposals, proposals, proposals)
        return when (state) {
            WikiScan.State.running -> listOfNotNull(localized(R.string.drawer_wiki_scan_running), count.takeIf { proposals > 0 })
            WikiScan.State.done ->
                if (proposals == 0) listOfNotNull(localized(R.string.drawer_wiki_scan_nothing), summary) else listOf(localized(R.string.drawer_wiki_scan_done), count)
            WikiScan.State.failed -> listOfNotNull(localized(R.string.drawer_wiki_scan_stopped), error)
        }.joinToString(" ")
    }

@Composable
private fun wikiPlaceholder(
    state: WikiFeature.State,
    store: WikiStore,
    controller: WorkspaceController,
    hasNoProjects: Boolean,
    openProjects: () -> Unit,
): WorkspacePlaceholder? {
    val contents = state.contents
    return when {
        state.isUnsupported -> WorkspacePlaceholder(
            SFSymbol.BookClosed,
            stringResource(R.string.drawer_wiki_unsupported_title),
            stringResource(R.string.drawer_wiki_unsupported),
        )
        hasNoProjects -> WorkspacePlaceholder(
            SFSymbol.Folder,
            stringResource(R.string.drawer_projects_empty_title),
            stringResource(R.string.drawer_wiki_no_projects),
            stringResource(R.string.drawer_projects_open),
            openProjects,
        )
        state.loadError != null -> WorkspacePlaceholder(
            SFSymbol.WifiExclamationmark,
            stringResource(R.string.drawer_wiki_load_failed_title),
            state.loadError,
            stringResource(CoreR.string.common_try_again),
        ) { store.send(WikiFeature.Action.Appeared) }
        contents != null && contents.pages.isEmpty() && state.tab == WikiFeature.Tab.pages && !state.isSearching && state.shownScan == null ->
            WorkspacePlaceholder(
                SFSymbol.BookClosed,
                stringResource(R.string.drawer_wiki_empty_title),
                stringResource(R.string.drawer_wiki_empty),
                stringResource(if (state.offersScan) R.string.drawer_wiki_scan else R.string.drawer_wiki_new_page),
            ) { if (state.offersScan) store.send(WikiFeature.Action.ScanTapped) else controller.wikiEditor() }
        else -> null
    }
}

private val WikiProposal.Kind.badge: Pair<String, BoardTone>
    get() = when (this) {
        WikiProposal.Kind.create -> localized(R.string.drawer_wiki_kind_create) to BoardTone.success
        WikiProposal.Kind.update -> localized(R.string.drawer_wiki_kind_update) to BoardTone.active
        WikiProposal.Kind.delete -> localized(R.string.drawer_wiki_kind_delete) to BoardTone.danger
    }

/** Who decided the proposal and why, or why Jev left it to the person. */
internal val WikiProposal.decisionText: String?
    get() {
        val decision = decision ?: return null
        val byJev = decision.by == WikiProposal.Decision.Author.jev
        val text = when (status) {
            WikiProposal.Status.pending -> return decision.detail?.let { localized(R.string.drawer_wiki_left_to_you, it) }
            WikiProposal.Status.accepted -> localized(if (byJev) R.string.drawer_wiki_accepted_by_jev else R.string.drawer_wiki_accepted_by_you)
            WikiProposal.Status.rejected -> localized(if (byJev) R.string.drawer_wiki_rejected_by_jev else R.string.drawer_wiki_rejected_by_you)
        }
        return decision.detail?.let { localized(R.string.drawer_wiki_decision_detail, text, it) } ?: text
    }

private sealed interface CurrentPage {
    data object Loading : CurrentPage
    data object Failed : CurrentPage
    data class Loaded(val page: WikiPage) : CurrentPage
}

@Composable
private fun ProposalCard(
    proposal: WikiProposal,
    projectID: String,
    server: OpenCodeServer,
    isBusy: Boolean,
    openSession: (String) -> Unit,
    accept: () -> Unit,
    reject: () -> Unit,
) = SettingsSection {
    val colors = OpenCodeTheme.colors
    var showsChanges by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val (title, tone) = proposal.kind.badge
            Box(Modifier.weight(1f)) { WorkspaceBadge(title, tone) }
            Text(relativeTime(proposal.time.createdAt), style = SettingsText.summary, color = colors.secondaryText)
        }
        Text(proposal.title, style = OpenCodeTextStyles.headline, color = colors.text)
        Text(proposal.slug, style = SettingsText.summary, color = colors.secondaryText)
        Text(proposal.rationale, style = OpenCodeTextStyles.callout, color = colors.text)
        Text(
            stringResource(if (proposal.author == WikiProposal.Author.agent) R.string.drawer_wiki_by_agent else R.string.drawer_wiki_by_you),
            style = SettingsText.summary,
            color = colors.secondaryText,
        )
        proposal.decisionText?.let { Text(it, style = SettingsText.summary, color = colors.secondaryText) }
    }
    proposal.sessionID?.let { id ->
        SettingsDivider()
        SettingsButtonRow(stringResource(R.string.drawer_board_open_session), onClick = { openSession(id) })
    }
    SettingsDivider()
    SettingsButtonRow(
        stringResource(if (showsChanges) R.string.drawer_wiki_hide_changes else R.string.drawer_wiki_show_changes),
        onClick = { showsChanges = !showsChanges },
    )
    if (showsChanges) ProposalChanges(proposal, projectID, server)
    if (proposal.status != WikiProposal.Status.accepted) {
        SettingsDivider()
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (proposal.status == WikiProposal.Status.pending) {
                OpenCodeSecondaryButton(stringResource(R.string.drawer_wiki_reject), reject, Modifier.weight(1f), enabled = !isBusy)
            }
            OpenCodePrimaryButton(accept, Modifier.weight(1f), enabled = !isBusy) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (isBusy) WorkspaceSpinner()
                    Text(stringResource(if (proposal.status == WikiProposal.Status.rejected) R.string.drawer_wiki_accept_anyway else R.string.drawer_wiki_accept))
                }
            }
        }
    }
}

/** What the page says now over what is proposed. */
@Composable
private fun ProposalChanges(proposal: WikiProposal, projectID: String, server: OpenCodeServer) {
    val colors = OpenCodeTheme.colors
    val header = SettingsText.title.copy(fontWeight = FontWeight.SemiBold)
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (proposal.kind == WikiProposal.Kind.delete) {
            Text(stringResource(R.string.drawer_wiki_delete_proposal), style = SettingsText.summary, color = colors.secondaryText)
        }
        if (proposal.kind != WikiProposal.Kind.create) {
            val current by produceState<CurrentPage>(CurrentPage.Loading, projectID, proposal.slug) {
                value = try {
                    CurrentPage.Loaded(dependency(WikiClient).page(server, projectID, proposal.slug))
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    CurrentPage.Failed
                }
            }
            Text(stringResource(R.string.drawer_wiki_current_page), style = header, color = colors.text)
            when (val shown = current) {
                is CurrentPage.Loaded -> WorkspaceMarkdown(shown.page.content, server)
                CurrentPage.Failed -> Text(stringResource(R.string.drawer_wiki_current_failed), style = SettingsText.summary, color = colors.secondaryText)
                CurrentPage.Loading -> Text(stringResource(R.string.drawer_wiki_current_loading), style = SettingsText.summary, color = colors.secondaryText)
            }
        }
        if (proposal.kind != WikiProposal.Kind.delete) {
            Text(stringResource(R.string.drawer_wiki_proposed), style = header, color = colors.text)
            Text(proposal.summary, style = SettingsText.summary, color = colors.secondaryText)
            WorkspaceMarkdown(proposal.content, server)
        }
    }
}
