package remix.myplayer.ui.widget.lyric

import android.content.SharedPreferences

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import remix.myplayer.R
import remix.myplayer.data.prefs.DesktopLyricPrefs
import remix.myplayer.data.prefs.DesktopLyricPrefs.Companion.ELLIPSIS
import remix.myplayer.data.prefs.DesktopLyricPrefs.Companion.HIDE_PANEL_DELAY
import remix.myplayer.lyric.CurrentNextLyricsLine
import remix.myplayer.lyric.LyricManager
import remix.myplayer.service.Command
import remix.myplayer.service.playback.MusicStateSource
import remix.myplayer.ui.dialog.ColorSpace
import remix.myplayer.ui.theme.ThemeController
import remix.myplayer.ui.widget.app.rememberSmoothPosition
import remix.myplayer.util.MusicUtil.makeCmdIntent
import remix.myplayer.util.Util.sendLocalBroadcast
import remix.myplayer.util.ext.CenterInBox
import remix.myplayer.util.ext.clickWithRipple
import remix.myplayer.util.ext.clickableWithoutRipple
import remix.myplayer.util.ext.isTablet

@Composable
fun DesktopLyricOverlay(
  lyricManager: LyricManager,
  themeController: ThemeController,
  onLock: () -> Unit,
  onDragStart: () -> Unit,
  onDrag: (PointerInputChange, Float, Float) -> Unit,
  onDragEnd: () -> Unit,
  onLyricHeight: (Int) -> Unit,
  onWindowHeight: (Int) -> Unit = {},
  onWidth: (Int) -> Unit = {}
) {
  val uiState by lyricManager.desktopUiState.collectAsStateWithLifecycle()

  var showPanel by remember {
    mutableStateOf(false)
  }
  var showSetting by remember {
    mutableStateOf(false)
  }
  var showSizeContainer by remember {
    mutableStateOf(true)
  }

  val desktopLyricPrefs = lyricManager.desktopLyricPrefs
  val fontSizeRange = if (LocalContext.current.isTablet()) {
    DESKTOP_LYRIC_FONT_SIZE_RANGE_LARGE_SCREEN
  } else {
    DESKTOP_LYRIC_FONT_SIZE_RANGE_DEFAULT
  }

  var firstLineSize by remember {
    mutableFloatStateOf(desktopLyricPrefs.firstLineSize)
  }
  var secondLineSize by remember {
    mutableFloatStateOf(desktopLyricPrefs.secondLineSize)
  }

  var sungColor by remember {
    val savedColor = desktopLyricPrefs.sungColor
    mutableStateOf(if (savedColor != 0) Color(savedColor) else themeController.appTheme.primary)
  }

  val unSungColor = Color(desktopLyricPrefs.unSungColor)
  val translationColor = Color(desktopLyricPrefs.translationColor)

  // 水平方向不再自由拖动，位置只由"对齐方式"决定（左/中/右）。
  // 对齐值直接监听 SharedPreferences，设置里改完立刻重排，不依赖上层是否转发了状态。
  var align by remember { mutableIntStateOf(desktopLyricPrefs.align) }

  DisposableEffect(desktopLyricPrefs) {
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == DesktopLyricPrefs.ALIGN) {
        align = desktopLyricPrefs.align
      }
    }
    desktopLyricPrefs.sp.registerOnSharedPreferenceChangeListener(listener)
    onDispose { desktopLyricPrefs.sp.unregisterOnSharedPreferenceChangeListener(listener) }
  }

  var interactionTrigger by remember { mutableIntStateOf(0) }
  fun markInteraction() {
    interactionTrigger++
  }

  // 窗口宽度固定为整屏，歌词在窗口内部按对齐方式定位：
  // 这样换句时只有 Compose 内部重排，窗口自身不再移动，彻底没有左右跳
  val areaWidthPx = with(LocalDensity.current) {
    (LocalConfiguration.current.screenWidthDp.dp - DESKTOP_LYRIC_SIDE_INSET * 2).toPx()
  }
  var lyricWidthPx by remember { mutableIntStateOf(0) }
  // -1 表示"跟随对齐方式"，拖过之后就是用户自定的绝对左边位置
  var dragLeftPx by remember { mutableIntStateOf(-1) }

  LaunchedEffect(align) { dragLeftPx = -1 }

  val alignedLeftPx = when (align) {
    DesktopLyricPrefs.ALIGN_RIGHT -> (areaWidthPx - lyricWidthPx).coerceAtLeast(0f)
    DesktopLyricPrefs.ALIGN_CENTER -> ((areaWidthPx - lyricWidthPx) / 2f).coerceAtLeast(0f)
    else -> 0f
  }
  val maxLeftPx = (areaWidthPx - lyricWidthPx).coerceAtLeast(0f)
  val currentLeftPx = if (dragLeftPx >= 0) {
    dragLeftPx.toFloat().coerceIn(0f, maxLeftPx)
  } else {
    alignedLeftPx.coerceIn(0f, maxLeftPx)
  }

  Column(
    modifier = Modifier
      .padding(vertical = WINDOW_VERTICAL_PADDING)
      .onSizeChanged {
        onWindowHeight(it.height)
        onWidth(it.width)
      }
  ) {
    // 歌词、关闭按钮、控制面板叠在同一块区域：后两者盖在歌词上方，不额外占屏高
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = DESKTOP_LYRIC_SIDE_INSET)
    ) {
      // 歌词本体（可上下左右拖动 / 点击唤出面板）
      // 按对齐方式贴在窗口的对应边上：控制面板弹出时窗口会被面板撑宽，
      // 这层对齐保证歌词仍然贴着右/中/左，不会突然跳到左边
      Box(
        modifier = Modifier
          .wrapContentWidth()
          // 横向位置由对齐方式/拖动结果决定（窗口本身不再移动）：
          // 右对齐钉住右边缘、居中钉住中心、左对齐钉住左边缘，换句只改另一侧
          .offset { IntOffset(currentLeftPx.roundToInt(), 0) }
          .pointerInput(uiState.locked) {
            if (uiState.locked) return@pointerInput
            detectDragGestures(
              onDragStart = {
                dragLeftPx = currentLeftPx.roundToInt()
                onDragStart()
              },
              onDrag = { change, dragAmount ->
                change.consume()
                // 横向位移在窗口内部消化，纵向交给窗口移动
                val next = (dragLeftPx.toFloat() + dragAmount.x).coerceIn(0f, maxLeftPx)
                dragLeftPx = next.roundToInt()
                onDrag(change, 0f, dragAmount.y)
              },
              onDragEnd = { onDragEnd() }
            )
          }
          .clickableWithoutRipple(enabled = !uiState.locked) {
            showPanel = !showPanel
            markInteraction()
          },
      ) {
        Column(
          modifier = Modifier
            // 歌词最大宽度锁在屏幕内（左右各留 SIDE_INSET），
            // 否则超长句会把 WRAP_CONTENT 窗口撑得比屏幕还宽，右对齐时整行被右边缘切掉
            .widthIn(
              max = LocalConfiguration.current.screenWidthDp.dp -
                DESKTOP_LYRIC_SIDE_INSET * 2
            )
            .onSizeChanged {
              onLyricHeight(it.height)
              if (it.width != lyricWidthPx) lyricWidthPx = it.width
            },
          horizontalAlignment = Alignment.Start
        ) {
          DesktopLyricLines(
            lyricManager = lyricManager,
            uiState = uiState,
            firstLineSize = firstLineSize,
            secondLineSize = secondLineSize,
            sungColor = sungColor,
            unSungColor = unSungColor,
            translationColor = translationColor,
            align = align
          )
        }
      }

      // 关闭按钮盖在歌词上方（同层级后置，保证能收到点击），不占额外高度
      Image(
        modifier = Modifier
          .clickWithRipple(enabled = showPanel) {
            lyricManager.setDesktopLyricEnabled(false)
          }
          .size(dimensionResource(R.dimen.desktop_lyrics_slider_icon_size))
          .padding(dimensionResource(R.dimen.desktop_lyrics_slider_icon_padding))
          .align(
            when (align) {
              DesktopLyricPrefs.ALIGN_LEFT -> Alignment.TopStart
              DesktopLyricPrefs.ALIGN_RIGHT -> Alignment.TopEnd
              else -> Alignment.TopCenter
            }
          )
          .alpha(if (showPanel) 1f else 0f),
        painter = painterResource(R.drawable.ic_close_white_24dp),
        contentDescription = "DkpClose"
      )

      // 控制面板：同一层里按对齐贴底覆盖在歌词上，不再另起一行
      if (showPanel) {
        val panelAlignment = when (align) {
          DesktopLyricPrefs.ALIGN_LEFT -> Alignment.BottomStart
          DesktopLyricPrefs.ALIGN_RIGHT -> Alignment.BottomEnd
          else -> Alignment.BottomCenter
        }
        Column(
          modifier = Modifier
            .align(panelAlignment)
            .width(DESKTOP_LYRIC_PANEL_WIDTH)
            .clip(RoundedCornerShape(8.dp))
            .background(colorResource(R.color.desktop_lyrics_window_background))
            .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
      // 控制按钮
      val buttons = resolveControls(
        uiState.playing,
        onClickLock = {
          showPanel = false
          onLock()
        },
        onClickSetting = {
          showSetting = !showSetting
          markInteraction()
        })
      Row(
        modifier = Modifier.fillMaxWidth()
      ) {
        buttons.map { action ->
          CenterInBox(
            modifier = Modifier
              .weight(1f)
          ) {
            Icon(
              modifier = Modifier
                .clickWithRipple(true) {
                  action.action()
                  markInteraction()
                }
                .size(dimensionResource(R.dimen.desktop_lyrics_control_button_size))
                .padding(dimensionResource(R.dimen.desktop_lyrics_control_button_padding)),
              painter = painterResource(action.icon),
              contentDescription = action.contentDescription,
              tint = colorResource(R.color.desktop_lyrics_control_color)
            )
          }
        }
      }

      if (showSetting) {
        // 分割线
        HorizontalDivider(
          modifier = Modifier.fillMaxWidth(),
          thickness = DividerDefaults.Thickness,
          color = colorResource(R.color.desktop_lyric_divider_color)
        )

        // 设置面板(字体+颜色)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Icon(
            modifier = Modifier
              .clickWithRipple {
                showSizeContainer = !showSizeContainer
                markInteraction()
              }
              .size(dimensionResource(R.dimen.desktop_lyrics_control_button_size))
              .padding(dimensionResource(R.dimen.desktop_lyrics_control_button_padding)),
            painter = painterResource(if (showSizeContainer) R.drawable.ic_palette_24dp else R.drawable.ic_font_download_24),
            contentDescription = "DkpFontSizeAndColor",
            tint = colorResource(R.color.desktop_lyrics_control_color)
          )

          Box(modifier = Modifier.weight(1f)) {
            if (showSizeContainer) {
              FontSizeContainer(
                firstLineSize,
                secondLineSize,
                fontSizeRange,
                sungColor,
                onInteractingStatusChange = {
                  if (it) {
                    markInteraction()
                  }
                }
              ) { line, size ->
                markInteraction()
                if (line == 0) {
                  firstLineSize = size
                  desktopLyricPrefs.firstLineSize = firstLineSize
                } else {
                  secondLineSize = size
                  desktopLyricPrefs.secondLineSize = secondLineSize
                }
              }
            } else {
              FontColorContainer(sungColor, onInteractingStatusChange = {
                if (it) {
                  markInteraction()
                }
              }) { space, value ->
                markInteraction()
                sungColor = when (space) {
                  ColorSpace.Red -> {
                    sungColor.copy(red = value)
                  }

                  ColorSpace.Green -> {
                    sungColor.copy(green = value)
                  }

                  ColorSpace.Blue -> {
                    sungColor.copy(blue = value)
                  }
                }
                desktopLyricPrefs.sungColor = sungColor.toArgb()
              }
            }
          }
        }
      }
        }
      }
    }
  }

  // 3s后隐藏
  LaunchedEffect(interactionTrigger) {
    delay(HIDE_PANEL_DELAY)
    showPanel = false
    showSetting = false
    showSizeContainer = true
  }
}

@Composable
private fun DesktopLyricLines(
  lyricManager: LyricManager,
  uiState: DesktopLyricUiState,
  firstLineSize: Float,
  secondLineSize: Float,
  sungColor: Color,
  unSungColor: Color,
  translationColor: Color,
  align: Int = DesktopLyricPrefs.ALIGN_CENTER
) {
  val playbackState by MusicStateSource.playbackUiState.collectAsStateWithLifecycle()
  val progressState by MusicStateSource.progressState.collectAsStateWithLifecycle()

  val smoothPosition = rememberSmoothPosition(
    position = progressState.position,
    duration = progressState.duration,
    isPlaying = playbackState.isPlaying,
    speed = playbackState.speed
  )

  val currentLyric = uiState.currentLyricLine
  val currentLine = currentLyric.currentLine

  val secondLineAlign = when (align) {
    DesktopLyricPrefs.ALIGN_LEFT -> TextAlign.Left
    DesktopLyricPrefs.ALIGN_RIGHT -> TextAlign.Right
    else -> TextAlign.Center
  }

  // 第二行（翻译/下一句）跟主歌词同宽，三种对齐才都能对齐到同一条边
  var firstLineWidth by remember { mutableIntStateOf(0) }
  val density = LocalDensity.current

  Column(
    horizontalAlignment = Alignment.Start,
    verticalArrangement = Arrangement.spacedBy(4.dp)
  ) {
    LyricSingleLine(
      modifier = Modifier
        .wrapContentWidth()
        .onSizeChanged { firstLineWidth = it.width },
      align = align,
      sungColor = sungColor,
      unSungColor = unSungColor,
      fontSize = firstLineSize.sp,
      progress = if (currentLine != null) {
        LyricManager.computeLineProgress(
          line = currentLyric.currentLine,
          time = smoothPosition + lyricManager.offset,
          endTime = currentLyric.nextLine?.time ?: (progressState.duration + lyricManager.offset)
        )
      } else {
        null
      },
      line = currentLine
    )

    val isTranslation = !currentLine?.translation.isNullOrBlank()
    Text(
      modifier = if (firstLineWidth > 0) {
        Modifier.width(with(density) { firstLineWidth.toDp() })
      } else {
        Modifier.wrapContentWidth()
      },
      textAlign = secondLineAlign,
      text = if (isTranslation) {
        currentLine.translation!!
      } else {
        // 翻译和下一行歌词都没有时显示省略号
        (currentLyric.nextLine?.content ?: "").ifBlank { ELLIPSIS }
      },
      style = TextStyle(
        color = if (isTranslation) translationColor else unSungColor,
        fontSize = secondLineSize.sp,
        shadow = Shadow(
          color = Color.Black,
          offset = Offset(1f, 1f),
          blurRadius = 2f
        )
      ),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      softWrap = false
    )
  }
}

@Composable
private fun resolveControls(
  playing: Boolean,
  onClickLock: () -> Unit,
  onClickSetting: () -> Unit
): List<DesktopLyricControl> = listOf(
  DesktopLyricControl(R.drawable.ic_lock_24dp, "DkpLock") {
    onClickLock()
  },
  DesktopLyricControl(R.drawable.ic_skip_previous_black_24dp, "DkpPrevious") {
    sendLocalBroadcast(makeCmdIntent(Command.SKIP_TO_PREVIOUS))
  },
  DesktopLyricControl(
    if (playing) R.drawable.ic_pause_black_24dp else R.drawable.ic_play_arrow_black_24dp,
    "DkpPlayPause"
  ) {
    sendLocalBroadcast(makeCmdIntent(Command.PLAY_PAUSE))
  },
  DesktopLyricControl(R.drawable.ic_skip_next_black_24dp, "DkpNext") {
    sendLocalBroadcast(makeCmdIntent(Command.SKIP_TO_NEXT))
  },
  DesktopLyricControl(R.drawable.ic_settings_24dp, "DkpSettings") {
    onClickSetting()
  }
)

private class DesktopLyricControl(
  val icon: Int,
  val contentDescription: String? = null,
  val action: () -> Unit
)

@Stable
data class DesktopLyricUiState(
  val playing: Boolean,
  val locked: Boolean,
  val currentLyricLine: CurrentNextLyricsLine,
  val align: Int = DesktopLyricPrefs.ALIGN_CENTER
)

/** 窗口上下留白：纵向边界计算要和它对齐，否则拖到底时歌词其实已经出屏 */
val WINDOW_VERTICAL_PADDING = 16.dp

/** 控制面板宽度：固定一档，五个按钮均分，横屏下也不会拉成一整条 */
val DESKTOP_LYRIC_PANEL_WIDTH = 300.dp

/** 左右内边距：贴边时给阴影留余量，也让长句不会撑满整屏显不出对齐效果 */
val DESKTOP_LYRIC_SIDE_INSET = 12.dp

private val DESKTOP_LYRIC_FONT_SIZE_RANGE_DEFAULT = 8f..32f
private val DESKTOP_LYRIC_FONT_SIZE_RANGE_LARGE_SCREEN = 8f..48f
