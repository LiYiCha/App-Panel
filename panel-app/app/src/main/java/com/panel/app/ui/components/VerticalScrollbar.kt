package com.panel.app.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 成熟竖向滚动滑块（支持 LazyListState 与 ScrollState）：
 * - 不可滚动时自动隐藏（不占宽度）；
 * - 整条 16dp 轨道均可点击跳转或按住平滑拖拽，pointerInput 不会因列表动态加载而中断；
 * - 滚动/拖动时高亮并微加宽，静止后柔和淡出至低透明度以便随时抓取。
 */
@Composable
fun VerticalScrollbar(
    state: LazyListState,
    modifier: Modifier = Modifier
) {
    val canScroll = state.canScrollForward || state.canScrollBackward
    if (!canScroll) return

    val layoutInfo = state.layoutInfo
    val total = layoutInfo.totalItemsCount
    val visible = layoutInfo.visibleItemsInfo.size
    if (total <= 0 || visible <= 0) return

    val firstInfo = layoutInfo.visibleItemsInfo.firstOrNull()
    val firstIndex = firstInfo?.index ?: 0
    val itemSize = firstInfo?.size?.coerceAtLeast(1) ?: 1
    val subOffset = (firstInfo?.let { -it.offset.toFloat() / itemSize } ?: 0f).coerceIn(0f, 1f)
    val scrollableItems = (total - visible).coerceAtLeast(1).toFloat()
    val progress = ((firstIndex + subOffset) / scrollableItems).coerceIn(0f, 1f)
    val thumbFraction = (visible.toFloat() / total).coerceIn(0.08f, 0.85f)

    val scope = rememberCoroutineScope()
    ScrollbarTrack(
        thumbFraction = thumbFraction,
        progress = progress,
        isScrolling = state.isScrollInProgress,
        onSeekFraction = { frac ->
            val maxIdx = (total - 1).coerceAtLeast(0)
            val targetIdx = (frac * (total - visible).coerceAtLeast(1)).roundToInt().coerceIn(0, maxIdx)
            scope.launch { state.scrollToItem(targetIdx) }
        },
        modifier = modifier
    )
}

/**
 * ScrollState 重载：适用于 verticalScroll(rememberScrollState()) 页面（如长文本/日志/编辑预览）。
 */
@Composable
fun VerticalScrollbar(
    state: ScrollState,
    modifier: Modifier = Modifier
) {
    val maxVal = state.maxValue
    if (maxVal <= 0) return

    val progress = (state.value.toFloat() / maxVal).coerceIn(0f, 1f)
    val scope = rememberCoroutineScope()

    BoxWithConstraints(modifier) {
        val viewportPx = with(LocalDensity.current) { maxHeight.toPx() }.coerceAtLeast(1f)
        val thumbFraction = (viewportPx / (viewportPx + maxVal)).coerceIn(0.08f, 0.85f)

        ScrollbarTrack(
            thumbFraction = thumbFraction,
            progress = progress,
            isScrolling = state.isScrollInProgress,
            onSeekFraction = { frac ->
                val target = (frac * maxVal).roundToInt().coerceIn(0, maxVal)
                scope.launch { state.scrollTo(target) }
            },
            modifier = Modifier.fillMaxHeight()
        )
    }
}

@Composable
private fun ScrollbarTrack(
    thumbFraction: Float,
    progress: Float,
    isScrolling: Boolean,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var isDragging by remember { mutableStateOf(false) }
    var activeHighlight by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { isDragging = false }
    }

    LaunchedEffect(isScrolling, isDragging) {
        if (isScrolling || isDragging) {
            activeHighlight = true
        } else {
            delay(1100L)
            activeHighlight = false
        }
    }

    val thumbAlpha by animateFloatAsState(
        targetValue = when {
            isDragging -> 0.92f
            activeHighlight -> 0.70f
            else -> 0.26f
        },
        animationSpec = tween(durationMillis = if (activeHighlight) 120 else 320),
        label = "scrollbar_alpha"
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 6.dp else 4.dp,
        animationSpec = tween(durationMillis = 140),
        label = "scrollbar_width"
    )

    BoxWithConstraints(
        modifier = modifier
            .width(16.dp)
            .padding(end = 2.dp)
    ) {
        val density = LocalDensity.current
        val trackHeightPx = with(density) { maxHeight.toPx() }
        val thumbHeightDp = (maxHeight * thumbFraction).coerceAtLeast(28.dp)
        val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
        val maxOffsetPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        var dragOffsetPx by remember { mutableFloatStateOf(0f) }

        // 使用 rememberUpdatedState，保证 pointerInput(Unit) 不会因分页加载导致 maxOffsetPx 变化而中断拖拽
        val currentProgress by rememberUpdatedState(progress)
        val currentMaxOffsetPx by rememberUpdatedState(maxOffsetPx)
        val currentThumbHeightPx by rememberUpdatedState(thumbHeightPx)
        val currentOnSeekFraction by rememberUpdatedState(onSeekFraction)

        val thumbColor = if (isDragging) {
            MaterialTheme.colorScheme.primary.copy(alpha = thumbAlpha)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = thumbAlpha)
        }

        // 整条 16dp 宽轨道同时承载点击跳转与拖拽，避免手指偏出 4dp 滑块就拖不动
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(16.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val frac = ((offset.y - currentThumbHeightPx * 0.5f) / currentMaxOffsetPx)
                            .coerceIn(0f, 1f)
                        currentOnSeekFraction(frac)
                    }
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { startOffset ->
                            isDragging = true
                            val curThumbTop = currentMaxOffsetPx * currentProgress
                            val curThumbBottom = curThumbTop + currentThumbHeightPx
                            dragOffsetPx = if (startOffset.y in (curThumbTop - 16f)..(curThumbBottom + 16f)) {
                                curThumbTop
                            } else {
                                (startOffset.y - currentThumbHeightPx * 0.5f).coerceIn(0f, currentMaxOffsetPx)
                            }
                            currentOnSeekFraction((dragOffsetPx / currentMaxOffsetPx).coerceIn(0f, 1f))
                        },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            dragOffsetPx = (dragOffsetPx + dragAmount).coerceIn(0f, currentMaxOffsetPx)
                            currentOnSeekFraction((dragOffsetPx / currentMaxOffsetPx).coerceIn(0f, 1f))
                        }
                    )
                }
        )

        // 可见滑块胶囊
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset {
                    val yPx = if (isDragging) dragOffsetPx else (maxOffsetPx * progress)
                    IntOffset(0, yPx.roundToInt())
                }
                .width(thumbWidth)
                .height(thumbHeightDp)
                .clip(RoundedCornerShape(3.dp))
                .background(thumbColor)
        )
    }
}
