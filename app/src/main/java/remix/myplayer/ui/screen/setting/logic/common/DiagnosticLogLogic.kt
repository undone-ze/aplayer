package remix.myplayer.ui.screen.setting.logic.common

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import remix.myplayer.R
import remix.myplayer.misc.log.LogFileWriter
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.ui.screen.setting.NormalPreference

/**
 * 导出诊断日志：把最新一份日志通过分享面板发出去（发给豆包/微信/文件管理均可）。
 * 主要用于排查「划掉后台后播放被中断」这类需要看运行日志的问题。
 */
@Composable
fun DiagnosticLogLogic() {
  val context = LocalContext.current

  NormalPreference(
    stringResource(R.string.export_diagnostic_log),
    stringResource(R.string.export_diagnostic_log_tip)
  ) {
    val file = LogFileWriter.latestLogFile(context)
    if (file == null) {
      MessageNotifier.show(R.string.diagnostic_log_empty)
      return@NormalPreference
    }

    val uri = FileProvider.getUriForFile(
      context,
      "${context.packageName}.fileprovider",
      file
    )
    val share = Intent(Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(Intent.EXTRA_STREAM, uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(share, context.getString(R.string.export_diagnostic_log)))
  }
}
