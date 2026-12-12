package dev.jellyboost.core.network.model

import java.time.Instant
import java.util.UUID

/** A server this device has a saved account on. Carries no credential. */
data class SavedServer(
    val id: UUID,
    val name: String,
    val version: String?,
    /** What a restore or switch would connect to; `null` only for a row with no address left. */
    val address: String?,
    /** Never empty: a server with no saved account is not a saved server. */
    val accounts: List<SavedAccount>,
    val isActive: Boolean,
) {
    val lastUsedAt: Instant? get() = accounts.mapNotNull { it.lastUsedAt }.maxOrNull()

    /**
     * The account's server-side picture, or `null` with no image tag or address. The image endpoint is
     * public on a stock server, so the URL carries no credential.
     */
    fun avatarUrlOf(account: SavedAccount): String? {
        val tag = account.primaryImageTag?.takeIf { it.isNotBlank() } ?: return null
        val base = address?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return null
        return "$base/Users/${account.userId}/Images/Primary?tag=$tag&maxWidth=$AVATAR_MAX_WIDTH_PX"
    }

    private companion object {
        /** ~3x the 40dp avatar slot at xxhdpi. */
        const val AVATAR_MAX_WIDTH_PX = 168
    }
}

/** An account that signed in on this device. Carries no credential; [canSwitchDirectly] says whether one is held. */
data class SavedAccount(
    val serverId: UUID,
    val userId: UUID,
    val name: String,
    val primaryImageTag: String?,
    val lastUsedAt: Instant?,
    /** `false` means a tap must land on sign-in (password or Quick Connect) rather than switch. */
    val canSwitchDirectly: Boolean,
    val isActive: Boolean,
)
