package dev.jellyboost.core.network.capabilities

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.jellyboost.JellyboostApi
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import timber.log.Timber
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The capability gate: the only thing outside the seam that knows whether the server is a Jellyboost one.
 * Features observe [capabilities]; none probes on its own.
 *
 * One probe per session, `GET /Languages/Users/{self}` on the fork's route prefix, classified as:
 * - 200 → [ServerKind.JELLYBOOST], 404 → [ServerKind.STOCK]: definite for the session's identity
 *   (generation included), persisted per server + user;
 * - no answer, 5xx, 408, 429 → transient: the last known value stays, unconfirmed, and the probe retries with
 *   capped exponential backoff while anyone observes; a later subscriber starts the backoff over. Never
 *   recorded as stock;
 * - any other answer (401/403, another 4xx, a 200 without the fork's body) → the last known value stays,
 *   unconfirmed, with no retry for this session, later subscribers included: asking again gets the same
 *   answer.
 *
 * A definite or inconclusive verdict is kept for the rest of its session (same generation), so a
 * resubscription reuses it without a request.
 *
 * A switch, a sign-out or a new session of the same account cancels the probe in flight and starts over from
 * that account's remembered value. The probe runs only while [capabilities] has a subscriber; after the last
 * one leaves, the value drops back to [ServerCapabilities.NoSession] so a late subscriber never sees the
 * previous session's answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
internal class ServerCapabilitiesRepository
    @Inject
    constructor(
        private val sessionStateHolder: SessionStateHolder,
        private val api: JellyboostApi,
        private val store: CapabilityStore,
        @ApplicationScope scope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) {
        private val settledThisSession = AtomicReference<ServerCapabilities?>(null)

        val capabilities: StateFlow<ServerCapabilities> =
            sessionStateHolder.state
                .map { it.identity }
                .distinctUntilChanged()
                .flatMapLatest { identity ->
                    if (identity == null) flowOf(ServerCapabilities.NoSession) else capabilitiesOf(identity)
                }.distinctUntilChanged()
                .flowOn(ioDispatcher)
                .stateIn(
                    scope,
                    SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS, replayExpirationMillis = 0),
                    ServerCapabilities.NoSession,
                )

        private fun capabilitiesOf(identity: SessionIdentity): Flow<ServerCapabilities> =
            flow {
                settledThisSession.get()?.takeIf { it.identity == identity }?.let {
                    emit(it)
                    return@flow
                }
                val lastKnown = store.read(identity.serverId, identity.userId) ?: ServerKind.UNKNOWN
                emit(ServerCapabilities(identity, lastKnown, confirmed = false))

                var backoff = INITIAL_BACKOFF_MS
                while (true) {
                    when (val outcome = classify(api.userLanguages(identity))) {
                        is Probe.Answered -> {
                            if (sessionStateHolder.identity != identity) return@flow
                            val confirmed = ServerCapabilities(identity, outcome.kind, confirmed = true)
                            settledThisSession.set(confirmed)
                            store.write(identity.serverId, identity.userId, outcome.kind)
                            emit(confirmed)
                            return@flow
                        }

                        Probe.Transient -> {
                            delay(backoff)
                            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                        }

                        Probe.Inconclusive -> {
                            if (sessionStateHolder.identity == identity) {
                                settledThisSession.set(ServerCapabilities(identity, lastKnown, confirmed = false))
                            }
                            return@flow
                        }
                    }
                }
            }

        private fun classify(result: AppResult<*>): Probe =
            when (result) {
                is AppResult.Success -> Probe.Answered(ServerKind.JELLYBOOST)
                is AppResult.Failure ->
                    when (val error = result.error) {
                        is AppError.NotFound -> Probe.Answered(ServerKind.STOCK)
                        is AppError.Network -> Probe.Transient
                        is AppError.Server ->
                            if (error.statusCode.isTransient()) Probe.Transient else Probe.Inconclusive

                        else -> {
                            Timber.w("Capability probe inconclusive for this session: %s", error::class.simpleName)
                            Probe.Inconclusive
                        }
                    }
            }

        private fun Int?.isTransient(): Boolean =
            this == null ||
                this >= HttpURLConnection.HTTP_INTERNAL_ERROR ||
                this == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
                this == HTTP_TOO_MANY_REQUESTS

        private sealed interface Probe {
            data class Answered(
                val kind: ServerKind,
            ) : Probe

            data object Transient : Probe

            data object Inconclusive : Probe
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
            const val INITIAL_BACKOFF_MS = 2_000L
            const val MAX_BACKOFF_MS = 300_000L
            const val HTTP_TOO_MANY_REQUESTS = 429
        }
    }
