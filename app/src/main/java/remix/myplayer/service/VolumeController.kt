package remix.myplayer.service

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.FloatRange
import timber.log.Timber

/**
 * Created by Remix on 2018/3/13.
 *
 * 音量渐变控制：播放/暂停的淡入淡出，以及切歌时的淡出-淡入。
 *
 * 注意：这里刻意不使用 ValueAnimator —— 部分系统（省电模式、开发者选项里关闭动画时长缩放）
 * 会把 ValueAnimator 的时长缩放成 0，动画直接跳到终点，音量瞬间跳变，听感上就是"没有渐变"。
 * 改为自己按 STEP_MS 步进的线性插值，不受系统动画设置影响。
 */

class VolumeController(private val service: MusicService) {

  private val handler = Handler(Looper.getMainLooper())

  /** 当前音量（我们最后一次写入播放器的值） */
  private var lastVolume = 1f

  /** 正在跑的渐变步进任务 */
  private var ramp: Runnable? = null

  fun directTo(@FloatRange(from = 0.0, to = 1.0) volume: Float) {
    val v = volume.coerceIn(0f, 1f)
    cancelRamp()
    applyVolume(v)
  }

  /**
   * 淡入到最大音量
   */
  fun fadeIn(durationMs: Long = DURATION_IN_MS) {
    fadeTo(1f, durationMs, null)
  }

  /**
   * 淡出并暂停
   */
  fun fadeOut(durationMs: Long = DURATION_IN_MS) {
    fadeTo(0f, durationMs) { service.playback.pause() }
  }

  /**
   * 淡出到静音，结束后执行 [onEnd]（仅用于真正需要静音的场合）。
   * 切歌请用 [fadeOutBeforeSwitch]：归零会在两首歌之间留下一段"没声音"的空洞。
   */
  fun fadeOutBeforeSwitch(
    durationMs: Long = SWITCH_FADE_OUT_MS,
    onEnd: () -> Unit
  ) {
    // 只压到 SWITCH_FADE_FLOOR，不归零：旧曲收一点、新曲从这里接着起，
    // 全程没有 0 电平原点，听感是"往下推一把"而不是"断掉再重新出声"
    fadeTo(SWITCH_FADE_FLOOR, durationMs, onEnd)
  }

  /**
   * 立即静音后淡入，用于切歌时让新曲从 0 开始渐强
   */
  fun fadeInFromSilence(durationMs: Long = SWITCH_FADE_IN_MS) {
    directTo(0f)
    fadeIn(durationMs)
  }

  /**
   * 从当前音量继续渐强（不先归零）。
   * 曲末只渐弱到 [END_FADE_FLOOR] 时，切歌后用这个接上，静音感比"归零再爬"小很多。
   */
  fun fadeInFromCurrent(durationMs: Long = SWITCH_FADE_IN_MS) {
    fadeTo(1f, durationMs, null)
  }

  /**
   * 渐弱到指定电平（不归零），用于曲末收尾，避免切歌瞬间整段静音
   */
  fun fadeToLevel(target: Float, durationMs: Long, onEnd: (() -> Unit)? = null) {
    fadeTo(target, durationMs, onEnd)
  }

  /** 当前实际写入播放器的音量 */
  fun currentVolume(): Float = lastVolume

  /** 是否还有渐变在跑（用于兜底逻辑避免打断正常淡入） */
  fun isRamping(): Boolean = ramp != null

  private var keepFullRunnable: Runnable? = null

  /**
   * 在一段时间内强制保持满音量。
   *
   * 切歌后会有一堆异步回调（切曲过渡、进度推送、焦点、看门狗）先后写音量，
   * 只要其中任何一个把音量写成 0 或低值，且随后的渐变被取消，就会长期无声。
   * 这里在切歌后的 [durationMs] 内每隔一小段重新写一次 1.0，把这类竞态全部压平。
   */
  fun keepFullFor(durationMs: Long) {
    handler.post {
      keepFullRunnable?.let { handler.removeCallbacks(it) }
      val deadline = SystemClock.uptimeMillis() + durationMs
      val reassert = object : Runnable {
        override fun run() {
          cancelRamp()
          applyVolume(1f)
          if (SystemClock.uptimeMillis() < deadline) {
            handler.postDelayed(this, KEEP_FULL_STEP_MS)
          } else {
            keepFullRunnable = null
          }
        }
      }
      keepFullRunnable = reassert
      reassert.run()
    }
  }

  /**
   * 线性插值渐变。所有调用都会切到主线程执行，避免跨线程直接操作播放器。
   */
  private fun fadeTo(
    targetVolume: Float,
    durationMs: Long,
    onEnd: (() -> Unit)?
  ) {
    val target = targetVolume.coerceIn(0f, 1f)
    handler.post {
      cancelRamp()
      val startVolume = lastVolume
      val duration = durationMs.coerceAtLeast(1L)
      val startAt = SystemClock.uptimeMillis()
      Timber.v("fade: %f -> %f in %dms", startVolume, target, duration)

      val stepper = object : Runnable {
        override fun run() {
          val elapsed = SystemClock.uptimeMillis() - startAt
          val raw = (elapsed.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
          // smoothstep：两端慢、中间快，听感比线性更柔顺
          val fraction = raw * raw * (3f - 2f * raw)
          val volume = startVolume + (target - startVolume) * fraction
          applyVolume(volume)
          if (fraction < 1f) {
            handler.postDelayed(this, STEP_MS)
          } else {
            ramp = null
            applyVolume(target)
            onEnd?.invoke()
          }
        }
      }
      ramp = stepper
      // 先同步落到起点，再开始步进
      applyVolume(startVolume)
      handler.postDelayed(stepper, STEP_MS)
    }
  }

  private fun applyVolume(volume: Float) {
    val v = volume.coerceIn(0f, 1f)
    lastVolume = v
    service.playback.setVolume(v)
  }

  fun cancelRamp() {
    ramp?.let { handler.removeCallbacks(it) }
    ramp = null
  }

  /** 外部（交叉淡化桥接轨）直接写过播放器音量后，把内部记录同步到满音量，避免下次渐变起点错误 */
  fun markFullVolume() {
    cancelRamp()
    lastVolume = 1f
  }

  companion object {

    /** 步进间隔，约 60fps 的听感 */
    private const val STEP_MS = 16L

    private const val DURATION_IN_MS = 400L

    /** 切歌时旧曲渐弱时长：手动切歌要"立刻响应"，拖长了就是卡顿感 */
    const val SWITCH_FADE_OUT_MS = 180L

    /** 切歌后新曲淡入时长：这里计入"点完到听见"的延迟，必须短 */
    const val SWITCH_FADE_IN_MS = 220L

    /** 切歌时旧曲最低电平：不归零，避免两首歌之间出现静音空洞 */
    const val SWITCH_FADE_FLOOR = 0.45f

    /** 曲末渐弱的最低电平：留一半音量，切歌时不会出现整段静音 */
    const val END_FADE_FLOOR = 0.6f

    /** 曲末渐弱的最大时长：再长就成了"结尾越来越小声" */
    const val MAX_END_FADE_MS = 1200L

    /** 切歌后强制满音量的重写间隔 */
    private const val KEEP_FULL_STEP_MS = 150L

    /** 切歌后强制满音量的持续时间（覆盖过渡回调/焦点回调/看门狗） */
    const val KEEP_FULL_AFTER_SWITCH_MS = 1600L
  }
}
