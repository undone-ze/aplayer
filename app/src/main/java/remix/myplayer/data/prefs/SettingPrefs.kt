package remix.myplayer.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import remix.myplayer.helper.LanguageHelper.AUTO
import remix.myplayer.helper.SortOrder
import remix.myplayer.util.Constants.MB
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SettingPrefsEntryPoint {

  fun settingPrefs(): SettingPrefs
}

@Singleton
class SettingPrefs @Inject constructor(
  @ApplicationContext context: Context
) : AbstractPref(context, PrefKeys.Setting.NAME) {

  var firstLoad by PrefsDelegate(sp, PrefKeys.Setting.FIRST_LOAD, true)

  var libraryJson by PrefsDelegate(sp, PrefKeys.Setting.LIBRARY, "")

  var scanSize by PrefsDelegate(sp, PrefKeys.Setting.SCAN_SIZE, MB)

  var songSortOrder by PrefsDelegate(sp, PrefKeys.Setting.SONG_SORT_ORDER, SortOrder.SONG_A_Z)
  var albumSortOrder by PrefsDelegate(sp, PrefKeys.Setting.ALBUM_SORT_ORDER, SortOrder.ALBUM_A_Z)
  var artistSortOrder by PrefsDelegate(sp, PrefKeys.Setting.ARTIST_SORT_ORDER, SortOrder.ARTIST_A_Z)
  var playlistSortOrder by PrefsDelegate(
    sp,
    PrefKeys.Setting.PLAYLIST_SORT_ORDER,
    SortOrder.PLAYLIST_DATE
  )
  var genreSortOrder by PrefsDelegate(sp, PrefKeys.Setting.GENRE_SORT_ORDER, SortOrder.GENRE_A_Z)
  var folderSortOrder by PrefsDelegate(sp, PrefKeys.Setting.FOLDER_SORT_ORDER, SortOrder.FOLDER_A_Z)
  var historySortOrder by PrefsDelegate(
    sp,
    PrefKeys.Setting.HISTORY_SORT_ORDER,
    SortOrder.PLAY_COUNT_DESC
  )

  var albumDetailSortOrder by PrefsDelegate(
    sp,
    PrefKeys.Setting.CHILD_ALBUM_SONG_SORT_ORDER,
    SortOrder.TRACK_NUMBER
  )
  var artistDetailSortOrder by PrefsDelegate(
    sp,
    PrefKeys.Setting.CHILD_ARTIST_SONG_SORT_ORDER,
    SortOrder.SONG_A_Z
  )

  @Deprecated("use getPlayListDetailSortOrder(playlistId) / setPlayListDetailSortOrder(playlistId, order) instead")
  var playListDetailSortOrder by PrefsDelegate(
    sp,
    PrefKeys.Setting.CHILD_PLAYLIST_SONG_SORT_ORDER,
    SortOrder.SONG_A_Z
  )
  var genreDetailSortOrder by PrefsDelegate(
    sp,
    PrefKeys.Setting.CHILD_GENRE_SONG_SORT_ORDER,
    SortOrder.SONG_A_Z
  )
  var folderDetailSortOrder by PrefsDelegate(
    sp,
    PrefKeys.Setting.CHILD_FOLDER_SONG_SORT_ORDER,
    SortOrder.SONG_A_Z
  )

  fun getPlayListDetailSortOrder(playlistId: Long): String {
    val key = playListDetailSortKey(playlistId)
    return sp.getString(key, null) ?: playListDetailSortOrder
  }

  fun setPlayListDetailSortOrder(playlistId: Long, sortOrder: String): Boolean {
    val key = playListDetailSortKey(playlistId)
    val current = sp.getString(key, null) ?: playListDetailSortOrder
    if (current == sortOrder) {
      return false
    }
    sp.edit(commit = true) {
      putString(key, sortOrder)
    }
    return true
  }

  private fun playListDetailSortKey(playlistId: Long): String {
    return PrefKeys.Setting.CHILD_PLAYLIST_SONG_SORT_ORDER_PREFIX + playlistId
  }

  var albumMode by PrefsDelegate(sp, PrefKeys.Setting.MODE_FOR_ALBUM, GRID_MODE)
  var artistMode by PrefsDelegate(sp, PrefKeys.Setting.MODE_FOR_ARTIST, GRID_MODE)
  var genreMode by PrefsDelegate(sp, PrefKeys.Setting.MODE_FOR_GENRE, GRID_MODE)
  var playlistMode by PrefsDelegate(sp, PrefKeys.Setting.MODE_FOR_PLAYLIST, GRID_MODE)

  var manualScanFolder by PrefsDelegate(sp, PrefKeys.Setting.MANUAL_SCAN_FOLDER, "")
  var deleteIds by PrefsDelegate(sp, PrefKeys.Setting.BLACKLIST_SONG, emptySet<String>())
  var blacklist by PrefsDelegate(sp, PrefKeys.Setting.BLACKLIST, emptySet<String>())
  var deleteSource by PrefsDelegate(sp, PrefKeys.Setting.DELETE_SOURCE, false)

  var lockScreen by PrefsDelegate(sp, PrefKeys.Setting.LOCKSCREEN, LOCKSCREEN_SYSTEM)
  var lockScreenStyle by PrefsDelegate(sp, PrefKeys.Setting.LOCKSCREEN_STYLE, LOCKSCREEN_STYLE_KUGOU)

  var lockScreenLyric by PrefsDelegate(sp, PrefKeys.Setting.LOCKSCREEN_LYRIC, LOCK_LYRIC_TWO)
  var lockCustomBg by PrefsDelegate(sp, PrefKeys.Setting.LOCKSCREEN_CUSTOM_BG, CUSTOM_BG_BLUR)
  var lockCustomCover by PrefsDelegate(sp, PrefKeys.Setting.LOCKSCREEN_CUSTOM_COVER, CUSTOM_COVER_ROUND)
  var lockCustomAccent by PrefsDelegate(sp, PrefKeys.Setting.LOCKSCREEN_CUSTOM_ACCENT, CUSTOM_ACCENT_THEME)
  var lockCustomLyric by PrefsDelegate(sp, PrefKeys.Setting.LOCKSCREEN_CUSTOM_LYRIC, CUSTOM_LYRIC_TWO)
  var lockCustomAlign by PrefsDelegate(sp, PrefKeys.Setting.LOCKSCREEN_CUSTOM_ALIGN, CUSTOM_ALIGN_CENTER)
  var language by PrefsDelegate(sp, PrefKeys.Setting.LANGUAGE, AUTO)
  var uiFontScale by PrefsDelegate(
    sp,
    PrefKeys.Setting.UI_FONT_SCALE,
    UI_FONT_SCALE_DEFAULT
  )
  var playAtBreakPoint by PrefsDelegate(sp, PrefKeys.Setting.PLAY_AT_BREAKPOINT, false)
  var sourceOpenAction by PrefsDelegate(sp, PrefKeys.Setting.SOURCE_OPEN_ACTION, SOURCE_OPEN_ONLY)
  var shake by PrefsDelegate(sp, PrefKeys.Setting.SHAKE, false)
  var keepPlayingAfterRemove by PrefsDelegate(sp, PrefKeys.Setting.KEEP_PLAYING, true)
  var showDisplayName by PrefsDelegate(sp, PrefKeys.Setting.SHOW_DISPLAYNAME, false)

  var ignoreAudioFocus by PrefsDelegate(sp, PrefKeys.Setting.AUDIO_FOCUS, false)
  var decoderMode by PrefsDelegate(
    sp,
    PrefKeys.Setting.AUDIO_DECODER_MODE,
    DECODER_MODE_DEFAULT
  )
  var autoPlay by PrefsDelegate(sp, PrefKeys.Setting.AUTO_PLAY, NEVER)
  var crossFade by PrefsDelegate(sp, PrefKeys.Setting.CROSS_FADE, true)

  /** 渐变强度：以 1.0 为基准的时长倍数，越大渐强渐弱越慢越明显 */
  var crossFadeScale by PrefsDelegate(
    sp,
    PrefKeys.Setting.CROSS_FADE_SCALE,
    CROSS_FADE_SCALE_DEFAULT
  )

  /** 长按快进/快退的单次步长（秒），默认 5 秒 */
  var seekStepSeconds by PrefsDelegate(
    sp,
    PrefKeys.Setting.SEEK_STEP_SECONDS,
    SEEK_STEP_SECONDS_DEFAULT
  )

  /** 长按快进/快退的单次步长（毫秒） */
  val seekStepMs: Long
    get() = seekStepSeconds.coerceIn(SEEK_STEP_SECONDS_MIN, SEEK_STEP_SECONDS_MAX) * 1000L

  /** 切歌旧曲渐弱时长 */
  val crossFadeOutMs: Long
    get() = (420f * normalizeCrossFadeScale(crossFadeScale)).toLong().coerceIn(150L, 6000L)

  /** 切歌新曲渐强时长 */
  val crossFadeInMs: Long
    get() = (650f * normalizeCrossFadeScale(crossFadeScale)).toLong().coerceIn(200L, 8000L)

  /** 暂停渐弱时长 */
  val crossFadePauseMs: Long
    get() = (480f * normalizeCrossFadeScale(crossFadeScale)).toLong().coerceIn(150L, 6000L)

  /** 曲末自动渐弱的触发窗口 */
  val crossFadeEndWindowMs: Long
    get() = (650f * normalizeCrossFadeScale(crossFadeScale)).toLong().coerceIn(250L, 3000L)
  var speed by PrefsDelegate(sp, PrefKeys.Setting.SPEED, "1.0")
  var replayGainEnabled by PrefsDelegate(sp, PrefKeys.Setting.REPLAY_GAIN_ENABLED, false)
  var replayGainMode by PrefsDelegate(sp, PrefKeys.Setting.REPLAY_GAIN_MODE, REPLAY_GAIN_MODE_TRACK)
  var replayGainPeakProtection by PrefsDelegate(
    sp,
    PrefKeys.Setting.REPLAY_GAIN_PEAK_PROTECTION,
    true
  )
  var replayGainPreampDb by PrefsDelegate(sp, PrefKeys.Setting.REPLAY_GAIN_PREAMP, 0f)
  var replayGainMissingGainDb by PrefsDelegate(
    sp,
    PrefKeys.Setting.REPLAY_GAIN_MISSING_GAIN,
    0f
  )
  val speedValue get() = speed.toFloat()
  var playModel by PrefsDelegate(sp, PrefKeys.Setting.PLAY_MODEL, MODE_LOOP)
  var listLoop by PrefsDelegate(sp, PrefKeys.Setting.LIST_LOOP, true)
  var searchPlaybackAction by PrefsDelegate(
    sp,
    PrefKeys.Setting.SEARCH_PLAYBACK_ACTION,
    SEARCH_PLAYBACK_PLAY
  )
  var lastSong by PrefsDelegate(sp, PrefKeys.Setting.LAST_SONG, "")
  var lastProgress by PrefsDelegate(sp, PrefKeys.Setting.LAST_PLAY_PROGRESS, 0)

  var playingScreenBackground by PrefsDelegate(
    sp,
    PrefKeys.Setting.PLAYER_BACKGROUND,
    BACKGROUND_ADAPTIVE_COLOR
  )
  var playingCoverAnimationStyle by PrefsDelegate(
    sp,
    PrefKeys.Setting.PLAYING_COVER_ANIMATION_STYLE,
    COVER_ANIMATION_CLASSIC
  )
  var playingCoverAnimationSpeed by PrefsDelegate(
    sp,
    PrefKeys.Setting.PLAYING_COVER_ANIMATION_SPEED,
    COVER_ANIMATION_SPEED_DEFAULT
  )
  var playingScreenBottom by PrefsDelegate(
    sp,
    PrefKeys.Setting.BOTTOM_OF_NOW_PLAYING_SCREEN,
    BOTTOM_SHOW_BOTH
  )
  var keepScreenOn by PrefsDelegate(sp, PrefKeys.Setting.SCREEN_ALWAYS_ON, false)

  var loadEmbeddedCover by PrefsDelegate(sp, PrefKeys.Setting.LOAD_EMBEDDED_COVER, false)
  var autoDownloadCover by PrefsDelegate(
    sp,
    PrefKeys.Setting.AUTO_DOWNLOAD_ALBUM_COVER,
    DOWNLOAD_COVER_ALWAYS
  )
  var downloadSource by PrefsDelegate(
    sp,
    PrefKeys.Setting.ALBUM_COVER_DOWNLOAD_SOURCE,
    DOWNLOAD_NETEASE
  )

  var classicNotify by PrefsDelegate(sp, PrefKeys.Setting.NOTIFY_STYLE_CLASSIC, false)
  var notifyUseSystemBackground by PrefsDelegate(sp, PrefKeys.Setting.NOTIFY_SYSTEM_COLOR, true)

  var exitAfterTimerFinish by PrefsDelegate(sp, PrefKeys.Setting.TIMER_EXIT_AFTER_FINISH, false)
  var timerStartAuto by PrefsDelegate(sp, PrefKeys.Setting.TIMER_DEFAULT, false)
  var timerDefaultDuration by PrefsDelegate(sp, PrefKeys.Setting.TIMER_DURATION, -1)

  var bassBoostStrength by PrefsDelegate(sp, PrefKeys.Setting.BASS_BOOST_STRENGTH, 0)
  var enableEq by PrefsDelegate(sp, PrefKeys.Setting.ENABLE_EQ, false)

  var checkMigration16600 by PrefsDelegate(sp, "check_migration_16600", false)
  var checkMigration20500 by PrefsDelegate(sp, "check_migration_20500", false)
  var checkMigration21100 by PrefsDelegate(sp, "check_migration_21100", false)

  companion object {

    // 播放界面底部
    const val BOTTOM_SHOW_NEXT = 0
    const val BOTTOM_SHOW_VOLUME = 1
    const val BOTTOM_SHOW_BOTH = 2
    const val BOTTOM_SHOW_NONE = 3

    // 播放界面背景
    const val BACKGROUND_THEME = 0
    const val BACKGROUND_ADAPTIVE_COLOR = 1
    const val BACKGROUND_CUSTOM_IMAGE = 2

    // 播放页封面切换动画
    const val COVER_ANIMATION_CLASSIC = "classic"
    const val COVER_ANIMATION_PARALLAX_PUSH = "parallax_push"
    const val COVER_ANIMATION_CARD_SQUEEZE = "card_squeeze"
    const val COVER_ANIMATION_PAGE_TURN = "page_turn"
    const val COVER_ANIMATION_SLICE_STAGGER = "slice_stagger"
    const val COVER_ANIMATION_DISSOLVE_ZOOM = "dissolve_zoom"
    const val COVER_ANIMATION_SPEED_DEFAULT = 1.5f

    // 淡入淡出强度
    const val SEEK_STEP_SECONDS_MIN = 1
    const val SEEK_STEP_SECONDS_MAX = 30
    const val SEEK_STEP_SECONDS_DEFAULT = 5

    const val CROSS_FADE_SCALE_MIN = 0.5f
    const val CROSS_FADE_SCALE_MAX = 4.0f
    const val CROSS_FADE_SCALE_DEFAULT = 2.0f

    fun normalizeCrossFadeScale(scale: Float): Float =
      scale.coerceIn(CROSS_FADE_SCALE_MIN, CROSS_FADE_SCALE_MAX)

    // 封面下载
    const val DOWNLOAD_COVER_ALWAYS = 0
    const val DOWNLOAD_COVER_WIFI_ONLY = 1
    const val DOWNLOAD_COVER_NEVER = 2

    const val CLASSIC_NOTIFY_BACKGROUND_SYSTEM = 0

    // 0:软件锁屏 1:系统锁屏 2:关闭
    const val LOCKSCREEN_APLAYER: Int = 0
    const val LOCKSCREEN_SYSTEM: Int = 1
    const val LOCKSCREEN_CLOSE: Int = 2

    // 锁屏样式：0 酷狗经典 1 网易云经典 2 QQ音乐经典 3 自定义
    const val LOCKSCREEN_STYLE_KUGOU: Int = 0
    const val LOCKSCREEN_STYLE_NETEASE: Int = 1
    const val LOCKSCREEN_STYLE_QQ: Int = 2
    const val LOCKSCREEN_STYLE_CUSTOM: Int = 3

    // 锁屏歌词：0 单行 1 双行 2 全部 3 不显示
    const val LOCK_LYRIC_ONE: Int = 0
    const val LOCK_LYRIC_TWO: Int = 1
    const val LOCK_LYRIC_ALL: Int = 2
    const val LOCK_LYRIC_NONE: Int = 3

    // 自定义锁屏：背景 0 模糊封面 1 纯黑 2 主题渐变
    const val CUSTOM_BG_BLUR: Int = 0
    const val CUSTOM_BG_SOLID: Int = 1
    const val CUSTOM_BG_GRADIENT: Int = 2

    // 自定义锁屏：封面 0 圆角方形 1 圆形 2 大圆角卡片 3 不显示
    const val CUSTOM_COVER_ROUND: Int = 0
    const val CUSTOM_COVER_CIRCLE: Int = 1
    const val CUSTOM_COVER_CARD: Int = 2
    const val CUSTOM_COVER_NONE: Int = 3

    // 自定义锁屏：强调色 0 跟随主题 1 月白 2 天依蓝 3 暖橙
    const val CUSTOM_ACCENT_THEME: Int = 0
    const val CUSTOM_ACCENT_WHITE: Int = 1
    const val CUSTOM_ACCENT_CYAN: Int = 2
    const val CUSTOM_ACCENT_ORANGE: Int = 3

    // 自定义锁屏：歌词 0 两行 1 单行 2 不显示
    const val CUSTOM_LYRIC_TWO: Int = 0
    const val CUSTOM_LYRIC_ONE: Int = 1
    const val CUSTOM_LYRIC_NONE: Int = 2

    // 自定义锁屏：对齐 0 居中 1 左对齐
    const val CUSTOM_ALIGN_CENTER: Int = 0
    const val CUSTOM_ALIGN_LEFT: Int = 1
  const val CUSTOM_ALIGN_RIGHT: Int = 2

    // 播放模式
    const val MODE_LOOP: Int = 1
    const val MODE_SHUFFLE: Int = 2
    const val MODE_REPEAT: Int = 3

    /** 加权随机（自动）：按播放次数加权，与 MODE_SHUFFLE（真随机）互不干扰 */
    const val MODE_WEIGHTED: Int = 4

    /** 加权随机（手动）：按用户给每首歌设的权重，与自动加权、真随机三条路径互不覆盖 */
    const val MODE_WEIGHTED_MANUAL: Int = 5

    // 搜索结果点击行为
    const val SEARCH_PLAYBACK_PLAY = 0
    const val SEARCH_PLAYBACK_PLAY_ALL = 1
    const val SEARCH_PLAYBACK_ADD_TO_QUEUE = 2

    // 音频解码方式
    const val DECODER_MODE_DEFAULT: Int = 0
    const val DECODER_MODE_FFMPEG: Int = 1

    // 打开文件夹或本地歌单时的行为
    const val SOURCE_OPEN_ONLY = 0
    const val SOURCE_OPEN_ASK = 1
    const val SOURCE_OPEN_RESUME = 2

    // 自动播放
    const val HEADSET_PLUG = 0
    const val OPEN_SOFTWARE = 1
    const val NEVER = 2

    // 回放增益模式
    const val REPLAY_GAIN_MODE_TRACK = 0
    const val REPLAY_GAIN_MODE_ALBUM = 1
    const val REPLAY_GAIN_GAIN_MIN_DB = -15f
    const val REPLAY_GAIN_GAIN_MAX_DB = 15f
    const val REPLAY_GAIN_GAIN_STEP_DB = 0.5f

    // 封面下载源
    const val DOWNLOAD_LASTFM = 0
    const val DOWNLOAD_NETEASE = 1

    const val LIST_MODE = 0
    const val GRID_MODE = 1

    const val UI_FONT_SCALE_DEFAULT = 1.0f
    const val UI_FONT_SCALE_MIN = 0.85f
    const val UI_FONT_SCALE_MAX = 1.5f
    const val UI_FONT_SCALE_STEP = 0.05f

    fun normalizeUiFontScale(scale: Float): Float {
      val snapped = (scale / UI_FONT_SCALE_STEP).roundToInt() * UI_FONT_SCALE_STEP
      return snapped.coerceIn(UI_FONT_SCALE_MIN, UI_FONT_SCALE_MAX)
    }

    fun normalizeReplayGainGainDb(gainDb: Float): Float {
      val snapped = (gainDb / REPLAY_GAIN_GAIN_STEP_DB).roundToInt() * REPLAY_GAIN_GAIN_STEP_DB
      return snapped.coerceIn(REPLAY_GAIN_GAIN_MIN_DB, REPLAY_GAIN_GAIN_MAX_DB)
    }
  }
}

fun SettingPrefs.playlistSortOrderFlow(): Flow<String> {
  return callbackFlow {
    trySend(playlistSortOrder)
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == PrefKeys.Setting.PLAYLIST_SORT_ORDER) {
        trySend(playlistSortOrder)
      }
    }
    sp.registerOnSharedPreferenceChangeListener(listener)
    awaitClose {
      sp.unregisterOnSharedPreferenceChangeListener(listener)
    }
  }.distinctUntilChanged()
}

fun SettingPrefs.historySortOrderFlow(): Flow<String> {
  return callbackFlow {
    trySend(historySortOrder)
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == PrefKeys.Setting.HISTORY_SORT_ORDER) {
        trySend(historySortOrder)
      }
    }
    sp.registerOnSharedPreferenceChangeListener(listener)
    awaitClose {
      sp.unregisterOnSharedPreferenceChangeListener(listener)
    }
  }.distinctUntilChanged()
}
