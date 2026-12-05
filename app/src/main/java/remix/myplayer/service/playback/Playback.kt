package remix.myplayer.service.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import remix.myplayer.data.model.audio.Song

interface Playback {

  /** 播放速度 */
  var speed: Float

  /** 是否正在播放 */
  val isPlaying: Boolean

  /** 是否播放结束 */
  val isEnded: Boolean

  /** 当前播放的歌曲 */
  val currentSong: Song?

  /** 当前播放索引 */
  val currentIndex: Int

  /** 播放列表大小 */
  val itemCount: Int

  /** 下一首歌曲 */
  val nextSong: Song?

  /** 是否准备完成 */
  val isPrepared: Boolean

  /** 是否正在交叉淡化（第二轨桥接中） */
  val isCrossfading: Boolean

  /** AudioSessionId */
  val audioSessionId: Int

  /** 设置播放列表 */
  fun setPlaylist(songs: List<Song>, index: Int = 0, offset: Long = 0)

  /** 添加歌曲 (index = -1 表示添加到末尾) */
  fun addSongs(songs: List<Song>, index: Int = -1)

  /** 添加到下一首播放*/
  fun addToNextSong(nextSong: Song): Boolean

  /** 移除指定位置的歌曲 */
  fun removeSong(index: Int)

  /** 替换歌曲 */
  fun replaceSong(song: Song)

  /** 当前播放列表（按索引顺序） */
  fun playlistSongs(): List<Song>

  /** 设置播放模式 */
  fun setMode(mode: Int, listLoop: Boolean)

  /**
   * 应用加权随机顺序（仅 MODE_WEIGHTED 使用）。
   * weights 的长度必须与播放列表长度一致，否则忽略。
   */
  fun setWeightedOrder(weights: FloatArray)

  /** 切换下一首 */
  fun skipToNext()

  /** 切换上一首 */
  fun skipToPrevious()

  /** 跳至指定位置 */
  fun skipTo(index: Int)

  /**
   * 交叉淡化切歌：拉起独立第二轨加载目标曲目，与当前曲目短暂重叠渐变。
   * @param next true 下一首，false 上一首
   * @param durationMs 重叠渐变时长
   * @return true 已进入交叉淡化流程；false 表示条件不满足，调用方应回退普通切换
   */
  fun crossfadeSkip(next: Boolean, durationMs: Long): Boolean

  /** 获取当前播放列表 */
  fun getPlaylist(): List<Song>

  /** 开始播放 */
  fun start()

  /**
   * 原地重启播放管线：保留当前曲目与进度，重新走一遍 stop → prepare → play。
   * 用于音频输出卡死（在播、进度不动、没声音）时强行重建 AudioTrack。
   */
  fun restart()

  /** 暂停 */
  fun pause()

  /** 释放资源 */
  fun release()

  /** 歌曲总时长 */
  val duration: Long

  /** 当前播放进度 */
  val position: Long

  /** 缓冲进度 */
  val bufferedPosition: Long

  /** 拖动进度 */
  fun seek(pos: Long)

  /** 设置音量 */
  fun setVolume(volume: Float)

  /** 回放增益设置变化时重新应用当前曲目增益 */
  fun applyReplayGain()

  interface PlayerCallback {

    fun onIsPlayingChanged(isPlaying: Boolean)
    fun onAudioSessionIdChanged(audioSessionId: Int)
    fun onPrepare()
    fun onEnded()
    fun onError(error: PlaybackException)
    fun onItemTransition(mediaItem: MediaItem?, reason: Int)
    fun onPositionChange()

    /** 双轨交叉淡化结束、主播放器已对齐新曲 */
    fun onCrossfadeFinished()
  }
}
