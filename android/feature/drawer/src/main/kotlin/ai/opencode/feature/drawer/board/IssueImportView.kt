package ai.opencode.feature.drawer.board

import ai.opencode.core.R as CoreR
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.collectState
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeSearchField
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.settings.SettingsButtonRow
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsMenuOption
import ai.opencode.feature.settings.SettingsMenuRow
import ai.opencode.feature.settings.SettingsSection
import ai.opencode.feature.settings.SettingsToggleRow
import ai.opencode.feature.settings.settingsSection
import ai.opencode.server.model.BoardIssue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private typealias ImportStore = StoreOf<IssueImportFeature.State, IssueImportFeature.Action>

/** Import Issues: filters, the issues to pick, then their progress and what failed. */
@Composable
internal fun IssueImportView(store: ImportStore, back: () -> Unit, openProjects: () -> Unit, onAdded: () -> Unit) {
    val state by store.collectState()
    val phase = state.phase
    LaunchedEffect(store) { store.send(IssueImportFeature.Action.Appeared) }
    LaunchedEffect(state.added) { if (state.added > 0) onAdded() }
    LaunchedEffect(state.isDone) { if (state.isDone) back() }
    val isImporting = phase is IssueImportFeature.Phase.Importing
    val leave = { store.send(IssueImportFeature.Action.Closed) }
    BackHandler(onBack = leave)
    WorkspaceScaffold(
        title = stringResource(R.string.drawer_board_import_title),
        navigation = { if (!isImporting) WorkspaceCloseButton(leave) },
        actions = {
            if (isImporting) {
                TextButton(onClick = leave) { Text(stringResource(R.string.drawer_board_action_stop)) }
            } else if (state.isBrowsing) {
                val title = if (state.pickedCount > 0) stringResource(R.string.drawer_board_import_count, state.pickedCount) else stringResource(R.string.drawer_board_import)
                WorkspaceSubmitButton(title, isBusy = false, enabled = state.pickedCount > 0, Modifier.testTag("import-submit")) {
                    store.send(IssueImportFeature.Action.ImportTapped)
                }
            }
        },
        header = if (state.isBrowsing) {
            {
                OpenCodeSearchField(
                    state.search,
                    { store.send(IssueImportFeature.Action.SearchChanged(it)) },
                    stringResource(R.string.drawer_board_import_search),
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        } else {
            null
        },
        isLoading = phase == IssueImportFeature.Phase.Loading,
        placeholder = importPlaceholder(state, store, openProjects),
        placeholderInset = 200.dp,
    ) {
        if (state.isBrowsing) item(key = "filters") { ImportFilters(state, store) }
        when (phase) {
            is IssueImportFeature.Phase.Listed -> if (phase.issues.isNotEmpty()) issues(state, phase, store)
            is IssueImportFeature.Phase.Importing -> item(key = "progress") { ImportProgress(phase) }
            is IssueImportFeature.Phase.Finished -> settingsSection(key = "finished") {
                WorkspaceTextRow(
                    pluralStringResource(
                        R.plurals.drawer_board_import_finished,
                        phase.imported + phase.failures.size,
                        phase.imported,
                        phase.imported + phase.failures.size,
                    ),
                )
                for (failure in phase.failures) {
                    SettingsDivider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${state.reference(failure.number)} ${failure.title}", style = OpenCodeTextStyles.callout, color = OpenCodeTheme.colors.text)
                        Text(failure.reason, style = OpenCodeTextStyles.footnote, color = OpenCodeTheme.colors.danger)
                    }
                }
                SettingsDivider()
                SettingsButtonRow(stringResource(R.string.drawer_board_import_back), onClick = { store.send(IssueImportFeature.Action.RetryTapped) })
            }
            IssueImportFeature.Phase.Loading, is IssueImportFeature.Phase.NoRepository, is IssueImportFeature.Phase.Failed -> Unit
        }
    }
}

@Composable
private fun ImportFilters(state: IssueImportFeature.State, store: ImportStore) = SettingsSection {
    if (state.choices.size > 1) {
        SettingsMenuRow(
            title = stringResource(R.string.drawer_board_project),
            value = state.project.name,
            selection = state.project,
            options = state.choices.map { SettingsMenuOption(it, it.name) },
            onSelect = { store.send(IssueImportFeature.Action.ProjectPicked(it)) },
        )
        SettingsDivider()
    }
    val origins = buildList<SettingsMenuOption<IssueImportFeature.Origin>> {
        state.trackerTitle?.let { add(SettingsMenuOption(IssueImportFeature.Origin.Tracker, it)) }
        for (repository in state.project.repositories) add(SettingsMenuOption<IssueImportFeature.Origin>(IssueImportFeature.Origin.Repository(repository.directory), repository.name))
    }
    if (origins.size > 1) {
        SettingsMenuRow(
            title = stringResource(R.string.drawer_board_import_from),
            value = origins.firstOrNull { it.value == state.origin }?.title.orEmpty(),
            selection = state.origin,
            options = origins,
            onSelect = { store.send(IssueImportFeature.Action.OriginPicked(it)) },
        )
        SettingsDivider()
    }
    if (state.labels.isNotEmpty()) {
        val any = stringResource(R.string.drawer_board_import_any_label)
        SettingsMenuRow(
            title = stringResource(R.string.drawer_board_import_label),
            value = state.label ?: any,
            selection = state.label,
            options = listOf(SettingsMenuOption<String?>(null, any)) + state.labels.map { SettingsMenuOption<String?>(it, it) },
            onSelect = { store.send(IssueImportFeature.Action.LabelPicked(it)) },
        )
        SettingsDivider()
    }
    SettingsToggleRow(
        stringResource(R.string.drawer_board_import_assigned),
        state.assigned,
        { store.send(IssueImportFeature.Action.AssignedChanged(it)) },
    )
}

private fun LazyListScope.issues(state: IssueImportFeature.State, list: IssueImportFeature.Phase.Listed, store: ImportStore) {
    if (list.importable.size > 1) {
        item(key = "all") {
            TextButton(onClick = { store.send(IssueImportFeature.Action.AllToggled) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(if (list.allPicked) R.string.drawer_board_import_none else R.string.drawer_board_import_all))
            }
        }
    }
    items(list.issues, key = { "issue-${it.number}" }) { issue ->
        IssueRow(state, issue, isPicked = issue.number in list.picked) { store.send(IssueImportFeature.Action.Toggled(issue.number)) }
    }
    when (list.more) {
        IssueImportFeature.More.None -> Unit
        is IssueImportFeature.More.Loading -> item(key = "more") {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) { WorkspaceSpinner() }
        }
        is IssueImportFeature.More.Next -> item(key = "more") {
            TextButton(onClick = { store.send(IssueImportFeature.Action.MoreRequested) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.drawer_board_import_more))
            }
        }
    }
}

@Composable
private fun IssueRow(state: IssueImportFeature.State, issue: BoardIssue, isPicked: Boolean, onToggle: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val isImported = issue.taskID != null
    val comments = issue.comments?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.drawer_board_import_comments, it, it) }
    val detail = (
        listOfNotNull(
            state.reference(issue.number),
            if (isImported) stringResource(R.string.drawer_board_import_already) else null,
            comments,
        ) + issue.labels.take(3)
        ).joinToString(" · ")
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(isPicked || isImported, enabled = !isImported, role = Role.Checkbox, onValueChange = { onToggle() })
            .heightIn(min = 56.dp)
            .padding(horizontal = 32.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OpenCodeIcon(
            if (isPicked || isImported) SFSymbol.CheckmarkCircleFill else SFSymbol.Circle,
            contentDescription = null,
            size = 22.dp,
            tint = if (isPicked) colors.selection else colors.tertiaryText,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(issue.title, style = OpenCodeTextStyles.callout, color = if (isImported) colors.secondaryText else colors.text)
            Text(detail, style = OpenCodeTextStyles.footnote, color = colors.secondaryText)
        }
    }
}

@Composable
private fun ImportProgress(run: IssueImportFeature.Phase.Importing) = Column(
    Modifier.fillMaxWidth().padding(32.dp).semantics(mergeDescendants = true) {},
    verticalArrangement = Arrangement.spacedBy(12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    val colors = OpenCodeTheme.colors
    LinearProgressIndicator(progress = { run.done.toFloat() / run.total }, modifier = Modifier.widthIn(max = 240.dp), color = colors.selection)
    Text(stringResource(R.string.drawer_board_import_progress, run.done + 1, run.total), style = OpenCodeTextStyles.headline, color = colors.text)
    Text(run.current.title, style = OpenCodeTextStyles.callout, color = colors.secondaryText, textAlign = TextAlign.Center)
    Text(stringResource(R.string.drawer_board_import_note), style = OpenCodeTextStyles.footnote, color = colors.secondaryText, textAlign = TextAlign.Center)
}

@Composable
private fun importPlaceholder(state: IssueImportFeature.State, store: ImportStore, openProjects: () -> Unit): WorkspacePlaceholder? =
    when (val phase = state.phase) {
        is IssueImportFeature.Phase.Listed -> when {
            phase.issues.isNotEmpty() -> null
            state.search.isEmpty() && state.label == null && !state.assigned -> WorkspacePlaceholder(
                SFSymbol.CheckmarkCircle,
                stringResource(R.string.drawer_board_import_empty_title),
                stringResource(R.string.drawer_board_import_empty),
            )
            else -> WorkspacePlaceholder(
                SFSymbol.Magnifyingglass,
                stringResource(R.string.drawer_board_import_no_match_title),
                stringResource(R.string.drawer_board_import_no_match),
            )
        }
        is IssueImportFeature.Phase.NoRepository -> WorkspacePlaceholder(
            SFSymbol.QuestionmarkFolder,
            stringResource(R.string.drawer_board_import_no_repository),
            phase.message,
            stringResource(R.string.drawer_projects_open),
            openProjects,
        )
        is IssueImportFeature.Phase.Failed -> WorkspacePlaceholder(
            SFSymbol.ExclamationmarkTriangle,
            stringResource(R.string.drawer_board_import_failed_title),
            phase.message,
            stringResource(CoreR.string.common_try_again),
        ) { store.send(IssueImportFeature.Action.RetryTapped) }
        else -> null
    }
