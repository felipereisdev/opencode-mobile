package ai.opencode.feature.drawer.list

import ai.opencode.core.R as CoreR
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.observe
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.OpenCodeAlertDialog
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.DrawerListFooter
import ai.opencode.feature.drawer.HomeFeature
import ai.opencode.feature.drawer.R
import ai.opencode.feature.drawer.SessionPagesAction
import ai.opencode.feature.drawer.SettleAction
import ai.opencode.feature.drawer.deletableSettledIDs
import ai.opencode.feature.drawer.drawerListFooter
import ai.opencode.feature.drawer.settledRows
import ai.opencode.feature.drawer.settlesOlderPages
import ai.opencode.feature.drawer.style.DrawerMetrics
import ai.opencode.feature.drawer.style.DrawerTunables
import ai.opencode.feature.drawer.style.drawerCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant

/** Board under Catch Up while Board, Wiki & Projects is on. */
@Composable
internal fun BoardEntryRow(regularList: Boolean, onClick: () -> Unit) =
    DrawerEntryRow(SFSymbol.SquareStack, stringResource(R.string.drawer_board_title), null, regularList, onClick, Modifier.testTag("drawer-board"))

/** Settled and its count, while Settle Sessions is on and the list has any. */
@Composable
internal fun SettledEntryRow(count: Int, regularList: Boolean, onClick: () -> Unit) =
    DrawerEntryRow(SFSymbol.CheckmarkCircle, stringResource(R.string.drawer_settled), count, regularList, onClick, Modifier.testTag("drawer-settled"))

/**
 * The Settled page over the drawer's list. As on the Archived page, a tap opens a session and a
 * hold chooses it. Delete All asks first. Its end reads the server's older pages.
 */
@Composable
internal fun SettledPage(
    store: StoreOf<HomeFeature.State, HomeFeature.Action>,
    selectedSessionID: String?,
    checkedIDs: Set<String>,
    select: (sessionID: String) -> Unit,
    held: (sessionID: String) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
) {
    val colors = OpenCodeTheme.colors
    val rows by store.observe { it.settledRows() }
    val canDeleteAll by store.observe { it.deletableSettledIDs.isNotEmpty() }
    val footer by store.observe { state -> state.drawerListFooter.takeIf { state.settlesOlderPages } }
    val pagesRead by store.observe { it.sessionPages.pagesRead }
    val listState = rememberLazyListState()
    LaunchedEffect(footer, pagesRead) {
        if (footer != DrawerListFooter.loading) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == SETTLED_FOOTER } }.collect { shows ->
            if (shows) store.send(HomeFeature.Action.SessionPages(SessionPagesAction.LoadMoreRequested))
        }
    }
    val now = Instant.now()
    Column(modifier.fillMaxSize().background(colors.drawerCanvas).padding(top = contentPadding.calculateTopPadding())) {
        Box(Modifier.fillMaxWidth().padding(horizontal = DrawerMetrics.rowEdge, vertical = 4.dp)) {
            if (header != null) {
                header()
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    OpenCodeIconButton(SFSymbol.ChevronBackward, contentDescription = stringResource(CoreR.string.common_back), onClick = onBack, style = OpenCodeIconButtonStyle.Standard)
                    Text(
                        stringResource(R.string.drawer_settled),
                        style = DrawerTunables.titleFont.font.copy(fontWeight = FontWeight.Bold),
                        color = colors.text,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                    )
                    OpenCodeIconButton(
                        SFSymbol.Trash,
                        contentDescription = stringResource(R.string.drawer_settled_delete_all),
                        onClick = { store.send(HomeFeature.Action.Settle(SettleAction.DeleteAllTapped)) },
                        style = OpenCodeIconButtonStyle.Standard,
                        enabled = canDeleteAll,
                        modifier = Modifier.testTag("settled-delete-all"),
                    )
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding())) {
            items(rows, key = { it.id }) { row ->
                InboxSidebarSessionRow(
                    row = row,
                    now = now,
                    selected = row.id == selectedSessionID,
                    checked = if (checkedIDs.isEmpty()) null else row.id in checkedIDs,
                    select = { select(row.id) },
                    held = { held(row.id) },
                )
            }
            val shown = footer
            if (shown != null) {
                item(key = SETTLED_FOOTER) {
                    DrawerListFooterRow(shown, retry = { store.send(HomeFeature.Action.SessionPages(SessionPagesAction.RetryTapped)) })
                }
            } else if (rows.isEmpty()) {
                item(key = "settled-empty") {
                    Text(
                        stringResource(R.string.drawer_settled_empty),
                        style = OpenCodeTextStyles.body,
                        color = colors.secondaryText,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = InboxSidebarMetrics.edge, vertical = 24.dp),
                    )
                }
            }
        }
    }
}

private const val SETTLED_FOOTER = "settled-footer"

@Composable
internal fun DeleteAllSettledConfirmation(store: StoreOf<HomeFeature.State, HomeFeature.Action>) {
    val pending by store.observe { it.pendingSettledDeletion }
    val count = pending?.size ?: return
    val cancel = { store.send(HomeFeature.Action.Settle(SettleAction.DeleteAllCancelled)) }
    OpenCodeAlertDialog(
        onDismissRequest = cancel,
        title = { Text(pluralStringResource(R.plurals.drawer_settled_delete_all_title, count, count)) },
        text = { Text(stringResource(R.string.drawer_settled_delete_all_message)) },
        confirmButton = {
            TextButton(onClick = { store.send(HomeFeature.Action.Settle(SettleAction.DeleteAllConfirmed)) }) {
                Text(stringResource(R.string.drawer_settled_delete_all), color = OpenCodeTheme.colors.destructive)
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(CoreR.string.common_cancel)) } },
    )
}
