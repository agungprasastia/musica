package com.music.musica.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.music.musica.R
import com.music.musica.core.model.Song
import com.music.musica.core.model.formatDuration
import com.music.musica.playback.AudioOutputDevice
import com.music.musica.playback.PlaybackProgress
import com.music.musica.ui.components.ThinSlider
import com.music.musica.ui.components.lightweightGlass
import kotlin.math.roundToInt

private const val QUALITY_BADGE_SIZE_BUMP_SP = 0.5f

/**
 * Isolated 4Hz recomposition scope for the scrubber bar, timestamps, and High Quality badge.
 */
@Composable
internal fun NowPlayingScrubberSection(
    progressProvider: () -> PlaybackProgress,
    scrubbing: Boolean,
    scrubValue: Float,
    showRemainingTime: Boolean,
    isHighQuality: Boolean,
    onScrubChange: (Float) -> Unit,
    onScrubFinish: (Long) -> Unit,
    onScrubCancel: () -> Unit,
    onToggleRemainingTime: () -> Unit,
) {
    val progress = progressProvider()
    val durationMs = progress.durationMs.coerceAtLeast(1L)
    val displayPosMs = if (scrubbing) (scrubValue * durationMs).toLong() else progress.positionMs
    val sliderFraction = if (scrubbing) {
        scrubValue
    } else {
        (progress.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }
    val remainingMs = (durationMs - displayPosMs).coerceAtLeast(0L)

    // Track the latest emitted fraction synchronously so single-frame tap-to-seek and
    // TalkBack setProgress commit the new target instead of a stale 0f scrubValue.
    var latestScrubFraction by remember { mutableFloatStateOf(sliderFraction) }
    if (!scrubbing) {
        latestScrubFraction = sliderFraction
    }

    val seekBarLabel = stringResource(R.string.a11y_seek_bar)
    val toggleRemainingLabel = stringResource(R.string.a11y_toggle_remaining_time)
    val vibrancy = LocalPlayerVibrancy.current

    ThinSlider(
        value = sliderFraction,
        onValueChange = { next ->
            latestScrubFraction = next
            onScrubChange(next)
        },
        onValueChangeFinished = { onScrubFinish((latestScrubFraction * durationMs).toLong()) },
        onValueChangeCancel = onScrubCancel,
        activeColor = Color.White,
        inactiveColor = if (vibrancy) VibrantDodgeInk.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.26f),
        restHeight = 7.dp,
        dragHeight = 12.dp,
        contentDescription = seekBarLabel,
        stateDescription = "${formatDuration(displayPosMs)} / ${formatDuration(progress.durationMs)}",
        trackAlignment = Alignment.BottomCenter,
        trackBottomPadding = 12.dp,
        modifier = Modifier.vibrantChrome(vibrancy),
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .additiveChrome(vibrancy),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = formatDuration(displayPosMs),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
            color = vibrantChromeWhite(0.76f),
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )

        if (isHighQuality) {
            HighQualityCenterLabel(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }

        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(
                    role = Role.Button,
                    onClickLabel = toggleRemainingLabel,
                    onClick = onToggleRemainingTime,
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            Text(
                text = if (showRemainingTime) "-${formatDuration(remainingMs)}" else formatDuration(progress.durationMs),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = vibrantChromeWhite(0.76f),
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TappableArtistsLine(
    song: Song,
    interactive: Boolean,
    reduceAnimation: Boolean,
    onArtistClick: (String) -> Unit,
) {
    val artists = song.artists
    val vibrancy = LocalPlayerVibrancy.current
    val artistColor = vibrantChromeWhite(0.76f)
    if (!interactive || artists.size <= 1) {
        val singleId = song.primaryArtistId
        Text(
            text = song.artistText,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 17.5.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = artistColor,
            maxLines = 1,
            overflow = if (reduceAnimation) TextOverflow.Ellipsis else TextOverflow.Clip,
            modifier = Modifier
                .fillMaxWidth()
                .additiveChrome(vibrancy)
                .let { mod ->
                    if (interactive && singleId != null) mod.clickable { onArtistClick(singleId) } else mod
                }
                .then(
                    if (!reduceAnimation) {
                        Modifier
                            .fadingEndMarquee()
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                initialDelayMillis = 5000,
                                velocity = 26.dp,
                            )
                    } else {
                        Modifier
                    },
                ),
        )
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (!reduceAnimation) {
                    Modifier
                        .fadingEndMarquee()
                        .basicMarquee(
                            iterations = Int.MAX_VALUE,
                            initialDelayMillis = 5000,
                            velocity = 26.dp,
                        )
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        artists.forEachIndexed { idx, artist ->
            val browseId = artist.browseId
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 17.5.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = Color.White.copy(alpha = 0.74f),
                maxLines = 1,
                modifier = if (!browseId.isNullOrBlank()) {
                    Modifier.clickable { onArtistClick(browseId) }
                } else Modifier,
            )
            if (idx < artists.lastIndex) {
                Text(
                    text = ", ",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.5.sp),
                    color = Color.White.copy(alpha = 0.56f),
                    maxLines = 1,
                )
            }
        }
    }
}

internal fun Modifier.fadingEndMarquee(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fadePx = 14.dp.toPx().coerceAtMost(size.width * 0.14f)
        if (fadePx > 1f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startX = size.width - fadePx,
                    endX = size.width,
                ),
                topLeft = Offset(size.width - fadePx, 0f),
                size = Size(fadePx, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

@Composable
internal fun GlassDiscButton(
    icon: ImageVector,
    contentDescription: String?,
    tint: Color,
    activeHighlight: Boolean,
    onClick: () -> Unit,
    toggleableState: Boolean? = null,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .then(
                if (toggleableState != null) {
                    Modifier.semantics {
                        selected = toggleableState
                    }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .then(
                    if (activeHighlight) {
                        Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.28f))
                    } else {
                        Modifier.lightweightGlass(CircleShape, onDarkBackdrop = true)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * Quote-bubble Lyrics button with a rounded-square `BlendMode.SrcOut` cutout when active.
 */
@Composable
internal fun LyricsQuoteDockButton(
    active: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val tailPath = remember { Path() }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                this.contentDescription = contentDescription
                selected = active
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .size(30.dp)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            val w = size.width
            val h = size.height
            if (active) {
                drawRoundRect(
                    color = Color.White,
                    cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                    size = size,
                )
            }
            val bubbleLeft = w * 0.18f
            val bubbleTop = h * 0.18f
            val bubbleW = w * 0.64f
            val bubbleH = h * 0.50f
            val bubbleRadius = 4.dp.toPx()
            tailPath.reset()
            tailPath.moveTo(bubbleLeft + bubbleW * 0.24f, bubbleTop + bubbleH - 1f)
            tailPath.lineTo(bubbleLeft + bubbleW * 0.16f, bubbleTop + bubbleH + h * 0.14f)
            tailPath.lineTo(bubbleLeft + bubbleW * 0.44f, bubbleTop + bubbleH - 1f)
            tailPath.close()
            val fgColor = if (active) Color.Black else Color.White.copy(alpha = 0.86f)
            val blend = if (active) BlendMode.SrcOut else BlendMode.SrcOver
            if (active) {
                drawRoundRect(
                    color = fgColor,
                    topLeft = Offset(bubbleLeft, bubbleTop),
                    size = Size(bubbleW, bubbleH),
                    cornerRadius = CornerRadius(bubbleRadius, bubbleRadius),
                    blendMode = blend,
                )
                drawPath(path = tailPath, color = fgColor, blendMode = blend)
            } else {
                val stroke = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round)
                drawRoundRect(
                    color = fgColor,
                    topLeft = Offset(bubbleLeft, bubbleTop),
                    size = Size(bubbleW, bubbleH),
                    cornerRadius = CornerRadius(bubbleRadius, bubbleRadius),
                    style = stroke,
                )
                drawPath(path = tailPath, color = fgColor)
                val qy = bubbleTop + bubbleH * 0.50f
                drawCircle(color = fgColor, radius = 1.5.dp.toPx(), center = Offset(w * 0.42f, qy))
                drawCircle(color = fgColor, radius = 1.5.dp.toPx(), center = Offset(w * 0.58f, qy))
            }
        }
    }
}

/**
 * Center bottom dock Audio Output route button + live output caption ("This phone" or BT name).
 */
@Composable
internal fun AudioOutputDockButton(
    device: AudioOutputDevice?,
    label: String,
    onClick: () -> Unit,
) {
    val externalConnected = device != null && !device.isBuiltIn
    val audioOutputDesc = stringResource(R.string.player_audio_output)
    val triPath = remember { Path() }
    Column(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = audioOutputDesc,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .semantics {
                    if (!externalConnected) {
                        contentDescription = audioOutputDesc
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (externalConnected) {
                Icon(
                    imageVector = audioOutputIcon(device.kind),
                    contentDescription = audioOutputDesc,
                    tint = Color.White,
                    modifier = Modifier.size(23.dp),
                )
            } else {
                Canvas(modifier = Modifier.size(24.dp)) {
                    val w = size.width
                    val h = size.height
                    val center = Offset(w * 0.5f, h * 0.50f)
                    val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
                    val rings = floatArrayOf(w * 0.16f, w * 0.31f, w * 0.46f)
                    for (r in rings) {
                        drawArc(
                            color = Color.White.copy(alpha = 0.88f),
                            startAngle = 140f,
                            sweepAngle = 260f,
                            useCenter = false,
                            topLeft = Offset(center.x - r, center.y - r),
                            size = Size(r * 2f, r * 2f),
                            style = stroke,
                        )
                    }
                    triPath.reset()
                    triPath.moveTo(w * 0.50f, h * 0.62f)
                    triPath.lineTo(w * 0.30f, h * 0.92f)
                    triPath.lineTo(w * 0.70f, h * 0.92f)
                    triPath.close()
                    drawPath(path = triPath, color = Color.White.copy(alpha = 0.92f))
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = if (externalConnected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = Color.White.copy(alpha = if (externalConnected) 0.92f else 0.76f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun BottomDeckTileButton(
    icon: ImageVector,
    contentDescription: String?,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                selected = active
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (active) Color.White else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) Color.Black else Color.White.copy(alpha = 0.86f),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
internal fun CapsuleIconToggle(
    icon: ImageVector,
    contentDescription: String?,
    active: Boolean,
    onClick: () -> Unit,
    stateDesc: String? = null,
    tapWindowMs: Long = 0L,
) {
    var lastTapMs by remember { mutableLongStateOf(-tapWindowMs) }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button) {
                if (tapWindowMs <= 0L) {
                    onClick()
                } else {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTapMs >= tapWindowMs) {
                        lastTapMs = now
                        onClick()
                    }
                }
            }
            .semantics {
                if (stateDesc != null) {
                    stateDescription = stateDesc
                } else {
                    selected = active
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (active) Color.White else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) Color.Black else Color.White.copy(alpha = 0.82f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun VolumeControlRow(
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
) {
    val context = LocalContext.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val maxVol = remember(audioManager) {
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
    }
    var fraction by remember {
        mutableFloatStateOf(
            ((audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8).toFloat() / maxVol.toFloat())
                .coerceIn(0f, 1f),
        )
    }
    var lastUserChangeAtMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(audioManager) {
        val cur = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: return@LaunchedEffect
        fraction = (cur.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
    }

    DisposableEffect(context, audioManager, maxVol) {
        if (audioManager == null) return@DisposableEffect onDispose {}
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (SystemClock.elapsedRealtime() - lastUserChangeAtMs < 250L) return
                val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                fraction = (cur.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
            }
        }
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.VolumeDown,
            contentDescription = null,
            tint = tint.copy(alpha = 0.62f),
            modifier = Modifier.size(18.dp),
        )
        ThinSlider(
            value = fraction,
            onValueChange = { next ->
                lastUserChangeAtMs = SystemClock.elapsedRealtime()
                fraction = next
                val target = (next * maxVol).roundToInt().coerceIn(0, maxVol)
                runCatching {
                    audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                }
            },
            activeColor = tint.copy(alpha = 0.90f),
            inactiveColor = tint.copy(alpha = 0.22f),
            restHeight = 5.dp,
            dragHeight = 9.dp,
            contentDescription = stringResource(R.string.a11y_volume_slider),
            stateDescription = "${(fraction * 100f).roundToInt()}%",
            steps = (maxVol - 1).coerceAtLeast(0),
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = null,
            tint = tint.copy(alpha = 0.62f),
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Borderless inline High Quality label centered beneath the scrubber bar.
 * Shown only for measured >= 256 kbps streams.
 */
@Composable
private fun HighQualityCenterLabel(
    modifier: Modifier = Modifier,
) {
    val tint = Color.White.copy(alpha = 0.56f)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Headphones,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(13.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = stringResource(R.string.player_quality_high_quality),
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.Medium,
                fontSize = (MaterialTheme.typography.labelMedium.fontSize.value + QUALITY_BADGE_SIZE_BUMP_SP).sp,
            ),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
