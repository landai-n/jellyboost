package dev.jellyboost.core.database

import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.entities.DownloadEntity
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.core.database.entities.DownloadWithFiles
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/**
 * Room joins a download to its files on the item id alone, so a row read for one server arrives carrying
 * the files of every server that downloaded the same id. These pin the filter, and that each `DownloadDao`
 * read returning the pair goes through it.
 */
class DownloadWithFilesTest {
    private val ownFile = file(id = 1, serverId = SERVER_B)
    private val foreignFile = file(id = 2, serverId = SERVER_A)
    private val joined = DownloadWithFiles(download = download(SERVER_B), files = listOf(foreignFile, ownFile))

    @Test
    fun `files of another server's download of the same item are dropped`() {
        joined.ownFilesOnly().files shouldContainExactly listOf(ownFile)
    }

    @Test
    fun `a row with only its own files is returned as it is`() {
        val clean = DownloadWithFiles(download = download(SERVER_B), files = listOf(ownFile))

        clean.ownFilesOnly() shouldBeSameInstanceAs clean
    }

    @Test
    fun `every read that returns a download with its files filters them`() =
        runTest {
            val dao = mockk<DownloadDao>()
            every { dao.observeAllRows() } returns flowOf(listOf(joined))
            coEvery { dao.getWithFilesRow(SERVER_B, ITEM) } returns joined
            coEvery { dao.nextRunnableRow(SERVER_B) } returns joined
            every { dao.observeAll() } answers { callOriginal() }
            coEvery { dao.getWithFiles(SERVER_B, ITEM) } coAnswers { callOriginal() }
            coEvery { dao.nextRunnable(SERVER_B) } coAnswers { callOriginal() }

            dao
                .observeAll()
                .first()
                .single()
                .files shouldContainExactly listOf(ownFile)
            dao.getWithFiles(SERVER_B, ITEM)?.files shouldContainExactly listOf(ownFile)
            dao.nextRunnable(SERVER_B)?.files shouldContainExactly listOf(ownFile)
        }

    private fun download(serverId: UUID) =
        DownloadEntity(
            itemId = ITEM,
            serverId = serverId,
            userId = UUID(9, 9),
            status = DownloadStatus.QUEUED,
            directoryName = "directory",
            itemName = "name",
            createdAt = Instant.EPOCH,
            updatedAt = Instant.EPOCH,
        )

    private fun file(
        id: Long,
        serverId: UUID,
    ) = DownloadFileEntity(
        id = id,
        itemId = ITEM,
        serverId = serverId,
        type = DownloadFileType.MEDIA,
        fileName = "file",
        path = "path",
        url = "url",
    )

    private companion object {
        val ITEM: UUID = UUID(0, 1)
        val SERVER_A: UUID = UUID(1, 0)
        val SERVER_B: UUID = UUID(2, 0)
    }
}
