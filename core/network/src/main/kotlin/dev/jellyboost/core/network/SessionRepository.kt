package dev.jellyboost.core.network

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.ServerDao
import dev.jellyboost.core.database.dao.UserDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.database.entities.ServerEntity
import dev.jellyboost.core.database.entities.UserEntity
import dev.jellyboost.core.datastore.HomeLayoutStore
import dev.jellyboost.core.datastore.SecureCredentialStore
import dev.jellyboost.core.datastore.StoredSession
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.model.SwitchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.time.Clock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Restore is deliberately network-free — token from [SecureCredentialStore], server/user rows from Room —
 * so the app comes up signed in with no connectivity at all, which is what the offline story depends on.
 */
@Singleton
class SessionRepository
    @Suppress(
        "LongParameterList",
    )
    @Inject
    internal constructor(
        private val apiFacade: JellyfinApiFacade,
        private val apiClientProvider: ApiClientProvider,
        private val serverDao: ServerDao,
        private val userDao: UserDao,
        private val userDataDao: UserDataDao,
        private val itemDao: ItemDao,
        private val secureCredentialStore: SecureCredentialStore,
        private val sessionStateHolder: SessionStateHolder,
        private val homeLayoutStore: HomeLayoutStore,
        private val legacyRowClaimer: LegacyRowClaimer,
        private val signOutHooks: Set<@JvmSuppressWildcards SignOutHook>,
        @ApplicationScope private val appScope: CoroutineScope,
        private val clock: Clock,
    ) {
        /** Starts at [SessionState.Unknown]; hold the splash screen until it becomes something else. */
        val sessionState: StateFlow<SessionState> = sessionStateHolder.state

        private val involuntarySignOut = AtomicBoolean(false)

        private val switchedSessions = MutableSharedFlow<SessionState.LoggedIn>(extraBufferCapacity = 1)

        /** One per completed [switchTo], never replayed: what the app's "Now watching as …" notice says. */
        val switched: SharedFlow<SessionState.LoggedIn> = switchedSessions.asSharedFlow()

        /** Sign-out and switch both leave a session; two of them interleaving would leave it twice. */
        private val transitions = Mutex()

        /**
         * A stored token whose server or user rows are gone is an inconsistent state (wiped database,
         * restored backup): the token is discarded. A transient storage failure, by contrast, leaves the
         * stored session alone and only reports [SessionState.LoggedOut] for this app run.
         *
         * Every path that signs the user out **without them asking** records it — see
         * [consumeInvoluntarySignOut]. Having *no* stored session is not one of those paths: that is a first run.
         */
        suspend fun restoreSession() {
            val asked = sessionStateHolder.state.value
            transitions.withLock {
                // A switch or sign-out that finished while this waited has published the answer already;
                // a restore read before it landed would overwrite it with the store as it used to be.
                if (sessionStateHolder.state.value !== asked) return@withLock
                when (val result = storageCall { readStoredSession() }) {
                    is AppResult.Success -> {
                        sessionStateHolder.update(result.value)
                        (result.value as? SessionState.LoggedIn)?.let { markUsed(it.userId) }
                    }
                    is AppResult.Failure -> {
                        Timber.e("Could not read the stored session: %s", result.error)
                        involuntarySignOut.set(true)
                        sessionStateHolder.update(SessionState.LoggedOut)
                    }
                }
            }
        }

        /**
         * Reading it clears the flag, so the message it drives is shown once. A poll rather than an event
         * stream because the splash is held until [restoreSession] has finished (`MainActivity`).
         */
        fun consumeInvoluntarySignOut(): Boolean = involuntarySignOut.getAndSet(false)

        /**
         * [SignOutHook]s run **before** the goodbye: telling the server the session ended revokes the token,
         * so anything needing a working credential to say goodbye (the SyncPlay group leave) must go first.
         * The goodbye itself is best effort — a failure must not strand the user in a signed-in UI.
         *
         * Server and user rows stay in Room so the next sign-in on the same server is instant. What the
         * account leaves behind locally is [forgetLocalDataOf]'s decision.
         *
         * The goodbye is capped at [SERVER_GOODBYE_TIMEOUT] — nothing else bounds it, and an unreachable host
         * blocks on OkHttp's own timeouts for tens of seconds. The body runs as an application-scope job this
         * call merely joins, so a caller that goes away mid-goodbye cannot cancel the sign-out between
         * revoking the token and clearing the credentials.
         */
        suspend fun signOut() {
            appScope
                .launch {
                    transitions.withLock {
                        // A second tap queued behind the first finds nobody left to sign out.
                        if (sessionStateHolder.state.value !is SessionState.LoggedOut) runSignOut()
                    }
                }.join()
        }

        private suspend fun runSignOut() {
            runSignOutHooks()
            val saidGoodbye = withTimeoutOrNull(SERVER_GOODBYE_TIMEOUT) { tellTheServerGoodbye() }
            if (saidGoodbye == null) {
                Timber.w("The server could not be told the session ended in time; signing out regardless")
            }

            val cleared = storageCall { secureCredentialStore.clear() }
            if (cleared is AppResult.Failure) {
                Timber.e("Could not clear the stored credentials: %s", cleared.error)
            }
            sessionStateHolder.credentialsChanged()

            val outgoing = sessionStateHolder.identity
            // Before the purge: a write racing it re-checks the identity and must find nobody.
            apiClientProvider.clearSession()
            forgetLocalDataOf(outgoing)
            sessionStateHolder.update(SessionState.LoggedOut)
            Timber.i("Signed out")
        }

        /**
         * Becomes another account this device has signed in as, without a sign-in round trip — or reports
         * why it cannot. Under the hood it is a sign-out minus the credential deletion plus a restore:
         *
         * 1. The held token is checked first, on a throwaway client, so a token the server no longer honours
         *    leaves the user exactly where they were ([SwitchResult.NeedsSignIn], the token dropped). A check
         *    that cannot *reach* the server does not block: switching is local-first, as a restore is.
         * 2. The outgoing session's [SignOutHook]s run against its still-valid token (the SyncPlay leave, the
         *    playback stop that saves the outgoing account's position on its own server); the session-ended
         *    report does **not** — it would revoke a token this device means to keep.
         * 3. The target becomes the active slot and the outgoing identity's local data is forgotten exactly
         *    as at sign-out ([forgetLocalDataOf]).
         * 4. The client is re-pointed and the new state published under a fresh [SessionIdentity.generation].
         *
         * Steps 2–4 run as an application-scope job this call awaits, for [signOut]'s reason.
         */
        @Suppress("ReturnCount")
        suspend fun switchTo(
            serverId: UUID,
            userId: UUID,
        ): SwitchResult {
            if (sessionStateHolder.identity?.let { it.serverId == serverId && it.userId == userId } == true) {
                return SwitchResult.Switched
            }

            val target =
                when (val read = storageCall { readSwitchTarget(serverId, userId) }) {
                    is AppResult.Success -> read.value ?: return SwitchResult.NeedsSignIn
                    is AppResult.Failure -> return SwitchResult.Failed(read.error)
                }

            if (!heldTokenStillHonoured(target)) return SwitchResult.NeedsSignIn

            return appScope.async { transitions.withLock { commitSwitch(target) } }.await()
        }

        @Suppress("ReturnCount")
        private suspend fun readSwitchTarget(
            serverId: UUID,
            userId: UUID,
        ): SwitchTarget? {
            val stored = secureCredentialStore.readAccount(serverId, userId) ?: return null
            val server = serverDao.getServer(serverId) ?: return null
            val user = userDao.getUser(userId)?.takeIf { it.serverId == serverId } ?: return null
            val address = serverDao.getAddresses(serverId).firstOrNull()?.address ?: return null
            return SwitchTarget(stored = stored, server = server, user = user, address = address)
        }

        /**
         * `false` only on an answer that settles it: a 401/403, or a server that says the token belongs to
         * somebody else. Everything else — offline, a timeout, a 5xx — is transient and keeps the switch going.
         */
        private suspend fun heldTokenStillHonoured(target: SwitchTarget): Boolean {
            val answer = runCatchingApi { apiFacade.getCurrentUserWith(target.address, target.stored.accessToken) }
            val refused =
                when (answer) {
                    is AppResult.Success -> answer.value.id != target.user.id
                    is AppResult.Failure -> answer.error is AppError.Unauthorized
                }
            if (!refused) {
                if (answer is AppResult.Failure) {
                    Timber.i("Could not check the held token (%s); switching on it regardless", answer.error)
                }
                return true
            }
            Timber.i("The server no longer honours the held token; the account must sign in again")
            val forgotten = storageCall { secureCredentialStore.forget(target.server.id, target.user.id) }
            if (forgotten is AppResult.Failure) {
                Timber.w("Could not drop the refused token: %s", forgotten.error)
            }
            sessionStateHolder.credentialsChanged()
            return false
        }

        @Suppress("ReturnCount")
        private suspend fun commitSwitch(target: SwitchTarget): SwitchResult {
            val outgoing = sessionStateHolder.identity
            // A second tap that queued behind the first must not leave the account it just became.
            if (outgoing?.let { it.serverId == target.server.id && it.userId == target.user.id } == true) {
                return SwitchResult.Switched
            }
            if (outgoing != null) runSignOutHooks()

            val activated = storageCall { secureCredentialStore.save(target.stored) }
            if (activated is AppResult.Failure) {
                Timber.e("Could not make the target account the active one: %s", activated.error)
                return SwitchResult.Failed(activated.error)
            }
            sessionStateHolder.credentialsChanged()

            // The outgoing identity stops being current before its data goes, so a write it had in flight
            // fails its own identity check instead of landing after the purge.
            apiClientProvider.clearSession()
            forgetLocalDataOf(outgoing)

            val identity =
                SessionIdentity(
                    serverId = target.server.id,
                    userId = target.user.id,
                    generation = sessionStateHolder.nextGeneration(),
                )
            apiClientProvider.useSession(target.address, target.stored.accessToken, identity)
            val switchedTo =
                SessionState.LoggedIn(
                    serverId = target.server.id,
                    userId = target.user.id,
                    userName = target.user.name,
                    serverName = target.server.name,
                    serverVersion = target.server.version,
                    generation = identity.generation,
                )
            sessionStateHolder.update(switchedTo)
            switchedSessions.tryEmit(switchedTo)
            markUsed(target.user.id)
            // The username is deliberately not logged.
            Timber.i("Switched session to an account on '%s'", target.server.name)
            return SwitchResult.Switched
        }

        /**
         * A sign-in that succeeded while another account was active: that account is left the way a switch
         * leaves it — hooks against its still-valid token, its local data forgotten — and its token is kept,
         * so it stays one tap away. Called by `AuthRepository` before it publishes the new session; a no-op
         * when nobody else is signed in.
         */
        internal suspend fun leaveForSignIn(incoming: SessionIdentity) {
            appScope
                .launch {
                    transitions.withLock {
                        val outgoing = sessionStateHolder.identity ?: return@withLock
                        if (outgoing.isSameAccountAs(incoming)) return@withLock
                        runSignOutHooks()
                        apiClientProvider.clearSession()
                        forgetLocalDataOf(outgoing)
                    }
                }.join()
        }

        /** Ordering only, so a failure costs nothing but the order of a list. */
        private suspend fun markUsed(userId: UUID) {
            val marked = storageCall { userDao.markUsed(userId, clock.instant()) }
            if (marked is AppResult.Failure) Timber.w("Could not record the account's last use: %s", marked.error)
        }

        /**
         * Drops what one account left on the device that the next one must not inherit. Takes the outgoing
         * identity rather than reading it, because any way of leaving a session owes this — an account or
         * server switch as much as a sign-out; only what happens to the credentials differs.
         *
         * A `toBeSynced` `user_data` row is **never** deleted: it is the only copy of a change the server has
         * never accepted, and losing it breaks the local-first promise that an offline change survives.
         * `items` is keyed by server but not by user, so one account's cached browsing would otherwise serve
         * the next account's offline reads on that server; only the [outgoing] server's `BROWSE_CACHE` rows
         * go — leaving never deletes anyone's downloads, and another server's cache is not this session's to
         * judge. The home layout cache goes for the same reason: it is server-derived with no id of its own.
         *
         * Deliberately **not** a [SignOutHook]: hooks need the still-valid token and run under a
         * [SERVER_GOODBYE_TIMEOUT] budget, while this is local work that must finish even after an
         * unreachable host exhausted it. Every caller clears the client's identity first, so a cache or
         * user-data write that was in flight fails its identity check rather than landing after the purge;
         * and it runs before the next state is published, so nothing can observe a half-cleared database.
         * A failure is logged and the leave continues.
         */
        private suspend fun forgetLocalDataOf(outgoing: SessionIdentity?) {
            homeLayoutStore.clear()

            val cleared =
                storageCall {
                    if (outgoing == null) {
                        // Nobody to scope by, and nobody signed in to be reading any of it.
                        itemDao.deleteAllBrowseCache(ItemSource.BROWSE_CACHE)
                    } else {
                        userDataDao.deleteSynced(outgoing.userId)
                        itemDao.deleteBrowseCache(outgoing.serverId, ItemSource.BROWSE_CACHE)
                    }
                }
            when (cleared) {
                is AppResult.Success ->
                    Timber.i("Sign-out dropped %d cached item row(s)", cleared.value)
                is AppResult.Failure ->
                    Timber.e("Could not clear this user's local data: %s", cleared.error)
            }
        }

        private suspend fun tellTheServerGoodbye() {
            val reported = runCatchingApi { apiFacade.reportSessionEnded() }
            if (reported is AppResult.Failure) {
                Timber.w("Could not report session end to the server: %s", reported.error)
            }
        }

        /**
         * Side by side, each under its own [SERVER_GOODBYE_TIMEOUT]: one hook hanging on an unreachable
         * server can neither starve another of its turn nor push the leave past one budget. A hook's local
         * teardown must therefore survive its own cancellation (the playback stop does).
         */
        private suspend fun runSignOutHooks() {
            coroutineScope {
                signOutHooks.forEach { hook ->
                    launch {
                        val finished =
                            try {
                                withTimeoutOrNull(SERVER_GOODBYE_TIMEOUT) { hook.onSignOut() }
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (
                                @Suppress("TooGenericExceptionCaught") error: Throwable,
                            ) {
                                Timber.w(error, "A sign-out hook failed; leaving the session regardless")
                                Unit
                            }
                        if (finished ==
                            null
                        ) {
                            Timber.w("A sign-out hook ran out of time; leaving the session regardless")
                        }
                    }
                }
            }
        }

        private suspend fun readStoredSession(): SessionState {
            val stored = secureCredentialStore.read()
            // Asked whatever `read` answered: a store that had to be wiped to be opened at all answers
            // `null`, which is exactly what a first run answers too.
            if (secureCredentialStore.consumeLostSession()) {
                Timber.w("The credential store destroyed a stored session it could not read")
                involuntarySignOut.set(true)
            }

            if (stored == null) {
                Timber.i("No stored session; starting signed out")
                return SessionState.LoggedOut
            }

            val server = serverDao.getServer(stored.serverId)
            val user = userDao.getUser(stored.userId)
            val address = serverDao.getAddresses(stored.serverId).firstOrNull()?.address

            if (server == null || user == null || address == null) {
                Timber.w("Stored session has no matching server/user rows; discarding it")
                secureCredentialStore.clear()
                involuntarySignOut.set(true)
                return SessionState.LoggedOut
            }

            val identity =
                SessionIdentity(
                    serverId = server.id,
                    userId = user.id,
                    generation = sessionStateHolder.nextGeneration(),
                )
            legacyRowClaimer.claimFor(identity)
            apiClientProvider.useSession(address, stored.accessToken, identity)
            // The username is deliberately not logged.
            Timber.i("Restored session on '%s'", server.name)

            return SessionState.LoggedIn(
                serverId = server.id,
                userId = user.id,
                userName = user.name,
                serverName = server.name,
                serverVersion = server.version,
                generation = identity.generation,
            )
        }

        /** Everything a switch needs, read before anything is changed. */
        private class SwitchTarget(
            val stored: StoredSession,
            val server: ServerEntity,
            val user: UserEntity,
            val address: String,
        ) {
            override fun toString(): String = "SwitchTarget(server=${server.id}, user=${user.id}, <token redacted>)"
        }

        internal companion object {
            /**
             * Shorter than any transport timeout underneath it on purpose: this is the budget for a courtesy,
             * and an unreachable server would otherwise spend OkHttp's connect *and* read timeouts (6–30s).
             */
            val SERVER_GOODBYE_TIMEOUT: Duration = 5.seconds
        }
    }
