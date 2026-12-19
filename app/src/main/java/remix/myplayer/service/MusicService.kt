package remix.myplayer.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.support.v4.media.session.MediaSessionCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlin.math.absoluteValue
import kotlinx.coroutines.flow.distinctUntilChanged
import remix.myplayer.coil.CoverUriResolver
import remix.myplayer.R
import remix.myplayer.data.model.audio.APlayerModel
import remix.myplayer.data.model.audio.Song
import remix.myplayer.data.model.audio.Song.Companion.EMPTY_SONG
import remix.myplayer.data.prefs.PrefKeys
import remix.myplayer.data.prefs.SettingPrefs
import remix.myplayer.data.prefs.SettingPrefs.Companion.LOCKSCREEN_APLAYER
import remix.myplayer.data.prefs.SettingPrefs.Companion.LOCKSCREEN_CLOSE
import remix.myplayer.data.prefs.SettingPrefs.Companion.LOCKSCREEN_SYSTEM
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_LOOP
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_REPEAT
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_SHUFFLE
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_WEIGHTED
import remix.myplayer.data.prefs.ManualWeightPrefs
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_WEIGHTED_MANUAL
import remix.myplayer.data.prefs.SettingPrefs.Companion.OPEN_SOFTWARE
import remix.myplayer.helper.EQHelper
import remix.myplayer.helper.LanguageHelper
import remix.myplayer.helper.ShakeDetector
import remix.myplayer.helper.SleepTimer
import remix.myplayer.lyric.LyricManager
import remix.myplayer.misc.receiver.ExitReceiver
import remix.myplayer.misc.receiver.HeadsetPlugReceiver
import remix.myplayer.misc.receiver.MediaButtonReceiver
import remix.myplayer.repo.HistoryRepository
import remix.myplayer.repo.PlayListRepository
import remix.myplayer.repo.SongRepository
import remix.myplayer.repo.usecase.FetchMetaDataUseCase
import remix.myplayer.service.notification.Notify
import remix.myplayer.service.notification.NotifyImpl
import remix.myplayer.service.notification.NotifyImpl24
import remix.myplayer.service.playback.ExoPlayback
import remix.myplayer.service.playback.MusicStateSource
import remix.myplayer.service.playback.Playback
import remix.myplayer.service.playback.ReplayGainController
import remix.myplayer.service.playback.PlaybackFavoriteState
import remix.myplayer.service.playback.ProgressManager
import remix.myplayer.service.playback.WeightedShuffleOrder
import remix.myplayer.ui.activity.LockScreenActivity
import remix.myplayer.ui.activity.base.BaseMusicActivity
import remix.myplayer.ui.activity.base.BaseMusicActivity.Companion.EXTRA_PERMISSION
import remix.myplayer.ui.activity.base.BaseMusicActivity.Companion.EXTRA_PLAYLIST
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.util.Constants.ACTION_EXIT
import remix.myplayer.util.PermissionUtil
import remix.myplayer.util.Util
import remix.myplayer.util.Util.registerLocalReceiver
import remix.myplayer.util.Util.unregisterLocalReceiver
import remix.myplayer.util.ext.checkMainThread
import remix.myplayer.util.ext.getPendingIntentFlag
import remix.myplayer.util.ext.tryLaunch
import timber.log.Timber
import javax.inject.Inject

/**
 * Created by Remix on 2015/12/1.
 */

/**
 * 播放Service 歌曲的播放 控制 回调相关activity的界面更新 通知栏的控制
 */
@SuppressLint("CheckResult")
@AndroidEntryPoint
class MusicService : BaseService(),
  AudioFocusManager.Callbacks,
  Playback.PlayerCallback,
  MusicEventCallback,
  SharedPreferences.OnSharedPreferenceChangeListener,
  CoroutineScope by MainScope() {

  @Inject
  lateinit var audioFocusManager: AudioFocusManager

  @Inject
  lateinit var appWidgetUpdater: AppWidgetUpdater

  @Inject
  lateinit var mediaSessionUpdater: MediaSessionUpdater

  @Inject
  lateinit var lyricManager: LyricManager

  @Inject
  lateinit var settingPrefs: SettingPrefs

  @Inject
  lateinit var progressManager: ProgressManager

  @Inject
  lateinit var playbackFavoriteState: PlaybackFavoriteState

  @Inject
  lateinit var playQueueStore: PlayQueueStore

  @Inject
  lateinit var playListRepository: PlayListRepository

  @Inject
  lateinit var songRepository: SongRepository

  @Inject
  lateinit var historyRepository: HistoryRepository

  @Inject
  lateinit var fetchMetaDataUseCase: FetchMetaDataUseCase

  @Inject
  lateinit var replayGainController: ReplayGainController

  @Inject
  lateinit var coverResolver: CoverUriResolver

  private val stateSource = MusicStateSource

  /**
   * 是否第一次准备完成
   */
  private var firstPrepared = true

  /**
   * 数据加载
   */
  @Volatile
  private var load = 0
  private val LOADING = 1
  private val LOAD_SUCCESS = 2

  /**
   * 设置播放模式并更新下一首歌曲
   */
  /** 加权随机用：audio_id -> 播放次数（进加权模式时从历史表读一次，之后本地累加） */
  private var weightedCounts: MutableMap<Long, Int>? = null

  /** 本轮加权随机里刚放过的歌曲，短期内降权，避免同一首连播 */
  private val weightedRecent = ArrayDeque<Long>()

  /** 本轮加权顺序已经走到第几首：走完一轮才重新抽样，避免每首歌都重排导致"下一首"乱跳 */
  private var weightedPlayedInCycle = 0

  /** 手动权重的档位改了就地生效，不用切歌/重启 */
  private val manualWeightListener =
    SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == ManualWeightPrefs.KEY && isWeightedMode()) {
        weightedPlayedInCycle = 0
        refreshWeightedOrder()
      }
    }

  private var playModel: Int
    get() = settingPrefs.playModel
    set(value) {
      Timber.v("修改播放模式: $value")
      settingPrefs.playModel = value
      applyPlayMode()
      updateMediaSessionQueue()
      pushPlaybackUiState()
      appWidgetUpdater.partiallyUpdateWidget(this)
    }

  private fun isWeightedMode(mode: Int = playModel): Boolean =
    mode == MODE_WEIGHTED || mode == MODE_WEIGHTED_MANUAL

  /** 统一入口：应用播放模式；加权随机（自动/手动）都需要额外算一遍顺序 */
  private fun applyPlayMode() {
    playback.setMode(playModel, settingPrefs.listLoop)
    if (isWeightedMode()) {
      weightedPlayedInCycle = 0
      refreshWeightedOrder()
    } else {
      weightedRecent.clear()
      weightedPlayedInCycle = 0
    }
  }

  /**
   * 重新生成加权随机顺序。
   * 权重 = 播放次数（对数压缩） * 近期重复惩罚，与真随机（MODE_SHUFFLE）的
   * Media3 DefaultShuffleOrder 是两条完全独立的路径，互不覆盖。
   */
  private fun refreshWeightedOrder() {
    val mode = playModel
    if (!isWeightedMode(mode)) return
    launch {
      val songs = playback.playlistSongs()
      if (songs.size < 2) return@launch

      val weights = if (mode == MODE_WEIGHTED_MANUAL) {
        // 手动加权：完全按用户设置，不做播放次数加成，也不叠加近期惩罚
        val manual = ManualWeightPrefs.all(this@MusicService)
        FloatArray(songs.size) { index ->
          (manual[songs[index].id] ?: ManualWeightPrefs.DEFAULT_WEIGHT).toFloat()
        }
      } else {
        // 自动加权：播放次数对数压缩，最近放过的降权
        val counts: MutableMap<Long, Int> = weightedCounts ?: withContext(Dispatchers.IO) {
          runCatching { historyRepository.playCounts() }.getOrDefault(emptyMap())
        }.toMutableMap().also { weightedCounts = it }

        FloatArray(songs.size) { index ->
          val id = songs[index].id
          val base = WeightedShuffleOrder.weightOf(counts[id] ?: 0)
          if (weightedRecent.contains(id)) base * RECENT_PLAY_PENALTY else base
        }
      }
      // 手动权重档位是整数（0~8），这里统一缩放进 0.01~100 的合理区间
      playback.setWeightedOrder(weights)
      // 顺序换了，"下一首"就要跟着更新，否则界面还显示旧顺序的第二首
      pushPlaybackUiState()
    }
  }

  /** 加权随机下记一笔：播放次数 +1，并压进最近播放队列 */
  private fun rememberWeightedPlay(song: Song?) {
    if (playModel != MODE_WEIGHTED || song == null) return
    val id = song.id
    val counts = weightedCounts ?: mutableMapOf<Long, Int>().also { weightedCounts = it }
    counts[id] = (counts[id] ?: 0) + 1
    weightedRecent.remove(id)
    weightedRecent.addLast(id)
    if (weightedRecent.size > RECENT_WEIGHTED_SIZE) {
      weightedRecent.removeFirst()
    }
  }

  /**
   * 播放完当前歌曲后是否停止app
   */
  private var pendingClose: Boolean = false

  /**
   * MediaPlayer 负责歌曲的播放等
   */
  lateinit var playback: ExoPlayback
    private set

  /**
   * 播放控制的Receiver
   */
  private val controlReceiver: ControlReceiver by lazy {
    ControlReceiver()
  }

  /**
   * 事件
   */
  private val musicEventReceiver: MusicEventReceiver by lazy {
    MusicEventReceiver()
  }

  /**
   * 监测耳机拔出的Receiver
   */
  private val headSetReceiver: HeadsetPlugReceiver by lazy {
    HeadsetPlugReceiver()
  }

  /**
   * MediaSession
   */
  lateinit var mediaSession: MediaSessionCompat
    private set

  /**
   * 通知栏
   */
  private lateinit var notify: Notify

  /**
   * service是否停止运行
   */
  var stop = true

  /**
   * 监听锁屏
   */
  private val screenReceiver: ScreenReceiver by lazy {
    ScreenReceiver()
  }
  private var progressTickerJob: Job? = null
  private var screenOn = true
    set(value) {
      if (field == value) {
        return
      }
      field = value
      if (value && ::playback.isInitialized) pushProgressUiState()
      updateProgressTicker()
      lyricManager.isScreenOn = value
    }

  /**
   * 音量控制
   */
  private var endFadeJob: Job? = null

  /** 是否已开始曲末渐弱，避免重复触发 */
  private var endFading = false

  private val volumeController: VolumeController by lazy {
    VolumeController(this)
  }

  /**
   * 准备歌曲
   */
  private var prepareJob: Job? = null

  /**
   * 操作类型
   */
  private var lastCommand: Int = -1
    set(value) {
      field = value
      pushPlaybackUiState()
    }

  /**
   * Binder
   */
  private val musicBinder = MusicBinder()

  /**
   * 监听MediaStore变化
   */
  private val mediaStoreObserver: MediaStoreObserver by lazy {
    MediaStoreObserver { refreshMediaStore() }
  }
  private lateinit var service: MusicService

  private var hasPermission = false

  private var alreadyUnInit: Boolean = false

  /**
   * 当前是否正在播放
   */
  private val isPlaying: Boolean
    get() = playback.isPlaying

  override fun onTaskRemoved(rootIntent: Intent) {
    super.onTaskRemoved(rootIntent)
    Timber.tag(TAG_LIFECYCLE).v("onTaskRemoved, playing: ${playback.isPlaying}, position: ${playback.position}, foreground: ${notify.isForeground}")
    // 划掉最近任务不中断播放：服务继续跑，通知保留。
    // 同时记下进度、挂闹钟和 Job 兜底，万一系统把进程回收了还能接着放。
    val position = playback.position
    if (settingPrefs.keepPlayingAfterRemove && playback.isPlaying) {
      PlaybackKeepAlive.markPending(this, position)
      notify.ensureForeground(playback.isPlaying)
      updateNotification()
      // 兜底 1：3s 闹钟唤醒进程后由 Receiver 拉起服务续播（最快的一路）
      PlaybackKeepAlive.scheduleWakeAlarm(this)
      // 兜底 2：闹钟没跑成时，JobScheduler 十几秒后再拉起进程续播
      PlaybackKeepAlive.scheduleResumeJob(this)
      // 兜底 3：进程还活着但播放被系统中断（部分 ROM 会主动 pause），几秒后自愈
      val removedAt = System.currentTimeMillis()
      removeTaskGuard.removeCallbacksAndMessages(null)
      removeTaskGuard.postDelayed({
        // 用户在这之后自己按了暂停/切歌就不再抢回控制权
        val userActed = lastCommandTime > removedAt
        if (!userActed && !playback.isPlaying && settingPrefs.keepPlayingAfterRemove) {
          Timber.tag("KeepAlive").v("guard: playback stopped after task removed, resume")
          resumeAfterTaskRemoved(position, removedAt)
        }
      }, 2500)
    } else {
      Timber.tag(TAG_LIFECYCLE).v("onTaskRemoved, clear pending (playing false or switch off)")
      PlaybackKeepAlive.clear(this)
      PlaybackKeepAlive.cancelResumeJob(this)
      PlaybackKeepAlive.cancelWakeAlarm(this)
      removeTaskGuard.removeCallbacksAndMessages(null)
    }
  }

  override fun onDestroy() {
    Timber.tag(TAG_LIFECYCLE).v("onDestroy")
    super.onDestroy()
    stop = true
    // 正常销毁（退出播放器）时清掉续播标记，避免以后冷启动自己放歌
    PlaybackKeepAlive.clear(this)
    PlaybackKeepAlive.cancelResumeJob(this)
    PlaybackKeepAlive.cancelWakeAlarm(this)
    removeTaskGuard.removeCallbacksAndMessages(null)
    unInit()
  }

  private val removeTaskGuard = Handler(Looper.getMainLooper())

  private fun cancelPendingResume() {
    PlaybackKeepAlive.clear(this)
    PlaybackKeepAlive.cancelResumeJob(this)
    PlaybackKeepAlive.cancelWakeAlarm(this)
  }

  /**
   * 划掉最近任务之后把播放接回来：等到播放器准备好（队列恢复、prepare 完成）再 seek + play，
   * 每 0.6s 重试一次、最多 20 次。用户中途自己操作过就立即放弃，不抢控制权。
   */
  private fun resumeAfterTaskRemoved(position: Long, baseline: Long) {
    var attempts = 0
    var restartedOnce = false
    val task = object : Runnable {
      override fun run() {
        attempts++
        if (!settingPrefs.keepPlayingAfterRemove) {
          Timber.tag("KeepAlive").v("resume aborted: switch off")
          return
        }
        if (playback.isPlaying) {
          Timber.tag("KeepAlive").v("resume done: already playing")
          return
        }
        if (lastCommandTime > baseline) {
          Timber.tag("KeepAlive").v("resume aborted: user acted")
          return
        }
        if (playback.isPrepared && playback.currentSong?.valid() == true) {
          try {
            // 冷启动/被重建后先把音频焦点重新抢回来，避免旧会话残留导致立刻被焦点回调暂停
            audioFocusManager.requestFocus()
            seekTo(position)
            start(crossFade = false, instant = true)
            Timber.tag("KeepAlive").v("resume attempt $attempts, position: $position")
            // 出声后 1.5s 还没真正播放，说明管线卡住，重建一次播放管线
            if (!restartedOnce) {
              restartedOnce = true
              removeTaskGuard.postDelayed({
                if (!playback.isPlaying && lastCommandTime <= baseline) {
                  Timber.tag("KeepAlive").v("resume stalled, restart pipeline")
                  playback.restart()
                }
              }, 1500)
            }
          } catch (e: Exception) {
            Timber.tag("KeepAlive").w(e, "resume failed")
          }
        }
        if (attempts < 20) {
          removeTaskGuard.postDelayed(this, 600)
        } else {
          Timber.tag("KeepAlive").v("resume give up after $attempts attempts")
        }
      }
    }
    removeTaskGuard.postDelayed(task, 400)
  }

  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(LanguageHelper.setLocal(base))
  }

  override fun onCreate() {
    super.onCreate()
    Timber.tag(TAG_LIFECYCLE).v("onCreate")
    service = this
    setUp()
  }

  override fun onBind(intent: Intent): IBinder {
    return musicBinder
  }

  inner class MusicBinder : Binder() {

    val service: MusicService
      get() = this@MusicService
  }

  @SuppressLint("CheckResult")
  override fun onStartCommand(commandIntent: Intent?, flags: Int, startId: Int): Int {
    val command = commandIntent?.getIntExtra(EXTRA_COMMAND, -1)
    val action = commandIntent?.action

    Timber.v("onStartCommand, action: $action command: $command flags: $flags startId: $startId")
    stop = false

    tryLaunch {
      if (action == ACTION_CMD && command == Command.CLOSE_NOTIFY) {
        handleStartCommandIntent(commandIntent, action)
        return@tryLaunch
      }

      // 进程被系统回收后，由兜底闹钟/Job 重新叫起服务：按记录接着播
      if (action == PlaybackKeepAlive.ACTION_KEEPALIVE_RESUME) {
        hasPermission = PermissionUtil.hasNecessaryPermission()
        load()
        // 尽快把服务挂回前台，避免后台拉起的服务在 5s 内没进前台被系统回收
        notify.ensureForeground(playback.isPlaying)
        updateNotification()
        val pending = PlaybackKeepAlive.consumePending(this@MusicService)
        if (pending != null) {
          resumeAfterTaskRemoved(pending.position, pending.removedAt)
        }
        return@tryLaunch
      }

      hasPermission = PermissionUtil.hasNecessaryPermission()
      load()
      notify.ensureForeground(playback.isPlaying)
      handleStartCommandIntent(commandIntent, action)

      // commandIntent 为 null 说明是系统在进程被回收后把服务重建起来（START_STICKY），
      // 这时按"划掉后台继续播放"的记录接着放；正常启动一定带 Intent，不会误触。
      if (commandIntent == null) {
        val pending = PlaybackKeepAlive.consumePending(this@MusicService)
        if (pending != null) {
          resumeAfterTaskRemoved(pending.position, pending.removedAt)
        }
      }
    }
    // 开启"划掉后台继续播放"时用粘性重启：进程被系统回收后会自动重建服务
    return if (settingPrefs.keepPlayingAfterRemove) START_STICKY else START_NOT_STICKY
  }

  override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
//    Timber.v("onSharedPreferenceChanged, key: $key")
    when (key) {
      // 通知栏样式
      PrefKeys.Setting.NOTIFY_STYLE_CLASSIC -> {
        val wasShowing = notify.isNotifyShowing
        notify.stopForegroundAndNotification()
        notify = if (settingPrefs.classicNotify) {
          NotifyImpl(this@MusicService)
        } else {
          NotifyImpl24(this@MusicService)
        }
        if (wasShowing) {
          updateNotification()
        }
      }
      // 锁屏
      PrefKeys.Setting.LOCKSCREEN -> {
        when (settingPrefs.lockScreen) {
          LOCKSCREEN_CLOSE -> mediaSessionUpdater.clear(mediaSession)
          LOCKSCREEN_SYSTEM, LOCKSCREEN_APLAYER -> mediaSessionUpdater.updateMetadata(
            this,
            mediaSession,
            playback,
            settingPrefs.lockScreen,
            lyricManager.isDesktopLyricLocked
          )
        }
      }
      PrefKeys.Setting.SOURCE_OPEN_ACTION -> {
        if (settingPrefs.sourceOpenAction == SettingPrefs.SOURCE_OPEN_ONLY) {
          progressManager.cancelResume()
        }
      }
      // 倍速播放
      PrefKeys.Setting.SPEED -> {
        playback.speed = settingPrefs.speedValue
        pushPlaybackUiState()
      }
      // 回放增益
      PrefKeys.Setting.REPLAY_GAIN_ENABLED,
      PrefKeys.Setting.REPLAY_GAIN_MODE,
      PrefKeys.Setting.REPLAY_GAIN_PEAK_PROTECTION,
      PrefKeys.Setting.REPLAY_GAIN_PREAMP,
      PrefKeys.Setting.REPLAY_GAIN_MISSING_GAIN -> {
        playback.applyReplayGain()
      }
      // 列表循环
      PrefKeys.Setting.LIST_LOOP -> {
        applyPlayMode()
        pushPlaybackUiState()
      }
    }
  }

  private fun setUp() {
    // 配置变化
    getSharedPreferences(PrefKeys.Setting.NAME, MODE_PRIVATE)
      .registerOnSharedPreferenceChangeListener(this)
    ManualWeightPrefs.prefs(this).registerOnSharedPreferenceChangeListener(manualWeightListener)

    // 通知栏
    settingPrefs.classicNotify
    notify = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !settingPrefs.classicNotify) {
      NotifyImpl24(this)
    } else {
      NotifyImpl(this)
    }

    // 初始化Receiver
    val eventFilter = IntentFilter()
    eventFilter.addAction(MEDIA_STORE_CHANGE)
    eventFilter.addAction(PERMISSION_CHANGE)
    eventFilter.addAction(PLAYLIST_CHANGE)
    eventFilter.addAction(TAG_CHANGE)
    registerLocalReceiver(musicEventReceiver, eventFilter)

    registerLocalReceiver(controlReceiver, IntentFilter(ACTION_CMD))

    val noisyFilter = IntentFilter()
    noisyFilter.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
    noisyFilter.addAction(Intent.ACTION_HEADSET_PLUG)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(headSetReceiver, noisyFilter, RECEIVER_NOT_EXPORTED)
    } else {
      registerReceiver(headSetReceiver, noisyFilter)
    }

    registerLocalReceiver(appWidgetUpdater.receiver, IntentFilter(ACTION_WIDGET_UPDATE))
    val screenFilter = IntentFilter()
    screenFilter.addAction(Intent.ACTION_SCREEN_ON)
    screenFilter.addAction(Intent.ACTION_SCREEN_OFF)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(screenReceiver, screenFilter, RECEIVER_NOT_EXPORTED)
    } else {
      registerReceiver(screenReceiver, screenFilter)
    }
    screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
    lyricManager.isScreenOn = screenOn

    // 监听数据库变化
    contentResolver.registerContentObserver(
      MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
      true,
      mediaStoreObserver
    )

    // 定时关闭
    SleepTimer.addCallback(object : SleepTimer.Callback {
      override fun onFinish() {
        if (settingPrefs.exitAfterTimerFinish) {
          pendingClose = true
        } else {
          sendBroadcast(
            Intent(ACTION_EXIT).setComponent(
              ComponentName(
                this@MusicService, ExitReceiver::class.java
              )
            )
          )
        }
      }

      override fun revert() {
        pendingClose = false
      }
    })

    lyricManager.isServiceAvailable = true

    audioFocusManager.attach(this)
    setUpPlayback()
    setUpSession()

    launch {
      // 收集播放状态
      combine(stateSource.playbackUiState, coverResolver.revisions) { state, _ ->
        state to coverResolver.memoryRevision(state.song)
      }.distinctUntilChanged().collect {
        handleMetaChange()
      }
    }
  }

  /** 把保存的倍速同步到播放器，界面与实际保持一致 */
  private fun applySavedSpeed() {
    val speed = settingPrefs.speedValue
    if ((playback.speed - speed).absoluteValue > 0.001f) {
      playback.speed = speed
      Timber.v("applySavedSpeed: $speed")
    }
  }

  /**
   * 初始化mediaSession
   */
  private fun setUpSession() {
    val mediaButtonReceiverComponentName = ComponentName(
      applicationContext,
      MediaButtonReceiver::class.java
    )

    val mediaButtonIntent = Intent(Intent.ACTION_MEDIA_BUTTON)
    mediaButtonIntent.component = mediaButtonReceiverComponentName

    val pendingIntent =
      PendingIntent.getBroadcast(applicationContext, 0, mediaButtonIntent, getPendingIntentFlag())

    mediaSession = MediaSessionCompat(
      applicationContext,
      "APlayer",
      mediaButtonReceiverComponentName,
      pendingIntent
    )
    mediaSession.setCallback(object : MediaSessionCompat.Callback() {
      override fun onMediaButtonEvent(event: Intent): Boolean {
        Timber.v("onMediaButtonEvent")
        return MediaButtonReceiver.handleMediaButtonIntent(this@MusicService, event)
      }

      override fun onSkipToNext() {
        Timber.v("onSkipToNext")
        progressManager.cancelResume()
        skipToNext()
      }

      override fun onSkipToPrevious() {
        Timber.v("onSkipToPrevious")
        progressManager.cancelResume()
        skipToPrevious()
      }

      override fun onPlay() {
        Timber.v("onPlay")
        progressManager.cancelResume()
        start(true)
      }

      override fun onPause() {
        Timber.v("onPause")
        progressManager.cancelResume()
        pause()
      }

      override fun onStop() {
        progressManager.cancelResume()
        pause()
        notify.stopForegroundAndNotification()
        stopSelf()
      }

      override fun onSeekTo(pos: Long) {
        progressManager.cancelResume()
        seekTo(pos)
      }

      override fun onCustomAction(action: String?, extras: Bundle?) {
        Timber.v("onCustomAction, ac: $action extra: $extras")
        when (action) {
          ACTION_UNLOCK_DESKTOP_LYRIC -> lyricManager.isDesktopLyricLocked = false
          ACTION_TOGGLE_DESKTOP_LYRIC -> lyricManager.setDesktopLyricEnabled(!lyricManager.isDesktopLyricEnabled)
        }
      }
    })

    mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS or MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS)
    mediaSession.setMediaButtonReceiver(pendingIntent)
    mediaSession.isActive = true
  }

  /**
   * 初始化Mediaplayer
   */
  private fun setUpPlayback() {
    playback = ExoPlayback(this, settingPrefs.decoderMode, audioFocusManager, replayGainController)
    // 冷启动时把上次保存的倍速真正写到播放器上。
    // 之前只在 SPEED 偏好变化时才写，重启后播放器是默认 1.0，
    // 而界面读的是保存值，于是出现"显示 1.25、实际 1.00"。
    playback.speed = settingPrefs.speedValue
    playback.attach(this)
    pushProgressUiState()
    updateProgressTicker()

    Timber.v("setUpPlayback, audioSessionId: ${playback.audioSessionId}")
    EQHelper.updateAudioSession(this, playback.audioSessionId)
  }

  override fun onIsPlayingChanged(isPlaying: Boolean) {
    Timber.v("onIsPlayingChanged: $isPlaying")
    if (isPlaying) {
      progressManager.activateSource()
    }
    // 先刷新状态源，再让通知层据此进入前台；否则 ensureForeground 读到的还是旧的暂停状态，
    // startForeground 被跳过，服务只挂普通通知，后台更容易被回收。
    stateSource.updatePlaybackUiState(isPlaying = isPlaying)
    if (isPlaying) {
      // 播放期间确保服务处于前台状态，避免被系统按后台进程清理
      notify.ensureForeground(isPlaying)
    }
    progressManager.saveSource(playback)
    pushProgressUiState()
    updateProgressTicker()
    if (isPlaying) {
      // 恢复播放后重新监听曲末渐弱
      endFading = false
      restartEndFadeWatcher()
      updatePlayHistory()
    } else {
      endFadeJob?.cancel()
      endFadeJob = null
      endFading = false
    }
  }

  override fun onAudioSessionIdChanged(audioSessionId: Int) {
    Timber.v("onAudioSessionIdChanged, audioSessionId: ${playback.audioSessionId}")
    EQHelper.updateAudioSession(this, audioSessionId)
  }

  override fun onPrepare() {
    Timber.v("onPrepare, firstPrepared: $firstPrepared")
    EQHelper.updateAudioSession(this, playback.audioSessionId)
    // 异步准备完成后再次确认倍速（播放器重建/重启后 parameters 可能回到默认值）
    applySavedSpeed()

    pushPlaybackUiState()

    if (firstPrepared) {
      firstPrepared = false

      // 自动播放策略
      if (settingPrefs.autoPlay != OPEN_SOFTWARE) {
        return
      }
    }

    Timber.v("开始播放")
    // 开始播放
    start(false)
  }

  override fun onEnded() {
    Timber.v("onEnded")
    progressManager.saveSource(playback)
    if (playback.itemCount == 0) {
      notify.stopForegroundAndNotification()
    }
  }

  override fun onItemTransition(mediaItem: MediaItem?, reason: Int) {
    Timber.v("onItemTransition, id: ${mediaItem?.mediaId} reason: $reason playing: $isPlaying currentSong: ${playback.currentSong?.title}")

    Timber.v("onItemTransition, playback.audioSessionId: ${playback.audioSessionId}")
    val song = mediaItem?.localConfiguration?.tag as? Song
    progressManager.saveSource(playback)
    if (song is Song.Remote) {
      launch {
        withContext(Dispatchers.IO) {
          fetchMetaDataUseCase(song)
        }
        pushPlaybackUiState()
      }
    }

    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
      if (pendingClose) {
        Timber.v("发送Exit广播")
        sendBroadcast(
          Intent(ACTION_EXIT)
            .setComponent(ComponentName(this@MusicService, ExitReceiver::class.java))
        )
        return
      }

      if (playModel == MODE_REPEAT) {
        lastCommand = Command.PLAY
      } else {
        lastCommand = Command.SKIP_TO_NEXT
      }
    }

    // 切歌完成，重置曲末渐弱标记
    endFading = false

    // 任何切曲都要把音量拉回满格。
    // 手动切歌（NEXT/PREV）不走 AUTO 分支，上一曲残留的渐弱电平会原样带过来，
    // 表现就是"时间轴在走、但没有声音"。
    // 手动切歌不用长淡入：这里只补一个极短的爬升，有声音优先。
    val isAutoSwitch = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
      reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
    if (!isAutoSwitch) {
      // 手动切歌：直接满音量并保持一小段时间，保证"出声就是有声的"，
      // 不给任何渐变/竞态留出把音量停在中途的机会。
      volumeController.directTo(1f)
      volumeController.keepFullFor(VolumeController.KEEP_FULL_AFTER_SWITCH_MS)
    } else if (settingPrefs.crossFade) {
      volumeController.fadeInFromCurrent(settingPrefs.crossFadeInMs)
    } else {
      volumeController.directTo(1f)
    }

    if (isPlaying && reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
      updatePlayHistory(song, checkDuplicate = false)
    }

    // 加权随机：记下这一首、并按最新权重重排后面的顺序
    if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
      rememberWeightedPlay(song)
      if (isWeightedMode()) {
        // 以前每切一首就重新抽样：顺序一变，"下一首"显示的和真正播的就对不上。
        // 现在一整轮用同一份顺序，走完再抽新一轮。
        weightedPlayedInCycle++
        val total = playback.playlistSongs().size
        if (total > 1 && weightedPlayedInCycle >= total) {
          weightedPlayedInCycle = 0
          refreshWeightedOrder()
        }
      }
    }

    pushPlaybackUiState()
  }

  override fun onError(error: PlaybackException) {
    Timber.e("onPlayerError, code: ${error.errorCode} name: ${error.errorCodeName} cause: ${error.cause}")
    MessageNotifier.show(R.string.play_failed, error.errorCodeName)
    when (error.errorCode) {
      // fatal error
      PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
      PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
      PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
      PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> {
        prepareJob?.cancel()
        playback.release()
        setUpPlayback()
        launch {
          restorePlayQueue()
        }
      }
    }
  }

  override fun onPositionChange() {
    // 曲末渐弱过程中被 seek 到别处，恢复音量并重新监听
    if (endFading) {
      val position = playback.position
      val duration = playback.duration
      if (duration <= 0 ||
        position < duration - settingPrefs.crossFadeEndWindowMs - 200
      ) {
        endFading = false
        volumeController.fadeIn(250L)
      }
    }
    // 兜底：确实在播放，但音量被前面的淡出/切歌流程留在了低位，
    // 表现为时间轴正常走却没声音，暂停再开才恢复。
    // 这里不在播放状态下等到 0 才救，偏低就拉回满格（正常播放时音量恒为 1，不会误触发）。
    if (isPlaying && !endFading && !playback.isCrossfading &&
      volumeController.currentVolume() < 0.9f && !volumeController.isRamping()
    ) {
      Timber.w("检测到播放中音量偏低(${volumeController.currentVolume()})，自动恢复")
      volumeController.fadeIn(180L)
    }
    pushProgressUiState()
    progressManager.saveSource(playback)
  }

  override fun onCrossfadeFinished() {
    volumeController.markFullVolume()
    progressManager.activateAndSave(playback)
  }

  /**
   * 更新播放历史：只在歌曲真实开始播放时写入
   */
  private fun updatePlayHistory(
    song: Song? = playback.currentSong,
    checkDuplicate: Boolean = true
  ) {
    checkMainThread()
    Timber.v("updatePlayHistory, song: ${song?.title}")
    val songId = song?.takeIf { it.isLocal() }?.id ?: return
    launch {
      historyRepository.update(songId, checkDuplicate)
    }
  }

  private fun unInit() {
    if (alreadyUnInit) {
      return
    }

    progressManager.saveSource(playback)
    progressManager.stop()
    playbackFavoriteState.cancelLookup()
    appWidgetUpdater.stop()
    cancel()

    EQHelper.releaseCurrentAudioSession(this)
    if (isPlaying) {
      pause()
    }
    playback.release()
    load = 0

    notify.stopForegroundAndNotification()

    lyricManager.isServiceAvailable = false

    updateNotification()

    audioFocusManager.detach()

    mediaSessionUpdater.clear(mediaSession)
    mediaSession.isActive = false
    mediaSession.release()

    unregisterLocalReceiver(controlReceiver)
    unregisterLocalReceiver(musicEventReceiver)
    unregisterLocalReceiver(appWidgetUpdater.receiver)
    Util.unregisterReceiver(this, headSetReceiver)
    Util.unregisterReceiver(this, screenReceiver)

    getSharedPreferences(PrefKeys.Setting.NAME, MODE_PRIVATE)
      .unregisterOnSharedPreferenceChangeListener(this)
    ManualWeightPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(manualWeightListener)

    contentResolver.unregisterContentObserver(mediaStoreObserver)
    mediaStoreObserver.close()

    ShakeDetector.getInstance().stopListen()

    alreadyUnInit = true
  }

  private fun updateMediaSessionQueue() {
    mediaSessionUpdater.updateMediaSessionQueue(
      this,
      mediaSession,
      playback.getPlaylist(),
      playback.currentSong?.title,
      playback.currentIndex
    )
  }

  fun isPlayingFrom(model: APlayerModel): Boolean {
    return progressManager.isPlayingFrom(model)
  }

  suspend fun hasResumableRecord(model: APlayerModel): Boolean =
    progressManager.hasResumableRecord(model)

  fun resumeFrom(model: APlayerModel) {
    progressManager.resumeFrom(
      this,
      model,
      playback,
      onContinue = { start(false) },
      onRestore = { songs, index, positionMs ->
        progressManager.switchSource(this, playback, model)
        playback.setPlaylist(songs, index, positionMs)
        applyPlayMode()
        launch { playQueueStore.save(songs) }
        updateMediaSessionQueue()
        lastCommand = Command.PLAY_AT
        start(false)
      }
    )
  }

  /**
   * 设置播放队列
   */
  fun setPlayQueue(newQueue: List<Song>?) {
    Timber.v("setPlayQueue")
    if (newQueue.isNullOrEmpty()) {
      return
    }
    progressManager.switchSource(this, playback)
    if (newQueue == playback.getPlaylist()) {
      return
    }

    playback.setPlaylist(newQueue)
    updateMediaSessionQueue()
    launch { playQueueStore.save(newQueue) }
  }

  /**
   * 设置播放队列
   */
  fun setPlayQueue(newQueue: List<Song>?, intent: Intent, source: APlayerModel? = null) {
    Timber.v("setPlayQueue")
    // 如果是随机播放，需要更新播放模式
    val shuffle = intent.getBooleanExtra(EXTRA_SHUFFLE, false)
    if (newQueue.isNullOrEmpty()) {
      return
    }
    // 提前完成节流判断，避免命令被忽略后来源/队列已被改动。
    if (!acceptCommand(intent.getIntExtra(EXTRA_COMMAND, -1))) return
    progressManager.switchSource(this, playback, source)

    //设置的播放队列相等
    val equals = newQueue == playback.getPlaylist()
    if (!equals) {
      playback.setPlaylist(newQueue)
      launch { playQueueStore.save(newQueue) }
    }
    if (shuffle) {
      playModel = MODE_SHUFFLE
    }
    handleCommand(intent, throttleChecked = true)

    if (equals) {
      return
    }
    updateMediaSessionQueue()
  }

  /**
   * 从播放队列移除歌曲并保存
   */
  fun removeFromQueue(ids: List<Long>) {
    progressManager.cancelResume()
    progressManager.saveSource(playback)
    if (ids.isNotEmpty()) {
      val idSet = ids.toSet()
      val playlist = playback.getPlaylist()
      val indices = ArrayList<Int>()
      playlist.forEachIndexed { index, song ->
        if (idSet.contains(song.id)) {
          indices.add(index)
        }
      }

      if (indices.isNotEmpty()) {
        indices.sortDescending()
        indices.forEach { index ->
          playback.removeSong(index)
        }
        launch { playQueueStore.save(playback.getPlaylist()) }

        updateMediaSessionQueue()
        pushPlaybackUiState()
      }
    }
  }

  /**
   * 添加歌曲到播放队列并保存
   */
  fun insertToQueue(songs: List<Song>): Int {
    progressManager.cancelResume()
    val queuedIds = playback.getPlaylist().mapTo(HashSet()) { it.id }
    val newSongs = songs.filter { queuedIds.add(it.id) }
    if (newSongs.isEmpty()) return 0

    playback.addSongs(newSongs)
    launch { playQueueStore.save(playback.getPlaylist()) }
    updateMediaSessionQueue()
    pushPlaybackUiState()
    return newSongs.size
  }

  /**
   * 播放下一首
   */
  private fun skipToNext() {
    if (tryCrossfadeSkip(true)) return
    switchWithFade {
      playback.skipToNext()
      progressManager.activateAndSave(playback)
      start(true, instant = true)
    }
  }

  /**
   * 播放上一首
   */
  private fun skipToPrevious() {
    if (tryCrossfadeSkip(false)) return
    switchWithFade {
      playback.skipToPrevious()
      progressManager.activateAndSave(playback)
      start(true, instant = true)
    }
  }

  /**
   * 双轨交叉淡化切歌（已停用）。
   *
   * 实测：同时跑两个 ExoPlayer 解码，中低端机上两边抢 CPU，
   * 切过去之后新曲要缓冲一两秒才出声，界面停在 0:00、播放键退回未播放态，
   * 听感就是"卡住不动"。单轨切歌只解码一路，出声快得多，
   * 因此这里固定返回 false，全部走 [switchWithFade] 的单轨流程。
   */
  private fun tryCrossfadeSkip(@Suppress("UNUSED_PARAMETER") next: Boolean): Boolean {
    return false
  }

  /**
   * 执行切歌动作。
   *
   * 不在切之前做渐弱：单轨播放器本来就要等新曲缓冲完才出声，
   * 再在前面叠一段渐弱，只会把"没声音"的时间拉长（连点切歌时能累积到 2 秒以上）。
   * 改为按下就切，等真正出声时用极短淡入盖住起播的毛刺。
   */
  private inline fun switchWithFade(crossinline action: () -> Unit) {
    volumeController.cancelRamp()
    action()
    // 切完立刻锁定满音量，并在接下来一段时间里持续重写：
    // 切歌时有一串异步回调（切曲过渡、进度推送、焦点、看门狗）都会写音量，
    // 其中任何一个把音量写成 0 且随后的淡入被取消，就是"进度在走但没声音"。
    volumeController.directTo(1f)
    volumeController.keepFullFor(VolumeController.KEEP_FULL_AFTER_SWITCH_MS)
    armSwitchGuard()
  }

  private var switchGuardJob: Job? = null

  /**
   * 切歌后的看门狗。
   *
   * 部分机器上切到新曲会卡在「界面显示正在播放、进度不动、也没有声音」的状态：
   * 播放器认为自己还在播，但音频时钟不往前走。这里盯 6 秒，
   * 发现"在播但进度纹丝不动"就补一次 seek + start，把管线重新推起来。
   * 用户主动暂停时 isPlaying 为 false，不会误触发。
   */
  private fun armSwitchGuard() {
    switchGuardJob?.cancel()
    switchGuardJob = launch {
      var lastPosition = -1L
      var stalledTicks = 0
      var recoveries = 0
      repeat(SWITCH_GUARD_TICKS) {
        delay(SWITCH_GUARD_INTERVAL_MS)
        if (switchGuardJob?.isActive != true) return@launch
        if (!isPlaying) {
          // 没在播（缓冲中/暂停）不处理，避免把用户主动暂停的音乐重新拉起来
          lastPosition = -1L
          stalledTicks = 0
          return@repeat
        }
        val position = playback.position
        if (position == lastPosition) {
          stalledTicks++
          if (stalledTicks >= 2) {
            recoveries++
            if (recoveries >= 2) {
              // 补一次拉不起来，说明音频输出已经挂了：重建整条管线
              Timber.w("切歌后播放停滞超过 2s(pos=$position)，重启播放管线")
              volumeController.directTo(1f)
              playback.restart()
            } else {
              Timber.w("切歌后播放停滞(pos=$position)，重新拉起")
              playback.seek(position)
              playback.start()
            }
            stalledTicks = 0
            lastPosition = -1L
          }
        } else {
          stalledTicks = 0
          lastPosition = position
        }
      }
    }
  }

  /**
   * 自动切歌（播到曲末）时的收尾渐弱监听：
   * 轮询当前播放位置，剩余不足「渐变强度窗口」时开始渐弱，避免下一首硬切。
   */
  private fun restartEndFadeWatcher() {
    endFadeJob?.cancel()
    endFadeJob = null
    if (!settingPrefs.crossFade) {
      return
    }
    endFadeJob = launch {
      while (isActive) {
        if (isPlaying && !endFading && !playback.isCrossfading) {
          val position = playback.position
          val duration = playback.duration
          val window = settingPrefs.crossFadeEndWindowMs
          if (position >= 0 && duration > 0) {
            val remaining = duration - position
            if (remaining in 1L..window) {
              endFading = true
              // 只渐弱到 0.25，留一点声音；切歌后从这里接着渐强，避免"渐弱到底再起"的停顿感
              volumeController.fadeToLevel(
                VolumeController.END_FADE_FLOOR,
                remaining.coerceIn(
                  MIN_END_FADE_MS,
                  minOf(window, VolumeController.MAX_END_FADE_MS)
                )
              )
            }
          }
        }
        delay(80)
      }
    }
  }

  /**
   * 播放
   */
  private fun start(crossFade: Boolean, instant: Boolean = false) {
    Timber.v("play: $crossFade, instant: $instant")
//    if (!playback.isPrepared) {
//      MessageNotifier.show(R.string.buffering_wait)
//      return
//    }

    // 播放
    playback.start()

    if (instant) {
      // 切歌路径：不要先把音量归零再淡入。
      // 归零是"从 0 开始"的语义，一旦随后的淡入被别的回调打断，就永久停在 0，
      // 表现就是进度在走、完全没声音。切歌只需要保证"出声即满音量"。
      volumeController.directTo(1f)
      volumeController.keepFullFor(VolumeController.KEEP_FULL_AFTER_SWITCH_MS)
    } else if (crossFade && settingPrefs.crossFade) {
      // 固定用很短的淡入：这里是从「开始出声」那一刻起算的，
      // 用用户配置的几百毫秒会让人觉得"点完半天没声"
      volumeController.fadeInFromSilence(VolumeController.SWITCH_FADE_IN_MS)
    } else {
      volumeController.directTo(1f)
    }
  }

  /**
   * 推送播放状态更新
   */
  private fun pushPlaybackUiState() {
    val currentSong = playback.currentSong ?: EMPTY_SONG
    val songChanged = currentSong.id != stateSource.currentPlaybackUiState.song.id

    MusicStateSource.updatePlaybackUiState(
      song = currentSong,
      nextSong = playback.nextSong ?: EMPTY_SONG,
      isPlaying = playback.isPlaying,
      speed = settingPrefs.speedValue,
      playModel = playModel,
      lastOp = lastCommand
    )
    if (songChanged) {
      playbackFavoriteState.refresh(this, currentSong, stateSource)
    }
    onPositionChange()
  }

  /**
   * 亮屏且正在播放时定时推送界面进度
   */
  private fun updateProgressTicker() {
    if (!isActive || !screenOn || !::playback.isInitialized || !isPlaying) {
      progressTickerJob?.cancel()
      progressTickerJob = null
      return
    }
    if (progressTickerJob?.isActive == true) return
    progressTickerJob = launch {
      while (isActive) {
        pushProgressUiState()
        delay(100)
      }
    }
  }

  /**
   * 推送进度更新
   */
  private fun pushProgressUiState() {
    val position = playback.position
    val duration = playback.duration
    val buffered = playback.bufferedPosition
    stateSource.updateProgressUiState(
      position = if (position == C.TIME_UNSET) 0 else position,
      duration = if (duration == C.TIME_UNSET) 0 else duration,
      buffered = if (buffered == C.TIME_UNSET) 0 else buffered
    )
  }

  /**
   * 根据当前播放状态暂停或者继续播放
   */
  private fun playPause() {
    Timber.v("playPause")
    if (playback.isPlaying) {
      pause()
    } else {
      start(true)
    }
  }

  /**
   * 暂停
   */
  private fun pause() {
    Timber.v("pause")
    // 如果当前已经暂停了 就不重复操作了 避免已经关闭了通知栏又再次显示
    if (!playback.isPlaying) {
      return
    }
    if (settingPrefs.crossFade) {
      volumeController.fadeOut(settingPrefs.crossFadePauseMs)
    } else {
      playback.pause()
    }
  }

  /**
   * 播放选中的歌曲 比如在全部歌曲或者专辑详情里面选中某一首歌曲
   *
   * @param position 播放位置
   */
  private fun playAt(position: Int) {
    Timber.v("playAt, $position")

    if (position == -1 || position >= playback.itemCount) {
      MessageNotifier.show(R.string.illegal_arg)
      return
    }

    switchWithFade {
      playback.skipTo(position)
      progressManager.activateAndSave(playback)
      start(true, instant = true)
    }
  }

  private fun refreshMediaStore() {
    coverResolver.refreshMemory()
    Util.sendLocalBroadcast(Intent(MEDIA_STORE_CHANGE))
  }

  override fun onMediaStoreChanged() {
    // The observer has already invalidated covers; the existing broadcast refreshes UI lists.
  }

  override fun onPermissionChanged(has: Boolean) {
    if (has != hasPermission && has) {
      hasPermission = true
      launch {
        load()
      }
    }
  }

  /**
   * 标签改变，比如编辑了标题等信息
   */
  override fun onTagChanged(oldSong: Song?, newSong: Song) {
    if (!newSong.isLocal() || !newSong.valid()) {
      return
    }

    launch {
      val scanned = withContext(Dispatchers.IO) { songRepository.song(newSong.id) } ?: newSong
      playback.replaceSong(scanned)
      lyricManager.clearCache(scanned)
      lyricManager.updateLyrics(scanned)
      updateMediaSessionQueue()
      pushPlaybackUiState()
    }
  }

  override fun onPlayListChanged(name: String) {
    Timber.v("onPlayListChanged: $name")
  }

  override fun onServiceConnected(service: MusicService) {

  }

  override fun onServiceDisConnected() {

  }

  inner class MusicEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
      handleMusicEvent(intent)
    }
  }

  private fun handleStartCommandIntent(commandIntent: Intent?, action: String?) {
    Timber.v("handleStartCommandIntent: $commandIntent")
    if (action == null) {
      return
    }
    firstPrepared = false
    when (action) {
      ACTION_APPWIDGET_OPERATE -> {
        handleCommand(
          Intent(ACTION_CMD).putExtra(
            EXTRA_COMMAND,
            commandIntent?.getIntExtra(EXTRA_COMMAND, -1)
          )
        )
      }

      ACTION_SHORTCUT_SHUFFLE -> {
        if (playModel != MODE_SHUFFLE) {
          playModel = MODE_SHUFFLE
        }
        handleCommand(Intent(ACTION_CMD).putExtra(EXTRA_COMMAND, Command.SKIP_TO_NEXT))
      }

      ACTION_SHORTCUT_MYLOVE -> {
        tryLaunch {
          val playlist = playListRepository.getFavorite() ?: return@tryLaunch

          val songs =
            withContext(Dispatchers.IO) { songRepository.getSongsByModels(listOf(playlist)) }

          if (songs.isEmpty()) {
            MessageNotifier.show(R.string.list_is_empty)
            return@tryLaunch
          }

          setPlayQueue(songs, Intent(ACTION_CMD).apply {
            putExtra(EXTRA_COMMAND, Command.PLAY_AT)
            putExtra(EXTRA_POSITION, 0)
          }, source = playlist)
        }

      }

      ACTION_SHORTCUT_LASTADDED -> {
        tryLaunch {
          val songs = withContext(Dispatchers.IO) {
            songRepository.getLastAddedSongs()
          }
          if (songs.isEmpty()) {
            MessageNotifier.show(R.string.list_is_empty)
            return@tryLaunch
          }
          val lastedIntent = Intent(ACTION_CMD)
          lastedIntent.putExtra(EXTRA_COMMAND, Command.PLAY_AT)
          lastedIntent.putExtra(EXTRA_POSITION, 0)
          setPlayQueue(songs, lastedIntent)
        }

      }

      else -> if (action.equals(ACTION_CMD, ignoreCase = true)) {
        handleCommand(commandIntent)
      }
    }
  }

  private fun handleMusicEvent(intent: Intent?) {
    if (intent == null) {
      return
    }
    when (intent.action) {
      MEDIA_STORE_CHANGE -> onMediaStoreChanged()
      PERMISSION_CHANGE -> onPermissionChanged(intent.getBooleanExtra(EXTRA_PERMISSION, false))
      PLAYLIST_CHANGE -> onPlayListChanged(intent.getStringExtra(EXTRA_PLAYLIST) ?: "")
      TAG_CHANGE -> {
        val newSong = intent.getSerializableExtra(BaseMusicActivity.EXTRA_NEW_SONG) as Song?
        val oldSong = intent.getSerializableExtra(BaseMusicActivity.EXTRA_OLD_SONG) as Song?
        if (newSong != null) {
          onTagChanged(oldSong, newSong)
        }
      }
    }
  }

  private fun handleMetaChange() {
    val song = playback.currentSong ?: EMPTY_SONG
    if (song == EMPTY_SONG) {
      return
    }
    appWidgetUpdater.updateWidget(this, this, isPlaying, screenOn)

    // 正在播放、已有通知在显示、用户操作过
    if (isPlaying || notify.isNotifyShowing || lastCommand != -1) {
      updateNotification()
    }
    mediaSessionUpdater.updateMetadata(
      this,
      mediaSession,
      playback,
      settingPrefs.lockScreen,
      lyricManager.isDesktopLyricLocked
    )
    progressManager.start(this) { playback }
    // 保存当前播放歌曲
    settingPrefs.lastSong = if (song.isLocal()) song.id.toString() else song.data
  }

  fun updateNotification() {
    if (stop) return
    notify.updateAndNotify()
  }

  fun updateNotificationWithLrc(lrc: String) {
    notify.updateWithLyric(lrc)
  }

  fun clearStatusBarLyricNotification() {
    notify.clearStatusBarLyricNotification()
  }

  /**
   * 接受控制命令 包括暂停、播放、上下首、改版播放模式等
   */
  private var lastCommandTime: Long = 0

  inner class ControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
      handleCommand(intent)
    }
  }

  private fun handleCommand(intent: Intent?, throttleChecked: Boolean = false) = launch {
    if (intent == null || intent.extras == null) {
      return@launch
    }
    val command = intent.getIntExtra(EXTRA_COMMAND, -1)
    Timber.v("handleCommand, command: $command")

    if (!throttleChecked && !acceptCommand(command)) return@launch

    val requiresQueue = command == Command.PLAY_AT
        || command == Command.SKIP_TO_PREVIOUS
        || command == Command.SKIP_TO_NEXT
        || command == Command.PLAY_PAUSE
        || command == Command.PAUSE
        || command == Command.PLAY

    if (requiresQueue && playback.itemCount == 0) {
      load()
      if (playback.itemCount == 0) return@launch
    }

    when (command) {
      Command.PLAY_AT, Command.SKIP_TO_PREVIOUS, Command.SKIP_TO_NEXT,
      Command.PLAY_PAUSE, Command.PAUSE, Command.PLAY, Command.PLAY_TEMP,
      Command.SEEK_TO, Command.ADD_TO_NEXT_SONG, Command.CLOSE_NOTIFY -> progressManager.cancelResume()
    }

    lastCommand = command
    when (command) {
      // 关闭通知栏
      Command.CLOSE_NOTIFY -> {
        pause()
        delay(300)
        notify.stopForegroundAndNotification()
      }
      // 播放选中的歌曲
      Command.PLAY_AT -> {
        playAt(intent.getIntExtra(EXTRA_POSITION, -1))
      }
      // 播放上一首
      Command.SKIP_TO_PREVIOUS -> {
        skipToPrevious()
      }
      // 播放下一首
      Command.SKIP_TO_NEXT -> {
        skipToNext()
      }
      // 暂停或者继续播放
      Command.PLAY_PAUSE -> {
        playPause()
        if (!playback.isPlaying) cancelPendingResume()
      }
      // 暂停
      Command.PAUSE -> {
        pause()
        if (!playback.isPlaying) cancelPendingResume()
      }
      // 继续播放
      Command.PLAY -> {
        start(true)
      }
      // 改变播放模式
      Command.CHANGE_MODEL -> {
        playModel = if (playModel == MODE_WEIGHTED_MANUAL) MODE_LOOP else playModel + 1
      }
      // 取消或者添加收藏
      Command.LOVE -> {
        playback.currentSong?.let {
          if (playbackFavoriteState.toggle(it, stateSource)) {
            appWidgetUpdater.updateWidget(this@MusicService, this, isPlaying, screenOn)
          }
        }
      }
      // 桌面歌词
      Command.TOGGLE_DESKTOP_LYRIC -> {
        lyricManager.setDesktopLyricEnabled(!lyricManager.isDesktopLyricEnabled)
      }
      // 临时播放一首歌曲
      Command.PLAY_TEMP -> {
        intent.getSerializableExtra(EXTRA_SONG)?.let {
          lastCommand = Command.PLAY_TEMP
          val song = it as Song.Local

          progressManager.switchSource(this, playback)

          if (playback.currentSong?.id == song.id) {
            // 如果是当前歌曲，从头播放
            seekTo(0)
          } else {
            playback.addToNextSong(song)
            skipToNext()
          }

          playQueueStore.save(playback.getPlaylist())
          start(true)
        }
      }
      // 解锁桌面歌词
      Command.UNLOCK_DESKTOP_LYRIC -> {
        lyricManager.isDesktopLyricLocked = false
      }
      // 某一首歌曲添加至下一首播放
      Command.ADD_TO_NEXT_SONG -> {
        val nextSong = intent.getSerializableExtra(EXTRA_SONG) as Song? ?: return@launch

        if (playback.addToNextSong(nextSong)) {
          // 同步更新
          playQueueStore.save(playback.getPlaylist())
          pushPlaybackUiState()
          MessageNotifier.show(R.string.already_add_to_next_song)
        }

      }
      // 切换定时器
      Command.TOGGLE_TIMER -> {
        if (!settingPrefs.timerStartAuto) {
          MessageNotifier.show(R.string.plz_set_default_time)
        }
        SleepTimer.toggleTimer((settingPrefs.timerDefaultDuration * 1000).toLong())
      }
      // Seek
      Command.SEEK_TO -> {
        val pos = intent.getLongExtra(EXTRA_PROGRESS, -1L)
        if (pos >= 0L) {
          seekTo(pos)
        }
      }

      else -> {
        Timber.v("unknown command")
      }
    }
  }

  private fun acceptCommand(command: Int): Boolean {
    if (!shouldThrottleCommand(command)) return true
    val now = System.currentTimeMillis()
    if (now - lastCommandTime < INTERVAL_CONTROL) {
      Timber.w("ignore command")
      return false
    }
    lastCommandTime = now
    return true
  }

  private fun shouldThrottleCommand(command: Int): Boolean {
    return command == Command.PLAY_AT
        || command == Command.SKIP_TO_PREVIOUS
        || command == Command.SKIP_TO_NEXT
        || command == Command.PLAY_PAUSE
        || command == Command.PAUSE
        || command == Command.PLAY
  }

  fun updatePlaybackState() {
    mediaSessionUpdater.updatePlaybackState(this, mediaSession, playback, lyricManager.isDesktopLyricLocked)
  }

  /**
   * 设置播放进度
   */
  private fun seekTo(current: Long) {
    if (playback.isPrepared) {
      progressManager.activateSource()
      playback.seek(current)
      progressManager.saveSource(playback)
      updatePlaybackState()
    }
  }

  private suspend fun load() {
    if (load >= LOADING || !hasPermission) {
      return
    }
    Timber.v("load")
    load = LOADING
    // 第一次启动软件
    if (settingPrefs.firstLoad) {
      settingPrefs.firstLoad = false
      // 新建我的收藏
      playListRepository.insertPlayList(getString(R.string.my_favorite))

      // 通知栏样式
      settingPrefs.classicNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.N
    }

    // 摇一摇
    if (settingPrefs.shake) {
      ShakeDetector.getInstance().beginListen()
    }

    restorePlayQueue()

    load = LOAD_SUCCESS
  }

  private suspend fun restorePlayQueue() {
    // 读取播放列表
    val (queue, pos, hasSavedQueue) = withContext(Dispatchers.IO) {
      playQueueStore.restore()
    }

    // 用户已经建立队列时，不再覆盖它。
    if (playback.itemCount != 0) return

    if (!progressManager.restoreSource(this, hasSavedQueue) {
        playback.itemCount == 0
      }) return

    if (queue.isNotEmpty()) {
      playback.setPlaylist(
        queue,
        pos,
        if (firstPrepared && settingPrefs.playAtBreakPoint && settingPrefs.lastProgress > 0) {
          settingPrefs.lastProgress.toLong()
        } else {
          0L
        }
      )
      applyPlayMode()
    }
  }

  override fun onFocusGained() {
    Timber.v("onFocusGained")
    if (wasPlaying) {
      start(true)
      wasPlaying = false
      lastCommand = Command.PLAY_PAUSE
    } else if (settingPrefs.crossFade) {
      // 焦点恢复：从当前音量（可能被 duck 到 0.1）渐强回正常
      volumeController.fadeIn(settingPrefs.crossFadeInMs)
    } else {
      volumeController.directTo(1f)
    }
  }

  override fun onFocusLost() {
    Timber.v("onFocusLost")
    val ignoreFocus = settingPrefs.ignoreAudioFocus
    if (ignoreFocus && !audioFocusManager.shouldPauseForPhoneCall()) {
      Timber.v("忽略音频焦点 不暂停")
      return
    }
    if (isPlaying) {
      Timber.tag("KeepAlive").v("onFocusLost -> pause")
      lastCommand = Command.PLAY_PAUSE
      pause()
    }
  }

  private var wasPlaying = false
  override fun onFocusLostTransient() {
    Timber.v("onFocusLostTransient")
    wasPlaying = isPlaying
    if (isPlaying) {
      lastCommand = Command.PLAY_PAUSE
      pause()
    }
  }

  override fun onFocusDuck() {
    Timber.v("onFocusDuck")
    if (isPlaying) {
      volumeController.directTo(.1f)
    }
  }

  private inner class ScreenReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
      val action = intent.action
      Timber.tag("ScreenReceiver").v(action)
      if (Intent.ACTION_SCREEN_ON == action) {
        screenOn = true
        //显示锁屏
        if (isPlaying && settingPrefs.lockScreen == LOCKSCREEN_APLAYER) {
          try {
            context.startActivity(
              Intent(context, LockScreenActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
          } catch (e: Exception) {
            Timber.v("启动锁屏页失败: $e")
          }
        }
        //重新开始更新桌面部件
        appWidgetUpdater.updateWidget(this@MusicService, this@MusicService, isPlaying, screenOn)
      } else {
        screenOn = false
        //停止更新桌面部件
        appWidgetUpdater.stop()
      }
    }
  }

  companion object {
    /** 加权随机：最近放过的歌降权到原来的 1/5 */
    const val RECENT_PLAY_PENALTY = 0.2f

    /** 加权随机：记住最近几首，避免原地循环 */
    const val RECENT_WEIGHTED_SIZE = 5


    /** 曲末渐弱的最短时长，避免结尾只剩几十毫秒时渐变听不出来 */
    private const val MIN_END_FADE_MS = 150L

    /** 切歌看门狗：轮询间隔与总轮次（400ms × 15 ≈ 6 秒） */
    private const val SWITCH_GUARD_INTERVAL_MS = 400L
    private const val SWITCH_GUARD_TICKS = 15

    const val TAG_LIFECYCLE = "ServiceLifeCycle"
    const val EXTRA_SONG = "song"
    const val EXTRA_POSITION = "position"

    private const val APLAYER_PACKAGE_NAME = "remix.myplayer"

    // 媒体数据库变化
    const val MEDIA_STORE_CHANGE = "$APLAYER_PACKAGE_NAME.media_store.change"

    // 读写权限变化
    const val PERMISSION_CHANGE = "$APLAYER_PACKAGE_NAME.permission.change"

    // 播放列表变换
    const val PLAYLIST_CHANGE = "$APLAYER_PACKAGE_NAME.playlist.change"

    // 歌曲标签变化
    const val TAG_CHANGE = "$APLAYER_PACKAGE_NAME.tag_change"

    const val EXTRA_COMMAND = "command"
    const val EXTRA_SHUFFLE = "shuffle"
    const val EXTRA_PROGRESS = "progress"
    const val ACTION_APPWIDGET_OPERATE = "$APLAYER_PACKAGE_NAME.appwidget.operate"
    const val ACTION_SHORTCUT_SHUFFLE = "$APLAYER_PACKAGE_NAME.shortcut.shuffle"
    const val ACTION_SHORTCUT_MYLOVE = "$APLAYER_PACKAGE_NAME.shortcut.my_love"
    const val ACTION_SHORTCUT_LASTADDED = "$APLAYER_PACKAGE_NAME.shortcut.last_added"
    const val ACTION_CMD = "$APLAYER_PACKAGE_NAME.cmd"
    const val ACTION_WIDGET_UPDATE = "$APLAYER_PACKAGE_NAME.widget_update"
    const val ACTION_UNLOCK_DESKTOP_LYRIC = "$APLAYER_PACKAGE_NAME.unlock.desktop_lyric"
    const val ACTION_TOGGLE_DESKTOP_LYRIC = "$APLAYER_PACKAGE_NAME.toggle.desktop_lyric"

    private const val INTERVAL_CONTROL = 500
  }
}
