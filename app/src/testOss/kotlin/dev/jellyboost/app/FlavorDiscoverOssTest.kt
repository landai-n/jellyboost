package dev.jellyboost.app

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class FlavorDiscoverOssTest {
    @Test
    fun `oss has the Discover destination`() {
        FlavorDiscover.available shouldBe true
    }

    @Test
    fun `the Discover tab follows Search, only when shown`() {
        visibleTabs(discoverShown = true) shouldBe
            listOf(
                TopLevelTab.HOME,
                TopLevelTab.LIBRARIES,
                TopLevelTab.SEARCH,
                TopLevelTab.DISCOVER,
                TopLevelTab.DOWNLOADS,
            )
        visibleTabs(discoverShown = false).contains(TopLevelTab.DISCOVER) shouldBe false
    }
}
