package com.music.musica.playback

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import com.music.musica.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(UnstableApi::class)
class MediaNotificationAndDeepLinkTest {

    @After
    fun tearDown() {
        PlayerDeepLink.handled()
    }

    @Test
    fun deepLinkConsumeSetsPendingClearsExtraAndHandledResets() {
        PlayerDeepLink.handled()
        var extraPresent = false

        assertFalse(PlayerDeepLink.consume(null))
        assertFalse(PlayerDeepLink.consumeFlag(extraPresent) { extraPresent = false })
        assertFalse(PlayerDeepLink.pending.value)

        extraPresent = true
        assertTrue(PlayerDeepLink.consumeFlag(extraPresent) { extraPresent = false })
        assertFalse(extraPresent)
        assertTrue(PlayerDeepLink.pending.value)

        // Second consume after extra cleared is a no-op
        assertFalse(PlayerDeepLink.consumeFlag(extraPresent) { extraPresent = false })

        PlayerDeepLink.handled()
        assertFalse(PlayerDeepLink.pending.value)
    }

    @Test
    fun notificationButtonsOmitFavoriteWhenNoTrackIsLoaded() {
        val buttons = MusicaPlaybackService.mediaNotificationButtonSpecs(
            hasCurrentSong = false,
            liked = false,
            shuffleEnabled = false,
            favoriteLabel = "Favorite",
            shuffleOnLabel = "Shuffle on",
            shuffleOffLabel = "Shuffle off",
        )

        assertEquals(1, buttons.size)
        val shuffle = buttons.single()
        assertEquals(CommandButton.ICON_SHUFFLE_OFF, shuffle.media3Icon)
        assertEquals(R.drawable.ic_notification_shuffle_off, shuffle.customIconResId)
        assertEquals(MusicaSessionCommands.CMD_TOGGLE_SHUFFLE, shuffle.action)
        assertEquals("Shuffle on", shuffle.displayName)
    }

    @Test
    fun notificationButtonsReflectLikedAndShuffleStates() {
        val offButtons = MusicaPlaybackService.mediaNotificationButtonSpecs(
            hasCurrentSong = true,
            liked = false,
            shuffleEnabled = false,
            favoriteLabel = "Favorite",
            shuffleOnLabel = "Shuffle on",
            shuffleOffLabel = "Shuffle off",
        )
        assertEquals(2, offButtons.size)
        assertEquals(CommandButton.ICON_STAR_UNFILLED, offButtons[0].media3Icon)
        assertEquals(R.drawable.ic_notification_star, offButtons[0].customIconResId)
        assertEquals(MusicaSessionCommands.CMD_TOGGLE_FAVORITE, offButtons[0].action)
        assertEquals(CommandButton.ICON_SHUFFLE_OFF, offButtons[1].media3Icon)
        assertEquals(R.drawable.ic_notification_shuffle_off, offButtons[1].customIconResId)

        val onButtons = MusicaPlaybackService.mediaNotificationButtonSpecs(
            hasCurrentSong = true,
            liked = true,
            shuffleEnabled = true,
            favoriteLabel = "Favorite",
            shuffleOnLabel = "Shuffle on",
            shuffleOffLabel = "Shuffle off",
        )
        assertEquals(2, onButtons.size)
        assertEquals(CommandButton.ICON_STAR_FILLED, onButtons[0].media3Icon)
        assertEquals(R.drawable.ic_notification_star_filled, onButtons[0].customIconResId)
        assertEquals(CommandButton.ICON_SHUFFLE_ON, onButtons[1].media3Icon)
        assertEquals(R.drawable.ic_notification_shuffle, onButtons[1].customIconResId)
        assertEquals("Shuffle off", onButtons[1].displayName)
    }

    @Test
    fun sessionCommandsExposeFavoriteAndShuffleToControllers() {
        val actions = MusicaSessionCommands.ALL_COMMAND_ACTIONS.toSet()
        assertTrue(MusicaSessionCommands.CMD_TOGGLE_FAVORITE in actions)
        assertTrue(MusicaSessionCommands.CMD_TOGGLE_SHUFFLE in actions)
    }

    @Test
    fun evaluateControllerAccess_allowsSelfNotificationTrustedSystemAndRejectsSpoofedThirdPartyApps() {
        val ownPkg = "com.music.musica"
        val ownUid = 10123
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.SELF,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = ownPkg,
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = ownUid,
                ownUid = ownUid,
            ),
        )
        // Android 11+ spoofing: foreign UID claiming our own package name MUST be REJECTED!
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.REJECTED,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = ownPkg,
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10999,
                ownUid = ownUid,
                isPackageNameVerified = false,
            ),
        )
        // Genuine in-process Media3 MediaNotificationController (ownUid) -> NOTIFICATION
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.NOTIFICATION,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = ownPkg,
                ownPackage = ownPkg,
                isMediaNotificationController = true,
                uid = ownUid,
                ownUid = ownUid,
            ),
        )
        // Spoofed MediaNotificationController hint from foreign UID MUST be REJECTED!
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.REJECTED,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = ownPkg,
                ownPackage = ownPkg,
                isMediaNotificationController = true,
                uid = 10999,
                ownUid = ownUid,
                isPackageNameVerified = false,
            ),
        )
        // Verified system package is allowed; unverified or non-system spoofed package MUST be REJECTED!
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.TRUSTED_SYSTEM,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.android.bluetooth",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 1002,
                ownUid = ownUid,
                isPackageNameVerified = true,
                isSystemApp = true,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.REJECTED,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.samsung.android.app.watchmanager",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10999,
                ownUid = ownUid,
                isPackageNameVerified = true,
                isSystemApp = false,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.REJECTED,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.android.bluetooth",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10999,
                ownUid = ownUid,
                isPackageNameVerified = false,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.TRUSTED_SYSTEM,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "android",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = android.os.Process.SYSTEM_UID,
                ownUid = ownUid,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.TRUSTED_SYSTEM,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.oem.watch.companion",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10444,
                ownUid = ownUid,
                isTrusted = true,
            ),
        )
        // Verified Android Auto / companion allowed; unverified spoofing MUST be REJECTED!
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.TRUSTED_SYSTEM,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.android.car.media",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10555,
                ownUid = ownUid,
                isAutomotive = true,
                isPackageNameVerified = true,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.REJECTED,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.android.car.media",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10999,
                ownUid = ownUid,
                isAutomotive = true,
                isPackageNameVerified = false,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.TRUSTED_SYSTEM,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.google.android.projection.gearhead",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10666,
                ownUid = ownUid,
                isAutoCompanion = true,
                isPackageNameVerified = true,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.REJECTED,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.google.android.projection.gearhead",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10999,
                ownUid = ownUid,
                isAutoCompanion = true,
                isPackageNameVerified = false,
            ),
        )
        // API 26-27 legacy null-caller framework dispatch allowed; rejected on API 28+
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.TRUSTED_SYSTEM,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "android.media.session.MediaController",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = -1,
                ownUid = ownUid,
                sdkInt = 27,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.REJECTED,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "android.media.session.MediaController",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = -1,
                ownUid = ownUid,
                sdkInt = 28,
            ),
        )
        assertEquals(
            MusicaPlaybackService.Companion.ControllerAccess.REJECTED,
            MusicaPlaybackService.evaluateControllerAccess(
                controllerPackage = "com.evil.rogueapp",
                ownPackage = ownPkg,
                isMediaNotificationController = false,
                uid = 10999,
                ownUid = ownUid,
            ),
        )
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mediaButtonReceiver_allowsFgsOnlyWhenSnapshotExistsAndNoPendingAccountClear() {
        val snapshotFile = File(tempFolder.root, "last_played.json")

        assertFalse(
            "Missing snapshot must block cold-start FGS launch",
            MusicaMediaButtonReceiver.hasPlayableResumptionState(snapshotFile, hasPendingAccountClear = false),
        )

        snapshotFile.writeText("")
        assertFalse(
            "Empty snapshot file must block cold-start FGS launch",
            MusicaMediaButtonReceiver.hasPlayableResumptionState(snapshotFile, hasPendingAccountClear = false),
        )

        snapshotFile.writeText("""{"queue":[{"videoId":"v1","title":"Song"}]}""")
        assertFalse(
            "Pending account clear must block cold-start FGS launch even with snapshot",
            MusicaMediaButtonReceiver.hasPlayableResumptionState(snapshotFile, hasPendingAccountClear = true),
        )

        assertTrue(
            "Non-empty snapshot without pending account clear allows resumption",
            MusicaMediaButtonReceiver.hasPlayableResumptionState(snapshotFile, hasPendingAccountClear = false),
        )
    }

    @Test
    fun shouldKeepServiceAliveOnTaskRemoved_preservesPlayingBufferingAndTransientFocusLoss() {
        assertTrue(
            MusicaPlaybackService.shouldKeepServiceAliveOnTaskRemoved(
                isPlaybackOngoing = true,
                isPlaying = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                mediaItemCount = 1,
            ),
        )
        assertTrue(
            MusicaPlaybackService.shouldKeepServiceAliveOnTaskRemoved(
                isPlaybackOngoing = true,
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                mediaItemCount = 1,
            ),
        )
        assertTrue(
            "Transient audio focus loss (call/nav prompt) must keep foreground playback alive on swipe",
            MusicaPlaybackService.shouldKeepServiceAliveOnTaskRemoved(
                isPlaybackOngoing = true,
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS,
                mediaItemCount = 1,
            ),
        )
        assertFalse(
            "Paused playback must stop service on swipe",
            MusicaPlaybackService.shouldKeepServiceAliveOnTaskRemoved(
                isPlaybackOngoing = true,
                isPlaying = false,
                playWhenReady = false,
                playbackState = Player.STATE_READY,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                mediaItemCount = 1,
            ),
        )
        assertFalse(
            "Non-ongoing service must stop on swipe",
            MusicaPlaybackService.shouldKeepServiceAliveOnTaskRemoved(
                isPlaybackOngoing = false,
                isPlaying = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                mediaItemCount = 1,
            ),
        )
        assertFalse(
            "Empty queue must stop on swipe",
            MusicaPlaybackService.shouldKeepServiceAliveOnTaskRemoved(
                isPlaybackOngoing = true,
                isPlaying = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                mediaItemCount = 0,
            ),
        )
    }
}
