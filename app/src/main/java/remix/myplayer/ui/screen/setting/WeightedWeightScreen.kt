package remix.myplayer.ui.screen.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import remix.myplayer.R
import remix.myplayer.data.model.audio.Song
import remix.myplayer.data.prefs.ManualWeightPrefs
import remix.myplayer.ui.nav.LocalNavController
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.ui.theme.LocalTheme
import remix.myplayer.ui.widget.common.CommonAppBar
import remix.myplayer.ui.widget.common.TextPrimary
import remix.myplayer.ui.widget.common.TextSecondary
import remix.myplayer.util.ext.clickWithRipple
import remix.myplayer.viewmodel.libraryViewModel

/**
 * 加权随机（手动）的权重管理页：
 * 列出所有歌曲、显示当前权重，勾选后可一次性给多首设同一档位。
 */
@Composable
fun WeightedWeightScreen() {
  val nav = LocalNavController.current
  val context = LocalContext.current
  val theme = LocalTheme.current
  val songs by libraryViewModel.songs.collectAsStateWithLifecycle()

  // 权重表整体加载一次，批量修改后重新读
  var weights by remember { mutableStateOf(ManualWeightPrefs.all(context)) }
  val selectedIds = remember { mutableStateListOf<Long>() }
  val allSelected = songs.isNotEmpty() && selectedIds.size == songs.size

  Scaffold(
    contentWindowInsets = WindowInsets.systemBars,
    containerColor = theme.mainBackground,
    topBar = {
      CommonAppBar(
        title = stringResource(R.string.weighted_weight_title),
        onBack = { nav.popBackStack() }
      ) {
        Text(
          text = stringResource(
            if (allSelected) R.string.weighted_weight_clear_selection
            else R.string.weighted_weight_select_all
          ),
          color = theme.textPrimary,
          modifier = Modifier
            .clickWithRipple {
              if (allSelected) {
                selectedIds.clear()
              } else {
                selectedIds.clear()
                selectedIds.addAll(songs.map { it.id })
              }
            }
            .padding(horizontal = 12.dp, vertical = 8.dp)
        )
      }
    },
    bottomBar = {
      if (selectedIds.isNotEmpty()) {
        BatchBar(
          count = selectedIds.size,
          onPick = { level ->
            ManualWeightPrefs.setMany(context, selectedIds.toList(), level)
            weights = ManualWeightPrefs.all(context)
            MessageNotifier.show(R.string.weighted_weight_saved)
          }
        )
      }
    }
  ) { contentPadding ->
    LazyColumn(
      modifier = Modifier
        .padding(contentPadding)
        .fillMaxSize()
    ) {
      if (songs.isEmpty()) {
        item {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .padding(top = 64.dp),
            contentAlignment = Alignment.Center
          ) {
            TextSecondary(stringResource(R.string.weighted_weight_no_song))
          }
        }
      }
      items(songs, key = { it.id }) { song ->
        WeightRow(
          song = song,
          weight = weights[song.id] ?: ManualWeightPrefs.DEFAULT_WEIGHT,
          checked = selectedIds.contains(song.id),
          onToggle = {
            if (!selectedIds.remove(song.id)) {
              selectedIds.add(song.id)
            }
          }
        )
      }
      item { Spacer(Modifier.height(16.dp)) }
    }
  }
}

@Composable
private fun WeightRow(
  song: Song,
  weight: Int,
  checked: Boolean,
  onToggle: () -> Unit
) {
  val theme = LocalTheme.current
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .height(64.dp)
      .clickable(onClick = onToggle)
      .padding(start = 8.dp, end = 16.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Checkbox(
      checked = checked,
      onCheckedChange = { onToggle() },
      colors = CheckboxDefaults.colors(checkedColor = theme.primary)
    )
    Column(
      modifier = Modifier
        .weight(1f)
        .padding(start = 4.dp)
    ) {
      TextPrimary(song.showName)
      Spacer(Modifier.height(4.dp))
      TextSecondary(song.artist)
    }
    Spacer(Modifier.width(12.dp))
    Box(
      modifier = Modifier
        .clip(RoundedCornerShape(8.dp))
        .background(if (weight == ManualWeightPrefs.DEFAULT_WEIGHT) Color.Transparent else theme.primary)
        .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
      Text(
        text = weight.toString(),
        color = if (weight == ManualWeightPrefs.DEFAULT_WEIGHT) theme.textSecondary else theme.primaryReverse
      )
    }
  }
}

@Composable
private fun BatchBar(count: Int, onPick: (Int) -> Unit) {
  val theme = LocalTheme.current
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(theme.dialogBackground)
      .padding(bottom = 8.dp)
  ) {
    TextSecondary(
      stringResource(R.string.weighted_weight_selected, count),
      modifier = Modifier.padding(start = 16.dp, top = 12.dp)
    )
    LazyRow(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      items(ManualWeightPrefs.LEVELS.toList()) { level ->
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(theme.libraryBackground)
            .clickable { onPick(level) }
            .padding(horizontal = 18.dp, vertical = 10.dp)
        ) {
          Text(text = level.toString(), color = theme.textPrimary)
        }
      }
    }
  }
}
