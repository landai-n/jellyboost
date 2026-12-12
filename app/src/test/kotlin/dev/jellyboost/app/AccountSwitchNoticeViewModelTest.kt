package dev.jellyboost.app

import app.cash.turbine.test
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionState
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.UUID

class AccountSwitchNoticeViewModelTest {
    @Test
    fun `each completed switch is one notice, and nothing is replayed to a late collector`() =
        runTest {
            val switched = MutableSharedFlow<SessionState.LoggedIn>(extraBufferCapacity = 1)
            val sessionRepository = mockk<SessionRepository> { every { this@mockk.switched } returns switched }
            val viewModel = AccountSwitchNoticeViewModel(sessionRepository)
            val landed =
                SessionState.LoggedIn(
                    serverId = UUID(0L, 1L),
                    userId = UUID(0L, 2L),
                    userName = "Mika",
                    serverName = "test-server",
                    serverVersion = null,
                    generation = 2,
                )
            switched.tryEmit(landed)

            viewModel.notices.test {
                expectNoEvents()
                switched.emit(landed)
                awaitItem() shouldBe landed
            }
        }
}
