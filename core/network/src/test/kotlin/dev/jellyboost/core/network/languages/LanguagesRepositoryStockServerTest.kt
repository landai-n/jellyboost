package dev.jellyboost.core.network.languages

import app.cash.turbine.test
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.jellyboost.StockServerFake
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.hours

/**
 * Route area `Jellyboost/Languages` behind the languages settings, against an unmodified Jellyfin server: the
 * repository reads [LanguagesState.Unknown] until the gate's single probe answers, then [LanguagesState.Absent]
 * for good — never available, never an error, never a load in progress — and no languages request of its own is
 * ever sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LanguagesRepositoryStockServerTest {
    private val stock = StockServerFake()
    private val rig = LanguagesRig(stock)

    @Test
    fun `on a stock server the languages settings stay absent and only the probe is sent`() =
        runTest {
            val repository = with(rig) { repository() }
            val identity = rig.session.signIn()

            repository.state.test {
                awaitItem() shouldBe LanguagesState.Unknown
                awaitItem() shouldBe LanguagesState.Absent
                runCurrent()
                advanceTimeBy(6.hours)
                runCurrent()
                expectNoEvents()
            }

            stock.requests.map { "${it.method} ${it.url.encodedPath}" } shouldContainExactly
                listOf("GET /Jellyboost/Languages/Users/${identity.userId}")
            coVerify(exactly = 0) { rig.itemDao.deleteBrowseCache(any(), any()) }
        }

    @Test
    fun `a stock server remembered from an earlier session is absent from the first frame`() =
        runTest {
            val repository = with(rig) { repository() }
            val identity = rig.session.signIn()
            rig.store.values[identity.serverId to identity.userId] = ServerKind.STOCK

            observe(repository)
            runCurrent()

            repository.state.value shouldBe LanguagesState.Absent
        }
}
