package dev.jellyboost.core.network.session

import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import org.jellyfin.sdk.api.client.ApiClient
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Makes sure the API client is pointed at a server before a `WorkManager` worker tries to use it.
 *
 * WorkManager can restart a job before the UI has done anything — `MainViewModel` calls `restoreSession()`
 * from its `init`, and on a cold start a worker can win that race. Without this gate the worker's first call
 * throws the SDK's `Required value baseUrl is null`, which reads as a failure of the work itself. It gates
 * every worker, not one.
 *
 * It answers **which** identity, not merely whether there is one: everything a worker is about to push or
 * fetch belongs to an account on a server, and a client that is signed in as somebody else is as unusable
 * for that work as one that is signed out.
 *
 * Safe to call from a worker: [SessionRepository.restoreSession] is local-only (credential store plus two Room
 * reads, no network) and idempotent.
 */
@Singleton
class SessionGate
    @Inject
    constructor(
        private val sessionRepository: SessionRepository,
        private val apiClient: ApiClient,
        private val apiClientProvider: ApiClientProvider,
    ) {
        /**
         * @return `true` when the client can build URLs and authenticate, `false` when this device genuinely
         *   has no session. The caller must park rather than fail: work never attempted has nothing to report.
         */
        suspend fun ensureSession(): Boolean = activeIdentity() != null

        /**
         * @return who the client can make requests as, or `null` when this device has no usable session —
         *   work then parks, exactly as for [ensureSession]. Callers holding rows for one identity compare
         *   it with theirs, and re-read [currentIdentity] before each request: a session can change under a
         *   long-running job.
         */
        suspend fun activeIdentity(): SessionIdentity? {
            currentIdentity()?.let { return it }

            Timber.i("Work started before the session was restored; restoring it now")
            sessionRepository.restoreSession()

            return currentIdentity().also { restored ->
                if (restored == null) Timber.w("No stored session to restore; the work stays parked")
            }
        }

        /**
         * Three things have to agree. The base URL is what the SDK's URL builders require and the token is
         * what an `Authorization` header is built from — a client with one and not the other fails later and
         * less legibly. And the identity those credentials were installed for must be the one the session
         * state names: mid-switch the two differ, and a request sent then goes to the wrong server.
         */
        fun currentIdentity(): SessionIdentity? {
            val configured = !apiClient.baseUrl.isNullOrBlank() && !apiClient.accessToken.isNullOrBlank()
            val carried = apiClientProvider.sessionIdentity
            return carried?.takeIf { configured && it == sessionRepository.sessionState.value.identity }
        }
    }
