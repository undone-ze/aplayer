package remix.myplayer.service.playback

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.storage.StorageManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.ShuffleOrder
import remix.myplayer.data.model.audio.Song
import remix.myplayer.helper.EQHelper
import remix.myplayer.data.prefs.SettingPrefs.Companion.DECODER_MODE_FFMPEG
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_LOOP
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_REPEAT
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_SHUFFLE
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_WEIGHTED
import remix.myplayer.data.prefs.SettingPrefs.Companion.MODE_WEIGHTED_MANUAL
import remix.myplayer.service.AudioFocusManager
import remix.myplayer.service.playback.Playback.PlayerCallback
import remix.myplayer.service.playback.extractor.ApeExtractorsFactory
import remix.myplayer.util.Constants.MB
import remix.myplayer.util.ext.checkMainThread
import timber.log.Timber
import java.io.File

@OptIn(UnstableApi::class)
class ExoPlayback(
  private val context: Context,
  private val decoderMode: Int,
  private val audioFocusManager: AudioFocusManager,
  private val replayGainController: ReplayGainController,
) : Playback {

  override var speed: Float
    get() = player.playbackParameters.speed
    set(value) {
      val current = player.playbackParameters
      player.playbackParameters = PlaybackParameters(value, current.pitch)
    }

  override val isPlaying: Boolean
    get() = player.isPlaying

  override val isEnded: Boolean
    get() = player.playbackState == Player.STATE_ENDED

  override val currentSong: Song?
    get() = player.currentMediaItem?.localConfiguration?.tag as? Song

  override val currentIndex: Int
    get() = player.currentMediaItemIndex

  override val itemCount: Int
    get() = player.mediaItemCount

  override val nextSong: Song?
    get() {
      // 单曲循环时"下一首"就是当前这首：返回它自己，界面才不会显示列表里的另一首歌
      if (player.repeatMode == Player.REPEAT_MODE_ONE) return currentSong
      val index = getNextSongIndex()
      if (index == C.INDEX_UNSET || index == player.currentMediaItemIndex) return null
      val timeline = player.currentTimeline
      val window = Timeline.Window()
      timeline.getWindow(index, window)
      return window.mediaItem.localConfiguration?.tag as? Song
    }

  override var isPrepared: Boolean = false
    private set

  override val isCrossfading: Boolean
    get() = bridgePlayer != null

  override val audioSessionId: Int
    get() = player.audioSessionId

  private var callback: PlayerCallback? = null

  private val localDataSourceFactory = DefaultDataSource.Factory(context)
  private val extractorsFactory = ApeExtractorsFactory()

  private var bridgePlayer: ExoPlayer? = null
  private val bridgeHandler = Handler(Looper.getMainLooper())
  private var bridgeRampRunnable: Runnable? = null

  private fun buildMainPlayer(): ExoPlayer {
    val rendererMode = resolveRendererMode(decoderMode)
    val renderersFactory = ReplayGainRenderersFactory(
      context, rendererMode, replayGainController.processor, EqProcessorHolder.processor
    )
    Timber.v("rendererMode: $rendererMode, decoderMode: $decoderMode")
    // 加大缓冲：切歌/后台被相机等应用抢 CPU 时，靠缓冲余量顶住，
    // 而不是等播放线程重新填满缓冲（那一段就是"没声音"）
    val loadControl = DefaultLoadControl.Builder()
      .setBufferDurationsMs(
        /* minBufferMs = */ 20_000,
        /* maxBufferMs = */ 60_000,
        /* bufferForPlaybackMs = */ 3_000,
        /* bufferForPlaybackAfterRebufferMs = */ 8_000
      )
      .build()
    return ExoPlayer.Builder(context, renderersFactory)
      .setLoadControl(loadControl)
      .build().apply {
      playWhenReady = false
      val attrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()
      setAudioAttributes(attrs, /* handleAudioFocus= */ false)
      setWakeMode(C.WAKE_MODE_LOCAL)
      addListener(object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
          callback?.onIsPlayingChanged(isPlaying)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
          Timber.tag(TAG).v("onAudioSessionIdChanged: $audioSessionId")
          callback?.onAudioSessionIdChanged(audioSessionId)
        }

        override fun onPlaybackStateChanged(state: Int) {
          Timber.tag(TAG).v("onPlaybackStateChanged: $state")
          when (state) {
            Player.STATE_READY -> {
              if (!isPrepared) {
                isPrepared = true
                callback?.onPrepare()
              }
            }

            Player.STATE_BUFFERING -> {
              callback?.onPositionChange()
            }

            Player.STATE_ENDED -> {
              callback?.onEnded()
            }

            Player.STATE_IDLE -> {
              isPrepared = false
            }
          }
        }

        override fun onPlayerError(error: PlaybackException) {
          callback?.onError(error)
        }

        override fun onPositionDiscontinuity(
          oldPosition: Player.PositionInfo,
          newPosition: Player.PositionInfo,
          reason: Int
        ) {
          if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            callback?.onPositionChange()
          }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
          replayGainController.applyFor(currentSong)
          callback?.onItemTransition(mediaItem, reason)
        }
      })
    }
  }

  private val player: ExoPlayer = buildMainPlayer()

  // 构建MediaSource
  private fun buildSource(song: Song): MediaSource {
    val mediaItem =
      MediaItem.Builder().setUri(song.contentUri).setMediaId(song.id.toString()).setTag(song)
        .build()
    return if (song is Song.Remote) {
      if (song.contentUri.scheme == "smb") {
        val smbFactory = SmbDataSourceFactory()
        val cacheFactory = CacheDataSource.Factory()
          .setCache(MediaCache.get(context))
          .setUpstreamDataSourceFactory(smbFactory)
          .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        ProgressiveMediaSource.Factory(cacheFactory, extractorsFactory)
          .createMediaSource(mediaItem)
      } else {
        val httpFactory = DefaultHttpDataSource.Factory()
          .setDefaultRequestProperties(song.headers)
        // 缓存
        val cacheFactory = CacheDataSource.Factory()
          .setCache(MediaCache.get(context))
          .setUpstreamDataSourceFactory(httpFactory)
          .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        ProgressiveMediaSource.Factory(cacheFactory, extractorsFactory)
          .createMediaSource(mediaItem)
      }
    } else {
      ProgressiveMediaSource.Factory(localDataSourceFactory, extractorsFactory)
        .createMediaSource(mediaItem)
    }
  }

  override fun setPlaylist(songs: List<Song>, index: Int, offset: Long) {
    checkMainThread()
    isPrepared = false

    val startPosition = sanitizeStartPosition(songs.getOrNull(index), offset)
    val sources = songs.map { buildSource(it) }
    player.setMediaSources(sources, index, startPosition)
    player.prepare()
  }

  /**
   * 校正起始播放位置。
   *
   * 进度记忆/外部指令可能传入接近甚至超过歌曲结尾的位置，若直接使用，
   * ExoPlayer 会在加载完成后立刻判定播放结束并自动切到下一首（表现为“间歇跳歌”）。
   * 这里在剩余不足 [MIN_REMAIN_MS] 或越界时回退到开头。
   */
  private fun sanitizeStartPosition(song: Song?, offset: Long): Long {
    val position = offset.coerceAtLeast(0L)
    val duration = song?.duration ?: 0L
    if (duration <= 0L) {
      return position
    }
    if (position >= duration - MIN_REMAIN_MS) {
      Timber.w("Start position $position is too close to end of ${song?.title} ($duration), fallback to 0")
      return 0L
    }
    return position
  }

  // 从Timeline获取当前播放列表
  override fun getPlaylist(): List<Song> {
    val timeline = player.currentTimeline
    val list = ArrayList<Song>()
    val window = Timeline.Window()
    for (i in 0 until timeline.windowCount) {
      timeline.getWindow(i, window)
      val mediaItem = window.mediaItem
      (mediaItem.localConfiguration?.tag as? Song)?.let {
        list.add(it)
      }
    }
    return list
  }

  override fun addSongs(songs: List<Song>, index: Int) {
    checkMainThread()
    if (songs.isEmpty()) return
    // 向空队列或已播放结束的队列添加歌曲时，不应自动开始播放。
    if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) {
      player.pause()
    }
    val sources = songs.map { buildSource(it) }
    if (index == -1) {
      player.addMediaSources(sources)
    } else {
      player.addMediaSources(index.coerceIn(0, player.mediaItemCount), sources)
    }
  }

  override fun addToNextSong(nextSong: Song): Boolean {
    checkMainThread()
    if (currentSong?.id == nextSong.id) {
      return false
    }

    if (player.mediaItemCount == 0) {
      addSongs(listOf(nextSong), 0)
      return true
    }

    val existingIndex = findIndexOfSong(nextSong.id)

    // 无论什么模式，物理上都移动/插入到 currentIndex + 1
    val targetIndex =
      if (existingIndex != C.INDEX_UNSET && existingIndex < currentIndex) currentIndex else currentIndex + 1

    if (existingIndex == C.INDEX_UNSET) {
      addSongs(listOf(nextSong), targetIndex)
    } else {
      player.moveMediaItem(existingIndex, targetIndex)
    }

    // 如果是随机模式，还需要调整 ShuffleOrder 确保逻辑上也是下一首
    if (player.shuffleModeEnabled) {
      val indices = buildShuffledIndices(player.shuffleOrder, player.mediaItemCount).toMutableList()
      indices.remove(targetIndex)
      indices.add(indices.indexOf(currentIndex) + 1, targetIndex)

      player.shuffleOrder = ShuffleOrder.DefaultShuffleOrder(
        indices.toIntArray(),
        System.currentTimeMillis()
      )
    }

    return true
  }

  private fun findIndexOfSong(songId: Long): Int {
    val timeline = player.currentTimeline
    val window = Timeline.Window()
    for (i in 0 until timeline.windowCount) {
      timeline.getWindow(i, window)
      val song = window.mediaItem.localConfiguration?.tag as? Song
      if (song?.id == songId) {
        return i
      }
    }
    return C.INDEX_UNSET
  }

  private fun buildShuffledIndices(order: ShuffleOrder, length: Int): IntArray {
    val result = IntArray(length)
    var i = 0
    var index = order.firstIndex
    while (index != C.INDEX_UNSET && i < length) {
      result[i++] = index
      index = order.getNextIndex(index)
    }
    return if (i == length) result else IntArray(length) { it }
  }

  override fun removeSong(index: Int) {
    checkMainThread()
    if (index in 0 until player.mediaItemCount) {
      player.removeMediaItem(index)
    }
  }

  override fun replaceSong(song: Song) {
    checkMainThread()

    val index = findIndexOfSong(song.id)
    if (index != C.INDEX_UNSET) {
      val mediaItem = player.getMediaItemAt(index)
//      mediaItem.localConfiguration?.tag = song
      player.replaceMediaItem(index, mediaItem.buildUpon().setTag(song).build())
    }
  }

  override fun setMode(mode: Int, listLoop: Boolean) {
    checkMainThread()
    when (mode) {
      MODE_LOOP -> {
        player.repeatMode = if (listLoop) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        player.shuffleModeEnabled = false
      }

      MODE_REPEAT -> {
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.shuffleModeEnabled = false
      }

      MODE_SHUFFLE -> {
        player.repeatMode = if (listLoop) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        // Media3 会在关闭随机模式后保留原 ShuffleOrder，重新进入时需要主动洗牌。
        if (!player.shuffleModeEnabled) {
          player.shuffleOrder = ShuffleOrder.DefaultShuffleOrder(player.mediaItemCount)
        }
        player.shuffleModeEnabled = true
      }

      // 加权随机：顺序由 MusicService 按播放次数算好后通过 setWeightedOrder 设置，
      // 这里只负责打开 shuffle 通道，绝不能套用上面的真随机洗牌。
      MODE_WEIGHTED, MODE_WEIGHTED_MANUAL -> {
        player.repeatMode = if (listLoop) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        if (!player.shuffleModeEnabled) {
          player.shuffleModeEnabled = true
        }
      }

      else -> {
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.shuffleModeEnabled = false
      }
    }
  }

  override fun playlistSongs(): List<Song> {
    val timeline = player.currentTimeline
    if (timeline.isEmpty) return emptyList()
    val window = Timeline.Window()
    return (0 until timeline.windowCount).mapNotNull { index ->
      timeline.getWindow(index, window).mediaItem.localConfiguration?.tag as? Song
    }
  }

  override fun setWeightedOrder(weights: FloatArray) {
    checkMainThread()
    if (weights.isEmpty() || weights.size != player.mediaItemCount) return
    // 只换顺序、不动播放位置：setShuffleOrder 会保留当前正在播的这首歌
    player.shuffleOrder = WeightedShuffleOrder(weights)
    if (!player.shuffleModeEnabled) {
      player.shuffleModeEnabled = true
    }
  }

  override fun skipToNext() {
    checkMainThread()
    val timeline = player.currentTimeline
    if (timeline.isEmpty) return

    // 无论什么模式，手动切歌都应该跳到下一首（在单曲循环下需要强制切到下一首）
    val nextIndex = timeline.getNextWindowIndex(
      player.currentMediaItemIndex,
      Player.REPEAT_MODE_ALL,
      player.shuffleModeEnabled
    )

    if (nextIndex != C.INDEX_UNSET) {
      player.seekToDefaultPosition(nextIndex)
      ensurePrepared()
    }
  }

  override fun skipToPrevious() {
    checkMainThread()
    val timeline = player.currentTimeline
    if (timeline.isEmpty) return

    // 类似 skipToNext，单曲循环下也需要切到上一首
    val previousIndex = timeline.getPreviousWindowIndex(
      player.currentMediaItemIndex,
      Player.REPEAT_MODE_ALL,
      player.shuffleModeEnabled
    )
    if (previousIndex != C.INDEX_UNSET) {
      player.seekToDefaultPosition(previousIndex)
      ensurePrepared()
    }
  }

  override fun skipTo(index: Int) {
    checkMainThread()
    player.seekTo(index, C.TIME_UNSET)
    ensurePrepared()
  }

  private fun ensurePrepared() {
    if (!isPrepared) {
      player.prepare()
    }
  }

  /**
   * 交叉淡化切歌：第二轨（bridge）加载目标曲目，与当前曲目重叠渐变；
   * 渐变结束后把主播放器对齐到目标曲目并释放桥接轨。加载失败/超时自动回退普通切换。
   */
  override fun crossfadeSkip(next: Boolean, durationMs: Long): Boolean {
    checkMainThread()
    if (bridgePlayer != null) return false
    val timeline = player.currentTimeline
    if (timeline.isEmpty) return false

    val targetIndex = if (next) {
      timeline.getNextWindowIndex(
        player.currentMediaItemIndex, Player.REPEAT_MODE_ALL, player.shuffleModeEnabled
      )
    } else {
      timeline.getPreviousWindowIndex(
        player.currentMediaItemIndex, Player.REPEAT_MODE_ALL, player.shuffleModeEnabled
      )
    }
    if (targetIndex == C.INDEX_UNSET || targetIndex == player.currentMediaItemIndex) return false

    val window = Timeline.Window()
    timeline.getWindow(targetIndex, window)
    val targetSong = window.mediaItem.localConfiguration?.tag as? Song ?: return false

    val bridge = buildBridgePlayer()
    bridge.playbackParameters = player.playbackParameters
    bridge.setMediaSource(buildSource(targetSong))
    bridge.prepare()
    bridge.playWhenReady = true
    bridge.volume = 0f
    bridgePlayer = bridge

    var ready = false
    bridge.addListener(object : Player.Listener {
      override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_READY && !ready) {
          ready = true
          beginBridgeRamp(bridge, targetIndex, durationMs)
        }
      }

      override fun onPlayerError(error: PlaybackException) {
        ready = true
        Timber.w(error, "Bridge player error, fallback to normal switch")
        abortBridge()
        fallbackSeek(targetIndex)
      }
    })

    bridgeHandler.postDelayed({
      if (!ready) {
        Timber.w("Bridge not ready within ${BRIDGE_TIMEOUT_MS}ms, fallback")
        abortBridge()
        fallbackSeek(targetIndex)
      }
    }, BRIDGE_TIMEOUT_MS)

    return true
  }

  private fun buildBridgePlayer(): ExoPlayer {
    val rendererMode = resolveRendererMode(decoderMode)
    // 桥接轨使用独立的回放增益与均衡器处理器，避免与主播放器共享可变状态；
    // 均衡器把主播放器当前的频段复制过来，两轨音色才一致，交叉时不会有音色突变。
    val bridgeEq = EqAudioProcessor().also {
      it.applyLevelsMb(EqProcessorHolder.processor.snapshotLevelsMb())
      it.setEnabled(EQHelper.enable)
    }
    val renderersFactory = ReplayGainRenderersFactory(
      context, rendererMode, ReplayGainAudioProcessor(), bridgeEq
    )
    return ExoPlayer.Builder(context, renderersFactory).build().apply {
      playWhenReady = false
      val attrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()
      setAudioAttributes(attrs, false)
      setWakeMode(C.WAKE_MODE_LOCAL)
    }
  }

  private fun beginBridgeRamp(bridge: ExoPlayer, targetIndex: Int, durationMs: Long) {
    val startAt = SystemClock.uptimeMillis()
    val dur = durationMs.coerceIn(200L, 3000L)
    val ramp = object : Runnable {
      override fun run() {
        if (bridge !== bridgePlayer) return
        val t = ((SystemClock.uptimeMillis() - startAt).toFloat() / dur).coerceIn(0f, 1f)
        val e = t * t * (3f - 2f * t)
        bridge.volume = e
        player.volume = 1f - e
        if (t < 1f) {
          bridgeHandler.postDelayed(this, BRIDGE_STEP_MS)
        } else {
          finishBridge(bridge, targetIndex)
        }
      }
    }
    bridgeRampRunnable = ramp
    bridgeHandler.postDelayed(ramp, BRIDGE_STEP_MS)
  }

  private fun finishBridge(bridge: ExoPlayer, targetIndex: Int) {
    bridgeRampRunnable?.let { bridgeHandler.removeCallbacks(it) }
    bridgeRampRunnable = null

    // 主轨静音就位，桥接轨继续出声；等主轨真的能出声了再撤桥接轨。
    // 原来是「先 release 桥接轨 → 主轨 seek → 起播」，seek 加解码这段时间完全静音，
    // 听感上就是交叉淡化结束时"卡一下"。
    val startPos = bridge.currentPosition.coerceAtLeast(0L)
    player.volume = 0f
    player.seekToDefaultPosition(targetIndex)
    player.seekTo(targetIndex, startPos)
    player.play()

    var handedOver = false
    val handoverListener = object : Player.Listener {
      override fun onPlaybackStateChanged(state: Int) {
        if (handedOver || state != Player.STATE_READY) return
        handedOver = true
        player.removeListener(this)
        // 对齐到桥接轨此刻的位置：主轨准备期间桥接轨还在往前走，
        // 直接用它当前的位置接上，才不会重复或跳过一小段
        player.seekTo(targetIndex, bridge.currentPosition.coerceAtLeast(0L))
        player.volume = 1f
        // 先让两轨重叠一小段，等主轨真出声后再撤桥接轨
        bridgeHandler.postDelayed({
          if (bridge === bridgePlayer) abortBridge()
        }, HANDOVER_OVERLAP_MS)
        callback?.onCrossfadeFinished()
      }
    }
    player.addListener(handoverListener)

    // 主轨迟迟不就绪（解码异常/慢设备）就放弃等待，别让两首歌一直叠着放
    bridgeHandler.postDelayed({
      if (!handedOver) {
        handedOver = true
        player.removeListener(handoverListener)
        player.volume = 1f
        abortBridge()
        callback?.onCrossfadeFinished()
      }
    }, HANDOVER_TIMEOUT_MS)
  }

  private fun fallbackSeek(targetIndex: Int) {
    player.seekToDefaultPosition(targetIndex)
    ensurePrepared()
    player.play()
    player.volume = 1f
  }

  private fun abortBridge() {
    bridgeRampRunnable?.let { bridgeHandler.removeCallbacks(it) }
    bridgeRampRunnable = null
    bridgePlayer?.release()
    bridgePlayer = null
  }

  // 根据播放模式获取下一首索引
  private fun getNextSongIndex(): Int {
    val timeline = player.currentTimeline
    if (timeline.isEmpty) return C.INDEX_UNSET

    return timeline.getNextWindowIndex(
      player.currentMediaItemIndex,
      player.repeatMode,
      player.shuffleModeEnabled
    )
  }

  override fun restart() {
    checkMainThread()
    val index = player.currentMediaItemIndex
    val position = player.currentPosition.coerceAtLeast(0L)
    Timber.w("restart playback at index=$index position=$position")
    // stop 会把音频输出整条拆掉重建，这是唯一能救活"音频时钟卡住"的办法
    player.stop()
    if (index != C.INDEX_UNSET) {
      player.seekTo(index, position)
    }
    player.prepare()
    player.play()
  }

  override fun start() {
    // 焦点请求失败也照常播放：快速连续切歌时系统偶尔会误返回失败，
    // 直接 return 会让播放器停在原地——界面显示"正在播放"、时间不走、也没声音。
    if (!audioFocusManager.requestFocus()) {
      Timber.w("requestAudioFocus failed, play anyway")
    }
    ensurePrepared()
    player.play()
  }

  override fun pause() {
    player.pause()
  }

  override fun release() {
    abortBridge()
    player.release()
    isPrepared = false
    callback = null
  }

  override val duration: Long
    get() {
      val d = player.duration
      return if (d == C.TIME_UNSET) 0 else d
    }

  override val position: Long
    get() {
      val p = player.currentPosition
      return p.coerceIn(0, duration)
    }

  override val bufferedPosition: Long
    get() {
      val b = player.bufferedPosition
      return b.coerceIn(0, duration)
    }

  override fun seek(pos: Long) {
    player.seekTo(pos)
  }

  override fun setVolume(volume: Float) {
    player.volume = volume
  }

  override fun applyReplayGain() {
    replayGainController.applyFor(currentSong)
  }

  fun attach(cb: PlayerCallback) {
    this.callback = cb
  }

  companion object {
    private const val TAG = "ExoPlayback"
    private const val MIN_REMAIN_MS = 3000L
    private const val BRIDGE_TIMEOUT_MS = 1500L
    private const val BRIDGE_STEP_MS = 16L

    /** 交叉结束交接时两轨重叠的时长，避免主轨起播瞬间的空洞 */
    private const val HANDOVER_OVERLAP_MS = 160L

    /** 等待主轨就绪的上限，超时就不再等，直接收掉桥接轨 */
    private const val HANDOVER_TIMEOUT_MS = 1200L

    private fun resolveRendererMode(decoderMode: Int): Int {
      if (decoderMode != DECODER_MODE_FFMPEG) {
        return DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
      }
      return if (FfmpegLibrary.isAvailable()) {
        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
      } else {
        Timber.w("FFmpeg decoder is unavailable, fallback to default decoder")
        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
      }
    }
  }
}

@OptIn(UnstableApi::class)
private class ReplayGainRenderersFactory(
  context: Context,
  rendererMode: Int,
  private val replayGainProcessor: ReplayGainAudioProcessor,
  private val eqProcessor: EqAudioProcessor? = null,
) : DefaultRenderersFactory(context) {

  init {
    setExtensionRendererMode(rendererMode)
  }

  override fun buildAudioSink(
    context: Context,
    enableFloatOutput: Boolean,
    enableAudioTrackPlaybackParams: Boolean
  ): AudioSink {
    val processors = if (eqProcessor != null) {
      arrayOf(replayGainProcessor, eqProcessor)
    } else {
      arrayOf(replayGainProcessor)
    }
    val builder = DefaultAudioSink.Builder(context)
      .setEnableFloatOutput(enableFloatOutput)
      .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
      .setAudioProcessors(processors)
      // 加大 AudioTrack 自身的 PCM 缓冲（默认只有几十毫秒）：
      // 后台播放时打开相机等重负载应用会短时间抢走 CPU，
      // 播放线程来不及填充时，缓冲余量足够就不会出现"卡一下/断一下"。
      .setAudioTrackBufferSizeProvider(
        DefaultAudioTrackBufferSizeProvider.Builder()
          .setMinPcmBufferDurationUs(300_000)
          .setPcmBufferMultiplicationFactor(4)
          .build()
      )
    // 关掉音频 offload：offload 会把压缩数据直接送硬件，处理器链被绕过甚至触发运行期检查失败，
    // 这是"硬解播放报 ERROR_CODE_FAILED_RUNTIME_CHECK、切 FFmpeg 就正常"的直接原因。
    builder.setAudioOffloadSupportProvider { _, _ -> AudioOffloadSupport.DEFAULT_UNSUPPORTED }
    return builder.build()
  }
}

@OptIn(UnstableApi::class)
private object MediaCache {

  @Volatile
  private var cache: SimpleCache? = null

  fun get(context: Context): SimpleCache {
    return cache ?: synchronized(this) {
      cache ?: buildCache(context).also { cache = it }
    }
  }

  private fun buildCache(context: Context): SimpleCache {
    val appContext = context.applicationContext
    val base = appContext.externalCacheDir ?: appContext.cacheDir
    val dir = File(base, "media3-cache")
    val availableBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val sm = appContext.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
      try {
        sm?.getAllocatableBytes(StorageManager.UUID_DEFAULT) ?: dir.usableSpace
      } catch (e: Exception) {
        dir.usableSpace
      }
    } else {
      dir.usableSpace
    }
    val size = (availableBytes / 10).coerceIn(128L * MB, 1024L * MB)
    Timber.tag("ExoPlayback").v("cacheSize: $size")
    return SimpleCache(
      dir,
      LeastRecentlyUsedCacheEvictor(size),
      StandaloneDatabaseProvider(appContext),
      null,
      false,
      false
    )
  }
}
