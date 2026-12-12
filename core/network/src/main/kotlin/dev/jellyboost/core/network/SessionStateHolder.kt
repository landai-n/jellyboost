package dev.jellyboost.core.network

import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.model.identity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Splitting the state out of [AuthRepository] and [SessionRepository] is what keeps them from having to
 * inject each other — Hilt would reject that cycle.
 */
@Singleton
class SessionStateHolder
    @Inject
    constructor() {
        private val mutableState = MutableStateFlow<SessionState>(SessionState.Unknown)

        val state: StateFlow<SessionState> = mutableState.asStateFlow()

        /** `null` while signed out and before the restore has answered. */
        val identity: SessionIdentity? get() = mutableState.value.identity

        private val generations = AtomicLong(0L)

        private val mutableCredentialsVersion = MutableStateFlow(0L)

        /**
         * Bumped whenever the credential store's set of held tokens may have changed. The store is not
         * observable and lists of saved accounts show which ones still hold a token, so they key on this.
         */
        val credentialsVersion: StateFlow<Long> = mutableCredentialsVersion.asStateFlow()

        internal fun credentialsChanged() {
            mutableCredentialsVersion.update { it + 1 }
        }

        /**
         * Minted once per session the process establishes — restore, sign-in, switch — and handed to both
         * the API client's carried identity and the published state, so the two stay comparable.
         */
        internal fun nextGeneration(): Long = generations.getAndIncrement()

        /** Module-internal: only the two repositories may write. */
        internal fun update(newState: SessionState) {
            mutableState.value = newState
        }
    }
