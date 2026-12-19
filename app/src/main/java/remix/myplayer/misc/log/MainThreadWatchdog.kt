package remix.myplayer.misc.log

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 主线程看门狗。
 *
 * 目的是抓「进程被系统静默杀掉」这类问题：主线程一旦阻塞超过阈值，系统会判 ANR
 * 并直接结束进程，此时 Java 层既没有异常也没有堆栈，事后无从定位。
 * 这里用一条后台线程持续给主线程投递心跳，心跳迟到就说明主线程被卡住，
 * 立刻把主线程当时的调用栈写到 mainblock-日期.log。
 * 写文件走同步 IO，不经过 LogFileWriter 的队列，避免自身被卡住。
 */
object MainThreadWatchdog {

  private const val THRESHOLD_MS = 2000L
  private const val CHECK_INTERVAL_MS = 400L
  private const val DUMP_COOLDOWN_MS = 1500L

  private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss,SSS", Locale.US)
  private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
  private val handler = Handler(Looper.getMainLooper())

  @Volatile
  private var lastTick = 0L

  @Volatile
  private var lastDumpAt = 0L

  private var logDir: File? = null

  fun start(logDir: File?) {
    this.logDir = logDir
    lastTick = SystemClock.elapsedRealtime()

    val beat = object : Runnable {
      override fun run() {
        lastTick = SystemClock.elapsedRealtime()
        handler.postDelayed(this, CHECK_INTERVAL_MS)
      }
    }
    handler.post(beat)

    Thread({
      while (true) {
        try {
          Thread.sleep(CHECK_INTERVAL_MS)
        } catch (_: InterruptedException) {
          return@Thread
        }
        val idle = SystemClock.elapsedRealtime() - lastTick
        if (idle >= THRESHOLD_MS) {
          dumpMainStack(idle)
        }
      }
    }, "MainThreadWatchdog").apply { isDaemon = true }.start()
  }

  private fun dumpMainStack(idle: Long) {
    val now = SystemClock.elapsedRealtime()
    if (now - lastDumpAt < DUMP_COOLDOWN_MS) return
    lastDumpAt = now

    try {
      val dir = logDir ?: return
      dir.mkdirs()
      val main = Looper.getMainLooper().thread
      val builder = StringBuilder(1024)
      builder.append(stamp.format(Date()))
        .append(" MAIN_BLOCKED idle=").append(idle).append("ms\n")
      main.stackTrace.forEach { builder.append("    at ").append(it).append('\n') }
      builder.append('\n')
      val text = builder.toString()
      File(dir, "mainblock-${dayFormat.format(Date())}.log").appendText(text)
      // 同时追加进当天主日志，保证「导出诊断日志」这一个入口就能把卡死栈带出来
      File(dir, "${dayFormat.format(Date())}.log").appendText(text)
    } catch (_: Throwable) {
      // 看门狗自身不能抛
    }
  }
}
