package com.music.musica.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.musica.R
import com.music.musica.core.model.Song
import com.music.musica.core.model.UiState
import com.music.musica.data.lyrics.LyricLine
import com.music.musica.data.lyrics.LyricsResult
import com.music.musica.data.lyrics.SyncedLyricsParser
import kotlinx.coroutines.delay
import kotlin.math.abs

private const val UNAVAILABLE_FADE_MS = 5_000L
internal val LYRIC_STRIP_HEIGHT = 48.dp

private sealed interface LyricStripUi {
    data class Loading(val line: String) : LyricStripUi
    data object Unavailable : LyricStripUi
    data object Unsynced : LyricStripUi
    data class Intro(val line: String) : LyricStripUi
    data object Instrumental : LyricStripUi
    data class ActiveLine(val line: LyricLine) : LyricStripUi
    data object Hidden : LyricStripUi
}

/**
 * Fixed-height live lyrics preview strip above the scrubber, morphing into the clickable provider
 * status link when [NowPlayingTab.LYRICS] is active.
 */
@Composable
internal fun CurrentLyricStrip(
    song: Song,
    activeTab: NowPlayingTab,
    lyricsState: UiState<LyricsResult?>,
    lyricsTranslationNotice: String?,
    showPreviewStrip: Boolean,
    clock: MutableLongState,
    reduceAnimation: Boolean,
    onOpenLyrics: () -> Unit,
    onOpenProviders: () -> Unit,
) {
    val resources = LocalResources.current
    val loadingLines = remember(resources) { resources.getStringArray(R.array.lyrics_loading_lines) }
    val introLines = remember(resources) { resources.getStringArray(R.array.lyrics_intro_lines) }

    val trackSeed = remember(song.videoId) { abs(song.videoId.hashCode()) }
    val loadingLine = loadingLines[trackSeed % loadingLines.size.coerceAtLeast(1)]
    val introLine = introLines[(trackSeed / 7) % introLines.size.coerceAtLeast(1)]

    val lyricsData = (lyricsState as? UiState.Success)?.data

    // In LYRICS tab, the fixed slot transforms into the clickable underlined provider/status link
    if (activeTab == NowPlayingTab.LYRICS) {
        val showingNotice = !lyricsTranslationNotice.isNullOrBlank()
        val statusText = when {
            showingNotice -> lyricsTranslationNotice
            lyricsState is UiState.Loading -> loadingLine
            lyricsData != null && lyricsData.lines.isNotEmpty() ->
                stringResource(R.string.player_lyrics_by, lyricsData.source.displayName)
            else -> stringResource(R.string.player_lyrics_none_found)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LYRIC_STRIP_HEIGHT),
            contentAlignment = Alignment.BottomStart,
        ) {
            Box(
                modifier = Modifier
                    .heightIn(min = LYRIC_STRIP_HEIGHT)
                    .clip(RoundedCornerShape(8.dp))
                    .then(
                        if (!showingNotice) {
                            Modifier.clickable(role = Role.Button, onClick = onOpenProviders)
                        } else {
                            Modifier
                        },
                    )
                    .padding(end = 8.dp, bottom = 2.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        textDecoration = if (!showingNotice && lyricsState !is UiState.Loading) {
                            TextDecoration.Underline
                        } else {
                            TextDecoration.None
                        },
                    ),
                    color = Color.White.copy(alpha = if (showingNotice) 0.90f else 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        return
    }

    if (!showPreviewStrip) {
        Spacer(Modifier.height(10.dp))
        return
    }

    // Fade "Lyrics not available" away gently after 5s while preserving the slot height
    val isUnavailableNow = lyricsState is UiState.Error ||
        (lyricsState is UiState.Success && (lyricsData == null || lyricsData.lines.isEmpty()))
    var unavailableFaded by remember(song.videoId, isUnavailableNow) { mutableStateOf(false) }
    LaunchedEffect(song.videoId, isUnavailableNow) {
        unavailableFaded = false
        if (isUnavailableNow) {
            delay(UNAVAILABLE_FADE_MS)
            unavailableFaded = true
        }
    }

    val stripState by remember(lyricsState, loadingLine, introLine, unavailableFaded) {
        derivedStateOf(structuralEqualityPolicy()) {
            when (lyricsState) {
                is UiState.Loading -> LyricStripUi.Loading(loadingLine)
                is UiState.Error -> if (unavailableFaded) LyricStripUi.Hidden else LyricStripUi.Unavailable
                is UiState.Success -> {
                    val data = lyricsState.data
                    when {
                        data == null || data.lines.isEmpty() ->
                            if (unavailableFaded) LyricStripUi.Hidden else LyricStripUi.Unavailable
                        !data.isSynced -> LyricStripUi.Unsynced
                        else -> {
                            val now = clock.longValue
                            val rows = SyncedLyricsParser.activeLyricRows(data.lines, now)
                            val firstNonGap = data.lines.firstOrNull { !it.isGap }
                            val activeLine = rows.firstOrNull()?.let { data.lines.getOrNull(it) }
                            when {
                                activeLine != null && !activeLine.isGap -> LyricStripUi.ActiveLine(activeLine)
                                activeLine != null && activeLine.isGap -> {
                                    if (firstNonGap != null && now < firstNonGap.startMs) {
                                        LyricStripUi.Intro(introLine)
                                    } else {
                                        LyricStripUi.Instrumental
                                    }
                                }
                                firstNonGap != null && now < firstNonGap.startMs -> LyricStripUi.Intro(introLine)
                                else -> LyricStripUi.Instrumental
                            }
                        }
                    }
                }
            }
        }
    }

    val hasVisibleStrip = stripState !is LyricStripUi.Hidden
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LYRIC_STRIP_HEIGHT)
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = hasVisibleStrip && stripState !is LyricStripUi.Unavailable,
                role = Role.Button,
                onClick = onOpenLyrics,
            )
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        AnimatedContent(
            targetState = stripState,
            transitionSpec = {
                if (reduceAnimation) {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                } else {
                    (slideInVertically(tween(340, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(tween(260))) togetherWith
                        (slideOutVertically(tween(260, easing = FastOutSlowInEasing)) { -it / 2 } + fadeOut(tween(200)))
                }
            },
            label = "current_lyric_strip",
        ) { state ->
            when (state) {
                LyricStripUi.Hidden -> Spacer(Modifier.height(LYRIC_STRIP_HEIGHT))

                is LyricStripUi.Loading -> Text(
                    text = state.line,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = Color.White.copy(alpha = 0.58f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                LyricStripUi.Unavailable -> Text(
                    text = stringResource(R.string.player_lyrics_not_available),
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = Color.White.copy(alpha = 0.56f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                LyricStripUi.Unsynced -> StripIconTextRow(
                    text = stringResource(R.string.player_lyrics_open),
                    showChevron = true,
                )

                is LyricStripUi.Intro -> StripIconTextRow(
                    text = state.line,
                    showChevron = true,
                )

                LyricStripUi.Instrumental -> StripIconTextRow(
                    text = stringResource(R.string.player_lyrics_instrumental),
                    showChevron = true,
                )

                is LyricStripUi.ActiveLine -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SweptLyricLine(
                        line = state.line,
                        clock = clock,
                        isSynced = true,
                        isActive = true,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Start,
                        baseColor = Color.White,
                        unsungAlpha = 0.72f,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        enableWordLift = false,
                        enableGrowingWave = false,
                        enableBloom = false,
                        roomPadding = 0.dp,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.52f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StripIconTextRow(
    text: String,
    showChevron: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.76f),
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = Color.White.copy(alpha = 0.68f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (showChevron) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.50f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
