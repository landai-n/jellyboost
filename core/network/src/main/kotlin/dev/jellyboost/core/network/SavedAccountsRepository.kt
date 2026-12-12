package dev.jellyboost.core.network

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.ServerDao
import dev.jellyboost.core.database.dao.UserDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.database.entities.ServerAddressEntity
import dev.jellyboost.core.database.entities.ServerEntity
import dev.jellyboost.core.database.entities.UserEntity
import dev.jellyboost.core.datastore.SavedAccountKey
import dev.jellyboost.core.datastore.SecureCredentialStore
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The servers and accounts this device has signed in to, for Server Setup's saved section, a server's saved
 * accounts and the account switcher — and the two ways of forgetting them. Local data only: nothing here
 * talks to a server, and forgetting never touches the server's own accounts or sessions.
 *
 * A *saved server* is a server with at least one saved account; a server row kept only so its downloads can
 * still be named is not one.
 */
@Singleton
class SavedAccountsRepository
    @Suppress("LongParameterList")
    @Inject
    internal constructor(
        private val serverDao: ServerDao,
        private val userDao: UserDao,
        private val userDataDao: UserDataDao,
        private val itemDao: ItemDao,
        private val downloadDao: DownloadDao,
        private val secureCredentialStore: SecureCredentialStore,
        private val sessionStateHolder: SessionStateHolder,
        private val transactionRunner: TransactionRunner,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        /** Active server first, then most recently used; accounts likewise within each server. */
        fun observeSavedServers(): Flow<List<SavedServer>> {
            val held =
                sessionStateHolder.credentialsVersion.map { heldTokens() }
            return combine(
                serverDao.observeServers(),
                serverDao.observeAddresses(),
                userDao.observeUsers(),
                held,
                sessionStateHolder.state,
            ) { servers, addresses, users, tokens, state ->
                assemble(servers, addresses, users, tokens, state.identity)
            }.distinctUntilChanged()
                .flowOn(ioDispatcher)
        }

        /**
         * Forgets one account on this device: its token, its row and its cached watch state. A pending
         * (`toBeSynced`) watch-state row is kept — it is the only copy of a change the server never accepted,
         * and it syncs if the account signs in again. The active account cannot be forgotten; signing out is
         * the way to leave it.
         */
        suspend fun forgetAccount(
            serverId: UUID,
            userId: UUID,
        ): AppResult<Unit> {
            if (isActive(serverId, userId)) return AppResult.Failure(AppError.Unknown())
            val result =
                storageCall {
                    secureCredentialStore.forget(serverId, userId)
                    transactionRunner.inTransaction {
                        userDataDao.deleteSynced(userId)
                        userDao.deleteUser(userId)
                        if (userDao.getUsersForServer(serverId).isEmpty()) dropServerRowsUnlessNamed(serverId)
                    }
                }
            sessionStateHolder.credentialsChanged()
            if (result is AppResult.Failure) Timber.w("Could not forget the account: %s", result.error)
            return result
        }

        /**
         * Forgets a server: every token and account held for it, its cached browsing and synced watch state.
         * Downloads are **not** touched here — whether they go is the caller's question to ask first, and
         * the server's row stays for as long as any of its downloads does, so they can still be labelled and
         * resumed by signing in to it again. The active server cannot be forgotten.
         */
        suspend fun forgetServer(serverId: UUID): AppResult<Unit> {
            if (sessionStateHolder.identity?.serverId == serverId) return AppResult.Failure(AppError.Unknown())
            val result =
                storageCall {
                    secureCredentialStore.forgetServer(serverId)
                    transactionRunner.inTransaction {
                        userDao.getUsersForServer(serverId).forEach { userDataDao.deleteSynced(it.id) }
                        itemDao.deleteBrowseCache(serverId, ItemSource.BROWSE_CACHE)
                        userDao.deleteUsersOf(serverId)
                        dropServerRowsUnlessNamed(serverId)
                    }
                }
            sessionStateHolder.credentialsChanged()
            if (result is AppResult.Failure) Timber.w("Could not forget the server: %s", result.error)
            return result
        }

        /** Inside the caller's transaction: the download count and the delete must see the same table. */
        private suspend fun dropServerRowsUnlessNamed(serverId: UUID) {
            if (downloadDao.itemIds(serverId).isEmpty()) serverDao.deleteServer(serverId)
        }

        private fun isActive(
            serverId: UUID,
            userId: UUID,
        ): Boolean = sessionStateHolder.identity?.let { it.serverId == serverId && it.userId == userId } == true

        /** A store that cannot be read shows every account as needing a sign-in, which is honest. */
        private suspend fun heldTokens(): Set<SavedAccountKey> =
            when (val read = storageCall { secureCredentialStore.heldAccounts() }) {
                is AppResult.Success -> read.value
                is AppResult.Failure -> {
                    Timber.w("Could not list the held tokens: %s", read.error)
                    emptySet()
                }
            }
    }

@Suppress("LongParameterList")
internal fun assemble(
    servers: List<ServerEntity>,
    addresses: List<ServerAddressEntity>,
    users: List<UserEntity>,
    tokens: Set<SavedAccountKey>,
    active: SessionIdentity?,
): List<SavedServer> {
    val usersByServer = users.groupBy { it.serverId }
    // The address a restore would use: the first one stored, as `SessionRepository` reads it.
    val addressByServer = addresses.sortedBy { it.id }.groupBy { it.serverId }.mapValues { it.value.first().address }
    return servers
        .mapNotNull { server ->
            val accounts =
                usersByServer[server.id]
                    .orEmpty()
                    .map { user ->
                        SavedAccount(
                            serverId = server.id,
                            userId = user.id,
                            name = user.name,
                            primaryImageTag = user.primaryImageTag,
                            lastUsedAt = user.lastUsedAt,
                            canSwitchDirectly = SavedAccountKey(server.id, user.id) in tokens,
                            isActive = active?.serverId == server.id && active.userId == user.id,
                        )
                    }.sortedWith(
                        compareByDescending<SavedAccount> { it.isActive }
                            .thenByDescending { it.lastUsedAt }
                            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                    )
            if (accounts.isEmpty()) return@mapNotNull null
            SavedServer(
                id = server.id,
                name = server.name,
                version = server.version,
                address = addressByServer[server.id],
                accounts = accounts,
                isActive = active?.serverId == server.id,
            )
        }.sortedWith(
            compareByDescending<SavedServer> { it.isActive }
                .thenByDescending { it.lastUsedAt }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        )
}
