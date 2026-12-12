package dev.jellyboost.core.network

import dev.jellyboost.core.network.TestFixtures.SERVER_ID
import dev.jellyboost.core.network.TestFixtures.USER_ID
import dev.jellyboost.core.network.model.SessionIdentity
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import io.mockk.verify
import org.jellyfin.sdk.api.client.ApiClient
import org.junit.jupiter.api.Test

class ApiClientProviderTest {
    @Test
    fun `an address change for a session the client no longer carries is refused`() {
        val provider = ApiClientProvider(applicationContext = mockk(), deviceIdProvider = mockk())

        provider.useAddress("https://media.example.com", SessionIdentity(SERVER_ID, USER_ID, generation = 1L)) shouldBe
            false
        provider.sessionIdentity shouldBe null
    }

    @Test
    fun `pointing the sign-in client at another server leaves the session client and its identity alone`() {
        val session = mockk<ApiClient>(relaxed = true)
        val signIn = mockk<ApiClient>(relaxed = true)
        val clients = ArrayDeque(listOf(session, signIn))
        val provider = ApiClientProvider(mockk(), mockk()) { clients.removeFirst() }
        val identity = SessionIdentity(SERVER_ID, USER_ID, generation = 1L)
        provider.apiClient
        provider.useSession("https://media.example.com", "session-token", identity)

        provider.useServer("http://192.168.1.10:8096")

        verify(exactly = 1) { session.update(any(), any(), any(), any()) }
        verify(exactly = 1) { signIn.update("http://192.168.1.10:8096", null, any(), any()) }
        provider.sessionIdentity shouldBe identity
        (provider.authClient === provider.apiClient) shouldBe false
    }
}
