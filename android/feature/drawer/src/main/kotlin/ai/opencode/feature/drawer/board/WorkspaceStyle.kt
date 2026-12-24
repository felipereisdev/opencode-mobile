package ai.opencode.feature.drawer.board

import ai.opencode.core.R as CoreR
import ai.opencode.core.ui.OpenCodeAlertDialog
import ai.opencode.core.ui.OpenCodeContentUnavailable
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.OpenCodeTextField
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.OpenCodeTopBar
import ai.opencode.core.ui.OpenCodeTopBarBackButton
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.settings.SettingsRowFrame
import ai.opencode.feature.settings.SettingsText
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import java.time.Instant

/** A page's readable width. */
internal val WorkspaceContentWidth = 720.dp

internal val BoardTone.color: Color
    @Composable @ReadOnlyComposable get() = when (this) {
        BoardTone.quiet -> OpenCodeTheme.colors.secondaryText
        BoardTone.active -> OpenCodeTheme.colors.signal
        BoardTone.attention -> OpenCodeTheme.colors.warning
        BoardTone.success -> OpenCodeTheme.colors.diffAddedText
        BoardTone.danger -> OpenCodeTheme.colors.danger
    }

/** What a page says in place of its content. */
internal data class WorkspacePlaceholder(
    val symbol: SFSymbol,
    val title: String,
    val description: String? = null,
    val action: String? = null,
    val onAction: () -> Unit = {},
)

/** A page of the workspace: its bar, an error that a tap dismisses, and its list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceScaffold(
    title: String,
    navigation: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    /** Stays under the bar while the list scrolls. */
    header: (@Composable () -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    error: String? = null,
    onErrorDismiss: () -> Unit = {},
    isLoading: Boolean = false,
    placeholder: WorkspacePlaceholder? = null,
    /** The height of the rows the placeholder sits under. */
    placeholderInset: Dp = 0.dp,
    content: LazyListScope.() -> Unit,
) {
    val canvas = OpenCodeTheme.colors.groupedCanvas
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = canvas,
        topBar = {
            OpenCodeTopBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
                navigation = navigation,
                actions = actions,
                scrollBehavior = scrollBehavior,
                containerColor = canvas,
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            header?.invoke()
            Box(Modifier.weight(1f)) {
                BoxWithConstraints(
                    Modifier.fillMaxSize().consumeWindowInsets(PaddingValues(bottom = padding.calculateBottomPadding())).imePadding(),
                ) {
                    val placeholderHeight = max(maxHeight - padding.calculateBottomPadding() - 24.dp - placeholderInset, 0.dp)
                    val side = max((maxWidth - WorkspaceContentWidth) / 2, 0.dp)
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = side, end = side, bottom = padding.calculateBottomPadding() + 24.dp),
                    ) {
                        if (error != null) item(key = "workspace-error") { WorkspaceErrorRow(error, onErrorDismiss) }
                        content()
                        if (isLoading || placeholder != null) {
                            item(key = "workspace-placeholder") {
                                Box(Modifier.fillMaxWidth().heightIn(min = placeholderHeight), contentAlignment = Alignment.Center) {
                                    if (isLoading) {
                                        CircularProgressIndicator(Modifier.testTag("workspace-loading"))
                                    } else if (placeholder != null) {
                                        OpenCodeContentUnavailable(
                                            placeholder.symbol,
                                            placeholder.title,
                                            Modifier.testTag("workspace-placeholder"),
                                            description = placeholder.description,
                                            action = placeholder.action,
                                            onAction = placeholder.onAction,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The bar button of a page that goes back to the one under it. */
@Composable
internal fun WorkspaceBackButton(onClick: () -> Unit) = OpenCodeTopBarBackButton(onClick)

/** The bar button of a form, which leaves without saving. */
@Composable
internal fun WorkspaceCloseButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) = OpenCodeIconButton(
    SFSymbol.Xmark,
    contentDescription = stringResource(CoreR.string.common_close),
    onClick = onClick,
    modifier = modifier,
    style = OpenCodeIconButtonStyle.Standard,
    enabled = enabled,
)

/** A form's Save or Create, a spinner while it's sent. */
@Composable
internal fun WorkspaceSubmitButton(title: String, isBusy: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (isBusy) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { WorkspaceSpinner() }
    } else {
        TextButton(onClick = onClick, enabled = enabled, modifier = modifier) { Text(title, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
internal fun WorkspaceSpinner(modifier: Modifier = Modifier) = CircularProgressIndicator(modifier.size(18.dp), strokeWidth = 2.dp)

/** A few words on a tinted fill: a pull request's state, a task's kind. */
@Composable
internal fun WorkspaceBadge(title: String, tone: BoardTone = BoardTone.quiet, symbol: SFSymbol? = null) {
    val color = tone.color
    Row(
        Modifier.background(color.copy(alpha = 0.13f), CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) OpenCodeIcon(symbol, contentDescription = null, size = 14.dp, tint = color)
        Text(title, style = OpenCodeTextStyles.caption1.copy(fontWeight = FontWeight.Medium), color = color)
    }
}

/** An error over a page's content, dismissed by a tap. */
@Composable
internal fun WorkspaceErrorRow(message: String, onDismiss: () -> Unit) {
    val color = OpenCodeTheme.colors.danger
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = stringResource(CoreR.string.common_dismiss), onClick = onDismiss)
            .heightIn(min = 48.dp)
            .padding(horizontal = 32.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .testTag("workspace-error"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OpenCodeIcon(SFSymbol.ExclamationmarkCircleFill, contentDescription = null, size = 18.dp, tint = color)
        Text(message, style = OpenCodeTextStyles.footnote.copy(fontWeight = FontWeight.Medium), color = color, modifier = Modifier.weight(1f))
        OpenCodeIcon(SFSymbol.Xmark, contentDescription = null, size = 14.dp, tint = color)
    }
}

/** A quiet line on a section's card: nothing yet, loading, why something isn't there. */
@Composable
internal fun WorkspaceTextRow(text: String, color: Color = OpenCodeTheme.colors.secondaryText, isBusy: Boolean = false) {
    SettingsRowFrame {
        if (isBusy) WorkspaceSpinner()
        Text(text, style = SettingsText.summary, color = color, modifier = Modifier.weight(1f))
    }
}

/** A text field on a section's card. */
@Composable
internal fun WorkspaceField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) = OpenCodeTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
    label = label,
    placeholder = placeholder,
    enabled = enabled,
    singleLine = singleLine,
    keyboardOptions = keyboardOptions,
    visualTransformation = visualTransformation,
)

/** A question whose confirmation can't be undone. */
@Composable
internal fun WorkspaceConfirmation(title: String, text: String?, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) = OpenCodeAlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = text?.let { { Text(it) } },
    confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = OpenCodeTheme.colors.destructive) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(CoreR.string.common_cancel)) } },
)

/** Asks before a form's changes are lost. */
@Composable
internal fun WorkspaceDiscardConfirmation(title: String, onDiscard: () -> Unit, onDismiss: () -> Unit) =
    WorkspaceConfirmation(title, null, stringResource(R.string.drawer_workspace_discard), onDiscard, onDismiss)

/** “5 minutes ago”. */
@Composable
internal fun relativeTime(date: Instant, now: Instant = Instant.now()): String {
    if (now.toEpochMilli() - date.toEpochMilli() < DateUtils.MINUTE_IN_MILLIS) return stringResource(R.string.drawer_workspace_just_now)
    return DateUtils.getRelativeTimeSpanString(date.toEpochMilli(), now.toEpochMilli(), DateUtils.MINUTE_IN_MILLIS).toString()
}
