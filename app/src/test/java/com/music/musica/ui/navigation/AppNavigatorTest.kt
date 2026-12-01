package com.music.musica.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigatorTest {

    @Test
    fun unifiedStack_interleavesUtilityRoutesAndDetailsInStrictLifoOrder() {
        val poppedDetails = mutableListOf<Long>()
        val nav = AppNavigator(
            onDetailPopped = { poppedDetails += it.entryId },
        )

        val album = AppRoute.Detail(entryId = 1L, browseId = "album_1")
        val artist = AppRoute.Detail(entryId = 2L, browseId = "artist_2")

        nav.push(album)
        assertEquals(album, nav.currentRoute())

        nav.push(AppRoute.Settings)
        assertEquals(AppRoute.Settings, nav.currentRoute())

        nav.push(artist)
        assertEquals(artist, nav.currentRoute())

        assertTrue(nav.pop()) // pops artist
        assertEquals(listOf(2L), poppedDetails)
        assertEquals(AppRoute.Settings, nav.currentRoute())

        assertTrue(nav.pop()) // pops Settings
        assertEquals(album, nav.currentRoute())

        assertTrue(nav.pop()) // pops album
        assertEquals(listOf(2L, 1L), poppedDetails)
        assertNull(nav.currentRoute())
        assertFalse(nav.pop())
    }

    @Test
    fun pushDeduplicatesConsecutiveSameRouteAndRemoveDetailsMatchingCleansDeletedPlaylists() {
        var cleared = false
        val popped = mutableListOf<String>()
        val nav = AppNavigator(
            onDetailPopped = { popped += it.browseId },
            onCleared = { cleared = true },
        )

        nav.push(AppRoute.Detail(entryId = 1L, browseId = "local_pl_1", isLocalPlaylist = true))
        nav.push(AppRoute.Detail(entryId = 2L, browseId = "local_pl_1", isLocalPlaylist = true))
        assertEquals(1, nav.entries.size)

        nav.push(AppRoute.Settings)
        nav.push(AppRoute.Settings)
        assertEquals(2, nav.entries.size)

        val removed = nav.removeDetailsMatching { it.browseId == "local_pl_1" }
        assertEquals(1, removed.size)
        assertEquals(listOf("local_pl_1"), popped)
        assertEquals(AppRoute.Settings, nav.currentRoute())

        nav.clear()
        assertTrue(cleared)
        assertTrue(nav.isEmpty)
        assertNull(nav.currentRoute())
    }

    @Test
    fun destinationsTrackDepthAndPreviousDestinationForPredictiveBack() {
        val nav = AppNavigator()
        assertEquals(AppDestination.Tab(2), nav.currentDestination(selectedTab = 2))
        assertEquals(0, nav.currentDestination(selectedTab = 2).depth)
        assertNull(nav.previousDestination(selectedTab = 2))

        nav.push(AppRoute.Settings)
        val settingsDest = nav.currentDestination(selectedTab = 2)
        assertTrue(settingsDest is AppDestination.Route)
        assertEquals(1, settingsDest.depth)
        assertEquals(AppDestination.Tab(2), nav.previousDestination(selectedTab = 2))

        nav.push(AppRoute.Equalizer)
        val eqDest = nav.currentDestination(selectedTab = 2)
        assertEquals(2, eqDest.depth)
        assertEquals(settingsDest.key, nav.previousDestination(selectedTab = 2)?.key)

        assertTrue(nav.pop())
        assertEquals(settingsDest.key, nav.currentDestination(selectedTab = 2).key)
    }
}
