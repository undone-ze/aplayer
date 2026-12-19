package remix.myplayer

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Debug
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.hjq.permissions.XXPermissions
import dagger.hilt.android.HiltAndroidApp
import remix.myplayer.helper.AppMigration
import remix.myplayer.coil.CoverFetcher
import remix.myplayer.coil.CoverInterceptor
import remix.myplayer.coil.CoverUriResolver
import remix.myplayer.coil.EmbeddedFetcher
import remix.myplayer.helper.LanguageHelper.onConfigurationChanged
import remix.myplayer.helper.LanguageHelper.saveSystemCurrentLanguage
import remix.myplayer.helper.LanguageHelper.setApplicationLanguage
import remix.myplayer.helper.LanguageHelper.setLocal
import remix.myplayer.helper.ThirdPartyInitializer
import remix.myplayer.misc.manager.APlayerActivityManager
import remix.myplayer.ui.appshortcuts.DynamicShortcutManager
import remix.myplayer.data.prefs.PrefKeys
import remix.myplayer.BuildConfig
import timber.log.Timber
import javax.inject.Inject

/**
 * Created by Remix on 16-3-16.
 */
@HiltAndroidApp
class App : Application(), SingletonImageLoader.Factory {

  @Inject
  lateinit var appMigration: AppMigration

  @Inject
  lateinit var coverUriResolver: dagger.Lazy<CoverUriResolver>

  override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
    .components {
      add(CoverInterceptor(coverUriResolver.get()))
      add(CoverFetcher.Factory())
      add(EmbeddedFetcher.Factory())
    }
    .build()

  override fun attachBaseContext(base: Context) {
    saveSystemCurrentLanguage()
    super.attachBaseContext(setLocal(base))
  }

  override fun onCreate() {
    super.onCreate()
    context = this

    appMigration.check()
    setUp()

    // AppShortcut
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
      DynamicShortcutManager(this).setUpShortcut()
    }

    // 加载第三方库
    ThirdPartyInitializer.init(this@App)

    // 启动诊断：版本/设备/保活开关，便于日志核对到底装的是哪一版、开关是否生效
    val keepPlaying = getSharedPreferences(PrefKeys.Setting.NAME, MODE_PRIVATE)
      .getBoolean(PrefKeys.Setting.KEEP_PLAYING, true)
    Timber.tag("BootDiagnostics").i(
      "version=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) pkg=${BuildConfig.APPLICATION_ID} " +
        "device=${Build.MANUFACTURER} ${Build.MODEL} display=${Build.DISPLAY} sdk=${Build.VERSION.SDK_INT} " +
        "keepPlayingAfterRemove=$keepPlaying"
    )

    registerActivityLifecycleCallbacks(APlayerActivityManager())

    installCrashLogger()
    logPreviousExitReasons()
    // 主线程卡死会被系统判 ANR 直接杀进程，Java 层不留痕迹；看门狗负责把卡死时的栈写下来
    remix.myplayer.misc.log.MainThreadWatchdog.start(
      remix.myplayer.misc.log.LogFileWriter.getLogDir(this)
    )
  }

  /**
   * 把未捕获异常写到日志目录下的 crash-yyyy-MM-dd.log。
   * 原生日志文件里只能看到 Trace 级输出，Java 崩溃栈默认不会落盘，
   * 出现「未知原因闪退」时无从定位，这里补上。
   */
  private fun installCrashLogger() {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
      try {
        val dir = remix.myplayer.misc.log.LogFileWriter.getLogDir(this)
        dir.mkdirs()
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss,SSS", Locale.US).format(Date())
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        val text = "$stamp CRASH version=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) " +
          "thread=${thread.name} pss=${info.totalPss}KB\n" +
          Log.getStackTraceString(throwable) + "\n\n"
        File(dir, "crash-$day.log").appendText(text)
        // 同时写进当天主日志，「导出诊断日志」一个入口就能拿到
        File(dir, "$day.log").appendText(text)
      } catch (_: Throwable) {
        // 崩溃处理本身失败时不能二次崩溃
      }
      previous?.uncaughtException(thread, throwable)
    }
  }

  /**
   * 读取系统记录的上次进程退出原因（Android 11+）。
   * 进程被 LMK 杀掉、native 崩溃、ANR 都不会产生 Java 栈，
   * 只有这里能说清「到底是怎么没的」。
   */
  private fun logPreviousExitReasons() {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val am = getSystemService(ActivityManager::class.java)
        am.getHistoricalProcessExitReasons(packageName, 0, 6).forEach { info ->
          Timber.tag("ExitInfo").i(
            "reason=${reasonName(info.reason)} status=${info.status} desc=${info.description} " +
              "ts=${info.timestamp} importance=${info.importance} pss=${info.pss} rss=${info.rss}"
          )
        }
      }
      val memInfo = Debug.MemoryInfo()
      Debug.getMemoryInfo(memInfo)
      Timber.tag("MemInfo").i(
        "totalPss=${memInfo.totalPss}KB javaMax=${Runtime.getRuntime().maxMemory() / 1024 / 1024}MB " +
          "javaUsed=${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024 / 1024}MB"
      )
    } catch (e: Exception) {
      Timber.tag("ExitInfo").v("read exit info failed: ${e.message}")
    }
  }

  private fun reasonName(reason: Int): String = when (reason) {
    ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
    ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
    ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
    ApplicationExitInfo.REASON_CRASH -> "CRASH"
    ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
    ApplicationExitInfo.REASON_ANR -> "ANR"
    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
    ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
    ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
    ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
    ApplicationExitInfo.REASON_OTHER -> "OTHER"
    else -> reason.toString()
  }

  private fun setUp() {
    XXPermissions.setCheckMode(false)
    setApplicationLanguage(this)
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    onConfigurationChanged(applicationContext)
  }

  override fun onLowMemory() {
    super.onLowMemory()
    Timber.v("onLowMemory")
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    Timber.v("onTrimMemory, %s", level)
  }

  companion object {

    @JvmStatic
    lateinit var context: App
      private set
  }
}
