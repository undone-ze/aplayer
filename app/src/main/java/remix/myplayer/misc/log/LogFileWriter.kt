package remix.myplayer.misc.log

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogFileWriter {

  private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
  private val logChannel = Channel<LogEntry>(capacity = Channel.UNLIMITED)
  private var logDir: File? = null

  private val logTimeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss,SSS", Locale.US)
  private val fileNameFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
  private val logFileNameRegex = Regex("\\d{4}-\\d{2}-\\d{2}\\.log")

  private const val MAX_KEEP_DAYS = 30
  private const val LOG_FOLDER_NAME = "logs"

  fun init(context: Context) {
    logDir = getLogDir(context)

    if (logDir?.exists() == false) {
      logDir?.mkdirs()
    }

    // 同步写一条启动头，保证目录下立刻就有当天的日志文件，避免用户看到空目录。
    val bootFile = File(logDir ?: return, fileNameFormat.format(Date()))
    try {
      FileWriter(bootFile, true).use {
        it.append("${logTimeFormat.format(Date())} BOOT LogFileWriter init, dir=${logDir?.absolutePath}\n")
      }
    } catch (e: Exception) {
      Log.e("LogFileWritter", "bootstrap log failed", e)
    }

    scope.launch {
      cleanOldLogs()
      for (entry in logChannel) {
        writeLog(entry)
      }
    }
  }

  fun getLogDir(context: Context): File {
    // 固定优先写应用私有外部目录（files/logs，可被 FileProvider 分享），
    // 再退到内部私有目录；不再优先写公共下载目录——scoped storage 下
    // 公共目录直接 File 写入会静默失败，导致日志哪儿都落不下来。
    val extDir = context.getExternalFilesDir(null)?.let { File(it, LOG_FOLDER_NAME) }
    val internalDir = File(context.filesDir, LOG_FOLDER_NAME)

    for (candidate in listOf(extDir, internalDir)) {
      if (candidate == null) continue
      try {
        if (!candidate.exists()) candidate.mkdirs()
        if (candidate.canWrite()) return candidate
      } catch (_: Exception) {
      }
    }
    return internalDir
  }

  /** 最新一份日志文件，没有则返回 null */
  fun latestLogFile(context: Context): File? {
    val dir = getLogDir(context)
    return dir.listFiles { _, name -> name.endsWith(".log") }
      ?.maxByOrNull { it.lastModified() }
  }

  fun log(priority: Int, tag: String?, message: String, t: Throwable? = null) {
    logChannel.trySend(
      LogEntry(
        timestamp = System.currentTimeMillis(),
        priority = priority,
        tag = tag,
        message = message,
        threadName = Thread.currentThread().name,
        threadId = Thread.currentThread().id
      )
    )
  }

  private fun writeLog(entry: LogEntry) {
    val dir = logDir ?: return
    if (!dir.exists()) dir.mkdirs()

    val dateStr = fileNameFormat.format(Date(entry.timestamp))
    val fileName = "$dateStr.log"
    val file = File(dir, fileName)

    try {
      FileWriter(file, true).use { writer ->
        val timeStr = logTimeFormat.format(Date(entry.timestamp))
        val relativeTime = entry.timestamp - START_TIME
        val relativeTimeStr = String.format(Locale.US, "%-10d", relativeTime)

        val levelStr = String.format(Locale.US, "%-6s", getLevelString(entry.priority))

        val tagStr = String.format(Locale.US, "[%-23.23s]", entry.tag ?: "App")

        val line =
          "$timeStr $relativeTimeStr $levelStr $tagStr: [${entry.threadName}] ${entry.message}\n"
        writer.append(line)
      }
    } catch (e: Exception) {
      Log.e("LogFileWritter", "Failed to write log to file", e)
    }
  }

  private val START_TIME = System.currentTimeMillis()

  private fun cleanOldLogs() {
    val dir = logDir ?: return
    if (!dir.exists()) return

    val files = dir.listFiles { _, name -> logFileNameRegex.matches(name) } ?: return
    if (files.size <= MAX_KEEP_DAYS) return

    files.sortBy { it.name }

    val filesToDelete = files.take(files.size - MAX_KEEP_DAYS)
    filesToDelete.forEach {
      try {
        it.delete()
      } catch (ignore: Exception) {
      }
    }
  }

  private fun getLevelString(priority: Int): String {
    return when (priority) {
      Log.VERBOSE -> "TRACE"
      Log.DEBUG -> "DEBUG"
      Log.INFO -> "INFO"
      Log.WARN -> "WARN"
      Log.ERROR -> "ERROR"
      Log.ASSERT -> "ASSERT"
      else -> "UNKNOWN"
    }
  }

  private data class LogEntry(
    val timestamp: Long,
    val priority: Int,
    val tag: String?,
    val message: String,
    val threadName: String,
    val threadId: Long
  )
}
