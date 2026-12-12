package remix.myplayer.service.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import java.nio.ByteBuffer

/**
 * 软件多段均衡器，挂在 ExoPlayer 的 AudioProcessor 链上。
 *
 * 不用系统 AudioEffect(Equalizer) 的原因：很多机型（厂商 HAL、省电/音频抢占、effect 控制权被系统面板占用）
 * 会出现 setBandLevel 返回值正常但实际没有效果；软件 DSP 只依赖 PCM 数据，任何设备都能听到变化。
 *
 * 兼容性约束（2.1.11 起的硬性要求，改动前务必注意）：
 * 1. 严格 1:1 字节映射：消费多少字节就必须产出多少字节。少写一个字节，Media3 的
 *    AudioProcessingPipeline 会抛 IllegalStateException，表现为 ERROR_CODE_FAILED_RUNTIME_CHECK。
 * 2. onConfigure 绝不能抛异常。硬解（MediaCodec）输出 ENCODING_PCM_24BIT / 32BIT / FLOAT，
 *    软解（FFmpeg）输出 16bit；早期版本对非 16bit/float 直接抛 UnhandledAudioFormatException，
 *    结果就是"硬解放不了、切 FFmpeg 才能播"。
 * 3. 遇到任何不认识的格式一律返回 AudioFormat.NOT_SET（处理器不激活），让 Media3 安全跳过。
 */
@OptIn(UnstableApi::class)
class EqAudioProcessor : BaseAudioProcessor() {

  companion object {
    val CENTER_FREQS = intArrayOf(60, 230, 910, 3600, 14000)
    val BAND_COUNT = CENTER_FREQS.size
    const val MIN_LEVEL = -1500
    const val MAX_LEVEL = 1500

    private const val Q = 0.85
    private const val MAX_CHANNELS = 8
    private const val STEP_PER_BUFFER = 0.28f
  }

  @Volatile
  private var enabled = true

  /** 目标增益，单位 dB */
  private val targetDb = FloatArray(BAND_COUNT) { 0f }

  /** 当前实际使用的增益，单位 dB（逐块逼近 targetDb） */
  private val appliedDb = FloatArray(BAND_COUNT) { 0f }

  private var sampleRate = 44100
  private var channelCount = 2
  private var bytesPerSample = 2
  private var encoding = C.ENCODING_PCM_16BIT

  // b0,b1,b2,a1,a2
  private val coef = Array(BAND_COUNT) { FloatArray(5) }
  private val z1 = Array(BAND_COUNT) { FloatArray(MAX_CHANNELS) }
  private val z2 = Array(BAND_COUNT) { FloatArray(MAX_CHANNELS) }

  /** 设置某一段增益（单位：毫贝，与系统 Equalizer 的 bandLevel 同量纲） */
  fun setBandLevel(band: Int, levelMb: Int) {
    if (band !in 0 until BAND_COUNT) return
    targetDb[band] = levelMb.coerceIn(MIN_LEVEL, MAX_LEVEL) / 100f
  }

  fun setEnabled(value: Boolean) {
    enabled = value
  }

  fun resetBands() {
    for (i in 0 until BAND_COUNT) targetDb[i] = 0f
  }

  fun currentLevelMb(band: Int): Int {
    return if (band in 0 until BAND_COUNT) (targetDb[band] * 100f).toInt() else 0
  }

  /** 供界面层判断是否有实际增益（全平的 Biquad 等价于直通） */
  fun hasAnyGain(): Boolean = targetDb.any { it != 0f }

  /** 导出各段增益（毫贝），供桥接轨复制主播放器的设置 */
  fun snapshotLevelsMb(): IntArray = IntArray(BAND_COUNT) { (targetDb[it] * 100f).toInt() }

  /** 一次性写入全部频段增益（毫贝），用于桥接轨初始化 */
  fun applyLevelsMb(levels: IntArray) {
    for (i in 0 until BAND_COUNT) {
      targetDb[i] = (levels.getOrElse(i) { 0 }.coerceIn(MIN_LEVEL, MAX_LEVEL)) / 100f
      appliedDb[i] = targetDb[i]
    }
  }

  override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
    return try {
      val bps = when (inputAudioFormat.encoding) {
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT -> 4
        C.ENCODING_PCM_FLOAT -> 4
        else -> return AudioFormat.NOT_SET
      }
      if (inputAudioFormat.channelCount <= 0 || inputAudioFormat.channelCount > MAX_CHANNELS) {
        return AudioFormat.NOT_SET
      }
      encoding = inputAudioFormat.encoding
      bytesPerSample = bps
      sampleRate = inputAudioFormat.sampleRate
      channelCount = inputAudioFormat.channelCount
      for (i in 0 until BAND_COUNT) {
        computeCoef(i, appliedDb[i])
        z1[i].fill(0f)
        z2[i].fill(0f)
      }
      inputAudioFormat
    } catch (t: Throwable) {
      AudioFormat.NOT_SET
    }
  }

  /** 该段中心频率在奈奎斯特频率以内才可处理（低采样率音源如 22.05k/24k 上的 14k 段无法实现） */
  private fun isBandActive(band: Int): Boolean =
    CENTER_FREQS[band].toDouble() < sampleRate * 0.45

  private fun computeCoef(band: Int, gainDb: Float) {
    val f0 = CENTER_FREQS[band].toDouble()
    // 中心频率超过 0.45*sampleRate 时，w0 会绕回/极点跑出单位圆，滤波器自激发，
    // 听到的就是啸叫、爆音、声音发飘；这类音源（低采样率）直接把该段置为直通。
    if (!isBandActive(band)) {
      val c = coef[band]
      c[0] = 1f
      c[1] = 0f
      c[2] = 0f
      c[3] = 0f
      c[4] = 0f
      return
    }
    val a = 10.0.pow(gainDb.toDouble() / 40.0)
    val w0 = 2.0 * PI * f0 / sampleRate.toDouble()
    val alpha = sin(w0) / (2.0 * Q)
    val cosW0 = cos(w0)
    val b0 = 1.0 + alpha * a
    val b1 = -2.0 * cosW0
    val b2 = 1.0 - alpha * a
    val a0 = 1.0 + alpha / a
    val a1 = -2.0 * cosW0
    val a2 = 1.0 - alpha / a
    val c = coef[band]
    c[0] = (b0 / a0).toFloat()
    c[1] = (b1 / a0).toFloat()
    c[2] = (b2 / a0).toFloat()
    c[3] = (a1 / a0).toFloat()
    c[4] = (a2 / a0).toFloat()
  }

  /** 前级衰减，抵消正向增益带来的削顶：不变增益时是 1.0 */
  private var preGain = 1f

  private fun updateCoefsIfNeeded() {
    for (i in 0 until BAND_COUNT) {
      val target = if (enabled) targetDb[i] else 0f
      val applied = appliedDb[i]
      if (applied == target) continue
      val next = applied + (target - applied) * STEP_PER_BUFFER
      appliedDb[i] = if (abs(target - next) < 0.01f) target else next
      computeCoef(i, appliedDb[i])
    }
    // 5 段级联的总增益叠加后很容易顶到满量程，硬钳位会产生明显的破音/失真，
    // 这里按最大正向增益做等量前级衰减，保证处理后的样本仍然落在 ±1 内。
    var maxPositiveDb = 0f
    for (i in 0 until BAND_COUNT) {
      if (isBandActive(i) && appliedDb[i] > maxPositiveDb) maxPositiveDb = appliedDb[i]
    }
    preGain = 10.0.pow((-maxPositiveDb / 20.0).toDouble()).toFloat()
  }

  private fun isFlat(): Boolean {
    for (i in 0 until BAND_COUNT) {
      if (appliedDb[i] != 0f) return false
    }
    return true
  }

  override fun queueInput(inputBuffer: ByteBuffer) {
    updateCoefsIfNeeded()
    val remaining = inputBuffer.remaining()
    val output = replaceOutputBuffer(remaining)
    if (remaining == 0) {
      output.flip()
      return
    }
    if (isFlat()) {
      output.put(inputBuffer)
      output.flip()
      return
    }

    val frameBytes = channelCount * bytesPerSample
    val ch = channelCount
    while (inputBuffer.remaining() >= frameBytes) {
      for (c in 0 until ch) {
        var sample = readSample(inputBuffer) * preGain
        for (b in 0 until BAND_COUNT) {
          if (!isBandActive(b)) continue
          val co = coef[b]
          val x = sample
          val y = co[0] * x + z1[b][c]
          z1[b][c] = co[1] * x - co[3] * y + z2[b][c]
          z2[b][c] = co[2] * x - co[4] * y
          // 不再每段硬钳位：只有最后写回时才限幅，避免级联削波造成失真
          sample = y
        }
        writeSample(output, sample)
      }
    }
    // 尾部不足一帧的残余字节原样透传，保证输出字节数与输入完全一致
    while (inputBuffer.hasRemaining()) {
      output.put(inputBuffer.get())
    }
    output.flip()
  }

  private fun readSample(buffer: ByteBuffer): Float {
    return when (encoding) {
      C.ENCODING_PCM_16BIT -> buffer.short / 32768f
      C.ENCODING_PCM_24BIT -> {
        val b0 = buffer.get().toInt() and 0xFF
        val b1 = buffer.get().toInt() and 0xFF
        val b2 = buffer.get().toInt()
        ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
      }

      C.ENCODING_PCM_32BIT -> buffer.int / 2147483648f
      else -> buffer.float
    }
  }

  private fun writeSample(buffer: ByteBuffer, value: Float) {
    val v = value.coerceIn(-1f, 1f)
    when (encoding) {
      C.ENCODING_PCM_16BIT -> buffer.putShort((v * 32767f).toInt().toShort())
      C.ENCODING_PCM_24BIT -> {
        val i = (v * 8388607f).toInt()
        buffer.put((i and 0xFF).toByte())
        buffer.put(((i shr 8) and 0xFF).toByte())
        buffer.put(((i shr 16) and 0xFF).toByte())
      }

      C.ENCODING_PCM_32BIT -> buffer.putInt((v * 2147483647f).toLong().toInt())
      else -> buffer.putFloat(v)
    }
  }

  override fun onReset() {
    for (i in 0 until BAND_COUNT) {
      z1[i].fill(0f)
      z2[i].fill(0f)
    }
  }
}

/** 主播放器共用的均衡器处理器实例（EQHelper 与 ExoPlayback 都从这里取，保证是同一个对象） */
@OptIn(UnstableApi::class)
object EqProcessorHolder {
  val processor = EqAudioProcessor()
}
