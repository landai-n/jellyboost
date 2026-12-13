package dev.jellyboost.core.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RemoveDone
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jellyboost.core.common.selection.SelectionAction
import dev.jellyboost.core.common.selection.SelectionIntent
import dev.jellyboost.core.ui.R
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.core.ui.theme.glassSurface
import dev.jellyboost.core.ui.theme.popShadow

private val SelectionBarHeight = 60.dp

private val SelectionBarPadding = 8.dp

private val SelectionCountLabel =
    TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.W600,
    )

/**
 * Carries its own status-bar inset: there is no `TopAppBar` to supply one and both call sites draw
 * at the very top of the window.
 *
 * @param showSelectAll only where "all" is a definite set — the library grid pages its content.
 * @param menu entries behind a "More actions" button, drawn only when there is at least one.
 */
@Composable
fun SelectionAppBar(
    count: Int,
    onIntent: (SelectionIntent) -> Unit,
    modifier: Modifier = Modifier,
    showSelectAll: Boolean = false,
    menu: List<SelectionMenuEntry> = emptyList(),
) {
    Row(
        modifier =
            modifier
                .windowInsetsPadding(WindowInsets.statusBars)
                .fillMaxWidth()
                .padding(horizontal = Dimens.ScreenPadding, vertical = Dimens.SpaceSmall)
                // A minimum, not a fixed height (see `GlassBottomNav`): a hard 60dp clipped the
                // count label at accessibility font scales.
                .heightIn(min = SelectionBarHeight)
                .popShadow(CircleShape)
                .glassSurface(CircleShape)
                .padding(horizontal = SelectionBarPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall),
    ) {
        GlassIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(R.string.selection_close),
            onClick = { onIntent(SelectionIntent.Clear) },
        )
        val countLabel = pluralStringResource(R.plurals.selection_count, count, count)
        Text(
            text = countLabel,
            style = SelectionCountLabel,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // Polite live region so each tap's new count is announced, with the untruncated string:
            // the visible one ellipsizes to "4 sel…" at narrow widths.
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = Dimens.SpaceSmall)
                    .semantics {
                        contentDescription = countLabel
                        liveRegion = LiveRegionMode.Polite
                    },
        )
        if (showSelectAll) {
            GlassIconButton(
                icon = Icons.Filled.SelectAll,
                contentDescription = stringResource(R.string.selection_select_all),
                onClick = { onIntent(SelectionIntent.SelectAll) },
            )
        }
        SelectionActionButton(action = SelectionAction.MARK_WATCHED, onIntent = onIntent)
        SelectionActionButton(action = SelectionAction.MARK_UNWATCHED, onIntent = onIntent)
        SelectionActionButton(action = SelectionAction.DOWNLOAD, onIntent = onIntent)
        if (menu.isNotEmpty()) SelectionMenu(entries = menu)
    }
}

/** An action a screen adds to the selection bar's "More actions" menu; [label] is already resolved. */
@Immutable
data class SelectionMenuEntry(
    val label: String,
    val onClick: () -> Unit,
)

/** The menu is a sibling of its button inside one `Box`, so it anchors to the button. */
@Composable
private fun SelectionMenu(entries: List<SelectionMenuEntry>) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        GlassIconButton(
            icon = Icons.Filled.MoreVert,
            contentDescription = stringResource(R.string.selection_more_actions),
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            entries.forEach { entry ->
                DropdownMenuItem(
                    text = { Text(entry.label) },
                    onClick = {
                        expanded = false
                        entry.onClick()
                    },
                )
            }
        }
    }
}

@Composable
private fun SelectionActionButton(
    action: SelectionAction,
    onIntent: (SelectionIntent) -> Unit,
) {
    GlassIconButton(
        icon =
            when (action) {
                SelectionAction.MARK_WATCHED -> Icons.Filled.Check
                SelectionAction.MARK_UNWATCHED -> Icons.Filled.RemoveDone
                SelectionAction.DOWNLOAD -> Icons.Outlined.Download
            },
        contentDescription =
            stringResource(
                when (action) {
                    SelectionAction.MARK_WATCHED -> R.string.selection_mark_watched
                    SelectionAction.MARK_UNWATCHED -> R.string.selection_mark_unwatched
                    SelectionAction.DOWNLOAD -> R.string.selection_download
                },
            ),
        onClick = { onIntent(SelectionIntent.Run(action)) },
    )
}

@Preview(name = "SelectionAppBar", showBackground = true, backgroundColor = 0xFF101010, widthDp = 420)
@Composable
private fun SelectionAppBarPreview() {
    JellyfinTheme {
        SelectionAppBar(count = 4, onIntent = {}, showSelectAll = true)
    }
}
