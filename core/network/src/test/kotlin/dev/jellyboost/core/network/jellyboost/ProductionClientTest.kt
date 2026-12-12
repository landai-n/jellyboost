package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.jellyboost.LoopbackHttpServer.Answer
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.TOKEN
import dev.jellyboost.core.network.jellyboost.di.JellyboostModule
import dev.jellyboost.core.network.model.SessionIdentity
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The client exactly as `JellyboostModule` provides it — network interceptor, OkHttp's own dispatcher —
 * against a loopback HTTP server, so the asynchronous path, redirect hops and cancellation run for real.
 */
class ProductionClientTest {
    private val session = TestSession()
    private val server = LoopbackHttpServer()
    private val elsewhere = LoopbackHttpServer()
    private val canceled = CountDownLatch(1)

    private val client: OkHttpClient =
        JellyboostModule
            .provideJellyboostHttpClient(JellyboostAuthInterceptor(session.provider))
            .newBuilder()
            .eventListener(
                object : EventListener() {
                    override fun canceled(call: Call) = canceled.countDown()
                },
            ).build()

    @AfterEach
    fun close() {
        server.close()
        elsewhere.close()
    }

    @Test
    fun `the probe goes out asynchronously with the token in a header and decodes the answer`() =
        runTest {
            val identity = session.signIn(serverUrl = server.origin)
            server.handler = { Answer(200, """{"understoodLanguages":["fr"],"libraryLanguages":["en"]}""") }

            val result = JellyboostApi(client, session.provider).userLanguages(identity)

            result.shouldBeInstanceOf<AppResult.Success<JellyboostUserLanguagesDto>>()
            val seen = server.seen.single()
            seen.path shouldBe "/Jellyboost/Languages/Users/${identity.userId}"
            seen.headers["authorization"].shouldNotBeNull() shouldContain TOKEN
            seen.headers["accept"] shouldBe "application/json; profile=\"CamelCase\""
        }

    @Test
    fun `every hop on the server is authenticated, and a redirect off the server never sees the token`() {
        val identity = session.signIn(serverUrl = server.origin)
        server.handler = { seen ->
            when (seen.path) {
                "/first" -> Answer(302, headers = mapOf("Location" to "/second"))
                else -> Answer(302, headers = mapOf("Location" to "${elsewhere.origin}/third"))
            }
        }
        elsewhere.handler = { Answer(200, "{}") }

        client.newCall(seamRequest("${server.origin}/first", identity)).execute().use { it.code shouldBe 200 }

        server.seen.map { it.path } shouldBe listOf("/first", "/second")
        server.seen.forEach { it.headers["authorization"].shouldNotBeNull() shouldContain TOKEN }
        elsewhere.seen
            .single()
            .headers["authorization"]
            .shouldBeNull()
    }

    @Test
    fun `cancelling the caller cancels the call in flight`() =
        runTest {
            val identity = session.signIn(serverUrl = server.origin)
            val received = CountDownLatch(1)
            val release = CountDownLatch(1)
            server.handler = {
                received.countDown()
                release.await(TIMEOUT_S, TimeUnit.SECONDS)
                Answer(200, "{}")
            }
            try {
                val job = launch { JellyboostApi(client, session.provider).userLanguages(identity) }
                runCurrent()
                received.await(TIMEOUT_S, TimeUnit.SECONDS) shouldBe true

                job.cancel()
                runCurrent()

                canceled.await(TIMEOUT_S, TimeUnit.SECONDS) shouldBe true
            } finally {
                release.countDown()
            }
        }

    private fun seamRequest(
        url: String,
        identity: SessionIdentity,
    ): Request =
        Request
            .Builder()
            .url(url)
            .tag(SeamCall::class.java, SeamCall(identity, url.toHttpUrl()))
            .build()

    private companion object {
        const val TIMEOUT_S = 5L
    }
}
