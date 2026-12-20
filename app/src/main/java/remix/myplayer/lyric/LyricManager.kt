package remix.myplayer.lyric

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.UiThread
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import remix.myplayer.R
import remix.myplayer.data.model.audio.Song
import remix.myplayer.data.prefs.DesktopLyricPrefs
import remix.myplayer.data.prefs.LyricPrefs
import remix.myplayer.data.prefs.delegate
import remix.myplayer.lyric.provider.ILyricsProvider
import remix.myplayer.service.MusicServiceRemote
import remix.myplayer.service.playback.MusicStateSource
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.ui.theme.ThemeController
import remix.myplayer.ui.widget.lyric.DesktopLyricOverlay
import remix.myplayer.ui.widget.lyric.DesktopLyricUiState
import remix.myplayer.ui.widget.lyric.WINDOW_VERTICAL_PADDING
import remix.myplayer.util.Util
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

// TODO https://github.com/rRemix/APlayer/issues/298
@Singleton
class LyricManager @Inject constructor(
  @param:ApplicationContext
  private val context: Context,
  private val themeController: ThemeController,
  val desktopLyricPrefs: DesktopLyricPrefs,
  val lyricPrefs: LyricPrefs,
  val lyricSearcher: LyricSearcher
) : CoroutineScope by CoroutineScope(Dispatchers.IO + SupervisorJob()) {

  private val CHECK_FOREGROUND_INTERVAL = 500.milliseconds
  private var foregroundCheckJob: Job? = null
  private val windowManager by lazy {
    context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  }

  init {
    launch(Dispatchers.Main) {
      updateForegroundCheck()
    }
    launch(Dispatchers.Main) {
      MusicStateSource.progressState.collect {
        updateProgress()
      }
    }
    launch(Dispatchers.Main) {
      currentNextLyricsLine.collect { line ->
        _desktopUiState.value = _desktopUiState.value.copy(currentLyricLine = line)
        currentLyricsLine = line.currentLine?.content ?: ""
      }
    }
    launch(Dispatchers.Main) {
      var lastSong: Song? = null
      MusicStateSource.playbackUiState.collect { state ->
        if (isPlaying != state.isPlaying) {
          isPlaying = state.isPlaying
        }
        if (state.song != lastSong) {
          lastSong = state.song
          updateLyrics(state.song, null)
        }
      }
    }
  }

  private var desktopLyricView: ComposeView? = null
  private var overlayOwner: OverlayLifeCycleOwner? = null

  private val _currentNextLyricsLine = MutableStateFlow(CurrentNextLyricsLine.SEARCHING)
  val currentNextLyricsLine = _currentNextLyricsLine.asStateFlow()

  private val _desktopUiState = MutableStateFlow(
    DesktopLyricUiState(
      false,
      desktopLyricPrefs.locked,
      CurrentNextLyricsLine.SEARCHING,
      desktopLyricPrefs.align
    )
  )
  val desktopUiState = _desktopUiState.asStateFlow()

  var isServiceAvailable: Boolean = false
    @UiThread set(value) {
      if (field != value) {
        field = value
        ensureDesktopLyric()
      }
    }
  var isNotifyShowing: Boolean = false
    @UiThread set(value) {
      if (field != value) {
        field = value
        ensureDesktopLyric()
      }
    }
  @Volatile
  var isScreenOn: Boolean =
    (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    @UiThread set(value) {
      if (field != value) {
        field = value
        updateForegroundCheck()
        if (value) updateProgress()
        ensureDesktopLyric()
      }
    }
  var isAppInForeground: Boolean = false
    @UiThread set(value) {
      if (field != value) {
        field = value
        ensureDesktopLyric()
      }
    }

  var isDesktopLyricEnabled: Boolean
    get() = lyricPrefs.desktopLyricEnabled
    @UiThread private set(value) {
      lyricPrefs.desktopLyricEnabled = value
      MessageNotifier.show(if (value) R.string.opened_desktop_lrc else R.string.closed_desktop_lrc)
      ensureDesktopLyric()
    }

  // 请求权限要 context，setter 没法多传参所以单独出来
  // activity 为 null 表示不在 Activity 里，不请求权限只 toast
  @UiThread
  fun setDesktopLyricEnabled(enabled: Boolean, activity: Activity? = null) {
    if (enabled && !XXPermissions.isGranted(context, Permission.SYSTEM_ALERT_WINDOW)) {
      if (activity != null) {
        XXPermissions.with(activity)
          .permission(Permission.SYSTEM_ALERT_WINDOW)
          .request { _, allGranted ->
            if (allGranted) {
              isDesktopLyricLocked = true
            }
          }
      }
      MessageNotifier.show(R.string.plz_give_float_permission)
      return
    }
    isDesktopLyricEnabled = enabled
  }

  var isStatusBarLyricEnabled: Boolean
    get() = lyricPrefs.statusBarLyricEnabled
    set(value) {
      lyricPrefs.statusBarLyricEnabled = value
      updateStatusBarLyric()
    }

  var isTranslationEnabled: Boolean
    get() = lyricPrefs.translationEnabled
    set(value) {
      lyricPrefs.translationEnabled = value
    }

  @UiThread
  private fun updateForegroundCheck() {
    if (!isScreenOn) {
      foregroundCheckJob?.cancel()
      foregroundCheckJob = null
      return
    }
    if (foregroundCheckJob?.isActive == true) return
    foregroundCheckJob = launch(Dispatchers.Default) {
      while (isActive) {
        val inForeground = Util.isAppOnForeground
        withContext(Dispatchers.Main) {
          isAppInForeground = inForeground
        }
        delay(CHECK_FOREGROUND_INTERVAL)
      }
    }
  }

  @UiThread
  private fun ensureDesktopLyric() {
    // 暂停时也要保留歌词（之前锁定时暂停会把悬浮窗整个移除，看起来就是"暂停后歌词消失"）
    val shouldShow =
      isServiceAvailable && isNotifyShowing && isScreenOn && !isAppInForeground && isDesktopLyricEnabled
    if (shouldShow != (desktopLyricView != null)) {
      if (shouldShow) {
        createDesktopLyric()
      } else {
        removeDesktopLyric()
      }
    }
  }

  var isDesktopLyricLocked: Boolean
    get() = desktopLyricPrefs.locked
    @UiThread set(value) {
      MessageNotifier.show(if (value) R.string.desktop_lyric__lock_ticker else R.string.desktop_lyric__unlock)

      desktopLyricPrefs.locked = value
      _desktopUiState.value = _desktopUiState.value.copy(locked = value)

      desktopLyricView?.run {
        (layoutParams as WindowManager.LayoutParams).apply {
          applyLockState(this, value)
          windowManager.updateViewLayout(this@run, this)
        }
      }

      MusicServiceRemote.service?.run {
        updateNotification()
        updatePlaybackState()
      }

      ensureDesktopLyric()
    }

  private val desktopLyricPrefListener =
    SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == "align") {
        _desktopUiState.value = _desktopUiState.value.copy(align = desktopLyricPrefs.align)
        // 改了对齐方式就以对齐为准，改完立刻归位
        applyHorizontalAlign()
      }
    }

  @UiThread
  private fun createDesktopLyric() {
    check(desktopLyricView == null)

    if (!XXPermissions.isGranted(context, Permission.SYSTEM_ALERT_WINDOW)) {
      Timber.tag(TAG).w("No floating window permission, do not create")
      return
    }

    Timber.tag(TAG).v("Creating desktop lyrics")

    val param = WindowManager.LayoutParams().apply {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
      } else {
        @Suppress("DEPRECATION")
        type = WindowManager.LayoutParams.TYPE_PHONE
      }
      format = PixelFormat.RGBA_8888
      gravity = Gravity.TOP
      // 窗口宽度跟随内容（不再整屏宽）：可拖动条只包住歌词/面板，左右可在屏幕范围内拖动
      width = ViewGroup.LayoutParams.WRAP_CONTENT
      height = ViewGroup.LayoutParams.WRAP_CONTENT
      x = 0
      y = 0
      // 允许窗口进到状态栏/导航栏区域，否则 y=0 其实是"状态栏下方"，
      // 上边就永远差一截够不到屏幕顶
      flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
      applyLockState(this, desktopLyricPrefs.locked)
    }

    val owner = OverlayLifeCycleOwner().apply {
      performRestore(null)
      handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
      handleLifecycleEvent(Lifecycle.Event.ON_START)
      handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }
    overlayOwner = owner

    desktopLyricPrefs.sp.registerOnSharedPreferenceChangeListener(desktopLyricPrefListener)

    var yPosition by desktopLyricPrefs.sp.delegate(
      "${DesktopLyricPrefs.Y_POSITION_PREFIX}${context.resources.configuration.orientation}",
      context.resources.displayMetrics.heightPixels shr 1
    )
    var xPosition by desktopLyricPrefs.sp.delegate(
      "${DesktopLyricPrefs.X_POSITION_PREFIX}${context.resources.configuration.orientation}",
      0
    )
    desktopLyricView = ComposeView(context).apply {
      setViewTreeLifecycleOwner(owner)
      setViewTreeSavedStateRegistryOwner(owner)
      setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
      setContent {
        val touchSlop = 1f

        DesktopLyricOverlay(
          this@LyricManager,
          themeController,
          onLock = {
            isDesktopLyricLocked = !desktopLyricPrefs.locked
          },
          onDragStart = {
            // 以按下瞬间的窗口位置为基准做"绝对位移"，
            // 不再依赖每次回读 layoutParams.y（部分 ROM 上回读的可能是旧值，
            // 导致每一帧都从同一个旧位置加一点，看起来就是只能挪一点点）
            val start = layoutParams as WindowManager.LayoutParams
            dragStartX = start.x
            dragStartY = start.y
            dragAccumX = 0f
            dragAccumY = 0f
          },
          onDrag = { _, dx, dy ->
            // 纵向自由拖，横向也能拖（水平位移按屏幕内可移动范围截断）
            if (dx.absoluteValue >= touchSlop || dy.absoluteValue >= touchSlop) {
              dragAccumX += dx
              dragAccumY += dy
              // x 是在当前重力坐标系里的偏移：右对齐/居中时，手指右移对应的偏移是负/正不同
              val sign = horizontalDragSign()
              val wantX = dragStartX + (dragAccumX * sign).roundToInt()
              val wantY = dragStartY + dragAccumY.roundToInt()
              val xb = desktopXBounds()
              val clampedX = wantX.coerceIn(xb.first, xb.last)
              val yb = desktopYBounds()
              val clampedY = wantY.coerceIn(yb.first, yb.last)
              // 撞到边界时把累积量一起收回来：否则手指已经多拖出去一大段，
              // 往回拖要先"抵消"这段无效距离，表现就是拖到底之后拉不回来。
              if (clampedX != wantX) {
                dragAccumX = (clampedX - dragStartX).toFloat() * sign
              }
              if (clampedY != wantY) {
                dragAccumY = (clampedY - dragStartY).toFloat()
              }
              updateDesktopPosition(clampedX, clampedY)
            }
          },
          onDragEnd = {
            val end = layoutParams as WindowManager.LayoutParams
            yPosition = end.y
            xPosition = end.x
            userDraggedX = true
            // 位置就留在重力坐标系里：换句变宽变窄时锚点仍是同一条边，不会左右跳
          },
          onWidth = { width ->
            if (width > 0 && width != desktopLyricWidth) {
              desktopLyricWidth = width
              refreshDesktopPosition()
            }
          },
          onLyricHeight = { height ->
            if (height > 0 && height != lyricContentHeight) {
              lyricContentHeight = height
              // 歌词换行变高/变矮后重新落一次位置，避免窗口留在屏幕外
              refreshDesktopPosition()
            }
          },
          onWindowHeight = { height ->
            if (height > 0 && height != windowContentHeight) {
              windowContentHeight = height
              // 控制面板展开会让窗口变高：顺手往上收一点，面板才不会掉到屏幕外
              refreshDesktopPosition()
            }
          })
      }
    }
    windowManager.addView(desktopLyricView, param)

    // 初始按对齐方式落位（垂直位置沿用上次拖动结果）
    applyVerticalPosition(yPosition)
    applyHorizontalAlign()
  }

  /** 歌词本体（不含弹出的控制面板）的高度，用于计算纵向可移动范围 */
  private var lyricContentHeight = 0

  /** 整个悬浮窗内容（含弹出的控制面板）的高度 */
  private var windowContentHeight = 0

  private var dragStartX = 0
  private var dragStartY = 0
  private var dragAccumX = 0f
  private var dragAccumY = 0f

  /** 桌面歌词窗口实测宽度（px），用于按对齐方式定位 */
  private var desktopLyricWidth = 0

  /**
   * 纵向可移动范围。
   * 上边：贴屏幕顶（0）。
   * 下边：允许把歌词往下拖到只剩 [MIN_VISIBLE_LYRIC_HEIGHT_DP] 的高度还留在屏幕内，
   * 比"整块必须完整可见"更靠下，但始终留一条能摸到的抓手，
   * 配合拖动累积量的收敛（见 onDrag），不会出现拖下去拉不回来的情况。
   */
  private fun desktopYBounds(): IntRange {
    val screenHeight = screenHeightPx()
    // 窗口里歌词上方还有一段留白，算边界必须把它扣掉：
    // 否则 y=0 时歌词其实已经在屏幕顶下方 16dp，拖到底时又有一截留白顶掉了"可见高度"，
    // 表现就是上边够不到顶、下边比预期更早拖不动。
    val paddingTop = dpToPx(WINDOW_VERTICAL_PADDING.value.toInt())
    // 用"窗口内容高度"（歌词 + 可能展开的控制面板）计算下边界：
    // 拖到底时要求歌词/面板的下沿仍在屏幕内，不再允许留一条只在屏幕外的残渣
    val content = when {
      windowContentHeight > 0 -> (windowContentHeight - paddingTop * 2).coerceAtLeast(1)
      lyricContentHeight > 0 -> lyricContentHeight
      else -> dpToPx(MIN_VISIBLE_LYRIC_HEIGHT_DP)
    }
    // 上界 0：窗口整体留在屏幕内，歌词不会被屏幕顶边切掉（之前允许 -paddingTop，顶部字会被裁）
    // 下界：歌词底边到屏幕底为止，不再压出去
    val maxY = (screenHeight - paddingTop - content).coerceAtLeast(0)
    return 0..maxY
  }

  private fun updateDesktopPosition(x: Int, y: Int) {
    val view = desktopLyricView ?: return
    val params = view.layoutParams as WindowManager.LayoutParams
    // 重力始终和对齐方式一致，x 是该重力下的偏移量，
    // 这样换句变宽变窄时锚点不变，不会左右跳
    params.gravity = alignGravity()
    // 纵向边界统一由 desktopYBounds() 决定，见其注释
    val yb = desktopYBounds()
    params.y = y.coerceIn(yb.first, yb.last)
    // 横向：始终留在屏幕内（拖到右边缘不会把歌词顶出屏幕）
    val xb = desktopXBounds()
    params.x = x.coerceIn(xb.first, xb.last)
    windowManager.updateViewLayout(view, params)
  }

  /**
   * 横向可移动范围：窗口 x 是屏幕左边缘起算的绝对坐标，永远 0..maxX，
   * 不受重力坐标系影响（统一用 TOP|LEFT，避免部分 ROM 上改重力后不重新贴边）。
   */
  private fun desktopXBounds(): IntRange {
    val w = currentLyricWidth().coerceAtLeast(0)
    val screen = screenWidthPx()
    val half = screen / 2
    val quarter = screen / 4
    val (first, last) = when (desktopLyricPrefs.align) {
      // 左对齐：左端最左到 0，右端最右到屏幕中线
      DesktopLyricPrefs.ALIGN_LEFT -> 0 to (half - w)
      // 居中对齐：左端最左到 1/4 处，右端最右到 3/4 处
      DesktopLyricPrefs.ALIGN_CENTER -> quarter to (quarter * 3 - w)
      // 右对齐：右端最右到屏幕右端，左端最左到屏幕中线
      DesktopLyricPrefs.ALIGN_RIGHT -> half to (screen - w)
      else -> 0 to (screen - w)
    }
    val hi = if (last < first) first else last
    return first.coerceIn(0, screen)..hi.coerceIn(0, screen)
  }

  /** 手指水平位移换算成窗口 x 的符号：x 是屏幕左边缘起算的绝对坐标，向右是正 */
  private fun horizontalDragSign(): Float = 1f

  /** 是否被用户手动拖过横向位置；拖过就不再按对齐方式自动回位 */
  private var userDraggedX = false

  /** 当前对齐方式下窗口应有的绝对 x（屏幕左边缘起算） */
  private fun alignedOffsetX(): Int {
    val width = currentLyricWidth()
    if (width <= 0) return 0
    val screen = screenWidthPx()
    val raw = when (desktopLyricPrefs.align) {
      DesktopLyricPrefs.ALIGN_RIGHT -> screen - width
      DesktopLyricPrefs.ALIGN_CENTER -> (screen - width) / 2
      else -> 0
    }
    val b = desktopXBounds()
    return raw.coerceIn(b.first, b.last)
  }

  /**
   * 尺寸变化后只把偏移夹回合法范围，不动锚点：
   * 右对齐锚在右边、居中锚在中线，歌词变长变短都不会左右跳。
   */
  private fun refreshDesktopPosition() {
    val view = desktopLyricView ?: return
    val p = view.layoutParams as WindowManager.LayoutParams
    p.gravity = alignGravity()
    val xb = desktopXBounds()
    val yb = desktopYBounds()
    // 没被手动拖过：宽度变化后重新按对齐贴边（右对齐始终贴右，长短歌词切换也不左跳）
    val nx = if (userDraggedX) p.x.coerceIn(xb.first, xb.last) else alignedOffsetX()
    val ny = p.y.coerceIn(yb.first, yb.last)
    if (nx == p.x && ny == p.y) return
    p.x = nx
    p.y = ny
    windowManager.updateViewLayout(view, p)
  }

  /** 只落纵向位置（横向交给对齐方式） */
  private fun applyVerticalPosition(y: Int) {
    val view = desktopLyricView ?: return
    val p = view.layoutParams as WindowManager.LayoutParams
    p.gravity = alignGravity()
    val yb = desktopYBounds()
    p.y = y.coerceIn(yb.first, yb.last)
    windowManager.updateViewLayout(view, p)
  }

  /** 窗口真实宽度：优先取视图实测值（已布局完成后的 px），其次用 Compose 上报值 */
  private fun currentLyricWidth(): Int {
    val viewWidth = desktopLyricView?.width ?: 0
    return if (viewWidth > 0) viewWidth else desktopLyricWidth
  }

  /**
   * 水平对齐交给 WindowManager 的重力：
   * 窗口宽度随歌词长短自适应，自己算 x 会因为测量时机不同算出界（右对齐被顶出屏幕），
   * 用 gravity 贴边/居中时，无论宽度怎么变都不会跑出屏幕。
   */
  private fun applyHorizontalAlign() {
    val view = desktopLyricView ?: return
    val params = view.layoutParams as WindowManager.LayoutParams
    userDraggedX = false
    params.gravity = alignGravity()
    params.x = if (currentLyricWidth() > 0) alignedOffsetX() else 0
    val yb = desktopYBounds()
    params.y = params.y.coerceIn(yb.first, yb.last)
    windowManager.updateViewLayout(view, params)
  }

  /** 对齐方式对应的窗口重力 */
  private fun alignGravity(): Int = Gravity.TOP or Gravity.LEFT

  private fun dpToPx(dp: Int): Int =
    (dp * context.resources.displayMetrics.density).toInt()

  private fun screenHeightPx(): Int {
    // 优先用真实屏幕边界（含状态栏/导航栏），否则上边会永远差一截拖不到
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      return windowManager.currentWindowMetrics.bounds.height()
    }
    val metrics = context.resources.displayMetrics
    val w = metrics.widthPixels
    val h = metrics.heightPixels
    return if (context.resources.configuration.orientation ==
      Configuration.ORIENTATION_LANDSCAPE
    ) minOf(w, h) else maxOf(w, h)
  }

  private fun screenWidthPx(): Int {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      return windowManager.currentWindowMetrics.bounds.width()
    }
    val metrics = context.resources.displayMetrics
    return metrics.widthPixels
  }

  private fun applyLockState(params: WindowManager.LayoutParams, locked: Boolean) {
    if (locked) {
      params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        params.alpha =
          (context.getSystemService(Service.INPUT_SERVICE) as InputManager).maximumObscuringOpacityForTouch
      }
    } else {
      params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        params.alpha = 1f
      }
    }
  }

  @UiThread
  private fun removeDesktopLyric() {
    Timber.tag(TAG).v("Removing desktop lyrics")

    overlayOwner?.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    overlayOwner = null

    desktopLyricPrefs.sp.unregisterOnSharedPreferenceChangeListener(desktopLyricPrefListener)

    check(desktopLyricView != null)
    windowManager.removeView(desktopLyricView)
    desktopLyricView = null
  }

  private fun getProgressOfLine(line: LyricLine, time: Long, endTime: Long): Double {
    if (endTime <= line.time) {
      Timber.tag(TAG).w("Invalid line range, time=$time, lineTime=${line.time}, endTime=$endTime")
      return computeLineProgress(line, time, endTime)
    }

    val clampedTime = time.coerceIn(line.time, endTime)
    if (clampedTime != time) {
      Timber.tag(TAG).w("Clamped time, time=$time, lineTime=${line.time}, endTime=$endTime")
    }

    return computeLineProgress(line, time, endTime)
  }

  private fun getCurrentNextLine(
    lyrics: List<LyricLine>, offset: Long, progress: Long, duration: Long
  ): CurrentNextLyricsLine {
    if (lyrics.isEmpty()) {
      return CurrentNextLyricsLine(LyricLine.LYRICS_LINE_NO_LRC, null, null)
    }
    val progressWithOffset = progress + offset
    val index = lyrics.binarySearchBy(progressWithOffset) { it.time }.let {
      if (it < 0) -(it + 1) - 1 else it
    }
    if (index < 0) {
      check(index == -1)
      return CurrentNextLyricsLine(null, null, lyrics[0])
    }
    check(index < lyrics.size)
    val cur = lyrics[index]
    val nxt = lyrics.getOrNull(index + 1)
    return CurrentNextLyricsLine(
      cur, getProgressOfLine(cur, progressWithOffset, nxt?.time ?: (duration + offset)), nxt
    )
  }

  /** 供界面订阅完整歌词列表（例如锁屏「全部」歌词视图） */
  private val _lyricsFlow = MutableStateFlow<List<LyricLine>?>(null)
  val lyricsFlow: StateFlow<List<LyricLine>?> = _lyricsFlow.asStateFlow()

  var lyrics: List<LyricLine>? = null
    private set(value) {
      field = value
      _lyricsFlow.value = value
//      launch(Dispatchers.Main) {
//        lyricsFragment?.get()?.let {
//          if (value == null) {
//            it.setLyricsSearching()
//          } else {
//            it.setLyrics(value)
//          }
//        }
//      }
    }

  var isPlaying: Boolean = false
    @UiThread set(value) {
      if (field == value) {
        return
      }
      field = value
      _desktopUiState.value = _desktopUiState.value.copy(playing = value)
      updateStatusBarLyric()
      ensureDesktopLyric()
    }
  var offset: Long = 0
    @UiThread set(value) {
      if (field == value) {
        return
      }
      field = value
      // 立刻重算当前行，点击后歌词马上落到新位置
      launch(Dispatchers.IO) {
        updateProgress()
      }
      // 写盘防抖：连点 ±0.1s 没必要每次都落盘，攒到最后一次再存
      saveOffsetJob?.cancel()
      val song = MusicStateSource.currentPlaybackUiState.song
      saveOffsetJob = launch(Dispatchers.IO) {
        delay(300)
        lyricSearcher.saveOffset(song, value)
      }
    }

  private var saveOffsetJob: Job? = null
  // For status bar lyrics
  private var currentLyricsLine: String = ""
    set(value) {
      if (value == field) {
        return
      }
      field = value
      updateStatusBarLyric()
    }

  private fun updateStatusBarLyric() {
    val service = MusicServiceRemote.service ?: return
    val lyricLine = currentLyricsLine
    val shouldShow = isStatusBarLyricEnabled && isPlaying &&
        lyricLine.isNotBlank() &&
        lyricLine != LyricLine.LYRICS_LINE_NO_LRC.content

    if (shouldShow) {
      service.updateNotificationWithLrc(lyricLine)
    } else {
      service.clearStatusBarLyricNotification()
    }
  }

  private val updateMutex = Mutex()
  private var updateLyricsJob: Job? = null

  private fun updateProgress() {
    if (!isScreenOn) return
    if (!updateMutex.tryLock()) {
      // 还没拿到歌词或者当前有别的线程在更新
      return
    }
    try {
      val currentLyrics = lyrics ?: return
      val state = MusicStateSource.currentProgressState
      _currentNextLyricsLine.value =
        getCurrentNextLine(currentLyrics, offset, state.position, state.duration)
    } finally {
      updateMutex.unlock()
    }
  }

  fun updateLyrics(song: Song, provider: ILyricsProvider? = null): Job? {
    if (!song.valid()) {
      return null
    }
    updateLyricsJob?.cancel()
    updateLyricsJob = launch(Dispatchers.IO) {
      updateMutex.withLock {
        lyrics = null
        _currentNextLyricsLine.value = CurrentNextLyricsLine.SEARCHING
        val s = lyricSearcher.getLyricsAndOffset(song, provider)
        ensureActive()
        lyrics = LrcParser.mergeTranslations(s.first, lyricPrefs.translationEnabled)
        offset = s.second
      }
      updateProgress()
    }
    return updateLyricsJob
  }

  fun clearCache(song: Song) {
    // 同步删除：切换歌词源时紧接着就要重新搜索，
    // 异步删会和下一次读取缓存产生竞态（删之前就读到了旧歌词）
    runCatching { lyricSearcher.clearCache(song) }
      .onFailure { Timber.w(it, "Failed to clear lyric cache") }
  }

  fun clearAllCache(includePersistent: Boolean = false) {
    launch(Dispatchers.IO) {
      lyricSearcher.clearAllCache(includePersistent)
    }
  }

  companion object {

    private const val TAG = "LyricsManager"

    /** 计算纵向可移动上限时，假定歌词至少要有这么高留在屏幕内 */
    private const val MIN_VISIBLE_LYRIC_HEIGHT_DP = 40


    /**
     * 计算当前行的播放进度：普通歌词返回 0~1，逐字歌词返回 0~words.size
     *
     * @param line 当前歌词行
     * @param time 当前播放时间
     * @param endTime 当前行的结束时间
     */
    fun computeLineProgress(line: LyricLine, time: Long, endTime: Long): Double {
      if (endTime <= line.time) {
        return when (line) {
          is PerWordLyricLine -> if (time > line.time) line.words.size.toDouble() else 0.0
          else -> if (time > line.time) 1.0 else 0.0
        }
      }

      val clampedTime = time.coerceIn(line.time, endTime)
      return if (line is PerWordLyricLine) {
        line.getProgress(clampedTime, endTime)
      } else {
        (clampedTime - line.time).toDouble() / (endTime - line.time)
      }
    }

    const val ACTION_LYRIC = "action_lyric"

    const val EXTRA_LYRIC = "extra_lyric"
    const val EXTRA_LYRIC_URI = "extra_lyric_uri"

    const val CHANGE_LYRIC = 1
    const val CHANGE_LYRIC_FONT_SCALE = 2
    const val SHOW_OFFSET_PANEL = 3
  }
}

private class OverlayLifeCycleOwner : LifecycleOwner, SavedStateRegistryOwner {

  private val lifeCycleRegistry = LifecycleRegistry(this)
  private val savedStateRegistryController = SavedStateRegistryController.create(this)

  override val lifecycle: Lifecycle
    get() = lifeCycleRegistry
  override val savedStateRegistry: SavedStateRegistry
    get() = savedStateRegistryController.savedStateRegistry

  fun setCurrentState(state: Lifecycle.State) {
    lifeCycleRegistry.currentState = state
  }

  fun handleLifecycleEvent(event: Lifecycle.Event) {
    lifeCycleRegistry.handleLifecycleEvent(event)
  }

  fun performRestore(savedState: Bundle?) {
    savedStateRegistryController.performRestore(savedState)
  }

  fun performSave(outBundle: Bundle) {
    savedStateRegistryController.performSave(outBundle)
  }

}
