package dev.jellyboost.core.ui.component

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ReconnectRetryTest {
    private val retry = ReconnectRetry()

    @Test
    fun `a load that failed offline is tried again when the network comes back`() {
        retry.onConnectivity(online = false)
        retry.onError()

        retry.onConnectivity(online = true)

        retry.attempt shouldBe 1
    }

    @Test
    fun `a load that failed while still counted online is retried on the next reconnect`() {
        retry.onError()
        retry.onConnectivity(online = false)

        retry.onConnectivity(online = true)

        retry.attempt shouldBe 1
    }

    @Test
    fun `an image that loaded is not reloaded by a reconnect`() {
        retry.onConnectivity(online = false)
        retry.onSuccess()

        retry.onConnectivity(online = true)

        retry.attempt shouldBe 0
    }

    @Test
    fun `one reconnect retries once, and a retry that succeeds stays put`() {
        retry.onError()
        retry.onConnectivity(online = true)
        retry.onSuccess()

        retry.onConnectivity(online = false)
        retry.onConnectivity(online = true)

        retry.attempt shouldBe 1
    }

    @Test
    fun `a retry that fails again is retried at the following reconnect`() {
        retry.onError()
        retry.onConnectivity(online = true)
        retry.onError()

        retry.onConnectivity(online = false)
        retry.onConnectivity(online = true)

        retry.attempt shouldBe 2
    }
}
