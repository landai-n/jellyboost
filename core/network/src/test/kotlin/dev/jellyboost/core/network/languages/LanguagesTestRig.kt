package dev.jellyboost.core.network.languages

import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.capabilities.InMemoryCapabilityStore
import dev.jellyboost.core.network.capabilities.capabilitiesOver
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.jellyboost.FakeServer
import dev.jellyboost.core.network.jellyboost.TestSession
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.jellyfin.sdk.model.api.CultureDto
import org.jellyfin.sdk.model.api.SubtitlePlaybackMode
import org.jellyfin.sdk.model.api.UserConfiguration
import java.util.Collections
import java.util.UUID

/** The stock calls, answered from memory; [configuration] is what the server holds. */
internal class FakeLanguagesStockApi : LanguagesStockApi {
    var cultures: List<CultureDto> =
        listOf(
            culture("fr-FR", "French", "fr", "fre"),
            culture("en-US", "English", "en", "eng"),
        )

    var configuration: UserConfiguration? = userConfiguration()

    var cultureCalls = 0

    val updates: MutableList<Pair<UUID, UserConfiguration>> = Collections.synchronizedList(mutableListOf())

    /** Runs before the configuration is answered, e.g. to switch the session mid-call. */
    var beforeConfiguration: () -> Unit = {}

    override suspend fun getCultures(): List<CultureDto> {
        cultureCalls++
        return cultures
    }

    override suspend fun getCurrentUserConfiguration(): UserConfiguration? {
        beforeConfiguration()
        return configuration
    }

    override suspend fun updateUserConfiguration(
        userId: UUID,
        configuration: UserConfiguration,
    ) {
        updates += userId to configuration
        this.configuration = configuration
    }
}

internal fun culture(
    name: String,
    displayName: String,
    twoLetter: String,
    threeLetter: String?,
) = CultureDto(
    name = name,
    displayName = displayName,
    twoLetterIsoLanguageName = twoLetter,
    threeLetterIsoLanguageName = threeLetter,
    threeLetterIsoLanguageNames = listOfNotNull(threeLetter),
)

internal fun userConfiguration(
    audio: String? = null,
    subtitles: String? = null,
) = UserConfiguration(
    audioLanguagePreference = audio,
    playDefaultAudioTrack = true,
    subtitleLanguagePreference = subtitles,
    displayMissingEpisodes = true,
    groupedFolders = emptyList(),
    subtitleMode = SubtitlePlaybackMode.SMART,
    displayCollectionsView = false,
    enableLocalPassword = false,
    orderedViews = emptyList(),
    latestItemsExcludes = emptyList(),
    myMediaExcludes = emptyList(),
    hidePlayedInLatest = true,
    rememberAudioSelections = true,
    rememberSubtitleSelections = false,
    enableNextEpisodeAutoPlay = true,
    castReceiverId = "F007D354",
)

/** A [LanguagesRepository] over the real gate and seam, answered by [server]. */
internal class LanguagesRig(
    val server: FakeServer,
    val session: TestSession = TestSession(),
) {
    val store = InMemoryCapabilityStore()
    val connection = MutableStateFlow(ConnectionState.ONLINE)
    val stockApi = FakeLanguagesStockApi()
    val itemDao: ItemDao = mockk { coEvery { deleteBrowseCache(any(), any()) } returns 3 }

    fun TestScope.repository(): LanguagesRepository {
        val provider = mockk<ConnectionStateProvider> { every { state } returns connection }
        return LanguagesRepository(
            sessionStateHolder = session.holder,
            capabilitiesRepository = capabilitiesOver(server, session, store),
            connectionStateProvider = provider,
            api = session.api(server),
            stockApi = stockApi,
            itemDao = itemDao,
            scope = backgroundScope,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
    }
}

/** Keeps [LanguagesRepository.state] subscribed, as the settings screen would. */
internal fun TestScope.observe(repository: LanguagesRepository) = backgroundScope.launch { repository.state.collect {} }
