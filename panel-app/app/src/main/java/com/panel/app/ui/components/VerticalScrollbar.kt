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
private class MeasuredHeightCache {
    val heights = HashMap<Int, Int>()
    val keys = HashMap<Int, Any>()
    var sum: Long = 0L

    fun clear() {
        heights.clear()
        keys.clear()
        sum = 0L
    }

    fun record(index: Int, key: Any, heightPx: Int) {
        if (heightPx <= 0) return
        val prevKey = keys[index]
        if (prevKey != null && prevKey != key) {
            // 同索引对应的 item key 发生变化（搜索过滤/重排），清空旧缓存避免脏高度残留
            clear()
        }
        val prevHeight = heights.put(index, heightPx)
        if (prevHeight != null) {
            sum += (heightPx - prevHeight).toLong()
        } else {
            sum += heightPx.toLong()
        }
        keys[index] = key
    }

    val count: Int get() = heights.size
    fun heightOf(index: Int): Int? = heights[index]
}

@Composable
fun VerticalScrollbar(
    state: LazyListState,
    modifier: Modifier = Modifier
) {
    val canScroll = state.canScrollForward || state.canScrollBackward
    if (!canScroll) return

    val layoutInfo = state.layoutInfo
    val total = layoutInfo.totalItemsCount
    val visibleItems = layoutInfo.visibleItemsInfo
    if (total <= 0 || visibleItems.isEmpty()) return

    val spacing = layoutInfo.mainAxisItemSpacing.coerceAtLeast(0)
    val viewportPx = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(1)

    // 缓存已测量条目的像素高度（含 spacing）并校验 key，O(1) 维护总和，避免换行日志/分组折叠导致滑块跳变
    val heightCache = remember(state) { MeasuredHeightCache() }
    val needsReset = total < heightCache.count || visibleItems.any { item ->
        val prevKey = heightCache.keys[item.index]
        prevKey != null && prevKey != item.key
    }
    if (needsReset) {
        heightCache.clear()
    }
    for (item in visibleItems) {
        heightCache.record(item.index, item.key, item.size + spacing)
    }

    val measuredCount = heightCache.count
    val measuredSum = heightCache.sum
    val avgItemPx = if (measuredCount > 0) {
        (measuredSum.toFloat() / measuredCount).coerceAtLeast(1f)
    } else {
        (visibleItems.sumOf { it.size + spacing }.toFloat() / visibleItems.size).coerceAtLeast(1f)
    }

    val paddingPx = (layoutInfo.beforeContentPadding + layoutInfo.afterContentPadding).toFloat()
    val unknownCount = (total - measuredCount).coerceAtLeast(0)
    val estimatedTotalPx = (measuredSum.toFloat() + unknownCount * avgItemPx + paddingPx - spacing)
        .coerceAtLeast(viewportPx.toFloat())
    val maxScrollPx = (estimatedTotalPx - viewportPx).coerceAtLeast(1f)

    val firstInfo = visibleItems.first()
    val firstIndex = firstInfo.index
    var offsetBeforeFirst = layoutInfo.beforeContentPadding.toFloat()
    for (i in 0 until firstIndex) {
        offsetBeforeFirst += heightCache.heightOf(i)?.toFloat() ?: avgItemPx
    }
    val currentScrollPx = (offsetBeforeFirst - firstInfo.offset).coerceAtLeast(0f)

    val progress = when {
        !state.canScrollBackward -> 0f
        !state.canScrollForward -> 1f
        else -> (currentScrollPx / maxScrollPx).coerceIn(0f, 1f)
    }
    val thumbFraction = (viewportPx.toFloat() / estimatedTotalPx).coerceIn(0.06f, 0.85f)

    val scope = rememberCoroutineScope()
    ScrollbarTrack(
        thumbFraction = thumbFraction,
        progress = progress,
        isScrolling = state.isScrollInProgress,
        onSeekFraction = { frac ->
            scope.launch {
                when {
                    frac <= 0.005f -> state.scrollToItem(0, 0)
                    frac >= 0.995f -> {
                        state.scrollToItem((total - 1).coerceAtLeast(0))
                        state.dispatchRawDelta(Float.MAX_VALUE)
                    }
                    else -> {
                        val targetPx = (frac * maxScrollPx).coerceAtLeast(0f)
                        var acc = layoutInfo.beforeContentPadding.toFloat()
                        var targetIdx = 0
                        var targetOffset = 0
                        for (i in 0 until total) {
                            val itemH = heightCache.heightOf(i)?.toFloat() ?: avgItemPx
                            if (acc + itemH > targetPx || i == total - 1) {
                                targetIdx = i
                                targetOffset = (targetPx - acc).roundToInt().coerceAtLeast(0)
                                break
                            }
                            acc += itemH
                        }
                        state.scrollToItem(targetIdx, targetOffset)
                    }
                }
            }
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
