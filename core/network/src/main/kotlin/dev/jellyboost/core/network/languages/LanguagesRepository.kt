package dev.jellyboost.core.network.languages

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.capabilities.ServerCapabilitiesRepository
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.jellyboost.JellyboostApi
import dev.jellyboost.core.network.jellyboost.JellyboostUserLanguagesDto
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.runCatchingApi
import dev.jellyboost.core.network.storageCall
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.IOException
import java.net.HttpURLConnection
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The signed-in account's languages on a Jellyboost server, gated by [ServerCapabilitiesRepository]: on a stock
 * server [state] is [LanguagesState.Absent], before the gate knows it is [LanguagesState.Unknown], and in neither
 * case does anything here send a fork request.
 *
 * The languages are read once each time the account is seen online on a Jellyboost server. A network failure,
 * 5xx, 408 or 429 is retried with capped backoff while observed; 401/403 or another 4xx marks the read failed for
 * the session; a 404 — from the read or from [save] — means the routes are gone, and [state] reads
 * [LanguagesState.Absent] for the rest of the session.
 *
 * Every answer is recorded only for the session that asked: one that lands after a switch is dropped.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class LanguagesRepository
    @Suppress("LongParameterList")
    @Inject
    internal constructor(
        private val sessionStateHolder: SessionStateHolder,
        capabilitiesRepository: ServerCapabilitiesRepository,
        connectionStateProvider: ConnectionStateProvider,
        private val api: JellyboostApi,
        private val stockApi: LanguagesStockApi,
        private val itemDao: ItemDao,
        @ApplicationScope scope: CoroutineScope,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        private val held = MutableStateFlow<Held?>(null)

        private val reloadRequests =
            MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        private val cultureCache = AtomicReference<Pair<UUID, List<LanguageCulture>>?>(null)

        private val browseChanges =
            MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /**
         * Fires after a save changed what the server answers for this account — titles, overviews, artwork, track
         * defaults. The server's browse-cache rows have already been dropped when it fires; screens holding an
         * answer reload.
         */
        val browseDataChanged: Flow<Unit> = browseChanges.asSharedFlow()

        /**
         * Starts from [LanguagesState.Unknown] for every new subscriber: an earlier session's answer is never replayed.
         */
        val state: StateFlow<LanguagesState> =
            combine(capabilitiesRepository.capabilities, connectionStateProvider.state) { capabilities, connection ->
                Gate(capabilities.identity, capabilities.kind, connection.isOnline)
            }.distinctUntilChanged()
                .flatMapLatest { gate ->
                    val identity = gate.identity
                    when {
                        identity == null || gate.kind == ServerKind.UNKNOWN -> flowOf(LanguagesState.Unknown)
                        gate.kind == ServerKind.STOCK -> flowOf(LanguagesState.Absent)
                        else -> stateWhileGated(identity, gate.online)
                    }
                }.distinctUntilChanged()
                .flowOn(ioDispatcher)
                .stateIn(
                    scope,
                    SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS, replayExpirationMillis = 0),
                    LanguagesState.Unknown,
                )

        /** Every save, in the order asked, each run to its end whoever asked for it is gone. */
        private val saves = Channel<SaveRequest>(Channel.UNLIMITED)

        init {
            scope.launch(ioDispatcher) {
                for (request in saves) {
                    val result =
                        runCatchingUnlessCancelled { saveNow(request) }
                            .getOrElse { AppResult.Failure(AppError.Unknown(it)) }
                    request.result.complete(result)
                }
            }
        }

        /** Reads the languages again, e.g. after a refused change. Ignored while nothing observes [state]. */
        fun refresh() {
            reloadRequests.tryEmit(Unit)
        }

        /**
         * Replaces the account's languages: [understoodLanguages] in the order given, [metadataLanguage] `null` for the
         * library's language. Answers the languages as the server saved them.
         *
         * Saves run one at a time, in the order asked, on the application's scope: cancelling the caller (a screen
         * closing) neither drops a save queued behind another nor skips recording its answer and the browse-cache
         * refresh. A save asked for one account is never sent, nor its answer recorded, once another is signed in.
         */
        fun saveAsync(
            metadataLanguage: String?,
            understoodLanguages: List<String>,
        ): Deferred<AppResult<UserLanguageSettings>> {
            val identity = sessionStateHolder.identity ?: return CompletableDeferred(noSession())
            val request = SaveRequest(identity, metadataLanguage, understoodLanguages)
            if (saves.trySend(request).isFailure) request.result.complete(noSession())
            return request.result
        }

        suspend fun save(
            metadataLanguage: String?,
            understoodLanguages: List<String>,
        ): AppResult<UserLanguageSettings> = saveAsync(metadataLanguage, understoodLanguages).await()

        private suspend fun saveNow(request: SaveRequest): AppResult<UserLanguageSettings> {
            val identity = request.identity
            if (sessionStateHolder.identity != identity) return noSession()
            val before = heldFor(identity)?.settings
            return when (
                val result = api.setUserLanguages(identity, request.metadataLanguage, request.understoodLanguages)
            ) {
                is AppResult.Success -> {
                    val saved = result.value.toModel()
                    record(identity) { it.copy(settings = saved, loadFailed = false) }
                    if (sessionStateHolder.identity == identity && saved.answersDifferentlyFrom(before)) {
                        invalidateBrowseData(identity)
                    }
                    AppResult.Success(saved)
                }

                is AppResult.Failure -> {
                    if (result.error is AppError.NotFound) record(identity) { it.copy(gone = true) }
                    result
                }
            }
        }

        /** Every language the server knows, as it lists them (duplicates included). Remembered per server. */
        suspend fun cultures(): AppResult<List<LanguageCulture>> {
            val identity = sessionStateHolder.identity ?: return noSession()
            cultureCache.get()?.takeIf { it.first == identity.serverId }?.let { return AppResult.Success(it.second) }
            val result =
                runCatchingApi {
                    stockApi.getCultures().mapNotNull { culture ->
                        val code = culture.twoLetterIsoLanguageName.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        LanguageCulture(
                            twoLetterCode = code,
                            threeLetterCode = culture.threeLetterIsoLanguageName?.takeIf { it.isNotBlank() },
                            displayName = culture.displayName.takeIf { it.isNotBlank() } ?: code,
                        )
                    }
                }
            if (result is AppResult.Success && sessionStateHolder.identity?.serverId == identity.serverId) {
                cultureCache.set(identity.serverId to result.value)
            }
            return result
        }

        /** The account's stock audio and subtitle language preferences. */
        suspend fun trackLanguagePreferences(): AppResult<TrackLanguagePreferences> {
            val identity = sessionStateHolder.identity ?: return noSession()
            return runCatchingApi {
                val configuration = stockApi.getCurrentUserConfiguration() ?: throw MissingConfigurationException()
                if (sessionStateHolder.identity != identity) throw SessionMovedException()
                TrackLanguagePreferences(
                    audio = configuration.audioLanguagePreference,
                    subtitles = configuration.subtitleLanguagePreference,
                )
            }
        }

        /**
         * Sets [code] (ISO 639-2) as the audio and/or subtitle language preference, each only where the account has
         * none. The configuration is read fresh and written back whole, so no other preference changes; a
         * preference that is set — here or on another device since — is never replaced.
         */
        suspend fun fillEmptyTrackLanguages(
            code: String,
            audio: Boolean,
            subtitles: Boolean,
        ): AppResult<Unit> {
            val identity = sessionStateHolder.identity ?: return noSession()
            return runCatchingApi {
                val configuration = stockApi.getCurrentUserConfiguration() ?: throw MissingConfigurationException()
                if (sessionStateHolder.identity != identity) throw SessionMovedException()
                val audioPreference = configuration.audioLanguagePreference
                val subtitlePreference = configuration.subtitleLanguagePreference
                val fillAudio = audio && audioPreference.isNullOrBlank()
                val fillSubtitles = subtitles && subtitlePreference.isNullOrBlank()
                val updated =
                    configuration.copy(
                        audioLanguagePreference = if (fillAudio) code else audioPreference,
                        subtitleLanguagePreference = if (fillSubtitles) code else subtitlePreference,
                    )
                if (updated != configuration) stockApi.updateUserConfiguration(identity.userId, updated)
            }
        }

        private fun stateWhileGated(
            identity: SessionIdentity,
            online: Boolean,
        ): Flow<LanguagesState> =
            channelFlow {
                if (online) {
                    launch {
                        load(identity)
                        reloadRequests.collect { load(identity) }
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
                when (val result = api.userLanguages(identity)) {
                    is AppResult.Success -> {
                        record(identity) { it.copy(settings = result.value.toModel(), loadFailed = false) }
                        return ReadOutcome.DONE
                    }

                    is AppResult.Failure -> result.error
                }
            val transient = error is AppError.Network || (error is AppError.Server && error.statusCode.isTransient())
            when {
                transient -> return ReadOutcome.RETRY
                error is AppError.NotFound -> record(identity) { it.copy(gone = true) }
                else -> {
                    Timber.w("Languages read refused for this session: %s", error::class.simpleName)
                    record(identity) { it.copy(loadFailed = true) }
                }
            }
            return ReadOutcome.DONE
        }

        private fun stateOf(
            identity: SessionIdentity,
            held: Held?,
            online: Boolean,
        ): LanguagesState {
            val mine = held?.takeIf { it.identity == identity }
            return if (mine?.gone == true) {
                LanguagesState.Absent
            } else {
                LanguagesState.Available(
                    settings = mine?.settings,
                    online = online,
                    loadFailed = mine?.loadFailed == true && mine.settings == null,
                )
            }
        }

        private fun heldFor(identity: SessionIdentity): Held? = held.value?.takeIf { it.identity == identity }

        /** Dropped when [identity] is no longer the session: the answer belongs to nobody on screen. */
        private fun record(
            identity: SessionIdentity,
            transform: (Held) -> Held,
        ) {
            if (sessionStateHolder.identity != identity) return
            held.update { current -> transform(current?.takeIf { it.identity == identity } ?: Held(identity)) }
        }

        /**
         * The browse cache is per server, not per user, like on a switch: only this server's `BROWSE_CACHE` rows go,
         * never a download's. A failed delete is logged; the screens still reload.
         */
        private suspend fun invalidateBrowseData(identity: SessionIdentity) {
            val dropped =
                storageCall {
                    withContext(ioDispatcher) { itemDao.deleteBrowseCache(identity.serverId, ItemSource.BROWSE_CACHE) }
                }
            if (dropped is AppResult.Failure) {
                Timber.w("Could not drop the browse cache after a language change: %s", dropped.error)
            }
            browseChanges.tryEmit(Unit)
        }

        private fun Int?.isTransient(): Boolean =
            this == null ||
                this >= HttpURLConnection.HTTP_INTERNAL_ERROR ||
                this == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
                this == HTTP_TOO_MANY_REQUESTS

        private enum class ReadOutcome { DONE, RETRY }

        private class SaveRequest(
            val identity: SessionIdentity,
            val metadataLanguage: String?,
            val understoodLanguages: List<String>,
        ) {
            val result = CompletableDeferred<AppResult<UserLanguageSettings>>()
        }

        private data class Gate(
            val identity: SessionIdentity?,
            val kind: ServerKind,
            val online: Boolean,
        )

        private data class Held(
            val identity: SessionIdentity,
            val settings: UserLanguageSettings? = null,
            val gone: Boolean = false,
            val loadFailed: Boolean = false,
        )

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
            const val INITIAL_BACKOFF_MS = 2_000L
            const val MAX_BACKOFF_MS = 300_000L
            const val HTTP_TOO_MANY_REQUESTS = 429
        }
    }

private fun JellyboostUserLanguagesDto.toModel() =
    UserLanguageSettings(
        metadataLanguage = metadataLanguage?.takeIf { it.isNotBlank() },
        understoodLanguages = understoodLanguages,
        libraryLanguages = libraryLanguages,
    )

private fun UserLanguageSettings.answersDifferentlyFrom(before: UserLanguageSettings?): Boolean =
    before == null ||
        metadataLanguage != before.metadataLanguage ||
        understoodLanguages != before.understoodLanguages

private fun noSession(): AppResult.Failure = AppResult.Failure(AppError.Network(SessionMovedException()))

/** The call was made for a session that is no longer the one signed in. A network error: nothing was refused. */
private class SessionMovedException : IOException("The session changed during a languages call")

/** The server sent a user without a configuration, so there is nothing to read-modify-write. */
private class MissingConfigurationException : IllegalStateException("The server sent no user configuration")
