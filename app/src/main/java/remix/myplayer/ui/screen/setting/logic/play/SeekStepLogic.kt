package remix.myplayer.ui.screen.setting.logic.play

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import remix.myplayer.R
import remix.myplayer.data.prefs.SettingPrefs
import remix.myplayer.ui.dialog.NormalDialog
import remix.myplayer.ui.dialog.rememberDialogState
import remix.myplayer.ui.screen.setting.NormalPreference
import remix.myplayer.ui.theme.LocalTheme
import remix.myplayer.ui.widget.common.LineSlider
import remix.myplayer.ui.widget.common.TextPrimary
import remix.myplayer.ui.widget.common.defaultLineSliderProperties
import remix.myplayer.viewmodel.settingViewModel
import kotlin.math.roundToInt

private val seekStepSliderSteps =
  (SettingPrefs.SEEK_STEP_SECONDS_MAX - SettingPrefs.SEEK_STEP_SECONDS_MIN) - 1

@Composable
fun SeekStepLogic() {
  val settingVM = settingViewModel
  val settingState = settingVM.settingsState.collectAsStateWithLifecycle()
  val step = settingState.value.play.seekStepSeconds.coerceIn(
    SettingPrefs.SEEK_STEP_SECONDS_MIN,
    SettingPrefs.SEEK_STEP_SECONDS_MAX
  )
  val dialogState = rememberDialogState(false)
  var selected by remember { mutableIntStateOf(step) }

  NormalPreference(
    title = stringResource(R.string.play_seek_step),
    content = stringResource(R.string.play_seek_step_value, step)
  ) {
    selected = step
    dialogState.show()
  }

  NormalDialog(
    dialogState = dialogState,
    titleRes = R.string.play_seek_step,
    positiveRes = R.string.confirm,
    onPositive = {
      settingVM.setSeekStepSeconds(selected)
    },
    neutralRes = R.string.reset,
    onNeutral = {
      selected = SettingPrefs.SEEK_STEP_SECONDS_DEFAULT
    },
    negativeRes = R.string.cancel,
    custom = {
      SeekStepSelector(selected) {
        selected = it.coerceIn(
          SettingPrefs.SEEK_STEP_SECONDS_MIN,
          SettingPrefs.SEEK_STEP_SECONDS_MAX
        )
      }
    }
  )
}

@Composable
private fun SeekStepSelector(step: Int, onValueChange: (Int) -> Unit) {
  val theme = LocalTheme.current

  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      TextPrimary(
        text = stringResource(R.string.play_seek_step_preview, step),
        fontSize = 16.sp
      )
      TextPrimary(
        text = stringResource(R.string.play_seek_step_value, step),
        fontSize = 14.sp,
        color = theme.primary
      )
    }

    LineSlider(
      modifier = Modifier
        .fillMaxWidth()
        .height(32.dp),
      value = step.toFloat(),
      onValueChange = {
        val rounded = it.roundToInt()
        if (rounded != step) {
          onValueChange(rounded)
        }
      },
      valueRange = SettingPrefs.SEEK_STEP_SECONDS_MIN.toFloat()..
        SettingPrefs.SEEK_STEP_SECONDS_MAX.toFloat(),
      steps = seekStepSliderSteps,
      properties = defaultLineSliderProperties.copy(
        trackProgressColor = theme.primary,
        thumbColor = theme.primary
      )
    )
  }
}
