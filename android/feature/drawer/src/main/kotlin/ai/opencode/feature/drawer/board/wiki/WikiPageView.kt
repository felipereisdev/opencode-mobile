package ai.opencode.feature.drawer.board.wiki

import ai.opencode.core.R as CoreR
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.collectState
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.board.MarkdownEditor
import ai.opencode.feature.drawer.board.WhileOnScreen
import ai.opencode.feature.drawer.board.WorkspaceBackButton
import ai.opencode.feature.drawer.board.WorkspaceCloseButton
import ai.opencode.feature.drawer.board.WorkspaceConfirmation
import ai.opencode.feature.drawer.board.WorkspaceDiscardConfirmation
import ai.opencode.feature.drawer.board.WorkspaceField
import ai.opencode.feature.drawer.board.WorkspaceMarkdown
import ai.opencode.feature.drawer.board.WorkspaceMenu
import ai.opencode.feature.drawer.board.WorkspaceMenuItem
import ai.opencode.feature.drawer.board.WorkspacePlaceholder
import ai.opencode.feature.drawer.board.WorkspaceScaffold
import ai.opencode.feature.drawer.board.WorkspaceSubmitButton
import ai.opencode.feature.drawer.board.WorkspaceTextRow
import ai.opencode.feature.drawer.board.relativeTime
import ai.opencode.feature.settings.SettingsButtonRow
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsRowFrame
import ai.opencode.feature.settings.SettingsRowText
import ai.opencode.feature.settings.SettingsSection
import ai.opencode.feature.settings.footerText
import ai.opencode.feature.settings.settingsSection
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.WikiVersion
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp

private typealias WikiPageStore = StoreOf<WikiPageFeature.State, WikiPageFeature.Action>

@Composable
internal fun WikiPageView(store: WikiPageStore, back: () -> Unit, edit: () -> Unit, showVersions: () -> Unit) {
    val state by store.collectState()
    val page = state.page
    WhileOnScreen(store, WikiPageFeature.Action.Appeared, WikiPageFeature.Action.Disappeared)
    WorkspaceScaffold(
        title = state.title,
        navigation = { WorkspaceBackButton(back) },
        actions = {
            if (page != null && !state.isGone) {
                OpenCodeIconButton(
                    SFSymbol.Pencil,
                    contentDescription = stringResource(CoreR.string.common_edit),
                    onClick = edit,
                    modifier = Modifier.testTag("wiki-edit"),
                    style = OpenCodeIconButtonStyle.Standard,
                )
                WorkspaceMenu("wiki-page-more") { dismiss ->
                    if (page.version > 1) {
                        WorkspaceMenuItem(stringResource(R.string.drawer_wiki_versions), SFSymbol.ClockArrowCirclepath, dismiss) {
                            store.send(WikiPageFeature.Action.HistoryTapped)
                            showVersions()
                        }
                    }
                    WorkspaceMenuItem(stringResource(R.string.drawer_wiki_delete), SFSymbol.Trash, dismiss, enabled = !state.isBusy, isDestructive = true) {
                        store.send(WikiPageFeature.Action.DeleteTapped)
                    }
                }
            }
        },
        error = state.error,
        onErrorDismiss = { store.send(WikiPageFeature.Action.ErrorDismissed) },
        isLoading = page == null && !state.isGone && state.loadError == null,
        placeholder = when {
            state.isGone -> WorkspacePlaceholder(SFSymbol.BookClosed, stringResource(R.string.drawer_wiki_page_gone))
            state.loadError != null -> WorkspacePlaceholder(
                SFSymbol.WifiExclamationmark,
                stringResource(R.string.drawer_wiki_page_load_failed_title),
                state.loadError,
                stringResource(CoreR.string.common_try_again),
            ) { store.send(WikiPageFeature.Action.Polled) }
            else -> null
        },
    ) {
        if (page == null || state.isGone) return@WorkspaceScaffold
        item(key = "page") {
            val colors = OpenCodeTheme.colors
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(page.title, style = OpenCodeTextStyles.title1.copy(fontWeight = FontWeight.SemiBold), color = colors.text, modifier = Modifier.semantics { heading() })
                Text(page.summary, style = OpenCodeTextStyles.callout, color = colors.secondaryText)
                Text(
                    stringResource(R.string.drawer_wiki_version_updated, page.version, relativeTime(page.time.updatedAt)),
                    style = OpenCodeTextStyles.footnote,
                    color = colors.secondaryText,
                )
            }
        }
        item(key = "content") {
            if (page.content.isBlank()) {
                WorkspaceTextRow(stringResource(R.string.drawer_wiki_page_empty))
            } else {
                WorkspaceMarkdown(page.content, state.server, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            }
        }
    }
    if (state.isConfirmingDelete) {
        WorkspaceConfirmation(
            stringResource(R.string.drawer_wiki_delete_title),
            stringResource(R.string.drawer_wiki_delete_message, state.title),
            stringResource(CoreR.string.common_delete),
            onConfirm = { store.send(WikiPageFeature.Action.DeleteConfirmed) },
            onDismiss = { store.send(WikiPageFeature.Action.DeleteCancelled) },
        )
    }
}

/** The versions of one page before a change replaced them. */
@Composable
internal fun WikiPageVersionsView(store: WikiPageStore, back: () -> Unit) {
    val state by store.collectState()
    // A restore closes the history.
    LaunchedEffect(state.versions == null) { if (state.versions == null) back() }
    val leave = { store.send(WikiPageFeature.Action.HistoryClosed) }
    BackHandler(onBack = leave)
    VersionsView(
        title = stringResource(R.string.drawer_wiki_versions),
        emptyTitle = stringResource(R.string.drawer_wiki_versions_empty),
        line = R.string.drawer_wiki_version_replaced,
        versions = state.versions ?: WikiPageFeature.Versions.Loading,
        server = state.server,
        isBusy = state.isBusy,
        error = state.error,
        onErrorDismiss = { store.send(WikiPageFeature.Action.ErrorDismissed) },
        back = leave,
    ) { store.send(WikiPageFeature.Action.RestoreTapped(it)) }
}

/** The pages deleted from a project's wiki. */
@Composable
internal fun WikiDeletedView(store: StoreOf<WikiDeletedFeature.State, WikiDeletedFeature.Action>, back: () -> Unit) {
    val state by store.collectState()
    LaunchedEffect(store) { store.send(WikiDeletedFeature.Action.Appeared) }
    VersionsView(
        title = stringResource(R.string.drawer_wiki_deleted),
        emptyTitle = stringResource(R.string.drawer_wiki_deleted_empty),
        line = R.string.drawer_wiki_version_deleted,
        versions = state.pages,
        server = state.server,
        isBusy = state.busyID != null,
        error = state.error,
        onErrorDismiss = { store.send(WikiDeletedFeature.Action.ErrorDismissed) },
        back = back,
    ) { store.send(WikiDeletedFeature.Action.RestoreTapped(it)) }
}

/** What each version said, and Restore. */
@Composable
private fun VersionsView(
    title: String,
    emptyTitle: String,
    @StringRes line: Int,
    versions: WikiPageFeature.Versions,
    server: OpenCodeServer,
    isBusy: Boolean,
    error: String?,
    onErrorDismiss: () -> Unit,
    back: () -> Unit,
    restore: (String) -> Unit,
) = WorkspaceScaffold(
    title = title,
    navigation = { WorkspaceBackButton(back) },
    error = error,
    onErrorDismiss = onErrorDismiss,
    isLoading = versions == WikiPageFeature.Versions.Loading,
    placeholder = when (versions) {
        is WikiPageFeature.Versions.Failed ->
            WorkspacePlaceholder(SFSymbol.WifiExclamationmark, stringResource(R.string.drawer_wiki_versions_failed_title), versions.message)
        is WikiPageFeature.Versions.Loaded -> if (versions.versions.isEmpty()) WorkspacePlaceholder(SFSymbol.Clock, emptyTitle) else null
        WikiPageFeature.Versions.Loading -> null
    },
) {
    val loaded = (versions as? WikiPageFeature.Versions.Loaded)?.versions.orEmpty()
    items(loaded, key = { it.id }) { version -> VersionCard(version, line, server, isBusy) { restore(version.id) } }
}

@Composable
private fun VersionCard(version: WikiVersion, @StringRes line: Int, server: OpenCodeServer, isBusy: Boolean, restore: () -> Unit) = SettingsSection {
    var showsContent by rememberSaveable { mutableStateOf(false) }
    SettingsRowFrame {
        SettingsRowText(version.title, stringResource(line, version.version, relativeTime(version.replacedAt)), Modifier.weight(1f))
    }
    SettingsDivider()
    SettingsButtonRow(
        stringResource(if (showsContent) R.string.drawer_wiki_hide_content else R.string.drawer_wiki_show_content),
        onClick = { showsContent = !showsContent },
    )
    if (showsContent) WorkspaceMarkdown(version.content, server, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
    SettingsDivider()
    SettingsButtonRow(stringResource(R.string.drawer_wiki_restore), onClick = restore, enabled = !isBusy)
}

/** A new page, or an edit; [page] is the page being edited, which shows what was saved. */
@Composable
internal fun WikiEditorView(store: StoreOf<WikiEditorFeature.State, WikiEditorFeature.Action>, page: WikiPageStore?, back: () -> Unit) {
    val state by store.collectState()
    var isDiscarding by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.saved) {
        val saved = state.saved ?: return@LaunchedEffect
        page?.send(WikiPageFeature.Action.PageSaved(saved))
        back()
    }
    val leave = { if (state.isSaving) Unit else if (state.hasChanges) isDiscarding = true else back() }
    BackHandler(enabled = state.isSaving || state.hasChanges, onBack = leave)
    val isNew = state.page == null
    val enabled = !state.isSaving
    val left = WikiEditorFeature.SUMMARY_LIMIT - state.summary.length
    val leftText = stringResource(R.string.drawer_wiki_summary_left, left)
    val content = stringResource(R.string.drawer_wiki_content)
    val reloadFooter = stringResource(R.string.drawer_wiki_reload_footer)
    WorkspaceScaffold(
        title = stringResource(if (isNew) R.string.drawer_wiki_new_page else R.string.drawer_wiki_edit_page),
        navigation = { WorkspaceCloseButton(leave, enabled = enabled) },
        actions = {
            val title = if (isNew) stringResource(R.string.drawer_workspace_create) else stringResource(CoreR.string.common_save)
            WorkspaceSubmitButton(title, state.isSaving, state.canSave, Modifier.testTag("wiki-save")) { store.send(WikiEditorFeature.Action.SaveTapped) }
        },
    ) {
        state.error?.let { error ->
            settingsSection(key = "error", footer = if (state.offersReload) footerText(reloadFooter) else null) {
                WorkspaceTextRow(error, color = OpenCodeTheme.colors.danger)
                if (state.offersReload) {
                    SettingsDivider()
                    SettingsButtonRow(
                        stringResource(R.string.drawer_wiki_reload),
                        onClick = { store.send(WikiEditorFeature.Action.ReloadTapped) },
                        modifier = Modifier.testTag("wiki-reload"),
                        enabled = enabled,
                    )
                }
            }
        }
        item(key = "fields") {
            SettingsSection(
                footer = if (left < 40) {
                    { Text(leftText, style = OpenCodeTextStyles.footnote, color = if (left < 0) OpenCodeTheme.colors.danger else OpenCodeTheme.colors.secondaryText) }
                } else {
                    null
                },
            ) {
                WorkspaceField(
                    stringResource(R.string.drawer_wiki_page_title),
                    state.title,
                    { store.send(WikiEditorFeature.Action.TitleChanged(it)) },
                    placeholder = stringResource(R.string.drawer_wiki_page_title_prompt),
                    enabled = enabled,
                )
                if (isNew) {
                    WorkspaceField(
                        stringResource(R.string.drawer_wiki_slug),
                        state.slug,
                        { store.send(WikiEditorFeature.Action.SlugChanged(it)) },
                        placeholder = stringResource(R.string.drawer_wiki_slug_prompt),
                        enabled = enabled,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    )
                }
                WorkspaceField(
                    stringResource(R.string.drawer_wiki_summary),
                    state.summary,
                    { store.send(WikiEditorFeature.Action.SummaryChanged(it)) },
                    placeholder = stringResource(R.string.drawer_wiki_summary_prompt),
                    enabled = enabled,
                    singleLine = false,
                )
            }
        }
        settingsSection(key = "content", header = content) {
            MarkdownEditor(
                label = content,
                placeholder = stringResource(R.string.drawer_wiki_content_prompt),
                text = state.content,
                onTextChange = { store.send(WikiEditorFeature.Action.ContentChanged(it)) },
                server = state.server,
                enabled = enabled,
                minLines = 12,
            )
        }
    }
    if (isDiscarding) {
        WorkspaceDiscardConfirmation(
            stringResource(R.string.drawer_workspace_discard_changes),
            onDiscard = {
                isDiscarding = false
                back()
            },
            onDismiss = { isDiscarding = false },
        )
    }
}
