package com.music.musica.data.innertube

import com.music.musica.core.auth.SapisidHashSigner
import com.music.musica.core.model.AccountProfile
import com.music.musica.core.model.BrowsePage
import com.music.musica.core.model.DetailPage
import com.music.musica.core.model.HomeShelf
import com.music.musica.core.model.LikeStatus
import com.music.musica.core.model.SearchFilter
import com.music.musica.core.model.SearchPage
import com.music.musica.core.model.Song
import com.music.musica.core.model.TopPickMood
import com.music.musica.core.network.HttpClients
import com.music.musica.core.network.monotonicNowMs
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Clean-room YouTube Music InnerTube API client supporting both Guest and Signed-In (SAPISIDHASH) modes.
 */
class MusicaInnertubeClient(
    private val http: HttpClient = HttpClients.ktor,
    private val baseUrl: String = MUSIC_API_BASE,
    private val cookieProvider: () -> String? = { null },
    private val visitorDataProvider: () -> String? = { null },
    private val onVisitorDataUpdated: (String) -> Unit = {},
    private val languageProvider: () -> String = { "en" },
    private val regionProvider: () -> String = { "US" },
    private val signatureTimestampProvider: suspend (String) -> Int? = { null },
    private val originUrl: String = MUSIC_ORIGIN,
    private val swJsDataUrl: String = YOUTUBE_SW_JS_DATA_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    suspend fun browseHome(continuation: String? = null): BrowsePage = withContext(ioDispatcher) {
        val root = if (continuation == null) {
            postMusicOrThrow("browse") {
                put("browseId", "FEmusic_home")
            }
        } else {
            postMusicOrThrow("browse", continuation = continuation) {}
        }
        InnertubeParsers.parseBrowseHome(root)
    }

    suspend fun browseExplore(): BrowsePage = withContext(ioDispatcher) {
        val root = postMusicOrThrow("browse") {
            put("browseId", "FEmusic_explore")
        }
        InnertubeParsers.parseBrowseHome(root)
    }

    suspend fun browseMoodsAndGenres(): BrowsePage = withContext(ioDispatcher) {
        val root = postMusicOrThrow("browse") {
            put("browseId", "FEmusic_moods_and_genres")
        }
        InnertubeParsers.parseBrowseHome(root)
    }

    suspend fun browseMoodCategory(params: String): List<HomeShelf> = withContext(ioDispatcher) {
        val root = postMusicOrThrow("browse") {
            put("browseId", TopPickMood.CATEGORY_BROWSE_ID)
            put("params", params)
        }
        InnertubeParsers.parseBrowseHome(root).shelves
    }

    suspend fun browseHistory(): List<Song> = withContext(ioDispatcher) {
        if (cookieProvider().isNullOrBlank()) return@withContext emptyList()
        val root = postMusicOrThrow("browse") {
            put("browseId", "FEmusic_history")
        }
        InnertubeParsers.parseHistorySongs(root)
    }

    suspend fun browseMixedForYou(languageOverride: String? = null): List<com.music.musica.core.model.ShelfItem> =
        withContext(ioDispatcher) {
            val root = postMusicOrThrow("browse", languageOverride = languageOverride) {
                put("browseId", "FEmusic_mixed_for_you")
            }
            InnertubeParsers.parseTwoRowItemsDeep(root)
        }

    suspend fun browseLibrary(
        browseId: String = "FEmusic_liked_playlists",
        continuation: String? = null,
    ): BrowsePage = withContext(ioDispatcher) {
        val root = if (continuation == null) {
            postMusicOrThrow("browse") {
                put("browseId", browseId)
            }
        } else {
            postMusicOrThrow("browse", continuation = continuation) {}
        }
        InnertubeParsers.parseBrowseHome(root)
    }

    suspend fun browseDetail(browseId: String, params: String? = null): DetailPage = withContext(ioDispatcher) {
        val root = postMusicOrThrow("browse") {
            put("browseId", browseId)
            if (!params.isNullOrBlank()) put("params", params)
        }
        InnertubeParsers.parseDetailPage(browseId, root)
    }

    suspend fun browseDetailContinuation(
        browseId: String,
        continuation: String,
        fallbackCover: String? = null,
        fallbackAlbum: com.music.musica.core.model.AlbumRef? = null,
        fallbackArtist: com.music.musica.core.model.ArtistRef? = null,
    ): Pair<List<Song>, String?> = withContext(ioDispatcher) {
        val root = postMusicOrThrow("browse", continuation = continuation) {}
        InnertubeParsers.parseDetailContinuation(
            browseId = browseId,
            root = root,
            fallbackCover = fallbackCover,
            fallbackAlbum = fallbackAlbum,
            fallbackArtist = fallbackArtist,
        )
    }

    suspend fun browseLikedSongs(continuation: String? = null): Pair<List<Song>, String?> {
        return if (continuation == null) {
            val page = browseDetail("VLLM")
            page.tracks to page.continuation
        } else {
            browseDetailContinuation("VLLM", continuation)
        }
    }

    suspend fun search(
        query: String,
        filter: SearchFilter = SearchFilter.ALL,
        continuation: String? = null,
    ): SearchPage = withContext(ioDispatcher) {
        val root = postMusicOrThrow("search", continuation = continuation) {
            if (continuation == null) {
                put("query", query)
                filter.innertubeParams?.let { put("params", it) }
            }
        }
        InnertubeParsers.parseSearchPage(root)
    }

    /** Anonymous typeahead search so debounced partial keystrokes never pollute YTM search history. */
    suspend fun searchTypeahead(query: String): SearchPage = withContext(ioDispatcher) {
        val root = postMusicOrThrow("search", anonymous = true) {
            put("query", query)
        }
        InnertubeParsers.parseSearchPage(root)
    }

    suspend fun searchSuggestionBundle(query: String): InnertubeParsers.SearchSuggestionBundle =
        withContext(ioDispatcher) {
            if (query.isBlank()) return@withContext InnertubeParsers.SearchSuggestionBundle()
            val root = postMusic("music/get_search_suggestions") {
                put("input", query)
            } ?: return@withContext InnertubeParsers.SearchSuggestionBundle()
            InnertubeParsers.parseSearchSuggestionBundle(root)
        }

    suspend fun upNext(videoId: String, playlistId: String? = null): List<Song> =
        nextWatchQueue(
            playlistId = playlistId ?: "RDAMVM$videoId",
            videoId = videoId,
            params = null,
            preferAudio = false,
        )

    suspend fun nextWatchQueue(
        playlistId: String,
        videoId: String? = null,
        params: String? = null,
        preferAudio: Boolean = false,
    ): List<Song> = withContext(ioDispatcher) {
        val root = postMusic("next") {
            if (!videoId.isNullOrBlank()) put("videoId", videoId)
            put("playlistId", playlistId)
            if (!params.isNullOrBlank()) put("params", params)
            put("isAudioOnly", true)
            put("enablePersistentPlaylistPanel", true)
        } ?: return@withContext emptyList()
        InnertubeParsers.parseUpNext(root, preferAudio = preferAudio)
    }

    suspend fun fetchYouTubeLyrics(videoId: String): YouTubeLyricsPayload? = withContext(ioDispatcher) {
        val nextRoot = postMusic("next") {
            put("videoId", videoId)
            put("isAudioOnly", true)
        } ?: return@withContext null
        val lyricsBrowseId = InnertubeParsers.parseLyricsBrowseId(nextRoot) ?: return@withContext null

        // Try ANDROID_MUSIC first for timed lyrics, then fallback to WEB_REMIX plain lyrics.
        val mobileRoot = postAndroidMusic("browse") {
            put("browseId", lyricsBrowseId)
        }
        val timed = mobileRoot?.let { InnertubeParsers.parseTimedLyricsLines(it) }.orEmpty()
        if (timed.isNotEmpty()) {
            return@withContext YouTubeLyricsPayload(timedLines = timed, plainText = null)
        }

        val webRoot = postMusic("browse") {
            put("browseId", lyricsBrowseId)
        }
        val plain = webRoot?.let { InnertubeParsers.parsePlainLyrics(it) }
        if (!plain.isNullOrBlank()) YouTubeLyricsPayload(timedLines = emptyList(), plainText = plain) else null
    }

    suspend fun fetchYouTubeTranscript(videoId: String): List<InnertubeParsers.TimedLyricCue> =
        withContext(ioDispatcher) {
            if (videoId.length != 11) return@withContext emptyList()
            val params = encodeTranscriptParams(videoId)
            val root = postYouTubeWeb("get_transcript") {
                put("params", params)
            } ?: return@withContext emptyList()
            InnertubeParsers.parseTranscriptCues(root)
        }

    private suspend fun postYouTubeWeb(
        endpoint: String,
        bodyBuilder: JsonObjectBuilder.() -> Unit,
    ): JsonObject? {
        val hl = normalizeLanguage(languageProvider())
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20260101.01.00")
                    put("hl", hl)
                    put("gl", regionProvider())
                }
            }
            bodyBuilder()
        }
        val response = http.post("https://www.youtube.com/youtubei/v1/$endpoint") {
            parameter("prettyPrint", "false")
            contentType(ContentType.Application.Json)
            header("User-Agent", WEB_USER_AGENT)
            header("Origin", "https://www.youtube.com")
            header("Referer", "https://www.youtube.com/")
            setBody(payload.toString())
        }
        if (response.status.value !in 200..299) return null
        return runCatching { HttpClients.json.parseToJsonElement(response.bodyAsText()).jsonObject }.getOrNull()
    }

    suspend fun setLikeStatus(videoId: String, status: LikeStatus): Boolean = withContext(ioDispatcher) {
        if (cookieProvider().isNullOrBlank()) return@withContext false
        val endpoint = when (status) {
            LikeStatus.LIKE -> "like/like"
            LikeStatus.DISLIKE -> "like/dislike"
            LikeStatus.INDIFFERENT -> "like/removelike"
        }
        isMutationSucceeded(
            postMusic(endpoint) {
                putJsonObject("target") { put("videoId", videoId) }
            },
        )
    }

    suspend fun getAccountProfile(): AccountProfile? = withContext(ioDispatcher) {
        if (cookieProvider().isNullOrBlank()) return@withContext null
        val root = postMusic("account/account_menu") {
            put("deviceTheme", "DEVICE_THEME_SUPPORTED")
        } ?: return@withContext null
        InnertubeParsers.parseAccountProfile(root)
    }

    suspend fun createPlaylist(title: String, description: String = ""): String? = withContext(ioDispatcher) {
        if (cookieProvider().isNullOrBlank()) return@withContext null
        val root = postMusic("playlist/create", retryTransient = false) {
            put("title", title)
            put("description", description)
            put("privacyStatus", "PRIVATE")
        } ?: return@withContext null
        (root["playlistId"] as? JsonPrimitive)?.contentOrNull
    }

    suspend fun addSongToPlaylistWithSetVideoId(playlistId: String, videoId: String): Pair<Boolean, String?> =
        withContext(ioDispatcher) {
            if (cookieProvider().isNullOrBlank()) return@withContext false to null
            val cleanId = playlistId.removePrefix("VL")
            val root = postMusic("browse/edit_playlist", retryTransient = false) {
                put("playlistId", cleanId)
                putJsonArray("actions") {
                    add(
                        buildJsonObject {
                            put("action", "ACTION_ADD_VIDEO")
                            put("addedVideoId", videoId)
                        },
                    )
                }
            }
            if (!isMutationSucceeded(root)) return@withContext false to null
            true to root?.let { InnertubeParsers.parseAddedSetVideoId(it) }
        }

    suspend fun deletePlaylist(playlistId: String): Boolean = withContext(ioDispatcher) {
        if (cookieProvider().isNullOrBlank()) return@withContext false
        val cleanId = playlistId.removePrefix("VL")
        isMutationSucceeded(
            postMusic("playlist/delete", retryTransient = false) {
                put("playlistId", cleanId)
            },
        )
    }

    suspend fun renamePlaylist(playlistId: String, title: String, description: String = ""): Boolean =
        withContext(ioDispatcher) {
            if (cookieProvider().isNullOrBlank()) return@withContext false
            val cleanId = playlistId.removePrefix("VL")
            isMutationSucceeded(
                postMusic("browse/edit_playlist", retryTransient = false) {
                    put("playlistId", cleanId)
                    putJsonArray("actions") {
                        add(
                            buildJsonObject {
                                put("action", "ACTION_SET_PLAYLIST_NAME")
                                put("playlistName", title.trim())
                            },
                        )
                        if (description.isNotBlank()) {
                            add(
                                buildJsonObject {
                                    put("action", "ACTION_SET_PLAYLIST_DESCRIPTION")
                                    put("playlistDescription", description.trim())
                                },
                            )
                        }
                    }
                },
            )
        }

    suspend fun removeSongFromPlaylist(playlistId: String, videoId: String, setVideoId: String?): Boolean =
        withContext(ioDispatcher) {
            if (cookieProvider().isNullOrBlank()) return@withContext false
            val cleanId = playlistId.removePrefix("VL")
            isMutationSucceeded(
                postMusic("browse/edit_playlist", retryTransient = false) {
                    put("playlistId", cleanId)
                    putJsonArray("actions") {
                        add(
                            buildJsonObject {
                                put("action", "ACTION_REMOVE_VIDEO")
                                put("removedVideoId", videoId)
                                if (!setVideoId.isNullOrBlank()) put("setVideoId", setVideoId)
                            },
                        )
                    }
                },
            )
        }

    suspend fun setSubscribed(channelId: String, subscribe: Boolean): Boolean = withContext(ioDispatcher) {
        if (cookieProvider().isNullOrBlank()) return@withContext false
        val endpoint = if (subscribe) "subscription/subscribe" else "subscription/unsubscribe"
        isMutationSucceeded(
            postMusic(endpoint) {
                putJsonArray("channelIds") {
                    add(JsonPrimitive(channelId))
                }
            },
        )
    }

    suspend fun ratePlaylist(playlistId: String, like: Boolean): Boolean = withContext(ioDispatcher) {
        if (cookieProvider().isNullOrBlank()) return@withContext false
        val cleanId = playlistId.removePrefix("VL")
        val endpoint = if (like) "like/like" else "like/removelike"
        isMutationSucceeded(
            postMusic(endpoint) {
                putJsonObject("target") {
                    put("playlistId", cleanId)
                }
            },
        )
    }

    suspend fun fetchPlaybackTracking(videoId: String): PlaybackTrackingUrls? = withContext(ioDispatcher) {
        if (cookieProvider().isNullOrBlank()) return@withContext null
        val sts = runCatching { signatureTimestampProvider(videoId) }.getOrNull()
        val root = postMusic("player") {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                    put("referer", "$MUSIC_ORIGIN/watch?v=$videoId")
                    sts?.let { put("signatureTimestamp", it) }
                }
            }
        } ?: return@withContext null
        InnertubeParsers.parsePlaybackTracking(root)
    }

    internal fun isAllowedTrackingUrl(url: String): Boolean {
        val parsed = runCatching { Url(url) }.getOrNull() ?: return false
        if (parsed.user != null || parsed.password != null) return false
        val scheme = parsed.protocol.name.lowercase()
        if (scheme == "https" && parsed.port == 443 && HttpClients.isTrustedGoogleHost(parsed.host)) {
            return true
        }
        if (baseUrl != MUSIC_API_BASE) {
            val baseParsed = runCatching { Url(baseUrl) }.getOrNull() ?: return false
            if (parsed.host.equals(baseParsed.host, ignoreCase = true) && parsed.port == baseParsed.port) {
                return true
            }
        }
        return false
    }

    suspend fun pingTrackingUrl(
        baseUrl: String,
        queryParams: Map<String, String>,
    ): Int = withContext(ioDispatcher) {
        val cookie = cookieProvider()?.takeIf { it.isNotBlank() } ?: return@withContext 0
        if (!isAllowedTrackingUrl(baseUrl)) return@withContext 0
        val scope = ensureSessionScope(cookie)
        val visitor = scope?.visitorData
            ?: visitorDataProvider()?.takeIf { it.isNotBlank() }
            ?: bootstrappedVisitorData
        val clientVersion = scope?.clientVersion ?: WEB_REMIX_VERSION
        val hl = normalizeLanguage(languageProvider())
        val cr = regionProvider()
        val isAtr = baseUrl.contains("/api/stats/atr", ignoreCase = true)
        val existingParamNames = runCatching { Url(baseUrl).parameters.names() }.getOrDefault(emptySet())
        val response = http.get(baseUrl) {
            if (isAtr) {
                queryParams["cpn"]?.let { cpn ->
                    if ("cpn" !in existingParamNames) {
                        parameter("cpn", cpn)
                    }
                }
            } else {
                val merged = linkedMapOf<String, String>()
                merged["ver"] = "2"
                merged["c"] = "WEB_REMIX"
                merged["cver"] = clientVersion
                merged["cplayer"] = "UNIPLAYER"
                merged["cbr"] = "Chrome"
                merged["cbrver"] = "141.0.0.0"
                merged["cos"] = "Windows"
                merged["cosver"] = "10.0"
                merged["hl"] = hl
                merged["cr"] = cr
                merged.putAll(queryParams)
                merged.forEach { (k, v) ->
                    if (k !in existingParamNames) {
                        parameter(k, v)
                    }
                }
            }
            header("User-Agent", WEB_USER_AGENT)
            header("Origin", MUSIC_ORIGIN)
            header("X-Origin", MUSIC_ORIGIN)
            header("Referer", "$MUSIC_ORIGIN/")
            if (visitor != null) header("X-Goog-Visitor-Id", visitor)
            header("Cookie", cookie)
            header("X-Goog-AuthUser", scope?.authUser ?: "0")
            scope?.pageId?.let { header("X-Goog-PageId", it) }
            SapisidHashSigner.authorizationHeader(cookie, MUSIC_ORIGIN)?.let {
                header("Authorization", it)
            }
        }
        response.status.value
    }

    private data class SessionScope(
        val cookie: String,
        val loggedIn: Boolean,
        val dataSyncId: String?,
        val pageId: String?,
        val authUser: String,
        val clientVersion: String?,
        val visitorData: String?,
        val adopted: Boolean = false,
    )

    @Volatile
    private var sessionScope: SessionScope? = null
    private val scopeMutex = Mutex()
    private val sessionGen = AtomicLong(0L)
    private val sessionStateLock = Any()

    @Volatile
    private var bootstrappedVisitorData: String? = null
    @Volatile
    private var lastVisitorBootstrapFailureAtMs: Long? = null
    private val visitorBootstrapMutex = Mutex()

    fun clearSessionScope() {
        synchronized(sessionStateLock) {
            sessionGen.incrementAndGet()
            sessionScope = null
            bootstrappedVisitorData = null
            lastVisitorBootstrapFailureAtMs = null
        }
    }

    /**
     * Adopts ytcfg session scope captured directly from the login WebView (including Brand Channel
     * `DELEGATED_SESSION_ID` / `DATASYNC_ID`) so subsequent requests stay scoped without an extra shell fetch.
     */
    fun adoptSessionScope(
        cookie: String,
        dataSyncId: String?,
        pageId: String?,
        authUser: String? = "0",
        visitorData: String? = null,
        clientVersion: String? = null,
        loggedIn: Boolean = true,
        persistVisitorData: Boolean = true,
    ) {
        if (cookie.isBlank()) return
        val normalizedPageId = pageId?.takeIf { it.isNotBlank() }
        val normalizedDataSyncId = normalizedPageId ?: normalizeDataSyncId(dataSyncId)
        val normalizedAuthUser = authUser?.takeIf { it.isNotBlank() } ?: "0"
        val normalizedVisitor = if (loggedIn) visitorData?.takeIf { it.isNotBlank() } else null
        val adoptedGen = synchronized(sessionStateLock) {
            val nextGen = sessionGen.incrementAndGet()
            val normalizedVersion = clientVersion?.takeIf { it.isNotBlank() } ?: sessionScope?.clientVersion
            sessionScope = if (!loggedIn) {
                SessionScope(
                    cookie = cookie,
                    loggedIn = false,
                    dataSyncId = null,
                    pageId = null,
                    authUser = "0",
                    clientVersion = normalizedVersion,
                    visitorData = null,
                )
            } else {
                SessionScope(
                    cookie = cookie,
                    loggedIn = true,
                    dataSyncId = normalizedDataSyncId,
                    pageId = normalizedPageId,
                    authUser = normalizedAuthUser,
                    clientVersion = normalizedVersion,
                    visitorData = normalizedVisitor,
                    adopted = true,
                )
            }
            nextGen
        }
        if (persistVisitorData &&
            loggedIn &&
            normalizedVisitor != null &&
            sessionGen.get() == adoptedGen &&
            cookieProvider() == cookie
        ) {
            onVisitorDataUpdated(normalizedVisitor)
        }
    }

    private fun shouldFetchSessionShell(): Boolean =
        baseUrl == MUSIC_API_BASE || originUrl != MUSIC_ORIGIN

    private fun shouldBootstrapVisitorData(): Boolean =
        baseUrl == MUSIC_API_BASE || swJsDataUrl != YOUTUBE_SW_JS_DATA_URL

    internal suspend fun ensureVisitorDataInternal(
        refresh: Boolean = false,
        persistToAuthStore: Boolean = true,
    ): String? = withContext(ioDispatcher) {
        if (!refresh) {
            val existing = sessionScope?.takeIf { it.loggedIn && it.cookie == cookieProvider() }?.visitorData
                ?: visitorDataProvider()?.takeIf { it.isNotBlank() }
                ?: bootstrappedVisitorData
            if (!existing.isNullOrBlank()) return@withContext existing
        }
        if (!shouldBootstrapVisitorData()) return@withContext bootstrappedVisitorData
        visitorBootstrapMutex.withLock {
            if (!refresh) {
                val existing = sessionScope?.takeIf { it.loggedIn && it.cookie == cookieProvider() }?.visitorData
                    ?: visitorDataProvider()?.takeIf { it.isNotBlank() }
                    ?: bootstrappedVisitorData
                if (!existing.isNullOrBlank()) return@withLock existing
                val lastFailure = lastVisitorBootstrapFailureAtMs
                if (lastFailure != null && (monotonicNowMs() - lastFailure) < VISITOR_BOOTSTRAP_RETRY_COOLDOWN_MS) {
                    return@withLock null
                }
            }
            val startGen = sessionGen.get()
            val activeCookieAtStart = cookieProvider()?.takeIf { it.isNotBlank() }
            val minted = try {
                fetchVisitorDataFromSwJs()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            val currentCookie = cookieProvider()?.takeIf { it.isNotBlank() }
            var shouldPersistMinted = false
            val committed = synchronized(sessionStateLock) {
                if (sessionGen.get() != startGen || currentCookie != activeCookieAtStart) {
                    return@synchronized null
                }
                if (!minted.isNullOrBlank()) {
                    bootstrappedVisitorData = minted
                    lastVisitorBootstrapFailureAtMs = null
                    val hasSessionBoundVisitor = sessionScope?.let {
                        it.loggedIn && it.cookie == currentCookie && !it.visitorData.isNullOrBlank()
                    } == true
                    shouldPersistMinted = persistToAuthStore && !hasSessionBoundVisitor
                    minted
                } else {
                    lastVisitorBootstrapFailureAtMs = monotonicNowMs()
                    null
                }
            }
            if (committed != null && shouldPersistMinted && sessionGen.get() == startGen && cookieProvider()?.takeIf { it.isNotBlank() } == activeCookieAtStart) {
                onVisitorDataUpdated(committed)
            }
            committed
        }
    }

    private suspend fun fetchVisitorDataFromSwJs(): String? {
        val response = http.get(swJsDataUrl) {
            header("User-Agent", WEB_USER_AGENT)
        }
        if (response.status.value !in 200..299) return null
        val body = response.bodyAsText()
        val stripped = if (body.startsWith(")]}'")) {
            body.substringAfter("\n", body.drop(4))
        } else {
            body
        }.trim()
        if (stripped.isEmpty()) return null
        val payload = HttpClients.json.parseToJsonElement(stripped)
        return findVisitorData(payload)
    }

    private fun findVisitorData(element: JsonElement): String? = when (element) {
        is JsonArray -> element.firstNotNullOfOrNull { findVisitorData(it) }
        is JsonObject -> element.values.firstNotNullOfOrNull { findVisitorData(it) }
        is JsonPrimitive -> element.contentOrNull?.takeIf { VISITOR_DATA_REGEX.matches(it) }
    }

    private suspend fun ensureSessionScope(cookie: String): SessionScope? {
        if (!shouldFetchSessionShell()) return null
        sessionScope?.takeIf { it.cookie == cookie }?.let { return it }
        return scopeMutex.withLock {
            if (cookieProvider() != cookie) return@withLock null
            sessionScope?.takeIf { it.cookie == cookie }?.let { return@withLock it }
            val startGen = sessionGen.get()
            val resolved = try {
                fetchSessionScope(cookie)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            // Re-verify session generation and active cookie atomically after network round-trip
            // so sign-out, account-switch, or Brand Channel adoption cannot be overwritten.
            val committed = synchronized(sessionStateLock) {
                if (resolved != null && sessionGen.get() == startGen && cookieProvider() == cookie) {
                    sessionScope = resolved
                    resolved
                } else {
                    null
                }
            }
            if (committed != null && committed.loggedIn && sessionGen.get() == startGen && cookieProvider() == cookie) {
                committed.visitorData?.let(onVisitorDataUpdated)
            }
            committed
        }
    }

    private suspend fun refreshSessionScopePreservingAdopted(
        cookie: String,
        previous: SessionScope?,
        startGen: Long,
    ): SessionScope? {
        if (!shouldFetchSessionShell()) return null
        return scopeMutex.withLock {
            if (sessionGen.get() != startGen || cookieProvider()?.takeIf { it.isNotBlank() } != cookie) {
                return@withLock null
            }
            val liveScope = sessionScope?.takeIf { it.cookie == cookie }
            if (liveScope != null && liveScope !== previous) {
                return@withLock liveScope
            }
            val currentScope = liveScope ?: previous
            val resolved = try {
                fetchSessionScope(
                    cookie = cookie,
                    authUser = currentScope?.authUser,
                    pageId = currentScope?.pageId,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            } ?: return@withLock currentScope
            val preserveAdopted = resolved.loggedIn &&
                currentScope?.adopted == true &&
                (currentScope.pageId != null || currentScope.authUser != "0")
            val merged = if (preserveAdopted) {
                resolved.copy(
                    pageId = currentScope.pageId ?: resolved.pageId,
                    dataSyncId = currentScope.dataSyncId ?: resolved.dataSyncId,
                    authUser = currentScope.authUser,
                    adopted = true,
                )
            } else {
                resolved
            }
            val committed = synchronized(sessionStateLock) {
                if (sessionGen.get() == startGen && cookieProvider()?.takeIf { it.isNotBlank() } == cookie) {
                    sessionScope = merged
                    merged
                } else {
                    null
                }
            }
            if (committed != null && committed.loggedIn && sessionGen.get() == startGen && cookieProvider() == cookie) {
                committed.visitorData?.let(onVisitorDataUpdated)
            }
            committed
        }
    }

    private suspend fun fetchSessionScope(
        cookie: String,
        authUser: String? = null,
        pageId: String? = null,
    ): SessionScope? {
        val hl = normalizeLanguage(languageProvider())
        val shellBase = originUrl.trimEnd('/')
        val response = http.get("$shellBase/") {
            header("User-Agent", WEB_USER_AGENT)
            header("Accept-Language", acceptLanguageHeader(hl))
            header("Cookie", cookie)
            authUser?.takeIf { it.isNotBlank() }?.let { header("X-Goog-AuthUser", it) }
            pageId?.takeIf { it.isNotBlank() }?.let { header("X-Goog-PageId", it) }
            SapisidHashSigner.authorizationHeader(cookie, MUSIC_ORIGIN)?.let {
                header("Authorization", it)
            }
        }
        if (response.status.value !in 200..299) return null
        val html = response.bodyAsText()
        val loggedIn = CONFIG_LOGGED_IN.find(html)?.groupValues?.get(1) == "true"
        val clientVersion = CONFIG_CLIENT_VERSION.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        if (!loggedIn) {
            // Cache a signed-out sentinel so expired cookies don't re-fetch 500 KB HTML in a loop.
            return SessionScope(
                cookie = cookie,
                loggedIn = false,
                dataSyncId = null,
                pageId = null,
                authUser = "0",
                clientVersion = clientVersion,
                visitorData = null,
            )
        }
        val pageId = CONFIG_PAGE_ID.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        val dataSyncId = pageId ?: normalizeDataSyncId(
            CONFIG_DATASYNC_ID.find(html)?.groupValues?.get(1),
        )
        val authUser = CONFIG_SESSION_INDEX.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "0"
        val visitor = CONFIG_VISITOR_DATA.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        return SessionScope(
            cookie = cookie,
            loggedIn = true,
            dataSyncId = dataSyncId,
            pageId = pageId,
            authUser = authUser,
            clientVersion = clientVersion,
            visitorData = visitor,
        )
    }

    private suspend fun postMusicOrThrow(
        endpoint: String,
        continuation: String? = null,
        languageOverride: String? = null,
        anonymous: Boolean = false,
        retryTransient: Boolean = true,
        bodyBuilder: JsonObjectBuilder.() -> Unit,
    ): JsonObject = postMusic(
        endpoint = endpoint,
        continuation = continuation,
        languageOverride = languageOverride,
        anonymous = anonymous,
        retryTransient = retryTransient,
        bodyBuilder = bodyBuilder,
    ) ?: throw IOException("YouTube Music request failed ($endpoint)")

    private suspend fun executeWithTransientRetry(
        request: suspend () -> HttpResponse,
    ): HttpResponse {
        var attempt = 0
        var lastError: IOException? = null
        while (attempt < MAX_TRANSIENT_ATTEMPTS) {
            try {
                return request()
            } catch (ce: CancellationException) {
                throw ce
            } catch (timeout: HttpRequestTimeoutException) {
                throw timeout
            } catch (timeout: SocketTimeoutException) {
                throw timeout
            } catch (io: IOException) {
                lastError = io
                attempt++
                if (attempt >= MAX_TRANSIENT_ATTEMPTS) throw io
                delay(250L * attempt)
            }
        }
        throw lastError ?: IOException("Request failed")
    }

    private suspend fun postMusic(
        endpoint: String,
        continuation: String? = null,
        languageOverride: String? = null,
        anonymous: Boolean = false,
        retriedAuth: Boolean = false,
        retryTransient: Boolean = true,
        bodyBuilder: JsonObjectBuilder.() -> Unit,
    ): JsonObject? {
        val startGen = sessionGen.get()
        val cookie = if (anonymous) null else cookieProvider()?.takeIf { it.isNotBlank() }
        val scope = if (cookie != null) ensureSessionScope(cookie) else null
        val visitor = scope?.visitorData
            ?: visitorDataProvider()?.takeIf { it.isNotBlank() }
            ?: bootstrappedVisitorData
            ?: ensureVisitorDataInternal(refresh = false, persistToAuthStore = !anonymous)
        val hl = normalizeLanguage(languageOverride?.takeIf { it.isNotBlank() } ?: languageProvider())
        val clientVersion = scope?.clientVersion ?: WEB_REMIX_VERSION
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", clientVersion)
                    put("hl", hl)
                    put("gl", regionProvider())
                    if (visitor != null) put("visitorData", visitor)
                }
                putJsonObject("user") {
                    put("lockedSafetyMode", false)
                    scope?.dataSyncId?.let { put("onBehalfOfUser", it) }
                }
                putJsonObject("request") {
                    put("useSsl", true)
                }
            }
            if (!continuation.isNullOrBlank()) {
                put("continuation", continuation)
            }
            bodyBuilder()
        }

        val sendRequest: suspend () -> HttpResponse = {
            http.post("${baseUrl.trimEnd('/')}/$endpoint") {
                parameter("prettyPrint", "false")
                parameter("hl", hl)
                if (!continuation.isNullOrBlank()) {
                    parameter("ctoken", continuation)
                    parameter("continuation", continuation)
                    parameter("type", "next")
                }
                contentType(ContentType.Application.Json)
                header("User-Agent", WEB_USER_AGENT)
                header("Accept-Language", acceptLanguageHeader(hl))
                header("Origin", MUSIC_ORIGIN)
                header("Referer", "$MUSIC_ORIGIN/")
                header("X-Origin", MUSIC_ORIGIN)
                header("X-YouTube-Client-Name", WEB_REMIX_CLIENT_ID)
                header("X-YouTube-Client-Version", clientVersion)
                if (visitor != null) header("X-Goog-Visitor-Id", visitor)
                if (cookie != null) {
                    header("Cookie", cookie)
                    header("X-Goog-AuthUser", scope?.authUser ?: "0")
                    scope?.pageId?.let { header("X-Goog-PageId", it) }
                    SapisidHashSigner.authorizationHeader(cookie, MUSIC_ORIGIN)?.let {
                        header("Authorization", it)
                    }
                }
                setBody(payload.toString())
            }
        }

        val response = if (retryTransient) {
            executeWithTransientRetry(sendRequest)
        } else {
            sendRequest()
        }

        val canRetryAuthStatus = response.status.value == 401 ||
            (response.status.value == 403 && retryTransient)
        if (canRetryAuthStatus &&
            !retriedAuth &&
            cookie != null &&
            shouldFetchSessionShell() &&
            scope?.loggedIn != false &&
            sessionGen.get() == startGen &&
            cookieProvider()?.takeIf { it.isNotBlank() } == cookie
        ) {
            refreshSessionScopePreservingAdopted(cookie = cookie, previous = scope, startGen = startGen)
            return postMusic(
                endpoint = endpoint,
                continuation = continuation,
                languageOverride = languageOverride,
                anonymous = anonymous,
                retriedAuth = true,
                retryTransient = retryTransient,
                bodyBuilder = bodyBuilder,
            )
        }

        if (response.status.value !in 200..299) return null
        val text = response.bodyAsText()
        val obj = runCatching { HttpClients.json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        if (hasYoutubeErrorBody(obj)) {
            return null
        }
        val newVisitor = (obj["responseContext"] as? JsonObject)
            ?.let { it["visitorData"] as? JsonPrimitive }
            ?.contentOrNull
        if (!anonymous &&
            !newVisitor.isNullOrBlank() &&
            newVisitor != visitor &&
            scope?.visitorData == null &&
            sessionGen.get() == startGen &&
            cookieProvider()?.takeIf { it.isNotBlank() } == cookie
        ) {
            onVisitorDataUpdated(newVisitor)
        }
        return obj
    }

    private fun hasYoutubeErrorBody(obj: JsonObject): Boolean {
        val err = obj["error"] ?: return false
        return err !is kotlinx.serialization.json.JsonNull
    }

    private fun isMutationSucceeded(obj: JsonObject?): Boolean {
        if (obj == null || hasYoutubeErrorBody(obj)) return false
        val status = (obj["status"] as? JsonPrimitive)?.contentOrNull
        if (status != null && status.equals("STATUS_FAILED", ignoreCase = true)) {
            return false
        }
        return true
    }

    private suspend fun postAndroidMusic(
        endpoint: String,
        bodyBuilder: JsonObjectBuilder.() -> Unit,
    ): JsonObject? {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "ANDROID_MUSIC")
                    put("clientVersion", ANDROID_MUSIC_VERSION)
                    put("androidSdkVersion", 34)
                    put("hl", normalizeLanguage(languageProvider()))
                    put("gl", regionProvider())
                }
            }
            bodyBuilder()
        }
        val response = executeWithTransientRetry {
            http.post("${baseUrl.trimEnd('/')}/$endpoint") {
                parameter("prettyPrint", "false")
                contentType(ContentType.Application.Json)
                header("User-Agent", ANDROID_MUSIC_UA)
                header("X-YouTube-Client-Name", ANDROID_MUSIC_CLIENT_ID)
                header("X-YouTube-Client-Version", ANDROID_MUSIC_VERSION)
                setBody(payload.toString())
            }
        }
        if (response.status.value !in 200..299) return null
        return runCatching { HttpClients.json.parseToJsonElement(response.bodyAsText()).jsonObject }.getOrNull()
    }

    data class YouTubeLyricsPayload(
        val timedLines: List<InnertubeParsers.TimedLyricCue>,
        val plainText: String?,
    )

    companion object {
        const val MUSIC_API_BASE = "https://music.youtube.com/youtubei/v1"
        const val MUSIC_ORIGIN = "https://music.youtube.com"
        private const val YOUTUBE_SW_JS_DATA_URL = "https://www.youtube.com/sw.js_data"
        private const val VISITOR_BOOTSTRAP_RETRY_COOLDOWN_MS = 60_000L
        private const val MAX_TRANSIENT_ATTEMPTS = 3
        private const val WEB_REMIX_CLIENT_ID = "67"
        private const val WEB_REMIX_VERSION = "1.20260101.01.00"
        private const val ANDROID_MUSIC_CLIENT_ID = "21"
        private const val ANDROID_MUSIC_VERSION = "7.21.50"
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        private const val ANDROID_MUSIC_UA =
            "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14) gzip"

        private val VISITOR_DATA_REGEX = Regex("""Cg[A-Za-z0-9_%-]{40,}""")
        private val CONFIG_LOGGED_IN = Regex(""""LOGGED_IN"\s*:\s*(true|false)""")
        private val CONFIG_DATASYNC_ID = Regex(""""DATASYNC_ID"\s*:\s*"([^"]+)"""")
        private val CONFIG_PAGE_ID = Regex(""""DELEGATED_SESSION_ID"\s*:\s*"([^"]+)"""")
        private val CONFIG_SESSION_INDEX = Regex(""""SESSION_INDEX"\s*:\s*"?(\d+)""")
        private val CONFIG_VISITOR_DATA = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")
        private val CONFIG_CLIENT_VERSION = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")

        internal fun normalizeLanguage(raw: String?): String = when (raw?.trim()?.lowercase()) {
            "in" -> "id"
            "iw" -> "he"
            "ji" -> "yi"
            null, "" -> "en"
            else -> raw.trim().lowercase()
        }

        internal fun normalizeDataSyncId(raw: String?): String? {
            val value = raw?.takeIf { it.isNotBlank() } ?: return null
            if (!value.contains("||")) return value
            return value.substringAfter("||").takeIf { it.isNotBlank() }
                ?: value.substringBefore("||").takeIf { it.isNotBlank() }
        }

        private fun acceptLanguageHeader(hl: String): String =
            if (hl.startsWith("en")) "en-US,en;q=0.9" else "$hl,en-US;q=0.8,en;q=0.7"

        /** Encodes YouTube's `get_transcript` protobuf parameter: field 1 = videoId (length-delimited). */
        private fun encodeTranscriptParams(videoId: String): String {
            val idBytes = videoId.toByteArray(Charsets.UTF_8)
            val raw = ByteArray(idBytes.size + 2)
            raw[0] = 0x0A
            raw[1] = idBytes.size.toByte()
            System.arraycopy(idBytes, 0, raw, 2, idBytes.size)
            return java.util.Base64.getUrlEncoder().encodeToString(raw)
        }
    }
}
