package dev.jellyboost.core.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jellyboost.core.ui.R
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.GlassDefaults

private val ChipMinHeight = 60.dp
private val AvatarSize = 40.dp
private val BadgeSize = 16.dp
private const val DISABLED_ALPHA = 0.45f

/**
 * One saved account: avatar, name, and a second line that says what a tap will do. Shared by the
 * saved-accounts screen and the account switcher, so the two can never describe an account differently.
 *
 * One spoken sentence: the whole chip is a single node. When the second line is news (switching,
 * needs a sign-in) it is the node's [stateDescription] and the description is the name alone, so it is
 * spoken once; otherwise the description is the name and the second line. *Remove* is a custom action
 * so it is reachable without a long-press.
 *
 * @param detail the second line in the [AccountChipState.READY] state ("Last used today", "Current").
 * @param onRemove `null` when the account cannot be removed here (the active one).
 * @param onClickLabel what a tap does, when the caller's tap is not the state's own (the current
 *   account in the switcher closes it).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
@Suppress("LongParameterList", "LongMethod")
fun AccountChip(
    name: String,
    avatarUrl: String?,
    state: AccountChipState,
    detail: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongPress: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onClickLabel: String? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    val secondLine =
        when (state) {
            AccountChipState.READY -> detail
            AccountChipState.NEEDS_SIGN_IN -> stringResource(R.string.account_chip_needs_sign_in)
            AccountChipState.SWITCHING -> stringResource(R.string.account_chip_switching)
            AccountChipState.CONFIRM_REMOVE -> stringResource(R.string.account_chip_remove_question)
        }
    val removeLabel = stringResource(R.string.account_chip_remove)
    val spoken = AccountChipSpeech.of(name, secondLine, state)
    val clickLabel =
        onClickLabel ?: when (state) {
            AccountChipState.CONFIRM_REMOVE -> removeLabel
            AccountChipState.NEEDS_SIGN_IN -> stringResource(R.string.account_chip_action_sign_in)
            else -> stringResource(R.string.account_chip_action_switch)
        }
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = ChipMinHeight)
                .alpha(if (enabled || state == AccountChipState.SWITCHING) 1f else DISABLED_ALPHA)
                .clip(RoundedCornerShape(Dimens.CardCornerRadius))
                .combinedClickable(
                    enabled = enabled,
                    onClickLabel = clickLabel,
                    role = Role.Button,
                    onLongClick = onLongPress,
                    onClick = onClick,
                ).accountChipSemantics(
                    description = spoken.description,
                    announced = spoken.announced,
                    clickLabel = clickLabel.takeIf { enabled },
                    onClick = onClick,
                    remove = removeAction(onRemove.takeIf { enabled && state.offersRemove }, removeLabel),
                ),
        shape = RoundedCornerShape(Dimens.CardCornerRadius),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(GlassDefaults.HairlineWidth, GlassDefaults.PanelHairline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Dimens.SpaceMedium, vertical = Dimens.SpaceSmall),
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccountAvatar(name = name, url = avatarUrl, needsSignIn = state == AccountChipState.NEEDS_SIGN_IN)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.W600,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = secondLine,
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (state == AccountChipState.NEEDS_SIGN_IN) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (trailing != null) trailing() else ChipTrailing(state)
        }
    }
}

/**
 * What the chip's one node says: [announced] is its state description (and live region), and is never
 * repeated in [description].
 */
internal data class AccountChipSpeech(
    val description: String,
    val announced: String?,
) {
    companion object {
        fun of(
            name: String,
            secondLine: String,
            state: AccountChipState,
        ): AccountChipSpeech =
            if (state.isNews) AccountChipSpeech(name, secondLine) else AccountChipSpeech("$name, $secondLine", null)
    }
}

/** Switching and needing a sign-in change what a tap does, so they are spoken when they arrive. */
private val AccountChipState.isNews: Boolean
    get() = this == AccountChipState.SWITCHING || this == AccountChipState.NEEDS_SIGN_IN

/** While asking "Remove?", the tap itself is the removal; a second action would say it twice. */
private val AccountChipState.offersRemove: Boolean
    get() = this != AccountChipState.CONFIRM_REMOVE

private fun removeAction(
    onRemove: (() -> Unit)?,
    label: String,
): CustomAccessibilityAction? =
    onRemove?.let { remove ->
        CustomAccessibilityAction(label) {
            remove()
            true
        }
    }

/**
 * The whole chip as one node: the name and second line as its description, the state spoken (and
 * announced politely) only when it is news, and Remove reachable without a long-press.
 */
private fun Modifier.accountChipSemantics(
    description: String,
    announced: String?,
    clickLabel: String?,
    onClick: () -> Unit,
    remove: CustomAccessibilityAction?,
): Modifier =
    clearAndSetSemantics {
        contentDescription = description
        role = Role.Button
        if (announced != null) {
            stateDescription = announced
            liveRegion = LiveRegionMode.Polite
        }
        if (clickLabel != null) {
            onClick(label = clickLabel) {
                onClick()
                true
            }
        }
        if (remove != null) customActions = listOf(remove)
    }

@Composable
private fun ChipTrailing(state: AccountChipState) {
    when (state) {
        AccountChipState.SWITCHING ->
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        AccountChipState.CONFIRM_REMOVE ->
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        AccountChipState.READY, AccountChipState.NEEDS_SIGN_IN ->
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
    }
}

/** Decorative: the chip around it already says the name. */
@Composable
fun AccountAvatar(
    name: String,
    url: String?,
    modifier: Modifier = Modifier,
    needsSignIn: Boolean = false,
    size: androidx.compose.ui.unit.Dp = AvatarSize,
) {
    val locale = LocalConfiguration.current.locales[0]
    Box(modifier = modifier.size(size)) {
        Box(
            modifier =
                Modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.take(1).uppercase(locale),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            if (url != null) {
                JellyfinAsyncImage(
                    url = url,
                    contentDescription = null,
                    modifier = Modifier.size(size).clip(CircleShape),
                    placeholderIcon = Icons.Outlined.Person,
                )
            }
        }
        if (needsSignIn) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(BadgeSize)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "!",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.W700,
                    color = MaterialTheme.colorScheme.onError,
                )
            }
        }
    }
}
