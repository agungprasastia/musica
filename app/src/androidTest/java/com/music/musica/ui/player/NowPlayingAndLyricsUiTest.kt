package com.music.musica.ui.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.music.musica.R
import com.music.musica.core.model.AlbumRef
import com.music.musica.core.model.ArtistRef
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.core.model.NerdStats
import com.music.musica.core.model.QueueTier
import com.music.musica.core.model.RepeatMode
import com.music.musica.core.model.Song
import com.music.musica.core.model.ThemeMode
import com.music.musica.core.model.UiState
import com.music.musica.data.lyrics.LyricLine
import com.music.musica.data.lyrics.LyricWord
import com.music.musica.data.lyrics.LyricsDisplayMode
import com.music.musica.data.lyrics.LyricsProviderStatus
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.playback.AudioOutputDevice
import com.music.musica.playback.AudioOutputKind
import com.music.musica.playback.AudioOutputRouter
import com.music.musica.playback.PlaybackProgress
import com.music.musica.playback.PlayerUiState
import com.music.musica.playback.QueueManager
import com.music.musica.ui.theme.MusicaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NowPlayingAndLyricsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val sampleSong = Song(
        videoId = "let_down_vid",
        title = "Let Down",
        artists = listOf(ArtistRef("Radiohead", "UC_radiohead")),
        album = AlbumRef("OK Computer", "MPREb_okc"),
        durationMs = 299_000L,
        thumbnailUrl = null,
    )

    private val sampleLyrics = LyricsResult(
        source = LyricsSourceId.LRC_RED,
        isSynced = true,
        isWordSynced = true,
        lines = listOf(
            LyricLine(
                startMs = 5_000L,
                endMs = 12_000L,
                text = "Transport, motorways and tramlines",
                words = listOf(
                    LyricWord(5_000L, 6_800L, "Transport,"),
                    LyricWord(6_800L, 8_600L, "motorways"),
                    LyricWord(8_600L, 9_500L, "and"),
                    LyricWord(9_500L, 11_800L, "tramlines"),
                ),
            ),
            LyricLine(
                startMs = 12_500L,
                endMs = 19_000L,
                text = "Starting and then stopping",
            ),
            LyricLine(
                startMs = 20_000L,
                endMs = 26_000L,
                text = "A".repeat(240),
            ),
        ),
    )

    @Test
    fun fullBleedNowPlaying_showsOriginStarStripAndMorphsCenterDockForQueue() {
        var likeClicks = 0
        var audioOutputClicks = 0
        var shuffleClicks = 0
        var lyricsState by mutableStateOf<UiState<LyricsResult?>>(UiState.Loading)
        var progress by mutableStateOf(PlaybackProgress(positionMs = 7_500L, durationMs = 299_000L))

        val playerState = PlayerUiState(
            currentSong = sampleSong,
            queue = listOf(sampleSong),
            currentIndex = 0,
            isPlaying = false,
            playbackSourceLabel = "OK Computer",
            playbackSourceBrowseId = "MPREb_okc",
        )
        val phoneDevice = AudioOutputDevice(
            id = 2,
            name = context.getString(R.string.player_this_phone),
            kind = AudioOutputKind.PHONE,
            deviceType = AudioOutputRouter.TYPE_BUILTIN_SPEAKER,
            isBuiltIn = true,
        )

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                NowPlayingSheet(
                    playerState = playerState,
                    progressProvider = { progress },
                    isLiked = false,
                    lyricsState = lyricsState,
                    activeAudioOutput = phoneDevice,
                    fullBleedCoverArt = true,
                    reduceAnimation = true,
                    lyricsContent = { mod, _ ->
                        SyncedLyricsPanel(
                            song = sampleSong,
                            lyricsState = lyricsState,
                            progressProvider = { progress },
                            isPlaying = false,
                            playbackSpeed = 1f,
                            reduceAnimation = true,
                            providerStatuses = mapOf(LyricsSourceId.LRC_RED to LyricsProviderStatus.FOUND),
                            providerOrder = LyricsSourceId.entries,
                            displayMode = LyricsDisplayMode.ORIGINAL,
                            subLyricsLines = null,
                            translationLoading = false,
                            translationNotice = null,
                            showLyricsCardLogo = true,
                            showInlineChips = false,
                            onSeekTo = {},
                            onChangeOffset = {},
                            onSelectProvider = {},
                            onToggleRomanize = {},
                            onToggleTranslate = {},
                            onSetShowLyricsCardLogo = {},
                            modifier = mod,
                        )
                    },
                    onDismiss = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekTo = {},
                    onToggleShuffle = { shuffleClicks++ },
                    onCycleRepeat = {},
                    onToggleLike = { likeClicks++ },
                    onToggleAutoplay = {},
                    onSelectQueueIndex = {},
                    onMoveQueueItem = { _, _ -> },
                    onRemoveQueueItem = {},
                    onOpenMoreActions = {},
                    onOpenAudioOutput = { audioOutputClicks++ },
                )
            }
        }

        // Playing from origin + title/artist + Star favorite + Audio Output label
        composeRule.onNodeWithText(context.getString(R.string.player_playing_from, "OK Computer")).assertIsDisplayed()
        composeRule.onNodeWithText("Let Down").assertIsDisplayed()
        composeRule.onNodeWithText("Radiohead").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.menu_like)).performClick()
        assertEquals(1, likeClicks)

        // Audio output slot shows "This phone" and opens picker
        composeRule.onNodeWithText(context.getString(R.string.player_this_phone)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.player_this_phone)).performClick()
        assertEquals(1, audioOutputClicks)

        // Loading strip transitions cleanly to live active synced lyric line
        composeRule.runOnIdle {
            lyricsState = UiState.Success(sampleLyrics)
            progress = PlaybackProgress(positionMs = 7_500L, durationMs = 299_000L)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Transport, motorways and tramlines").assertIsDisplayed()

        // Tapping Queue dock morphs center slot into Shuffle | Repeat | Autoplay
        composeRule.onNodeWithContentDescription(context.getString(R.string.player_queue)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(context.getString(R.string.action_shuffle)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.action_shuffle)).performClick()
        assertEquals(1, shuffleClicks)
        composeRule.onNodeWithContentDescription(context.getString(R.string.player_repeat)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.player_autoplay)).assertIsDisplayed()
    }

    @Test
    fun lyricsPanel_opensProviderLinkTogglesTranslateRomanizeAndEnforces250CharPicker() {
        var providerSheetOpened = false
        var romanizeToggled = false
        var translateToggled = false
        var pickingActive by mutableStateOf(false)

        val playerState = PlayerUiState(
            currentSong = sampleSong,
            queue = listOf(sampleSong),
            currentIndex = 0,
            isPlaying = false,
            playbackSourceLabel = "OK Computer",
        )
        val progress = PlaybackProgress(positionMs = 7_500L, durationMs = 299_000L)

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                NowPlayingSheet(
                    playerState = playerState,
                    progressProvider = { progress },
                    isLiked = true,
                    lyricsState = UiState.Success(sampleLyrics),
                    fullBleedCoverArt = true,
                    reduceAnimation = true,
                    lyricsPickingActive = pickingActive,
                    onLyricsPickingChange = { pickingActive = it },
                    lyricsContent = { mod, captureBackdrop ->
                        SyncedLyricsPanel(
                            song = sampleSong,
                            lyricsState = UiState.Success(sampleLyrics),
                            progressProvider = { progress },
                            isPlaying = false,
                            playbackSpeed = 1f,
                            reduceAnimation = true,
                            providerStatuses = mapOf(LyricsSourceId.LRC_RED to LyricsProviderStatus.FOUND),
                            providerOrder = LyricsSourceId.entries,
                            displayMode = LyricsDisplayMode.ORIGINAL,
                            subLyricsLines = null,
                            translationLoading = false,
                            translationNotice = null,
                            showLyricsCardLogo = true,
                            showInlineChips = false,
                            externalPickingActive = pickingActive,
                            onPickingActiveChange = { pickingActive = it },
                            captureBackdropBitmap = captureBackdrop,
                            onRequestOpenProviderSheet = { providerSheetOpened = true },
                            onSeekTo = {},
                            onChangeOffset = {},
                            onSelectProvider = {},
                            onToggleRomanize = { romanizeToggled = true },
                            onToggleTranslate = { translateToggled = true },
                            onSetShowLyricsCardLogo = {},
                            modifier = mod,
                        )
                    },
                    onDismiss = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onToggleLike = {},
                    onToggleAutoplay = {},
                    onSelectQueueIndex = {},
                    onMoveQueueItem = { _, _ -> },
                    onRemoveQueueItem = {},
                    onOpenMoreActions = {},
                    onOpenLyricsProviders = { providerSheetOpened = true },
                )
            }
        }

        // Open Lyrics tab via the live lyric preview strip
        composeRule.onNodeWithText("Transport, motorways and tramlines").performClick()
        composeRule.waitForIdle()

        // Underlined "Lyrics by lrc.red" status link opens provider sheet
        composeRule.onNodeWithText(context.getString(R.string.player_lyrics_by, "lrc.red")).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.player_lyrics_by, "lrc.red")).performClick()
        assertTrue(providerSheetOpened)

        // Floating Romanize & Translate controls trigger callbacks
        composeRule.onNodeWithContentDescription(context.getString(R.string.lyrics_romanize)).performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.lyrics_translate)).performClick()
        assertTrue(romanizeToggled)
        assertTrue(translateToggled)

        // Long-press activates multi-line picking bar & Close button in GlassDiscPair
        composeRule.onNodeWithText("Starting and then stopping").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertTrue(pickingActive)
        composeRule.onNodeWithText(context.getString(R.string.menu_share)).assertIsDisplayed()
        // Exceeding 250-char budget keeps picking bar alive cleanly without crashing.
        // Invoke semantics OnClick instead of performClick: the pick bar floats
        // over the lyric list (BottomCenter, now with 48dp-tall Cancel/Share
        // targets), so a center-of-bounds click on the tall wrapped budget
        // line can land on the bar and trigger Cancel instead of the line.
        composeRule.onNodeWithText("A".repeat(240))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        // Cancel itself keeps a real coordinate click: it sits in the pick bar
        // drawn above the lyric list, so its own center is not covered by the
        // list, and performClick proves the 48dp target is actually touchable
        // at its coordinates (a semantics click would not).
        composeRule.onNodeWithText(context.getString(R.string.action_cancel))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(!pickingActive)
    }

    @Test
    fun audioOutputSheet_rendersDevicesAndInvokesSelection() {
        var selectedId: Int? = -1
        val devices = listOf(
            AudioOutputDevice(12, "AirPods Pro", AudioOutputKind.BUDS, AudioOutputRouter.TYPE_BLUETOOTH_A2DP, isBuiltIn = false),
            AudioOutputDevice(2, "This phone", AudioOutputKind.PHONE, AudioOutputRouter.TYPE_BUILTIN_SPEAKER, isBuiltIn = true),
        )

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                AudioOutputSheet(
                    devices = devices,
                    activeDeviceId = 12,
                    hazeState = null,
                    onSelectDevice = { selectedId = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("AirPods Pro").assertIsDisplayed()
        composeRule.onNodeWithText("This phone").assertIsDisplayed()
        composeRule.onNodeWithText("This phone").performClick()
        assertEquals(2, selectedId)
    }

    @Test
    fun nowPlayingSheet_hidesOpusAndShowsHighQualityAt256Kbps() {
        var nerdStats by mutableStateOf(
            NerdStats(mimeType = "audio/opus", codecs = "opus", bitrateKbps = 144, sampleRateHz = 48_000),
        )
        val progress = PlaybackProgress(positionMs = 62_000L, durationMs = 224_000L)

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                NowPlayingSheet(
                    playerState = PlayerUiState(
                        currentSong = sampleSong,
                        queue = listOf(sampleSong),
                        currentIndex = 0,
                        isPlaying = true,
                        nerdStats = nerdStats,
                    ),
                    progressProvider = { progress },
                    isLiked = false,
                    fullBleedCoverArt = true,
                    reduceAnimation = true,
                    lyricsContent = { _, _ -> },
                    onDismiss = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onToggleLike = {},
                    onToggleAutoplay = {},
                    onSelectQueueIndex = {},
                    onMoveQueueItem = { _, _ -> },
                    onRemoveQueueItem = {},
                    onOpenMoreActions = {},
                )
            }
        }

        // Standard YouTube Opus 144 kbps shows nothing between timestamps
        composeRule.onNodeWithText("OPUS", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.player_quality_high_quality)).assertDoesNotExist()

        // >= 256 kbps stream shows borderless High Quality label
        composeRule.runOnIdle {
            nerdStats = NerdStats(mimeType = "audio/mp4a-latm", bitrateKbps = 256, sampleRateHz = 44_100)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.player_quality_high_quality)).assertIsDisplayed()
    }

    @Test
    fun nowPlayingSheet_exposesLyricsDockAccessibilityAndDisplaysTranslationNoticeInOriginalMode() {
        val noticeText = "Lyrics are already in Latin script"
        val progress = PlaybackProgress(positionMs = 7_500L, durationMs = 299_000L)

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                NowPlayingSheet(
                    playerState = PlayerUiState(
                        currentSong = sampleSong,
                        queue = listOf(sampleSong),
                        currentIndex = 0,
                        isPlaying = false,
                    ),
                    progressProvider = { progress },
                    isLiked = false,
                    lyricsState = UiState.Success(sampleLyrics),
                    lyricsTranslationNotice = noticeText,
                    fullBleedCoverArt = true,
                    reduceAnimation = true,
                    lyricsContent = { _, _ -> },
                    onDismiss = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onToggleLike = {},
                    onToggleAutoplay = {},
                    onSelectQueueIndex = {},
                    onMoveQueueItem = { _, _ -> },
                    onRemoveQueueItem = {},
                    onOpenMoreActions = {},
                )
            }
        }

        // Canvas Lyrics & Skip buttons expose explicit contentDescriptions for TalkBack/UIAutomator
        composeRule.onNodeWithContentDescription(context.getString(R.string.action_previous)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.action_next)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.player_lyrics))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Translation / romanization notice renders even while displayMode remains ORIGINAL
        composeRule.onNodeWithText(noticeText).assertIsDisplayed()
    }

    @Test
    fun queuePanel_rendersThreeTierSectionsAndSyncsRepeatAutoplayToggles() {
        val qm = QueueManager(kotlin.random.Random(7))
        val c1 = sampleSong
        val c2 = Song("c2", "Paranoid Android", listOf(ArtistRef("Radiohead")))
        val c3 = Song("c3", "Karma Police", listOf(ArtistRef("Radiohead")))
        val u1 = Song("u1", "User Queued Track", listOf(ArtistRef("Muse")))
        val a1 = Song("a1", "Autoplay Radio Pick", listOf(ArtistRef("Thom Yorke")))
        qm.setQueue(listOf(c1, c2, c3), startIndex = 0)
        qm.playNext(u1)
        qm.appendAutoplaySongs(listOf(a1))

        var autoplayOn by mutableStateOf(true)
        fun snapshot() = PlayerUiState(
            currentSong = qm.currentSong,
            queue = qm.queue,
            queueItems = qm.items,
            currentIndex = qm.currentIndex,
            isPlaying = false,
            shuffleEnabled = qm.shuffleEnabled,
            repeatMode = qm.repeatMode,
            autoplayEnabled = autoplayOn,
            playbackSourceLabel = "OK Computer",
        )
        var playerState by mutableStateOf(snapshot())
        val progress = PlaybackProgress(positionMs = 1_000L, durationMs = 299_000L)

        composeRule.setContent {
            MusicaTheme(themeMode = ThemeMode.DARK) {
                NowPlayingSheet(
                    playerState = playerState,
                    progressProvider = { progress },
                    isLiked = false,
                    fullBleedCoverArt = true,
                    reduceAnimation = true,
                    lyricsContent = { _, _ -> },
                    onDismiss = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekTo = {},
                    onToggleShuffle = {
                        qm.toggleShuffle()
                        playerState = snapshot()
                    },
                    onCycleRepeat = {
                        val prev = qm.repeatMode
                        val next = qm.cycleRepeatMode()
                        if (next == RepeatMode.ALL) {
                            qm.stashAutoplayTracks()
                        } else if (prev == RepeatMode.ALL) {
                            qm.restoreAutoplayTracks(autoplayEnabled = autoplayOn)
                        }
                        playerState = snapshot()
                    },
                    onToggleLike = {},
                    onToggleAutoplay = { enabled ->
                        autoplayOn = enabled
                        if (!enabled) {
                            qm.dropAutoplayTracks()
                            qm.clearAutoplayStash()
                        }
                        playerState = snapshot()
                    },
                    onSelectQueueIndex = {},
                    onMoveQueueItem = { _, _ -> },
                    onRemoveQueueItem = {},
                    onClearUpcomingQueue = {
                        qm.clearUserQueue()
                        playerState = snapshot()
                    },
                    onOpenMoreActions = {},
                )
            }
        }

        // Open Queue tab -> all three sections render cleanly
        composeRule.onNodeWithContentDescription(context.getString(R.string.player_queue)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.queue_next_in_queue)).assertIsDisplayed()
        composeRule.onNodeWithText("User Queued Track").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.queue_next_from, "OK Computer")).assertIsDisplayed()
        composeRule.onNodeWithText("Paranoid Android").assertIsDisplayed()

        // Tapping Clear removes ONLY USER_QUEUE, preserving CONTEXT and AUTOPLAY
        composeRule.onNodeWithText(context.getString(R.string.action_clear)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("User Queued Track").assertDoesNotExist()
        composeRule.onNodeWithText("Paranoid Android").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.player_autoplay)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Autoplay Radio Pick").performScrollTo().assertIsDisplayed()

        // Cycling Repeat OFF -> ALL stashes AutoPlay tracks and hides AutoPlay section
        composeRule.onNodeWithContentDescription(context.getString(R.string.player_repeat)).performClick()
        composeRule.waitForIdle()
        assertEquals(RepeatMode.ALL, playerState.repeatMode)
        composeRule.onNodeWithText("Autoplay Radio Pick").assertDoesNotExist()

        // Cycling Repeat ALL -> ONE restores stashed AutoPlay tracks immediately
        composeRule.onNodeWithContentDescription(context.getString(R.string.player_repeat)).performClick()
        composeRule.waitForIdle()
        assertEquals(RepeatMode.ONE, playerState.repeatMode)
        composeRule.onNodeWithText("Autoplay Radio Pick").performScrollTo().assertIsDisplayed()

        // Toggling Autoplay OFF removes AutoPlay tracks and hides section
        composeRule.onNodeWithContentDescription(context.getString(R.string.player_autoplay)).performClick()
        composeRule.waitForIdle()
        assertEquals(false, playerState.autoplayEnabled)
        assertEquals(0, playerState.queueItems.count { it.tier == QueueTier.AUTOPLAY })
        composeRule.onNodeWithText("Autoplay Radio Pick").assertDoesNotExist()

        // Toggling Shuffle reorders upcoming CONTEXT tracks
        composeRule.onNodeWithContentDescription(context.getString(R.string.action_shuffle)).performClick()
        composeRule.waitForIdle()
        assertTrue(playerState.shuffleEnabled)
        assertEquals(listOf(sampleSong.videoId, "c3", "c2"), playerState.queue.map { it.videoId })
    }
}
