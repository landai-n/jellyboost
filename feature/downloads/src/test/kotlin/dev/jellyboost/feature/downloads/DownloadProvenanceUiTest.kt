package dev.jellyboost.feature.downloads

import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.data.downloads.model.DownloadItem
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.UUID

class DownloadProvenanceUiTest {
    // ---- group header subtitle -------------------------------------------------------------------

    @Test
    fun `a subtitle and a server are joined with the dot, the server last`() {
        groupSubtitle("Season 1", "From Lake house") shouldBe "Season 1 · From Lake house"
    }

    @Test
    fun `a group with no subtitle shows the server alone`() {
        groupSubtitle(null, "From Lake house") shouldBe "From Lake house"
    }

    @Test
    fun `an unnamed server adds nothing, and no subtitle at all stays null`() {
        groupSubtitle("Season 1", null) shouldBe "Season 1"
        groupSubtitle(null, null) shouldBe null
    }

    // ---- grouping across servers -----------------------------------------------------------------

    @Test
    fun `two servers' copies of one show are two groups even when they share the heading id`() {
        val shared = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val groups =
            listOf(
                episode("1", SERVER_A, foreign = false, groupId = shared),
                episode("1", SERVER_B, foreign = true, groupId = shared),
            ).toSections().single().groups

        groups.size shouldBe 2
        groups.map { it.key }.distinct().size shouldBe 2
    }

    @Test
    fun `two servers' copies of one headless-id show are two groups`() {
        val groups =
            listOf(
                episode("1", SERVER_A, foreign = false, groupId = null),
                episode("2", SERVER_B, foreign = true, groupId = null),
            ).toSections().single().groups

        groups.map { it.title } shouldContainExactly listOf("Westworld", "Westworld")
        groups.map { it.key }.distinct().size shouldBe 2
    }

    @Test
    fun `two servers' copies of one album are two groups`() {
        val groups =
            listOf(
                track("1", SERVER_A, foreign = false),
                track("2", SERVER_B, foreign = true),
            ).toSections().single().groups

        groups.size shouldBe 2
    }

    @Test
    fun `the signed-in server's group keys are unchanged`() {
        episode("1", SERVER_A, foreign = false, groupId = null).groupKey shouldBe "SERIES:Westworld"
    }

    @Test
    fun `a group carries the name of the server its rows came from`() {
        val groups =
            listOf(
                episode("1", SERVER_A, foreign = false, serverName = "Home"),
                episode("2", SERVER_B, foreign = true, serverName = "Lake house"),
            ).toSections().single().groups

        groups.map { it.serverName }.toSet() shouldBe setOf("Home", "Lake house")
    }

    // ---- delete dialog note ----------------------------------------------------------------------

    @Test
    fun `only another server's row gets a delete note`() {
        row(foreign = false, serverName = "Home").foreignDeleteNote shouldBe null
        row(foreign = true, serverName = "Lake house").foreignDeleteNote shouldBe ForeignDeleteNote.NAMED
        row(foreign = true, serverName = null).foreignDeleteNote shouldBe ForeignDeleteNote.UNNAMED
    }

    @Test
    fun `the note goes on its own line after the message`() {
        deleteDialogText("Message.", "Note.") shouldBe "Message.\nNote."
        deleteDialogText("Message.", null) shouldBe "Message."
    }

    // ---- held queue rows -------------------------------------------------------------------------

    @Test
    fun `a queued or running foreign row is held, a paused or failed one is not`() {
        row(DownloadStatus.QUEUED, foreign = true).isHeld shouldBe true
        row(DownloadStatus.DOWNLOADING, foreign = true).isHeld shouldBe true
        row(DownloadStatus.PAUSED, foreign = true).isHeld shouldBe false
        row(DownloadStatus.ERROR, foreign = true).isHeld shouldBe false
    }

    @Test
    fun `the signed-in server's rows are never held`() {
        row(DownloadStatus.QUEUED, foreign = false).isHeld shouldBe false
        row(DownloadStatus.DOWNLOADING, foreign = false).isHeld shouldBe false
    }

    private fun row(
        status: DownloadStatus = DownloadStatus.DOWNLOADED,
        foreign: Boolean,
        serverName: String? = null,
    ): DownloadItem =
        downloadItem(serverId = if (foreign) SERVER_B else SERVER_A, status = status)
            .copy(foreign = foreign, serverName = serverName)

    private fun episode(
        itemId: String,
        serverId: String,
        foreign: Boolean,
        groupId: UUID? = null,
        serverName: String? = null,
    ): DownloadItem =
        downloadItem(
            itemId = itemId,
            serverId = serverId,
            seriesName = "Westworld",
            status = DownloadStatus.DOWNLOADED,
            itemType = ItemType.EPISODE,
            groupId = groupId,
        ).copy(foreign = foreign, serverName = serverName)

    private fun track(
        itemId: String,
        serverId: String,
        foreign: Boolean,
    ): DownloadItem =
        downloadItem(
            itemId = itemId,
            serverId = serverId,
            albumName = "Rumours",
            status = DownloadStatus.DOWNLOADED,
            itemType = ItemType.AUDIO,
        ).copy(foreign = foreign)
}
