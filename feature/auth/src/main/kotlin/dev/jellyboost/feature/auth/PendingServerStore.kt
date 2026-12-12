package dev.jellyboost.feature.auth

import dev.jellyboost.core.network.model.ResolvedServer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `Routes.Login` is argument-free on purpose: making [ResolvedServer] a navigation argument would
 * leak transport details into `:core:common` or put a full server URL into the back-stack bundle.
 * A Login screen that finds this empty — killed mid-flow — bounces back to ServerSetup.
 */
@Singleton
internal class PendingServerStore
    @Inject
    constructor() {
        @Volatile
        private var pending: ResolvedServer? = null

        val server: ResolvedServer?
            get() = pending

        @Volatile
        private var userName: String? = null

        /** The username a saved account's chip handed over, for Login to fill in; `null` otherwise. */
        val prefilledUserName: String?
            get() = userName

        fun set(
            resolved: ResolvedServer,
            prefilledUserName: String? = null,
        ) {
            pending = resolved
            userName = prefilledUserName
        }

        fun clear() {
            pending = null
            userName = null
        }
    }
