package dev.jellyboost.core.network

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.JellyfinOptions
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.operations.SystemApi
import org.jellyfin.sdk.discovery.RecommendedServerInfoScore
import org.jellyfin.sdk.discovery.RecommendedServerIssue
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.ServerVersion
import org.jellyfin.sdk.model.api.PublicSystemInfo
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * The SDK's own scoring, end to end into [selectRecommendedServer]: only the transport is faked. The
 * options are built as `ApiClientProvider` builds them, leaving the SDK's default minimum server
 * version in place, so these cases are exactly the servers the setup screen accepts or refuses.
 */
class RecommendedServerScoringTest {
    @Test
    @DisplayName("a stock Jellyfin 12.4.0 server scores GREAT and is selected")
    fun stock124IsSelected() =
        runTest {
            val servers = discover(systemInfo(version = "12.4.0"))

            servers.single().score shouldBe RecommendedServerInfoScore.GREAT
            (selectRecommendedServer(servers) as AppResult.Success).value.address shouldBe ADDRESS
        }

    @Test
    @DisplayName("an older 12.x server is still accepted")
    fun earlier12IsSelected() =
        runTest {
            val servers = discover(systemInfo(version = "12.0.0"))

            servers.single().score shouldBe RecommendedServerInfoScore.GOOD
            selectRecommendedServer(servers).shouldBeInstanceOf<AppResult.Success<*>>()
        }

    @Test
    @DisplayName("a 10.11 server answers but is refused as incompatible, not as unreachable")
    fun server1011IsIncompatible() =
        runTest {
            val servers = discover(systemInfo(version = "10.11.11"))

            servers.single().score shouldBe RecommendedServerInfoScore.OK
            servers.single().issues shouldContain
                RecommendedServerIssue.UnsupportedServerVersion(ServerVersion(10, 11, 11))
            val error = (selectRecommendedServer(servers) as AppResult.Failure).error
            error.shouldBeInstanceOf<AppError.ServerResolution>()
            error.incompatibleAddresses shouldBe listOf(ADDRESS)
            error.unreachableAddresses shouldBe emptyList()
        }

    private suspend fun discover(info: PublicSystemInfo) =
        jellyfinAnswering(info).discovery.getRecommendedServers(listOf(ADDRESS)).toList()

    private fun jellyfinAnswering(info: PublicSystemInfo): Jellyfin {
        val systemApi =
            mockk<SystemApi> {
                coEvery { getPublicSystemInfo() } returns Response(info, status = 200, headers = emptyMap())
            }
        val client =
            mockk<ApiClient> {
                every { getOrCreateApi(SystemApi::class, any()) } returns systemApi
            }
        val options =
            JellyfinOptions.Builder().apply {
                context = mockk(relaxed = true)
                clientInfo = ClientInfo(name = "Jellyboost", version = "test")
                deviceInfo = DeviceInfo(id = "device-1", name = "test tablet")
                apiClientFactory = { _, _, _, _, _, _ -> client }
                socketConnectionFactory = mockk(relaxed = true)
            }
        return Jellyfin(options)
    }

    private fun systemInfo(version: String) =
        PublicSystemInfo(
            id = TestFixtures.SERVER_ID.toString(),
            serverName = "test-server",
            version = version,
            productName = "Jellyfin Server",
        )

    private companion object {
        const val ADDRESS = "http://192.168.1.10:8096"
    }
}
