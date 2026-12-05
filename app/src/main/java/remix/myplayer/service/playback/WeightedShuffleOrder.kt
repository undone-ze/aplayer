package remix.myplayer.service.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.source.ShuffleOrder
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

/**
 * 加权随机播放顺序。
 *
 * 与 Media3 自带的 [ShuffleOrder.DefaultShuffleOrder]（真随机）完全独立：
 * 这里用「加权无放回抽样」生成一遍顺序，权重越大的歌曲越可能排在前面，
 * 整轮走完不会重复，但每首歌的出现概率并不相同。
 *
 * 抽样算法：Efraimidis-Spirakis，为每首歌取 key = u^(1/w)（u ~ U(0,1]），
 * 按 key 从大到小排序，即可得到按权重比例的随机顺序。
 */
class WeightedShuffleOrder(
  private val weights: FloatArray,
  private val random: Random = Random.Default
) : ShuffleOrder {

  private val order: IntArray
  private val reverse: IntArray

  init {
    val size = weights.size
    order = IntArray(size)
    reverse = IntArray(size) { C.INDEX_UNSET }

    val keys = DoubleArray(size)
    for (i in 0 until size) {
      val w = weights[i].takeIf { it.isFinite() && it > 0f } ?: MIN_WEIGHT
      keys[i] = random.nextDouble(1e-9, 1.0).pow(1.0 / w)
    }

    val sorted = (0 until size).sortedByDescending { keys[it] }
    for (pos in sorted.indices) {
      order[pos] = sorted[pos]
      reverse[sorted[pos]] = pos
    }
  }

  override fun getLength(): Int = order.size

  override fun getNextIndex(index: Int): Int {
    if (order.isEmpty()) return C.INDEX_UNSET
    val pos = reverse.getOrNull(index) ?: return C.INDEX_UNSET
    return order[(pos + 1) % order.size]
  }

  override fun getPreviousIndex(index: Int): Int {
    if (order.isEmpty()) return C.INDEX_UNSET
    val pos = reverse.getOrNull(index) ?: return C.INDEX_UNSET
    return order[(pos - 1 + order.size) % order.size]
  }

  override fun getLastIndex(): Int = if (order.isEmpty()) C.INDEX_UNSET else order.last()

  override fun getFirstIndex(): Int = if (order.isEmpty()) C.INDEX_UNSET else order.first()

  override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
    // 播放列表长度变化时直接按新长度重新加权抽样即可，
    // 旧顺序的局部性不重要，保持实现简单可靠。
    val newWeights = FloatArray(order.size + insertionCount) { defaultWeight() }
    return WeightedShuffleOrder(newWeights, random)
  }

  override fun cloneAndRemove(indexFrom: Int, indexTo: Int): ShuffleOrder {
    val removed = (indexTo - indexFrom + 1).coerceAtLeast(0)
    val newWeights = FloatArray((order.size - removed).coerceAtLeast(0)) { defaultWeight() }
    return WeightedShuffleOrder(newWeights, random)
  }

  override fun cloneAndClear(): ShuffleOrder = WeightedShuffleOrder(FloatArray(0), random)

  private fun defaultWeight(): Float = 1f

  companion object {
    private const val MIN_WEIGHT = 0.01f

    /**
     * 把播放次数换算成权重：次数越多权重越大，但用对数压缩，避免个别歌彻底霸榜。
     * playCount = 0 → 1.0；10 次 ≈ 3.4；100 次 ≈ 5.6
     */
    fun weightOf(playCount: Int): Float =
      (1.0 + ln((playCount.coerceAtLeast(0) + 1).toDouble())).toFloat()
  }
}
