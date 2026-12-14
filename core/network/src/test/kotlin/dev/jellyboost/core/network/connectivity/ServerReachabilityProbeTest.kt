package dev.jellyboost.core.network.connectivity

import dev.jellyboost.core.database.dao.ServerDao
import dev.jellyboost.core.database.entities.ServerAddressEntity
import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.TestFixtures.SERVER_ID
import dev.jellyboost.core.network.TestFixtures.SERVER_NAME
import dev.jellyboost.core.network.TestFixtures.SERVER_VERSION
import dev.jellyboost.core.network.TestFixtures.USER_ID
import dev.jellyboost.core.network.TestFixtures.USER_NAME
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ServerReachabilityProbeTest {
    private val probeApi = mockk<ServerProbeApi>()
    private val serverDao = mockk<ServerDao>()
    private val sessionStateHolder = SessionStateHolder()
    private val apiClient = mockk<ApiClient>(relaxed = true)
    private val apiClientProvider = mockk<ApiClientProvider>(relaxed = true)

    @BeforeEach
    fun setUp() {
        every { apiClientProvider.apiClient } returns apiClient
        every { apiClient.baseUrl } returns LAN
        every { apiClientProvider.sessionIdentity } returns PROBED_FOR
        coEvery { serverDao.getAddresses(SERVER_ID) } returns listOf(address(LAN), address(REMOTE))
        coEvery { serverDao.updateVersion(any(), any()) } returns 0
        sessionStateHolder.update(loggedIn())
    }

    /** Built per test so the probe's IO dispatcher shares `runTest`'s scheduler, or the budget is real time. */
    private fun TestScope.probe() =
        ServerReachabilityProbe(
            probeApi = probeApi,
            serverDao = serverDao,
            sessionStateHolder = sessionStateHolder,
            apiClientProvider = apiClientProvider,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

    @Test
    fun `reports unreachable when nobody is signed in`() =
        runTest {
            sessionStateHolder.update(SessionState.LoggedOut)

            probe().probeServer() shouldBe ServerProbeResult.Unreachable
            coVerify(exactly = 0) { probeApi.probe(any()) }
        }

    @Test
    fun `tries the address the client is already using first`() =
        runTest {
            coEvery { probeApi.probe(LAN) } returns answer(SERVER_ID)

            probe().probeServer() shouldBe ServerProbeResult.Reachable

            coVerify(exactly = 0) { probeApi.probe(REMOTE) }
            verify(exactly = 0) { apiClientProvider.useAddress(any(), any()) }
        }

    @Test
    fun `rotates to the next stored address when the current one is silent`() =
        runTest {
            coEvery { probeApi.probe(LAN) } returns null
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID)

            probe().probeServer() shouldBe ServerProbeResult.Reachable

            verify(exactly = 1) { apiClientProvider.useAddress(REMOTE, PROBED_FOR) }
        }

    @Test
    fun `never switches to an address that answers as a different server`() =
        runTest {
            // The attack this guards: the user's home LAN address answered, on some other network, by a host
            // that is not their server. It must not receive the client — and its token.
            coEvery { probeApi.probe(LAN) } returns answer(IMPOSTOR_ID)
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID)

            probe().probeServer() shouldBe ServerProbeResult.Reachable

            verify(exactly = 0) { apiClientProvider.useAddress(LAN, any()) }
            verify(exactly = 1) { apiClientProvider.useAddress(REMOTE, PROBED_FOR) }
        }

    @Test
    fun `re-points only for the session the probe started under, even if a switch lands mid-probe`() =
        runTest {
            every { apiClientProvider.sessionIdentity } returnsMany listOf(PROBED_FOR, SWITCHED_TO)
            coEvery { probeApi.probe(LAN) } returns null
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID)

            probe().probeServer() shouldBe ServerProbeResult.Reachable

            verify(exactly = 1) { apiClientProvider.useAddress(REMOTE, PROBED_FOR) }
            verify(exactly = 0) { apiClientProvider.useAddress(any(), SWITCHED_TO) }
        }

    @Test
    fun `reports unreachable when the only answering host is not our server`() =
        runTest {
            coEvery { probeApi.probe(LAN) } returns answer(IMPOSTOR_ID)
            coEvery { probeApi.probe(REMOTE) } returns null

            probe().probeServer() shouldBe ServerProbeResult.Unreachable

            verify(exactly = 0) { apiClientProvider.useAddress(any(), any()) }
        }

    @Test
    fun `reports unreachable only after every candidate has been tried`() =
        runTest {
            coEvery { probeApi.probe(any()) } returns null

            probe().probeServer() shouldBe ServerProbeResult.Unreachable

            coVerify(exactly = 1) { probeApi.probe(LAN) }
            coVerify(exactly = 1) { probeApi.probe(REMOTE) }
            verify(exactly = 0) { apiClientProvider.useAddress(any(), any()) }
        }

    @Test
    fun `probes each address at most once even when it is stored twice`() =
        runTest {
            // `getAddresses` also returns the address the client already uses, so a naive list probes it twice.
            coEvery { probeApi.probe(any()) } returns null

            probe().probeServer() shouldBe ServerProbeResult.Unreachable

            coVerify(exactly = 1) { probeApi.probe(LAN) }
        }

    @Test
    fun `gives each address only the probe budget before moving on`() =
        runTest {
            coEvery { probeApi.probe(LAN) } coAnswers {
                delay(HANGING_FOREVER_MS)
                answer(SERVER_ID)
            }
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID)

            val start = testScheduler.currentTime
            probe().probeServer() shouldBe ServerProbeResult.Reachable

            // Exactly one budget spent on the hanging address, not a 30-second socket timeout.
            (testScheduler.currentTime - start) shouldBe ServerReachabilityProbe.PROBE_TIMEOUT_MS
        }

    @Test
    fun `a database failure still lets the current address be probed`() =
        runTest {
            coEvery { serverDao.getAddresses(any()) } throws IOException("database gone")
            coEvery { probeApi.probe(LAN) } returns answer(SERVER_ID)

            probe().probeServer() shouldBe ServerProbeResult.Reachable
        }

    @Test
    fun `never switches to our server's id on a version below the minimum, and says it is incompatible`() =
        runTest {
            // The deployment this guards: a production server and its staging copy share one server id, and the
            // copy still runs 10.11 — whose `MediaStream`s this SDK cannot decode.
            coEvery { probeApi.probe(LAN) } returns null
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID, version = "10.11.11")

            probe().probeServer() shouldBe
                ServerProbeResult.Incompatible(serverName = SERVER_NAME, version = "10.11.11", requiredVersion = "12.0")

            verify(exactly = 0) { apiClientProvider.useAddress(any(), any()) }
            coVerify(exactly = 0) { serverDao.updateVersion(any(), any()) }
        }

    @Test
    fun `an outdated copy listed first is skipped for a supported one behind it`() =
        runTest {
            coEvery { probeApi.probe(LAN) } returns answer(SERVER_ID, version = "10.11.11")
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID, version = "12.4.0")

            probe().probeServer() shouldBe ServerProbeResult.Reachable

            verify(exactly = 0) { apiClientProvider.useAddress(LAN, any()) }
            verify(exactly = 1) { apiClientProvider.useAddress(REMOTE, PROBED_FOR) }
        }

    @Test
    fun `our server on the minimum version or later is switched to`() =
        runTest {
            coEvery { probeApi.probe(LAN) } returns null
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID, version = "12.0.0")

            probe().probeServer() shouldBe ServerProbeResult.Reachable

            verify(exactly = 1) { apiClientProvider.useAddress(REMOTE, PROBED_FOR) }
        }

    @Test
    fun `a missing or unparseable version does not lock the user out`() =
        runTest {
            coEvery { probeApi.probe(LAN) } returns null
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID, version = null)
            probe().probeServer() shouldBe ServerProbeResult.Reachable

            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID, version = "not-a-version")
            probe().probeServer() shouldBe ServerProbeResult.Reachable

            verify(exactly = 2) { apiClientProvider.useAddress(REMOTE, PROBED_FOR) }
        }

    @Test
    fun `a stranger and an outdated copy together are still incompatible, not unreachable`() =
        runTest {
            coEvery { probeApi.probe(LAN) } returns answer(IMPOSTOR_ID)
            coEvery { probeApi.probe(REMOTE) } returns answer(SERVER_ID, version = "10.11.11")

            (probe().probeServer() is ServerProbeResult.Incompatible) shouldBe true
        }

    @Test
    fun `an accepted answer refreshes the stored version`() =
        runTest {
            // Written at sign-in only: a user who signed in on 10.11 still has "10.11.x" stored after the upgrade.
            coEvery { probeApi.probe(LAN) } returns answer(SERVER_ID, version = "12.4.1")

            probe().probeServer() shouldBe ServerProbeResult.Reachable

            coVerify(exactly = 1) { serverDao.updateVersion(SERVER_ID, "12.4.1") }
        }

    @Test
    fun `an answer without a version leaves the stored one alone`() =
        runTest {
            coEvery { probeApi.probe(LAN) } returns answer(SERVER_ID, version = null)

            probe().probeServer() shouldBe ServerProbeResult.Reachable

            coVerify(exactly = 0) { serverDao.updateVersion(any(), any()) }
        }

    @Test
    fun `a failed version refresh does not change the verdict`() =
        runTest {
            coEvery { serverDao.updateVersion(any(), any()) } throws IOException("database gone")
            coEvery { probeApi.probe(LAN) } returns answer(SERVER_ID, version = "12.4.1")

            probe().probeServer() shouldBe ServerProbeResult.Reachable
        }

    private fun answer(
        id: UUID,
        version: String? = SERVER_VERSION,
    ) = ProbeAnswer(id = id, version = version)

    private fun address(value: String) = ServerAddressEntity(serverId = SERVER_ID, address = value)

    private fun loggedIn() =
        SessionState.LoggedIn(
            serverId = SERVER_ID,
            userId = USER_ID,
            userName = USER_NAME,
            serverName = SERVER_NAME,
            serverVersion = SERVER_VERSION,
        )

    private companion object {
        const val LAN = "http://192.168.1.10:8096"
        const val REMOTE = "https://media.example.com"

        /** A host that answers the probe but is not the server the user signed in to. */
        val IMPOSTOR_ID: UUID = UUID.fromString("00000000-0000-0000-0000-00000000bad1")

        val PROBED_FOR = SessionIdentity(SERVER_ID, USER_ID, generation = 1L)

        /** Another account the user switched to while the probe was waiting on an answer. */
        val SWITCHED_TO = SessionIdentity(UUID.fromString("00000000-0000-0000-0000-0000000000b2"), USER_ID, 2L)

        /** Far longer than any budget, but finite so the virtual clock stays sane. */
        const val HANGING_FOREVER_MS = 10 * 60 * 1000L
    }
}
