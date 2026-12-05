package remix.myplayer.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import timber.log.Timber
import java.io.File

/**
 * 版本回退保护。
 *
 * 应用内可以自由回退到任何历史版本，但 SQLite 的 user_version 只会随着新版本被抬高：
 * 用新版打开过数据库之后，旧版 APK 启动时会被 SQLite 判定为 downgrade，
 * Room 找不到对应的降级迁移就会直接抛异常，表现为"回退后一打开就闪退"。
 *
 * 这里在 Room 建库之前先看一眼实际 user_version，如果比当前代码期望的版本高，
 * 就先把整个库文件（含 -wal / -shm）备份一份，再把 user_version 拉回当前版本。
 * 旧代码只访问它自己认识的表和列，因此"只增表/只增列"的演进可以安全回退。
 *
 * 注意：如果以后出现删列、改列名、改类型这种不向后兼容的变更，不能只靠拉版本号，
 * 必须在这里加白名单判断（或禁止回退到那个版本），否则旧代码查不存在的列会崩。
 */
internal object DbDowngradeGuard {

  fun normalize(context: Context, dbName: String, targetVersion: Int) {
    try {
      val dbFile = context.getDatabasePath(dbName)
      if (!dbFile.exists() || dbFile.length() == 0L) return

      SQLiteDatabase.openDatabase(
        dbFile.absolutePath,
        null,
        SQLiteDatabase.OPEN_READWRITE
      ).use { db ->
        val current = db.version
        if (current <= targetVersion) return
        Timber.w("数据库版本 $current 高于应用期望的 $targetVersion，判定为版本回退，准备降版")
        backup(context, dbFile, current)
        db.version = targetVersion
        Timber.w("已把 user_version 从 $current 调整为 $targetVersion，旧版本可正常打开")
      }
    } catch (t: Throwable) {
      // 读不了版本号时直接放行，交给 Room 按原逻辑处理
      Timber.w(t, "归一化数据库版本失败，忽略")
    }
  }

  private fun backup(context: Context, dbFile: File, oldVersion: Int) {
    try {
      val dir = File(context.filesDir, "db_backup")
      if (!dir.exists()) dir.mkdirs()
      val stamp = System.currentTimeMillis()
      val target = File(dir, "${dbFile.name}.v$oldVersion.$stamp.bak")
      dbFile.copyTo(target, overwrite = true)

      // WAL 模式下未合并的事务在 -wal 里，一起备份才完整
      listOf("-wal", "-shm").forEach { suffix ->
        val side = File(dbFile.parentFile, dbFile.name + suffix)
        if (side.exists()) {
          side.copyTo(File(dir, "${target.name}$suffix"), overwrite = true)
        }
      }
      Timber.w("回退前数据库已备份：${target.absolutePath}")
    } catch (t: Throwable) {
      Timber.w(t, "备份数据库失败")
    }
  }
}
