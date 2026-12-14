package remix.myplayer.ui.screen.playing

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import remix.myplayer.lyric.LyricLine
import remix.myplayer.lyric.PerWordLyricLine
import remix.myplayer.ui.theme.LocalTheme
import remix.myplayer.ui.widget.common.TextSecondary
import remix.myplayer.ui.widget.lyric.LyricMultiLine
import remix.myplayer.util.ext.clickWithRipple
import remix.myplayer.viewmodel.playbackViewModel
import kotlin.math.abs
import kotlin.math.max

const val DEFAULT_TEXT_SIZE = 15f
private val DEFAULT_ANIM_SPEC =
  tween<Float>(durationMillis = 400, easing = FastOutSlowInEasing)
private const val HIGHLIGHT_SCALE = 1.2f
private const val LYRIC_WIDTH_FRACTION = 1f / HIGHLIGHT_SCALE

@Composable
internal fun LyricContainer(
  modifier: Modifier,
  lyrics: List<LyricLine>,
  rawProgress: Long,
  rawDuration: Long,
  offset: Long,
  fontScale: Float
) {
  val seekBarUiState by playbackViewModel.seekBarUiState.collectAsStateWithLifecycle()
  val progress = (seekBarUiState.uiProgress ?: rawProgress) + offset
  val duration = rawDuration + offset

  val playbackVM = playbackViewModel
  // 改成 LazyColumn：只组合视口内的行。长音频配长歌词（几千行）时，
  // 旧实现用 Column 一次性组合全部行，每行还带一个缩放动画，必然掉帧。
  val listState = rememberLazyListState()
  var highlightIndex by remember(lyrics) {
    mutableIntStateOf(0)
  }

  // 用户是否在滑动
  var dragging by remember {
    mutableStateOf(false)
  }
  // 是否允许外部更新进度
  var allowProgressUpdates by remember {
    mutableStateOf(true)
  }

  var viewportHeightPx by remember { mutableIntStateOf(0) }

  // 拖动时视口中心所在的行，代替旧的全局坐标扫描
  val centerLineIndex by remember {
    derivedStateOf {
      if (allowProgressUpdates || viewportHeightPx == 0 || lyrics.isEmpty()) {
        return@derivedStateOf -1
      }
      val layout = listState.layoutInfo
      val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
      layout.visibleItemsInfo
        .minByOrNull { abs((it.offset + it.size / 2f) - center) }
        ?.index ?: -1
    }
  }

  val fontSize = (fontScale * DEFAULT_TEXT_SIZE).sp

  Box(modifier = modifier, contentAlignment = Alignment.CenterStart) {
    LazyColumn(
      state = listState,
      modifier = modifier
        .fillMaxSize()
        .onSizeChanged { viewportHeightPx = it.height }
        .nestedScroll(remember {
          object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
              if (source == NestedScrollSource.UserInput && available.y != 0f) {
                dragging = true
              }
              return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
              // 惯性滚动结束后，认为不再滑动
              dragging = false
              return super.onPostFling(consumed, available)
            }
          }
        }),
      contentPadding = PaddingValues(
        vertical = with(LocalDensity.current) { (viewportHeightPx / 2).toDp() }
      ),
      verticalArrangement = Arrangement.spacedBy(8.dp),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      itemsIndexed(
        items = lyrics,
        key = { index, _ -> index }
      ) { index, line ->
        val isHighLight = index == highlightIndex
        val showSeek = !allowProgressUpdates && index == centerLineIndex
        val renderAsHighlight = isHighLight || showSeek
        val scale by animateFloatAsState(
          targetValue = if (isHighLight) HIGHLIGHT_SCALE else 1.0f,
          animationSpec = DEFAULT_ANIM_SPEC
        )
        val scaleModifier = if (abs(scale - 1f) > 0.001f) {
          Modifier.graphicsLayer(scaleX = scale, scaleY = scale)
        } else {
          Modifier
        }
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
          contentAlignment = Alignment.Center
        ) {
          Column(
            modifier = Modifier
              // 预留缩放后的空间，避免高亮时长句被裁切
              .fillMaxWidth(LYRIC_WIDTH_FRACTION)
              .then(scaleModifier)
              .clickWithRipple(circle = false) {
                playbackVM.setProgress(line.time)
                allowProgressUpdates = true
              },
            horizontalAlignment = Alignment.CenterHorizontally
          ) {
            if (renderAsHighlight) {
              val endTime = max(line.time, lyrics.getOrNull(index + 1)?.time ?: duration)

              LyricMultiLine(
                LocalTheme.current.textPrimary,
                LocalTheme.current.textSecondary,
                fontSize = fontSize,
                // 如果是逐行歌词并且允许更新进度则分开绘制，否则只绘制已唱
                if (allowProgressUpdates && isHighLight && line is PerWordLyricLine) {
                  line.getProgress(
                    progress.coerceIn(line.time, endTime),
                    endTime
                  )
                } else null,
                line,
              )
            } else {
              TextSecondary(
                line.content,
                fontSize = fontSize,
                maxLine = Int.MAX_VALUE,
                textAlign = TextAlign.Center
              )
            }

            if (!line.translation.isNullOrEmpty()) {
              TextSecondary(
                line.translation ?: "",
                fontSize = 15.sp,
                maxLine = Int.MAX_VALUE,
                textAlign = TextAlign.Center
              )
            }
          }

        }
      }
    }

    if (!allowProgressUpdates && centerLineIndex in lyrics.indices) {
      TextSecondary(
        lyrics[centerLineIndex].formattedTime,
        modifier = Modifier
          .align(Alignment.CenterEnd)
          .padding(end = 8.dp)
      )
    }
  }

  // 滚动到视图中心
  LaunchedEffect(highlightIndex, viewportHeightPx, allowProgressUpdates) {
    if (lyrics.isEmpty() || viewportHeightPx == 0 || !allowProgressUpdates) return@LaunchedEffect
    listState.centerItem(
      index = highlightIndex.coerceIn(0, lyrics.lastIndex),
      animate = !seekBarUiState.interacting
    )
  }

  // 进度更新
  LaunchedEffect(progress, lyrics) {
    if (!dragging && allowProgressUpdates) {
      val newIndex =
        lyrics.binarySearchBy(progress) { it.time }.let { if (it < 0) -(it + 1) - 1 else it }
      if (newIndex != highlightIndex) {
        highlightIndex = newIndex.coerceAtLeast(0)
      }
    }
  }

  // 停止滑动2s后才能更新进度
  LaunchedEffect(dragging) {
    if (dragging) {
      allowProgressUpdates = false
      return@LaunchedEffect
    }
    delay(2000)
    allowProgressUpdates = true
  }

  // 滑动结束400ms后吸附到中间行
  LaunchedEffect(dragging) {
    if (viewportHeightPx == 0 || dragging) {
      return@LaunchedEffect
    }

    delay(DEFAULT_ANIM_SPEC.durationMillis.toLong())
    val targetLine = centerLineIndex
    if (targetLine == -1) return@LaunchedEffect

    if (highlightIndex != targetLine) {
      highlightIndex = targetLine
    } else {
      listState.centerItem(targetLine, animate = true)
    }
  }
}

/**
 * 把第 [index] 行滚到视口正中。
 *
 * 先看这行是否已经组合（在可见范围内）：可见就直接按像素差滚动，保留平滑动画；
 * 不可见就先滚到它，再补一次居中偏移。
 */
private suspend fun LazyListState.centerItem(index: Int, animate: Boolean) {
  val layout = layoutInfo
  val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
  val visible = layout.visibleItemsInfo.firstOrNull { it.index == index }

  if (visible != null) {
    val delta = (visible.offset + visible.size / 2f) - center
    if (abs(delta) < 1f) return
    if (animate) {
      animateScrollBy(delta, DEFAULT_ANIM_SPEC)
    } else {
      scrollBy(delta)
    }
    return
  }

  if (animate) {
    animateScrollToItem(index)
  } else {
    scrollToItem(index)
  }

  val after = layoutInfo
  val item = after.visibleItemsInfo.firstOrNull { it.index == index } ?: return
  val centerAfter = (after.viewportStartOffset + after.viewportEndOffset) / 2f
  val delta = (item.offset + item.size / 2f) - centerAfter
  if (abs(delta) >= 1f) {
    scrollBy(delta)
  }
}
