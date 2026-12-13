package dev.jellyboost.core.network.prune

import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.capabilities.InMemoryCapabilityStore
import dev.jellyboost.core.network.capabilities.capabilitiesOver
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.jellyboost.FakeServer
import dev.jellyboost.core.network.jellyboost.TestSession
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/** A [DefaultPruneRepository] over the real gate and seam, answered by [server]. */
internal class PruneRig(
    val server: FakeServer,
    val session: TestSession = TestSession(),
) {
    val store = InMemoryCapabilityStore()
    val connection = MutableStateFlow(ConnectionState.ONLINE)

    fun TestScope.repository(): DefaultPruneRepository {
        val provider = mockk<ConnectionStateProvider> { every { state } returns connection }
        return DefaultPruneRepository(
            sessionStateHolder = session.holder,
            capabilitiesRepository = capabilitiesOver(server, session, store),
            connectionStateProvider = provider,
            api = session.api(server),
            scope = backgroundScope,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
    }
}

/** Keeps [DefaultPruneRepository.leaving] subscribed, as Home would. */
internal fun TestScope.observe(repository: DefaultPruneRepository) =
    backgroundScope.launch { repository.leaving.collect {} }

/** Ids shaped like the server's (32 hex digits); none names a real title. */
internal object PruneIds {
    const val NOTICE_MOVIE = "0000000000000000000000000000a001"
    const val NOTICE_SEASON = "0000000000000000000000000000a002"
    const val NOTICE_REPLACEMENT = "0000000000000000000000000000a003"
    const val MOVIE = "0000000000000000000000000000b001"
    const val SEASON = "0000000000000000000000000000b002"
    const val SERIES = "0000000000000000000000000000b003"
    const val OTHER_MOVIE = "0000000000000000000000000000b004"
}

/** A notice as the fork writes it (camelCase, every field present). */
@Suppress("LongParameterList")
internal fun noticeJson(
    id: String = PruneIds.NOTICE_MOVIE,
    kind: String = "movie",
    itemId: String = PruneIds.MOVIE,
    seriesId: String? = null,
    title: String = "Paper Harbour",
    seriesName: String? = null,
    seasonNumber: Int? = null,
    pruneAt: String = "2026-12-18T03:00:00.0000000Z",
    state: String = "pending",
    canKeep: Boolean = true,
    canKeepForever: Boolean = true,
    resolvedAt: String? = null,
    resolvedByName: String? = null,
): String =
    """
    {"id":"$id","kind":"$kind","itemId":"$itemId","seriesId":${seriesId.json()},"title":"$title",
    "seriesName":${seriesName.json()},"seasonNumber":${seasonNumber ?: "null"},"bytes":1073741824,
    "announcedAt":"2026-12-11T03:00:00.0000000Z","pruneAt":"$pruneAt","daysLeft":5,"state":"$state",
    "canKeep":$canKeep,"resolvedAt":${resolvedAt.json()},"replacesNoticeId":null,
    "resolvedByName":${resolvedByName.json()},"reason":null,
    "note":null,"freedBytes":0,"keptForever":false,"canKeepForever":$canKeepForever}
    """.trimIndent()

internal fun noticesJson(
    vararg notices: String,
    canKeep: Boolean = true,
): String = """{"canKeep":$canKeep,"notices":[${notices.joinToString(",")}]}"""

@Suppress("LongParameterList")
internal fun keepForeverJson(
    itemId: String,
    kept: Boolean,
    inherited: Boolean = false,
    canChange: Boolean = true,
    enabled: Boolean = true,
    kind: String = "movie",
    keptAt: String? = null,
    keptByName: String? = null,
): String =
    """
    {"itemId":"$itemId","kind":"$kind","enabled":$enabled,"kept":$kept,"inherited":$inherited,
    "canChange":$canChange,"keptByName":${keptByName.json()},"keptAt":${keptAt.json()},"replacements":[]}
    """.trimIndent()

private fun String?.json(): String = this?.let { "\"$it\"" } ?: "null"
