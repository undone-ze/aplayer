package remix.myplayer.ui.screen.setting.logic.play

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import remix.myplayer.ui.widget.common.TextSecondary
import remix.myplayer.ui.widget.common.defaultLineSliderProperties
import remix.myplayer.viewmodel.settingViewModel
import java.util.Locale
import kotlin.math.roundToInt

private val crossFadeScaleSteps =
  ((SettingPrefs.CROSS_FADE_SCALE_MAX - SettingPrefs.CROSS_FADE_SCALE_MIN) / 0.1f).roundToInt() - 1

@Composable
fun CrossFadeStrengthLogic() {
  val settingVM = settingViewModel
  val settingState = settingVM.settingsState.collectAsStateWithLifecycle()
  val scale = SettingPrefs.normalizeCrossFadeScale(settingState.value.play.crossFadeScale)
  val dialogState = rememberDialogState(false)
  var selectedScale by remember { mutableFloatStateOf(scale) }

  NormalPreference(
    title = stringResource(R.string.play_cross_fade_strength),
    content = formatCrossFadeScale(scale)
  ) {
    selectedScale = scale
    dialogState.show()
  }

  NormalDialog(
    dialogState = dialogState,
    titleRes = R.string.play_cross_fade_strength,
    positiveRes = R.string.confirm,
    onPositive = {
      settingVM.setCrossFadeScale(selectedScale)
    },
    neutralRes = R.string.reset,
    onNeutral = {
      selectedScale = SettingPrefs.CROSS_FADE_SCALE_DEFAULT
    },
    negativeRes = R.string.cancel,
    custom = {
      CrossFadeScaleSelector(scale = selectedScale, onValueChange = {
        selectedScale = SettingPrefs.normalizeCrossFadeScale(it)
      })
    }
  )
}

@Composable
private fun CrossFadeScaleSelector(scale: Float, onValueChange: (Float) -> Unit) {
  val theme = LocalTheme.current
  val normalized = SettingPrefs.normalizeCrossFadeScale(scale)

  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      TextPrimary(text = stringResource(R.string.play_cross_fade_strength_value), fontSize = 16.sp)
      TextPrimary(text = formatCrossFadeScale(normalized), fontSize = 14.sp, color = theme.primary)
    }

    TextSecondary(
      text = stringResource(
        R.string.play_cross_fade_strength_preview,
        (420f * normalized).roundToInt(),
        (650f * normalized).roundToInt()
      ),
      fontSize = 12.sp
    )

    LineSlider(
      modifier = Modifier
        .fillMaxWidth()
        .height(32.dp),
      value = normalized,
      onValueChange = onValueChange,
      valueRange = SettingPrefs.CROSS_FADE_SCALE_MIN..SettingPrefs.CROSS_FADE_SCALE_MAX,
      steps = crossFadeScaleSteps,
      properties = defaultLineSliderProperties.copy(
        trackProgressColor = theme.primary,
        thumbColor = theme.primary
      )
    )
  }
}

private fun formatCrossFadeScale(scale: Float): String {
  return String.format(
    Locale.getDefault(),
    "%.1f×",
    SettingPrefs.normalizeCrossFadeScale(scale)
  )
}
