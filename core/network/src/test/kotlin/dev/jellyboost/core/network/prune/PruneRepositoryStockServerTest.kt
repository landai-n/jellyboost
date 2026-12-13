package dev.jellyboost.core.network.prune

import app.cash.turbine.test
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.jellyboost.StockServerFake
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.hours

/**
 * Route area `Jellyboost/Prune` (Leaving soon, Keep it, Keep forever) against an unmodified Jellyfin server: the
 * repository reads [LeavingState.Unknown] until the gate's single probe answers, then [LeavingState.Absent] for
 * good — never available, never an error — and no `/Jellyboost/Prune/` request is ever sent, whatever a screen
 * asks for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PruneRepositoryStockServerTest {
    private val stock = StockServerFake()
    private val rig = PruneRig(stock)

    @Test
    fun `on a stock server the leaving surfaces stay absent and only the probe is sent`() =
        runTest {
            val repository = with(rig) { repository() }
            val identity = rig.session.signIn()

            repository.leaving.test {
                awaitItem() shouldBe LeavingState.Unknown
                awaitItem() shouldBe LeavingState.Absent
                runCurrent()
                repository.refreshNotices()
                advanceTimeBy(6.hours)
                runCurrent()
                expectNoEvents()

                repository.keepForeverState(PRUNE_ITEM) shouldBe AppResult.Success(null)
                repository.keepForeverStates(listOf(PRUNE_ITEM)) shouldBe AppResult.Success(null)
                repository.keep(PRUNE_NOTICE).shouldBeInstanceOf<AppResult.Failure>()
                repository.undoKeep(PRUNE_NOTICE).shouldBeInstanceOf<AppResult.Failure>()
                repository.setKeepForever(PRUNE_ITEM, keep = true).shouldBeInstanceOf<AppResult.Failure>()
            }

            stock.requests.map { "${it.method} ${it.url.encodedPath}" } shouldContainExactly
                listOf("GET /Jellyboost/Languages/Users/${identity.userId}")
        }

    @Test
    fun `a stock server remembered from an earlier session is absent from the first frame`() =
        runTest {
            val repository = with(rig) { repository() }
            val identity = rig.session.signIn()
            rig.store.values[identity.serverId to identity.userId] = ServerKind.STOCK

            observe(repository)
            runCurrent()

            repository.leaving.value shouldBe LeavingState.Absent
        }

    private companion object {
        const val PRUNE_ITEM = "0000000000000000000000000000b001"
        const val PRUNE_NOTICE = "0000000000000000000000000000a001"
    }
}
