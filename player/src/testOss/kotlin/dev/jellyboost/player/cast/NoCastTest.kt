package dev.jellyboost.player.cast

import androidx.media3.common.PlaybackException
import app.cash.turbine.test
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.session.PlayerEvent
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.Called
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** The `oss` build has no Cast stack: every seam binding reports casting unavailable, and stays so. */
class NoCastTest {
    @Test
    fun `availability is Unavailable from the start and initialising changes nothing`() {
        val availability = NoCastAvailability()

        availability.initialize(mockk(relaxed = true))

        availability.state.value shouldBe CastDeviceState.Unavailable
    }

    @Test
    fun `the session monitor never reports a session`() {
        val listener = mockk<CastSessionListener>()

        NoCastSessionMonitor().start(listener)

        verify { listener wasNot Called }
    }

    @Test
    fun `the receiver handle refuses a load as a player error`() =
        runTest {
            val handle = NoCastPlayerHandle()
            val spec = mockk<PlaybackMediaItemSpec>(relaxed = true)

            handle.events.test {
                handle.prepare(spec, startPositionMs = 0L, playWhenReady = true)

                val error = awaitItem().shouldBeInstanceOf<PlayerEvent.Error>()
                error.errorCode shouldBe PlaybackException.ERROR_CODE_REMOTE_ERROR
            }
            handle.snapshot().isValid shouldBe false
            handle.player shouldBe null
        }
}
