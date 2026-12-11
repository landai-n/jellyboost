package dev.jellyboost.core.network.session

import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.junit.jupiter.api.Test
import java.util.UUID

class SessionGateTest {
    private val sessionState = MutableStateFlow<SessionState>(SessionState.Unknown)
    private val sessionRepository =
        mockk<SessionRepository> {
            every { sessionState } returns
                this@SessionGateTest.sessionState
        }
    private val apiClient = mockk<ApiClient>()
    private val apiClientProvider = mockk<ApiClientProvider>()

    @Test
    fun `an already-configured client is not restored again`() =
        runTest {
            configured()

            gate().ensureSession() shouldBe true

            coVerify(exactly = 0) { sessionRepository.restoreSession() }
        }

    @Test
    fun `a cold start restores the stored session`() =
        runTest {
            // What a worker sees on a relaunch after `am force-stop`: WorkManager runs before `MainViewModel`
            // has restored anything.
            unconfigured()
            coEvery { sessionRepository.restoreSession() } answers { configured() }

            gate().ensureSession() shouldBe true

            coVerify(exactly = 1) { sessionRepository.restoreSession() }
        }

    @Test
    fun `a restore that yields nothing reports no session rather than pretending`() =
        runTest {
            unconfigured()
            coEvery { sessionRepository.restoreSession() } returns Unit

            gate().ensureSession() shouldBe false
        }

    @Test
    fun `a base URL without a token is not a usable session`() =
        runTest {
            // An `Authorization` header is built from the token; half a session would fail later, as a 401.
            configured()
            every { apiClient.accessToken } returns null
            coEvery { sessionRepository.restoreSession() } returns Unit

            gate().ensureSession() shouldBe false
        }

    @Test
    fun `the gate answers which identity the client is on`() =
        runTest {
            configured(FIRST)

            gate().activeIdentity() shouldBe FIRST
        }

    @Test
    fun `a client still carrying the previous account's credentials is not a usable session`() =
        runTest {
            // Mid-switch: the session state already names the second identity while the client's base URL
            // and token are still the first one's. A request sent now would go to the wrong server.
            configured(FIRST)
            sessionState.value = loggedIn(SECOND)
            coEvery { sessionRepository.restoreSession() } returns Unit

            gate().activeIdentity() shouldBe null
            gate().currentIdentity() shouldBe null
        }

    @Test
    fun `a configured client with no session published yet is not a usable session`() =
        runTest {
            configured(FIRST)
            sessionState.value = SessionState.LoggedOut
            coEvery { sessionRepository.restoreSession() } returns Unit

            gate().ensureSession() shouldBe false
        }

    private fun gate() =
        SessionGate(sessionRepository = sessionRepository, apiClient = apiClient, apiClientProvider = apiClientProvider)

    private fun configured(identity: SessionIdentity = FIRST) {
        every { apiClient.baseUrl } returns "https://server"
        every { apiClient.accessToken } returns "token"
        every { apiClientProvider.sessionIdentity } returns identity
        sessionState.value = loggedIn(identity)
    }

    private fun unconfigured() {
        every { apiClient.baseUrl } returns null
        every { apiClient.accessToken } returns null
        every { apiClientProvider.sessionIdentity } returns null
        sessionState.value = SessionState.Unknown
    }

    private fun loggedIn(identity: SessionIdentity) =
        SessionState.LoggedIn(
            serverId = identity.serverId,
            userId = identity.userId,
            userName = "casey",
            serverName = "test-server",
            serverVersion = null,
        )

    private companion object {
        val FIRST = SessionIdentity(serverId = UUID(1, 1), userId = UUID(1, 2))
        val SECOND = SessionIdentity(serverId = UUID(2, 1), userId = UUID(2, 2))
    }
}
