package dev.jellyboost.feature.detail

import androidx.lifecycle.SavedStateHandle
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.missing.MissingRepository
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.releases.ReleasesRepository
import dev.jellyboost.core.common.syncplay.SyncPlayGroupHandle
import dev.jellyboost.core.common.syncplay.SyncPlaySession
import dev.jellyboost.core.common.trailers.TrailerLookup
import dev.jellyboost.data.ConnectivityRefresher
import dev.jellyboost.data.JellyfinRepository
import dev.jellyboost.data.downloads.DownloadProvenanceRepository
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.downloads.DownloadServers
import dev.jellyboost.data.userdata.UserDataChange
import dev.jellyboost.data.userdata.UserDataRepository
import dev.jellyboost.feature.detail.trailer.FakePlaybackActivity
import dev.jellyboost.feature.detail.trailer.FakePreviewEnvironment
import dev.jellyboost.feature.detail.trailer.FakeTrailerPlayerFactory
import dev.jellyboost.feature.detail.trailer.FakeTrailerPreferences
import dev.jellyboost.feature.detail.trailer.FakeTrailerRepository
import dev.jellyboost.feature.detail.trailer.TrailerPreviewDependencies
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.extension.RegisterExtension

/**
 * [setUp] stubs only what all four subclasses need. `getEpisodes` and `getSeriesEpisodes` are
 * deliberately **not** here — each subclass that wants either adds its own `@BeforeEach`, which
 * JUnit5 runs after this one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class ItemDetailViewModelFixture {
    protected val dispatcher = StandardTestDispatcher()
    protected val repository = mockk<JellyfinRepository>()
    protected val userDataRepository = mockk<UserDataRepository>()
    protected val changes =
        MutableSharedFlow<UserDataChange>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** What [UserDataRepository.writeForDownloadOwner] publishes, for the foreign page to follow. */
    protected val ownerChanges =
        MutableSharedFlow<UserDataChange>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    protected val downloadStates = MutableStateFlow<Map<String, DownloadState>>(emptyMap())

    protected val bytesOnDisk = MutableStateFlow<Long?>(null)
    protected val downloads =
        mockk<DownloadRepository> {
            every { observeStates() } returns downloadStates
            every { observeBytesOnDisk(any()) } returns bytesOnDisk
        }

    /** What another server's page reads instead of [repository]; the servers it was opened for. */
    protected val local = mockk<JellyfinRepository>()
    protected val localServers = mutableListOf<String>()
    private val localCopies =
        JellyfinRepository.LocalCopies { serverId ->
            localServers += serverId
            local
        }

    /** The servers the device knows, as the foreign page's delete dialog names its owner. */
    protected val downloadServers = MutableStateFlow(DownloadServers())
    protected val provenance =
        mockk<DownloadProvenanceRepository> {
            every { observe() } returns downloadServers
        }

    protected val connectivityChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    protected val connectivityRefresher =
        mockk<ConnectivityRefresher> {
            every { connectivityChanged } returns connectivityChanges
        }

    /**
     * Only [ItemDetailGroupActionsTest] ever writes to this; everywhere else it stays `null`, which
     * is the point — SyncPlay's arrival must change nothing about an ordinary detail page.
     */
    protected val activeGroup = MutableStateFlow<SyncPlayGroupHandle?>(null)
    protected val syncPlaySession =
        mockk<SyncPlaySession>(relaxed = true) {
            every { activeGroup } returns this@ItemDetailViewModelFixture.activeGroup
            coEvery { playForGroup(any(), any()) } returns true
        }

    /** Unknown everywhere but the leaving tests: no panel, no toggle, nothing sent. */
    protected val leaving = MutableStateFlow<LeavingState>(LeavingState.Unknown)
    protected val keepForeverChanges = MutableSharedFlow<KeepForeverState>(extraBufferCapacity = 8)
    protected val prune =
        mockk<PruneRepository>(relaxed = true) {
            every { leaving } returns this@ItemDetailViewModelFixture.leaving
            every { keepForeverChanges } returns this@ItemDetailViewModelFixture.keepForeverChanges
            coEvery { keepForeverState(any()) } returns AppResult.Success(null)
        }

    /** `false` everywhere but the wave 4 tests: not a Jellyboost server, so nothing is asked. */
    protected val releasesAvailable = MutableStateFlow(false)
    protected val releases =
        mockk<ReleasesRepository>(relaxed = true) {
            every { available } returns releasesAvailable
            coEvery { releases(any()) } returns AppResult.Success(null)
            coEvery { personLanguages() } returns emptyList()
        }
    protected val missingAvailable = MutableStateFlow(false)
    protected val missingRepository =
        mockk<MissingRepository>(relaxed = true) {
            every { available } returns missingAvailable
            coEvery { missing(any()) } returns AppResult.Success(null)
        }

    /** A stock server unless a test says otherwise: no trailer, nothing played. */
    protected val trailerRepository = FakeTrailerRepository(answer = TrailerLookup.None)
    protected val trailerPlayers = FakeTrailerPlayerFactory()

    /** The open-source build unless a test says otherwise. */
    protected var acquisition = true
    private val distribution =
        object : DistributionFeatures {
            override val acquisition: Boolean get() = this@ItemDetailViewModelFixture.acquisition
        }

    protected val movie =
        JellyfinItem(id = ITEM_ID, name = "Arrival", type = ItemType.MOVIE, productionYear = 2016)
    protected val series = JellyfinItem(id = ITEM_ID, name = "Westworld", type = ItemType.SERIES)
    protected val season =
        JellyfinItem(id = ITEM_ID, name = "Season 1", type = ItemType.SEASON, seriesId = SERIES_ID)
    protected val episode =
        JellyfinItem(
            id = ITEM_ID,
            name = "The Original",
            type = ItemType.EPISODE,
            seriesId = SERIES_ID,
            seasonId = SEASON_ID,
        )

    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension(dispatcher)

    @BeforeEach
    fun setUp() {
        every { userDataRepository.changes } returns changes
        every { userDataRepository.downloadOwnerChanges(any()) } returns ownerChanges
        coEvery { repository.getSeasons(any()) } returns AppResult.Success(emptyList())
        coEvery { repository.getNextUpForSeries(any()) } returns AppResult.Success(null)
        coEvery { repository.getSimilarItems(any(), any()) } returns AppResult.Success(emptyList())
    }

    /** @param ownerServerId another server's download page, as the Downloads tab opens one. */
    protected fun viewModel(ownerServerId: String? = null) =
        ItemDetailViewModel(
            repository = repository,
            userDataRepository = userDataRepository,
            downloads = downloads,
            connectivityRefresher = connectivityRefresher,
            syncPlaySession = syncPlaySession,
            savedStateHandle =
                SavedStateHandle(
                    buildMap {
                        put(ItemDetailViewModel.ARG_ITEM_ID, ITEM_ID)
                        ownerServerId?.let { put(ItemDetailViewModel.ARG_SERVER_ID, it) }
                    },
                ),
            prune = prune,
            localCopies = localCopies,
            provenance = provenance,
            releases = releases,
            missingRepository = missingRepository,
            distribution = distribution,
            trailers =
                TrailerPreviewDependencies(
                    trailers = trailerRepository,
                    preferences = FakeTrailerPreferences(),
                    environment = FakePreviewEnvironment(),
                    playback = FakePlaybackActivity(),
                    playerFactory = trailerPlayers,
                ),
        )

    protected fun givenSeasonWithEpisodes() {
        coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(season)
        coEvery { repository.getEpisodes(SERIES_ID, ITEM_ID) } returns
            AppResult.Success(
                listOf(
                    JellyfinItem(id = EPISODE_1, name = "The Original", type = ItemType.EPISODE),
                    JellyfinItem(id = EPISODE_2, name = "Chestnut", type = ItemType.EPISODE),
                ),
            )
    }

    protected companion object {
        const val ITEM_ID = "item-1"
        const val SERIES_ID = "series-1"
        const val SEASON_ID = "season-1"
        const val EPISODE_1 = "episode-1"
        const val EPISODE_2 = "episode-2"
    }
}
