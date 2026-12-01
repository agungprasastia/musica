package com.music.musica.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.music.musica.core.model.Song
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.MusicaHaptic
import com.music.musica.ui.theme.MusicaAccentRed
import com.music.musica.ui.theme.MusicaAccentRedLight
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import kotlin.math.roundToInt

private val HELD_CARD_RADIUS = 20.dp
private val HELD_MENU_RADIUS = 28.dp
private val HELD_MENU_MAX_WIDTH = 264.dp

/** Visual snapshot and window bounds captured at the exact moment a list item or card is held. */
@Immutable
data class HeldItemSnapshot(
    val boundsInWindow: Rect,
    val image: ImageBitmap?,
)

/** Payload for the root-mounted Apple Haptic Touch lifted context menu. */
sealed interface HeldMenuTarget {
    val snapshot: HeldItemSnapshot
    val onPreviewClick: (() -> Unit)?

    data class Track(
        val song: Song,
        override val snapshot: HeldItemSnapshot,
        override val onPreviewClick: (() -> Unit)? = null,
    ) : HeldMenuTarget

    data class Browse(
        val target: BrowseActionTarget,
        override val snapshot: HeldItemSnapshot,
        override val onPreviewClick: (() -> Unit)? = null,
    ) : HeldMenuTarget
}

/** Root controller provided via [LocalHeldMenuHost] so any card/row lifts smoothly into a popover. */
@Stable
class HeldMenuHostState {
    var activeTarget by mutableStateOf<HeldMenuTarget?>(null)
        private set

    fun openSong(song: Song, snapshot: HeldItemSnapshot, onPreviewClick: (() -> Unit)? = null) {
        activeTarget = HeldMenuTarget.Track(song, snapshot, onPreviewClick)
    }

    fun openBrowse(target: BrowseActionTarget, snapshot: HeldItemSnapshot, onPreviewClick: (() -> Unit)? = null) {
        activeTarget = HeldMenuTarget.Browse(target, snapshot, onPreviewClick)
    }

    fun dismiss() {
        activeTarget = null
    }
}

val LocalHeldMenuHost = staticCompositionLocalOf<HeldMenuHostState?> { null }

/**
 * Captures the decorated composable's rendered visual ONLY on demand (zero per-frame recording
 * overhead while scrolling!) and returns a [HeldItemSnapshot] with exact window bounds.
 */
@Composable
internal fun rememberHeldCaptureController(): HeldCaptureController = remember { HeldCaptureController() }

@Stable
internal class HeldCaptureController {
    internal var boundsInWindow: Rect = Rect.Zero
    internal var captureTick by mutableIntStateOf(0)
    internal var pendingCallback: ((HeldItemSnapshot) -> Unit)? = null
    internal var pendingRecord = false

    fun triggerCapture(onCaptured: (HeldItemSnapshot) -> Unit) {
        pendingCallback = onCaptured
        pendingRecord = true
        captureTick++
    }
}

internal fun Modifier.heldCaptureSource(controller: HeldCaptureController): Modifier = composed {
    val captureLayer = rememberGraphicsLayer()

    LaunchedEffect(controller.captureTick) {
        if (controller.captureTick == 0) return@LaunchedEffect
        val callback = controller.pendingCallback ?: return@LaunchedEffect
        // Wait one frame so drawWithContent executes captureLayer.record once cleanly.
        withFrameNanos { }
        withFrameNanos { }
        val bitmap = runCatching { captureLayer.toImageBitmap() }.getOrNull()
        controller.pendingCallback = null
        callback(HeldItemSnapshot(controller.boundsInWindow, bitmap))
    }

    this
        .onGloballyPositioned { coords ->
            controller.boundsInWindow = coords.boundsInWindow()
        }
        .drawWithContent {
            // Read captureTick to guarantee a draw invalidation when capture is requested.
            val tick = controller.captureTick
            if (tick > 0 && controller.pendingRecord) {
                controller.pendingRecord = false
                captureLayer.record { this@drawWithContent.drawContent() }
                drawLayer(captureLayer)
            } else {
                drawContent()
            }
        }
}

/**
 * Apple Music Haptic Touch lifted context menu:
 * - Single static blurred backdrop fading in cleanly (0 per-frame blur radius animation)
 * - Captured card/row lifts off its exact screen coordinates with under-damped spring
 *   (`dampingRatio = 0.72f`, `stiffness = 420f`)
 * - Frosted `ContinuousCornerShape(28.dp)` action popover anchors below or above the lifted card,
 *   growing smoothly from the nearest corner and reversing back to rest on dismiss
 */
@OptIn(ExperimentalHazeApi::class)
@Composable
fun HeldContextMenuOverlay(
    target: HeldMenuTarget?,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    onDismiss: () -> Unit,
    actions: @Composable ColumnScope.(HeldMenuTarget) -> Unit,
) {
    var retained by remember { mutableStateOf<HeldMenuTarget?>(null) }
    if (target != null && target != retained) {
        SideEffect { retained = target }
    }
    val shown = target ?: retained ?: return
    val open = target != null

    val reduceMotion = LocalReduceAnimation.current
    val progress = remember { Animatable(0f) }

    LaunchedEffect(open, reduceMotion) {
        if (open) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = if (reduceMotion) {
                    tween(durationMillis = 130, easing = LinearEasing)
                } else {
                    spring(dampingRatio = 0.72f, stiffness = 420f)
                },
            )
        } else {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = if (reduceMotion) 100 else 220,
                    easing = FastOutSlowInEasing,
                ),
            )
            retained = null
        }
    }

    BackHandler(enabled = open, onBack = onDismiss)

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val plateColor = when {
        !frostedGlassEnabled && isDark -> Color(0xFF1C1C22).copy(alpha = 0.94f)
        !frostedGlassEnabled -> Color(0xFFF7F7FA).copy(alpha = 0.96f)
        isDark -> Color(0xFF16161C).copy(alpha = 0.72f)
        else -> Color(0xFFFAFAFD).copy(alpha = 0.80f)
    }
    val hairline = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
    val scrimColor = when {
        !frostedGlassEnabled && isDark -> Color.Black.copy(alpha = 0.60f)
        !frostedGlassEnabled -> Color.Black.copy(alpha = 0.34f)
        isDark -> Color.Black.copy(alpha = 0.34f)
        else -> Color.Black.copy(alpha = 0.14f)
    }
    val cardShape = remember { ContinuousCornerShape(HELD_CARD_RADIUS) }
    val pictureShape = remember { ContinuousCornerShape(HELD_CARD_RADIUS - 8.dp) }
    val menuShape = remember { ContinuousCornerShape(HELD_MENU_RADIUS) }
    val rimBrush = rememberGlassRimBrush(isDark)
    val platePadding = 8.dp
    val insets = WindowInsets.safeDrawing
    var overlayOffset by remember { mutableStateOf(Offset.Zero) }

    val backdropHazeStyle = remember(isDark) {
        HazeStyle(
            backgroundColor = if (isDark) Color(0xFF0B0B0F) else Color(0xFFF4F4F8),
            tint = HazeTint(if (isDark) Color.Black.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.18f)),
            blurRadius = 22.dp,
            noiseFactor = 0f,
        )
    }

    Layout(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayOffset = it.positionInWindow() }
            .then(if (open) Modifier else Modifier.pointerInput(Unit) { swallowAllHeldPointers() }),
        content = {
            // 0: Static blurred backdrop + tap-to-dismiss scrim
            val backdropAlpha = { progress.value.coerceIn(0f, 1f) }
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = backdropAlpha() }
                    .then(
                        if (frostedGlassEnabled) {
                            Modifier.hazeEffect(state = hazeState, style = backdropHazeStyle) {
                                inputScale = HazeInputScale.Fixed(0.25f)
                            }
                        } else {
                            Modifier
                        },
                    )
                    .background(scrimColor)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = open,
                        onClick = onDismiss,
                    ),
            )

            // 1: Lifted preview card sitting on a frosted plate
            val previewClick = shown.onPreviewClick
            Box(
                modifier = Modifier
                    .then(if (reduceMotion) Modifier else Modifier.shadow(22.dp, RoundedCornerShape(HELD_CARD_RADIUS), clip = false))
                    .pointerInput(Unit) {}
                    .clip(cardShape)
                    .background(plateColor)
                    .border(0.75.dp, hairline, cardShape)
                    .then(
                        if (previewClick != null) {
                            Modifier.clickable(enabled = open) {
                                onDismiss()
                                previewClick()
                            }
                        } else {
                            Modifier
                        },
                    )
                    .padding(platePadding),
            ) {
                val bmp = shown.snapshot.image
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize().clip(pictureShape),
                    )
                }
            }

            // 2: Anchored frosted iOS popover action menu
            Column(
                modifier = Modifier
                    .pointerInput(Unit) {}
                    .then(if (reduceMotion) Modifier else Modifier.shadow(24.dp, RoundedCornerShape(HELD_MENU_RADIUS), clip = false))
                    .clip(menuShape)
                    .background(plateColor)
                    .border(0.75.dp, rimBrush, menuShape)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 6.dp),
            ) {
                actions(shown)
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = 14.dp.roundToPx()
        val gap = 12.dp.roundToPx()
        val pad = platePadding.roundToPx()
        val safeTop = insets.getTop(this) + 10.dp.roundToPx()
        val safeBottom = height - insets.getBottom(this) - 10.dp.roundToPx()

        val backdrop = measurables[0].measure(Constraints.fixed(width, height))

        val rawBounds = shown.snapshot.boundsInWindow
        val itemBounds = if (rawBounds.width > 1f && rawBounds.height > 1f) {
            rawBounds.translate(-overlayOffset)
        } else {
            val fallbackW = (width * 0.72f).coerceAtMost(300.dp.toPx())
            val fallbackH = 68.dp.toPx()
            Rect(
                left = (width - fallbackW) * 0.5f,
                top = (height - fallbackH) * 0.35f,
                right = (width + fallbackW) * 0.5f,
                bottom = (height + fallbackH) * 0.35f,
            )
        }

        val plateW = (itemBounds.width.roundToInt() + pad * 2).coerceAtLeast(1)
        val plateH = (itemBounds.height.roundToInt() + pad * 2).coerceAtLeast(1)
        val card = measurables[1].measure(Constraints.fixed(plateW, plateH))

        val maxCardW = (width - margin * 2).toFloat().coerceAtLeast(1f)
        val fitScale = (maxCardW / plateW).coerceAtMost(1f)
        // Subtle 1.03x pop on compact cards; full-width rows scale neatly inside horizontal margins.
        val liftScale = if (plateW * 1.03f <= maxCardW) 1.03f else fitScale
        val visualW = plateW * liftScale
        val visualH = plateH * liftScale

        val menuWidth = (width - margin * 2).coerceAtMost(HELD_MENU_MAX_WIDTH.roundToPx()).coerceAtLeast(0)
        val menuMaxHeight = (safeBottom - safeTop - visualH.roundToInt() - gap).coerceAtLeast(120.dp.roundToPx())
        val menu = measurables[2].measure(
            Constraints(minWidth = menuWidth, maxWidth = menuWidth, maxHeight = menuMaxHeight),
        )

        val visualLeft = (itemBounds.center.x - visualW * 0.5f)
            .coerceIn(margin.toFloat(), (width - margin - visualW).coerceAtLeast(margin.toFloat()))
        var visualTop = (itemBounds.center.y - visualH * 0.5f)
            .coerceIn(safeTop.toFloat(), (safeBottom - visualH).coerceAtLeast(safeTop.toFloat()))
        val menuBelow: Boolean
        when {
            visualTop + visualH + gap + menu.height <= safeBottom -> menuBelow = true
            visualTop - gap - menu.height >= safeTop -> menuBelow = false
            else -> {
                menuBelow = true
                visualTop = (safeBottom - menu.height - gap - visualH).coerceAtLeast(safeTop.toFloat())
            }
        }
        val visualCenterX = visualLeft + visualW * 0.5f
        val visualCenterY = visualTop + visualH * 0.5f

        val alignEnd = visualCenterX > width * 0.5f
        val menuX = (if (alignEnd) visualLeft + visualW - menuWidth else visualLeft).roundToInt()
            .coerceIn(margin, (width - margin - menuWidth).coerceAtLeast(margin))
        val menuY = if (menuBelow) {
            (visualTop + visualH + gap).roundToInt()
        } else {
            (visualTop - gap - menu.height).roundToInt()
        }

        val cardX = (visualCenterX - plateW * 0.5f).roundToInt()
        val cardY = (visualCenterY - plateH * 0.5f).roundToInt()
        val fromDx = itemBounds.center.x - visualCenterX
        val fromDy = itemBounds.center.y - visualCenterY

        layout(width, height) {
            backdrop.place(0, 0)
            card.placeWithLayer(cardX, cardY) {
                val p = progress.value
                if (reduceMotion) {
                    scaleX = liftScale
                    scaleY = liftScale
                    alpha = p.coerceIn(0f, 1f)
                } else {
                    val s = lerp(1f, liftScale, p)
                    scaleX = s
                    scaleY = s
                    translationX = lerp(fromDx, 0f, p)
                    translationY = lerp(fromDy, 0f, p)
                    alpha = (p * 3.2f).coerceIn(0f, 1f)
                }
            }
            menu.placeWithLayer(menuX, menuY) {
                val p = progress.value
                alpha = ((p - 0.1f) / 0.9f).coerceIn(0f, 1f)
                if (!reduceMotion) {
                    transformOrigin = TransformOrigin(
                        pivotFractionX = if (alignEnd) 1f else 0f,
                        pivotFractionY = if (menuBelow) 0f else 1f,
                    )
                    val s = lerp(0.55f, 1f, p)
                    scaleX = s
                    scaleY = s
                    translationX = lerp(fromDx, 0f, p)
                    translationY = lerp(fromDy, 0f, p)
                }
            }
        }
    }
}

@Composable
internal fun HeldMenuActionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    accent: Boolean = false,
    destructive: Boolean = false,
) {
    val haptics = LocalMusicaHaptics.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val accentRed = if (isDark) MusicaAccentRed else MusicaAccentRedLight
    val contentColor = when {
        destructive -> accentRed
        accent -> accentRed
        isDark -> Color.White.copy(alpha = 0.92f)
        else -> Color(0xFF141418)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) {
                haptics.play(MusicaHaptic.Tap)
                onClick()
            }
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor.copy(alpha = if (accent || destructive) 1f else 0.78f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
internal fun HeldMenuDivider() {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = if (isDark) Color.White.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.08f),
    )
}

private suspend fun PointerInputScope.swallowAllHeldPointers() {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}
