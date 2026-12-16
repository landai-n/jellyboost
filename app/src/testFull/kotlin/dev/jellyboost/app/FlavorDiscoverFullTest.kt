package dev.jellyboost.app

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class FlavorDiscoverFullTest {
    @Test
    fun `full has the Discover destination`() {
        FlavorDiscover.available shouldBe true
    }
}
