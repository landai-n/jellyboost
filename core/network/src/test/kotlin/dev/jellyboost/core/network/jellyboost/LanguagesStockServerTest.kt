package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.capabilities.InMemoryCapabilityStore
import dev.jellyboost.core.network.capabilities.ServerCapabilities
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.capabilities.capabilitiesOver
import dev.jellyboost.core.network.capabilities.observe
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.hours

/**
 * Route area `Jellyboost/Languages` against an unmodified Jellyfin server, which answers its routes 404:
 * the surface is absent — a definite "stock", one request, no retry, no error state — not broken.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LanguagesStockServerTest {
    private val session = TestSession()
    private val stock = StockServerFake()

    @Test
    fun `the languages call on a stock server is a NotFound, never a network or server failure`() =
        runTest {
            val identity = session.signIn()

            val error =
                session
                    .api(stock)
                    .userLanguages(identity)
                    .shouldBeInstanceOf<AppResult.Failure>()
                    .error

            error.shouldBeInstanceOf<AppError.NotFound>().reason shouldBe null
            stock.requests
                .single()
                .url.encodedPath shouldBe "/Jellyboost/Languages/Users/${identity.userId}"
        }

    @Test
    fun `the capability probe settles on stock after one request and never asks again`() =
        runTest {
            val store = InMemoryCapabilityStore()
            val repository = capabilitiesOver(stock, session, store)
            val identity = session.signIn()

            observe(repository)
            runCurrent()
            advanceTimeBy(6.hours)
            runCurrent()

            repository.capabilities.value shouldBe ServerCapabilities(identity, ServerKind.STOCK, confirmed = true)
            repository.capabilities.value.isJellyboost shouldBe false
            stock.requests shouldHaveSize 1
            store.values[identity.serverId to identity.userId] shouldBe ServerKind.STOCK
        }
}
