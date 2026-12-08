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

  /**
   * 注意不能在这里绕圈：Media3 的 [androidx.media3.common.Timeline.getNextWindowIndex]
   * 就是靠这里的 [C.INDEX_UNSET] 判断"本轮放完了"，再由 repeatMode 决定是回第一首还是停。
   * 之前这里做 (pos + 1) % size 的取模，等于永远有下一首：
   * 关闭列表循环也停不下来，界面上的"下一首"也永远是错的。
   */
  override fun getNextIndex(index: Int): Int {
    val pos = reverse.getOrNull(index) ?: return C.INDEX_UNSET
    return if (pos + 1 < order.size) order[pos + 1] else C.INDEX_UNSET
  }

  override fun getPreviousIndex(index: Int): Int {
    val pos = reverse.getOrNull(index) ?: return C.INDEX_UNSET
    return if (pos > 0) order[pos - 1] else C.INDEX_UNSET
  }

  override fun getLastIndex(): Int = if (order.isEmpty()) C.INDEX_UNSET else order.last()

  override fun getFirstIndex(): Int = if (order.isEmpty()) C.INDEX_UNSET else order.first()

  /**
   * 播放列表增删时 Media3 会克隆顺序。这里必须把每首歌原来的权重带过去，
   * 否则克隆出来的顺序全变成等权，用户手动设的档位就悄悄失效了。
   */
  override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
    val newWeights = FloatArray(order.size + insertionCount) { defaultWeight() }
    for (oldIndex in 0 until order.size) {
      val newIndex = if (oldIndex >= insertionIndex) oldIndex + insertionCount else oldIndex
      newWeights[newIndex] = weights[oldIndex]
    }
    return WeightedShuffleOrder(newWeights, random)
  }

  override fun cloneAndRemove(indexFrom: Int, indexTo: Int): ShuffleOrder {
    val size = order.size
    val from = indexFrom.coerceIn(0, size)
    val to = indexTo.coerceIn(from - 1, size - 1)
    val removable = if (to >= from) to - from + 1 else 0
    val newWeights = FloatArray(size - removable)
    var write = 0
    for (oldIndex in 0 until size) {
      if (oldIndex in from..to) continue
      newWeights[write++] = weights[oldIndex]
    }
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
