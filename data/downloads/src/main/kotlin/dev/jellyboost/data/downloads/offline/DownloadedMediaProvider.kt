package dev.jellyboost.data.downloads.offline

import dev.jellyboost.core.common.Ticks
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.identity
import dev.jellyboost.data.cache.ItemEntityMapper
import dev.jellyboost.data.downloads.engine.MatroskaSeekIndexRepair
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.TrickplayInfoDto
import timber.log.Timber
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Answers one question for the player: *is this item playable from this device right now, and out of
 * which files?*
 *
 * `null` is the normal answer for anything never downloaded, for a download that is not finished, and
 * for one whose media file has gone missing — all of which must fall back to streaming rather than
 * fail. The check is made against the filesystem and not only against Room: clearing the app's
 * external storage leaves the rows behind, and a `file://` URI pointing at nothing produces an
 * ExoPlayer source error seconds into an otherwise silent screen. Optional files are filtered the
 * same way, one by one.
 *
 * It is also the one gate every offline playback passes through, which is what lets
 * [MatroskaSeekIndexRepair] reach downloads that were already on the device when it shipped.
 *
 * Only the **active server's** download answers an id alone. The id the player asks about is an item of
 * the server the session is on, and another server's download of the same id is a different item —
 * possibly a different film — so it is never served in its place; signed out, nothing is. Another
 * server's download is served only when the caller names that server (a Downloads-tab row knows its
 * own), and comes back marked [DownloadedMedia.foreign].
 */
@Singleton
class DownloadedMediaProvider
    @Inject
    internal constructor(
        private val downloadDao: DownloadDao,
        private val itemDao: ItemDao,
        private val itemMapper: ItemEntityMapper,
        private val seekIndex: MatroskaSeekIndexRepair,
        private val sessionRepository: SessionRepository,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        /**
         * @param ownerServerId the server the download belongs to, when the caller knows it is not the
         *   active one — the Downloads tab's rows carry theirs. `null` asks for the active server's.
         * @return what is on disk for [itemId], or `null` when the item cannot be played locally.
         */
        suspend fun get(
            itemId: UUID,
            ownerServerId: UUID? = null,
        ): DownloadedMedia? =
            withContext(ioDispatcher) {
                val activeServerId =
                    sessionRepository.sessionState.value.identity
                        ?.serverId
                // Signed out, nothing is served — not even a download a row names explicitly.
                if (activeServerId == null) return@withContext null
                val serverId = ownerServerId ?: activeServerId
                val stored = downloadDao.getWithFiles(serverId, itemId)
                if (stored == null || stored.download.status != DownloadStatus.DOWNLOADED) {
                    return@withContext null
                }

                val mediaFile = stored.files.firstOrNull { it.type == DownloadFileType.MEDIA }?.takeIfOnDisk()
                if (mediaFile == null) {
                    Timber.w("Download %s is complete but its media file is missing from disk", itemId)
                    return@withContext null
                }

                // The blob is the only place the streams live; without it there are no track lists
                // and the item is better streamed than played as a single untitled track.
                val dto = itemDao.getItem(serverId, itemId)?.let(itemMapper::toDtoOrNull)
                val mediaSource = dto?.pickMediaSource(stored.download.mediaSourceId)
                val runTimeTicks = mediaSource?.runTimeTicks ?: dto?.runTimeTicks ?: 0L

                // Idempotent, and a no-op in two reads for anything that already has a seek index —
                // which after the first play of a given file is everything.
                seekIndex.ensureSeekable(File(mediaFile.path), Ticks.ticksToMillis(runTimeTicks))

                DownloadedMedia(
                    itemId = itemId,
                    mediaSourceId =
                        mediaSource?.id
                            ?: stored.download.mediaSourceId
                            ?: itemId.toString(),
                    mediaSource = mediaSource,
                    mediaUri = localFileUri(mediaFile.path),
                    runTimeTicks = runTimeTicks,
                    // Carried through because the cached blob describes the *source* file: at any
                    // transcoded step the bytes on disk hold one audio track and no embedded subtitles.
                    quality = stored.download.quality,
                    // …and which audio track that was. `null` on a row written before the column
                    // existed, which is what makes the resolver's legacy fallback a real code path.
                    bakedAudioStreamIndex = stored.download.bakedAudioStreamIndex,
                    subtitles = stored.files.toSubtitles(),
                    // No seek-repair call here (unlike the media file above): these are locally muxed
                    // by the post-fetch strip and land with a complete `moov`.
                    audio = stored.files.toAudio(),
                    fonts = stored.files.toFonts(),
                    trickplay = stored.files.toTrickplay(dto),
                    foreign = serverId != activeServerId,
                    title = dto?.name,
                )
            }

        /**
         * The media source the file on disk actually came from, matched dash-insensitively for the same
         * reason `PlaybackInfoResolver` does it: the id the download row stored came off a
         * `PlaybackInfo`-shaped response and may be dash-less, while the cached sources carry dashes.
         */
        private fun BaseItemDto.pickMediaSource(mediaSourceId: String?): MediaSourceInfo? {
            val sources = mediaSources.orEmpty()
            val wanted = mediaSourceId?.replace("-", "")
            return sources.firstOrNull { it.id?.replace("-", "") == wanted } ?: sources.firstOrNull()
        }

        private fun List<DownloadFileEntity>.toSubtitles(): List<DownloadedSubtitle> =
            filter { it.type == DownloadFileType.SUBTITLE }
                .mapNotNull { file ->
                    val index = file.streamIndex ?: return@mapNotNull null
                    val onDisk = file.takeIfOnDisk() ?: return@mapNotNull null
                    DownloadedSubtitle(streamIndex = index, uri = localFileUri(onDisk.path))
                }

        /**
         * The attached fonts on disk. Unsorted and unindexed on purpose: libass matches a style to a face
         * by the family names it reads out of the blob, so nothing here has to line up with a stream.
         */
        private fun List<DownloadFileEntity>.toFonts(): List<DownloadedFont> =
            filter { it.type == DownloadFileType.FONT }
                .mapNotNull { file ->
                    val onDisk = file.takeIfOnDisk() ?: return@mapNotNull null
                    DownloadedFont(name = file.fileName, path = onDisk.path)
                }

        /** Sorted ascending by stream index — the order [DownloadedMedia.audio] promises the player. */
        private fun List<DownloadFileEntity>.toAudio(): List<DownloadedAudio> =
            filter { it.type == DownloadFileType.AUDIO }
                .mapNotNull { file ->
                    val index = file.streamIndex ?: return@mapNotNull null
                    val onDisk = file.takeIfOnDisk() ?: return@mapNotNull null
                    DownloadedAudio(streamIndex = index, uri = localFileUri(onDisk.path))
                }.sortedBy { it.streamIndex }

        /**
         * The downloaded tile sheets, paired with the geometry that makes them addressable. The planner
         * only ever fetches one resolution, so the sheets on disk agree on their `tileWidth`; taking the
         * maximum guards the case where an older build left a second resolution behind, which would
         * interleave two grids into one nonsensical strip.
         */
        @Suppress(
            "ReturnCount",
        )
        private fun List<DownloadFileEntity>.toTrickplay(dto: BaseItemDto?): DownloadedTrickplay? {
            val tiles = filter { it.type == DownloadFileType.TRICKPLAY_TILE && it.tileWidth != null }
            val width = tiles.mapNotNull { it.tileWidth }.maxOrNull() ?: return null
            val info = dto?.trickplayInfo(width) ?: return null

            val uris =
                tiles
                    .filter { it.tileWidth == width }
                    .sortedBy { it.tileIndex ?: 0 }
                    .mapNotNull { file -> file.takeIfOnDisk()?.let { localFileUri(it.path) } }
            if (uris.isEmpty()) return null

            return DownloadedTrickplay(
                width = info.width,
                height = info.height,
                tileWidth = info.tileWidth,
                tileHeight = info.tileHeight,
                thumbnailCount = info.thumbnailCount,
                intervalMs = info.interval,
                tileUris = uris,
            )
        }

        /** The server's trickplay description for one thumbnail width, across every media source. */
        private fun BaseItemDto.trickplayInfo(width: Int): TrickplayInfoDto? =
            trickplay
                ?.values
                ?.flatMap { byWidth -> byWidth?.values.orEmpty() }
                ?.firstOrNull { it.width == width }

        /**
         * The stored artwork file that can stand in for [imageUrl] — a server `/Items/{id}/Images/{type}`
         * URL — or `null`. The item's own file wins (a track stores its album's cover as its primary), then
         * any download's file fetched from the same address (an album cover beside every track, a series
         * poster beside every episode). Answers for the active server only, and only with a file still on
         * disk; the tag and width may differ from the URL's, which is what a fallback is for.
         *
         * A stored-artwork reference — what another server's rows draw — names its own server and is
         * answered from that server's files, signed in or not.
         */
        suspend fun artworkFile(imageUrl: String): File? =
            withContext(ioDispatcher) {
                if (ItemEntityMapper.isStoredArtworkReference(imageUrl)) {
                    return@withContext itemMapper.storedArtworkFile(imageUrl)
                }
                val serverId =
                    sessionRepository.sessionState.value.identity
                        ?.serverId ?: return@withContext null
                val address = ArtworkAddress.parse(imageUrl) ?: return@withContext null
                downloadDao
                    .artworkFiles(
                        serverId = serverId,
                        ownerId = address.ownerId,
                        ownType = address.ownType,
                        types = address.types,
                        urlNeedle = address.needle,
                    ).filter { address.isOwn(it) || address.addresses(it.url) }
                    .sortedByDescending { address.isOwn(it) }
                    .firstNotNullOfOrNull { file -> file.takeIfOnDisk()?.let { File(it.path) } }
            }

        /** The row, but only when its bytes are both complete and still there. */
        private fun DownloadFileEntity.takeIfOnDisk(): DownloadFileEntity? =
            takeIf { it.status == DownloadStatus.DOWNLOADED && File(it.path).isFile }
    }

/** The parts of a server image URL that name which stored file could stand in for it. */
private class ArtworkAddress(
    val ownerId: UUID,
    val ownType: DownloadFileType,
    val types: List<DownloadFileType>,
    val needle: String,
) {
    fun isOwn(file: DownloadFileEntity): Boolean = file.itemId == ownerId && file.type == ownType

    /** [needle] must end at a path or query boundary, or `…/Images/Primary` would match `…/PrimaryX`. */
    fun addresses(url: String): Boolean {
        val at = url.indexOf(needle)
        if (at < 0) return false
        val next = url.getOrNull(at + needle.length)
        return next == null || next == '/' || next == '?'
    }

    companion object {
        private val IMAGE_PATH = Regex("""/Items/([0-9A-Fa-f-]{32,36})/Images/(Primary|Backdrop)(?=[/?]|$)""")

        fun parse(url: String): ArtworkAddress? {
            val match = IMAGE_PATH.find(url) ?: return null
            val (segment, kind) = match.destructured
            val ownerId = segment.toUuidOrNull() ?: return null
            val needle = "/Items/$segment/Images/$kind"
            return when (kind) {
                "Primary" ->
                    ArtworkAddress(
                        ownerId = ownerId,
                        ownType = DownloadFileType.IMAGE_PRIMARY,
                        types = listOf(DownloadFileType.IMAGE_PRIMARY, DownloadFileType.IMAGE_SERIES_PRIMARY),
                        needle = needle,
                    )
                else ->
                    ArtworkAddress(
                        ownerId = ownerId,
                        ownType = DownloadFileType.IMAGE_BACKDROP,
                        types = listOf(DownloadFileType.IMAGE_BACKDROP),
                        needle = needle,
                    )
            }
        }

        private val HEX_UUID = Regex("""(\p{XDigit}{8})(\p{XDigit}{4})(\p{XDigit}{4})(\p{XDigit}{4})(\p{XDigit}{12})""")

        /** Dashed or dash-less, as the SDK may spell it in a path. */
        private fun String.toUuidOrNull(): UUID? {
            val hex = replace("-", "")
            if (!HEX_UUID.matches(hex)) return null
            return UUID.fromString(HEX_UUID.replace(hex, "$1-$2-$3-$4-$5"))
        }
    }
}
