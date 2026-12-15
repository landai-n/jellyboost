package dev.jellyboost.core.ui.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MediaCardArtworkTest {
    @Test
    fun `a specified width is a fixed width, same as calling width directly`() {
        Modifier.cardWidth(120.dp) shouldBe Modifier.width(120.dp)
    }

    @Test
    fun `Unspecified fills the available width instead`() {
        Modifier.cardWidth(Dp.Unspecified) shouldBe Modifier.fillMaxWidth()
    }

    @Test
    fun `a fixed width is not mistaken for filling the width`() {
        (Modifier.cardWidth(120.dp) == Modifier.fillMaxWidth()) shouldBe false
    }

    private val episode =
        JellyfinItem(
            id = "e1",
            name = "Pilot",
            type = ItemType.EPISODE,
            stillImageUrl = "https://server/still",
            thumbImageUrl = "https://server/series-thumb",
            backdropImageUrl = "https://server/series-backdrop",
            primaryImageUrl = "https://server/still-or-poster",
        )

    @Test
    fun `an episode card draws its own still, not the series art every episode shares`() {
        CardShape.Thumb.imageUrl(episode) shouldBe "https://server/still"
    }

    @Test
    fun `an episode without a still of its own still gets a landscape image`() {
        CardShape.Thumb.imageUrl(episode.copy(stillImageUrl = null)) shouldBe "https://server/series-thumb"
    }

    @Test
    fun `a card that inherits episode art draws the series thumb`() {
        CardShape.InheritedThumb.imageUrl(episode) shouldBe "https://server/series-thumb"
    }
}
