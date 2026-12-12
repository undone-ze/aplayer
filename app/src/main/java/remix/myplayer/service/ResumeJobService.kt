package remix.myplayer.service

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.content.Intent
import remix.myplayer.data.prefs.PrefKeys
import timber.log.Timber

/**
 * 划掉最近任务后的一次性兜底 Job：
 * 如果划掉的那一刻系统把进程回收了（粘性重启也没触发），系统仍会在十几秒后拉起本进程执行此 Job，
 * 这里再把播放服务叫起来，由服务读取待续播记录接着播。
 *
 * 只在「有待续播记录 + 开关打开」时动手；执行完立刻 jobFinished，不保留周期任务，
 * 也不会在用户手动退出或强行停止后复活。
 */
class ResumeJobService : JobService() {

  override fun onStartJob(params: JobParameters?): Boolean {
    val keepPlaying = getSharedPreferences(PrefKeys.Setting.NAME, Context.MODE_PRIVATE)
      .getBoolean(PrefKeys.Setting.KEEP_PLAYING, true)
    val pending = PlaybackKeepAlive.hasPending(this)
    Timber.tag("KeepAlive").v("ResumeJobService, keepPlaying: $keepPlaying pending: $pending")

    if (keepPlaying && pending) {
      try {
        startService(
          Intent(this, MusicService::class.java)
            .setAction(PlaybackKeepAlive.ACTION_KEEPALIVE_RESUME)
        )
      } catch (e: Exception) {
        Timber.tag("KeepAlive").w(e, "startService from job failed")
      }
    }
    jobFinished(params, false)
    return false
  }

  override fun onStopJob(params: JobParameters?): Boolean = false
}
