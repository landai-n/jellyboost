package dev.jellyboost.data.downloads.impl

import dev.jellyboost.core.database.entities.DownloadEntity
import java.util.UUID

/** The primary key of one `downloads` row. An item id alone names nothing: servers share them. */
internal data class DownloadRowId(
    val serverId: UUID,
    val itemId: UUID,
) {
    constructor(download: DownloadEntity) : this(download.serverId, download.itemId)
}
