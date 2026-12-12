package dev.jellyboost.core.datastore

import android.content.SharedPreferences
import java.util.UUID

/**
 * One access token per account on a server, plus a pointer naming the active one. Pure layout over a
 * [SharedPreferences], so the store's encryption stays [EncryptedSecureCredentialStore]'s business and this
 * logic is testable without a Keystore.
 *
 * The pointer keeps the single-slot store's key names, and a single-slot store's token is moved into its
 * slot on first read, so an install upgrading keeps its session.
 */
internal class CredentialSlots(
    private val prefs: SharedPreferences,
) {
    /** @throws IllegalArgumentException when the pointer holds ids that are not UUIDs. */
    fun active(): StoredSession? {
        migrateSingleSlot()
        val serverId = prefs.getString(KEY_SERVER_ID, null) ?: return null
        val userId = prefs.getString(KEY_USER_ID, null) ?: return null
        return account(UUID.fromString(serverId), UUID.fromString(userId))
    }

    fun account(
        serverId: UUID,
        userId: UUID,
    ): StoredSession? {
        migrateSingleSlot()
        val token = prefs.getString(slotKey(serverId, userId), null)?.takeIf { it.isNotEmpty() } ?: return null
        return StoredSession(serverId = serverId, userId = userId, accessToken = token)
    }

    /** Ids only: a list of who could be switched to must never be a list of credentials. */
    fun held(): Set<SavedAccountKey> {
        migrateSingleSlot()
        return prefs.all.keys
            .mapNotNull(::parseSlotKey)
            .toSet()
    }

    /** Writes the slot and points at it, in one commit. */
    fun saveActive(session: StoredSession) {
        prefs
            .edit()
            .remove(KEY_ACCESS_TOKEN)
            .putString(slotKey(session.serverId, session.userId), session.accessToken)
            .putString(KEY_SERVER_ID, session.serverId.toString())
            .putString(KEY_USER_ID, session.userId.toString())
            .apply()
    }

    /** Sign-out: the active account's token goes (the server revoked it) and nobody is active. */
    fun clearActive() {
        val serverId = prefs.getString(KEY_SERVER_ID, null)
        val userId = prefs.getString(KEY_USER_ID, null)
        val editor =
            prefs
                .edit()
                .remove(KEY_SERVER_ID)
                .remove(KEY_USER_ID)
                .remove(KEY_ACCESS_TOKEN)
        if (serverId != null && userId != null) editor.remove(slotKey(serverId, userId))
        editor.apply()
    }

    fun forget(
        serverId: UUID,
        userId: UUID,
    ) {
        val editor = prefs.edit().remove(slotKey(serverId, userId))
        if (isActive(serverId.toString(), userId.toString())) {
            editor.remove(KEY_SERVER_ID).remove(KEY_USER_ID)
        }
        editor.apply()
    }

    fun forgetServer(serverId: UUID) {
        held().filter { it.serverId == serverId }.forEach { forget(it.serverId, it.userId) }
    }

    fun wipe() {
        prefs.edit().clear().apply()
    }

    /** Never prints a token, nor which accounts hold one. */
    override fun toString(): String = "CredentialSlots(<redacted>)"

    private fun isActive(
        serverId: String,
        userId: String,
    ): Boolean = prefs.getString(KEY_SERVER_ID, null) == serverId && prefs.getString(KEY_USER_ID, null) == userId

    private fun migrateSingleSlot() {
        val legacyToken = prefs.getString(KEY_ACCESS_TOKEN, null) ?: return
        val serverId = prefs.getString(KEY_SERVER_ID, null)
        val userId = prefs.getString(KEY_USER_ID, null)
        val editor = prefs.edit().remove(KEY_ACCESS_TOKEN)
        if (serverId != null && userId != null) editor.putString(slotKey(serverId, userId), legacyToken)
        editor.apply()
    }

    private fun parseSlotKey(key: String): SavedAccountKey? {
        if (!key.startsWith(SLOT_PREFIX)) return null
        val parts = key.removePrefix(SLOT_PREFIX).split(SLOT_SEPARATOR)
        if (parts.size != 2) return null
        return try {
            SavedAccountKey(serverId = UUID.fromString(parts[0]), userId = UUID.fromString(parts[1]))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    internal companion object {
        const val KEY_SERVER_ID = "server_id"
        const val KEY_USER_ID = "user_id"

        /** The single-slot store's token; read once, moved into its slot, never written again. */
        const val KEY_ACCESS_TOKEN = "access_token"

        private const val SLOT_PREFIX = "token:"
        private const val SLOT_SEPARATOR = ":"

        fun slotKey(
            serverId: Any,
            userId: Any,
        ): String = "$SLOT_PREFIX$serverId$SLOT_SEPARATOR$userId"
    }
}

/** An account that has signed in on this device and still holds a token. Carries no credential. */
data class SavedAccountKey(
    val serverId: UUID,
    val userId: UUID,
)
