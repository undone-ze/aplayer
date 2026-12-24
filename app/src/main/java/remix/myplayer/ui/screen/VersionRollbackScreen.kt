package remix.myplayer.ui.screen

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import remix.myplayer.BuildConfig
import remix.myplayer.R
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.ui.screen.setting.Preference
import remix.myplayer.ui.theme.LocalTheme
import remix.myplayer.ui.widget.common.CommonAppBar
import remix.myplayer.ui.widget.common.TextSecondary
import timber.log.Timber
import java.io.File

/**
 * 版本回退。
 *
 * 内置所有历史版本的下载地址，点一下即下载并调起安装器；降级安装由系统弹窗确认，
 * 因为所有版本同一签名、同一包名（remix.myplayer.debug），歌单/设置/进度都会保留。
 *
 * 另外提供「本地安装 APK」，用于链接失效或手机里已经有安装包的场景。
 */
private data class RollbackEntry(
  val versionName: String,
  val versionCode: Int,
  val note: String,
  val url: String,
)

private val ROLLBACK_ENTRIES = listOf(
  RollbackEntry(
    "2.1.77", 21473,
    "窗口固定整屏宽，换句不再左右跳",
    "https://aka.doubaocdn.com/s/4zf6mVyfQy"
  ),
  RollbackEntry(
    "2.1.76", 21472,
    "换句时歌词不再左右跳（按新宽度落位）",
    "https://aka.doubaocdn.com/s/JWJoi7yrgt"
  ),
  RollbackEntry(
    "2.1.75", 21471,
    "桌面歌词长句不再出屏（宽度锁在屏幕内）",
    "https://aka.doubaocdn.com/s/2jc2PhCnHi"
  ),
  RollbackEntry(
    "2.1.74", 21470,
    "控制面板弹出时歌词保持对齐、横向自由拖动",
    "https://aka.doubaocdn.com/s/f61rUDL4Jk"
  ),
  RollbackEntry(
    "2.1.73", 21469,
    "锁屏控制键重排 + 播放列表、歌词对齐与拖动范围",
    "https://aka.doubaocdn.com/s/EvxRQfkOVh"
  ),
  RollbackEntry(
    "2.1.72", 21468,
    "锁屏进度条可拖动、桌面歌词对齐锚点固定",
    "https://aka.doubaocdn.com/s/UZiplFydF6"
  ),
  RollbackEntry(
    "2.1.71", 21467,
    "桌面歌词水平对齐改用窗口重力",
    "https://aka.doubaocdn.com/s/woTaL6LVJU"
  ),
  RollbackEntry(
    "2.1.70", 21466,
    "桌面歌词双向拖动、控制面板还原、锁屏键非等间距",
    "https://aka.doubaocdn.com/s/mhR46cdCAV"
  ),
  RollbackEntry(
    "2.1.69", 21465,
    "桌面歌词对齐按窗口定位（控制面板曾被改成紧凑排布）",
    "https://aka.doubaocdn.com/s/YRUTUpKfIn"
  ),
  RollbackEntry(
    "2.1.68", 21464,
    "修复进度保存跨线程读 ExoPlayer 导致的闪退",
    "https://aka.doubaocdn.com/s/VWs8CVHDVS"
  ),
  RollbackEntry(
    "2.1.67", 21463,
    "媒体会话队列瘦身到当前曲目附近",
    "https://aka.doubaocdn.com/s/alGNKzrYix"
  ),
  RollbackEntry(
    "2.1.66", 21462,
    "媒体会话封面降尺寸与兜底、封面请求限流",
    "https://aka.doubaocdn.com/s/jymuAuCmSt"
  ),
  RollbackEntry(
    "2.1.65", 21461,
    "诊断日志内联（导出单文件即可看到崩溃与卡死栈）",
    "https://aka.doubaocdn.com/s/zstALI8SbZ"
  ),
  RollbackEntry(
    "2.1.64", 21460,
    "主线程看门狗（阻塞栈落盘）",
    "https://aka.doubaocdn.com/s/CLginwDuTQ"
  ),
  RollbackEntry(
    "2.1.63", 21459,
    "闪退诊断（上次退出原因 + 未捕获异常落盘）",
    "https://aka.doubaocdn.com/s/Frl5ziXPp7"
  ),
  RollbackEntry(
    "2.1.62", 21458,
    "应用内更新（基于仓库 latest.json）",
    "https://aka.doubaocdn.com/s/hXm0PmUzaH"
  ),
  RollbackEntry(
    "2.1.61", 21457,
    "播放页右侧边缘右滑开设置抽屉（后已取消）",
    "https://aka.doubaocdn.com/s/U1lkvJq2BV"
  ),
  RollbackEntry(
    "2.1.60", 21456,
    "锁屏右滑关闭优化（后已取消该改动）",
    "https://aka.doubaocdn.com/s/liywpEIEVu"
  ),
  RollbackEntry(
    "2.1.59", 21455,
    "锁屏歌词可点跳转、行数可选全部、播放模式键",
    "https://aka.doubaocdn.com/s/Jf3gmYlJDs"
  ),
  RollbackEntry(
    "2.1.58", 21454,
    "自定义锁屏可调菜单（背景/封面/强调色/对齐）",
    "https://aka.doubaocdn.com/s/5RJr6qiliW"
  ),
  RollbackEntry(
    "2.1.57", 21453,
    "锁屏四样式真正差异化重做 + 版本回退补齐",
    "https://aka.doubaocdn.com/s/wxMWqkVnAp"
  ),
  RollbackEntry(
    "2.1.56", 21452,
    "桌面歌词悬浮窗宽度跟随内容 + 支持左右拖动",
    "https://aka.doubaocdn.com/s/FOvIUMkg4g"
  ),
  RollbackEntry(
    "2.1.55", 21451,
    "播放页歌词点击热区收窄到歌词列",
    "https://aka.doubaocdn.com/s/gIncztuNLY"
  ),
  RollbackEntry(
    "2.1.54", 21450,
    "锁屏四样式（酷狗/网易云/QQ/自定义）",
    "https://aka.doubaocdn.com/s/S7yrd1nwBf"
  ),
  RollbackEntry(
    "2.1.53", 21449,
    "锁屏基础样式优化（白色矢量键/圆角封面/背景不拉伸）",
    "https://aka.doubaocdn.com/s/Rk2lGOReVk"
  ),
  RollbackEntry(
    "2.1.52", 21448,
    "划掉后台续播不再覆盖手动暂停",
    "https://aka.doubaocdn.com/s/fEmsuGKFYq"
  ),
  RollbackEntry(
    "2.1.51", 21447,
    "启动诊断日志（版本/机型/保活开关）",
    "https://aka.doubaocdn.com/s/CEcJenVfwK"
  ),
  RollbackEntry(
    "2.1.50", 21446,
    "前台服务状态竞态修复",
    "https://aka.doubaocdn.com/s/9ENeqOeu8X"
  ),
  RollbackEntry(
    "2.1.49", 21445,
    "诊断日志导出 + 续播加固",
    "https://aka.doubaocdn.com/s/rFkPenNDl7"
  ),
  RollbackEntry(
    "2.1.48", 21444,
    "前台服务进入加固",
    "https://aka.doubaocdn.com/s/0ScLFoHU68"
  ),
  RollbackEntry(
    "2.1.47", 21443,
    "划掉后台续播闹钟兜底",
    "https://aka.doubaocdn.com/s/AscANMlyvC"
  ),
  RollbackEntry(
    "2.1.46", 21442,
    "划掉后台续播加固",
    "https://aka.doubaocdn.com/s/avjclY8JUc"
  ),
  RollbackEntry(
    "2.1.45", 21441,
    "划掉最近任务后继续播放",
    "https://aka.doubaocdn.com/s/J9FkuV71Uq"
  ),
  RollbackEntry(
    "2.1.11", 21407,
    "硬解兼容修复（24/32bit PCM）+ 均衡器真正生效 + .lrc 歌词导入",
    "https://aka.doubaocdn.com/s/vSyHKpl2ef"
  ),
  RollbackEntry(
    "2.1.10", 21406,
    "软件均衡器（仅 16bit/float）+ .lrc 歌词导入（硬解可能报错）",
    "https://aka.doubaocdn.com/s/TYc2uhlTQ3"
  ),
  RollbackEntry(
    "2.1.9", 21405,
    "倍速即时生效、免确认免回滚",
    "https://aka.doubaocdn.com/s/kQpfaEw6ED"
  ),
  RollbackEntry(
    "2.1.8", 21404,
    "双轨交叉淡化（切歌重叠）",
    "https://aka.doubaocdn.com/s/CQfcsAJnsF"
  ),
  RollbackEntry(
    "2.1.7", 21403,
    "倍速网格 + 渐变增强 + 下一首显示修复 + 歌词 ±0.1s",
    "https://aka.doubaocdn.com/s/GGakYUhz6I"
  ),
  RollbackEntry(
    "2.1.6", 21402,
    "渐变强度可调 + 倍速 UI 还原",
    "https://aka.doubaocdn.com/s/wShJQRN1VM"
  ),
  RollbackEntry(
    "2.1.5", 21401,
    "渐变修复（不受系统动画缩放影响）",
    "https://aka.doubaocdn.com/s/RHUyfXU6X8"
  ),
  RollbackEntry(
    "2.1.4", 21400,
    "切歌渐变（手动+自动）+ 均衡器修复 + 预设",
    "https://aka.doubaocdn.com/s/vBuJxcWPb3"
  )
)

private fun rollbackDir(): File {
  val dir = File(
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
    "APlayer"
  )
  if (!dir.exists()) dir.mkdirs()
  return dir
}

private fun rollbackFile(entry: RollbackEntry): File {
  return File(rollbackDir(), "APlayer-${entry.versionName}.apk")
}

/** 直接调起系统安装器；未授权「安装未知应用」时先跳到授权页 */
private fun installApk(context: Context, file: File): Boolean {
  if (!file.exists() || file.length() <= 0L) {
    Toast.makeText(context, "安装包不存在，请重新下载", Toast.LENGTH_SHORT).show()
    return false
  }
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
    !context.packageManager.canRequestPackageInstalls()
  ) {
    Toast.makeText(context, "请先允许安装未知来源应用，返回后再点一次", Toast.LENGTH_LONG).show()
    runCatching {
      context.startActivity(
        Intent(
          Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
          "package:${context.packageName}".toUri()
        )
      )
    }
    return false
  }
  return runCatching {
    val uri = FileProvider.getUriForFile(
      context,
      "${context.packageName}.fileprovider",
      file
    )
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, "application/vnd.android.package-archive")
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
    true
  }.getOrElse {
    Timber.w(it, "install apk failed")
    Toast.makeText(context, "无法调起安装器：${it.message}", Toast.LENGTH_LONG).show()
    false
  }
}

@Composable
fun VersionRollbackScreen() {
  val context = LocalContext.current
  val currentCode = BuildConfig.VERSION_CODE
  val downloadingId = remember { mutableStateOf(-1L) }
  val pendingFile = remember { mutableStateOf<File?>(null) }

  // 下载完成 → 自动拉起安装器
  DisposableEffect(Unit) {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id != downloadingId.value) return
        downloadingId.value = -1L
        val file = pendingFile.value ?: return
        if (file.exists() && file.length() > 0L) {
          installApk(ctx, file)
        } else {
          Toast.makeText(ctx, "下载失败，请改用本地安装", Toast.LENGTH_LONG).show()
        }
      }
    }
    ContextCompat.registerReceiver(
      context,
      receiver,
      IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
      ContextCompat.RECEIVER_EXPORTED
    )
    onDispose {
      runCatching { context.unregisterReceiver(receiver) }
    }
  }

  // 本地选择 APK 安装
  val localApkLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument()
  ) { uri: Uri? ->
    if (uri == null) return@rememberLauncherForActivityResult
    runCatching {
      val target = File(context.cacheDir, "rollback_local.apk")
      context.contentResolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { output -> input.copyTo(output) }
      }
      installApk(context, target)
    }.onFailure {
      Toast.makeText(context, "读取文件失败：${it.message}", Toast.LENGTH_LONG).show()
    }
  }

  Scaffold(
    contentWindowInsets = WindowInsets.systemBars,
    topBar = { CommonAppBar(title = "版本回退", actions = emptyList()) },
    containerColor = LocalTheme.current.mainBackground,
  ) { contentPadding ->
    LazyColumn(
      modifier = Modifier
        .padding(contentPadding)
        .fillMaxSize()
    ) {
      item {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
          TextSecondary(
            "当前版本：${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）" +
              "\n\n点任意历史版本即可下载并安装。所有版本同包名同签名，覆盖安装后歌单、设置、播放进度都会保留。首次使用需允许「安装未知应用」。",
            fontSize = 13.sp,
            maxLine = Int.MAX_VALUE
          )
        }
      }

      items(ROLLBACK_ENTRIES) { entry ->
        val isCurrent = entry.versionCode == currentCode
        Preference(
          onClick = click@{
            if (isCurrent) {
              Toast.makeText(context, "当前已是该版本", Toast.LENGTH_SHORT).show()
              return@click
            }
            val existing = rollbackFile(entry)
            if (existing.exists() && existing.length() > 0L) {
              installApk(context, existing)
              return@click
            }
            runCatching {
              val request = DownloadManager.Request(entry.url.toUri())
                .setTitle("APlayer ${entry.versionName}")
                .setDescription("正在下载历史版本")
                .setNotificationVisibility(
                  DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                .setDestinationInExternalPublicDir(
                  Environment.DIRECTORY_DOWNLOADS,
                  "APlayer/APlayer-${entry.versionName}.apk"
                )
                .setMimeType("application/vnd.android.package-archive")
              val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
              pendingFile.value = rollbackFile(entry)
              downloadingId.value = dm.enqueue(request)
              Toast.makeText(context, "开始下载 ${entry.versionName}，完成后自动安装", Toast.LENGTH_SHORT).show()
            }.onFailure {
              Toast.makeText(context, "下载失败：${it.message}", Toast.LENGTH_LONG).show()
            }
          },
          title = "v${entry.versionName}" + if (isCurrent) "（当前版本）" else "",
          content = entry.note,
          trailing = {
            Icon(
              painter = painterResource(R.drawable.ic_navigate_next_white_24dp),
              contentDescription = null,
              tint = LocalTheme.current.secondary
            )
          }
        )
      }

      item {
        Preference(
          onClick = {
            localApkLauncher.launch(
              arrayOf(
                "application/vnd.android.package-archive",
                "application/octet-stream"
              )
            )
          },
          title = "从本地安装 APK",
          content = "链接失效或手机里已有安装包时，直接选择文件安装",
          trailing = {
            Icon(
              painter = painterResource(R.drawable.ic_navigate_next_white_24dp),
              contentDescription = null,
              tint = LocalTheme.current.secondary
            )
          }
        )
      }
    }
  }
}
