package dev.jellyboost.player.api

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpMethod
import org.jellyfin.sdk.api.client.RawResponse
import org.junit.jupiter.api.Test

class SdkPlayerApiTest {
    private val apiClient = mockk<ApiClient>()

    @Test
    fun `stopping an encode sends DELETE Videos ActiveEncodings with both required query parameters`() =
        runTest {
            val query = slot<Map<String, Any?>>()
            coEvery { apiClient.request(any(), any(), any(), capture(query), any()) } returns
                RawResponse(ByteArray(0), HTTP_NO_CONTENT, emptyMap())

            SdkPlayerApi(apiClient, StandardTestDispatcher(testScheduler))
                .stopEncodingProcess(deviceId = "test-device", playSessionId = "play-session")

            coVerify(exactly = 1) {
                apiClient.request(HttpMethod.DELETE, "/Videos/ActiveEncodings", any(), any(), any())
            }
            query.captured shouldBe mapOf("deviceId" to "test-device", "playSessionId" to "play-session")
        }

    private companion object {
        const val HTTP_NO_CONTENT = 204
    }
}
