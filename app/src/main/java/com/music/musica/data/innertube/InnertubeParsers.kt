package com.music.musica.data.innertube

import com.music.musica.core.model.AccountProfile
import com.music.musica.core.model.AlbumRef
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.BrowsePage
import com.music.musica.core.model.BrowseType
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.SearchPage
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.WatchTarget
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Defensive, null-safe parsers for YouTube Music WEB_REMIX and ANDROID_MUSIC InnerTube JSON payloads.
 */
object InnertubeParsers {

    private val DURATION_REGEX = Regex("""^\d{1,3}[:.]\d{2}([:.]\d{2})?$""")
    private val EPISODE_RUNTIME_PART_REGEX =
        Regex("""(\d+)\s*(hr|hrs|hour|hours|h|min|mins|minute|minutes|m|sec|secs|second|seconds|s)\b""", RegexOption.IGNORE_CASE)
    private val OWNED_PLAYLIST_ICON_TYPES = setOf("DELETE", "DELETE_PLAYLIST", "EDIT", "PENCIL", "EDIT_PLAYLIST")
    private val VIDEO_TYPE_BADGES = setOf("video", "videos", "music video", "music videos", "video musik")
    private val METADATA_BADGE_LABELS = setOf(
        "song", "video", "videos", "music video", "video musik",
        "lagu", "album", "single", "ep", "playlist", "podcast", "episode",
        "artist", "artis", "audiobook",
    )
    private val YEAR_REGEX = Regex("""^\d{4}$""")
    private val TALLY_REGEX = Regex("""^[\d.,]+\s*[kmbjtKMBJT]?\+?\s*(plays|views|kali diputar|diputar|ditonton|subscribers|monthly audience|listeners).*""", RegexOption.IGNORE_CASE)

    fun parseDurationMs(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val trimmed = text.trim()
        if (!DURATION_REGEX.matches(trimmed)) return 0L
        val parts = trimmed.split(':', '.').map { it.toLongOrNull() ?: return 0L }
        return when (parts.size) {
            2 -> if (parts[1] < 60L) (parts[0] * 60L + parts[1]) * 1000L else 0L
            3 -> if (parts[1] < 60L && parts[2] < 60L) {
                (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            } else {
                0L
            }
            else -> 0L
        }
    }

    internal fun parseEpisodeRuntimeMs(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val direct = parseDurationMs(text)
        if (direct > 0L) return direct
        var totalSeconds = 0L
        EPISODE_RUNTIME_PART_REGEX.findAll(text).forEach { match ->
            val value = match.groupValues[1].toLongOrNull() ?: return@forEach
            val unit = match.groupValues[2].lowercase()
            totalSeconds += when {
                unit.startsWith("h") -> value * 3_600L
                unit.startsWith("m") -> value * 60L
                else -> value
            }
        }
        return totalSeconds * 1_000L
    }

    fun parseBrowseHome(root: JsonObject): BrowsePage {
        val contContents = root.obj("continuationContents")
        val sectionList = findSectionList(root)
            ?: contContents?.obj("sectionListContinuation")
        if (sectionList != null) {
            val contentsArr = sectionList.arr("contents")
            val shelves = contentsArr
                ?.mapNotNull { parseShelf(it.asObj()) }
                ?.filter { it.items.isNotEmpty() }
                .orEmpty()

            val continuation = extractContinuation(sectionList)
                ?: extractInlineContinuation(contentsArr)
                ?: extractChildShelfContinuation(contentsArr)
            return BrowsePage(shelves = shelves, continuation = continuation)
        }

        val gridCont = contContents?.obj("gridContinuation")
        if (gridCont != null) {
            val itemsArr = gridCont.arr("items")
            val items = parseRendererItems(itemsArr)
            val title = gridCont.obj("header")?.obj("gridHeaderRenderer")?.obj("title")?.runsText().orEmpty()
            val continuation = extractContinuation(gridCont) ?: extractInlineContinuation(itemsArr)
            val shelves = if (items.isNotEmpty()) listOf(HomeShelf(title = title, items = items)) else emptyList()
            return BrowsePage(shelves = shelves, continuation = continuation)
        }

        val shelfCont = contContents?.obj("musicShelfContinuation")
            ?: contContents?.obj("musicPlaylistShelfContinuation")
        if (shelfCont != null) {
            val contentsArr = shelfCont.arr("contents")
            val items = parseRendererItems(contentsArr)
            val title = shelfCont.obj("title")?.runsText().orEmpty()
            val continuation = extractContinuation(shelfCont) ?: extractInlineContinuation(contentsArr)
            val shelves = if (items.isNotEmpty()) listOf(HomeShelf(title = title, items = items)) else emptyList()
            return BrowsePage(shelves = shelves, continuation = continuation)
        }

        val actions = root.arr("onResponseReceivedActions")
        if (actions != null) {
            val shelves = mutableListOf<HomeShelf>()
            val directItems = mutableListOf<ShelfItem>()
            var continuation: String? = null
            actions.forEach { action ->
                val contItems = action.asObj()
                    ?.obj("appendContinuationItemsAction")
                    ?.arr("continuationItems")
                    ?: return@forEach
                contItems.forEach { entry ->
                    val obj = entry.asObj() ?: return@forEach
                    val shelf = parseShelf(obj)
                    if (shelf != null) {
                        if (shelf.items.isNotEmpty()) shelves += shelf
                    } else {
                        parseSingleRendererItem(obj)?.let { directItems += it }
                    }
                }
                val inline = extractInlineContinuation(contItems)
                    ?: extractChildShelfContinuation(contItems)
                if (!inline.isNullOrBlank()) continuation = inline
            }
            if (directItems.isNotEmpty()) {
                shelves += HomeShelf(title = "", items = directItems)
            }
            return BrowsePage(shelves = shelves, continuation = continuation)
        }

        return BrowsePage(emptyList())
    }

    /**
     * Walks a browse response deeply to collect every musicTwoRowItemRenderer card
     * (used by FEmusic_mixed_for_you where YouTube nests cards across grids and shelves).
     */
    fun parseTwoRowItemsDeep(root: JsonObject): List<ShelfItem> {
        val found = mutableListOf<ShelfItem>()
        fun walk(el: JsonElement) {
            when (el) {
                is JsonObject -> {
                    el.obj("musicTwoRowItemRenderer")?.let { renderer ->
                        parseTwoRowItem(renderer)?.let { found += it }
                        return
                    }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return found.distinctBy { it.id }
    }

    fun parseDetailPage(browseId: String, root: JsonObject): DetailPage {
        val type = inferBrowseType(browseId)
        val twoCol = root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")

        val headerNode = root.obj("header")
            ?: twoCol?.arr("tabs")?.firstOrNull()?.asObj()
                ?.obj("tabRenderer")?.obj("content")?.obj("sectionListRenderer")
                ?.arr("contents")?.firstOrNull()?.asObj()

        val editableHeader = headerNode?.obj("musicEditablePlaylistDetailHeaderRenderer")
        val effectiveHeaderNode = editableHeader?.obj("header") ?: headerNode
        val editHeader = editableHeader?.obj("editHeader")?.obj("musicPlaylistEditHeaderRenderer")

        val headerRenderer = effectiveHeaderNode?.obj("musicResponsiveHeaderRenderer")
            ?: effectiveHeaderNode?.obj("musicDetailHeaderRenderer")
            ?: effectiveHeaderNode?.obj("musicImmersiveHeaderRenderer")
            ?: effectiveHeaderNode?.obj("musicVisualHeaderRenderer")
            ?: effectiveHeaderNode?.obj("musicHeaderRenderer")

        val title = headerRenderer?.obj("title")?.runsText()?.takeIf { it.isNotBlank() }
            ?: editHeader?.obj("title")?.runsText().orEmpty()
        val straplineRuns = headerRenderer?.obj("straplineTextOne")?.arr("runs")
        val straplineArtist = straplineRuns?.firstOrNull()?.asObj()?.let { run ->
            val artistName = run.str("text")?.trim()?.takeIf { it.isNotBlank() } ?: return@let null
            val artistId = run.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
            ArtistRef(name = artistName, browseId = artistId)
        }
        val subtitle = listOfNotNull(
            headerRenderer?.obj("subtitle")?.runsText()?.takeIf { it.isNotBlank() },
            headerRenderer?.obj("secondSubtitle")?.runsText()?.takeIf { it.isNotBlank() },
            headerRenderer?.obj("straplineTextOne")?.runsText()?.takeIf { it.isNotBlank() },
        ).joinToString(" • ").ifBlank { null }

        val description = headerRenderer?.obj("description")
            ?.obj("musicDescriptionShelfRenderer")?.obj("description")?.runsText()
            ?: headerRenderer?.obj("description")?.runsText()
            ?: editHeader?.obj("description")?.runsText()?.takeIf { it.isNotBlank() }

        val headerThumbnailUrl = extractBestThumbnail(headerRenderer?.obj("thumbnail"))
            ?: extractBestThumbnail(headerRenderer?.obj("foregroundThumbnail"))

        val secondarySectionList = twoCol?.obj("secondaryContents")?.obj("sectionListRenderer")
            ?: findSectionList(root)

        val secondaryContents = secondarySectionList?.arr("contents")
        val hasPlaylistShelf = secondaryContents?.any {
            it.asObj()?.obj("musicPlaylistShelfRenderer") != null
        } == true

        val tracks = mutableListOf<Song>()
        val sections = mutableListOf<HomeShelf>()
        var shelfContinuation: String? = null

        secondaryContents?.forEach { entry ->
            val obj = entry.asObj() ?: return@forEach
            val isPlaylistShelf = obj.obj("musicPlaylistShelfRenderer") != null
            val isMusicShelf = obj.obj("musicShelfRenderer") != null
            val shelfObj = obj.obj("musicPlaylistShelfRenderer")
                ?: obj.obj("musicShelfRenderer")
                ?: obj.obj("musicCarouselShelfRenderer")
                ?: obj.obj("gridRenderer")
                ?: return@forEach

            val shelfTitle = extractShelfTitle(shelfObj)
            val hasMultiRowEpisodes = shelfObj.arr("contents")?.any {
                it.asObj()?.obj("musicMultiRowListItemRenderer") != null
            } == true
            val isPrimaryTrackShelf = when (type) {
                BrowseType.PLAYLIST -> isPlaylistShelf ||
                    hasMultiRowEpisodes ||
                    (!hasPlaylistShelf && isMusicShelf && tracks.isEmpty() && shelfTitle.isBlank())
                BrowseType.ALBUM -> isPlaylistShelf || (isMusicShelf && (tracks.isEmpty() || shelfTitle.isBlank()))
                else -> false
            }

            if (shelfContinuation == null && (isPrimaryTrackShelf || (type != BrowseType.PLAYLIST && type != BrowseType.ALBUM))) {
                shelfContinuation = extractContinuation(shelfObj)
                    ?: extractInlineContinuation(shelfObj.arr("contents"))
            }

            val parsedItems = parseRendererItems(
                shelfObj.arr("contents") ?: shelfObj.arr("items"),
                fallbackCover = headerThumbnailUrl,
                fallbackAlbum = if (type == BrowseType.ALBUM && title.isNotBlank()) AlbumRef(title, browseId) else null,
                fallbackArtist = when (type) {
                    BrowseType.ARTIST -> if (title.isNotBlank()) ArtistRef(title, browseId) else null
                    BrowseType.ALBUM -> straplineArtist
                    else -> null
                },
                fallbackShow = if (type == BrowseType.PLAYLIST && title.isNotBlank()) ArtistRef(title, browseId) else null,
            )

            if (type == BrowseType.ALBUM || type == BrowseType.PLAYLIST) {
                if (isPrimaryTrackShelf) {
                    parsedItems.filterIsInstance<ShelfItem.Track>().forEach { tracks += it.song }
                }
                if (parsedItems.any { it !is ShelfItem.Track }) {
                    val resolvedTitle = shelfTitle.ifBlank { title }
                    if (resolvedTitle.isNotBlank() || tracks.isEmpty()) {
                        sections += HomeShelf(title = resolvedTitle, items = parsedItems)
                    }
                }
            } else {
                if (parsedItems.isNotEmpty()) {
                    if (tracks.isEmpty() && parsedItems.all { it is ShelfItem.Track }) {
                        tracks += parsedItems.filterIsInstance<ShelfItem.Track>().map { it.song }
                    }
                    val moreEndpoint = shelfObj.obj("bottomEndpoint")?.obj("browseEndpoint")
                        ?: shelfObj.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")
                            ?.obj("moreContentButton")?.obj("buttonRenderer")
                            ?.obj("navigationEndpoint")?.obj("browseEndpoint")
                    sections += HomeShelf(
                        title = shelfTitle.ifBlank { title },
                        items = parsedItems,
                        browseId = moreEndpoint?.str("browseId"),
                        params = moreEndpoint?.str("params"),
                    )
                }
            }
        }

        val thumbnailUrl = headerThumbnailUrl
            ?: if (type == BrowseType.PLAYLIST) tracks.firstOrNull()?.thumbnailUrl else null

        val continuation = shelfContinuation ?: if (!hasPlaylistShelf) {
            secondarySectionList?.let(::extractContinuation)
        } else {
            null
        }
        val audioPlaylistId = extractAudioPlaylistId(headerRenderer, root)
            ?: tracks.firstOrNull()?.playlistId?.takeIf { it.startsWith("OLAK5uy_") }
        val resolvedArtist = straplineArtist
            ?: if (type == BrowseType.ALBUM) {
                tracks.firstOrNull()?.artists?.firstOrNull { !it.browseId.isNullOrBlank() }
            } else {
                null
            }
        val immersiveHeader = effectiveHeaderNode?.obj("musicImmersiveHeaderRenderer")
        val monthlyListenerCount = immersiveHeader?.obj("monthlyListenerCount")?.runsText()
            ?.trim()?.takeIf { it.isNotBlank() }
        val subscriberCountText = extractArtistSubscriberCount(immersiveHeader)
        val radioTarget = extractHeaderWatchTarget(immersiveHeader, "startRadioButton")
        val shuffleTarget = extractHeaderWatchTarget(immersiveHeader, "playButton")
        return DetailPage(
            browseId = browseId,
            type = type,
            title = title,
            subtitle = subtitle,
            description = description,
            thumbnailUrl = thumbnailUrl,
            artist = resolvedArtist,
            tracks = tracks,
            sections = sections,
            continuation = continuation,
            audioPlaylistId = audioPlaylistId,
            monthlyListenerCount = monthlyListenerCount,
            subscriberCountText = subscriberCountText,
            radioTarget = radioTarget,
            shuffleTarget = shuffleTarget,
            isOwnedPlaylist = type == BrowseType.PLAYLIST &&
                (editableHeader != null || hasOwnedPlaylistHeaderMenu(headerRenderer)),
        )
    }

    private fun hasOwnedPlaylistHeaderMenu(headerRenderer: JsonObject?): Boolean {
        if (headerRenderer == null) return false
        fun walkHeader(el: JsonElement?): Boolean = when (el) {
            is JsonObject -> {
                if (el.obj("deletePlaylistEndpoint") != null ||
                    el.obj("playlistEditorEndpoint") != null ||
                    el.obj("editPlaylistEndpoint") != null
                ) {
                    true
                } else {
                    val iconType = el.obj("menuNavigationItemRenderer")?.obj("icon")?.str("iconType")
                        ?: el.obj("menuServiceItemRenderer")?.obj("icon")?.str("iconType")
                        ?: el.obj("buttonRenderer")?.obj("icon")?.str("iconType")
                    if (iconType != null && iconType in OWNED_PLAYLIST_ICON_TYPES) {
                        true
                    } else {
                        el.values.any { walkHeader(it) }
                    }
                }
            }
            is JsonArray -> el.any { walkHeader(it) }
            else -> false
        }
        return walkHeader(headerRenderer)
    }

    fun parseAddedSetVideoId(root: JsonObject): String? {
        val results = root.arr("playlistEditResults") ?: return null
        for (entry in results) {
            val setId = entry.asObj()
                ?.obj("playlistEditVideoAddedResultData")
                ?.str("setVideoId")
                ?.takeIf { it.isNotBlank() }
            if (setId != null) return setId
        }
        return null
    }

    /**
     * Parses playlist/detail continuation pages (>100 tracks), supporting both
     * `musicPlaylistShelfContinuation`, `musicShelfContinuation`, and `sectionListContinuation`.
     */
    fun parseDetailContinuation(
        browseId: String,
        root: JsonObject,
        fallbackCover: String? = null,
        fallbackAlbum: AlbumRef? = null,
        fallbackArtist: ArtistRef? = null,
    ): Pair<List<Song>, String?> {
        val contContents = root.obj("continuationContents")
        val shelf = contContents?.obj("musicPlaylistShelfContinuation")
            ?: contContents?.obj("musicShelfContinuation")
        if (shelf != null) {
            val songs = parseRendererItems(
                shelf.arr("contents"),
                fallbackCover = fallbackCover,
                fallbackAlbum = fallbackAlbum,
                fallbackArtist = fallbackArtist,
            )
                .filterIsInstance<ShelfItem.Track>()
                .map { it.song }
            val next = extractContinuation(shelf) ?: extractInlineContinuation(shelf.arr("contents"))
            return songs to next
        }

        val sectionCont = contContents?.obj("sectionListContinuation")
        if (sectionCont != null) {
            val songs = mutableListOf<Song>()
            var nextToken = extractContinuation(sectionCont)
            sectionCont.arr("contents")?.forEach { entry ->
                val obj = entry.asObj() ?: return@forEach
                val inner = obj.obj("musicPlaylistShelfRenderer")
                    ?: obj.obj("musicShelfRenderer")
                    ?: return@forEach
                songs += parseRendererItems(
                    inner.arr("contents"),
                    fallbackCover = fallbackCover,
                    fallbackAlbum = fallbackAlbum,
                    fallbackArtist = fallbackArtist,
                )
                    .filterIsInstance<ShelfItem.Track>()
                    .map { it.song }
                if (nextToken == null) {
                    nextToken = extractContinuation(inner) ?: extractInlineContinuation(inner.arr("contents"))
                }
            }
            return songs to nextToken
        }

        // Also handle onResponseReceivedActions appendContinuationItemsAction format
        val actions = root.arr("onResponseReceivedActions")
        if (actions != null) {
            val songs = mutableListOf<Song>()
            var nextToken: String? = null
            actions.forEach { action ->
                val items = action.asObj()
                    ?.obj("appendContinuationItemsAction")
                    ?.arr("continuationItems")
                    ?: return@forEach
                songs += parseRendererItems(
                    items,
                    fallbackCover = fallbackCover,
                    fallbackAlbum = fallbackAlbum,
                    fallbackArtist = fallbackArtist,
                )
                    .filterIsInstance<ShelfItem.Track>()
                    .map { it.song }
                val inline = extractInlineContinuation(items)
                if (!inline.isNullOrBlank()) nextToken = inline
            }
            return songs to nextToken
        }

        val fallback = parseDetailPage(browseId, root)
        return fallback.tracks to fallback.continuation
    }

    fun parsePlaybackTracking(root: JsonObject): PlaybackTrackingUrls? {
        val tracking = root.obj("playbackTracking") ?: return null
        val playbackUrl = tracking.obj("videostatsPlaybackUrl")?.str("baseUrl")
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val atrObj = tracking.obj("atrUrl")
        val atrUrl = atrObj?.str("baseUrl")?.takeIf { it.isNotBlank() }
        val atrDelaySec = atrObj?.str("elapsedMediaTimeSeconds")?.toLongOrNull()
            ?.coerceIn(2L, 30L)
            ?: 5L
        val watchtimeUrl = tracking.obj("videostatsWatchtimeUrl")?.str("baseUrl")
            ?.takeIf { it.isNotBlank() }
        return PlaybackTrackingUrls(
            playbackUrl = playbackUrl,
            atrUrl = atrUrl,
            watchtimeUrl = watchtimeUrl,
            atrAfterSeconds = atrDelaySec,
        )
    }

    fun parseSearchPage(root: JsonObject): SearchPage {
        val continuationShelf = root.obj("continuationContents")?.obj("musicShelfContinuation")
        if (continuationShelf != null) {
            val contContents = continuationShelf.arr("contents")
            return SearchPage(
                items = parseRendererItems(contContents),
                continuation = extractContinuation(continuationShelf) ?: extractInlineContinuation(contContents),
            )
        }

        val sectionList = root.obj("contents")?.obj("tabbedSearchResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")?.obj("sectionListRenderer")
            ?: findSectionList(root)
        if (sectionList == null) {
            val actions = root.arr("onResponseReceivedActions")
            if (actions != null) {
                val appendedItems = mutableListOf<ShelfItem>()
                var appendedCont: String? = null
                actions.forEach { action ->
                    val contItems = action.asObj()
                        ?.obj("appendContinuationItemsAction")
                        ?.arr("continuationItems")
                        ?: return@forEach
                    appendedItems += parseRendererItems(contItems)
                    val inline = extractInlineContinuation(contItems)
                    if (!inline.isNullOrBlank()) appendedCont = inline
                }
                return SearchPage(items = appendedItems, continuation = appendedCont)
            }
            return SearchPage(emptyList())
        }

        val items = mutableListOf<ShelfItem>()
        val videoFallbackItems = mutableListOf<ShelfItem>()
        var continuation: String? = null

        sectionList.arr("contents")?.forEach { elem ->
            val obj = elem.asObj() ?: return@forEach
            obj.obj("musicCardShelfRenderer")?.let { card ->
                val top = parseCardShelfTopResult(card)
                if (top != null) items += top
                val topArtist = (top as? ShelfItem.Artist)?.let {
                    ArtistRef(name = it.title, browseId = it.browseId)
                }
                val cardContents = card.arr("contents")
                cardContents?.forEach { entry ->
                    val renderer = entry.asObj()?.obj("musicResponsiveListItemRenderer") ?: return@forEach
                    val parsed = parseResponsiveListItem(
                        renderer = renderer,
                        fallbackCover = null,
                        fallbackAlbum = null,
                        fallbackArtist = topArtist,
                    ) ?: return@forEach
                    if (parsed is ShelfItem.Track && isVideoSuggestionRenderer(renderer)) {
                        videoFallbackItems += parsed
                    } else {
                        items += parsed
                    }
                }
            }
            obj.obj("musicShelfRenderer")?.let { shelf ->
                val shelfTitle = shelf.obj("title")?.runsText()?.trim().orEmpty()
                val shelfContents = shelf.arr("contents")
                val shelfAudioOrOther = mutableListOf<ShelfItem>()
                val shelfVideos = mutableListOf<ShelfItem>()
                var nonTrackCount = 0

                shelfContents?.forEach { entry ->
                    val entryObj = entry.asObj() ?: return@forEach
                    val responsive = entryObj.obj("musicResponsiveListItemRenderer")
                    if (responsive != null) {
                        val parsed = parseResponsiveListItem(responsive, null, null, null) ?: return@forEach
                        if (parsed is ShelfItem.Track && isVideoSuggestionRenderer(responsive)) {
                            shelfVideos += parsed
                        } else {
                            if (parsed !is ShelfItem.Track) nonTrackCount++
                            shelfAudioOrOther += parsed
                        }
                    } else {
                        parseSingleRendererItem(entryObj)?.let { parsed ->
                            if (parsed !is ShelfItem.Track) nonTrackCount++
                            shelfAudioOrOther += parsed
                        }
                    }
                }

                val isStructurallyVideoShelf = shelfVideos.isNotEmpty() &&
                    shelfAudioOrOther.isEmpty() &&
                    nonTrackCount == 0
                val isTitleVideoShelf = shelfTitle.lowercase() in VIDEO_TYPE_BADGES
                val isVideoShelf = isStructurallyVideoShelf || (isTitleVideoShelf && nonTrackCount == 0)

                if (isVideoShelf) {
                    videoFallbackItems += shelfVideos
                    videoFallbackItems += shelfAudioOrOther
                } else {
                    items += shelfAudioOrOther
                    videoFallbackItems += shelfVideos
                }

                if (continuation == null && !isVideoShelf) {
                    continuation = extractContinuation(shelf) ?: extractInlineContinuation(shelfContents)
                }
            }
        }

        val hasAudioTracks = items.any { it is ShelfItem.Track }
        val combined = if (hasAudioTracks) items else items + videoFallbackItems
        return SearchPage(items = combined.distinctBy { it.id + it::class.simpleName }, continuation = continuation)
    }

    data class SearchSuggestionBundle(
        val queries: List<String> = emptyList(),
        val entities: List<ShelfItem> = emptyList(),
    )

    fun parseSearchSuggestionBundle(root: JsonObject): SearchSuggestionBundle {
        val queries = mutableListOf<String>()
        val entities = mutableListOf<ShelfItem>()
        val seenIds = HashSet<String>()

        root.arr("contents")?.forEach { section ->
            section.asObj()?.obj("searchSuggestionsSectionRenderer")?.arr("contents")?.forEach { entry ->
                val obj = entry.asObj() ?: return@forEach
                val suggestionRenderer = obj.obj("searchSuggestionRenderer")
                val text = suggestionRenderer
                    ?.obj("navigationEndpoint")
                    ?.obj("searchEndpoint")
                    ?.str("query")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: suggestionRenderer
                        ?.obj("suggestion")
                        ?.runsText()
                        ?.trim()
                if (!text.isNullOrBlank()) {
                    queries += text
                    return@forEach
                }

                obj.obj("musicResponsiveListItemRenderer")?.let { renderer ->
                    if (isVideoSuggestionRenderer(renderer)) return@forEach
                    val parsed = parseResponsiveListItem(
                        renderer = renderer,
                        fallbackCover = null,
                        fallbackAlbum = null,
                        fallbackArtist = null,
                    )
                    if (parsed != null && seenIds.add(parsed.id + parsed::class.simpleName)) {
                        entities += parsed
                    }
                }
            }
        }
        return SearchSuggestionBundle(
            queries = queries.distinct(),
            entities = entities,
        )
    }

    private fun extractMusicVideoType(renderer: JsonObject): String? {
        fun fromWatchEndpoint(watch: JsonObject?): String? =
            watch?.obj("watchEndpointMusicSupportedConfigs")
                ?.obj("watchEndpointMusicConfig")
                ?.str("musicVideoType")
                ?.takeIf { it.isNotBlank() }

        fromWatchEndpoint(renderer.obj("navigationEndpoint")?.obj("watchEndpoint"))?.let { return it }
        fromWatchEndpoint(
            renderer.obj("overlay")?.obj("musicItemThumbnailOverlayRenderer")
                ?.obj("content")?.obj("musicPlayButtonRenderer")
                ?.obj("playNavigationEndpoint")?.obj("watchEndpoint"),
        )?.let { return it }
        val firstRun = renderer.arr("flexColumns")
            ?.firstOrNull()?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")?.arr("runs")
            ?.firstOrNull()?.asObj()
        return fromWatchEndpoint(firstRun?.obj("navigationEndpoint")?.obj("watchEndpoint"))
    }

    private fun isPodcastRenderer(renderer: JsonObject): Boolean {
        val navPageType = renderer.obj("navigationEndpoint")?.obj("browseEndpoint")
            ?.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType").orEmpty()
        if ("PODCAST" in navPageType) return true
        val flexColumns = renderer.arr("flexColumns") ?: return false
        return flexColumns.any { col ->
            col.asObj()?.obj("musicResponsiveListItemFlexColumnRenderer")
                ?.obj("text")?.arr("runs")?.any { run ->
                    val pageType = run.asObj()?.obj("navigationEndpoint")?.obj("browseEndpoint")
                        ?.obj("browseEndpointContextSupportedConfigs")
                        ?.obj("browseEndpointContextMusicConfig")?.str("pageType").orEmpty()
                    "PODCAST" in pageType
                } == true
        }
    }

    private fun isVideoSuggestionRenderer(renderer: JsonObject): Boolean {
        // Non-track entities (Artists / Albums / Playlists with browseEndpoint and no direct videoId) are never videos.
        val hasDirectVideoId = !renderer.obj("playlistItemData")?.str("videoId").isNullOrBlank() ||
            !renderer.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId").isNullOrBlank() ||
            !renderer.arr("flexColumns")?.firstOrNull()?.asObj()
                ?.obj("musicResponsiveListItemFlexColumnRenderer")
                ?.obj("text")?.arr("runs")?.firstOrNull()?.asObj()
                ?.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId").isNullOrBlank()
        val hasBrowseNav = renderer.obj("navigationEndpoint")?.obj("browseEndpoint") != null
        if (hasBrowseNav && !hasDirectVideoId) return false

        // 1. Authoritative structural signal from InnerTube musicVideoType (language-independent).
        when (extractMusicVideoType(renderer)) {
            "MUSIC_VIDEO_TYPE_ATV", "MUSIC_VIDEO_TYPE_PODCAST_EPISODE" -> return false
            "MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC" -> return true
        }

        // 2. Podcast episodes use widescreen stills but are audio content, not music videos.
        if (isPodcastRenderer(renderer)) return false

        // 3. Structural widescreen thumbnail aspect ratio (catalogue songs use 1:1 album art).
        val thumbs = renderer.obj("thumbnail")
            ?.obj("musicThumbnailRenderer")
            ?.obj("thumbnail")
            ?.arr("thumbnails")
        val hasWideThumb = thumbs?.any { el ->
            val t = el.asObj()
            val w = t?.str("width")?.toIntOrNull() ?: 0
            val h = t?.str("height")?.toIntOrNull() ?: 0
            w > 0 && h > 0 && w.toFloat() / h.toFloat() > 1.3f
        } == true
        if (hasWideThumb) return true

        // 4. Last-resort fallback for minimal synthetic payloads lacking musicVideoType & thumbnail dimensions.
        val subtitle = renderer.arr("flexColumns")
            ?.getOrNull(1)
            ?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")
            ?.runsText()
            ?.trim()
            .orEmpty()
        val firstSegment = subtitle.substringBefore("•").substringBefore("·").trim().lowercase()
        return firstSegment in VIDEO_TYPE_BADGES
    }

    /**
     * Collects songs from `FEmusic_history` in recency order, deduplicated by videoId.
     */
    fun parseHistorySongs(root: JsonObject): List<Song> {
        val found = LinkedHashMap<String, Song>()
        fun walk(el: JsonElement) {
            when (el) {
                is JsonObject -> {
                    el.obj("musicResponsiveListItemRenderer")?.let { renderer ->
                        val track = parseResponsiveListItem(
                            renderer = renderer,
                            fallbackCover = null,
                            fallbackAlbum = null,
                            fallbackArtist = null,
                        ) as? ShelfItem.Track
                        if (track != null) {
                            found.putIfAbsent(track.song.videoId, track.song)
                        }
                        return
                    }
                    el.obj("musicMultiRowListItemRenderer")?.let { renderer ->
                        val track = parseMultiRowListItem(
                            renderer = renderer,
                            fallbackCover = null,
                            fallbackAlbum = null,
                            fallbackArtist = null,
                            fallbackShow = null,
                        ) as? ShelfItem.Track
                        if (track != null) {
                            found.putIfAbsent(track.song.videoId, track.song)
                        }
                        return
                    }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return found.values.toList()
    }

    fun parseUpNext(root: JsonObject, preferAudio: Boolean = false): List<Song> {
        val tabs = root.obj("contents")
            ?.obj("singleColumnMusicWatchNextResultsRenderer")
            ?.obj("tabbedRenderer")
            ?.obj("watchNextTabbedResultsRenderer")
            ?.arr("tabs")
            ?: return emptyList()

        val songs = LinkedHashMap<String, Song>()
        tabs.forEach { tab ->
            val queueContents = tab.asObj()
                ?.obj("tabRenderer")?.obj("content")
                ?.obj("musicQueueRenderer")?.obj("content")
                ?.obj("playlistPanelRenderer")?.arr("contents")
                ?: return@forEach

            queueContents.forEach { item ->
                val obj = item.asObj() ?: return@forEach
                val renderer = obj.obj("playlistPanelVideoRenderer")
                    ?: obj.obj("playlistPanelVideoWrapperRenderer")?.let { wrapper ->
                        selectPanelVideoRenderer(wrapper, preferAudio = preferAudio)
                    }
                    ?: return@forEach

                val videoId = renderer.str("videoId") ?: return@forEach
                val title = renderer.obj("title")?.runsText().orEmpty()
                if (title.isBlank()) return@forEach

                val bylineRuns = renderer.obj("longBylineText")?.arr("runs")
                    ?: renderer.obj("shortBylineText")?.arr("runs")
                val (artists, album) = parseArtistAndAlbumFromRuns(bylineRuns)
                val durationMs = parseDurationMs(renderer.obj("lengthText")?.runsText())
                val thumb = extractBestThumbnail(renderer.obj("thumbnail"))
                val setVideoId = renderer.str("playlistSetVideoId")

                songs.putIfAbsent(
                    videoId,
                    Song(
                        videoId = videoId,
                        title = title,
                        artists = artists,
                        album = album,
                        durationMs = durationMs,
                        thumbnailUrl = thumb,
                        setVideoId = setVideoId,
                    ),
                )
            }
        }
        return songs.values.toList()
    }

    private fun selectPanelVideoRenderer(wrapper: JsonObject, preferAudio: Boolean): JsonObject? {
        val primary = wrapper.obj("primaryRenderer")?.obj("playlistPanelVideoRenderer")
        if (!preferAudio) return primary
        val candidates = buildList {
            if (primary != null) add(primary)
            wrapper.arr("counterpart")?.forEach { entry ->
                entry.asObj()?.obj("counterpartRenderer")?.obj("playlistPanelVideoRenderer")?.let(::add)
            }
        }
        return candidates.firstOrNull(::isAudioPanelRenderer) ?: primary
    }

    private fun isAudioPanelRenderer(renderer: JsonObject): Boolean {
        val musicVideoType = renderer.obj("navigationEndpoint")
            ?.obj("watchEndpoint")
            ?.obj("watchEndpointMusicSupportedConfigs")
            ?.obj("watchEndpointMusicConfig")
            ?.str("musicVideoType")
        if (musicVideoType == "MUSIC_VIDEO_TYPE_ATV") return true
        if (musicVideoType == "MUSIC_VIDEO_TYPE_OMV" || musicVideoType == "MUSIC_VIDEO_TYPE_UGC") return false
        val thumb = renderer.obj("thumbnail")?.arr("thumbnails")?.firstOrNull()?.asObj()
        val w = thumb?.str("width")?.toIntOrNull()
        val h = thumb?.str("height")?.toIntOrNull()
        return w != null && h != null && w == h
    }

    private fun extractArtistSubscriberCount(immersiveHeader: JsonObject?): String? {
        if (immersiveHeader == null) return null
        val button2 = immersiveHeader.obj("subscriptionButton2")?.obj("subscribeButtonRenderer")
        val button1 = immersiveHeader.obj("subscriptionButton")?.obj("subscribeButtonRenderer")
        return button2?.obj("subscriberCountWithSubscribeText")?.runsText()?.trim()?.takeIf { it.isNotBlank() }
            ?: button1?.obj("longSubscriberCountText")?.runsText()?.trim()?.takeIf { it.isNotBlank() }
            ?: button1?.obj("shortSubscriberCountText")?.runsText()?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractHeaderWatchTarget(immersiveHeader: JsonObject?, buttonKey: String): WatchTarget? {
        val endpoint = immersiveHeader?.obj(buttonKey)
            ?.obj("buttonRenderer")
            ?.obj("navigationEndpoint")
            ?.obj("watchEndpoint")
            ?: return null
        val playlistId = endpoint.str("playlistId")?.takeIf { it.isNotBlank() } ?: return null
        val decodedParams = endpoint.str("params")?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
        }
        return WatchTarget(
            playlistId = playlistId,
            videoId = endpoint.str("videoId")?.takeIf { it.isNotBlank() },
            params = decodedParams,
        )
    }

    fun parseLyricsBrowseId(nextRoot: JsonObject): String? {
        val tabs = nextRoot.obj("contents")
            ?.obj("singleColumnMusicWatchNextResultsRenderer")
            ?.obj("tabbedRenderer")
            ?.obj("watchNextTabbedResultsRenderer")
            ?.arr("tabs")
            ?: return null

        for (tab in tabs) {
            val endpoint = tab.asObj()?.obj("tabRenderer")?.obj("endpoint")?.obj("browseEndpoint") ?: continue
            val pageType = endpoint.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")
                ?.str("pageType")
            val browseId = endpoint.str("browseId")
            if (pageType == "MUSIC_PAGE_TYPE_TRACK_LYRICS" && !browseId.isNullOrBlank()) {
                return browseId
            }
        }
        return null
    }

    fun parsePlainLyrics(browseRoot: JsonObject): String? {
        val contents = findSectionList(browseRoot)?.arr("contents") ?: return null
        for (item in contents) {
            val desc = item.asObj()?.obj("musicDescriptionShelfRenderer")
                ?.obj("description")?.runsText()
            if (!desc.isNullOrBlank()) return desc
        }
        return null
    }

    data class TimedLyricCue(
        val startMs: Long,
        val endMs: Long?,
        val text: String,
    )

    fun parseTimedLyricsLines(browseRoot: JsonObject): List<TimedLyricCue> {
        val timedData = browseRoot.obj("contents")
            ?.obj("elementRenderer")
            ?.obj("newElement")
            ?.obj("type")
            ?.obj("componentType")
            ?.obj("model")
            ?.obj("timedLyricsModel")
            ?.obj("lyricsData")
            ?.arr("timedLyricsData")
            ?: return emptyList()

        return timedData.mapNotNull { entry ->
            val obj = entry.asObj() ?: return@mapNotNull null
            val line = obj.str("lyricLine")?.trim() ?: return@mapNotNull null
            val cue = obj.obj("cueRange") ?: return@mapNotNull null
            val startMs = cue.str("startTimeMilliseconds")?.toLongOrNull()
                ?: return@mapNotNull null
            val endMs = cue.str("endTimeMilliseconds")?.toLongOrNull()?.takeIf { it > startMs }
            TimedLyricCue(startMs = startMs, endMs = endMs, text = line)
        }
    }

    fun parseTranscriptCues(root: JsonObject): List<TimedLyricCue> {
        val out = mutableListOf<TimedLyricCue>()
        fun walk(el: JsonElement?) {
            when (el) {
                is JsonObject -> {
                    val cue = el.obj("transcriptCueRenderer") ?: el.obj("transcriptSegmentRenderer")
                    if (cue != null) {
                        val startMs = cue.str("startOffsetMs")?.toLongOrNull()
                            ?: cue.str("startMs")?.toLongOrNull()
                        val durMs = cue.str("durationMs")?.toLongOrNull()
                        val endMs = cue.str("endMs")?.toLongOrNull()
                            ?: if (startMs != null && durMs != null && durMs > 0L) startMs + durMs else null
                        val text = (cue.obj("cue")?.runsText()
                            ?: cue.obj("snippet")?.runsText()
                            ?: "")
                            .replace('\n', ' ')
                            .trim(' ', '\n', '♪')
                            .trim()
                        if (startMs != null && text.isNotEmpty()) {
                            out += TimedLyricCue(startMs = startMs, endMs = endMs, text = text)
                        }
                    }
                    for (value in el.values) walk(value)
                }
                is JsonArray -> {
                    for (item in el) walk(item)
                }
                else -> Unit
            }
        }
        walk(root)
        return out.sortedBy { it.startMs }
    }

    fun parseAccountProfile(root: JsonObject): AccountProfile? {
        val actions = root.arr("actions") ?: return null
        for (action in actions) {
            val header = action.asObj()
                ?.obj("openPopupAction")?.obj("popup")
                ?.obj("multiPageMenuRenderer")?.obj("header")
                ?.obj("activeAccountHeaderRenderer")
                ?: continue
            val name = header.obj("accountName")?.runsText()?.takeIf { it.isNotBlank() } ?: continue
            val handle = header.obj("channelHandle")?.runsText()?.takeIf { it.isNotBlank() }
            val email = header.obj("email")?.runsText()?.takeIf { it.isNotBlank() }
            val avatar = extractBestThumbnail(header.obj("accountPhoto"))
            return AccountProfile(name = name, handle = handle, email = email, avatarUrl = avatar)
        }
        return null
    }

    // ---- Internal helpers ----

    private fun findSectionList(root: JsonObject): JsonObject? {
        val tabs = root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")?.arr("tabs")
            ?: root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")?.arr("tabs")
            ?: return null
        val selected = tabs.firstOrNull {
            it.asObj()?.obj("tabRenderer")?.bool("selected") == true
        } ?: tabs.firstOrNull()
        return selected?.asObj()?.obj("tabRenderer")?.obj("content")?.obj("sectionListRenderer")
    }

    private fun parseShelf(wrapper: JsonObject?): HomeShelf? {
        if (wrapper == null) return null
        val carousel = wrapper.obj("musicCarouselShelfRenderer")
        if (carousel != null) {
            val header = carousel.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")
            val title = header?.obj("title")?.runsText().orEmpty()
            val subtitle = header?.obj("strapline")?.runsText()
            val moreEndpoint = header?.obj("moreContentButton")?.obj("buttonRenderer")
                ?.obj("navigationEndpoint")?.obj("browseEndpoint")
            val items = parseRendererItems(carousel.arr("contents"))
            return HomeShelf(
                title = title,
                subtitle = subtitle,
                items = items,
                browseId = moreEndpoint?.str("browseId"),
                params = moreEndpoint?.str("params"),
            )
        }

        val listShelf = wrapper.obj("musicShelfRenderer")
        if (listShelf != null) {
            val title = listShelf.obj("title")?.runsText().orEmpty()
            val items = parseRendererItems(listShelf.arr("contents"))
            return HomeShelf(title = title, items = items)
        }

        val grid = wrapper.obj("gridRenderer")
        if (grid != null) {
            val title = grid.obj("header")?.obj("gridHeaderRenderer")?.obj("title")?.runsText().orEmpty()
            val items = parseRendererItems(grid.arr("items"))
            return HomeShelf(title = title, items = items)
        }

        return null
    }

    private fun parseRendererItems(
        array: JsonArray?,
        fallbackCover: String? = null,
        fallbackAlbum: AlbumRef? = null,
        fallbackArtist: ArtistRef? = null,
        fallbackShow: ArtistRef? = null,
    ): List<ShelfItem> {
        if (array == null) return emptyList()
        return array.mapNotNull { elem ->
            val obj = elem.asObj() ?: return@mapNotNull null
            parseSingleRendererItem(obj, fallbackCover, fallbackAlbum, fallbackArtist, fallbackShow)
        }
    }

    private fun parseSingleRendererItem(
        obj: JsonObject,
        fallbackCover: String? = null,
        fallbackAlbum: AlbumRef? = null,
        fallbackArtist: ArtistRef? = null,
        fallbackShow: ArtistRef? = null,
    ): ShelfItem? {
        obj.obj("musicResponsiveListItemRenderer")?.let {
            return parseResponsiveListItem(it, fallbackCover, fallbackAlbum, fallbackArtist)
        }
        obj.obj("musicMultiRowListItemRenderer")?.let {
            return parseMultiRowListItem(it, fallbackCover, fallbackAlbum, fallbackArtist, fallbackShow)
        }
        obj.obj("musicTwoRowItemRenderer")?.let {
            return parseTwoRowItem(it)
        }
        obj.obj("musicNavigationButtonRenderer")?.let { btn ->
            val title = btn.obj("buttonText")?.runsText() ?: return null
            val browse = btn.obj("clickCommand")?.obj("browseEndpoint") ?: return null
            val id = browse.str("browseId") ?: return null
            val stripeColor = btn.obj("solid")?.str("leftStripeColor")?.toLongOrNull()
            return ShelfItem.Playlist(
                browseId = id,
                title = title,
                subtitle = null,
                params = browse.str("params"),
                accentColorArgb = stripeColor,
            )
        }
        return null
    }

    private fun parseMultiRowListItem(
        renderer: JsonObject,
        fallbackCover: String?,
        fallbackAlbum: AlbumRef?,
        fallbackArtist: ArtistRef?,
        fallbackShow: ArtistRef?,
    ): ShelfItem? {
        val videoId = renderer.obj("onTap")?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: renderer.obj("overlay")?.obj("musicItemThumbnailOverlayRenderer")
                ?.obj("content")?.obj("musicPlayButtonRenderer")
                ?.obj("playNavigationEndpoint")?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: renderer.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: return null

        val title = renderer.obj("title")?.runsText()?.trim().orEmpty()
        if (title.isBlank()) return null

        val thumb = extractBestThumbnail(renderer.obj("thumbnail")) ?: fallbackCover

        val secondTitleRuns = renderer.obj("secondTitle")?.arr("runs")
        val showFromSecondTitle = secondTitleRuns?.let { runs ->
            val name = runs.runsText().trim().takeIf { it.isNotBlank() } ?: return@let null
            val browseId = runs.firstNotNullOfOrNull { run ->
                run.asObj()?.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")?.takeIf { it.isNotBlank() }
            }
            ArtistRef(name = name, browseId = browseId)
        }
        val artists = listOfNotNull(showFromSecondTitle ?: fallbackArtist ?: fallbackShow)

        val progressDurationText = renderer.obj("playbackProgress")
            ?.obj("musicPlaybackProgressRenderer")
            ?.obj("durationText")
            ?.runsText()
        val subtitleDurationText = renderer.obj("subtitle")?.runsText()
        val durationMs = parseEpisodeRuntimeMs(progressDurationText).takeIf { it > 0L }
            ?: parseEpisodeRuntimeMs(subtitleDurationText)

        val isExplicit = listOfNotNull(renderer.arr("badges"), renderer.arr("subtitleBadges")).any { badges ->
            badges.any { badge ->
                badge.asObj()?.obj("musicInlineBadgeRenderer")?.obj("icon")?.str("iconType") == "MUSIC_EXPLICIT_BADGE"
            }
        }

        return ShelfItem.Track(
            Song(
                videoId = videoId,
                title = title,
                artists = artists,
                album = fallbackAlbum,
                durationMs = durationMs,
                thumbnailUrl = thumb,
                isExplicit = isExplicit,
            ),
        )
    }

    private fun parseResponsiveListItem(
        renderer: JsonObject,
        fallbackCover: String?,
        fallbackAlbum: AlbumRef?,
        fallbackArtist: ArtistRef?,
    ): ShelfItem? {
        val flexColumns = renderer.arr("flexColumns").orEmpty()
        val firstRuns = flexColumns.getOrNull(0)?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")?.arr("runs")
        val secondRuns = flexColumns.getOrNull(1)?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")?.arr("runs")

        val title = firstRuns?.runsText().orEmpty().trim()
        if (title.isBlank()) return null

        val thumb = extractBestThumbnail(renderer.obj("thumbnail")) ?: fallbackCover

        val directVideoId = renderer.obj("playlistItemData")?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: renderer.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: firstRuns?.firstOrNull()?.asObj()?.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() }

        val navEndpoint = renderer.obj("navigationEndpoint")?.obj("browseEndpoint")
        val overlayVideoId = if (directVideoId == null && navEndpoint == null) {
            renderer.obj("overlay")?.obj("musicItemThumbnailOverlayRenderer")
                ?.obj("content")?.obj("musicPlayButtonRenderer")
                ?.obj("playNavigationEndpoint")?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val videoId = directVideoId ?: overlayVideoId

        if (!videoId.isNullOrBlank()) {
            val (parsedArtists, parsedAlbum) = parseArtistAndAlbumFromRuns(secondRuns)
            val artists = parsedArtists.ifEmpty { listOfNotNull(fallbackArtist) }
            val albumFromExtraColumns = (2 until flexColumns.size).firstNotNullOfOrNull { idx ->
                val runs = flexColumns[idx].asObj()
                    ?.obj("musicResponsiveListItemFlexColumnRenderer")
                    ?.obj("text")?.arr("runs")
                parseAlbumFromRuns(runs)
            }
            val album = parsedAlbum ?: albumFromExtraColumns ?: fallbackAlbum

            val durationFromFixed = renderer.arr("fixedColumns")?.firstNotNullOfOrNull { col ->
                val text = col.asObj()?.obj("musicResponsiveListItemFixedColumnRenderer")?.obj("text")?.runsText()
                parseDurationMs(text).takeIf { it > 0L }
            }
            val durationFromFlex = secondRuns?.asReversed()?.firstNotNullOfOrNull { run ->
                parseDurationMs(run.asObj()?.str("text")).takeIf { it > 0L }
            }
            val durationMs = durationFromFixed ?: durationFromFlex ?: 0L

            val isExplicit = renderer.arr("badges")?.any { badge ->
                badge.asObj()?.obj("musicInlineBadgeRenderer")?.obj("icon")?.str("iconType") == "MUSIC_EXPLICIT_BADGE"
            } == true

            val setVideoId = renderer.obj("playlistItemData")?.str("playlistSetVideoId")

            return ShelfItem.Track(
                Song(
                    videoId = videoId,
                    title = title,
                    artists = artists,
                    album = album,
                    durationMs = durationMs,
                    thumbnailUrl = thumb,
                    isExplicit = isExplicit,
                    setVideoId = setVideoId,
                ),
            )
        }

        val browseEndpoint = navEndpoint ?: return null
        val browseId = browseEndpoint.str("browseId") ?: return null
        val pageType = browseEndpoint.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
        val subtitle = secondRuns?.runsText()?.takeIf { it.isNotBlank() }

        return toBrowseShelfItem(browseId, pageType, title, subtitle, thumb)
    }

    private fun parseTwoRowItem(renderer: JsonObject): ShelfItem? {
        val title = renderer.obj("title")?.runsText()?.trim().orEmpty()
        if (title.isBlank()) return null
        val subtitleRuns = renderer.obj("subtitle")?.arr("runs")
        val subtitle = subtitleRuns?.runsText()?.takeIf { it.isNotBlank() }
        val thumb = extractBestThumbnail(renderer.obj("thumbnailRenderer"))

        val directNav = renderer.obj("navigationEndpoint")
        val overlayPlayNav = renderer.obj("thumbnailOverlay")
            ?.obj("musicItemThumbnailOverlayRenderer")
            ?.obj("content")
            ?.obj("musicPlayButtonRenderer")
            ?.obj("playNavigationEndpoint")

        val directWatch = directNav?.obj("watchEndpoint")
        // Check navigationEndpoint.browseEndpoint (non-MPED) BEFORE thumbnailOverlay.watchEndpoint
        // so Album, Playlist, and Artist cards with hover-play overlays are never hijacked as single Tracks.
        val browse = directNav?.obj("browseEndpoint")
            ?: if (directWatch == null) overlayPlayNav?.obj("browseEndpoint") else null
        val rawBrowseId = browse?.str("browseId")?.takeIf { it.isNotBlank() }
        val mpedVideoId = rawBrowseId?.takeIf { it.startsWith("MPED") }?.removePrefix("MPED")?.takeIf { it.isNotBlank() }

        if (browse != null && rawBrowseId != null && mpedVideoId == null) {
            val pageType = browse.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            return toBrowseShelfItem(rawBrowseId, pageType, title, subtitle, thumb, browse.str("params"))
        }

        val overlayWatch = overlayPlayNav?.obj("watchEndpoint")
        val watchEndpoint = directWatch ?: overlayWatch
        val watchVideoId = directWatch?.str("videoId")?.takeIf { it.isNotBlank() }
            ?: mpedVideoId
            ?: overlayWatch?.str("videoId")?.takeIf { it.isNotBlank() }
        if (!watchVideoId.isNullOrBlank()) {
            val (artists, album) = parseArtistAndAlbumFromRuns(subtitleRuns)
            return ShelfItem.Track(
                Song(
                    videoId = watchVideoId,
                    title = title,
                    artists = artists,
                    album = album,
                    thumbnailUrl = thumb,
                    playlistId = watchEndpoint?.str("playlistId"),
                ),
            )
        }

        // Mixes, Supermix, and Radio cards may carry watchPlaylistEndpoint or playlist-only watchEndpoint
        val watchPlaylistId = directNav?.obj("watchPlaylistEndpoint")?.str("playlistId")
            ?: overlayPlayNav?.obj("watchPlaylistEndpoint")?.str("playlistId")
            ?: watchEndpoint?.str("playlistId")
            ?: return null
        val normalizedId = if (watchPlaylistId.startsWith("VL") || watchPlaylistId.startsWith("RD") || watchPlaylistId.startsWith("OLAK5uy_")) {
            watchPlaylistId
        } else {
            "VL$watchPlaylistId"
        }
        return ShelfItem.Playlist(browseId = normalizedId, title = title, subtitle = subtitle, thumbnailUrl = thumb)
    }

    private fun parseCardShelfTopResult(card: JsonObject): ShelfItem? {
        val title = card.obj("title")?.runsText()?.trim().orEmpty()
        if (title.isBlank()) return null
        val subtitleRuns = card.obj("subtitle")?.arr("runs")
        val subtitle = subtitleRuns?.runsText()?.takeIf { it.isNotBlank() }
        val thumb = extractBestThumbnail(card.obj("thumbnail"))
        val nav = card.obj("onTap") ?: card.obj("title")?.arr("runs")?.firstOrNull()?.asObj()?.obj("navigationEndpoint")

        val videoId = nav?.obj("watchEndpoint")?.str("videoId")
        if (!videoId.isNullOrBlank()) {
            val (artists, album) = parseArtistAndAlbumFromRuns(subtitleRuns)
            return ShelfItem.Track(Song(videoId = videoId, title = title, artists = artists, album = album, thumbnailUrl = thumb))
        }
        val browse = nav?.obj("browseEndpoint")
        if (browse != null) {
            val browseId = browse.str("browseId") ?: return null
            val pageType = browse.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            return toBrowseShelfItem(browseId, pageType, title, subtitle, thumb, browse.str("params"))
        }
        val watchPlaylistId = nav?.obj("watchPlaylistEndpoint")?.str("playlistId") ?: return null
        val normalizedId = if (watchPlaylistId.startsWith("VL") || watchPlaylistId.startsWith("RD") || watchPlaylistId.startsWith("OLAK5uy_")) {
            watchPlaylistId
        } else {
            "VL$watchPlaylistId"
        }
        return ShelfItem.Playlist(browseId = normalizedId, title = title, subtitle = subtitle, thumbnailUrl = thumb)
    }

    private fun toBrowseShelfItem(
        browseId: String,
        pageType: String?,
        title: String,
        subtitle: String?,
        thumbnailUrl: String?,
        params: String? = null,
    ): ShelfItem = when {
        pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPREb_") ->
            ShelfItem.Album(browseId = browseId, title = title, subtitle = subtitle, thumbnailUrl = thumbnailUrl)
        pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC") ->
            ShelfItem.Artist(browseId = browseId, title = title, subtitle = subtitle, thumbnailUrl = thumbnailUrl)
        else ->
            ShelfItem.Playlist(browseId = browseId, title = title, subtitle = subtitle, thumbnailUrl = thumbnailUrl, params = params)
    }

    private fun inferBrowseType(browseId: String): BrowseType = when {
        browseId.startsWith("MPREb_") || browseId.startsWith("OLAK5uy_") -> BrowseType.ALBUM
        browseId.startsWith("UC") || browseId.startsWith("FEmusic_library_corpus_track_artists") -> BrowseType.ARTIST
        browseId.startsWith("MPAD") || (browseId.startsWith("FEmusic_") && !browseId.startsWith("FEmusic_liked_videos")) -> BrowseType.MOOD
        else -> BrowseType.PLAYLIST
    }

    private data class ParsedRunToken(
        val text: String,
        val browseId: String?,
        val pageType: String?,
    )

    private fun parseArtistAndAlbumFromRuns(runs: JsonArray?): Pair<List<ArtistRef>, AlbumRef?> {
        if (runs == null) return emptyList<ArtistRef>() to null

        var album: AlbumRef? = null
        var podcastShow: ArtistRef? = null
        val segments = mutableListOf<MutableList<ParsedRunToken>>(mutableListOf())

        for (run in runs) {
            val obj = run.asObj() ?: continue
            val rawText = obj.str("text").orEmpty()
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) continue

            val browseEndpoint = obj.obj("navigationEndpoint")?.obj("browseEndpoint")
            val browseId = browseEndpoint?.str("browseId")?.takeIf { it.isNotBlank() }
            val pageType = browseEndpoint
                ?.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")

            if (browseId == null && (trimmed == "•" || trimmed == "·")) {
                if (segments.last().isNotEmpty()) {
                    segments.add(mutableListOf())
                }
                continue
            }

            if (browseId == null && (rawText.contains("•") || rawText.contains("·"))) {
                val pieces = rawText.split('•', '·')
                pieces.forEachIndexed { idx, piece ->
                    if (idx > 0 && segments.last().isNotEmpty()) {
                        segments.add(mutableListOf())
                    }
                    val part = piece.trim()
                    if (part.isNotEmpty()) {
                        segments.last() += ParsedRunToken(part, null, null)
                    }
                }
                continue
            }

            when {
                pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId?.startsWith("MPREb_") == true -> {
                    if (album == null) album = AlbumRef(name = trimmed, browseId = browseId)
                    segments.last() += ParsedRunToken(trimmed, browseId, pageType)
                }
                pageType != null && "PODCAST_SHOW" in pageType -> {
                    if (podcastShow == null) podcastShow = ArtistRef(name = trimmed, browseId = browseId)
                    segments.last() += ParsedRunToken(trimmed, browseId, pageType)
                }
                else -> {
                    segments.last() += ParsedRunToken(trimmed, browseId, pageType)
                }
            }
        }

        fun isArtistToken(token: ParsedRunToken): Boolean =
            token.pageType == "MUSIC_PAGE_TYPE_ARTIST" || token.browseId?.startsWith("UC") == true

        fun isSeparatorToken(text: String): Boolean =
            text == "&" || text == "," || text == "•" || text == "·" || text == "/" ||
                text.equals("and", ignoreCase = true) || text.equals("feat.", ignoreCase = true) ||
                text.equals("ft.", ignoreCase = true)

        fun isAlbumOrPodcastToken(token: ParsedRunToken): Boolean =
            token.pageType == "MUSIC_PAGE_TYPE_ALBUM" ||
                token.browseId?.startsWith("MPREb_") == true ||
                (token.pageType != null && "PODCAST" in token.pageType)

        val artists = mutableListOf<ArtistRef>()
        val seenArtistNames = HashSet<String>()

        fun addArtist(name: String, browseId: String?) {
            val clean = name.trim()
            if (clean.isEmpty()) return
            val key = clean.lowercase()
            if (seenArtistNames.add(key)) {
                artists += ArtistRef(name = clean, browseId = browseId)
            }
        }

        // 1. Prefer segments that contain linked artist runs; extract BOTH linked artists and unlinked co-artists
        //    within those segments in their original order.
        val linkedArtistSegments = segments.filter { seg -> seg.any { isArtistToken(it) } }
        if (linkedArtistSegments.isNotEmpty()) {
            linkedArtistSegments.forEach { seg ->
                seg.forEach { token ->
                    when {
                        isArtistToken(token) -> addArtist(token.text, token.browseId)
                        token.browseId == null -> {
                            if (isSeparatorToken(token.text)) return@forEach
                            if (parseDurationMs(token.text) > 0L) return@forEach
                            if (isMetadataBadgeLabel(token.text)) return@forEach
                            addArtist(token.text, null)
                        }
                    }
                }
            }
        }

        // 2. Fallback: first plain segment with non-metadata, non-duration, non-album text (keeps unlinked co-artists).
        if (artists.isEmpty()) {
            val plainSegment = segments.firstOrNull { seg ->
                seg.none { isAlbumOrPodcastToken(it) } && seg.any { token ->
                    token.browseId == null &&
                        !isSeparatorToken(token.text) &&
                        parseDurationMs(token.text) == 0L &&
                        !isMetadataBadgeLabel(token.text)
                }
            }
            plainSegment?.forEach { token ->
                if (token.browseId == null &&
                    !isSeparatorToken(token.text) &&
                    parseDurationMs(token.text) == 0L &&
                    !isMetadataBadgeLabel(token.text)
                ) {
                    addArtist(token.text, null)
                }
            }
        }

        // 3. Podcast episode fallback: attribute to the linked podcast show if no music artist was present.
        if (artists.isEmpty() && podcastShow != null) {
            artists += podcastShow
        }

        return artists to album
    }

    private fun isMetadataBadgeLabel(text: String): Boolean {
        val lower = text.lowercase()
        return lower in METADATA_BADGE_LABELS ||
            lower.endsWith("plays") ||
            lower.endsWith("views") ||
            lower.contains("diputar") ||
            lower.contains("ditonton") ||
            TALLY_REGEX.matches(lower) ||
            YEAR_REGEX.matches(lower)
    }

    private fun parseAlbumFromRuns(runs: JsonArray?): AlbumRef? {
        if (runs == null) return null
        for (run in runs) {
            val obj = run.asObj() ?: continue
            val text = obj.str("text")?.trim()?.takeIf { it.isNotBlank() } ?: continue
            val browseEndpoint = obj.obj("navigationEndpoint")?.obj("browseEndpoint") ?: continue
            val browseId = browseEndpoint.str("browseId")?.takeIf { it.isNotBlank() }
            val pageType = browseEndpoint.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            if (pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId?.startsWith("MPREb_") == true) {
                return AlbumRef(name = text, browseId = browseId)
            }
        }
        return null
    }

    private fun extractBestThumbnail(container: JsonObject?): String? {
        if (container == null) return null
        val list = container.arr("thumbnails")
            ?: container.obj("thumbnail")?.arr("thumbnails")
            ?: container.obj("musicThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
            ?: container.obj("croppedSquareThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
            ?: return null
        var bestUrl: String? = null
        var bestArea = -1L
        for (entry in list) {
            val obj = entry.asObj() ?: continue
            val url = obj.str("url")?.trim()?.takeIf { it.isNotBlank() } ?: continue
            val w = obj.str("width")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val h = obj.str("height")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val area = w * h
            if (area >= bestArea) {
                bestArea = area
                bestUrl = url
            }
        }
        val raw = bestUrl ?: return null
        return if (raw.startsWith("//")) "https:$raw" else raw
    }

    private fun extractShelfTitle(shelf: JsonObject): String =
        shelf.obj("title")?.runsText()
            ?: shelf.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")?.obj("title")?.runsText()
            ?: shelf.obj("header")?.obj("gridHeaderRenderer")?.obj("title")?.runsText()
            ?: ""

    private fun extractContinuation(node: JsonObject): String? =
        node.arr("continuations")?.firstNotNullOfOrNull { entry ->
            entry.asObj()?.obj("nextContinuationData")?.str("continuation")?.takeIf { it.isNotBlank() }
        }

    private fun extractChildShelfContinuation(contents: JsonArray?): String? {
        if (contents == null) return null
        for (entry in contents) {
            val obj = entry.asObj() ?: continue
            val grid = obj.obj("gridRenderer")
            if (grid != null) {
                val token = extractContinuation(grid) ?: extractInlineContinuation(grid.arr("items"))
                if (!token.isNullOrBlank()) return token
            }
            val shelf = obj.obj("musicShelfRenderer") ?: obj.obj("musicPlaylistShelfRenderer")
            if (shelf != null) {
                val token = extractContinuation(shelf) ?: extractInlineContinuation(shelf.arr("contents"))
                if (!token.isNullOrBlank()) return token
            }
        }
        return null
    }

    private fun extractInlineContinuation(items: JsonArray?): String? {
        if (items == null) return null
        for (item in items) {
            val endpoint = item.asObj()
                ?.obj("continuationItemRenderer")
                ?.obj("continuationEndpoint")
                ?: continue
            val direct = endpoint.obj("continuationCommand")?.str("token")
            if (!direct.isNullOrBlank()) return direct
            val fromExecutor = endpoint.obj("commandExecutorCommand")
                ?.arr("commands")
                ?.firstNotNullOfOrNull { cmd ->
                    cmd.asObj()?.obj("continuationCommand")?.str("token")?.takeIf { it.isNotBlank() }
                }
            if (!fromExecutor.isNullOrBlank()) return fromExecutor
        }
        return null
    }

    private fun extractAudioPlaylistId(headerRenderer: JsonObject?, root: JsonObject): String? {
        fun findOlak(el: JsonElement?): String? {
            when (el) {
                is JsonObject -> {
                    val pid = el.str("playlistId")
                    if (!pid.isNullOrBlank() && pid.startsWith("OLAK5uy_")) return pid
                    for (value in el.values) {
                        findOlak(value)?.let { return it }
                    }
                }
                is JsonArray -> {
                    for (item in el) {
                        findOlak(item)?.let { return it }
                    }
                }
                else -> Unit
            }
            return null
        }
        return findOlak(headerRenderer) ?: findOlak(root.obj("microformat"))
    }

    private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    private fun JsonObject.runsText(): String =
        arr("runs")?.runsText() ?: str("simpleText").orEmpty()

    private fun JsonArray.runsText(): String =
        mapNotNull { it.asObj()?.str("text") }.joinToString("")
}
