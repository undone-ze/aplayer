package remix.myplayer.ui.screen.setting.logic.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import remix.myplayer.R
import remix.myplayer.data.prefs.SettingPrefs
import remix.myplayer.ui.dialog.ItemsCallbackSingleChoice
import remix.myplayer.ui.dialog.NormalDialog
import remix.myplayer.ui.dialog.rememberDialogState
import remix.myplayer.ui.screen.setting.NormalPreference
import remix.myplayer.viewmodel.settingViewModel

private val itemRes = listOf(
  R.string.aplayer_lockscreen,
  R.string.system_lockscreen,
  R.string.close
)

private val styleItemRes = listOf(
  R.string.kugou_classic,
  R.string.netease_classic,
  R.string.qq_music_classic,
  R.string.custom_style
)

@Composable
fun LockScreenLogic() {
  val settingVM = settingViewModel
  val settingState by settingVM.settingsState.collectAsStateWithLifecycle()

  val select = settingState.common.lockScreen
  val selectStyle = settingState.common.lockScreenStyle

  val lockScreenState = rememberDialogState(false)
  NormalPreference(
    stringResource(R.string.lockscreen_show), content = stringResource(
      when (select) {
        SettingPrefs.LOCKSCREEN_APLAYER -> R.string.aplayer_lockscreen_tip
        SettingPrefs.LOCKSCREEN_SYSTEM -> R.string.system_lockscreen_tip
        else -> R.string.lockscreen_off_tip
      }
    )
  ) {
    lockScreenState.show()
  }

  NormalDialog(
    dialogState = lockScreenState,
    titleRes = R.string.lockscreen_show,
    positiveRes = null,
    negativeRes = null,
    itemRes = itemRes,
    itemsCallbackSingleChoice = ItemsCallbackSingleChoice(select) {
      if (select == it) {
        return@ItemsCallbackSingleChoice
      }
      settingVM.setLockScreen(it)
    }
  )

  // 仅 APlayer 锁屏下选择具体样式
  if (select == SettingPrefs.LOCKSCREEN_APLAYER) {
    val styleState = rememberDialogState(false)
    NormalPreference(
      stringResource(R.string.lockscreen_style),
      content = stringResource(styleItemRes[selectStyle.coerceIn(0, styleItemRes.lastIndex)])
    ) {
      styleState.show()
    }

    NormalDialog(
      dialogState = styleState,
      titleRes = R.string.lockscreen_style,
      positiveRes = null,
      negativeRes = null,
      itemRes = styleItemRes,
      itemsCallbackSingleChoice = ItemsCallbackSingleChoice(selectStyle) {
        if (selectStyle == it) {
          return@ItemsCallbackSingleChoice
        }
        settingVM.setLockScreenStyle(it)
      }
    )
  }
}