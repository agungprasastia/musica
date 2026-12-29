package com.music.musica.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.musica.R
import com.music.musica.core.model.LyricsSourceId
import com.music.musica.data.lyrics.LyricsProviderStatus
import com.music.musica.ui.components.GlassDialogButton
import com.music.musica.ui.components.LiquidGlassSheet
import com.music.musica.ui.components.ThinSlider
import com.music.musica.ui.components.glassContentColor
import com.music.musica.ui.components.lightweightGlass
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

@Composable
internal fun LyricsCircleToggleButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Switch,
                onClickLabel = contentDescription,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .then(
                    if (active) {
                        Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.88f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.96f), CircleShape)
                    } else {
                        Modifier.lightweightGlass(CircleShape, onDarkBackdrop = true)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    color = if (active) Color.Black.copy(alpha = 0.86f) else Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = if (active) Color.Black.copy(alpha = 0.88f) else Color.White.copy(alpha = 0.90f),
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
internal fun LyricsPickBar(
    selectedCount: Int,
    onCancel: () -> Unit,
    onShare: () -> Unit,
) {
    Row(
        modifier = Modifier
            .lightweightGlass(RoundedCornerShape(percent = 50), onDarkBackdrop = true)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .widthIn(min = 48.dp)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(percent = 50))
                .clickable(role = Role.Button, onClick = onCancel),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = Color.White.copy(alpha = 0.86f), modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.action_cancel),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.90f),
                )
            }
        }

        Row(
            modifier = Modifier
                .widthIn(min = 48.dp)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(percent = 50))
                .clickable(enabled = selectedCount > 0, role = Role.Button, onClick = onShare),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .background(if (selectedCount > 0) Color.White else Color.White.copy(alpha = 0.25f))
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Rounded.Share,
                    contentDescription = null,
                    tint = if (selectedCount > 0) Color.Black else Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.menu_share),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = if (selectedCount > 0) Color.Black else Color.White.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
internal fun LyricsErrorNotice(
    message: String,
    onRetry: (() -> Unit)?,
    onOpenProviders: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message.ifBlank { stringResource(R.string.lyrics_load_error) },
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.84f),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onRetry != null) {
                GlassChip(
                    label = stringResource(R.string.action_retry),
                    onClick = onRetry,
                )
            }
            GlassChip(
                label = stringResource(R.string.lyrics_provider_title),
                onClick = onOpenProviders,
            )
        }
    }
}

@Composable
internal fun EmptyLyricsNotice(
    onOpenProviders: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.lyrics_unavailable),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.78f),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        GlassChip(
            label = stringResource(R.string.lyrics_provider_title),
            onClick = onOpenProviders,
        )
    }
}

@Composable
internal fun GlassChip(
    label: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .lightweightGlass(RoundedCornerShape(percent = 50), onDarkBackdrop = true)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.92f),
        )
    }
}

/**
 * Frosted lyrics timing offset drawer spanning `-5.0s..+5.0s` in `100ms` increments.
 */
@Composable
fun LyricsOffsetSheet(
    currentOffsetMs: Long,
    hazeState: HazeState?,
    onCommitOffset: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var draftOffsetMs by remember(currentOffsetMs) { mutableLongStateOf(currentOffsetMs.coerceIn(-5_000L, 5_000L)) }
    val fg = glassContentColor()

    LiquidGlassSheet(
        hazeState = hazeState,
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.lyrics_offset_title),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = fg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                GlassDialogButton(
                    text = stringResource(R.string.lyrics_offset_reset),
                    onClick = {
                        draftOffsetMs = 0L
                        onCommitOffset(0L)
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassDialogButton(
                    text = "−0.1s",
                    onClick = {
                        draftOffsetMs = (draftOffsetMs - 100L).coerceIn(-5_000L, 5_000L)
                        onCommitOffset(draftOffsetMs)
                    },
                )
                Text(
                    text = "%+.1f s".format(draftOffsetMs / 1000f),
                    style = MaterialTheme.typography.headlineMedium,
                    color = fg,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                GlassDialogButton(
                    text = "+0.1s",
                    onClick = {
                        draftOffsetMs = (draftOffsetMs + 100L).coerceIn(-5_000L, 5_000L)
                        onCommitOffset(draftOffsetMs)
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            ThinSlider(
                value = draftOffsetMs.toFloat(),
                onValueChange = { draftOffsetMs = ((it / 100f).roundToInt() * 100L).coerceIn(-5_000L, 5_000L) },
                onValueChangeFinished = { onCommitOffset(draftOffsetMs) },
                valueRange = -5_000f..5_000f,
                activeColor = MaterialTheme.colorScheme.primary,
                inactiveColor = fg.copy(alpha = 0.22f),
                contentDescription = stringResource(R.string.lyrics_offset_title),
                stateDescription = "%+.1fs".format(draftOffsetMs / 1000f),
                steps = 99,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * Interactive provider switcher showing all 12 keyless sources with live per-track status
 * (`FOUND`, `FETCHING`, `NOT_FETCHED`, `NOT_FOUND`).
 */
@Composable
fun LyricsProviderSheet(
    currentSource: LyricsSourceId?,
    providerOrder: List<LyricsSourceId>,
    providerStatuses: Map<LyricsSourceId, LyricsProviderStatus>,
    hazeState: HazeState?,
    onSelect: (LyricsSourceId) -> Unit,
    onDismiss: () -> Unit,
) {
    val fg = glassContentColor()
    val ordered = remember(providerOrder) { LyricsSourceId.mergeOrder(providerOrder) }

    LiquidGlassSheet(
        hazeState = hazeState,
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp),
        ) {
            Text(
                text = stringResource(R.string.lyrics_provider_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = fg,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 380.dp),
                contentPadding = PaddingValues(bottom = 10.dp),
            ) {
                itemsIndexed(ordered, key = { _, src -> src.name }) { _, src ->
                    val status = providerStatuses[src] ?: LyricsProviderStatus.NOT_FETCHED
                    val isCurrent = src == currentSource
                    val statusSubtitle = when {
                        isCurrent -> stringResource(R.string.lyrics_provider_in_use)
                        status == LyricsProviderStatus.FOUND -> stringResource(R.string.lyrics_provider_found)
                        status == LyricsProviderStatus.FETCHING -> stringResource(R.string.lyrics_provider_fetching)
                        status == LyricsProviderStatus.NOT_FOUND -> stringResource(R.string.lyrics_provider_not_found)
                        else -> stringResource(R.string.lyrics_provider_tap_to_fetch)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(src) }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = src.displayName,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                ),
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else fg,
                            )
                            Text(
                                text = statusSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = fg.copy(alpha = 0.62f),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        when {
                            isCurrent -> Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            status == LyricsProviderStatus.FETCHING -> CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                            status == LyricsProviderStatus.FOUND -> Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = fg.copy(alpha = 0.78f),
                                modifier = Modifier.size(19.dp),
                            )
                            else -> Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = fg.copy(alpha = 0.45f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
