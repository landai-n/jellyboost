package dev.jellyboost.core.datastore

import java.util.UUID

/**
 * The ONLY place an access token may be persisted. The interface exists so the encryption mechanism
 * (currently EncryptedSharedPreferences) can be swapped for a Keystore AES-GCM one as a one-file change.
 *
 * One token per account on a server, and one of them **active** — the session a cold start restores.
 * Switching account is activating another held slot; signing out drops the active one.
 */
interface SecureCredentialStore {
    /** Stores [session]'s token in its slot and makes it the active session. */
    suspend fun save(session: StoredSession)

    /**
     * The active session. A *transient* storage failure is deliberately not folded into `null`: `null`
     * means "there is nothing to restore", and a busy disk is not that. It propagates, and the session layer
     * signs this run out without touching what is stored.
     */
    suspend fun read(): StoredSession?

    /** A held token for [userId] on [serverId], active or not; `null` when that account must sign in again. */
    suspend fun readAccount(
        serverId: UUID,
        userId: UUID,
    ): StoredSession?

    /** Every account holding a token. Ids only — never the tokens. */
    suspend fun heldAccounts(): Set<SavedAccountKey>

    /** Sign-out: drops the active account's token and leaves nobody active. Other slots stay. */
    suspend fun clear()

    /** Drops one account's token; if it was the active one, nobody is active afterwards. */
    suspend fun forget(
        serverId: UUID,
        userId: UUID,
    )

    /** Drops every token held for [serverId]. */
    suspend fun forgetServer(serverId: UUID)

    /**
     * A store that could not be decrypted (cleared Keystore key, restored backup, tampered file) is wiped and
     * recreated, which is indistinguishable from a first run unless somebody says so. Reading clears the flag.
     * Not `suspend`: it reads a flag the last [read] already set.
     */
    fun consumeLostSession(): Boolean
}
