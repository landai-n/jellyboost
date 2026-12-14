package dev.jellyboost.app

import androidx.navigation.NavGraphBuilder
import io.kotest.matchers.shouldBe
import io.mockk.confirmVerified
import io.mockk.mockk
import org.junit.jupiter.api.Test

/** `play` has no Discover: no destination in the graph, and the back stack never tries to clear one. */
class FlavorDiscoverPlayTest {
    @Test
    fun `play registers no Discover destination`() {
        val graph = mockk<NavGraphBuilder>(relaxed = true)

        with(FlavorDiscover) { graph.register(onOpenItem = {}) }

        confirmVerified(graph)
        FlavorDiscover.available shouldBe false
    }

    @Test
    fun `play's bars draw the four fixed tabs`() {
        visibleTabs(discoverShown = false) shouldBe
            listOf(TopLevelTab.HOME, TopLevelTab.LIBRARIES, TopLevelTab.SEARCH, TopLevelTab.DOWNLOADS)
    }
}
