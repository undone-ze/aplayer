package remix.myplayer.lyric.provider

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import remix.myplayer.data.model.audio.Song
import remix.myplayer.data.model.misc.LyricOrder
import remix.myplayer.data.prefs.LyricPrefs
import remix.myplayer.lyric.LyricSearcher
import remix.myplayer.lyric.provider.network.KuGouProvider
import remix.myplayer.lyric.provider.network.NetEaseProvider
import remix.myplayer.lyric.provider.network.NetworkProvider
import remix.myplayer.lyric.provider.network.QQProvider
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefProvider @Inject constructor(
  @param:ApplicationContext
  private val context: Context,
  // 默认优先级排序 内嵌-本地-酷狗-网易-QQ-忽略
  private val lyricPrefs: LyricPrefs,
  private val embeddedProvider: EmbeddedProvider,
  private val localProvider: LocalFileProvider,
  private val kuGouProvider: KuGouProvider,
  private val netEaseProvider: NetEaseProvider,
  private val qqProvider: QQProvider,
  private val ignoreProvider: IgnoredProvider
) : ILyricsProvider {

  private val providerMap = mapOf(
    LyricOrder.Embedded to embeddedProvider,
    LyricOrder.Local to localProvider,
    LyricOrder.Kugou to kuGouProvider,
    LyricOrder.Netease to netEaseProvider,
    LyricOrder.Qq to qqProvider,
    LyricOrder.Ignore to ignoreProvider
  )

  /**
   * 根据用户配置的顺序获取 provider 列表
   */
  private fun getOrderedProviders(): List<ILyricsProvider> {
    val providers = ArrayList<ILyricsProvider>()
    try {
      lyricPrefs.generalLyricOrderList.forEach { lyricOrder ->
        providerMap[lyricOrder]?.let { provider ->
          if (!providers.contains(provider)) {
            providers.add(provider)
          }
        }
      }
    } catch (t: Throwable) {
      Timber.w(t, "Failed to get search order from sp, using default order")
      // 如果配置读取失败，使用默认顺序
      return listOf(
        embeddedProvider,
        localProvider,
        kuGouProvider,
        netEaseProvider,
        qqProvider,
        ignoreProvider
      )
    }
    return providers
  }

  override val id = LyricOrder.Def.toString()
  override val displayName = context.getString(LyricOrder.Def.stringRes)

  override suspend fun getLyrics(song: Song): LyricsResult {
    // 歌词有翻译（日文歌的中文对照）时优先用带翻译的那份：
    // 酷狗常常只给原文，网易/QQ 才有中文翻译，不能拿到第一份就收工。
    var fallback: LyricsResult? = null
    var tried = 0
    for (provider in getOrderedProviders()) {
      val ret = try {
        provider.getLyrics(song).also {
          Timber.tag(LyricSearcher.TAG).v("Get lyric from: ${provider.id}")
        }
      } catch (e: Exception) {
        Timber.w(e)
        continue
      }
      tried++
      if (ret.data.any { !it.translation.isNullOrEmpty() }) {
        return ret
      }
      if (fallback == null) {
        fallback = ret
      }
      // 没开翻译显示，或者已经多试过一个来源，就不再为翻译额外跑网络
      if (!lyricPrefs.translationEnabled || tried >= 2) {
        return fallback
      }
    }

    return fallback ?: throw Exception("no lyric found by $id")
  }

  /**
   * 只走网络来源取歌词。
   * 本地 lrc 没有中文翻译时，用它去补一份带翻译的歌词回来对齐。
   */
  suspend fun getNetworkLyrics(song: Song): LyricsResult? {
    for (provider in getOrderedProviders()) {
      if (provider !is NetworkProvider<*>) continue
      try {
        return provider.getLyrics(song)
      } catch (e: Exception) {
        Timber.w(e)
      }
    }
    return null
  }

}
