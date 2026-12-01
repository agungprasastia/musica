package com.music.musica.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import com.music.musica.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
