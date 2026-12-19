package remix.myplayer.service

import android.util.Log

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.allowHardware
import coil3.request.error
import coil3.toBitmap
import remix.myplayer.coil.CoverUriResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import remix.myplayer.R
import remix.myplayer.data.model.audio.Song
import remix.myplayer.data.model.audio.Song.Companion.EMPTY_SONG
import remix.myplayer.data.prefs.SettingPrefs.Companion.LOCKSCREEN_CLOSE
import remix.myplayer.service.playback.Playback
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.ui.theme.ThemeController
import remix.myplayer.util.ext.tryLaunch
import timber.log.Timber
import javax.inject.Inject

class MediaSessionUpdater @Inject constructor(
  private val themeController: ThemeController,
  private val coverResolver: CoverUriResolver
) {

  private var coverRequest: Disposable? = null
  private var coverRequestId = 0L

  fun clear(mediaSession: MediaSessionCompat) {
    coverRequestId++
    coverRequest?.dispose()
    coverRequest = null
    mediaSession.setMetadata(MediaMetadataCompat.Builder().build())
    mediaSession.setPlaybackState(
      PlaybackStateCompat.Builder().setState(PlaybackStateCompat.STATE_NONE, 0, 1f).build()
    )
  }

  fun updateMediaSessionQueue(
    scope: CoroutineScope,
    mediaSession: MediaSessionCompat,
    playlist: List<Song>,
    title: String?,
    currentIndex: Int
  ) {
    // 只把当前曲目附近的一小段放进系统媒体会话。
    // 原先整列表（几十上百首）一次性 setQueue，每个 QueueItem 都要打包成 Bundle 经 Binder
    // 交给 system_server 的媒体会话服务；列表一长，切歌瞬间这一步就会失败甚至把进程带崩。
    // 系统媒体卡只需要知道"当前在哪一首、前后能切"，不需要完整队列。
    val window = if (playlist.isEmpty()) {
      emptyList()
    } else {
      val center = currentIndex.coerceIn(0, playlist.size - 1)
      val from = (center - 2).coerceAtLeast(0)
      val to = (center + 2).coerceAtMost(playlist.size - 1)
      playlist.subList(from, to + 1).toList()
    }

    Timber.v("updateQueueItem, playlist=${playlist.size} window=${window.size}")
    scope.tryLaunch(block = {
      val queue = withContext(Dispatchers.Default) {
        window.map { song ->
          return@map MediaSessionCompat.QueueItem(
            MediaMetadataCompat.Builder()
              .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, song.id.toString())
              .putString(MediaMetadataCompat.METADATA_KEY_TITLE, song.title)
              .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, song.artist)
              .build().description, song.id
          )
        }
      }
      try {
        mediaSession.setQueueTitle(title)
        mediaSession.setQueue(queue)
        Timber.v("updateQueueItem done, queue: ${queue.size}")
      } catch (e: Exception) {
        Timber.w("setQueue failed: ${e.javaClass.simpleName}")
      }
    }, catch = {
      MessageNotifier.show(it.toString())
      Timber.w(it)
    })
  }

  fun updateMetadata(
    context: Context,
    mediaSession: MediaSessionCompat,
    playback: Playback,
    lockScreen: Int,
    desktopLyricLocked: Boolean
  ) {
    val requestId = ++coverRequestId
    coverRequest?.dispose()
    coverRequest = null
    val currentSong = playback.currentSong ?: EMPTY_SONG
    if (currentSong == EMPTY_SONG) {
      return
    }

    val builder = MediaMetadataCompat.Builder()
      .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, currentSong.id.toString())
      .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, currentSong.album)
      .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentSong.artist)
      .putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ARTIST, currentSong.artist)
      .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, currentSong.duration)
      .putLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER, (playback.currentIndex + 1).toLong())
      .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentSong.title)
      .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, currentSong.title)
      .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, currentSong.artist)
      .putLong(MediaMetadataCompat.METADATA_KEY_NUM_TRACKS, playback.itemCount.toLong())

    mediaSession.setMetadata(builder.build())
    updatePlaybackState(context, mediaSession, playback, desktopLyricLocked)

    val shouldLoadAlbumArt =
      lockScreen != LOCKSCREEN_CLOSE || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    if (!shouldLoadAlbumArt) {
      return
    }

    val placeholder =
      if (themeController.appTheme.isLight) R.drawable.album_empty_bg_day else R.drawable.album_empty_bg_night
    val memoryVersion = coverResolver.memoryRevision(currentSong)
    fun setMediaSessionData(bitmap: Bitmap?) {
      val playing = playback.currentSong ?: return
      if (requestId != coverRequestId ||
        coverResolver.cacheKey(playing) != coverResolver.cacheKey(currentSong) ||
        memoryVersion != coverResolver.memoryRevision(currentSong)) return
      builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, copy(bitmap))
      // 传给系统媒体会话的 Bundle 一旦超限会抛 TransactionTooLargeException，
      // 这里兜住：宁可系统媒体卡少一张封面，也不能让播放链路崩掉
      try {
        mediaSession.setMetadata(builder.build())
      } catch (e: Exception) {
        Timber.w("setMetadata with artwork failed: ${e.javaClass.simpleName}")
        builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, null)
        try {
          mediaSession.setMetadata(builder.build())
        } catch (e2: Exception) {
          Timber.w("setMetadata fallback failed: ${e2.javaClass.simpleName}")
        }
      }
      updatePlaybackState(context, mediaSession, playback, desktopLyricLocked)
    }
    coverRequest = context.imageLoader.enqueue(
      coverResolver.request(currentSong, memoryVersion)
        // 送进系统媒体会话的封面必须足够小：这张位图会经 Binder 传到 system_server，
        // 512×512 的 ARGB_8888 正好 1 MB，卡在 Binder 事务上限上，切歌瞬间很容易失败
        .size(256)
        .allowHardware(false)
        .error(placeholder)
        .target(
          onSuccess = { setMediaSessionData(it.toBitmap()) },
          onError = { setMediaSessionData(it?.toBitmap()) }
        )
        .build()
    )
  }

  fun updatePlaybackState(
    context: Context,
    mediaSession: MediaSessionCompat,
    playback: Playback,
    desktopLyricLocked: Boolean
  ) {
    val builder = PlaybackStateCompat.Builder()
    builder.setActiveQueueItemId(playback.currentSong?.id ?: return)
      .setState(
        if (playback.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
        playback.position,
        playback.speed
      )
      .setActions(MEDIA_SESSION_ACTIONS)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      builder.addCustomAction(
        PlaybackStateCompat.CustomAction.Builder(
          if (desktopLyricLocked) MusicService.ACTION_UNLOCK_DESKTOP_LYRIC else MusicService.ACTION_TOGGLE_DESKTOP_LYRIC,
          context.getString(if (desktopLyricLocked) R.string.desktop_lyric__unlock else R.string.desktop_lyric_lock),
          if (desktopLyricLocked) R.drawable.ic_lock_open_black_24dp else R.drawable.ic_desktop_lyric_black_24dp
        ).build()
      )
    }
    mediaSession.setPlaybackState(builder.build())
  }

  private fun copy(bitmap: Bitmap?): Bitmap? {
    if (bitmap == null || bitmap.isRecycled) {
      return null
    }
    val config: Bitmap.Config = bitmap.config ?: return null
    return try {
      bitmap.copy(config, false)
    } catch (e: OutOfMemoryError) {
      Log.e("APlayer", "Error", e)
      null
    }
  }

  private companion object {
    private const val MEDIA_SESSION_ACTIONS = (PlaybackStateCompat.ACTION_PLAY
        or PlaybackStateCompat.ACTION_PAUSE
        or PlaybackStateCompat.ACTION_PLAY_PAUSE
        or PlaybackStateCompat.ACTION_SKIP_TO_NEXT
        or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        or PlaybackStateCompat.ACTION_STOP
        or PlaybackStateCompat.ACTION_SEEK_TO)
  }
}
