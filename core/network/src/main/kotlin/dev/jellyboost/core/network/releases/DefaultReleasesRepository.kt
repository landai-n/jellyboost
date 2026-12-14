package dev.jellyboost.core.network.releases

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.getOrNull
import dev.jellyboost.core.common.releases.OutOfSyncOutcome
import dev.jellyboost.core.common.releases.ReleasesItem
import dev.jellyboost.core.common.releases.ReleasesRepository
import dev.jellyboost.core.common.releases.ReleasesSearch
import dev.jellyboost.core.common.tracks.LanguageCodes
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.capabilities.ServerCapabilitiesRepository
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.jellyboost.JellyboostApi
import dev.jellyboost.core.network.jellyboost.JellyboostReleasesItemDto
import dev.jellyboost.core.network.jellyboost.JellyboostReleasesRevertDto
import dev.jellyboost.core.network.languages.LanguagesRepository
import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.model.SessionIdentity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.IOException
import java.net.HttpURLConnection
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ReleasesRepository] over the seam, gated by [ServerCapabilitiesRepository]: every call checks, before sending,
 * that the signed-in session is the one the gate says is a Jellyboost server. The search routes also need
 * [DistributionFeatures.acquisition]; without it they send nothing and read as absent.
 *
 * A change (a search started or stopped, a report) runs to its end on the application's scope: the page closing
 * mid-request neither cancels it nor loses its answer.
 */
@Singleton
internal class DefaultReleasesRepository
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val sessionStateHolder: SessionStateHolder,
        private val capabilitiesRepository: ServerCapabilitiesRepository,
        private val api: JellyboostApi,
        private val languages: LanguagesRepository,
        private val distribution: DistributionFeatures,
        @ApplicationScope private val scope: CoroutineScope,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ReleasesRepository {
        override val available: StateFlow<Boolean> =
            capabilitiesRepository.capabilities
                .map { it.identity != null && it.kind == ServerKind.JELLYBOOST }
                .distinctUntilChanged()
                .flowOn(ioDispatcher)
                .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS, replayExpirationMillis = 0), false)

        override suspend fun releases(itemId: String): AppResult<ReleasesItem?> {
            val identity = searchIdentity() ?: return AppResult.Success(null)
            return when (val result = api.releases(identity, itemId)) {
                is AppResult.Success -> AppResult.Success(result.value.toModel())
                is AppResult.Failure -> if (result.error.meansAbsent()) AppResult.Success(null) else result
            }
        }

        override suspend fun search(itemId: String): AppResult<ReleasesSearch> =
            detached {
                val identity = searchIdentity() ?: return@detached unavailable()
                when (val result = api.searchRelease(identity, itemId)) {
                    is AppResult.Success ->
                        AppResult.Success(
                            ReleasesSearch(
                                item = result.value.item.toModel(),
                                started = result.value.started,
                                alreadyRunning = result.value.alreadyRunning,
                                nothingBetter = result.value.nothingBetter,
                            ),
                        )

                    is AppResult.Failure -> result
                }
            }

        override suspend fun stopSearch(itemId: String): AppResult<Unit> =
            detached {
                val identity = searchIdentity() ?: return@detached unavailable()
                when (val result = api.cancelReleaseSearch(identity, itemId)) {
                    is AppResult.Success -> AppResult.Success(Unit)
                    is AppResult.Failure -> result
                }
            }

        override suspend fun outOfSync(itemId: String): OutOfSyncOutcome =
            detached {
                val identity = gatedIdentity() ?: return@detached OutOfSyncOutcome.FAILED
                when (val result = api.outOfSync(identity, itemId)) {
                    is AppResult.Success -> result.value.toOutcome()
                    is AppResult.Failure ->
                        if (result.error is AppError.NotFound) OutOfSyncOutcome.NOTHING else OutOfSyncOutcome.FAILED
                }
            }

        override suspend fun personLanguages(): List<String> {
            val identity = gatedIdentity() ?: return emptyList()
            val held = (languages.state.value as? LanguagesState.Available)?.settings
            val understood: List<String>?
            val metadata: String?
            if (held != null) {
                understood = held.understoodLanguages
                metadata = held.metadataLanguage
            } else {
                val read = api.userLanguages(identity).getOrNull()
                understood = read?.understoodLanguages
                metadata = read?.metadataLanguage
            }
            val preferences = languages.trackLanguagePreferences().getOrNull()
            if (sessionStateHolder.identity != identity) return emptyList()
            return LanguageCodes.personLanguages(understood, preferences?.audio, preferences?.subtitles, metadata)
        }

        /** Runs [block] on the application's scope and waits for it. */
        private suspend fun <T> detached(block: suspend () -> T): T = scope.async(ioDispatcher) { block() }.await()

        private fun searchIdentity(): SessionIdentity? = gatedIdentity()?.takeIf { distribution.acquisition }

        /** The signed-in session, only while the gate says Jellyboost for it. */
        private fun gatedIdentity(): SessionIdentity? {
            val identity = sessionStateHolder.identity ?: return null
            val capabilities = capabilitiesRepository.capabilities.value
            return identity.takeIf { capabilities.identity == it && capabilities.kind == ServerKind.JELLYBOOST }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }

/** 401/403 (not allowed), 404 (not ranked) and 503 (grab not set up or down): no offer, and nothing to say. */
private fun AppError.meansAbsent(): Boolean =
    this is AppError.Unauthorized ||
        this is AppError.NotFound ||
        (this is AppError.Server && statusCode == HttpURLConnection.HTTP_UNAVAILABLE)

internal fun JellyboostReleasesItemDto.toModel(): ReleasesItem =
    ReleasesItem(
        itemId = itemId,
        fileCount = fileCount,
        source = source,
        ladder = ladder,
        ladderLanguage = ladderLanguage,
        dubLanguages = dubLanguages,
        subLanguages = subLanguages,
        betterTiers = betterTiers,
        summary =
            ReleasesItem.Summary(
                known = summary.known,
                unknown = summary.unknown,
                worstTier = summary.worstTier,
                canImprove = summary.canImprove,
                activeWalks = summary.activeWalks,
                byTier = summary.byTier.mapNotNull { (tier, count) -> tier.toIntOrNull()?.let { it to count } }.toMap(),
            ),
        preparing = preparing?.let { ReleasesItem.Preparing(it.phase, it.files, it.filesReady) },
        files =
            items.map { file ->
                ReleasesItem.File(
                    kind = file.kind,
                    title = file.title,
                    tier = file.tier,
                    effectiveTier = file.effectiveTier,
                    dubStatus = file.dubStatus,
                    walk =
                        file.walk?.let {
                            ReleasesItem.Walk(
                                id = it.id,
                                status = it.status,
                                active = it.active,
                                startTier = it.startTier,
                                currentTier = it.currentTier,
                                progress = it.progress,
                            )
                        },
                )
            },
    )

/** As the web's `outOfSyncMessage`: anything being put back first, then anything put back, else nothing. */
internal fun JellyboostReleasesRevertDto.toOutcome(): OutOfSyncOutcome {
    val statuses = reverted?.map { it.status } ?: return OutOfSyncOutcome.FAILED
    return when {
        "reverting" in statuses -> OutOfSyncOutcome.REVERTING
        "reverted" in statuses || "dry-run" in statuses -> OutOfSyncOutcome.REMOVED
        else -> OutOfSyncOutcome.NOTHING
    }
}

private fun unavailable(): AppResult.Failure = AppResult.Failure(AppError.Network(ReleasesUnavailableException()))

/** Not a Jellyboost session (signed out, switched, stock), or a distribution without the search: nothing was sent. */
private class ReleasesUnavailableException : IOException("Better version is not available for this session")

@Module
@InstallIn(SingletonComponent::class)
internal interface ReleasesModule {
    @Binds
    @Singleton
    fun bindReleasesRepository(impl: DefaultReleasesRepository): ReleasesRepository
}
