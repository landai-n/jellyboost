package dev.jellyboost.data.userdata

import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_A
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_B
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Instant

internal class OnlineStretchTest {
    private val clock = MutableClock(START)
    private val stretch = OnlineStretch(clock)

    @Test
    fun `nothing is vouched for before the first online session, offline, or signed out`() {
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(1))) shouldBe false

        stretch.onSession(online = false, identity = IDENTITY_A)
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(1))) shouldBe false

        stretch.onSession(online = true, identity = null)
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(1))) shouldBe false
    }

    @Test
    fun `only stamps strictly after the stretch began are vouched for, every one of them`() {
        stretch.onSession(online = true, identity = IDENTITY_A)

        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(1))) shouldBe true
        stretch.covers(IDENTITY_A, listOf(START)) shouldBe false
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(1), START.minusSeconds(1))) shouldBe false
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(1), null)) shouldBe false
    }

    @Test
    fun `a stretch vouches only for the identity that is the active session`() {
        stretch.onSession(online = true, identity = IDENTITY_A)

        stretch.covers(IDENTITY_B, listOf(START.plusSeconds(1))) shouldBe false
    }

    @Test
    fun `a session change starts the stretch again, so writes filed before it are never vouched for`() {
        stretch.onSession(online = true, identity = IDENTITY_A)
        clock.now = START.plusSeconds(10)

        stretch.onSession(online = true, identity = IDENTITY_B)

        stretch.covers(IDENTITY_B, listOf(START.plusSeconds(5))) shouldBe false
        stretch.covers(IDENTITY_B, listOf(START.plusSeconds(11))) shouldBe true
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(11))) shouldBe false
    }

    @Test
    fun `the same account signed in again is a new session`() {
        stretch.onSession(online = true, identity = IDENTITY_A)
        clock.now = START.plusSeconds(10)

        stretch.onSession(online = true, identity = IDENTITY_A.copy(generation = 1))

        stretch.covers(IDENTITY_A.copy(generation = 1), listOf(START.plusSeconds(5))) shouldBe false
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(11))) shouldBe false
    }

    @Test
    fun `a transport failure starts the stretch again, and offline it stays none`() {
        stretch.onSession(online = true, identity = IDENTITY_A)
        clock.now = START.plusSeconds(10)

        stretch.restart()

        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(5))) shouldBe false
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(11))) shouldBe true
        stretch.onSession(online = false, identity = IDENTITY_A)
        stretch.restart()
        stretch.covers(IDENTITY_A, listOf(START.plusSeconds(11))) shouldBe false
    }

    private companion object {
        val START: Instant = Instant.parse("2026-01-01T00:00:00Z")
    }
}
