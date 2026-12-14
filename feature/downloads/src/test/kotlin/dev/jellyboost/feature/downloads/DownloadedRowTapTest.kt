package dev.jellyboost.feature.downloads

import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** What tapping a finished row does: another server's film or episode opens its page, everything else plays. */
class DownloadedRowTapTest {
    @Test
    fun `another server's film and episode open their detail page`() {
        row(ItemType.MOVIE, foreign = true).opensDetails shouldBe true
        row(ItemType.EPISODE, foreign = true).opensDetails shouldBe true
    }

    @Test
    fun `another server's track still plays directly`() {
        row(ItemType.AUDIO, foreign = true).opensDetails shouldBe false
    }

    @Test
    fun `the signed-in server's rows still play directly`() {
        row(ItemType.MOVIE, foreign = false).opensDetails shouldBe false
        row(ItemType.EPISODE, foreign = false).opensDetails shouldBe false
        row(ItemType.AUDIO, foreign = false).opensDetails shouldBe false
    }

    @Test
    fun `another server's row whose cached item is gone plays, having no page to show`() {
        row(ItemType.MOVIE, foreign = true).copy(item = null).opensDetails shouldBe false
    }

    private fun row(
        type: ItemType,
        foreign: Boolean,
    ) = downloadItem(
        serverId = if (foreign) SERVER_B else SERVER_A,
        status = DownloadStatus.DOWNLOADED,
        itemType = type,
        item = JellyfinItem(id = "1", name = "Arrival", type = type),
    ).copy(foreign = foreign)
}
