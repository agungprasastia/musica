package com.music.musica.ui.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf

sealed interface AppRoute {
    data object Settings : AppRoute
    data object Equalizer : AppRoute
    data object EqualizerPresets : AppRoute
    data object History : AppRoute
    data object Replay : AppRoute
    data object Downloads : AppRoute
    data object YtLogin : AppRoute

    /**
     * Unified release, artist, playlist, or mood detail route living directly on [AppNavigator]'s
     * single back stack alongside utility/modal screens.
     */
    data class Detail(
        val entryId: Long,
        val browseId: String,
        val params: String? = null,
        val isLocalPlaylist: Boolean = false,
    ) : AppRoute
}

data class RouteEntry(
    val id: Long,
    val route: AppRoute,
)

/**
 * Unified destination descriptor for [androidx.compose.animation.AnimatedContent] and Predictive Back:
 * [depth] distinguishes push (`target.depth > initial.depth`), pop (`target.depth < initial.depth`),
 * and root tab swaps (`depth == 0`).
 */
sealed interface AppDestination {
    val key: String
    val depth: Int

    data class Tab(val index: Int) : AppDestination {
        override val key: String get() = "tab:$index"
        override val depth: Int get() = 0
    }

    data class Route(val entry: RouteEntry, override val depth: Int) : AppDestination {
        override val key: String get() = "route:${entry.id}"
    }
}

/**
 * Single unified LIFO back stack for all full-screen destinations: utility screens ([AppRoute.Settings],
 * [AppRoute.Equalizer], [AppRoute.History], [AppRoute.Replay], [AppRoute.Downloads], [AppRoute.YtLogin])
 * and release/artist/playlist detail pages ([AppRoute.Detail]).
 */
@Stable
class AppNavigator(
    private val onDetailPopped: (AppRoute.Detail) -> Unit = {},
    private val onCleared: () -> Unit = {},
) {
    private val stack = mutableStateListOf<RouteEntry>()
    private var nextId = 1L

    val entries: List<RouteEntry> get() = stack

    val isEmpty: Boolean get() = stack.isEmpty()

    fun currentRoute(): AppRoute? = stack.lastOrNull()?.route

    fun currentDestination(selectedTab: Int): AppDestination {
        val top = stack.lastOrNull() ?: return AppDestination.Tab(selectedTab)
        return AppDestination.Route(entry = top, depth = stack.size)
    }

    fun previousDestination(selectedTab: Int): AppDestination? {
        if (stack.isEmpty()) return null
        if (stack.size == 1) return AppDestination.Tab(selectedTab)
        return AppDestination.Route(entry = stack[stack.lastIndex - 1], depth = stack.size - 1)
    }

    fun push(route: AppRoute) {
        val top = currentRoute()
        if (top == route) return
        if (top is AppRoute.Detail && route is AppRoute.Detail &&
            top.browseId == route.browseId &&
            top.params == route.params &&
            top.isLocalPlaylist == route.isLocalPlaylist
        ) {
            return
        }
        stack += RouteEntry(id = nextId++, route = route)
    }

    fun pop(): Boolean {
        if (stack.isEmpty()) return false
        val removed = stack.removeAt(stack.lastIndex).route
        if (removed is AppRoute.Detail) {
            onDetailPopped(removed)
        }
        return true
    }

    fun removeDetailsMatching(predicate: (AppRoute.Detail) -> Boolean): List<AppRoute.Detail> {
        val removed = mutableListOf<AppRoute.Detail>()
        val iterator = stack.listIterator()
        while (iterator.hasNext()) {
            val route = iterator.next().route
            if (route is AppRoute.Detail && predicate(route)) {
                iterator.remove()
                removed += route
            }
        }
        removed.forEach(onDetailPopped)
        return removed
    }

    fun clear() {
        if (stack.isEmpty()) return
        stack.clear()
        onCleared()
    }
}
