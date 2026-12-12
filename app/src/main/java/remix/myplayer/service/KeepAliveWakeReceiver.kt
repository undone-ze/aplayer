package remix.myplayer.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import remix.myplayer.data.prefs.PrefKeys
import timber.log.Timber

/**
 * 闹钟兜底：AlarmManager 唤醒进程后由这里把播放服务叫起来续播。
 * 只在「有待续播记录 + 开关打开」时动手；执行完即返回，不留周期任务，
 * 也不会在用户手动退出或强行停止后复活。
 */
class KeepAliveWakeReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    val keepPlaying = context.getSharedPreferences(PrefKeys.Setting.NAME, Context.MODE_PRIVATE)
      .getBoolean(PrefKeys.Setting.KEEP_PLAYING, true)
    val pending = PlaybackKeepAlive.hasPending(context)
    Timber.tag("KeepAlive").v("KeepAliveWakeReceiver, keepPlaying: $keepPlaying pending: $pending")

    if (!keepPlaying || !pending) return

    val serviceIntent = Intent(context, MusicService::class.java)
      .setAction(PlaybackKeepAlive.ACTION_KEEPALIVE_RESUME)
    try {
      ContextCompat.startForegroundService(context, serviceIntent)
    } catch (e: Exception) {
      Timber.tag("KeepAlive").w(e, "startForegroundService from alarm failed, fallback startService")
      try {
        context.startService(serviceIntent)
      } catch (e2: Exception) {
        Timber.tag("KeepAlive").w(e2, "startService from alarm failed")
      }
    }
  }
}
