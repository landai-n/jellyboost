package dev.jellyboost.app

import dev.jellyboost.core.common.Routes
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Links out of another server's download page stay inside that server's rows on this device. */
class ItemRouteTest {
    @Test
    fun `a video item clicked on another server's page opens that server's page`() {
        listOf(ItemType.MOVIE, ItemType.SERIES, ItemType.SEASON, ItemType.EPISODE).forEach { type ->
            itemRoute(item(type), OWNER) shouldBe Routes.ItemDetail("item-1", OWNER)
        }
    }

    @Test
    fun `nothing on another server's page leads to the signed-in server's music pages`() {
        listOf(ItemType.MUSIC_ALBUM, ItemType.MUSIC_ARTIST, ItemType.PLAYLIST, ItemType.AUDIO).forEach { type ->
            itemRoute(item(type).copy(albumId = "album-1"), OWNER).shouldBeNull()
        }
    }

    @Test
    fun `the signed-in server's items route as before`() {
        itemRoute(item(ItemType.MOVIE), null) shouldBe Routes.ItemDetail("item-1")
        itemRoute(item(ItemType.MUSIC_ALBUM), null) shouldBe Routes.AlbumDetail("item-1")
        itemRoute(item(ItemType.AUDIO).copy(albumId = "album-1"), null) shouldBe Routes.AlbumDetail("album-1")
        itemRoute(item(ItemType.AUDIO), null).shouldBeNull()
    }

    private fun item(type: ItemType) = JellyfinItem(id = "item-1", name = "Arrival", type = type)

    private companion object {
        const val OWNER = "11111111-1111-1111-1111-111111111111"
    }
}
