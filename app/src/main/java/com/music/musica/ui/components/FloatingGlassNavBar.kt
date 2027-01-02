package com.music.musica.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.musica.ui.components.backdrop.LocalAppBackdrop
import com.music.musica.ui.components.backdrop.LocalGlassPerformanceMode
import com.music.musica.ui.components.backdrop.isOpticalGlassSupported
import com.music.musica.ui.components.backdrop.opticalLiquidGlass
import com.music.musica.ui.components.backdrop.recordAppBackdrop
import com.music.musica.ui.components.backdrop.rememberAppBackdropLayer
import com.music.musica.ui.haptics.LocalMusicaHaptics
import com.music.musica.ui.haptics.MusicaHaptic
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

@Immutable
data class NavTabItem(
    val label: String,
    val icon: ImageVector,
)

private val NAV_BAR_LIFT = 6.dp

/**
 * Pure scrub position calculation in tab-step coordinates with soft elastic edge resistance.
 */
internal fun computeNavScrubPosition(
    dragStartTab: Float,
    totalDragPx: Float,
    tabWidthPx: Float,
    tabCount: Int,
): Float {
    if (tabCount <= 1 || tabWidthPx <= 0f) return 0f
    val raw = dragStartTab + totalDragPx / tabWidthPx
    val maxIdx = (tabCount - 1).toFloat()
    return when {
        raw < 0f -> (raw * 0.22f).coerceAtLeast(-0.18f)
        raw > maxIdx -> maxIdx + ((raw - maxIdx) * 0.22f).coerceAtMost(0.18f)
        else -> raw
    }
}

/**
 * Resolves the nearest valid tab index for a continuous scrub position.
 */
internal fun computeNavLandedIndex(position: Float, tabCount: Int): Int {
    if (tabCount <= 0) return 0
    return position.roundToInt().coerceIn(0, tabCount - 1)
}

/**
 * Musica floating Liquid Glass capsule navigation bar with:
 * - True 50% capsule geometry (62dp height, 19dp gutter, 4dp pill inset, 440dp max tablet width)
 * - Optical AGSL Liquid Glass refraction + chromatic dispersion on API 33+ (Haze fallback on older APIs)
 * - 3-spring 1/240s Euler magnifying [GlassSelectionPill] lifting 9dp past the bar with ±12%
 *   acceleration squash and clean hand-off back to the flat resting pill at 92% travel
 * - Horizontal drag-to-scrub across tabs with haptic ticks & elastic edge resistance
 * - Active-tab re-tap support (scroll-to-top / clear overlay)
 */
@Composable
fun FloatingGlassNavBar(
    tabs: List<NavTabItem>,
    selectedIndex: Int,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onDarkBackdrop: Boolean = false,
    onActiveTabTap: (Int) -> Unit = {},
    searchTabModifier: Modifier = Modifier,
) {
    if (tabs.isEmpty()) return
    val scope = rememberCoroutineScope()
    val haptics = LocalMusicaHaptics.current
    val density = LocalDensity.current
    val reduceAnimation = LocalReduceAnimation.current
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val pillShape = remember { RoundedCornerShape(percent = 50) }
    val capsuleColor = when {
        onDarkBackdrop -> Color.White.copy(alpha = 0.16f)
        frostedGlassEnabled -> glassIndicatorColor()
        isDark -> Color.White.copy(alpha = 0.14f)
        else -> Color.Black.copy(alpha = 0.09f)
    }
    val restingRim = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
    val contentBase = when {
        onDarkBackdrop -> Color.White
        frostedGlassEnabled -> glassContentColor()
        else -> MaterialTheme.colorScheme.primary
    }
    val activeTint = contentBase
    val inactiveTint = if (onDarkBackdrop || frostedGlassEnabled) {
        contentBase.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val safeSelectedIndex = selectedIndex.coerceIn(0, tabs.lastIndex)
    val currentSelectedIndex by rememberUpdatedState(safeSelectedIndex)
    val currentTabCount by rememberUpdatedState(tabs.size)
    val currentOnSelectTab by rememberUpdatedState(onSelectTab)
    val currentIsRtl by rememberUpdatedState(isRtl)

    val pillMotion = remember(scope) { GlassPillMotion(scope, safeSelectedIndex) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubTabFloat by remember { mutableFloatStateOf(safeSelectedIndex.toFloat()) }
    var innerWidthPx by remember { mutableIntStateOf(0) }
    var innerHeightPx by remember { mutableIntStateOf(0) }

    val barGlassExport = rememberAppBackdropLayer()
    val tabRowExport = rememberAppBackdropLayer()
    val opticalPillEnabled = frostedGlassEnabled &&
        !LocalGlassPerformanceMode.current &&
        LocalAppBackdrop.current != null &&
        isOpticalGlassSupported()

    SideEffect {
        pillMotion.reduceMotion = reduceAnimation
        if (innerWidthPx > 0 && tabs.isNotEmpty()) {
            val stepPx = innerWidthPx.toFloat() / tabs.size
            pillMotion.stepDp = with(density) { stepPx.toDp().value }
        }
    }

    LaunchedEffect(safeSelectedIndex) {
        if (!scrubbing) {
            pillMotion.animateTo(safeSelectedIndex)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(floatingBarInsets)
            .padding(horizontal = FLOATING_BAR_GUTTER)
            .padding(bottom = NAV_BAR_LIFT),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = FLOATING_BAR_MAX_WIDTH)
                .fillMaxWidth()
                .heightIn(min = 62.dp),
            contentAlignment = Alignment.Center,
        ) {
            // 1. iOS 26 Liquid Glass capsule shell + resting flat pill + recorded tab row
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 62.dp)
                    .then(
                        if (!frostedGlassEnabled) {
                            Modifier.shadow(
                                elevation = 14.dp,
                                shape = pillShape,
                                ambientColor = Color.Black.copy(alpha = 0.28f),
                                spotColor = Color.Black.copy(alpha = 0.28f),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .opticalLiquidGlass(
                        shape = pillShape,
                        hazeState = hazeState,
                        enabled = frostedGlassEnabled,
                        onDarkBackdrop = onDarkBackdrop,
                        exportTo = if (!pillMotion.isFlat && opticalPillEnabled) barGlassExport else null,
                    )
                    .padding(4.dp)
                    .onSizeChanged {
                        innerWidthPx = it.width
                        innerHeightPx = it.height
                    }
                    .pointerInput(Unit) {
                        try {
                            var totalDrag = 0f
                            var dragStartFloat = 0f
                            var lastHapticIdx = 0
                            var activeDrag = false
                            detectHorizontalDragGestures(
                                onDragStart = { start ->
                                    val count = currentTabCount
                                    if (count <= 1 || size.width <= 0) {
                                        activeDrag = false
                                        return@detectHorizontalDragGestures
                                    }
                                    val tabW = size.width.toFloat() / count
                                    val rawX = if (currentIsRtl) size.width - start.x else start.x
                                    val touchedTab = (rawX / tabW).toInt().coerceIn(0, count - 1)
                                    dragStartFloat = if (touchedTab == currentSelectedIndex) {
                                        currentSelectedIndex.toFloat()
                                    } else {
                                        touchedTab.toFloat()
                                    }
                                    totalDrag = 0f
                                    lastHapticIdx = dragStartFloat.roundToInt()
                                    scrubTabFloat = dragStartFloat
                                    scrubbing = true
                                    activeDrag = true
                                    pillMotion.startDrag(dragStartFloat)
                                },
                                onDragEnd = {
                                    if (!activeDrag) return@detectHorizontalDragGestures
                                    activeDrag = false
                                    val landed = computeNavLandedIndex(scrubTabFloat, currentTabCount)
                                    scrubbing = false
                                    pillMotion.release(landed)
                                    if (landed != currentSelectedIndex) {
                                        currentOnSelectTab(landed)
                                    }
                                },
                                onDragCancel = {
                                    activeDrag = false
                                    scrubbing = false
                                    pillMotion.release(currentSelectedIndex)
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    if (!activeDrag) return@detectHorizontalDragGestures
                                    change.consume()
                                    val count = currentTabCount
                                    val tabW = size.width.toFloat() / count.coerceAtLeast(1)
                                    val dir = if (currentIsRtl) -1f else 1f
                                    totalDrag += dragAmount * dir
                                    val pos = computeNavScrubPosition(dragStartFloat, totalDrag, tabW, count)
                                    scrubTabFloat = pos
                                    pillMotion.dragTo(pos)
                                    val nearest = computeNavLandedIndex(pos, count)
                                    if (nearest != lastHapticIdx) {
                                        lastHapticIdx = nearest
                                        haptics.play(MusicaHaptic.Tick)
                                    }
                                },
                            )
                        } finally {
                            scrubbing = false
                        }
                    },
            ) {
                // Resting flat pill sits underneath icons when settled (0 active frame ticks).
                if (innerWidthPx > 0 && pillMotion.isFlat) {
                    val tabWidthPx = innerWidthPx.toFloat() / tabs.size
                    val tabWidthDp = with(density) { tabWidthPx.toDp() }
                    Box(modifier = Modifier.matchParentSize()) {
                        Box(
                            modifier = Modifier
                                .offset {
                                    val visualSlot = if (isRtl) (tabs.lastIndex - pillMotion.position) else pillMotion.position
                                    IntOffset((visualSlot * tabWidthPx).roundToInt(), 0)
                                }
                                .width(tabWidthDp)
                                .fillMaxHeight()
                                .drawBehind {
                                    val radius = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                                    drawRoundRect(color = capsuleColor, cornerRadius = radius)
                                    drawRoundRect(
                                        color = restingRim,
                                        cornerRadius = radius,
                                        style = Stroke(width = 0.6.dp.toPx()),
                                    )
                                },
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .recordAppBackdrop(
                            backdrop = tabRowExport,
                            enabled = !pillMotion.isFlat && opticalPillEnabled,
                            opaqueFloorColor = Color.Transparent,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val visualActiveIndex = if (scrubbing) {
                        computeNavLandedIndex(scrubTabFloat, tabs.size)
                    } else {
                        safeSelectedIndex
                    }
                    val labelStyle = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        letterSpacing = 0.3.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    tabs.forEachIndexed { index, tab ->
                        val active = visualActiveIndex == index
                        val tint by animateColorAsState(
                            targetValue = if (active) activeTint else inactiveTint,
                            animationSpec = if (reduceAnimation) snap() else tween(180),
                            label = "nav_tab_tint_$index",
                        )
                        val iconScale by animateFloatAsState(
                            targetValue = if (active && !reduceAnimation) 1.08f else 1f,
                            animationSpec = if (reduceAnimation) snap() else spring(dampingRatio = 0.72f, stiffness = 320f),
                            label = "nav_icon_scale_$index",
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 54.dp)
                                .then(if (index == tabs.lastIndex) searchTabModifier else Modifier)
                                .clip(pillShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Tab,
                                ) {
                                    scrubbing = false
                                    if (index == safeSelectedIndex) {
                                        haptics.play(MusicaHaptic.Tick)
                                        onActiveTabTap(index)
                                    } else {
                                        haptics.play(MusicaHaptic.Select)
                                        onSelectTab(index)
                                    }
                                }
                                .semantics { selected = active }
                                .padding(vertical = 5.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier
                                    .size(24.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                            )
                            Spacer(Modifier.height(1.dp))
                            Text(
                                text = tab.label,
                                style = labelStyle,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            // 2. Raised magnifying refractive selection pill drawn ABOVE the bar while in motion
            //    so it can inflate 9dp taller than the bar without clipping or relayout jitter.
            if (!pillMotion.isFlat && innerWidthPx > 0 && innerHeightPx > 0) {
                val insetPx = with(density) { 4.dp.toPx() }
                val growPx = with(density) { PILL_GROW_HEIGHT.toPx() }
                val tabWidthPx = innerWidthPx.toFloat() / tabs.size
                val restSize = Size(tabWidthPx, innerHeightPx.toFloat())
                val liftedSize = Size(tabWidthPx + growPx * 0.9f, innerHeightPx.toFloat() + growPx)
                GlassSelectionPill(
                    motion = pillMotion,
                    fillColor = capsuleColor,
                    barGlass = barGlassExport,
                    tabRow = tabRowExport,
                    frostedGlassEnabled = frostedGlassEnabled,
                    onDarkBackdrop = onDarkBackdrop,
                    modifier = Modifier
                        .matchParentSize()
                        .pillPlacement(
                            center = {
                                val visualSlot = if (isRtl) (tabs.lastIndex - pillMotion.position) else pillMotion.position
                                Offset(
                                    x = insetPx + (visualSlot + 0.5f) * tabWidthPx,
                                    y = insetPx + innerHeightPx * 0.5f,
                                )
                            },
                            size = { pillMotion.liveSize(restSize, liftedSize) },
                        ),
                )
            }
        }
    }
}

/**
 * Adaptive vertical Liquid Glass Navigation Rail for wide windows (tablets & foldables >= 600dp).
 */
@Composable
fun FloatingGlassNavRail(
    tabs: List<NavTabItem>,
    selectedIndex: Int,
    hazeState: HazeState,
    frostedGlassEnabled: Boolean,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onDarkBackdrop: Boolean = false,
    onActiveTabTap: (Int) -> Unit = {},
) {
    if (tabs.isEmpty()) return
    val haptics = LocalMusicaHaptics.current
    val reduceAnimation = LocalReduceAnimation.current
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val railShape = remember { ContinuousCornerShape(28.dp) }
    val itemShape = remember { ContinuousCornerShape(20.dp) }
    val capsuleColor = when {
        onDarkBackdrop -> Color.White.copy(alpha = 0.16f)
        frostedGlassEnabled -> glassIndicatorColor()
        isDark -> Color.White.copy(alpha = 0.14f)
        else -> Color.Black.copy(alpha = 0.09f)
    }
    val restingRim = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
    val contentBase = when {
        onDarkBackdrop -> Color.White
        frostedGlassEnabled -> glassContentColor()
        else -> MaterialTheme.colorScheme.primary
    }
    val activeTint = contentBase
    val inactiveTint = if (onDarkBackdrop || frostedGlassEnabled) {
        contentBase.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val safeSelectedIndex = selectedIndex.coerceIn(0, tabs.lastIndex)
    val performanceMode = LocalGlassPerformanceMode.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            )
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val compactHeight = maxHeight < 420.dp
        val railItemMinHeight = if (compactHeight) 48.dp else 58.dp
        val railItemSpacing = if (compactHeight) 2.dp else 6.dp
        val railItemVerticalPad = if (compactHeight) 5.dp else 8.dp
        Column(
            modifier = Modifier
                .widthIn(min = 82.dp, max = 96.dp)
                .then(
                    if (!frostedGlassEnabled) {
                        Modifier.shadow(
                            elevation = 14.dp,
                            shape = railShape,
                            ambientColor = Color.Black.copy(alpha = 0.24f),
                            spotColor = Color.Black.copy(alpha = 0.24f),
                        )
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (frostedGlassEnabled && performanceMode) {
                        Modifier.lightweightGlass(
                            shape = railShape,
                            enabled = true,
                            onDarkBackdrop = onDarkBackdrop,
                            floatingChrome = true,
                        )
                    } else {
                        Modifier.frostedGlass(
                            hazeState = hazeState,
                            shape = railShape,
                            enabled = frostedGlassEnabled,
                            onDarkBackdrop = onDarkBackdrop,
                        )
                    },
                )
                .verticalScroll(rememberScrollState())
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(railItemSpacing),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val labelStyle = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                lineHeight = 13.sp,
                letterSpacing = 0.25.sp,
                fontWeight = FontWeight.Medium,
            )
            tabs.forEachIndexed { index, tab ->
                val active = index == safeSelectedIndex
                val tint by animateColorAsState(
                    targetValue = if (active) activeTint else inactiveTint,
                    animationSpec = if (reduceAnimation) snap() else tween(180),
                    label = "rail_tab_tint_$index",
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = railItemMinHeight)
                        .clip(itemShape)
                        .then(
                            if (active) {
                                Modifier
                                    .background(capsuleColor)
                                    .border(0.6.dp, restingRim, itemShape)
                            } else {
                                Modifier
                            },
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                        ) {
                            if (index == safeSelectedIndex) {
                                haptics.play(MusicaHaptic.Tick)
                                onActiveTabTap(index)
                            } else {
                                haptics.play(MusicaHaptic.Select)
                                onSelectTab(index)
                            }
                        }
                        .semantics { selected = active }
                        .padding(horizontal = 6.dp, vertical = railItemVerticalPad),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = tab.label,
                        style = labelStyle,
                        color = tint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
