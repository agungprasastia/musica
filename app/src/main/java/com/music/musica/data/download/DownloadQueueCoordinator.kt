package com.music.musica.data.download

import com.music.musica.core.model.DownloadState
import com.music.musica.core.model.Song

data class DownloadedCollectionGroup(
    val collectionId: String?,
    val title: String,
    val artworkUrl: String?,
    val items: List<DownloadedTrackItem>,
) {
    val completedSongs: List<Song>
        get() = items.filter { it.state == DownloadState.COMPLETED }.map { it.song }

    val totalSizeBytes: Long
        get() = items.sumOf { it.fileSizeBytes.coerceAtLeast(0L) }

    val activeCount: Int
        get() = items.count { it.state == DownloadState.QUEUED || it.state == DownloadState.DOWNLOADING }

    val failedCount: Int
        get() = items.count { it.state == DownloadState.FAILED }
}

/**
 * Lightweight grouping helper for [DownloadsScreen] collection tabs.
 * Live download state is owned exclusively by [DownloadStateEngine] and [DownloadRepository].
 */
object DownloadQueueCoordinator {
    fun groupByCollection(
        items: List<DownloadedTrackItem>,
        singlesTitle: String,
    ): List<DownloadedCollectionGroup> {
        if (items.isEmpty()) return emptyList()
        val grouped = linkedMapOf<String?, MutableList<DownloadedTrackItem>>()
        items.forEach { item ->
            val key = item.collectionId?.takeIf { it.isNotBlank() }
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }
        val named = grouped.entries
            .filter { it.key != null }
            .map { (id, list) ->
                val title = list.firstNotNullOfOrNull { it.collectionTitle?.takeIf { t -> t.isNotBlank() } }
                    ?: singlesTitle
                DownloadedCollectionGroup(
                    collectionId = id,
                    title = title,
                    artworkUrl = list.firstNotNullOfOrNull { it.song.thumbnailUrl },
                    items = list,
                )
            }
        val singles = grouped[null]?.takeIf { it.isNotEmpty() }?.let { list ->
            DownloadedCollectionGroup(
                collectionId = null,
                title = singlesTitle,
                artworkUrl = list.firstNotNullOfOrNull { it.song.thumbnailUrl },
                items = list,
            )
        }
        return if (singles != null) named + singles else named
    }
}
