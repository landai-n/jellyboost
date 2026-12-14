package dev.jellyboost.player.cast

import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import timber.log.Timber

/**
 * Opens [item] on a receiver with [playWhenReady] set **first**. `RemoteCastPlayer.setMediaItems`
 * sends the load at once and takes the load's autoplay flag from the player's *current*
 * `playWhenReady` — which a receiver left paused by an earlier session has synced to `false`. Set
 * afterwards, the `play` could reach the receiver mid-load and be dropped, leaving it paused under a
 * masked `playWhenReady = true`. Setting it first on a receiver still holding old media briefly
 * resumes (or pauses) that media before the load replaces it; that blip is the price of a load that
 * carries the right flag.
 */
internal fun Player.openForCast(
    item: MediaItem,
    startPositionMs: Long,
    playWhenReady: Boolean,
) {
    this.playWhenReady = playWhenReady
    setMediaItem(item, startPositionMs.coerceAtLeast(0L))
    prepare()
}

/**
 * Loads [mapped] with its queue item's **autoplay set from [playWhenReady]**, so the item cannot
 * contradict the load it travels in, and opens it ([openForCast]). The spec actually sent is returned.
 * `CastPlayerHandle.prepare`'s whole load, kept free of Cast types so the flag's journey into the
 * `MediaItem` the converter reads can be pinned.
 *
 * The start is [snapped][HlsSegmentSnap.snapStartMs] for a transcode with a known segment grid
 * ([CastMediaSpec.hlsSegmentMs]) — both the load's position and the queue item's start time, so the
 * receiver cannot read one without the other. At most ~2 s earlier than asked; the reported position
 * then follows the receiver's own readings, so it stays where playback actually is.
 */
@UnstableApi
internal fun Player.loadOnReceiver(
    mapped: CastMediaSpec,
    startPositionMs: Long,
    playWhenReady: Boolean,
): CastMediaSpec {
    val startMs = HlsSegmentSnap.snapStartMs(startPositionMs, mapped.hlsSegmentMs)
    if (startMs != startPositionMs) {
        Timber.i("Cast start %d ms moved to %d ms, early in its HLS segment", startPositionMs, startMs)
    }
    val sent =
        mapped.copy(
            autoplay = playWhenReady,
            startPositionMs = HlsSegmentSnap.snapStartMs(mapped.startPositionMs, mapped.hlsSegmentMs),
        )
    openForCast(sent.toMediaItem(), startMs, playWhenReady)
    return sent
}

/** The spec [toMediaItem] packed, as `CastMediaItemConverter.toMediaQueueItem` (`play`) reads it back. */
internal fun MediaItem.castSpec(): CastMediaSpec? = localConfiguration?.tag as? CastMediaSpec

/** The tag is load-bearing: `CastMediaItemConverter.toMediaQueueItem` (`play`) reads the spec back off it. */
@UnstableApi
internal fun CastMediaSpec.toMediaItem(): MediaItem =
    MediaItem
        .Builder()
        .setMediaId(mediaId)
        .setUri(contentId.toUri())
        .setMimeType(contentType)
        .setTag(this)
        .build()
