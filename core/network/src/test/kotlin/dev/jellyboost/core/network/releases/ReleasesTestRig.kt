package dev.jellyboost.core.network.releases

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.network.capabilities.InMemoryCapabilityStore
import dev.jellyboost.core.network.capabilities.capabilitiesOver
import dev.jellyboost.core.network.jellyboost.FakeServer
import dev.jellyboost.core.network.jellyboost.TestSession
import dev.jellyboost.core.network.languages.LanguagesRepository
import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.languages.TrackLanguagePreferences
import dev.jellyboost.core.network.missing.DefaultMissingRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/** The Releases and Missing repositories over the real gate and seam, answered by [server]. */
internal class ReleasesRig(
    val server: FakeServer,
    acquisitionEnabled: Boolean = true,
    val session: TestSession = TestSession(),
) {
    val store = InMemoryCapabilityStore()
    val languagesState = MutableStateFlow<LanguagesState>(LanguagesState.Unknown)
    var trackPreferences = TrackLanguagePreferences(audio = null, subtitles = null)
    private val distribution =
        object : DistributionFeatures {
            override val acquisition: Boolean = acquisitionEnabled
        }

    private val languages =
        mockk<LanguagesRepository> {
            every { state } returns languagesState
            coEvery { trackLanguagePreferences() } answers { AppResult.Success(trackPreferences) }
        }

    fun TestScope.releases(): DefaultReleasesRepository =
        DefaultReleasesRepository(
            sessionStateHolder = session.holder,
            capabilitiesRepository = capabilitiesOver(server, session, store),
            api = session.api(server),
            languages = languages,
            distribution = distribution,
            scope = backgroundScope,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        ).also { repository -> backgroundScope.launch { repository.available.collect {} } }

    fun TestScope.missing(): DefaultMissingRepository =
        DefaultMissingRepository(
            sessionStateHolder = session.holder,
            capabilitiesRepository = capabilitiesOver(server, session, store),
            api = session.api(server),
            distribution = distribution,
            scope = backgroundScope,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        ).also { repository -> backgroundScope.launch { repository.available.collect {} } }

    /** Every request sent, as `METHOD /path`. */
    fun sent(): List<String> = server.requests.map { "${it.method} ${it.url.encodedPath}" }
}

/** Ids shaped like the server's (32 hex digits); none names a real title. */
internal object ReleasesIds {
    const val MOVIE = "0000000000000000000000000000c001"
    const val SEASON = "0000000000000000000000000000c002"
    const val SERIES = "0000000000000000000000000000c003"
}

/** A ReleasesItem as the fork writes it. */
@Suppress("LongParameterList")
internal fun releasesJson(
    itemId: String = ReleasesIds.MOVIE,
    fileCount: Int = 1,
    source: String = "live",
    canImprove: Boolean = true,
    activeWalks: Int = 0,
    tier: Int = 4,
    walk: String = "null",
    preparing: String = "null",
): String =
    """
    {"itemId":"$itemId","fileCount":$fileCount,"archivedCount":0,"source":"$source","ladder":"standard",
    "ladderLanguage":null,"dubLanguages":["fr"],"subLanguages":["en","fr"],"betterTiers":[1,2,3],
    "summary":{"known":1,"unknown":0,"worstTier":$tier,"canImprove":$canImprove,"activeWalks":$activeWalks,
    "byTier":{"$tier":1}},"preparing":$preparing,
    "items":[{"kind":"movie","title":"Paper Harbour","tier":$tier,"effectiveTier":$tier,"dubStatus":"yes",
    "fromSnapshot":false,"snapshotAt":null,"measured":false,"walk":$walk}]}
    """.trimIndent()
