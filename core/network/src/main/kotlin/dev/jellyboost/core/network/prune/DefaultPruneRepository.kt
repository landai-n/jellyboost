package dev.jellyboost.core.network.prune

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.prune.KeepForeverFlag
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.KeepForeverStates
import dev.jellyboost.core.common.prune.LeavingKind
import dev.jellyboost.core.common.prune.LeavingNotice
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneChange
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.prune.PruneRules
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.capabilities.ServerCapabilitiesRepository
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.jellyboost.JellyboostApi
import dev.jellyboost.core.network.jellyboost.JellyboostPruneKeepForeverStateDto
import dev.jellyboost.core.network.jellyboost.JellyboostPruneNoticeDto
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.IOException
import java.net.HttpURLConnection
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [PruneRepository] over the seam, gated by [ServerCapabilitiesRepository].
 *
 * The notices are read once each time the account is seen online on a Jellyboost server, and again on
 * [refreshNotices] (which cuts short a retry wait) or [refreshNoticesIfStale]. A network failure, 5xx, 408 or 429
 * is retried with backoff doubling from 2 s up to 5 minutes while observed; any other 4xx is not retried on its
 * own, and the notices read before it stay; a 404 from the notices means the routes are gone, and [leaving] reads
 * [LeavingState.Absent] for the rest of the session. Offline, the notices read earlier in the session stay (in
 * memory only), with [LeavingState.Available.online] `false`.
 *
 * One-off reads and changes send nothing unless the gate says Jellyboost for the signed-in session. An answer
 * that arrives after the session changed is dropped by [JellyboostApi] itself; [record] checks again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
internal class DefaultPruneRepository
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val sessionStateHolder: SessionStateHolder,
        private val capabilitiesRepository: ServerCapabilitiesRepository,
        connectionStateProvider: ConnectionStateProvider,
        private val api: JellyboostApi,
        @ApplicationScope private val scope: CoroutineScope,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : PruneRepository {
        private val held = MutableStateFlow<Held?>(null)

        private val reloadRequests =
            MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /** True for [STALE_AFTER_MS] after a finished read; cleared when the reading stops. */
        @Volatile
        private var fresh = false

        private val mutableKeepForeverChanges =
            MutableSharedFlow<KeepForeverState>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        override val keepForeverChanges: SharedFlow<KeepForeverState> = mutableKeepForeverChanges.asSharedFlow()

        /**
         * Starts from [LeavingState.Unknown] for every new subscriber: an earlier session's answer is never
         * replayed.
         */
        override val leaving: StateFlow<LeavingState> =
            combine(capabilitiesRepository.capabilities, connectionStateProvider.state) { capabilities, connection ->
                Gate(capabilities.identity, capabilities.kind, connection.isOnline)
            }.distinctUntilChanged()
                .flatMapLatest { gate ->
                    val identity = gate.identity
                    when {
                        identity == null || gate.kind == ServerKind.UNKNOWN -> flowOf(LeavingState.Unknown)
                        gate.kind == ServerKind.STOCK -> flowOf(LeavingState.Absent)
                        else -> stateWhileGated(identity, gate.online)
                    }
                }.distinctUntilChanged()
                .flowOn(ioDispatcher)
                .stateIn(
                    scope,
                    SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS, replayExpirationMillis = 0),
                    LeavingState.Unknown,
                )

        override fun refreshNotices() {
            reloadRequests.tryEmit(Unit)
        }

        override fun refreshNoticesIfStale() {
            if (!fresh) refreshNotices()
        }

        override suspend fun keep(noticeId: String): AppResult<PruneChange<Unit>> =
            detached {
                val identity = gatedIdentity() ?: return@detached absent()
                val sentAt = System.currentTimeMillis()
                when (val result = api.keepPruneNotice(identity, noticeId)) {
                    is AppResult.Success -> {
                        record(identity) { current ->
                            val kept = result.value.kept.id
                            current.copy(notices = current.notices?.filterNot { it.id == kept || it.id == noticeId })
                        }
                        // The answer's replacements are not filtered for what this account may see; the read is.
                        refreshNotices()
                        val kept = result.value.kept
                        val resolvedAt = kept.resolvedAt?.let(::parseServerInstant)?.toEpochMilli()
                        val byThisCall = madeByThisCall(resolvedAt, kept.resolvedByName, currentUserName(), sentAt)
                        AppResult.Success(PruneChange(Unit, byThisCall))
                    }

                    is AppResult.Failure -> {
                        refreshNotices()
                        result
                    }
                }
            }

        override suspend fun undoKeep(noticeId: String): AppResult<Unit> =
            detached {
                val identity = gatedIdentity() ?: return@detached absent()
                val result = api.undoKeepPruneNotice(identity, noticeId)
                if (result is AppResult.Success) {
                    result.value.toPendingNotice()?.let { notice ->
                        record(identity) { current ->
                            val others = current.notices.orEmpty().filterNot { it.id == notice.id }
                            current.copy(notices = PruneRules.sortedBySoonest(others + notice))
                        }
                    }
                }
                // The replacements the keep announced are withdrawn by the undo; only a read shows which.
                refreshNotices()
                when (result) {
                    is AppResult.Success -> AppResult.Success(Unit)
                    is AppResult.Failure -> result
                }
            }

        override suspend fun keepForeverState(itemId: String): AppResult<KeepForeverState?> =
            detached {
                val identity = gatedIdentity() ?: return@detached AppResult.Success(null)
                when (val result = api.keepForeverState(identity, itemId)) {
                    is AppResult.Success -> AppResult.Success(result.value.toModel())
                    is AppResult.Failure ->
                        if (result.error is AppError.NotFound) AppResult.Success(null) else result
                }
            }

        override suspend fun setKeepForever(
            itemId: String,
            keep: Boolean,
        ): AppResult<PruneChange<KeepForeverState>> =
            detached {
                val identity = gatedIdentity() ?: return@detached absent()
                val sentAt = System.currentTimeMillis()
                when (val result = api.setKeepForever(identity, itemId, keep)) {
                    is AppResult.Success -> {
                        val state = result.value.toModel()
                        if (state.kept) {
                            val id = PruneRules.normalizeId(state.itemId)
                            record(identity) { current ->
                                current.copy(notices = current.notices?.filterNot { it.isCoveredBy(id) })
                            }
                        }
                        // Notices are withdrawn for a title kept forever and others announced in their place.
                        refreshNotices()
                        mutableKeepForeverChanges.tryEmit(state)
                        val keptAt =
                            result.value.keptAt
                                ?.let(::parseServerInstant)
                                ?.toEpochMilli()
                        val byThisCall =
                            !keep ||
                                (
                                    !state.inherited &&
                                        madeByThisCall(keptAt, result.value.keptByName, currentUserName(), sentAt)
                                )
                        AppResult.Success(PruneChange(state, byThisCall))
                    }

                    is AppResult.Failure -> result
                }
            }

        override suspend fun keepForeverStates(itemIds: Collection<String>): AppResult<KeepForeverStates?> =
            detached {
                val identity = gatedIdentity() ?: return@detached AppResult.Success(null)
                val ids = itemIds.map(PruneRules::normalizeId).distinct()
                var canChange = false
                var enabled = false
                val flags = mutableMapOf<String, KeepForeverFlag>()
                for (chunk in ids.chunked(PruneRules.MAX_BATCH)) {
                    when (val result = api.keepForeverStates(identity, chunk)) {
                        is AppResult.Success -> {
                            canChange = result.value.canChange
                            enabled = result.value.enabled
                            result.value.kept.forEach { (id, flag) ->
                                flags[PruneRules.normalizeId(id)] = KeepForeverFlag(flag.kept, flag.inherited)
                            }
                        }

                        is AppResult.Failure ->
                            return@detached if (result.error is AppError.NotFound) {
                                AppResult.Success(null)
                            } else {
                                result
                            }
                    }
                }
                AppResult.Success(KeepForeverStates(canChange = canChange, enabled = enabled, flags = flags))
            }

        /**
         * Runs [block] on the application's scope and waits for it: the caller going away does not cancel the
         * request, nor the bookkeeping after it.
         */
        private suspend fun <T> detached(block: suspend () -> T): T = scope.async(ioDispatcher) { block() }.await()

        private fun currentUserName(): String? = (sessionStateHolder.state.value as? SessionState.LoggedIn)?.userName

        /** The signed-in session, only while the gate says Jellyboost for it and the routes were not found gone. */
        private fun gatedIdentity(): SessionIdentity? {
            val identity = sessionStateHolder.identity ?: return null
            val capabilities = capabilitiesRepository.capabilities.value
            if (capabilities.identity != identity || capabilities.kind != ServerKind.JELLYBOOST) return null
            return identity.takeUnless { heldFor(it)?.gone == true }
        }

        private fun stateWhileGated(
            identity: SessionIdentity,
            online: Boolean,
        ): Flow<LeavingState> =
            channelFlow {
                fresh = false
                if (online) {
                    launch {
                        merge(flowOf(Unit), reloadRequests).collectLatest {
                            fresh = false
                            load(identity)
                            fresh = true
                            delay(STALE_AFTER_MS)
                            fresh = false
                        }
                    }
                }
                held
                    .map { stateOf(identity, it, online) }
                    .distinctUntilChanged()
                    .collect { send(it) }
            }

        private suspend fun load(identity: SessionIdentity) {
            var backoff = INITIAL_BACKOFF_MS
            while (readOnce(identity) == ReadOutcome.RETRY) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }

        private suspend fun readOnce(identity: SessionIdentity): ReadOutcome {
            val error =
                when (val result = api.pruneNotices(identity)) {
                    is AppResult.Success -> {
                        val notices = result.value.notices.mapNotNull { it.toPendingNotice() }
                        record(identity) {
                            it.copy(canKeep = result.value.canKeep, notices = PruneRules.sortedBySoonest(notices))
                        }
                        return ReadOutcome.DONE
                    }

                    is AppResult.Failure -> result.error
                }
            val transient = error is AppError.Network || (error is AppError.Server && error.statusCode.isTransient())
            when {
                transient -> return ReadOutcome.RETRY
                error is AppError.NotFound -> record(identity) { it.copy(gone = true) }
                else -> Timber.w("Leaving notices refused, not retried until asked: %s", error::class.simpleName)
            }
            return ReadOutcome.DONE
        }

        private fun stateOf(
            identity: SessionIdentity,
            held: Held?,
            online: Boolean,
        ): LeavingState {
            val mine = held?.takeIf { it.identity == identity }
            return if (mine?.gone == true) {
                LeavingState.Absent
            } else {
                LeavingState.Available(
                    canKeep = mine?.canKeep == true,
                    notices = mine?.notices.orEmpty(),
                    online = online,
                    loaded = mine?.notices != null,
                )
            }
        }

        private fun heldFor(identity: SessionIdentity): Held? = held.value?.takeIf { it.identity == identity }

        /**
         * Dropped when [identity] is no longer the session: the answer belongs to nobody on screen. A second guard
         * behind [JellyboostApi]'s own, for the instant between its check and this write.
         */
        private fun record(
            identity: SessionIdentity,
            transform: (Held) -> Held,
        ) {
            if (sessionStateHolder.identity != identity) return
            held.update { current -> transform(current?.takeIf { it.identity == identity } ?: Held(identity)) }
        }

        private fun Int?.isTransient(): Boolean =
            this == null ||
                this >= HttpURLConnection.HTTP_INTERNAL_ERROR ||
                this == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
                this == HTTP_TOO_MANY_REQUESTS

        private enum class ReadOutcome { DONE, RETRY }

        private data class Gate(
            val identity: SessionIdentity?,
            val kind: ServerKind,
            val online: Boolean,
        )

        private data class Held(
            val identity: SessionIdentity,
            val canKeep: Boolean = false,
            val notices: List<LeavingNotice>? = null,
            val gone: Boolean = false,
        )

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
            const val INITIAL_BACKOFF_MS = 2_000L
            const val MAX_BACKOFF_MS = 300_000L
            const val STALE_AFTER_MS = 300_000L
            const val HTTP_TOO_MANY_REQUESTS = 429
        }
    }

private const val PENDING = "pending"

/** `null` for a notice no longer pending, of a kind this app does not know, or with an unreadable date. */
internal fun JellyboostPruneNoticeDto.toPendingNotice(): LeavingNotice? {
    val kind =
        when (kind) {
            "movie" -> LeavingKind.MOVIE
            "season" -> LeavingKind.SEASON
            else -> null
        }
    val pruneAtMillis = parseServerInstant(pruneAt)?.toEpochMilli()
    if (state != PENDING || kind == null || pruneAtMillis == null) return null
    return LeavingNotice(
        id = id,
        kind = kind,
        itemId = itemId,
        seriesId = seriesId,
        title = title,
        seriesName = seriesName,
        seasonNumber = seasonNumber,
        pruneAtEpochMillis = pruneAtMillis,
        canKeep = canKeep,
        canKeepForever = canKeepForever,
    )
}

/** A timestamp without an offset is UTC: the server computes every date in UTC. */
internal fun parseServerInstant(text: String): Instant? =
    runCatchingUnlessCancelled { OffsetDateTime.parse(text).toInstant() }
        .recoverCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) }
        .getOrNull()

/** How far this device's clock may run ahead of the server's before a change of ours reads as an earlier one. */
internal const val CLOCK_SLACK_MS = 30_000L

/**
 * Whether the server's answer shows the change as this call's: recorded at or after the call was sent (by the
 * server's timestamp, within [CLOCK_SLACK_MS]) and, when the server names who made it, by this account. No
 * timestamp, or another name, means it was already done: no Undo, which would revert someone else's change.
 */
internal fun madeByThisCall(
    changedAtEpochMillis: Long?,
    changedByName: String?,
    currentUserName: String?,
    sentAtEpochMillis: Long,
): Boolean =
    changedAtEpochMillis != null &&
        changedAtEpochMillis >= sentAtEpochMillis - CLOCK_SLACK_MS &&
        (changedByName == null || changedByName.equals(currentUserName, ignoreCase = true))

/** A notice the keep-forever flag on [normalizedItemId] withdraws: the title itself, or a season of that series. */
private fun LeavingNotice.isCoveredBy(normalizedItemId: String): Boolean =
    PruneRules.normalizeId(itemId) == normalizedItemId ||
        seriesId?.let(PruneRules::normalizeId) == normalizedItemId

private fun JellyboostPruneKeepForeverStateDto.toModel() =
    KeepForeverState(itemId = itemId, kept = kept, inherited = inherited, canChange = canChange, enabled = enabled)

private fun absent(): AppResult.Failure = AppResult.Failure(AppError.Network(PruneUnavailableException()))

/** Not a Jellyboost session any more (signed out, switched, or the routes are gone): nothing was sent. */
private class PruneUnavailableException : IOException("Pruning is not available for this session")

@Module
@InstallIn(SingletonComponent::class)
internal interface PruneModule {
    @Binds
    @Singleton
    fun bindPruneRepository(impl: DefaultPruneRepository): PruneRepository
}
