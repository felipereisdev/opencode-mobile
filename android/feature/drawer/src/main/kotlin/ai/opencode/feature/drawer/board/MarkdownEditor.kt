package ai.opencode.feature.drawer.board

import ai.opencode.core.R as CoreR
import ai.opencode.core.ui.OpenCodeAlertDialog
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.OpenCodeTextField
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.settings.SettingsSegmentedControl
import ai.opencode.server.OpenCodeServer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * A Markdown field with Write and Preview, and the formatting buttons in a row under the words.
 * [attach] null leaves files out (the wiki has none).
 */
@Composable
internal fun MarkdownEditor(
    label: String,
    placeholder: String,
    text: String,
    onTextChange: (String) -> Unit,
    server: OpenCodeServer,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minLines: Int = 6,
    isUploading: Boolean = false,
    attach: ((BoardFile) -> Unit)? = null,
    /** Markdown for a file that finished uploading, put at the cursor. */
    insertion: MarkdownInsertion? = null,
) {
    var isPreviewing by rememberSaveable { mutableStateOf(false) }
    var saved by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    // The words are the store's; the field keeps only the cursor.
    val field = if (saved.text == text) saved else TextFieldValue(text, TextRange(text.length))
    val current by rememberUpdatedState(field)
    val focus = remember { FocusRequester() }

    fun commit(edit: MarkdownFormat.Edit) {
        saved = TextFieldValue(edit.text, edit.selection)
        onTextChange(edit.text)
    }

    // What was inserted before this field appeared is in the text already.
    var inserted by rememberSaveable { mutableStateOf(insertion?.id) }
    LaunchedEffect(insertion?.id) {
        if (insertion == null || insertion.id == inserted) return@LaunchedEffect
        inserted = insertion.id
        commit(MarkdownFormat.insert(insertion.markdown, current.text, current.selection.max))
    }

    val write = stringResource(R.string.drawer_board_editor_write)
    val preview = stringResource(R.string.drawer_board_editor_preview)
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        SettingsSegmentedControl(listOf(false, true), isPreviewing, { if (it) preview else write }, { isPreviewing = it })
        if (isPreviewing) {
            Box(Modifier.fillMaxWidth().heightIn(min = 160.dp).padding(vertical = 8.dp)) {
                if (text.isBlank()) {
                    Text(
                        stringResource(R.string.drawer_board_editor_preview_empty),
                        style = OpenCodeTextStyles.footnote,
                        color = OpenCodeTheme.colors.secondaryText,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    WorkspaceMarkdown(text, server)
                }
            }
        } else {
            OpenCodeTextField(
                value = field,
                onValueChange = {
                    saved = it
                    if (it.text != text) onTextChange(it.text)
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label }.testTag("markdown-editor"),
                placeholder = placeholder,
                enabled = enabled,
                minLines = minLines,
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                if (attach != null) BoardFileButton(isUploading, enabled, attach)
                for (format in MarkdownFormat.entries) {
                    MarkdownFormatButton(format, enabled) {
                        commit(format.apply(field.text, field.selection))
                        focus.requestFocus()
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownFormatButton(format: MarkdownFormat, enabled: Boolean, onClick: () -> Unit) {
    val tint = OpenCodeTheme.colors.secondaryText
    val title = format.title
    Box(
        Modifier
            .size(48.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = title },
        contentAlignment = Alignment.Center,
    ) {
        val symbol = format.symbol
        if (symbol != null) {
            OpenCodeIcon(symbol, contentDescription = null, size = 20.dp, tint = tint)
        } else {
            val style = if (format == MarkdownFormat.bold) {
                OpenCodeTextStyles.callout.copy(fontWeight = FontWeight.Bold)
            } else {
                OpenCodeTextStyles.callout.copy(fontStyle = FontStyle.Italic)
            }
            Text(title.take(1), style = style, color = tint)
        }
    }
}

/** Attach: a photo from the library, or a file. */
@Composable
internal fun BoardFileButton(isUploading: Boolean, enabled: Boolean, pick: (BoardFile) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val currentPick by rememberUpdatedState(pick)
    var isOpen by remember { mutableStateOf(false) }
    var isReading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    fun deliver(uri: Uri?) {
        if (uri == null) return
        isReading = true
        scope.launch {
            val file = BoardFile.read(resolver, uri)
            isReading = false
            if (file == null) failed = true else currentPick(file)
        }
    }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { deliver(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { deliver(it) }
    if (isUploading || isReading) {
        val uploading = stringResource(R.string.drawer_board_uploading)
        Box(Modifier.size(48.dp).semantics { contentDescription = uploading }, contentAlignment = Alignment.Center) { WorkspaceSpinner() }
    } else {
        Box {
            OpenCodeIconButton(
                SFSymbol.Paperclip,
                contentDescription = stringResource(R.string.drawer_board_attach),
                onClick = { isOpen = true },
                modifier = Modifier.testTag("board-attach"),
                style = OpenCodeIconButtonStyle.Standard,
                iconSize = 20.dp,
                tint = OpenCodeTheme.colors.secondaryText,
                enabled = enabled,
            )
            DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.drawer_board_attach_photo)) },
                    leadingIcon = { OpenCodeIcon(SFSymbol.Photo, contentDescription = null, size = 20.dp) },
                    onClick = {
                        isOpen = false
                        photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.drawer_board_attach_file)) },
                    leadingIcon = { OpenCodeIcon(SFSymbol.Folder, contentDescription = null, size = 20.dp) },
                    onClick = {
                        isOpen = false
                        files.launch(arrayOf("*/*"))
                    },
                )
            }
        }
    }
    if (failed) {
        OpenCodeAlertDialog(
            onDismissRequest = { failed = false },
            title = { Text(stringResource(R.string.drawer_board_attach_unreadable_title)) },
            text = { Text(stringResource(R.string.drawer_board_attach_unreadable)) },
            confirmButton = { TextButton(onClick = { failed = false }) { Text(stringResource(CoreR.string.common_ok)) } },
        )
    }
}
