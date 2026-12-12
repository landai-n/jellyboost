package dev.jellyboost.core.network

import dev.jellyboost.core.network.TestFixtures.SERVER_ID
import dev.jellyboost.core.network.TestFixtures.USER_ID
import dev.jellyboost.core.network.model.SessionIdentity
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test

class ApiClientProviderTest {
    @Test
    fun `an address change for a session the client no longer carries is refused`() {
        val provider = ApiClientProvider(applicationContext = mockk(), deviceIdProvider = mockk())

        provider.useAddress("https://media.example.com", SessionIdentity(SERVER_ID, USER_ID, generation = 1L)) shouldBe
            false
        provider.sessionIdentity shouldBe null
    }
}
