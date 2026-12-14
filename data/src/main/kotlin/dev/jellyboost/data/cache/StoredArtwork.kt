package dev.jellyboost.data.cache

import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.identity
import dev.jellyboost.data.mapper.ImageKind
import dev.jellyboost.data.mapper.ImageUrlFactory
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Which server the image URL factory addresses, and the artwork another server's downloads left on disk. */
internal interface ArtworkOrigin {
    fun isSignedIn(serverId: UUID): Boolean

    suspend fun storedFiles(serverId: UUID): List<DownloadFileEntity>

    /** For tests that never meet a second server. */
    object SignedInEverywhere : ArtworkOrigin {
        override fun isSignedIn(serverId: UUID): Boolean = true

        override suspend fun storedFiles(serverId: UUID): List<DownloadFileEntity> = emptyList()
    }
}

@Singleton
internal class SessionArtworkOrigin
    @Inject
    constructor(
        private val sessionRepository: SessionRepository,
        private val downloadDao: DownloadDao,
    ) : ArtworkOrigin {
        override fun isSignedIn(serverId: UUID): Boolean =
            sessionRepository.sessionState.value.identity
                ?.serverId == serverId

        override suspend fun storedFiles(serverId: UUID): List<DownloadFileEntity> =
            downloadDao.filesOfTypes(serverId, STORED_ARTWORK_TYPES, DownloadStatus.DOWNLOADED)
    }

internal val STORED_ARTWORK_TYPES =
    listOf(DownloadFileType.IMAGE_PRIMARY, DownloadFileType.IMAGE_SERIES_PRIMARY, DownloadFileType.IMAGE_BACKDROP)

/**
 * One server's stored artwork by the image each file stands for. An item's own file of the kind wins; otherwise
 * any file fetched from that image's address (an album cover stored beside each track, a series poster beside
 * each episode). An episode's series poster is never its own primary.
 */
internal class StoredArtworkIndex(
    files: List<DownloadFileEntity>,
) {
    private val own: Map<StoredImage, List<DownloadFileEntity>> =
        files
            .mapNotNull { file -> file.type.ownKind()?.let { StoredImage(file.itemId, it) to file } }
            .groupBy({ it.first }, { it.second })

    private val addressed: Map<StoredImage, List<DownloadFileEntity>> =
        files
            .mapNotNull { file ->
                StoredImage.parse(file.url)?.takeIf { file.type in it.kind.types }?.let { it to file }
            }.groupBy({ it.first }, { it.second })

    /**
     * Every file that can stand for [image], the item's own first. More than one when several downloads stored
     * the same image; a row can stay finished while its volume is unmounted, so callers try them in order.
     */
    fun candidatesFor(image: StoredImage): List<DownloadFileEntity> = own[image].orEmpty() + addressed[image].orEmpty()

    private fun DownloadFileType.ownKind(): ImageKind? =
        when (this) {
            DownloadFileType.IMAGE_PRIMARY -> ImageKind.PRIMARY
            DownloadFileType.IMAGE_BACKDROP -> ImageKind.BACKDROP
            else -> null
        }
}

/** An item's primary or backdrop image; thumbs and logos are never stored with a download. */
internal data class StoredImage(
    val itemId: UUID,
    val kind: ImageKind,
) {
    companion object {
        private val IMAGE_PATH = Regex("""/Items/([0-9A-Fa-f-]{32,36})/Images/(Primary|Backdrop)(?=[/?]|$)""")

        /** The image a server `/Items/{id}/Images/{type}` URL names, its id dashed or not. */
        fun parse(url: String): StoredImage? {
            val match = IMAGE_PATH.find(url) ?: return null
            val (segment, kind) = match.destructured
            val itemId = segment.toUuidOrNull() ?: return null
            return StoredImage(itemId, if (kind == "Primary") ImageKind.PRIMARY else ImageKind.BACKDROP)
        }
    }
}

private val ImageKind.types: List<DownloadFileType>
    get() =
        when (this) {
            ImageKind.PRIMARY -> listOf(DownloadFileType.IMAGE_PRIMARY, DownloadFileType.IMAGE_SERIES_PRIMARY)
            ImageKind.BACKDROP -> listOf(DownloadFileType.IMAGE_BACKDROP)
            ImageKind.THUMB, ImageKind.LOGO -> emptyList()
        }

/**
 * Another server's image URLs: a [StoredArtworkReference] where the index holds a file, `null` everywhere else,
 * so the mapper's own fallback chain (an episode's still, a season's series poster) picks what is on disk.
 */
internal class StoredArtworkUrls(
    private val serverId: UUID,
    private val index: StoredArtworkIndex,
) : ImageUrlFactory {
    override fun imageUrl(
        itemId: UUID,
        kind: ImageKind,
        tag: String?,
        maxWidth: Int?,
    ): String? {
        if (tag == null) return null
        val image = StoredImage(itemId, kind)
        if (index.candidatesFor(image).isEmpty()) return null
        return StoredArtworkReference.format(serverId, image, tag)
    }
}

/** No image at all: what a row of another server draws when nobody told the mapper which files it has. */
internal object NoImageUrls : ImageUrlFactory {
    override fun imageUrl(
        itemId: UUID,
        kind: ImageKind,
        tag: String?,
        maxWidth: Int?,
    ): String? = null
}

/**
 * `jellyboost-artwork://<server>/<item>/<Primary|Backdrop>?tag=<tag>`: names a stored file, never a request. The
 * tag keeps two versions of one image two different models.
 */
internal object StoredArtworkReference {
    const val SCHEME = "jellyboost-artwork"

    private val PATTERN =
        Regex("""^$SCHEME://([0-9a-fA-F-]{36})/([0-9a-fA-F-]{36})/(Primary|Backdrop)(?:\?.*)?$""")

    fun format(
        serverId: UUID,
        image: StoredImage,
        tag: String,
    ): String {
        val kind = if (image.kind == ImageKind.PRIMARY) "Primary" else "Backdrop"
        val safeTag = tag.filter { it.isLetterOrDigit() }
        return "$SCHEME://$serverId/${image.itemId}/$kind?tag=$safeTag"
    }

    fun isReference(url: String): Boolean = url.startsWith("$SCHEME://")

    fun parse(url: String): Pair<UUID, StoredImage>? {
        val (server, item, kind) = PATTERN.matchEntire(url)?.destructured ?: return null
        val serverId = server.toUuidOrNull()
        val itemId = item.toUuidOrNull()
        if (serverId == null || itemId == null) return null
        return serverId to StoredImage(itemId, if (kind == "Primary") ImageKind.PRIMARY else ImageKind.BACKDROP)
    }
}

private val HEX_UUID = Regex("""(\p{XDigit}{8})(\p{XDigit}{4})(\p{XDigit}{4})(\p{XDigit}{4})(\p{XDigit}{12})""")

private fun String.toUuidOrNull(): UUID? {
    val hex = replace("-", "")
    if (!HEX_UUID.matches(hex)) return null
    return UUID.fromString(HEX_UUID.replace(hex, "$1-$2-$3-$4-$5"))
}
