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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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
import dev.chrisbanes.haze.HazeState
import kotlin.math.abs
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
 * - High-contrast adaptive white/black glass content tints (26dp glyph + 10sp tracked label)
 * - Horizontal drag-to-scrub across tabs with haptic ticks & elastic edge resistance
 * - Lifted elastic stretch/squash physics on the sliding active capsule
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
) {
    if (tabs.isEmpty()) return
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val reduceAnimation = LocalReduceAnimation.current
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val pillShape = RoundedCornerShape(percent = 50)
    val activePillShape = RoundedCornerShape(24.dp)
    val capsuleColor = when {
        onDarkBackdrop -> Color.White.copy(alpha = 0.16f)
        frostedGlassEnabled -> glassIndicatorColor()
        isDark -> Color.White.copy(alpha = 0.14f)
        else -> Color.Black.copy(alpha = 0.09f)
    }
    val liftedRimColor = if (isDark) Color.White.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.14f)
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

    var scrubbing by remember { mutableStateOf(false) }
    var scrubTabFloat by remember { mutableFloatStateOf(safeSelectedIndex.toFloat()) }
    var innerWidthPx by remember { mutableIntStateOf(0) }

    val targetFloat = if (scrubbing) scrubTabFloat else safeSelectedIndex.toFloat()
    val animatedIndex by animateFloatAsState(
        targetValue = targetFloat,
        animationSpec = when {
            reduceAnimation -> snap()
            scrubbing -> spring(dampingRatio = 0.92f, stiffness = 900f)
            else -> spring(dampingRatio = 0.72f, stiffness = 320f)
        },
        label = "nav_pill_index",
    )
    val liftProgress by animateFloatAsState(
        targetValue = if (scrubbing && !reduceAnimation) 1f else 0f,
        animationSpec = if (reduceAnimation) snap() else spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "nav_pill_lift",
    )
    // Elastic liquid stretch/squash proportional to travel lag + subtle lift while held
    val travelLag = if (reduceAnimation) 0f else abs(targetFloat - animatedIndex).coerceAtMost(1.0f)
    val pillScaleX = 1f + travelLag * 0.16f + liftProgress * 0.05f
    val pillScaleY = 1f - travelLag * 0.08f + liftProgress * 0.06f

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
                .frostedGlass(
                    hazeState = hazeState,
                    shape = pillShape,
                    enabled = frostedGlassEnabled,
                    onDarkBackdrop = onDarkBackdrop,
                )
                .padding(4.dp)
                .onSizeChanged { innerWidthPx = it.width }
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
                            },
                            onDragEnd = {
                                if (!activeDrag) return@detectHorizontalDragGestures
                                activeDrag = false
                                val landed = computeNavLandedIndex(scrubTabFloat, currentTabCount)
                                scrubbing = false
                                if (landed != currentSelectedIndex) {
                                    currentOnSelectTab(landed)
                                }
                            },
                            onDragCancel = {
                                activeDrag = false
                                scrubbing = false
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
                                val nearest = computeNavLandedIndex(pos, count)
                                if (nearest != lastHapticIdx) {
                                    lastHapticIdx = nearest
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                        )
                    } finally {
                        scrubbing = false
                    }
                },
        ) {
            val rimAlpha = maxOf(liftProgress, travelLag * 0.85f)

            // Sliding elastic active capsule sized dynamically to the Row height (scales safely at 200% text)
            val restingRim = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
            val capsuleRimColor = if (rimAlpha > 0.05f) {
                liftedRimColor.copy(alpha = (liftedRimColor.alpha * rimAlpha).coerceAtLeast(restingRim.alpha))
            } else {
                restingRim
            }
            if (innerWidthPx > 0) {
                val tabWidthPx = innerWidthPx.toFloat() / tabs.size
                val tabWidthDp = with(density) { tabWidthPx.toDp() }
                Box(modifier = Modifier.matchParentSize()) {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset((animatedIndex * tabWidthPx).roundToInt(), 0) }
                            .width(tabWidthDp)
                            .fillMaxHeight()
                            .graphicsLayer {
                                scaleX = pillScaleX
                                scaleY = pillScaleY
                            }
                            .clip(activePillShape)
                            .background(capsuleColor)
                            .border(
                                width = if (rimAlpha > 0.05f) 0.8.dp else 0.6.dp,
                                color = capsuleRimColor,
                                shape = activePillShape,
                            ),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp),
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
                            .clip(pillShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                            ) {
                                scrubbing = false
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (index == safeSelectedIndex) {
                                    onActiveTabTap(index)
                                } else {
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
    val haptics = LocalHapticFeedback.current
    val reduceAnimation = LocalReduceAnimation.current
    val isDark = onDarkBackdrop || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val railShape = RoundedCornerShape(28.dp)
    val itemShape = RoundedCornerShape(20.dp)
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

    Box(
        modifier = modifier
            .fillMaxHeight()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            )
            .padding(start = 12.dp, end = 6.dp, top = 16.dp, bottom = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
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
                .frostedGlass(
                    hazeState = hazeState,
                    shape = railShape,
                    enabled = frostedGlassEnabled,
                    onDarkBackdrop = onDarkBackdrop,
                )
                .verticalScroll(rememberScrollState())
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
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
                        .heightIn(min = 58.dp)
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
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (index == safeSelectedIndex) {
                                onActiveTabTap(index)
                            } else {
                                onSelectTab(index)
                            }
                        }
                        .semantics { selected = active }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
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
