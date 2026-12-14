package dev.jellyboost.core.network.model

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.util.UUID

class SavedServerTest {
    private val user = UUID(0L, 1L)
    private val account =
        SavedAccount(
            serverId = UUID(0L, 10L),
            userId = user,
            name = "Sam",
            primaryImageTag = "abc",
            lastUsedAt = null,
            canSwitchDirectly = true,
            isActive = false,
        )

    private fun server(address: String?) =
        SavedServer(
            id = UUID(0L, 10L),
            name = "test-server",
            version = null,
            address = address,
            accounts = listOf(account),
            isActive = false,
        )

    @Test
    fun `the avatar is the public image endpoint, with no credential in it`() {
        val url = server("http://192.168.1.10:8096/").avatarUrlOf(account)

        url shouldBe "http://192.168.1.10:8096/Users/$user/Images/Primary?tag=abc&maxWidth=168"
        url.orEmpty() shouldNotContain "api_key"
        url.orEmpty() shouldNotContain "ApiKey"
        url.orEmpty() shouldNotContain "Token"
    }

    @Test
    fun `no tag or no address means no avatar, not a broken request`() {
        server("http://192.168.1.10:8096").avatarUrlOf(account.copy(primaryImageTag = null)) shouldBe null
        server(null).avatarUrlOf(account) shouldBe null
    }
}
