package dev.jellyboost.core.network.connectivity

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.model.api.PublicSystemInfo
import org.junit.jupiter.api.Test
import java.util.UUID

class ServerProbeApiTest {
    @Test
    fun `the answer carries the server's id and the version it reports`() {
        val info = decode("""{"ServerName":"test-server","Version":"10.11.11","Id":"$DASHLESS_ID"}""")

        info.toProbeAnswer() shouldBe ProbeAnswer(id = SERVER_ID, version = "10.11.11")
    }

    @Test
    fun `a server reporting no version still answers, with a null version`() {
        val info = decode("""{"ServerName":"test-server","Id":"$DASHLESS_ID"}""")

        info.toProbeAnswer() shouldBe ProbeAnswer(id = SERVER_ID, version = null)
    }

    @Test
    fun `an answer without a usable id is no answer`() {
        decode("""{"ServerName":"test-server","Version":"12.4.0","Id":"not-an-id"}""").toProbeAnswer() shouldBe null
        decode("""{"ServerName":"test-server","Version":"12.4.0"}""").toProbeAnswer() shouldBe null
    }

    private fun decode(body: String): PublicSystemInfo = JSON.decodeFromString(PublicSystemInfo.serializer(), body)

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
        val SERVER_ID: UUID = UUID.fromString("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0")

        /** The form the server sends ids in. */
        const val DASHLESS_ID = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"
    }
}
