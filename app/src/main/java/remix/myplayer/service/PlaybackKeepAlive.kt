package remix.myplayer.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import timber.log.Timber

/**
 * 「划掉后台继续播放」的续播记录。
 *
 * 划掉最近任务不等于强行停止：前台服务会继续跑，音频不会中断。
 * 但有的系统仍可能把进程回收掉（尤其是把 App 移出最近任务后清内存），
 * 这时分三层兜底：
 * 1. 服务被系统重建（START_STICKY）：onStartCommand 收到 null Intent，按记录接着播；
 * 2. AlarmManager 一次性闹钟：约 3s 后被系统唤醒，直接拉起播放服务续播（比 Job 快）；
 * 3. JobScheduler 一次性任务：闹钟没跑成时的后备，十几秒后由系统拉起进程再续播。
 * 三条路都只消费一次记录，且只在任务被移除后 5 分钟内有效，
 * 避免很久以后冷启动突然自己放歌；在系统设置「强行停止」后闹钟和 Job 也会被系统取消，
 * 不会变成强行停止后还能自启的流氓行为。
 */
object PlaybackKeepAlive {
  const val ACTION_KEEPALIVE_RESUME = "remix.myplayer.action.KEEPALIVE_RESUME"

  private const val PREF = "playback_keep_alive"
  private const val KEY_PENDING = "pending_resume"
  private const val KEY_POSITION = "pending_position"
  private const val KEY_TIME = "pending_time"
  private const val VALID_WINDOW_MS = 5 * 60 * 1000L

  private const val RESUME_JOB_ID = 0x4b41
  private const val RESUME_ALARM_REQUEST = 0x4b42

  private fun prefs(context: Context) =
    context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

  fun markPending(context: Context, position: Long) {
    prefs(context).edit(commit = true) {
      putBoolean(KEY_PENDING, true)
      putLong(KEY_POSITION, position.coerceAtLeast(0L))
      putLong(KEY_TIME, System.currentTimeMillis())
    }
    Timber.tag("KeepAlive").v("markPending, position: $position")
  }

  fun hasPending(context: Context): Boolean = prefs(context).getBoolean(KEY_PENDING, false)

  fun clear(context: Context) {
    prefs(context).edit(commit = true) {
      putBoolean(KEY_PENDING, false)
      putLong(KEY_POSITION, 0L)
      putLong(KEY_TIME, 0L)
    }
  }

  /** 取出待续播记录；一次性消费，过期或没有记录返回 null */
  fun consumePending(context: Context): PendingResume? {
    val p = prefs(context)
    if (!p.getBoolean(KEY_PENDING, false)) {
      return null
    }
    val time = p.getLong(KEY_TIME, 0L)
    val position = p.getLong(KEY_POSITION, 0L)
    clear(context)
    val valid = System.currentTimeMillis() - time <= VALID_WINDOW_MS
    Timber.tag("KeepAlive").v("consumePendingPosition, position: $position, valid: $valid")
    return if (valid) PendingResume(position, time) else null
  }

  /** 取出待续播位置；一次性消费，过期或没有记录返回 -1 */
  fun consumePendingPosition(context: Context): Long = consumePending(context)?.position ?: -1L

  data class PendingResume(val position: Long, val removedAt: Long)

  private fun wakeAlarmIntent(context: Context): PendingIntent {
    val intent = Intent(context, KeepAliveWakeReceiver::class.java)
      .setAction(ACTION_KEEPALIVE_RESUME)
    return PendingIntent.getBroadcast(
      context, RESUME_ALARM_REQUEST, intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
  }

  /**
   * 闹钟兜底：进程被划掉并被杀时，AlarmManager 由系统侧持有，约 3s 后唤醒进程，
   * 再由 KeepAliveWakeReceiver 拉起播放服务。比 JobScheduler 调度更快。
   */
  fun scheduleWakeAlarm(context: Context, delayMs: Long = 3_000L) {
    val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
    val pi = wakeAlarmIntent(context)
    val triggerAt = System.currentTimeMillis() + delayMs
    try {
      am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
      Timber.tag("KeepAlive").v("scheduleWakeAlarm exact")
    } catch (e: Exception) {
      try {
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        Timber.tag("KeepAlive").v("scheduleWakeAlarm inexact")
      } catch (e2: Exception) {
        Timber.tag("KeepAlive").w(e2, "scheduleWakeAlarm failed")
      }
    }
  }

  fun cancelWakeAlarm(context: Context) {
    val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
    try {
      am.cancel(wakeAlarmIntent(context))
    } catch (e: Exception) {
      Timber.tag("KeepAlive").w(e, "cancelWakeAlarm failed")
    }
  }

  /**
   * Job 后备：闹钟被系统限制没跑成时，系统在十几秒后拉起进程执行 ResumeJobService，
   * 再把播放服务叫起来续播。Job 存在系统侧，App 进程死掉不影响调度。
   */
  fun scheduleResumeJob(context: Context, delayMs: Long = 12_000L) {
    val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
    try {
      js.cancel(RESUME_JOB_ID)
      val info = JobInfo.Builder(
        RESUME_JOB_ID,
        ComponentName(context, ResumeJobService::class.java)
      )
        .setMinimumLatency(delayMs)
        .setOverrideDeadline(delayMs + 8_000L)
        .build()
      val result = js.schedule(info)
      Timber.tag("KeepAlive").v("scheduleResumeJob, result: $result")
    } catch (e: Exception) {
      Timber.tag("KeepAlive").w(e, "scheduleResumeJob failed")
    }
  }

  fun cancelResumeJob(context: Context) {
    val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
    try {
      js.cancel(RESUME_JOB_ID)
    } catch (e: Exception) {
      Timber.tag("KeepAlive").w(e, "cancelResumeJob failed")
    }
  }
}
