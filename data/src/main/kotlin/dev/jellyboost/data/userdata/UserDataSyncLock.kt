package dev.jellyboost.data.userdata

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One push at a time, process-wide: an online write's push and settle, and each row the drain reconciles (its
 * fresh read, the server fetch, the push and the settle). Interleaved, the drain's full state — merged over a
 * server state fetched before an online heart — landed after the heart's own request and reset it, and the
 * heart's settle had already marked it sent. Local writes do not take it: a write is durable and on screen
 * before anything here waits.
 */
@Singleton
internal class UserDataSyncLock
    @Inject
    constructor() {
        private val mutex = Mutex()

        suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock { block() }
    }
