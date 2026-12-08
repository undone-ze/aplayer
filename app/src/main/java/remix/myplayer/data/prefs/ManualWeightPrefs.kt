package remix.myplayer.data.prefs

import android.content.Context

/**
 * 手动加权随机的歌曲权重。
 *
 * 与自动加权完全分开存：自动加权算的是历史播放次数，这里的值是用户自己按歌曲设的，
 * 只被 MODE_WEIGHTED_MANUAL 读取，不会影响真随机（MODE_SHUFFLE）和自动加权。
 *
 * 存储格式：SharedPreferences 里一条字符串 "id:w;id:w"，id 为歌曲 id，w 为 0~8 的整数档位。
 */
object ManualWeightPrefs {

  const val PREF_NAME = "manual_weighted_shuffle"
  const val KEY = "song_weights"

  /** 未单独设置过的歌曲使用这个权重 */
  const val DEFAULT_WEIGHT = 1

  /** 可选的权重档位（0 = 排到最后，基本等于不参与） */
  val LEVELS = intArrayOf(0, 1, 2, 3, 5, 8)

  fun get(context: Context, songId: Long): Int {
    return all(context)[songId] ?: DEFAULT_WEIGHT
  }

  fun set(context: Context, songId: Long, weight: Int) {
    val map = all(context).toMutableMap()
    if (weight == DEFAULT_WEIGHT) {
      map.remove(songId)
    } else {
      map[songId] = weight.coerceIn(0, 8)
    }
    save(context, map)
  }

  /** 批量设置：一次写盘，避免逐首触发 SharedPreferences 提交 */
  fun setMany(context: Context, songIds: Collection<Long>, weight: Int) {
    if (songIds.isEmpty()) return
    val map = all(context).toMutableMap()
    val value = weight.coerceIn(0, 8)
    songIds.forEach { id ->
      if (value == DEFAULT_WEIGHT) map.remove(id) else map[id] = value
    }
    save(context, map)
  }

  fun all(context: Context): Map<Long, Int> {
    val raw = sp(context).getString(KEY, null) ?: return emptyMap()
    if (raw.isEmpty()) return emptyMap()
    val result = HashMap<Long, Int>()
    raw.split(';').forEach { entry ->
      if (entry.isEmpty()) return@forEach
      val sep = entry.indexOf(':')
      if (sep <= 0) return@forEach
      val id = entry.substring(0, sep).toLongOrNull() ?: return@forEach
      val weight = entry.substring(sep + 1).toIntOrNull() ?: return@forEach
      result[id] = weight
    }
    return result
  }

  private fun save(context: Context, map: Map<Long, Int>) {
    val value = map.entries.joinToString(";") { "${it.key}:${it.value}" }
    sp(context).edit().putString(KEY, value).apply()
  }

  private fun sp(context: Context) =
    context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

  /** 供需要监听权重变化的组件（如 MusicService）注册监听 */
  fun prefs(context: Context): android.content.SharedPreferences = sp(context)
}
