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

    // 歌词显示行数：所有样式通用
    ChoicePreference(
      titleRes = R.string.lock_screen_lyric,
      itemRes = lockLyricRes,
      selected = settingState.common.lockScreenLyric,
      onSelect = settingVM::setLockScreenLyric
    )

    // 仅「自定义」样式下提供其余可调项
    if (selectStyle == SettingPrefs.LOCKSCREEN_STYLE_CUSTOM) {
      ChoicePreference(
        titleRes = R.string.lock_custom_bg,
        itemRes = customBgRes,
        selected = settingState.common.lockCustomBg,
        onSelect = settingVM::setLockCustomBg
      )
      ChoicePreference(
        titleRes = R.string.lock_custom_cover,
        itemRes = customCoverRes,
        selected = settingState.common.lockCustomCover,
        onSelect = settingVM::setLockCustomCover
      )
      ChoicePreference(
        titleRes = R.string.lock_custom_accent,
        itemRes = customAccentRes,
        selected = settingState.common.lockCustomAccent,
        onSelect = settingVM::setLockCustomAccent
      )
      ChoicePreference(
        titleRes = R.string.lock_custom_align,
        itemRes = customAlignRes,
        selected = settingState.common.lockCustomAlign,
        onSelect = settingVM::setLockCustomAlign
      )
    }
  }
}

private val customBgRes = listOf(
  R.string.lock_bg_blur,
  R.string.lock_bg_solid,
  R.string.lock_bg_gradient
)

private val customCoverRes = listOf(
  R.string.lock_cover_round,
  R.string.lock_cover_circle,
  R.string.lock_cover_card,
  R.string.lock_cover_none
)

private val customAccentRes = listOf(
  R.string.lock_accent_theme,
  R.string.lock_accent_white,
  R.string.lock_accent_cyan,
  R.string.lock_accent_orange
)

private val lockLyricRes = listOf(
  R.string.lock_lyric_one,
  R.string.lock_lyric_two,
  R.string.lock_lyric_all,
  R.string.lock_lyric_none
)

private val customAlignRes = listOf(
  R.string.lock_align_center,
  R.string.lock_align_left,
  R.string.lock_align_right
)

/** 单选设置项：标题 + 当前值摘要，点击弹单选列表 */
@Composable
private fun ChoicePreference(
  titleRes: Int,
  itemRes: List<Int>,
  selected: Int,
  onSelect: (Int) -> Unit
) {
  val dialogState = rememberDialogState(false)
  val index = selected.coerceIn(0, itemRes.lastIndex)
  NormalPreference(stringResource(titleRes), content = stringResource(itemRes[index])) {
    dialogState.show()
  }
  NormalDialog(
    dialogState = dialogState,
    titleRes = titleRes,
    positiveRes = null,
    negativeRes = null,
    itemRes = itemRes,
    itemsCallbackSingleChoice = ItemsCallbackSingleChoice(index) {
      if (index != it) {
        onSelect(it)
      }
    }
  )
}