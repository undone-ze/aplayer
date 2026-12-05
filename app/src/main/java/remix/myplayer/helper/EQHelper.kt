package remix.myplayer.helper

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.widget.Toast
import dagger.hilt.android.EntryPointAccessors
import remix.myplayer.App
import remix.myplayer.R
import remix.myplayer.data.prefs.SettingPrefsEntryPoint
import remix.myplayer.data.prefs.delegate
import remix.myplayer.service.MusicServiceRemote
import remix.myplayer.service.playback.EqAudioProcessor
import remix.myplayer.service.playback.EqProcessorHolder
import timber.log.Timber
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * created by Remix on 2019-05-06
 *
 * 均衡器 / 低音增强的状态与持久化。
 *
 * 2.1.10 起均衡器改为软件 DSP（EqAudioProcessor，挂在 ExoPlayer 的 AudioProcessor 链上）：
 * 原先用系统 AudioEffect.Equalizer，在部分机型（厂商 HAL、效果控制权被系统面板抢占、
 * 省电策略）会出现 setBandLevel 不报错但实际没有效果，且 audioSession 重建后容易失效。
 * 软件 DSP 只处理 PCM 数据，与音频会话/设备无关，拖动滑条必定能听到变化。
 *
 * 低音增强仍走系统 BassBoost（设备支持时可用）。
 */
object EQHelper {
  private val settingPrefs = EntryPointAccessors.fromApplication(
    App.context,
    SettingPrefsEntryPoint::class.java
  ).settingPrefs()

  /** 主播放器使用的均衡器处理器，与 ExoPlayback 共用同一实例 */
  val processor: EqAudioProcessor = EqProcessorHolder.processor

  private var bassBoost: BassBoost? = null
  private var boundSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE

  private val bandLevels = ArrayList<Short>()

  /** 固定 5 段，量纲与系统 Equalizer 的 bandLevel 相同（毫贝，±1500 对应 ±15dB） */
  var bandNumber: Short = EqAudioProcessor.BAND_COUNT.toShort()
    private set
  var minLevel: Short = EqAudioProcessor.MIN_LEVEL.toShort()
    private set
  var maxLevel: Short = EqAudioProcessor.MAX_LEVEL.toShort()
    private set

  var enable = false

  /** 硬件是否支持低音增强（与开关状态无关，供界面判断滑条是否可交互） */
  var bassBoostSupported = false
    private set

  var builtEqualizerInit = false
    private set

  val isBassBoostEnabled: Boolean
    get() = enable && bassBoostSupported && bassBoost?.strengthSupported == true

  // ------------------------ 预设 ------------------------

  /**
   * @param points 控制点，频率(Hz) -> 增益(dB)，中间频段按对数频率插值
   */
  data class EqPreset(
    val id: String,
    val nameRes: Int,
    val points: List<Pair<Int, Float>>
  )

  val presets: List<EqPreset> = listOf(
    EqPreset(
      "flat", R.string.eq_preset_flat,
      listOf(60 to 0f, 230 to 0f, 910 to 0f, 3600 to 0f, 14000 to 0f)
    ),
    EqPreset(
      "pop", R.string.eq_preset_pop,
      listOf(60 to 2f, 230 to 1f, 910 to 2f, 3600 to 3f, 14000 to 1f)
    ),
    EqPreset(
      "rock", R.string.eq_preset_rock,
      listOf(60 to 4f, 230 to 2f, 910 to -1f, 3600 to 2f, 14000 to 3f)
    ),
    EqPreset(
      "classical", R.string.eq_preset_classical,
      listOf(60 to 0f, 230 to 0f, 910 to 2f, 3600 to 1f, 14000 to -1f)
    ),
    EqPreset(
      "vocal", R.string.eq_preset_vocal,
      listOf(60 to -2f, 230 to 3f, 910 to 4f, 3600 to 2f, 14000 to -1f)
    ),
    EqPreset(
      "bass", R.string.eq_preset_bass,
      listOf(60 to 6f, 230 to 4f, 910 to 0f, 3600 to -1f, 14000 to -2f)
    ),
    EqPreset(
      "electronic", R.string.eq_preset_electronic,
      listOf(60 to 3f, 230 to 1f, 910 to 0f, 3600 to 2f, 14000 to 4f)
    )
  )

  private var activePresetId by settingPrefs.sp.delegate("eq_preset", "flat")

  /** 当前生效的预设 id，手动拖过滑条后为 custom */
  val activePreset: String
    get() = activePresetId

  fun presetById(id: String): EqPreset? = presets.firstOrNull { it.id == id }

  /** 用户手动调整频段后，标记为自定义 */
  fun markCustomPreset() {
    activePresetId = "custom"
  }

  /** 应用预设：按设备实际频段的中心频率插值算增益，写入并持久化 */
  fun applyPreset(preset: EqPreset) {
    loadBandLevelsIfNeeded()
    for (band in 0 until bandNumber.toInt()) {
      val centerHz = getCenterFreq(band).let { mHz ->
        if (mHz > 0) mHz / 1000f
        else EqAudioProcessor.CENTER_FREQS.getOrElse(band) { 1000 }.toFloat()
      }
      val gainDb = interpolateGain(preset.points, centerHz)
      val level = (gainDb * 100).roundToInt().coerceIn(minLevel.toInt(), maxLevel.toInt())
      setBandLevel(band, level)
    }
    activePresetId = preset.id
    Timber.v("applyPreset: ${preset.id}")
  }

  private fun interpolateGain(points: List<Pair<Int, Float>>, freqHz: Float): Float {
    if (points.isEmpty()) {
      return 0f
    }
    val sorted = points.sortedBy { it.first }
    if (freqHz <= sorted.first().first) {
      return sorted.first().second
    }
    if (freqHz >= sorted.last().first) {
      return sorted.last().second
    }
    for (i in 0 until sorted.size - 1) {
      val (f1, g1) = sorted[i]
      val (f2, g2) = sorted[i + 1]
      if (freqHz >= f1 && freqHz <= f2) {
        val t = (log10(freqHz) - log10(f1.toFloat())) / (log10(f2.toFloat()) - log10(f1.toFloat()))
        return g1 + (g2 - g1) * t
      }
    }
    return 0f
  }

  private var currentAudioSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE

  var bassBoostStrength: Int
    get() = settingPrefs.bassBoostStrength
    set(strength) {
      settingPrefs.bassBoostStrength = strength
      val bb = bassBoost ?: return
      tryRun({
        if (isBassBoostEnabled) {
          bb.setStrength(strength.toShort())
        }
      }, {
        releaseBassBoost()
      })
    }

  /**
   * 进入均衡器页面前的准备：保证频段值已载入处理器，并把启用状态同步过去。
   * 软件 DSP 不依赖系统均衡器是否存在，也不会因为设备没有 AudioEffect 而失败。
   */
  fun init(context: Context, sessionId: Int, force: Boolean = false): Boolean {
    enable = settingPrefs.enableEq
    loadBandLevelsIfNeeded()
    syncToProcessor()
    if (isValidAudioSessionId(sessionId)) {
      currentAudioSessionId = sessionId
      bindBassBoost(sessionId)
    }
    builtEqualizerInit = true
    return true
  }

  private var levelsLoaded = false

  private fun loadBandLevelsIfNeeded() {
    if (levelsLoaded && bandLevels.size == bandNumber.toInt()) return
    loadBandLevels()
    levelsLoaded = true
  }

  /** 把保存的频段与开关状态下发到处理器 */
  private fun syncToProcessor() {
    processor.setEnabled(enable)
    for (i in 0 until bandNumber.toInt()) {
      val level = if (i < bandLevels.size) bandLevels[i].toInt() else 0
      processor.setBandLevel(i, level)
    }
  }

  private fun bindBassBoost(sessionId: Int) {
    if (!isValidAudioSessionId(sessionId)) return
    if (bassBoost != null && boundSessionId == sessionId) return
    releaseBassBoost()
    tryRun({
      val bb = BassBoost(0, sessionId)
      bassBoost = bb
      bassBoostSupported = bb.strengthSupported
      bb.enabled = enable && bassBoostSupported
      if (bb.enabled) {
        bb.setStrength(bassBoostStrength.toShort())
      }
      boundSessionId = sessionId
    }, {
      releaseBassBoost()
      bassBoostSupported = false
    })
  }

  fun open(context: Context, audioSessionId: Int) {
    enable = settingPrefs.enableEq
    loadBandLevelsIfNeeded()
    syncToProcessor()
    bindBassBoost(audioSessionId)
  }

  fun close(context: Context, audioSessionId: Int) {
    // 软件均衡器与音频会话无关，无需释放；这里只解绑低音增强
    tryRun({
      releaseBassBoost()
    }, {

    })
    boundSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
  }

  fun updateAudioSession(context: Context, audioSessionId: Int) {
    if (!isValidAudioSessionId(audioSessionId)) {
      return
    }
    currentAudioSessionId = audioSessionId
    enable = settingPrefs.enableEq
    loadBandLevelsIfNeeded()
    syncToProcessor()
    bindBassBoost(audioSessionId)
  }

  fun releaseCurrentAudioSession(context: Context) {
    close(context, currentAudioSessionId)
    currentAudioSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
  }

  fun getCenterFreq(band: Int): Int {
    val hz = EqAudioProcessor.CENTER_FREQS.getOrElse(band) { 0 }
    return hz * 1000
  }

  fun getBandLevel(band: Int): Short {
    loadBandLevelsIfNeeded()
    return if (band in bandLevels.indices) bandLevels[band] else 0
  }

  fun setBandLevel(band: Int, level: Int) {
    if (band !in 0 until bandNumber.toInt()) {
      return
    }
    loadBandLevelsIfNeeded()
    if (band in bandLevels.indices) {
      bandLevels[band] = level.toShort()
    }
    // 持久化
    var stored by settingPrefs.sp.delegate("band${band}", 0)
    stored = level

    // 直接下发软件 DSP，无论开关状态都记录；开关关闭时处理器整体旁通
    processor.setBandLevel(band, level)
    processor.setEnabled(enable)
  }

  fun updateEnable(enable: Boolean) {
    this.enable = enable
    settingPrefs.enableEq = enable
    loadBandLevelsIfNeeded()
    syncToProcessor()

    tryRun({
      val bb = bassBoost
      if (bb != null) {
        bb.enabled = enable && bassBoostSupported && bb.strengthSupported
        bb.setStrength(if (bb.enabled) bassBoostStrength.toShort() else 0)
      }
    }, {
      releaseBassBoost()
    })
  }

  fun reset() {
    applyPreset(presets.first())
    bassBoostStrength = 0
  }

  /** 让界面在开关变化后重新判断低音增强是否可用 */
  fun refreshBassBoostState() {
    bassBoostSupported = bassBoost?.strengthSupported == true
  }

  private fun loadBandLevels() {
    bandLevels.clear()
    for (i in 0 until bandNumber) {
      var bandLevel by settingPrefs.sp.delegate("band$i", 0)
      bandLevels.add(bandLevel.coerceIn(minLevel.toInt(), maxLevel.toInt()).toShort())
    }
  }

  private fun releaseBassBoost() {
    bassBoost?.release()
    bassBoost = null
    bassBoostSupported = false
  }

  /**
   * 启动均衡器：直接进入应用内页面（软件 DSP，不再依赖系统音频效果面板）
   */
  @JvmStatic
  fun startEqualizer(activity: Activity, navigateToEq: () -> Unit) {
    val sessionId = MusicServiceRemote.getAudioSessionId() ?: 0
    if (!isValidAudioSessionId(sessionId)) {
      Toast.makeText(
        activity,
        activity.resources.getString(R.string.no_audio_ID),
        Toast.LENGTH_LONG
      ).show()
      return
    }
    navigateToEq()
  }

  private fun isValidAudioSessionId(sessionId: Int): Boolean {
    return sessionId != AudioEffect.ERROR_BAD_VALUE &&
      sessionId != AudioManager.AUDIO_SESSION_ID_GENERATE
  }

  private fun tryRun(block: () -> Unit, error: () -> Unit) {
    try {
      block()
    } catch (e: Exception) {
      Timber.w(e)
      error()
    }
  }

  const val REQUEST_EQ = 0
}
