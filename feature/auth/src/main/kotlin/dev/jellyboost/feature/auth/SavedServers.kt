package dev.jellyboost.feature.auth

import android.text.format.DateUtils
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.ui.component.JellyboostAlertDialog
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.GlassDefaults
import dev.jellyboost.core.ui.theme.JellyfinTypeExtras
import java.time.Instant

private val SavedNameStyle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.W600)
private val LiveDotSize = 8.dp
private const val PULSE_MILLIS = 1_200
private const val PULSE_MIN_ALPHA = 0.35f

/** A saved server as Server Setup draws it: also broadcasting on this network, or not. */
internal data class SavedServerCard(
    val server: SavedServer,
    val onNetwork: Boolean,
    /** "Now" for the "Last used" line, from the view model's clock. */
    val nowMillis: Long,
)

/**
 * Surface 1: servers with a saved account, above the discovered list, current first then most recent. A
 * saved server that is also broadcasting is this one card with an "On this network" pill, never a second
 * card below.
 */
@Composable
internal fun SavedServersSection(
    cards: List<SavedServerCard>,
    onOpen: (SavedServer) -> Unit,
    onSignInAsSomeoneElse: (SavedServer) -> Unit,
    onForget: (SavedServer) -> Unit,
) {
    if (cards.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall)) {
        Text(
            text = stringResource(R.string.saved_servers_title).uppercase(LocalConfiguration.current.locales[0]),
            style = JellyfinTypeExtras.Eyebrow,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        cards.forEach { card ->
            SavedServerCardView(
                card = card,
                onOpen = { onOpen(card.server) },
                onSignInAsSomeoneElse = { onSignInAsSomeoneElse(card.server) },
                onForget = { onForget(card.server) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
@Suppress("LongMethod")
private fun SavedServerCardView(
    card: SavedServerCard,
    onOpen: () -> Unit,
    onSignInAsSomeoneElse: () -> Unit,
    onForget: () -> Unit,
) {
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val server = card.server
    val someoneElse = stringResource(R.string.saved_accounts_someone_else)
    val forget = stringResource(R.string.saved_servers_forget)
    val shape = RoundedCornerShape(Dimens.CardCornerRadius)
    Surface(
        modifier =
            Modifier
                .fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(GlassDefaults.HairlineWidth, GlassDefaults.PanelHairline),
    ) {
        Row(
            modifier =
                Modifier
                    .combinedClickable(
                        role = Role.Button,
                        onClick = onOpen,
                        onLongClick = { menuOpen = true },
                    ).semantics {
                        // On the node TalkBack focuses, and only what the long-press menu offers.
                        customActions =
                            listOfNotNull(
                                CustomAccessibilityAction(someoneElse) {
                                    onSignInAsSomeoneElse()
                                    true
                                },
                                CustomAccessibilityAction(forget) {
                                    onForget()
                                    true
                                }.takeUnless { server.isActive },
                            )
                    }.padding(start = Dimens.SpaceLarge, top = Dimens.SpaceMedium, bottom = Dimens.SpaceMedium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
                ) {
                    Text(text = server.name, style = SavedNameStyle, color = MaterialTheme.colorScheme.onSurface)
                    if (server.isActive) StatusPill(text = stringResource(R.string.saved_servers_current), live = false)
                    if (card.onNetwork) {
                        StatusPill(
                            text = stringResource(R.string.saved_servers_on_network),
                            live = true,
                        )
                    }
                }
                val lastUsed = server.lastUsedAt
                val detail =
                    if (card.onNetwork || server.isActive || lastUsed == null) {
                        pluralStringResource(
                            R.plurals.saved_servers_account_count,
                            server.accounts.size,
                            server.accounts.size,
                        )
                    } else {
                        stringResource(R.string.saved_servers_last_used, relativeDay(lastUsed, card.nowMillis))
                    }
                Text(
                    text = listOfNotNull(server.address, detail).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.saved_servers_more, server.name),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(someoneElse) },
                        onClick = {
                            menuOpen = false
                            onSignInAsSomeoneElse()
                        },
                    )
                    if (!server.isActive) {
                        DropdownMenuItem(
                            text = { Text(forget, color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuOpen = false
                                onForget()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    live: Boolean,
) {
    Row(
        modifier =
            Modifier
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f), CircleShape)
                .padding(horizontal = Dimens.SpaceSmall, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (live) {
            val pulse = rememberInfiniteTransition(label = "live")
            val alpha =
                pulse.animateFloat(
                    initialValue = 1f,
                    targetValue = PULSE_MIN_ALPHA,
                    animationSpec = infiniteRepeatable(tween(PULSE_MILLIS), RepeatMode.Reverse),
                    label = "live-alpha",
                )
            Box(
                modifier =
                    Modifier
                        .size(LiveDotSize)
                        // Read in the draw phase; read in composition it would recompose the pill every frame.
                        .graphicsLayer { this.alpha = alpha.value }
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
        Text(text = text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }
}

/**
 * The checkbox is unchecked by default for the sign-out dialog's reason: a remembered "yes" would cost a
 * weekend's downloads on a shared tablet.
 */
@Composable
internal fun ForgetServerDialog(
    serverName: String,
    onDismiss: () -> Unit,
    onConfirm: (deleteDownloads: Boolean) -> Unit,
) {
    var deleteDownloads by rememberSaveable { mutableStateOf(false) }
    JellyboostAlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onConfirm(deleteDownloads) }) {
                Text(stringResource(R.string.saved_servers_forget_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(dev.jellyboost.core.ui.R.string.action_cancel)) }
        },
        title = { Text(stringResource(R.string.saved_servers_forget_title, serverName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium)) {
                Text(stringResource(R.string.saved_servers_forget_body))
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = deleteDownloads,
                                role = Role.Checkbox,
                                onValueChange = { deleteDownloads = it },
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = deleteDownloads, onCheckedChange = null)
                    Text(stringResource(R.string.saved_servers_forget_downloads))
                }
            }
        },
    )
}

/** "Today", "Yesterday", "3 days ago" — localized by the platform. */
internal fun relativeDay(
    at: Instant,
    nowMillis: Long,
): String =
    DateUtils
        .getRelativeTimeSpanString(at.toEpochMilli(), nowMillis, DateUtils.DAY_IN_MILLIS)
        .toString()
