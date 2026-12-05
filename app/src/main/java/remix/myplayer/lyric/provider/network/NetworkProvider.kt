package remix.myplayer.lyric.provider.network

import remix.myplayer.data.model.audio.Song
import remix.myplayer.lyric.LrcParser
import remix.myplayer.lyric.LyricLine
import remix.myplayer.lyric.provider.ILyricsProvider
import remix.myplayer.lyric.provider.ILyricsProvider.Companion.CANDIDATE_KEY_NUMBER
import remix.myplayer.lyric.provider.LyricsResult
import remix.myplayer.lyric.provider.SearchScorer
import remix.myplayer.util.SearchKeyUtil
import remix.myplayer.util.SearchKeyUtil.getSearchKeys
import kotlin.math.abs

abstract class NetworkProvider<T> : ILyricsProvider {

  protected data class CandidateSong<T>(
    val raw: T,
    val title: String?,
    val artist: String?,
    val album: String?,
    val duration: Long?
  )

  final override suspend fun getLyrics(song: Song): LyricsResult {
    val searchKeys = getSearchKeys(song)
    val weakTitle = SearchKeyUtil.isLowInformationTitle(song.title)
    // 时间轴校验没过时的兜底：普通歌名宁可给一份略微对不上的歌词，也比"无歌词"好
    var loose: LyricsResult? = null

    for (key in searchKeys.take(CANDIDATE_KEY_NUMBER)) {
      val candidates = searchCandidates(key.value)
      if (candidates.isEmpty()) {
        continue
      }
      // 按分数排序后逐个尝试，而不是只看第一名：
      // 同名/近名的错误条目常常排在前面，它们要么拉不到歌词，要么时间轴和音频对不上。
      val ranked = candidates
        .map {
          it to SearchScorer.calculateSongScoreWithKeyKind(
            song,
            it.title,
            it.artist,
            it.album,
            it.duration,
            key.value,
            key.kind
          )
        }
        .filter { it.second.isValid }
        .sortedByDescending { it.second.score }
        .map { it.first }

      for (best in ranked) {
        val (lyric, tlyric) = try {
          searchLyric(best)
        } catch (t: Throwable) {
          continue
        }
        if (lyric.isNullOrEmpty()) {
          continue
        }
        val combined = if (!tlyric.isNullOrEmpty()) {
          lyric.trimEnd() + "\n" + tlyric.trimStart()
        } else {
          lyric
        }
        val parsed = LrcParser.parse(combined, song.duration)
        if (!lyricFitsSong(parsed, song.duration, weakTitle)) {
          if (loose == null) loose = LyricsResult(parsed, id)
          continue
        }
        return LyricsResult(parsed, id)
      }
    }

    if (!weakTitle) {
      loose?.let { return it }
    }

    throw Exception("no lyric found by $id")
  }

  /**
   * 歌词时间轴是否与这首歌对得上。
   *
   * 同名不同曲、同曲不同版本（现场版/翻唱/剪辑版）的歌词，最后一行时间会明显偏离曲尾，
   * 用它做最后一道过滤，比单纯比标题可靠得多。
   */
  private fun lyricFitsSong(
    lines: List<LyricLine>,
    duration: Long,
    weakTitle: Boolean
  ): Boolean {
    if (duration <= 0L) return true
    // 超长音频（音频书、氛围循环曲）本来就没有对应歌词，不参与比对
    if (duration > 45 * 60_000L) return true

    val last = lines.lastOrNull { it.time > 0L }?.time ?: return true
    // 歌词一般收在曲尾前几秒
    val gapFromEnd = abs(last - (duration - 3_000L))

    return if (weakTitle) {
      // 歌名过泛：要求歌词基本铺满整首（10 秒内），宁可没有也不给错的
      gapFromEnd <= 10_000L
    } else {
      // 普通歌名只拦"歌词明显比歌还长"的错配，剩下的靠排序和偏移微调
      last <= duration + 20_000L
    }
  }

  protected abstract suspend fun searchCandidates(searchKey: String): List<CandidateSong<T>>

  protected abstract suspend fun searchLyric(candidateSong: CandidateSong<T>): Pair<String?, String?>
}
