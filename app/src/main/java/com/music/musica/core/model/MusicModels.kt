package com.music.musica.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

private val GOOGLE_THUMB_REGEX = Regex("""=w\d+-h\d+[^?&\s]*""")
private val GOOGLE_S_SIZE_REGEX = Regex("""=s\d+[^?&\s]*""")
private val YT_THUMB_NAME_REGEX = Regex("""/(default|mqdefault|hqdefault|sddefault|hq720|maxresdefault)\.([a-zA-Z0-9]+)""")
private val YT_UPGRADED_RENDITIONS = setOf("sddefault", "hq720", "maxresdefault")

@Immutable
@Serializable
data class ArtistRef(
    val name: String,
    val browseId: String? = null,
)

@Immutable
@Serializable
data class AlbumRef(
    val name: String,
    val browseId: String? = null,
)

@Immutable
@Serializable
data class Song(
    val videoId: String,
    val title: String,
    val artists: List<ArtistRef> = emptyList(),
    val album: AlbumRef? = null,
    val durationMs: Long = 0L,
    val thumbnailUrl: String? = null,
    val isExplicit: Boolean = false,
    val setVideoId: String? = null,
    val playlistId: String? = null,
) {
    val artistText: String
        get() = artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" }

    val primaryArtistId: String?
        get() = artists.firstOrNull { !it.browseId.isNullOrBlank() }?.browseId

    fun artworkAt(sizePx: Int = 544): String? = upsizeArtworkUrl(thumbnailUrl, sizePx)
}

fun upsizeArtworkUrl(url: String?, sizePx: Int = 544): String? {
    if (url.isNullOrBlank()) return null
    if (isYouTubeThumbnailHost(url)) {
        return upgradeYouTubeThumbnail(url, sizePx)
    }
    // Signed or query-authenticated Google thumbnails (e.g. ?sqp=..., -s-, or /image/mixart)
    // fail with HTTP 400/403 if their size suffix is rewritten.
    if (url.contains('?') || url.contains("-s-")) return url
    if (GOOGLE_THUMB_REGEX.containsMatchIn(url)) {
        return url.replace(GOOGLE_THUMB_REGEX, "=w$sizePx-h$sizePx-l90-rj")
    }
    if (GOOGLE_S_SIZE_REGEX.containsMatchIn(url)) {
        return url.replace(GOOGLE_S_SIZE_REGEX, "=s$sizePx-c-k-c0x00ffffff-no-rj")
    }
    return url
}

/**
 * Returns the next lower-resolution YouTube thumbnail rendition when an upgraded rendition
 * (e.g. `maxresdefault`) answers 404 for older or low-resolution uploads:
 * `maxresdefault` -> `sddefault` -> `hqdefault` -> `null`.
 */
fun nextYouTubeThumbnailFallback(url: String?): String? {
    if (url.isNullOrBlank() || !isYouTubeThumbnailHost(url)) return null
    val match = YT_THUMB_NAME_REGEX.find(url) ?: return null
    val next = when (match.groupValues[1]) {
        "maxresdefault", "hq720" -> "sddefault"
        "sddefault" -> "hqdefault"
        else -> return null
    }
    return withYouTubeRendition(url, match, next)
}

internal fun isYouTubeThumbnailHost(url: String): Boolean {
    val host = url.substringAfter("://", "")
        .ifEmpty { url.substringAfter("//", "") }
        .substringBefore('/')
        .substringBefore(':')
        .substringBefore('?')
        .lowercase()
    return host == "i.ytimg.com" || host.endsWith(".ytimg.com") ||
        host == "img.youtube.com" || host.endsWith(".youtube.com")
}

private fun upgradeYouTubeThumbnail(url: String, px: Int): String {
    val match = YT_THUMB_NAME_REGEX.find(url) ?: return url
    val current = match.groupValues[1]
    val target = when {
        px >= 480 -> "maxresdefault"
        px >= 240 -> "sddefault"
        current in YT_UPGRADED_RENDITIONS -> "hqdefault"
        else -> return url
    }
    // Even if rendition name matches (e.g. sddefault.jpg?sqp=...), strip the signed crop query
    // so YouTube serves the full uncropped rendition instead of a tiny 60/120px cropped square.
    return if (target == current && !url.contains('?')) url else withYouTubeRendition(url, match, target)
}

private fun withYouTubeRendition(url: String, match: MatchResult, rendition: String): String =
    (url.substring(0, match.range.first) + "/$rendition.${match.groupValues[2]}" + url.substring(match.range.last + 1))
        .substringBefore('?')

/**
 * Formats an artwork URL for portrait (`3:4`) or smart-cropped square artist portraits:
 * - Portrait CDN templates (`mzstatic.com/image/thumb/...`) adjust their trailing `{side}x{side}cc.jpg` segment.
 * - Google/YouTube unsigned banner thumbnails request `-p` smart subject cropping (`=w{w}-h{h}-p-l90-rj`)
 *   so artist faces stay centered instead of cropping an empty banner edge.
 */
fun smartCropArtworkUrl(url: String?, widthPx: Int, heightPx: Int = widthPx): String? {
    if (url.isNullOrBlank()) return null
    if (url.contains("mzstatic.com/image/thumb/")) {
        val side = maxOf(widthPx, heightPx)
        return url.substringBeforeLast('/') + "/${side}x${side}cc.jpg"
    }
    if (url.contains('?') || url.contains("-s-")) return url
    if (GOOGLE_THUMB_REGEX.containsMatchIn(url)) {
        return url.replace(GOOGLE_THUMB_REGEX, "=w$widthPx-h$heightPx-p-l90-rj")
    }
    return upsizeArtworkUrl(url, maxOf(widthPx, heightPx))
}

enum class BrowseType {
    ALBUM,
    ARTIST,
    PLAYLIST,
    MOOD,
}

@Immutable
sealed interface ShelfItem {
    val id: String
    val title: String
    val subtitle: String?
    val thumbnailUrl: String?

    @Immutable
    data class Track(val song: Song) : ShelfItem {
        override val id: String get() = song.videoId
        override val title: String get() = song.title
        override val subtitle: String get() = song.artistText
        override val thumbnailUrl: String? get() = song.thumbnailUrl
    }

    @Immutable
    data class Album(
        val browseId: String,
        override val title: String,
        override val subtitle: String? = null,
        override val thumbnailUrl: String? = null,
        val year: String? = null,
    ) : ShelfItem {
        override val id: String get() = browseId
    }

    @Immutable
    data class Artist(
        val browseId: String,
        override val title: String,
        override val subtitle: String? = null,
        override val thumbnailUrl: String? = null,
    ) : ShelfItem {
        override val id: String get() = browseId
    }

    @Immutable
    data class Playlist(
        val browseId: String,
        override val title: String,
        override val subtitle: String? = null,
        override val thumbnailUrl: String? = null,
        val params: String? = null,
        val accentColorArgb: Long? = null,
    ) : ShelfItem {
        override val id: String
            get() = if (params.isNullOrBlank()) browseId else "$browseId:$params"
    }
}

@Immutable
data class HomeShelf(
    val title: String,
    val subtitle: String? = null,
    val items: List<ShelfItem> = emptyList(),
    val browseId: String? = null,
    val params: String? = null,
)

@Immutable
data class BrowsePage(
    val shelves: List<HomeShelf>,
    val continuation: String? = null,
)

@Immutable
data class ExploreCategory(
    val title: String,
    val browseId: String,
    val params: String? = null,
    val stripeColorArgb: Long? = null,
    val thumbnailUrl: String? = null,
) {
    val key: String
        get() = if (params.isNullOrBlank()) browseId else "$browseId|$params"
}

@Immutable
data class ExploreFeed(
    val categories: List<ExploreCategory> = emptyList(),
)

@Immutable
data class MixEntry(
    val item: ShelfItem,
    val englishTitle: String = item.title,
)

@Immutable
data class MixMoodShelf(
    val key: String,
    val title: String,
    val items: List<ShelfItem>,
)

@Immutable
data class MixesFeed(
    val stations: List<ShelfItem> = emptyList(),
    val featured: List<ShelfItem> = emptyList(),
    val moodShelves: List<MixMoodShelf> = emptyList(),
    val isPersonalized: Boolean = false,
) {
    val isEmpty: Boolean
        get() = stations.isEmpty() && featured.isEmpty() && moodShelves.isEmpty()
}

@Immutable
data class DetailPage(
    val browseId: String,
    val type: BrowseType,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    val thumbnailUrl: String? = null,
    val artist: ArtistRef? = null,
    val tracks: List<Song> = emptyList(),
    val sections: List<HomeShelf> = emptyList(),
    val continuation: String? = null,
    val audioPlaylistId: String? = null,
    val monthlyListenerCount: String? = null,
    val subscriberCountText: String? = null,
    val radioTarget: WatchTarget? = null,
    val shuffleTarget: WatchTarget? = null,
    val isOwnedPlaylist: Boolean = false,
)

enum class SearchFilter(val innertubeParams: String?) {
    ALL(null),
    SONGS("EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"),
    ALBUMS("EgWKAQIYAWoKEAkQBRAKEAMQBA%3D%3D"),
    ARTISTS("EgWKAQIgAWoKEAkQBRAKEAMQBA%3D%3D"),
    PLAYLISTS("EgeKAQQoAEABagoQAxAEEAoQCRAF"),
}

@Immutable
data class SearchPage(
    val items: List<ShelfItem>,
    val continuation: String? = null,
)

enum class LikeStatus {
    LIKE,
    DISLIKE,
    INDIFFERENT,
}

@Immutable
@Serializable
data class AccountProfile(
    val name: String,
    val handle: String? = null,
    val email: String? = null,
    val avatarUrl: String? = null,
)

@Immutable
data class UserPlaylist(
    val playlistId: String,
    val title: String,
    val description: String = "",
    val thumbnailUrl: String? = null,
    val songCount: Int = 0,
    val isRemoteYtm: Boolean = false,
    val isPinned: Boolean = false,
)

enum class AudioQuality(val maxKbps: Int) {
    LOW(64),
    MEDIUM(128),
    HIGH(256),
    MAX(Int.MAX_VALUE),
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

enum class PlayerTheme {
    DEFAULT,
    LEGACY,
    SIMPLE,
}

enum class AppLanguage(val tag: String) {
    SYSTEM(""),
    ENGLISH("en"),
    INDONESIAN("id"),
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

/** Tier of an item in the playback queue, matching BitChord's three-tier model. */
@Serializable
enum class QueueTier {
    /** Explicitly queued by the user ("Play Next" / "Add to Queue"). */
    USER_QUEUE,
    /** Part of the active album, playlist, artist, or one-off playback context. */
    CONTEXT,
    /** Dynamically fetched AutoPlay recommendations appended at the queue tail. */
    AUTOPLAY,
}

enum class LyricsSourceId(
    val displayName: String,
    val supportsWordSync: Boolean = false,
) {
    LRC_RED("lrc.red", supportsWordSync = true),
    BINI_LYRICS("BiniLyrics", supportsWordSync = true),
    BETTER_LYRICS("BetterLyrics", supportsWordSync = true),
    BETTER_LYRICS_PORTATO("BetterLyrics Portato", supportsWordSync = true),
    LYRICS_PLUS("LyricsPlus", supportsWordSync = true),
    UNISON("Unison", supportsWordSync = true),
    YOUTUBE_CAPTIONS("YouTube Captions", supportsWordSync = false),
    YOUTUBE("YouTube Music", supportsWordSync = false),
    KUGOU("KuGou", supportsWordSync = false),
    LRCLIB("LRCLIB", supportsWordSync = false),
    MUSIXMATCH("Musixmatch", supportsWordSync = true),
    GENIUS("Genius", supportsWordSync = false);

    companion object {
        /**
         * Merges a user-saved provider order with the full declared registry so newly added
         * providers slot in near their natural priority neighbor instead of sinking to the bottom.
         */
        fun mergeOrder(saved: List<LyricsSourceId>): List<LyricsSourceId> {
            if (saved.isEmpty()) return entries.toList()
            val result = saved.distinct().toMutableList()
            val all = entries
            for (i in all.indices) {
                val candidate = all[i]
                if (candidate in result) continue
                // Find the closest declared predecessor already present and insert right after it,
                // or before the closest declared successor if none precede it.
                val predIdx = (i - 1 downTo 0).firstNotNullOfOrNull { p ->
                    result.indexOf(all[p]).takeIf { it >= 0 }
                }
                if (predIdx != null) {
                    result.add(predIdx + 1, candidate)
                } else {
                    val succIdx = ((i + 1) until all.size).firstNotNullOfOrNull { s ->
                        result.indexOf(all[s]).takeIf { it >= 0 }
                    }
                    if (succIdx != null) {
                        result.add(succIdx, candidate)
                    } else {
                        result.add(candidate)
                    }
                }
            }
            return result
        }
    }
}

enum class PlaybackSourceMode {
    STREAMING,
    CACHED,
    OFFLINE,
}

@Immutable
data class NerdStats(
    val videoId: String = "",
    val mimeType: String = "",
    val codecs: String = "",
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val channelCount: Int = 0,
    val loudnessDb: Double? = null,
    val sourceClient: String = "",
    val sourceMode: PlaybackSourceMode = PlaybackSourceMode.STREAMING,
    val bufferedMs: Long = 0L,
) {
    /**
     * True when the decoded stream reaches top-tier lossy quality (>= 256 kbps,
     * e.g. YouTube Music Premium 256 kbps AAC). Standard Opus (~128-160 kbps)
     * and lower streams stay false so the area beneath the scrubber remains clean.
     */
    val isHighQuality: Boolean
        get() = bitrateKbps >= HIGH_QUALITY_MIN_KBPS

    companion object {
        const val HIGH_QUALITY_MIN_KBPS = 256
    }
}

enum class DownloadState {
    NOT_DOWNLOADED,
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED,
}

enum class ReplayPeriod {
    THIS_MONTH,
    THIS_YEAR,
    ALL_TIME,
}

fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSeconds = ms / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
