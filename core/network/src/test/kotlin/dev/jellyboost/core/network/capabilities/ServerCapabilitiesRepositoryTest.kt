package dev.jellyboost.core.network.capabilities

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.jellyboost.TestSession
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.SERVER_B
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.USER_SAM
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ServerCapabilitiesRepositoryTest {
    private val session = TestSession()
    private val server = JellyboostServerFake()
    private val store = InMemoryCapabilityStore()

    private fun TestScope.repository() = capabilitiesOver(server, session, store)

    private fun TestScope.settle() {
        runCurrent()
    }

    // ---- classification ----------------------------------------------------------------------

    @Test
    fun `a 200 confirms a Jellyboost server and remembers it for this server and user`() =
        runTest {
            val repository = repository()
            val identity = session.signIn()

            observe(repository)
            settle()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.JELLYBOOST, confirmed = true)
            repository.capabilities.value.isJellyboost shouldBe true
            store.values[identity.serverId to identity.userId] shouldBe ServerKind.JELLYBOOST
        }

    @Test
    fun `no answer and 5xx are transient - unknown, retried with growing backoff, never stored as stock`() =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            server.enqueueNetworkDown()
            server.enqueue(503)
            server.enqueue(500, """{"reason":"unreachable","message":"down"}""")

            observe(repository)
            settle()
            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.UNKNOWN, confirmed = false)
            server.requests shouldHaveSize 1

            advanceTimeBy(1_999.milliseconds)
            runCurrent()
            server.requests shouldHaveSize 1
            advanceTimeBy(1.milliseconds)
            runCurrent()
            server.requests shouldHaveSize 2

            advanceTimeBy(4.seconds)
            runCurrent()
            server.requests shouldHaveSize 3
            store.values.shouldBeEmpty()

            advanceTimeBy(8.seconds)
            runCurrent()
            server.requests shouldHaveSize 4
            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.JELLYBOOST, confirmed = true)
        }

    @Test
    fun `a transient failure keeps the value last confirmed for this account, unconfirmed, for offline use`() =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            store.values[identity.serverId to identity.userId] = ServerKind.JELLYBOOST
            server.enqueueNetworkDown()

            observe(repository)
            settle()

            repository.capabilities.value shouldBe
                ServerCapabilities(identity, ServerKind.JELLYBOOST, confirmed = false)
            repository.capabilities.value.isJellyboost shouldBe true
        }

    @Test
    fun `an auth refusal is inconclusive - not stock, not stored, not retried this session`() =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            server.enqueue(401)

            observe(repository)
            settle()
            advanceTimeBy(1.hours)
            runCurrent()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.UNKNOWN, confirmed = false)
            server.requests shouldHaveSize 1
            store.values.shouldBeEmpty()
        }

    @Test
    fun `a 200 that is not the fork's body does not make a Jellyboost server`() =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            server.enqueue(200, "<html>a proxy's landing page</html>")

            observe(repository)
            settle()
            advanceTimeBy(1.hours)
            runCurrent()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.UNKNOWN, confirmed = false)
            server.requests shouldHaveSize 1
            store.values.shouldBeEmpty()
        }

    @ParameterizedTest
    @ValueSource(strings = ["{}", """{"status":"ok"}"""])
    fun `a 200 with a JSON object that is not the fork's is inconclusive, not Jellyboost`(body: String) =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            server.languagesBody = body

            observe(repository)
            settle()
            advanceTimeBy(1.hours)
            runCurrent()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.UNKNOWN, confirmed = false)
            server.requests shouldHaveSize 1
            store.values.shouldBeEmpty()
        }

    @ParameterizedTest
    @ValueSource(ints = [408, 429, 502])
    fun `timeouts, rate limits and gateway errors are retried`(status: Int) =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            server.enqueue(status)

            observe(repository)
            settle()
            repository.capabilities.value.confirmed shouldBe false
            advanceTimeBy(2.seconds)
            runCurrent()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.JELLYBOOST, confirmed = true)
            server.requests shouldHaveSize 2
        }

    @ParameterizedTest
    @ValueSource(ints = [400, 403, 405])
    fun `other refusals are inconclusive and not retried`(status: Int) =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            server.enqueue(status)

            observe(repository)
            settle()
            advanceTimeBy(1.hours)
            runCurrent()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.UNKNOWN, confirmed = false)
            server.requests shouldHaveSize 1
            store.values.shouldBeEmpty()
        }

    @Test
    fun `the backoff doubles up to five minutes and stays there`() =
        runTest {
            val repository = repository()
            session.signIn()
            repeat(12) { server.enqueueNetworkDown() }

            observe(repository)
            settle()
            val sentAt = mutableListOf(currentTime)
            var seen = 1
            while (seen < 11) {
                advanceTimeBy(1.seconds)
                runCurrent()
                if (server.requests.size > seen) {
                    seen = server.requests.size
                    sentAt += currentTime
                }
            }

            sentAt.zipWithNext { a, b -> b - a } shouldBe
                listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L, 128_000L, 256_000L, 300_000L, 300_000L)
        }

    @Test
    fun `a returning subscriber reuses this session's inconclusive verdict without asking again`() =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            server.enqueue(401)

            val first = observe(repository)
            settle()
            first.cancel()
            advanceTimeBy(1.hours)
            runCurrent()
            repository.capabilities.value shouldBe ServerCapabilities.NoSession

            observe(repository)
            settle()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.UNKNOWN, confirmed = false)
            server.requests shouldHaveSize 1
        }

    @Test
    fun `a returning subscriber reuses this session's confirmed answer without asking again`() =
        runTest {
            val repository = repository()
            val identity = session.signIn()

            val first = observe(repository)
            settle()
            first.cancel()
            advanceTimeBy(1.hours)
            runCurrent()

            observe(repository)
            settle()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.JELLYBOOST, confirmed = true)
            server.requests shouldHaveSize 1
        }

    @Test
    fun `an address change during the probe is retried at the new address, not left unknown`() =
        runTest {
            val repository = repository()
            val identity = session.signIn()
            session.beforeAuth = {
                session.beforeAuth = {}
                session.provider.useAddress(TestSession.OTHER_ADDRESS, identity)
            }

            observe(repository)
            settle()
            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.UNKNOWN, confirmed = false)

            advanceTimeBy(2.seconds)
            runCurrent()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.JELLYBOOST, confirmed = true)
            server.requests
                .single()
                .url
                .toString() shouldBe
                "${TestSession.OTHER_ADDRESS}/Jellyboost/Languages/Users/${identity.userId}"
        }

    // ---- session scoping ---------------------------------------------------------------------

    @Test
    fun `a switch resets to the new account's own value before its probe answers`() =
        runTest {
            val repository = repository()
            val alex = session.signIn()

            repository.capabilities.test {
                awaitUntil { it.identity == alex && it.confirmed } shouldBe
                    ServerCapabilities(alex, ServerKind.JELLYBOOST, confirmed = true)

                server.enqueueNetworkDown()
                val sam = session.signIn(serverId = SERVER_B, userId = USER_SAM)
                awaitUntil { it.identity == sam } shouldBe
                    ServerCapabilities(sam, ServerKind.UNKNOWN, confirmed = false)

                server.enqueue(404)
                advanceTimeBy(2.seconds)
                runCurrent()
                awaitItem() shouldBe ServerCapabilities(sam, ServerKind.STOCK, confirmed = true)

                session.signOut()
                awaitItem() shouldBe ServerCapabilities.NoSession
            }
        }

    /** Skips what came before; the first item for which [predicate] holds is the one asserted on. */
    private suspend fun ReceiveTurbine<ServerCapabilities>.awaitUntil(
        predicate: (ServerCapabilities) -> Boolean,
    ): ServerCapabilities {
        while (true) {
            val item = awaitItem()
            if (predicate(item)) return item
        }
    }

    @Test
    fun `a new session of the same account probes again, starting from its remembered value`() =
        runTest {
            val repository = repository()
            observe(repository)
            session.signIn()
            settle()
            server.requests shouldHaveSize 1

            session.signIn(serverId = SERVER_B, userId = USER_SAM)
            settle()
            server.enqueueNetworkDown()
            val alexAgain = session.signIn()
            settle()

            server.requests shouldHaveSize 3
            repository.capabilities.value shouldBe
                ServerCapabilities(alexAgain, ServerKind.JELLYBOOST, confirmed = false)
        }

    @Test
    fun `the remembered value is per server and user - another account on the same server does not inherit it`() =
        runTest {
            val repository = repository()
            observe(repository)
            val alex = session.signIn()
            settle()

            server.enqueueNetworkDown()
            val sam = session.signIn(serverId = alex.serverId, userId = USER_SAM)
            settle()

            repository.capabilities.value shouldBe ServerCapabilities(sam, ServerKind.UNKNOWN, confirmed = false)
            store.values.keys shouldBe setOf(alex.serverId to alex.userId)
        }

    @Test
    fun `an answer that arrives after a switch is attributed to nobody`() =
        runTest {
            val repository = repository()
            observe(repository)
            val alex = session.signIn()
            server.beforeAnswer = {
                server.beforeAnswer = {}
                server.enqueue(200, server.languagesBody)
                server.enqueueNetworkDown()
                session.signIn(serverId = SERVER_B, userId = USER_SAM)
            }
            settle()

            store.values[alex.serverId to alex.userId] shouldBe null
            repository.capabilities.value.identity
                ?.userId shouldBe USER_SAM
            repository.capabilities.value.kind shouldBe ServerKind.UNKNOWN
        }

    @Test
    fun `nothing is probed while nobody observes, and the last session's value is dropped when they leave`() =
        runTest {
            val repository = repository()
            session.signIn()
            settle()
            server.requests.shouldBeEmpty()

            val observer = observe(repository)
            settle()
            repository.capabilities.value.isJellyboost shouldBe true

            observer.cancel()
            advanceTimeBy(5.seconds)
            runCurrent()
            repository.capabilities.value shouldBe ServerCapabilities.NoSession
        }
}
