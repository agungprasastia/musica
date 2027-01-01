package com.music.musica.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.musica.R
import com.music.musica.core.database.SearchHistoryEntity
import com.music.musica.core.database.SearchHistoryKind
import com.music.musica.core.model.SearchFilter
import com.music.musica.core.model.ShelfItem
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.ui.components.AnimatedPlayingBars
import com.music.musica.ui.components.ArtworkImage
import com.music.musica.ui.components.PillSegmentedControl
import com.music.musica.ui.components.ROW_DIVIDER_INSET
import com.music.musica.ui.components.SongListSkeleton
import com.music.musica.ui.components.SongRow
import com.music.musica.ui.components.SwipeToQueueBox
import com.music.musica.ui.components.glassCard
import com.music.musica.ui.components.glassContentColor
import com.music.musica.ui.components.lightweightGlass
import dev.chrisbanes.haze.HazeState

/**
 * Musica SearchScreen featuring:
 * - Bold 34sp displayLarge title + crisp 46dp iOS SearchField
 * - Spring-animated PillSegmentedControl filter bar (no red M3 FilterChips)
 * - Clickable NorthWest query-fill arrows on suggestions
 * - Promoted TopResultCard (72dp art + Play & Queue buttons) + grouped ALL sections with inset dividers
 * - Shimmer SongListSkeleton (circular for Artists) + SwipeToQueueBox on all tracks
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(
    query: String,
    filter: SearchFilter,
    suggestions: List<String>,
    typeaheadItems: List<ShelfItem> = emptyList(),
    recentItems: List<SearchHistoryEntity>,
    results: UiState<List<ShelfItem>>?,
    hasMore: Boolean = false,
    isLoadingMore: Boolean = false,
    loadMoreError: String? = null,
    activeVideoId: String?,
    isPlaying: Boolean = false,
    downloadedIds: Set<String>,
    @Suppress("UNUSED_PARAMETER") hazeState: HazeState,
    @Suppress("UNUSED_PARAMETER") frostedGlassEnabled: Boolean,
    reduceAnimation: Boolean,
    bottomPadding: Dp,
    listState: LazyListState = rememberLazyListState(),
    onQueryChange: (String) -> Unit,
    onSubmitQuery: (String) -> Unit,
    onLoadMore: () -> Unit = {},
    onFilterSelect: (SearchFilter) -> Unit,
    onClearRecent: () -> Unit,
    onDeleteRecent: (String) -> Unit,
    onRecentClick: (SearchHistoryEntity) -> Unit,
    onItemClick: (ShelfItem) -> Unit,
    onPlayBrowse: ((ShelfItem) -> Unit)? = null,
    onBrowseLongClick: ((ShelfItem) -> Unit)? = null,
    onSongMore: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val currentLoadingMore by rememberUpdatedState(isLoadingMore)
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    val queryState = rememberTextFieldState(initialText = query)
    val latestQuery by rememberUpdatedState(query)
    val latestOnQueryChange by rememberUpdatedState(onQueryChange)
    val dismissSearchKeyboard: () -> Unit = {
        focusManager.clearFocus()
        keyboard?.hide()
    }
    val submitNormalized: (String) -> Unit = { raw ->
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty()) {
            if (queryState.text.toString() != trimmed) {
                queryState.setTextAndPlaceCursorAtEnd(trimmed)
            }
            dismissSearchKeyboard()
            onSubmitQuery(trimmed)
        }
    }
    LaunchedEffect(query) {
        if (queryState.text.toString() != query) {
            queryState.setTextAndPlaceCursorAtEnd(query)
        }
    }
    LaunchedEffect(queryState) {
        snapshotFlow { queryState.text.toString() }
            .distinctUntilChanged()
            .collect { text ->
                val semanticallySame = text == latestQuery ||
                    (text.isNotEmpty() && text.trim() == latestQuery.trim())
                if (!semanticallySame) {
                    latestOnQueryChange(text)
                }
            }
    }
    val isLoadingResults = results is UiState.Loading
    LaunchedEffect(filter, isLoadingResults) {
        if (isLoadingResults || results != null) {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(0)
            }
        }
    }
    LaunchedEffect(listState, hasMore, isLoadingMore, loadMoreError, query, filter) {
        if (!hasMore || isLoadingMore || loadMoreError != null) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            val nearEnd = layout.totalItemsCount > 0 && lastVisible >= layout.totalItemsCount - 5
            nearEnd to layout.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (nearEnd, _) ->
                if (nearEnd && !currentLoadingMore) currentOnLoadMore()
            }
    }
    val filterOptions = listOf(
        stringResource(R.string.search_filter_all),
        stringResource(R.string.search_filter_songs),
        stringResource(R.string.search_filter_albums),
        stringResource(R.string.search_filter_artists),
        stringResource(R.string.search_filter_playlists),
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            Text(
                text = stringResource(R.string.tab_search),
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
            )

            // Liquid Glass Capsule SearchField
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(48.dp)
                    .lightweightGlass(RoundedCornerShape(percent = 50))
                    .padding(start = 6.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { submitNormalized(queryState.text.toString()) },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.tab_search),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(2.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (queryState.text.isEmpty()) {
                        Text(
                            text = stringResource(R.string.search_placeholder),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        state = queryState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        onKeyboardAction = { submitNormalized(queryState.text.toString()) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (queryState.text.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            queryState.clearText()
                            onQueryChange("")
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_clear),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    Spacer(Modifier.width(10.dp))
                }
            }

            Spacer(Modifier.height(10.dp))

            if (results != null) {
                PillSegmentedControl(
                    options = filterOptions,
                    selectedIndex = SearchFilter.entries.indexOf(filter).coerceAtLeast(0),
                    onSelect = { idx -> onFilterSelect(SearchFilter.entries[idx]) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(8.dp))
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 6.dp, bottom = bottomPadding + 22.dp),
            ) {
                if (results == null) {
                    if (query.isNotBlank() && (suggestions.isNotEmpty() || typeaheadItems.isNotEmpty())) {
                        val compactSuggestions = suggestions.take(3)
                        itemsIndexed(compactSuggestions, key = { idx, s -> "sug_${idx}_$s" }) { idx, suggestion ->
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            dismissSearchKeyboard()
                                            onSubmitQuery(suggestion)
                                        }
                                        .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = suggestion,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = { onQueryChange(suggestion) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.NorthWest,
                                            contentDescription = suggestion,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                if (idx < compactSuggestions.lastIndex || typeaheadItems.isNotEmpty()) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 50.dp, end = 16.dp),
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                    )
                                }
                            }
                        }

                        if (typeaheadItems.isNotEmpty()) {
                            itemsIndexed(
                                typeaheadItems,
                                key = { idx, item -> "typeahead_${idx}_${item.id}_${item::class.simpleName}" },
                            ) { idx, item ->
                                when (item) {
                                    is ShelfItem.Track -> TypeaheadTrackRow(
                                        song = item.song,
                                        isActive = item.song.videoId == activeVideoId,
                                        isPlaying = isPlaying,
                                        reduceAnimation = reduceAnimation,
                                        showDivider = idx < typeaheadItems.lastIndex,
                                        onClick = {
                                            dismissSearchKeyboard()
                                            onItemClick(item)
                                        },
                                        onLongClick = { onSongMore(item.song) },
                                        onPlayNext = { onPlayNext(item.song) },
                                        onAddToQueue = { onAddToQueue(item.song) },
                                    )
                                    else -> SearchBrowseRow(
                                        item = item,
                                        showDivider = idx < typeaheadItems.lastIndex,
                                        onClick = {
                                            dismissSearchKeyboard()
                                            onItemClick(item)
                                        },
                                        onLongClick = onBrowseLongClick?.let { menu -> { menu(item) } },
                                    )
                                }
                            }
                        }
                    } else if (query.isBlank() && recentItems.isNotEmpty()) {
                        item(key = "recent_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.search_recent),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(onClick = onClearRecent) {
                                    Text(
                                        text = stringResource(R.string.search_clear_history),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                        itemsIndexed(recentItems, key = { _, entity -> "recent_${entity.id}" }) { idx, entity ->
                            if (entity.kind == SearchHistoryKind.QUERY) {
                                Column {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                dismissSearchKeyboard()
                                                onRecentClick(entity)
                                            }
                                            .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.History,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(14.dp))
                                        Text(
                                            text = entity.title,
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(onClick = { onDeleteRecent(entity.id) }) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = stringResource(R.string.action_delete),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                    if (idx < recentItems.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 50.dp, end = 16.dp),
                                            thickness = 0.5.dp,
                                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                        )
                                    }
                                }
                            } else {
                                val song = remember(entity) { entity.toSongOrNull() }
                                val shelfItem = remember(entity) { entity.toShelfItemOrNull() }
                                RecentSearchEntityRow(
                                    entity = entity,
                                    isCurrent = entity.kind == SearchHistoryKind.TRACK && entity.id == activeVideoId,
                                    isPlaying = isPlaying,
                                    reduceAnimation = reduceAnimation,
                                    showDivider = idx < recentItems.lastIndex,
                                    onClick = {
                                        dismissSearchKeyboard()
                                        onRecentClick(entity)
                                    },
                                    onLongClick = when {
                                        song != null -> ({ onSongMore(song) })
                                        shelfItem != null && onBrowseLongClick != null -> ({ onBrowseLongClick(shelfItem) })
                                        else -> null
                                    },
                                    onRemove = { onDeleteRecent(entity.id) },
                                    onPlayNext = song?.let { s -> { onPlayNext(s) } },
                                    onAddToQueue = song?.let { s -> { onAddToQueue(s) } },
                                )
                            }
                        }
                    }
                } else {
                    when (results) {
                        is UiState.Loading -> {
                            item(key = "search_skeleton") {
                                SongListSkeleton(
                                    count = 9,
                                    circular = filter == SearchFilter.ARTISTS,
                                    reduceAnimation = reduceAnimation,
                                )
                            }
                        }

                        is UiState.Error -> {
                            item(key = "search_err") {
                                ErrorStateCard(
                                    message = results.message.ifBlank { stringResource(R.string.state_error_generic) },
                                    onRetry = { onSubmitQuery(query) },
                                )
                            }
                        }

                        is UiState.Success -> {
                            if (results.data.isEmpty()) {
                                item(key = "search_empty") {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.search_no_results, query),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            } else if (filter == SearchFilter.ALL) {
                                val topResult = results.data.first()
                                val rest = results.data.drop(1)
                                val tracks = rest.filterIsInstance<ShelfItem.Track>()
                                val artists = rest.filterIsInstance<ShelfItem.Artist>()
                                val albums = rest.filterIsInstance<ShelfItem.Album>()
                                val playlists = rest.filterIsInstance<ShelfItem.Playlist>()

                                item(key = "top_result") {
                                    TopResultCard(
                                        item = topResult,
                                        onClick = { onItemClick(topResult) },
                                        onPlayClick = {
                                            when (topResult) {
                                                is ShelfItem.Track -> onItemClick(topResult)
                                                else -> onPlayBrowse?.invoke(topResult) ?: onItemClick(topResult)
                                            }
                                        },
                                        onLongClick = when (topResult) {
                                            is ShelfItem.Track -> {
                                                { onSongMore(topResult.song) }
                                            }
                                            else -> onBrowseLongClick?.let { handler -> { handler(topResult) } }
                                        },
                                        onQueue = (topResult as? ShelfItem.Track)?.let { t -> { onAddToQueue(t.song) } },
                                    )
                                }

                                if (tracks.isNotEmpty()) {
                                    item(key = "sec_songs_hdr") {
                                        SearchSectionHeader(stringResource(R.string.search_filter_songs))
                                    }
                                    itemsIndexed(tracks, key = { i, t -> "tr_${i}_${t.id}" }) { idx, track ->
                                        SongRow(
                                            song = track.song,
                                            isActive = track.song.videoId == activeVideoId,
                                            isPlaying = isPlaying,
                                            isDownloaded = track.song.videoId in downloadedIds,
                                            showDivider = idx < tracks.lastIndex,
                                            onClick = { onItemClick(track) },
                                            onMoreClick = { onSongMore(track.song) },
                                            onPlayNext = { onPlayNext(track.song) },
                                            onAddToQueue = { onAddToQueue(track.song) },
                                        )
                                    }
                                }

                                if (artists.isNotEmpty()) {
                                    item(key = "sec_artists_hdr") {
                                        SearchSectionHeader(stringResource(R.string.search_filter_artists))
                                    }
                                    itemsIndexed(artists, key = { i, a -> "ar_${i}_${a.id}" }) { idx, artist ->
                                        SearchBrowseRow(
                                            item = artist,
                                            showDivider = idx < artists.lastIndex,
                                            onClick = { onItemClick(artist) },
                                            onLongClick = onBrowseLongClick?.let { handler -> { handler(artist) } },
                                        )
                                    }
                                }

                                if (albums.isNotEmpty()) {
                                    item(key = "sec_albums_hdr") {
                                        SearchSectionHeader(stringResource(R.string.search_filter_albums))
                                    }
                                    itemsIndexed(albums, key = { i, al -> "al_${i}_${al.id}" }) { idx, album ->
                                        SearchBrowseRow(
                                            item = album,
                                            showDivider = idx < albums.lastIndex,
                                            onClick = { onItemClick(album) },
                                            onLongClick = onBrowseLongClick?.let { handler -> { handler(album) } },
                                        )
                                    }
                                }

                                if (playlists.isNotEmpty()) {
                                    item(key = "sec_playlists_hdr") {
                                        SearchSectionHeader(stringResource(R.string.search_filter_playlists))
                                    }
                                    itemsIndexed(playlists, key = { i, pl -> "pl_${i}_${pl.id}" }) { idx, pl ->
                                        SearchBrowseRow(
                                            item = pl,
                                            showDivider = idx < playlists.lastIndex,
                                            onClick = { onItemClick(pl) },
                                            onLongClick = onBrowseLongClick?.let { handler -> { handler(pl) } },
                                        )
                                    }
                                }
                            } else {
                                itemsIndexed(
                                    items = results.data,
                                    key = { idx, it -> "res_${idx}_${it.id}_${it::class.simpleName}" },
                                ) { idx, item ->
                                    when (item) {
                                        is ShelfItem.Track -> SongRow(
                                            song = item.song,
                                            isActive = item.song.videoId == activeVideoId,
                                            isPlaying = isPlaying,
                                            isDownloaded = item.song.videoId in downloadedIds,
                                            showDivider = idx < results.data.lastIndex,
                                            onClick = { onItemClick(item) },
                                            onMoreClick = { onSongMore(item.song) },
                                            onPlayNext = { onPlayNext(item.song) },
                                            onAddToQueue = { onAddToQueue(item.song) },
                                        )

                                        else -> SearchBrowseRow(
                                            item = item,
                                            showDivider = idx < results.data.lastIndex,
                                            onClick = { onItemClick(item) },
                                            onLongClick = onBrowseLongClick?.let { handler -> { handler(item) } },
                                        )
                                    }
                                }
                            }

                            if (hasMore || isLoadingMore || loadMoreError != null) {
                                item(key = "search_load_more") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 18.dp, horizontal = 16.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (loadMoreError != null && !isLoadingMore) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                Text(
                                                    text = loadMoreError.ifBlank {
                                                        stringResource(R.string.pagination_load_more_failed)
                                                    },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .lightweightGlass(RoundedCornerShape(percent = 50))
                                                        .clickable(onClick = onLoadMore)
                                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.action_retry),
                                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                            }
                                        } else {
                                            CircularProgressIndicator(
                                                color = MaterialTheme.colorScheme.primary,
                                                strokeWidth = 2.5.dp,
                                                modifier = Modifier.size(24.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.background,
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopResultCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onPlayClick: () -> Unit = onClick,
    onLongClick: (() -> Unit)? = null,
    onQueue: (() -> Unit)?,
) {
    val haptics = LocalHapticFeedback.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .glassCard(RoundedCornerShape(20.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick?.let { menu ->
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu()
                    }
                },
            )
            .padding(14.dp),
    ) {
        Text(
            text = stringResource(R.string.search_top_result),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ArtworkImage(
                url = item.thumbnailUrl,
                contentDescription = item.title,
                size = 72.dp,
                cornerRadius = 12.dp,
                circle = item is ShelfItem.Artist,
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!item.subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = item.subtitle.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onPlayClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                shape = RoundedCornerShape(percent = 50),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.action_play),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onQueue != null) {
                val fg = glassContentColor()
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .clickable(role = Role.Button, onClick = onQueue),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .lightweightGlass(RoundedCornerShape(percent = 50))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = null,
                            tint = fg,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.menu_add_to_queue),
                            style = MaterialTheme.typography.labelLarge,
                            color = fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchBrowseRow(
    item: ShelfItem,
    showDivider: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick?.let { menu ->
                        {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            menu()
                        }
                    },
                )
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkImage(
                url = item.thumbnailUrl,
                contentDescription = item.title,
                size = 54.dp,
                cornerRadius = 10.dp,
                circle = item is ShelfItem.Artist,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!item.subtitle.isNullOrBlank()) {
                    Text(
                        text = item.subtitle.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = ROW_DIVIDER_INSET, end = 16.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
            )
        }
    }
}

/**
 * Live typeahead track row shown beneath compact text suggestions while typing.
 * Tap plays immediately and saves the track to Recent Searches; swipe queues it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TypeaheadTrackRow(
    song: Song,
    isActive: Boolean,
    isPlaying: Boolean,
    reduceAnimation: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Column(modifier = Modifier.fillMaxWidth()) {
        SwipeToQueueBox(
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongClick()
                        },
                    )
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.size(54.dp), contentAlignment = Alignment.Center) {
                    ArtworkImage(
                        url = song.thumbnailUrl,
                        contentDescription = song.title,
                        size = 54.dp,
                        cornerRadius = 10.dp,
                    )
                    if (isActive) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.Black.copy(alpha = 0.42f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isPlaying && !reduceAnimation) {
                                AnimatedPlayingBars(
                                    modifier = Modifier.size(20.dp),
                                    isPlaying = true,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = buildString {
                        append(stringResource(R.string.search_entity_song))
                        if (song.artistText.isNotBlank()) {
                            append(" · ")
                            append(song.artistText)
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = ROW_DIVIDER_INSET, end = 16.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
            )
        }
    }
}

/**
 * Rich entity row in Recent Searches: real cover art (circular for Artists, rounded square
 * for Tracks/Albums/Playlists), title, localized subtitle, swipe-to-queue for tracks,
 * long-press context menu, and a crisp trailing remove button.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentSearchEntityRow(
    entity: SearchHistoryEntity,
    isCurrent: Boolean,
    isPlaying: Boolean,
    reduceAnimation: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onRemove: () -> Unit,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val isArtist = entity.kind == SearchHistoryKind.ARTIST
    val subtitleText = when (entity.kind) {
        SearchHistoryKind.TRACK -> {
            val typeLabel = stringResource(R.string.search_entity_song)
            if (entity.subtitle.isNotBlank()) "$typeLabel · ${entity.subtitle}" else typeLabel
        }
        SearchHistoryKind.ALBUM -> entity.subtitle.ifBlank { stringResource(R.string.search_entity_album) }
        SearchHistoryKind.ARTIST -> entity.subtitle.ifBlank { stringResource(R.string.search_entity_artist) }
        SearchHistoryKind.PLAYLIST -> entity.subtitle.ifBlank { stringResource(R.string.search_entity_playlist) }
        SearchHistoryKind.QUERY -> entity.subtitle
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SwipeToQueueBox(
            enabled = onPlayNext != null || onAddToQueue != null,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = onLongClick?.let { menu ->
                            {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menu()
                            }
                        },
                    )
                    .padding(start = 16.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.size(54.dp), contentAlignment = Alignment.Center) {
                    ArtworkImage(
                        url = entity.thumbnailUrl,
                        contentDescription = entity.title,
                        size = 54.dp,
                        cornerRadius = 10.dp,
                        circle = isArtist,
                    )
                    if (isCurrent) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clip(if (isArtist) CircleShape else RoundedCornerShape(10.dp))
                                .background(Color.Black.copy(alpha = 0.42f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isPlaying && !reduceAnimation) {
                                AnimatedPlayingBars(
                                    modifier = Modifier.size(20.dp),
                                    isPlaying = true,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entity.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitleText.isNotBlank()) {
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onRemove),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = ROW_DIVIDER_INSET, end = 16.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
            )
        }
    }
}
