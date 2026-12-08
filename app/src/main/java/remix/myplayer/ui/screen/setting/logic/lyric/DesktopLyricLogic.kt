package remix.myplayer.ui.screen.setting.logic.lyric

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import remix.myplayer.R
import remix.myplayer.data.prefs.DesktopLyricPrefs
import remix.myplayer.misc.floatpermission.FloatWindowManager
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.ui.screen.setting.NormalPreference
import remix.myplayer.ui.screen.setting.SwitchPreference
import remix.myplayer.ui.theme.LocalTheme
import remix.myplayer.util.Util
import remix.myplayer.viewmodel.settingViewModel
import remix.myplayer.viewmodel.settings.SettingViewModel

@Composable
fun DesktopLyricLogic() {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  val settingVM = settingViewModel
  val settingState by settingVM.settingsState.collectAsStateWithLifecycle()

  var uiState by remember {
    mutableStateOf(
      DesktopLyricUiState(
        hasPermission = FloatWindowManager.getInstance().checkPermission(context),
        userWantsEnabled = settingState.lyric.desktopLyricEnabled,
        isWaitingForPermission = false
      )
    )
  }

  // 是否真正开启桌面歌词
  val isActuallyEnabled = uiState.userWantsEnabled && uiState.hasPermission

  SwitchPreference(
    title = stringResource(R.string.float_lrc),
    content = stringResource(
      if (isActuallyEnabled) R.string.opened_desktop_lrc
      else R.string.closed_desktop_lrc
    ),
    checked = isActuallyEnabled
  ) { wantsEnabled ->
    uiState = uiState.copy(userWantsEnabled = wantsEnabled)
  }

  LaunchedEffect(uiState.userWantsEnabled, uiState.hasPermission) {
    when {
      // 尝试开启但没有权限
      uiState.userWantsEnabled && !uiState.hasPermission -> {
        requestOverlayPermission(context)
        uiState = uiState.copy(
          userWantsEnabled = false, // 重置用户选择
          isWaitingForPermission = true
        )
      }
      // 保存
      isActuallyEnabled != settingState.lyric.desktopLyricEnabled -> {
        settingVM.setDesktopLyricEnabled(isActuallyEnabled, context as? Activity)
      }
    }
  }

  // 歌词对齐方式：左 / 居中 / 右，改完即时生效到悬浮窗
  AlignPreference(settingVM)

  // 处理悬浮窗权限授予后的逻辑
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        val currentPermission = FloatWindowManager.getInstance().checkPermission(context)

        uiState = uiState.copy(hasPermission = currentPermission)

        // 如果之前在等待权限且现在获得了权限，自动开启
        if (uiState.isWaitingForPermission && currentPermission) {
          uiState = uiState.copy(
            userWantsEnabled = true,
            isWaitingForPermission = false
          )
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }
}

/**
 * 桌面歌词对齐方式选择：左 / 居中 / 右
 */
@Composable
private fun AlignPreference(settingVM: SettingViewModel) {
  val prefs = settingVM.desktopLyricPrefs
  var align by remember { mutableIntStateOf(prefs.align) }
  var showDialog by remember { mutableStateOf(false) }

  NormalPreference(
    title = stringResource(R.string.desktop_lyric_align),
    content = stringResource(alignLabel(align))
  ) { showDialog = true }

  if (showDialog) {
    AlertDialog(
      onDismissRequest = { showDialog = false },
      containerColor = LocalTheme.current.dialogBackground,
      title = {
        Text(
          text = stringResource(R.string.desktop_lyric_align),
          color = LocalTheme.current.textPrimary
        )
      },
      text = {
        Column {
          listOf(
            DesktopLyricPrefs.ALIGN_LEFT,
            DesktopLyricPrefs.ALIGN_CENTER,
            DesktopLyricPrefs.ALIGN_RIGHT
          ).forEach { option ->
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable {
                  align = option
                  prefs.align = option
                  showDialog = false
                }
                .padding(horizontal = 8.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              RadioButton(selected = align == option, onClick = null)
              Spacer(Modifier.width(8.dp))
              Text(
                text = stringResource(alignLabel(option)),
                color = LocalTheme.current.textPrimary
              )
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = { showDialog = false }) {
          Text(stringResource(R.string.cancel), color = LocalTheme.current.primary)
        }
      }
    )
  }
}

private fun alignLabel(align: Int): Int = when (align) {
  DesktopLyricPrefs.ALIGN_LEFT -> R.string.desktop_lyric_align_left
  DesktopLyricPrefs.ALIGN_RIGHT -> R.string.desktop_lyric_align_right
  else -> R.string.desktop_lyric_align_center
}

/**
 * 桌面歌词UI状态
 */
private data class DesktopLyricUiState(
  val hasPermission: Boolean,
  val userWantsEnabled: Boolean,
  val isWaitingForPermission: Boolean
)

/**
 * 请求悬浮窗权限
 */
private fun requestOverlayPermission(context: Context) {
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
      data = "package:${context.packageName}".toUri()
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    Util.startActivitySafely(context, intent)
  }
  MessageNotifier.show(R.string.plz_give_float_permission)
}