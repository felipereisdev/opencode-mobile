package ai.opencode.feature.drawer.board

import ai.opencode.core.ui.OpenCodeContentUnavailable
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeSearchField
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.composer.OpenCodeBottomSheet
import ai.opencode.feature.drawer.R
import ai.opencode.feature.settings.SettingsDropdownChevron
import ai.opencode.feature.settings.SettingsRowFrame
import ai.opencode.feature.settings.SettingsText
import ai.opencode.server.model.OpenCodeModel
import ai.opencode.server.model.OpenCodeModelRef
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** A row that opens the list of models. [emptyTitle] is what no model means. */
@Composable
internal fun RoleModelRow(
    title: String,
    emptyTitle: String,
    selection: OpenCodeModelRef?,
    choices: ModelChoices,
    onPick: (OpenCodeModelRef?) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    enabled: Boolean = true,
) {
    var isShown by rememberSaveable { mutableStateOf(false) }
    val value = selection?.let(choices::title) ?: emptyTitle
    SettingsRowFrame(
        modifier.semantics(mergeDescendants = true) { stateDescription = value },
        onClick = { isShown = true },
        enabled = enabled,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = SettingsText.title, color = OpenCodeTheme.colors.text)
            Text(value, style = SettingsText.summary, color = OpenCodeTheme.colors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (hint != null) Text(hint, style = OpenCodeTextStyles.caption1, color = OpenCodeTheme.colors.secondaryText)
        }
        if (enabled) SettingsDropdownChevron() else WorkspaceSpinner()
    }
    if (isShown) {
        RoleModelSheet(title, emptyTitle, selection, choices, onDismiss = { isShown = false }) {
            isShown = false
            onPick(it)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoleModelSheet(
    title: String,
    emptyTitle: String,
    selection: OpenCodeModelRef?,
    choices: ModelChoices,
    onDismiss: () -> Unit,
    onPick: (OpenCodeModelRef?) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val providers = remember(choices, query) { choices.providers(query) }
    val selected = selection?.let(choices::model)
    OpenCodeBottomSheet(onDismiss, rememberModalBottomSheetState(skipPartiallyExpanded = true), Modifier.imePadding()) {
        Text(
            title,
            style = OpenCodeTextStyles.headline,
            color = OpenCodeTheme.colors.text,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() },
        )
        OpenCodeSearchField(
            query,
            { query = it },
            stringResource(R.string.drawer_board_model_search),
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            if (query.isBlank()) item(key = "empty") { ModelRow(emptyTitle, null, isSelected = selection == null) { onPick(null) } }
            if (providers.isEmpty()) {
                item(key = "none") {
                    if (choices.models.isEmpty()) {
                        OpenCodeContentUnavailable(
                            SFSymbol.Cpu,
                            stringResource(R.string.drawer_board_models_none),
                            Modifier.fillMaxWidth(),
                            description = stringResource(R.string.drawer_board_models_none_detail),
                        )
                    } else {
                        OpenCodeContentUnavailable(SFSymbol.Magnifyingglass, stringResource(R.string.drawer_board_models_no_match), Modifier.fillMaxWidth())
                    }
                }
            }
            for (provider in providers) {
                item(key = "provider-${provider.id}") {
                    Text(
                        provider.title,
                        style = SettingsText.header,
                        color = OpenCodeTheme.colors.secondaryText,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                    )
                }
                items(provider.models, key = { "model-${it.id}" }) { model ->
                    ModelChoiceRow(model, isSelected = model == selected, variant = selection?.variant, onPick)
                }
            }
        }
    }
}

/** A model; one with reasoning variants asks which. */
@Composable
private fun ModelChoiceRow(model: OpenCodeModel, isSelected: Boolean, variant: String?, onPick: (OpenCodeModelRef?) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        ModelRow(model.name, if (isSelected) variant?.let(ModelChoices::variantTitle) else null, isSelected) {
            if (model.variants.isEmpty()) onPick(model.ref) else isOpen = true
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.drawer_board_model_default_effort)) }, onClick = { onPick(model.ref) })
            for (option in model.variants) {
                DropdownMenuItem(text = { Text(ModelChoices.variantTitle(option)) }, onClick = { onPick(model.ref(option)) })
            }
        }
    }
}

@Composable
private fun ModelRow(title: String, detail: String?, isSelected: Boolean, onClick: () -> Unit) {
    val colors = OpenCodeTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { selected = isSelected }
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .testTag("role-model"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = OpenCodeTextStyles.body.copy(fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal),
            color = colors.text,
            modifier = Modifier.weight(1f),
        )
        if (detail != null) Text(detail, style = OpenCodeTextStyles.footnote, color = colors.secondaryText)
        if (isSelected) OpenCodeIcon(SFSymbol.Checkmark, contentDescription = null, size = 18.dp, tint = colors.selection)
    }
}
