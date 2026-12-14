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
    fun `nothing is vouched for before the first online edge, or while offline`() {
        stretch.covers(listOf(START.plusSeconds(1))) shouldBe false

        stretch.onConnectivity(online = true)
        stretch.onConnectivity(online = false)

        stretch.covers(listOf(START.plusSeconds(1))) shouldBe false
    }

    @Test
    fun `only stamps strictly after the stretch began are vouched for, every one of them`() {
        stretch.onConnectivity(online = true)

        stretch.covers(listOf(START.plusSeconds(1))) shouldBe true
        stretch.covers(listOf(START)) shouldBe false
        stretch.covers(listOf(START.plusSeconds(1), START.minusSeconds(1))) shouldBe false
        stretch.covers(listOf(START.plusSeconds(1), null)) shouldBe false
    }

    @Test
    fun `the first run claims the stretch, and a run for the same identity keeps it`() {
        stretch.onConnectivity(online = true)
        clock.now = START.plusSeconds(10)

        stretch.restartUnlessFor(IDENTITY_A)
        stretch.restartUnlessFor(IDENTITY_A)

        stretch.covers(listOf(START.plusSeconds(5))) shouldBe true
    }

    @Test
    fun `a run for another identity starts the stretch again`() {
        stretch.onConnectivity(online = true)
        stretch.restartUnlessFor(IDENTITY_A)
        clock.now = START.plusSeconds(10)

        stretch.restartUnlessFor(IDENTITY_B)
        stretch.restartUnlessFor(IDENTITY_A)

        stretch.covers(listOf(START.plusSeconds(5))) shouldBe false
        stretch.covers(listOf(START.plusSeconds(11))) shouldBe true
    }

    @Test
    fun `a transport failure starts the stretch again, and offline it stays none`() {
        stretch.onConnectivity(online = true)
        clock.now = START.plusSeconds(10)

        stretch.restart()

        stretch.covers(listOf(START.plusSeconds(5))) shouldBe false
        stretch.onConnectivity(online = false)
        stretch.restart()
        stretch.covers(listOf(START.plusSeconds(11))) shouldBe false
    }

    private companion object {
        val START: Instant = Instant.parse("2026-01-01T00:00:00Z")
    }
}
