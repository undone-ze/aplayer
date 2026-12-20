package remix.myplayer.ui.activity

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.toBitmap
import remix.myplayer.ui.widget.library.rememberCoverRequest
import remix.myplayer.R
import remix.myplayer.lyric.CurrentNextLyricsLine
import remix.myplayer.lyric.LyricLine
import remix.myplayer.lyric.LyricManager
import remix.myplayer.service.Command
import remix.myplayer.service.MusicService
import remix.myplayer.data.model.audio.Song
import remix.myplayer.data.prefs.SettingPrefs
import remix.myplayer.service.MusicService.Companion.EXTRA_COMMAND
import remix.myplayer.service.playback.MusicStateSource
import remix.myplayer.service.playback.PlaybackUiState
import remix.myplayer.ui.activity.base.BaseMusicActivity
import remix.myplayer.ui.blur.StackBlurManager
import remix.myplayer.ui.theme.LocalTheme
import remix.myplayer.ui.widget.app.rememberSmoothPosition
import remix.myplayer.ui.widget.lyric.LyricSingleLine
import remix.myplayer.util.Util.sendLocalBroadcast
import remix.myplayer.util.ext.clickableWithoutRipple
import remix.myplayer.viewmodel.PlaybackViewModel
import timber.log.Timber
import javax.inject.Inject

/**
 * Created by Remix on 2016/3/9.
 */

/**
 * 锁屏界面
 */

@AndroidEntryPoint
class LockScreenActivity : BaseMusicActivity() {

  @Inject
  lateinit var lyricManager: LyricManager

  @Inject
  lateinit var settingPrefs: SettingPrefs

  private val vm: PlaybackViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    addMusicServiceEventListener(vm)
    try {
      requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    } catch (e: Exception) {
      Timber.v(e)
    }

    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
    )

    setContent {
      val state by vm.playbackUiState.collectAsStateWithLifecycle()
      val currentLyricLine by lyricManager.currentNextLyricsLine.collectAsStateWithLifecycle()
      val allLyrics by lyricManager.lyricsFlow.collectAsStateWithLifecycle()
      val queueSongs by vm.playQueueSongs.collectAsStateWithLifecycle()
      LockScreen(
        state,
        currentLyricLine,
        allLyrics.orEmpty(),
        lyricManager,
        settingPrefs.lockScreenStyle,
        settingPrefs.lockScreenLyric,
        queueSongs = queueSongs,
        onPlayQueueIndex = { index ->
          sendLocalBroadcast(
            Intent(MusicService.ACTION_CMD)
              .putExtra(EXTRA_COMMAND, Command.PLAY_AT)
              .putExtra(MusicService.EXTRA_POSITION, index)
          )
        },
        customCfg = CustomLockCfg(
          bg = settingPrefs.lockCustomBg,
          cover = settingPrefs.lockCustomCover,
          accent = settingPrefs.lockCustomAccent,
          align = settingPrefs.lockCustomAlign
        )
      )
    }

    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
    } else {
      @Suppress("DEPRECATION")
      window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
    }
  }

//  override fun onStart() {
//    super.onStart()
//    overridePendingTransition(0, 0)
//  }
//
//  override fun finish() {
  //    super.finish()
  //  }
}

@Composable
private fun LockScreen(
  playbackUiState: PlaybackUiState,
  currentLyric: CurrentNextLyricsLine,
  allLyrics: List<LyricLine>,
  lyricManager: LyricManager,
  style: Int,
  lyricMode: Int,
  queueSongs: List<Song> = emptyList(),
  onPlayQueueIndex: (Int) -> Unit = {},
  customCfg: CustomLockCfg
) {
  val context = LocalContext.current
  val density = LocalDensity.current
  val screenWidth = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
  val scope = rememberCoroutineScope()
  val playbackState by MusicStateSource.playbackUiState.collectAsStateWithLifecycle()
  val progressState by MusicStateSource.progressState.collectAsStateWithLifecycle()

  val smoothPosition = rememberSmoothPosition(
    position = progressState.position,
    duration = progressState.duration,
    isPlaying = playbackState.isPlaying,
    speed = playbackState.speed
  )

  // 播放列表面板
  var showQueue by remember { mutableStateOf(false) }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black)
      .pointerInput(Unit) {
        // 右滑只作为"关闭锁屏"的手势，画面不再跟手平移：
        // 之前整页跟着手指右移，屏幕左边会露出黑边（页面出屏），现在固定不动
        var dragDistance = 0f
        detectHorizontalDragGestures(
          onDragStart = { dragDistance = 0f },
          onHorizontalDrag = { _, amount ->
            if (amount > 0f || dragDistance > 0f) {
              dragDistance = (dragDistance + amount).coerceAtLeast(0f)
            }
          },
          onDragEnd = {
            // 右滑距离达到屏幕宽 20% 才关闭，短滑不动
            if (dragDistance > screenWidth * 0.2f) {
              (context as? LockScreenActivity)?.finish()
            }
            dragDistance = 0f
          }
        )
      }
  ) {
    val defaultBitmap = remember {
      BitmapFactory.decodeResource(context.resources, R.drawable.album_empty_bg_night)
    }
    val coverRequest = rememberCoverRequest(playbackUiState.song, allowHardware = false)
    var coverBitmap: Bitmap? by remember(coverRequest) { mutableStateOf(null) }
    var blurBitmap: Bitmap? by remember { mutableStateOf(null) }

    LaunchedEffect(coverBitmap, coverRequest) {
      val bitmap = coverBitmap ?: defaultBitmap
      blurBitmap = withContext(Dispatchers.Default) {
        StackBlurManager(bitmap).processNatively(40)
      }
    }

    val currentLine = currentLyric.currentLine
    val args = LockArgs(
      title = playbackUiState.song.title,
      artist = playbackUiState.song.artist,
      isPlaying = playbackUiState.isPlaying,
      position = smoothPosition,
      duration = progressState.duration,
      request = coverRequest,
      currentLine = currentLine,
      nextLine = currentLyric.nextLine,
      lyricProgress = if (currentLine != null) {
        LyricManager.computeLineProgress(
          line = currentLine,
          time = smoothPosition + lyricManager.offset,
          endTime = currentLyric.nextLine?.time ?: (progressState.duration + lyricManager.offset)
        )
      } else {
        null
      },
      accent = LocalTheme.current.primary,
      allLyrics = allLyrics,
      currentIndex = if (currentLine == null) {
        -1
      } else {
        allLyrics.indexOfFirst { it === currentLine }
          .let { if (it >= 0) it else allLyrics.indexOfFirst { l -> l.time == currentLine.time } }
      },
      playMode = playbackState.playMode,
      lyricMode = lyricMode,
      onSeek = { time ->
        val target = (time - lyricManager.offset).coerceAtLeast(0L)
        sendLocalBroadcast(
          Intent(MusicService.ACTION_CMD)
            .putExtra(EXTRA_COMMAND, Command.SEEK_TO)
            .putExtra(MusicService.EXTRA_PROGRESS, target)
        )
      },
      onChangeMode = {
        sendLocalBroadcast(
          Intent(MusicService.ACTION_CMD).putExtra(EXTRA_COMMAND, Command.CHANGE_MODEL)
        )
      },
      onCover = { coverBitmap = it },
      onPrev = {
        sendLocalBroadcast(
          Intent(MusicService.ACTION_CMD).putExtra(EXTRA_COMMAND, Command.SKIP_TO_PREVIOUS)
        )
      },
      onPlayPause = {
        sendLocalBroadcast(
          Intent(MusicService.ACTION_CMD).putExtra(EXTRA_COMMAND, Command.PLAY_PAUSE)
        )
      },
      onNext = {
        sendLocalBroadcast(
          Intent(MusicService.ACTION_CMD).putExtra(EXTRA_COMMAND, Command.SKIP_TO_NEXT)
        )
      },
      onOpenQueue = { showQueue = true }
    )

    when (style) {
      SettingPrefs.LOCKSCREEN_STYLE_NETEASE -> NeteaseLockScreen(args)
      SettingPrefs.LOCKSCREEN_STYLE_QQ -> QqLockScreen(args, blurBitmap)
      SettingPrefs.LOCKSCREEN_STYLE_CUSTOM -> CustomLockScreen(args, blurBitmap, customCfg)
      else -> KugouLockScreen(args, blurBitmap)
    }

    if (showQueue) {
      LockQueuePanel(
        songs = queueSongs,
        currentId = playbackUiState.song.id,
        accent = LocalTheme.current.primary,
        onDismiss = { showQueue = false },
        onPlayIndex = { index ->
          onPlayQueueIndex(index)
          showQueue = false
        }
      )
    }
  }
}

/** 锁屏上的播放列表面板：点一首直接跳过去播 */
@Composable
private fun LockQueuePanel(
  songs: List<Song>,
  currentId: Long,
  accent: Color,
  onDismiss: () -> Unit,
  onPlayIndex: (Int) -> Unit
) {
  val listState = rememberLazyListState()
  val currentIndex = remember(songs, currentId) { songs.indexOfFirst { it.id == currentId } }
  LaunchedEffect(Unit) {
    if (currentIndex >= 0) {
      listState.scrollToItem(currentIndex)
    }
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black.copy(alpha = 0.82f))
  ) {
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 16.dp),
      state = listState,
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      item {
        Row(
          modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "播放列表（${songs.size}）",
            color = Color.White,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f)
          )
          Icon(
            painter = painterResource(R.drawable.ic_close_white_24dp),
            contentDescription = "关闭",
            tint = Color.White,
            modifier = Modifier
              .size(32.dp)
              .clickableWithoutRipple { onDismiss() }
          )
        }
      }

      itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
        val isCurrent = song.id == currentId
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickableWithoutRipple { onPlayIndex(index) }
            .padding(horizontal = 10.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "${index + 1}",
            color = if (isCurrent) accent else Color.White.copy(alpha = 0.45f),
            fontSize = 12.sp,
            modifier = Modifier.width(28.dp)
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = song.title,
              color = if (isCurrent) accent else Color.White,
              fontSize = 14.sp,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = song.artist,
              color = Color.White.copy(alpha = 0.5f),
              fontSize = 11.sp,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        }
      }
    }
  }
}

/* ------------------------------- 公共数据 ------------------------------- */

/** 自定义锁屏的可调参数 */
private data class CustomLockCfg(
  val bg: Int,
  val cover: Int,
  val accent: Int,
  val align: Int
)

private data class LockArgs(
  val title: String,
  val artist: String,
  val isPlaying: Boolean,
  val position: Long,
  val duration: Long,
  val request: ImageRequest,
  val currentLine: LyricLine?,
  val nextLine: LyricLine?,
  val lyricProgress: Double?,
  val accent: Color,
  val allLyrics: List<LyricLine>,
  val currentIndex: Int,
  val playMode: Int,
  val lyricMode: Int,
  val onSeek: (Long) -> Unit,
  val onChangeMode: () -> Unit,
  val onCover: (Bitmap?) -> Unit,
  val onPrev: () -> Unit,
  val onPlayPause: () -> Unit,
  val onNext: () -> Unit,
  val onOpenQueue: () -> Unit
)

private fun fmtTime(ms: Long): String {
  val total = (if (ms > 0) ms else 0L) / 1000L
  return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

/** 第二行：优先翻译，没有就显示下一句 */
private fun LockArgs.secondLine(): String {
  val t = currentLine?.translation
  return if (!t.isNullOrBlank()) t else (nextLine?.content ?: "")
}

@Composable
private fun LockCover(
  args: LockArgs,
  modifier: Modifier = Modifier
) {
  AsyncImage(
    model = args.request,
    contentDescription = "LockScreenCover",
    placeholder = painterResource(LocalTheme.current.albumPlaceHolder),
    error = painterResource(LocalTheme.current.albumPlaceHolder),
    onSuccess = { args.onCover(it.result.image.toBitmap()) },
    onError = { args.onCover(null) },
    modifier = modifier
  )
}

/** 锁屏进度条的触摸热区高度（条本身只有 3dp，直接按很难按到） */
private val LOCK_PROGRESS_TOUCH_HEIGHT = 28.dp

@Composable
private fun LockProgressBar(
  args: LockArgs,
  barColor: Color,
  trackColor: Color,
  modifier: Modifier = Modifier,
  height: Dp = 3.dp
) {
  val fraction = if (args.duration > 0L) {
    (args.position.toFloat() / args.duration.toFloat()).coerceIn(0f, 1f)
  } else {
    0f
  }
  // 进度条本体只有 3dp 高，手指很难按到：外层给一块 28dp 的触摸热区，
  // 按下即 seek 到对应位置，按住横向拖动连续 seek。
  var barWidth by remember { mutableIntStateOf(0) }
  fun seekTo(x: Float) {
    if (barWidth <= 0 || args.duration <= 0L) return
    val f = (x / barWidth.toFloat()).coerceIn(0f, 1f)
    args.onSeek((args.duration * f).toLong())
  }

  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(height.coerceAtLeast(LOCK_PROGRESS_TOUCH_HEIGHT))
      .pointerInput(args.duration) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          seekTo(down.position.x)
          down.consume()
          horizontalDrag(down.id) { change ->
            seekTo(change.position.x)
            change.consume()
          }
        }
      },
    contentAlignment = Alignment.Center
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(height)
        .clip(CircleShape)
        .background(trackColor)
        .onSizeChanged { barWidth = it.width }
    ) {
      Box(
        modifier = Modifier
          .fillMaxHeight()
          .fillMaxWidth(fraction)
          .background(barColor)
      )
    }
  }
}

@Composable
private fun LockTimeRow(
  args: LockArgs,
  modifier: Modifier = Modifier,
  color: Color = Color.White.copy(alpha = 0.55f)
) {
  Row(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Text(fmtTime(args.position), fontSize = 11.sp, color = color)
    Text(fmtTime(args.duration), fontSize = 11.sp, color = color)
  }
}

/**
 * 控制键。tint 为图标颜色；playBg 非空时中央键为填充圆，否则为描边/纯图标。
 */
@Composable
private fun LockControls(
  args: LockArgs,
  tint: Color,
  playBg: Color? = null,
  playBorder: Color? = null,
  playSize: Dp = 56.dp,
  sideSize: Dp = 32.dp,
  spacing: Dp = 44.dp,
  controlGap: Dp = 16.dp
) {
  // 播放模式靠左；上一首/播放暂停/下一首作为一个整体居中；右侧是播放列表
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 8.dp)
  ) {
    Icon(
      painter = painterResource(playModeIcon(args.playMode)),
      contentDescription = "播放模式",
      tint = tint.copy(alpha = 0.85f),
      modifier = Modifier
        .align(Alignment.CenterStart)
        .size(sideSize * 0.9f)
        .clickableWithoutRipple { args.onChangeMode() }
    )

    Row(
      modifier = Modifier.align(Alignment.Center),
      horizontalArrangement = Arrangement.spacedBy(controlGap),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Icon(
        painter = painterResource(R.drawable.ic_skip_previous_black_24dp),
        contentDescription = "上一首",
        tint = tint,
        modifier = Modifier
          .size(sideSize)
          .clickableWithoutRipple { args.onPrev() }
      )

      Box(
        modifier = Modifier
          .size(playSize)
          .clip(CircleShape)
          .then(if (playBg != null) Modifier.background(playBg) else Modifier)
          .then(
            if (playBorder != null) {
              Modifier.border(1.5.dp, playBorder, CircleShape)
            } else {
              Modifier
            }
          )
          .clickableWithoutRipple { args.onPlayPause() },
        contentAlignment = Alignment.Center
      ) {
        Icon(
          painter = painterResource(
            if (args.isPlaying) R.drawable.ic_pause_black_24dp
            else R.drawable.ic_play_arrow_black_24dp
          ),
          contentDescription = "播放/暂停",
          tint = if (playBg != null) Color.White else tint,
          modifier = Modifier.size(playSize * 0.52f)
        )
      }

      Icon(
        painter = painterResource(R.drawable.ic_skip_next_black_24dp),
        contentDescription = "下一首",
        tint = tint,
        modifier = Modifier
          .size(sideSize)
          .clickableWithoutRipple { args.onNext() }
      )
    }

    Icon(
      painter = painterResource(R.drawable.ic_format_list_bulleted_white_24dp),
      contentDescription = "播放列表",
      tint = tint,
      modifier = Modifier
        .align(Alignment.CenterEnd)
        .size(sideSize)
        .clickableWithoutRipple { args.onOpenQueue() }
    )
  }
}

@Composable
private fun LockLyric(
  args: LockArgs,
  sungColor: Color,
  unSungColor: Color,
  secondColor: Color,
  fontSize: androidx.compose.ui.unit.TextUnit = 16.sp,
  align: Int = remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_CENTER
) {
  val textAlign = when (align) {
    remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_LEFT ->
      androidx.compose.ui.text.style.TextAlign.Start
    remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_RIGHT ->
      androidx.compose.ui.text.style.TextAlign.End
    else -> androidx.compose.ui.text.style.TextAlign.Center
  }

  when (args.lyricMode) {
    SettingPrefs.LOCK_LYRIC_NONE -> Unit

    SettingPrefs.LOCK_LYRIC_ALL -> LockFullLyric(
      args = args,
      sungColor = sungColor,
      unSungColor = unSungColor,
      fontSize = fontSize,
      align = align
    )

    SettingPrefs.LOCK_LYRIC_ONE -> {
      val line = args.currentLine ?: return
      LyricSingleLine(
        sungColor = sungColor,
        unSungColor = unSungColor,
        fontSize = fontSize,
        useShadow = false,
        progress = args.lyricProgress,
        line = line,
        modifier = Modifier
          .fillMaxWidth()
          .clickableWithoutRipple { args.onSeek(line.time) },
        align = align
      )
    }

    else -> {
      val line = args.currentLine
      LyricSingleLine(
        sungColor = sungColor,
        unSungColor = unSungColor,
        fontSize = fontSize,
        useShadow = false,
        progress = args.lyricProgress,
        line = line,
        modifier = Modifier
          .fillMaxWidth()
          .clickableWithoutRipple { line?.let { args.onSeek(it.time) } },
        align = align
      )
      Spacer(modifier = Modifier.height(8.dp))
      Text(
        args.secondLine(),
        fontSize = fontSize,
        color = secondColor,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = Modifier
          .fillMaxWidth()
          .clickableWithoutRipple { args.nextLine?.let { args.onSeek(it.time) } }
      )
    }
  }
}

/** 全部歌词：可滚动浏览，点任意行跳转到该行 */
@Composable
private fun LockFullLyric(
  args: LockArgs,
  sungColor: Color,
  unSungColor: Color,
  fontSize: androidx.compose.ui.unit.TextUnit,
  align: Int = remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_CENTER
) {
  val textAlign = when (align) {
    remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_LEFT ->
      androidx.compose.ui.text.style.TextAlign.Start
    remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_RIGHT ->
      androidx.compose.ui.text.style.TextAlign.End
    else -> androidx.compose.ui.text.style.TextAlign.Center
  }

  if (args.allLyrics.isEmpty()) {
    Text(
      ELLIPSIS,
      fontSize = fontSize,
      color = unSungColor,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      textAlign = textAlign,
      modifier = Modifier.fillMaxWidth()
    )
    return
  }

  val listState = rememberLazyListState()
  val index = args.currentIndex

  // 当前行变化时自动跟随；用户正在拖动时让位
  LaunchedEffect(index) {
    if (index < 0 || listState.isScrollInProgress) return@LaunchedEffect
    listState.animateScrollToItem((index - 2).coerceAtLeast(0))
  }

  LazyColumn(
    state = listState,
    modifier = Modifier
      .fillMaxWidth()
      .height(240.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp)
  ) {
    items(args.allLyrics.size) { i ->
      val line = args.allLyrics[i]
      val active = i == index
      Text(
        text = line.content.ifBlank { ELLIPSIS },
        fontSize = if (active) (fontSize.value + 1f).sp else (fontSize.value - 2f).sp,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        color = if (active) sungColor else unSungColor,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = Modifier
          .fillMaxWidth()
          .clickableWithoutRipple { args.onSeek(line.time) }
      )
    }
  }
}

private const val ELLIPSIS = "•••"

/** 播放模式对应的图标 */
private fun playModeIcon(mode: Int): Int {
  return when (mode) {
    SettingPrefs.MODE_SHUFFLE -> R.drawable.play_btn_shuffle
    SettingPrefs.MODE_REPEAT -> R.drawable.play_btn_loop_one
    SettingPrefs.MODE_WEIGHTED -> R.drawable.play_btn_weighted
    SettingPrefs.MODE_WEIGHTED_MANUAL -> R.drawable.play_btn_weighted_manual
    else -> R.drawable.play_btn_loop
  }
}

/* ------------------------------- 酷狗经典 ------------------------------- */

/**
 * 酷狗经典：模糊封面打底 + 深色蒙版，顶部歌名、中部方形小圆角封面，
 * 封面下方两行歌词，底部细进度条与白色描边播放键。
 */
@Composable
private fun KugouLockScreen(args: LockArgs, blur: Bitmap?) {
  blur?.let {
    Image(
      modifier = Modifier.fillMaxSize(),
      contentScale = ContentScale.Crop,
      alpha = 0.85f,
      bitmap = it.asImageBitmap(),
      contentDescription = null
    )
  }
  Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))

  Column(
    modifier = Modifier
      .fillMaxSize()
      .statusBarsPadding()
      .navigationBarsPadding()
      .padding(horizontal = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Spacer(Modifier.weight(1f))

    Text(
      args.title,
      fontSize = 19.sp,
      fontWeight = FontWeight.SemiBold,
      color = Color.White,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
    Spacer(Modifier.height(6.dp))
    Text(
      args.artist,
      fontSize = 13.sp,
      color = Color.White.copy(alpha = 0.6f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
    Spacer(Modifier.height(24.dp))

    Box(
      modifier = Modifier
        .size(236.dp)
        .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(8.dp))
        .padding(1.dp)
    ) {
      LockCover(args, Modifier.fillMaxSize().clip(RoundedCornerShape(7.dp)))
    }

    Spacer(Modifier.height(26.dp))
    LockLyric(
      args,
      sungColor = Color.White,
      unSungColor = Color.White.copy(alpha = 0.45f),
      secondColor = Color.White.copy(alpha = 0.75f),
      fontSize = 15.sp
    )

    Spacer(Modifier.weight(1f))

    LockProgressBar(
      args,
      barColor = Color.White,
      trackColor = Color.White.copy(alpha = 0.22f),
      modifier = Modifier.padding(horizontal = 8.dp)
    )
    Spacer(Modifier.height(10.dp))
    LockTimeRow(args, modifier = Modifier.padding(horizontal = 8.dp))

    Spacer(Modifier.height(22.dp))
    LockControls(
      args,
      tint = Color.White,
      playBorder = Color.White.copy(alpha = 0.85f),
      playSize = 60.dp,
      sideSize = 30.dp
    )
    Spacer(Modifier.height(44.dp))
  }
}

/* ------------------------------ 网易云经典 ------------------------------ */

/**
 * 网易云经典：纯黑底 + 中央圆形黑胶唱片（播放时缓慢旋转），
 * 下方歌名歌手与单行歌词，红色细进度条，白色描边控制键。
 */
@Composable
private fun NeteaseLockScreen(args: LockArgs) {
  val neteaseRed = Color(0xFFE03C3C)
  Box(Modifier.fillMaxSize().background(Color.Black))

  val angle = remember { Animatable(0f) }
  LaunchedEffect(args.isPlaying) {
    if (!args.isPlaying) return@LaunchedEffect
    while (true) {
      angle.animateTo(
        targetValue = angle.value + 360f,
        animationSpec = tween(durationMillis = 24000, easing = LinearEasing)
      )
      angle.snapTo(angle.value - 360f)
    }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .statusBarsPadding()
      .navigationBarsPadding()
      .padding(horizontal = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Spacer(Modifier.weight(1f))

    Box(
      modifier = Modifier
        .size(296.dp)
        .graphicsLayer { rotationZ = angle.value },
      contentAlignment = Alignment.Center
    ) {
      Box(Modifier.fillMaxSize().clip(CircleShape).background(Color(0xFF171717)))
      Box(
        Modifier
          .size(272.dp)
          .border(1.dp, Color.White.copy(alpha = 0.05f), CircleShape)
      )
      Box(
        Modifier
          .size(246.dp)
          .border(1.dp, Color.White.copy(alpha = 0.05f), CircleShape)
      )
      Box(Modifier.size(222.dp).clip(CircleShape).background(Color(0xFF0C0C0C)))
      LockCover(args, Modifier.size(204.dp).clip(CircleShape))
      // 中心轴孔
      Box(Modifier.size(10.dp).clip(CircleShape).background(Color.Black))
    }

    Spacer(Modifier.height(30.dp))
    Text(
      args.title,
      fontSize = 17.sp,
      color = Color.White,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
    Spacer(Modifier.height(6.dp))
    Text(
      args.artist,
      fontSize = 13.sp,
      color = Color.White.copy(alpha = 0.5f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )

    Spacer(Modifier.height(30.dp))
    LockLyric(
      args,
      sungColor = neteaseRed,
      unSungColor = Color.White.copy(alpha = 0.85f),
      secondColor = Color.White.copy(alpha = 0.5f),
      fontSize = 16.sp
    )

    Spacer(Modifier.weight(1f))

    LockProgressBar(
      args,
      barColor = neteaseRed,
      trackColor = Color.White.copy(alpha = 0.18f),
      modifier = Modifier.padding(horizontal = 4.dp)
    )
    Spacer(Modifier.height(10.dp))
    LockTimeRow(args, modifier = Modifier.padding(horizontal = 4.dp))

    Spacer(Modifier.height(22.dp))
    LockControls(
      args,
      tint = Color.White,
      playSize = 58.dp,
      sideSize = 32.dp,
      spacing = 52.dp
    )
    Spacer(Modifier.height(44.dp))
  }
}

/* ----------------------------- QQ 音乐经典 ----------------------------- */

/**
 * QQ 音乐经典：封面色顶部渐变到底部纯黑，左对齐信息区，
 * 下方两行歌词，绿色细进度条与绿色填充播放键。
 */
@Composable
private fun QqLockScreen(args: LockArgs, blur: Bitmap?) {
  val qqGreen = Color(0xFF31C27C)
  Box(Modifier.fillMaxSize().background(Color.Black))
  blur?.let {
    Image(
      modifier = Modifier.fillMaxSize(),
      contentScale = ContentScale.Crop,
      alpha = 0.5f,
      bitmap = it.asImageBitmap(),
      contentDescription = null
    )
  }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(
        Brush.verticalGradient(
          listOf(
            Color.Black.copy(alpha = 0.35f),
            Color.Black.copy(alpha = 0.85f),
            Color.Black
          )
        )
      )
  )

  Column(
    modifier = Modifier
      .fillMaxSize()
      .statusBarsPadding()
      .navigationBarsPadding()
      .padding(horizontal = 28.dp)
  ) {
    Spacer(Modifier.weight(0.8f))

    Text(
      "正在播放",
      fontSize = 11.sp,
      color = qqGreen,
      letterSpacing = 1.sp
    )
    Spacer(Modifier.height(12.dp))

    LockCover(
      args,
      Modifier
        .size(200.dp)
        .clip(RoundedCornerShape(14.dp))
    )

    Spacer(Modifier.height(20.dp))
    Text(
      args.title,
      fontSize = 21.sp,
      fontWeight = FontWeight.SemiBold,
      color = Color.White,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
    Spacer(Modifier.height(8.dp))
    Text(
      args.artist,
      fontSize = 13.sp,
      color = Color.White.copy(alpha = 0.55f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )

    Spacer(Modifier.weight(0.5f))
    LockLyric(
      args,
      sungColor = Color.White,
      unSungColor = Color.White.copy(alpha = 0.4f),
      secondColor = qqGreen.copy(alpha = 0.85f),
      fontSize = 16.sp
    )

    Spacer(Modifier.weight(1f))

    LockProgressBar(
      args,
      barColor = qqGreen,
      trackColor = Color.White.copy(alpha = 0.18f)
    )
    Spacer(Modifier.height(10.dp))
    LockTimeRow(args)

    Spacer(Modifier.height(22.dp))
    LockControls(
      args,
      tint = Color.White,
      playBg = qqGreen,
      playSize = 58.dp,
      sideSize = 32.dp,
      spacing = 48.dp
    )
    Spacer(Modifier.height(44.dp))
  }
}

/* -------------------------------- 自定义 -------------------------------- */

/**
 * 自定义：模糊封面 + 主题色薄蒙版，大圆角方形封面，
 * 进度条与播放键都用当前主题强调色。
 */
@Composable
private fun CustomLockScreen(args: LockArgs, blur: Bitmap?, cfg: CustomLockCfg) {
  val accent = when (cfg.accent) {
    SettingPrefs.CUSTOM_ACCENT_WHITE -> Color(0xFFEDEDED)
    SettingPrefs.CUSTOM_ACCENT_CYAN -> Color(0xFF66CCFF)
    SettingPrefs.CUSTOM_ACCENT_ORANGE -> Color(0xFFFF9B4D)
    else -> args.accent
  }
  // 「对齐方式」只作用于歌词，其余元素保持居中
  val lyricAlign = when (cfg.align) {
    SettingPrefs.CUSTOM_ALIGN_LEFT -> remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_LEFT
    SettingPrefs.CUSTOM_ALIGN_RIGHT -> remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_RIGHT
    else -> remix.myplayer.data.prefs.DesktopLyricPrefs.ALIGN_CENTER
  }
  val coverHidden = cfg.cover == SettingPrefs.CUSTOM_COVER_NONE

  Box(
    Modifier
      .fillMaxSize()
      .background(Color.Black)
  ) {
    when (cfg.bg) {
      SettingPrefs.CUSTOM_BG_SOLID -> Unit
      SettingPrefs.CUSTOM_BG_GRADIENT -> Box(
        Modifier
          .fillMaxSize()
          .background(
            Brush.verticalGradient(
              listOf(accent.copy(alpha = 0.55f), Color.Black, Color.Black)
            )
          )
      )

      else -> {
        blur?.let {
          Image(
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            alpha = 0.8f,
            bitmap = it.asImageBitmap(),
            contentDescription = null
          )
        }
        Box(
          Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
        )
        Box(
          Modifier
            .fillMaxSize()
            .background(accent.copy(alpha = 0.12f))
        )
      }
    }

    Column(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 24.dp),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Spacer(Modifier.weight(1f))

      when (cfg.cover) {
        SettingPrefs.CUSTOM_COVER_NONE -> Unit
        SettingPrefs.CUSTOM_COVER_CIRCLE -> LockCover(
          args,
          Modifier
            .size(232.dp)
            .clip(CircleShape)
        )

        SettingPrefs.CUSTOM_COVER_CARD -> LockCover(
          args,
          Modifier
            .size(250.dp)
            .clip(RoundedCornerShape(30.dp))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(30.dp))
        )

        else -> LockCover(
          args,
          Modifier
            .size(220.dp)
            .clip(RoundedCornerShape(20.dp))
        )
      }

      // 封面不显示时依旧静默加载一次，用于背景模糊
      if (coverHidden) {
        Box(
          Modifier
            .size(1.dp)
            .graphicsLayer { alpha = 0f }
        ) {
          LockCover(args, Modifier.fillMaxSize())
        }
      }

      Spacer(Modifier.height(if (coverHidden) 0.dp else 28.dp))

      Text(
        args.title,
        fontSize = 21.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
      )
      Spacer(Modifier.height(8.dp))
      Text(
        args.artist,
        fontSize = 13.sp,
        color = Color.White.copy(alpha = 0.65f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
      )

      if (args.lyricMode == SettingPrefs.LOCK_LYRIC_NONE) {
        Spacer(Modifier.height(16.dp))
      } else {
        Spacer(Modifier.height(26.dp))
        LockLyric(
          args,
          sungColor = Color.White,
          unSungColor = Color.White.copy(alpha = 0.45f),
          secondColor = Color.White.copy(alpha = 0.75f),
          fontSize = 16.sp,
          align = lyricAlign
        )
      }

      Spacer(Modifier.weight(1f))

      LockProgressBar(
        args,
        barColor = accent,
        trackColor = Color.White.copy(alpha = 0.2f)
      )
      Spacer(Modifier.height(10.dp))
      LockTimeRow(args)

      Spacer(Modifier.height(22.dp))
      LockControls(
        args,
        tint = Color.White,
        playBg = accent,
        playSize = 60.dp,
        sideSize = 32.dp,
        spacing = 48.dp
      )
      Spacer(Modifier.height(44.dp))
    }
  }
}
