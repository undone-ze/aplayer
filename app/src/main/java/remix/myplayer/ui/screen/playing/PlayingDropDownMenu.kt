package remix.myplayer.ui.screen.playing

import android.content.Context
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import remix.myplayer.R
import remix.myplayer.data.model.audio.Song
import remix.myplayer.data.model.misc.LyricOrder
import remix.myplayer.data.prefs.LyricPrefs
import remix.myplayer.data.prefs.delegate
import remix.myplayer.helper.EQHelper
import remix.myplayer.lyric.LyricManager.Companion.ACTION_LYRIC
import remix.myplayer.lyric.LyricManager.Companion.CHANGE_LYRIC
import remix.myplayer.lyric.LyricManager.Companion.EXTRA_LYRIC
import remix.myplayer.lyric.LyricManager.Companion.EXTRA_LYRIC_URI
import remix.myplayer.lyric.LyricManager.Companion.SHOW_OFFSET_PANEL
import remix.myplayer.lyric.LyricSearcher
import remix.myplayer.ui.activity.base.BaseActivity
import remix.myplayer.ui.dialog.DialogState
import remix.myplayer.ui.dialog.InputDialog
import remix.myplayer.ui.dialog.NormalDialog
import remix.myplayer.ui.dialog.rememberDialogState
import remix.myplayer.ui.nav.LocalNavController
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.ui.nav.RouteEq
import remix.myplayer.ui.nav.RouteTagEdit
import remix.myplayer.ui.nav.albumDetailRoute
import remix.myplayer.ui.nav.artistDetailRoute
import remix.myplayer.ui.nav.openSongLibraryDetail
import remix.myplayer.ui.theme.LocalTheme
import remix.myplayer.ui.widget.common.LineSlider
import remix.myplayer.ui.widget.popup.ManualWeightDialog
import remix.myplayer.ui.widget.common.TextPrimary
import remix.myplayer.ui.widget.common.TextSecondary
import remix.myplayer.util.ext.clickWithRipple
import remix.myplayer.util.Util.sendLocalBroadcast
import remix.myplayer.util.ext.ShowLyricTipDialog
import remix.myplayer.viewmodel.libraryViewModel
import remix.myplayer.viewmodel.settingViewModel
import remix.myplayer.viewmodel.settings.SettingsState
import remix.myplayer.viewmodel.tagEditViewModel
import remix.myplayer.viewmodel.timerViewModel
import java.util.Locale

@Composable
fun PlayingDropDownMenu(
  expanded: Boolean,
  song: Song,
  onDismissRequest: () -> Unit
) {
  if (!song.valid()) {
    return
  }
  val nav = LocalNavController.current
  val libraryVM = libraryViewModel
  val settingVM = settingViewModel
  val tagEditVM = tagEditViewModel
  val settingState by settingVM.settingsState.collectAsStateWithLifecycle()

  val menuItems = buildList {
    add(R.string.song_edit)
    add(R.string.song_detail)
    // Only local songs with valid MediaStore ids can be linked to a library detail page.
    if (song.artistDetailRoute() != null) add(R.string.go_to_artist)
    if (song.albumDetailRoute() != null) add(R.string.go_to_album)
    add(R.string.collect)
    add(R.string.weighted_weight_entry)
    add(R.string.add_to_playlist)
    add(R.string.sleep_timer)
    add(R.string.eq)
    add(R.string.lyric)
    add(R.string.speed)
    add(R.string.delete)
  }
  val activity = LocalActivity.current as? BaseActivity

  val timerVM = timerViewModel

  var showWeightDialog by remember { mutableStateOf(false) }

  val speedDialogState = rememberDialogState()
  SpeedDialog(speedDialogState, settingState)

  val lyricDialogState = rememberDialogState()

  var checkLyricTip by rememberSaveable { mutableStateOf(false) }
  if (checkLyricTip) {
    settingVM.lyricPrefs.tipShown = true
    ShowLyricTipDialog {
      lyricDialogState.show()
    }
  }

  var order by settingVM.lyricPrefs.sp.delegate(
    "${LyricPrefs.KEY_SONG_PREFIX}${LyricSearcher.getStorageKey(song)}",
    LyricOrder.Def.toString()
  )

  val launcher =
    // 用 OpenDocument + 全类型过滤：.lrc 在 Android 上没有统一的 MIME 映射，若按 text/plain 过滤
    // 多数文件管理器会直接隐藏 .lrc 文件，用户只能选到 .txt。这里放开类型，扩展名由解析层自行识别。
    rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocument()) {
      if (it != null) {
        sendLocalBroadcast(
          Intent(ACTION_LYRIC)
            .putExtra(EXTRA_LYRIC, CHANGE_LYRIC)
            .putExtra(EXTRA_LYRIC_URI, it)
        )
      } else {
        MessageNotifier.show(R.string.no_lrc)
      }
    }
  LyricSettingDialog(
    lyricDialogState,
    order,
    onSaveLyric = {
      if (it == LyricOrder.Manual) {
        try {
          launcher.launch(
            arrayOf(
              "text/plain",
              "text/x-lrc",
              "application/x-lrc",
              "application/octet-stream",
              "*/*"
            )
          )
        } catch (_: Exception) {
          MessageNotifier.show(R.string.activity_not_found_tip)
        }
      } else {
        order = it.toString()
        sendLocalBroadcast(Intent(ACTION_LYRIC).putExtra(EXTRA_LYRIC, CHANGE_LYRIC))
      }
    })

  DropdownMenu(
    modifier = Modifier.wrapContentSize(Alignment.TopEnd),
    expanded = expanded,
    containerColor = LocalTheme.current.dialogBackground,
    onDismissRequest = onDismissRequest
  ) {
    menuItems.forEachIndexed { _, res ->
      DropdownMenuItem(
        text = { Text(stringResource(res), color = LocalTheme.current.textPrimary) },
        onClick = {
          when (res) {
            R.string.song_edit -> {
              if (activity == null) {
                return@DropdownMenuItem
              }
              if (song.isLocal()) {
                tagEditVM.startTagEdit(song)
                nav.navigate(RouteTagEdit)
              }
            }

            R.string.song_detail -> {
              if (activity == null) {
                return@DropdownMenuItem
              }
              settingVM.showSongDetailDialog(song)
            }

            R.string.go_to_artist, R.string.go_to_album -> {
              val route = if (res == R.string.go_to_artist) {
                song.artistDetailRoute()
              } else {
                song.albumDetailRoute()
              }
              if (route != null) {
                nav.openSongLibraryDetail(route)
              }
            }

            R.string.add_to_playlist -> {
              settingVM.showAddSongToPlayListDialog(listOf(song.id))
            }

            R.string.collect -> {
              if (activity == null) {
                return@DropdownMenuItem
              }
              val favorite =
                libraryVM.playLists.value.firstOrNull { it.isFavorite() } ?: return@DropdownMenuItem

              libraryVM.addSongsToPlayList(listOf(song.id), favorite.name)
            }

            R.string.weighted_weight_entry -> {
              showWeightDialog = true
            }

            R.string.sleep_timer -> {
              timerVM.showTimerDialog()
            }

            R.string.eq -> {
              if (activity == null) {
                return@DropdownMenuItem
              }
              EQHelper.startEqualizer(activity) {
                nav.navigate(RouteEq)
              }
            }

            R.string.lyric -> {
              if (settingVM.lyricPrefs.tipShown) {
                lyricDialogState.show()
              } else {
                checkLyricTip = true
              }
            }

            R.string.speed -> {
              speedDialogState.show()
            }

            R.string.delete -> {
              settingVM.showDeleteSongDialog(listOf(song))
            }
          }

          onDismissRequest()
        }
      )
    }
  }

  if (showWeightDialog) {
    ManualWeightDialog(songId = song.id, songTitle = song.title) {
      showWeightDialog = false
    }
  }
}

@Composable
private fun LyricSettingDialog(
  state: DialogState,
  order: String,
  onSaveLyric: (LyricOrder) -> Unit
) {
  val alreadyIgnore = order == LyricOrder.Ignore.toString()
  val itemRes = listOf(
    R.string.embedded_lyric,
    R.string.local,
    R.string.kugou,
    R.string.netease,
    R.string.qq,
    R.string.select_lrc,
    if (!alreadyIgnore) R.string.ignore_lrc else R.string.cancel_ignore_lrc,
    R.string.lyric_adjust_font_size,
    R.string.change_offset
  )

  val fontScaleDialogState = rememberDialogState(false)
  LyricFontScaleDialog(fontScaleDialogState)

  NormalDialog(
    dialogState = state,
    itemRes = itemRes,
    positiveRes = null,
    negativeRes = null,
    itemsCallback = { index, _ ->

      when (index) {
        0 -> {
          onSaveLyric(LyricOrder.Embedded)
        }

        1 -> {
          onSaveLyric(LyricOrder.Local)
        }

        2 -> {
          onSaveLyric(LyricOrder.Kugou)
        }

        3 -> {
          onSaveLyric(LyricOrder.Netease)
        }

        4 -> {
          onSaveLyric(LyricOrder.Qq)
        }

        5 -> {
          onSaveLyric(LyricOrder.Manual)
        }

        6 -> {
          onSaveLyric(if (!alreadyIgnore) LyricOrder.Ignore else LyricOrder.Def)
        }

        // 调整歌词字体缩放
        7 -> {
          fontScaleDialogState.show()
        }

        // 调整歌词offset
        8 -> {
          sendLocalBroadcast(Intent(ACTION_LYRIC).putExtra(EXTRA_LYRIC, SHOW_OFFSET_PANEL))
        }
      }
    }
  )
}

/** 0.25x ~ 16.00x，档位与 Global Speed 一致 */
private const val SPEED_MIN = 0.25f
private const val SPEED_MAX = 16f
private const val SPEED_STEP_FINE = 0.05f
private const val SPEED_STEP_COARSE = 0.25f
private val SPEED_PRESETS = listOf(
  0.25f, 0.50f, 0.75f,
  0.90f, 1.00f, 1.10f,
  1.25f, 1.50f, 1.75f,
  2.00f, 2.50f, 16.00f
)

/** 歌词字号缩放 0.5 ~ 2.0，滑杆每档 0.1 */
private const val LYRIC_FONT_MIN = 0.5f
private const val LYRIC_FONT_MAX = 2f
private const val LYRIC_FONT_SLIDER_STEPS = 14

private fun formatDecimal(value: Float, digits: Int = 2): String {
  val text = String.format(Locale.US, "%.${digits}f", value)
  return text.trimEnd('0').trimEnd('.').ifEmpty { "0" }
}

@Composable
private fun LyricFontScaleDialog(state: DialogState) {
  val settingVM = settingViewModel

  var origin by remember { mutableFloatStateOf(1f) }
  var current by remember { mutableFloatStateOf(1f) }

  // 每次打开都从当前设置取值，避免用上次残留的旧值
  LaunchedEffect(state.isOpen) {
    if (!state.isOpen) return@LaunchedEffect
    val scale = settingVM.settingsState.value.lyric.fontScale
      .coerceIn(LYRIC_FONT_MIN, LYRIC_FONT_MAX)
    origin = scale
    current = scale
  }

  NormalDialog(
    dialogState = state,
    title = stringResource(R.string.lyric_adjust_font_size),
    positive = stringResource(R.string.confirm),
    negative = stringResource(R.string.cancel),
    onDismissRequest = { settingVM.setLyricFontScale(origin) },
    onNegative = { settingVM.setLyricFontScale(origin) },
    custom = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        TextPrimary(
          text = "${formatDecimal(current * 100f, 0)}%",
          modifier = Modifier.fillMaxWidth(),
          fontSize = 24.sp,
          fontWeight = FontWeight.Bold,
          textAlign = TextAlign.Center,
          color = LocalTheme.current.primary
        )
        LineSlider(
          modifier = Modifier
            .fillMaxWidth()
            .height(36.dp),
          value = current,
          onValueChange = {
            current = it
            settingVM.setLyricFontScale(it)
          },
          valueRange = LYRIC_FONT_MIN..LYRIC_FONT_MAX,
          steps = LYRIC_FONT_SLIDER_STEPS
        )
      }
    }
  )
}

@Composable
private fun SpeedDialog(state: DialogState, settingState: SettingsState) {
  val settingVM = settingViewModel

  var current by remember { mutableFloatStateOf(1f) }
  var input by remember { mutableStateOf("1.0") }

  LaunchedEffect(state.isOpen) {
    if (!state.isOpen) return@LaunchedEffect
    val speed = settingVM.settingsState.value.play.speed
      .toFloatOrNull()
      ?.coerceIn(SPEED_MIN, SPEED_MAX) ?: 1f
    current = speed
    input = formatDecimal(speed)
  }

  // 点档位、点加减、手输都即时生效；关闭对话框不回滚，退出后仍保持
  fun applySpeed(value: Float) {
    val speed = value.coerceIn(SPEED_MIN, SPEED_MAX)
    current = speed
    input = formatDecimal(speed)
    settingVM.setSpeed(formatDecimal(speed))
  }

  NormalDialog(
    dialogState = state,
    title = stringResource(R.string.speed),
    positive = stringResource(R.string.confirm),
    onPositive = { applySpeed(input.toFloatOrNull() ?: current) },
    negative = null,
    // 关闭（含点外部、返回键）不回滚，已生效的倍速保持
    onDismissRequest = { },
    custom = {
      val theme = LocalTheme.current
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        // 4x3 档位网格（Global Speed 样式）
        SPEED_PRESETS.chunked(3).forEach { row ->
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            row.forEach { value ->
              SpeedCell(
                modifier = Modifier.weight(1f),
                value = value,
                selected = kotlin.math.abs(current - value) < 0.001f,
                onClick = { applySpeed(value) }
              )
            }
          }
        }

        // 底部：粗调 / 微调 / 手动输入 / 微调 / 粗调
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          SpeedStepButton(text = "«") { applySpeed(current - SPEED_STEP_COARSE) }
          SpeedStepButton(text = "‹") { applySpeed(current - SPEED_STEP_FINE) }
          Box(
            modifier = Modifier
              .weight(1f)
              .height(40.dp)
              .border(1.dp, theme.primary, RoundedCornerShape(6.dp))
              .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
          ) {
            BasicTextField(
              value = input,
              onValueChange = { raw ->
                input = raw.filter { char -> char.isDigit() || char == '.' }.take(5)
                // 手输即时生效：能解析成合法数值就立刻应用
                input.toFloatOrNull()?.takeIf { it >= SPEED_MIN }?.let {
                  current = it.coerceIn(SPEED_MIN, SPEED_MAX)
                  settingVM.setSpeed(formatDecimal(current))
                }
              },
              modifier = Modifier.fillMaxWidth(),
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              textStyle = TextStyle(
                fontSize = 15.sp,
                color = theme.textPrimary,
                textAlign = TextAlign.Center
              ),
              cursorBrush = SolidColor(theme.primary)
            )
          }
          SpeedStepButton(text = "›") { applySpeed(current + SPEED_STEP_FINE) }
          SpeedStepButton(text = "»") { applySpeed(current + SPEED_STEP_COARSE) }
        }
      }
    }
  )
}

@Composable
private fun SpeedCell(
  modifier: Modifier,
  value: Float,
  selected: Boolean,
  onClick: () -> Unit
) {
  val theme = LocalTheme.current
  Box(
    modifier = modifier
      .height(44.dp)
      .background(if (selected) theme.primary else theme.select, RoundedCornerShape(6.dp))
      .clickWithRipple(circle = false) { onClick() },
    contentAlignment = Alignment.Center
  ) {
    TextPrimary(
      text = String.format(Locale.US, "%.2f", value),
      fontSize = 15.sp,
      color = if (selected) Color.White else theme.textPrimary
    )
  }
}

@Composable
private fun SpeedStepButton(text: String, onClick: () -> Unit) {
  val theme = LocalTheme.current
  Box(
    modifier = Modifier
      .width(40.dp)
      .height(40.dp)
      .border(1.dp, theme.secondary, RoundedCornerShape(6.dp))
      .clickWithRipple(circle = false) { onClick() },
    contentAlignment = Alignment.Center
  ) {
    TextPrimary(text = text, fontSize = 16.sp)
  }
}
