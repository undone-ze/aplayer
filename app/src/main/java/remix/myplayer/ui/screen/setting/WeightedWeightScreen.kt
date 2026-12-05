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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

/** 权重管理页的分组维度 */
private enum class WeightCategory(val label: Int) {
  ALL(R.string.weighted_weight_cat_all),
  ARTIST(R.string.weighted_weight_cat_artist),
  ALBUM(R.string.weighted_weight_cat_album),
  FOLDER(R.string.weighted_weight_cat_folder),
  WEIGHT(R.string.weighted_weight_cat_weight)
}

private data class WeightGroup(
  val key: String,
  val title: String,
  val songs: List<Song>,
  val level: Int = -1
)

private fun folderKey(data: String): String =
  data.substringBeforeLast('/', "").ifBlank { "/" }

private fun folderTitle(key: String): String =
  if (key == "/") "/" else key.substringAfterLast('/').ifBlank { key }

private fun buildGroups(
  songs: List<Song>,
  category: WeightCategory,
  weights: Map<Long, Int>,
  unknownArtist: String,
  unknownAlbum: String
): List<WeightGroup> = when (category) {
  WeightCategory.ALL -> listOf(WeightGroup("all", "", songs))

  WeightCategory.ARTIST -> songs
    .groupBy { it.artist.ifBlank { unknownArtist } }
    .map { (name, list) -> WeightGroup("a:$name", name, list) }
    .sortedBy { it.title.lowercase() }

  WeightCategory.ALBUM -> songs
    .groupBy { it.album.ifBlank { unknownAlbum } }
    .map { (name, list) -> WeightGroup("b:$name", name, list) }
    .sortedBy { it.title.lowercase() }

  WeightCategory.FOLDER -> songs
    .groupBy { folderKey(it.data) }
    .map { (key, list) -> WeightGroup("f:$key", folderTitle(key), list) }
    .sortedBy { it.title.lowercase() }

  WeightCategory.WEIGHT -> {
    val byWeight = songs.groupBy { weights[it.id] ?: ManualWeightPrefs.DEFAULT_WEIGHT }
    ManualWeightPrefs.LEVELS.toList().mapNotNull { level ->
      byWeight[level]?.let { WeightGroup("w:$level", level.toString(), it, level) }
    }
  }
}

/**
 * 加权随机（手动）的权重管理页：
 * 支持按 歌手／专辑／文件夹／权重档位 分组，组内一键设档，勾选后可批量设档。
 */
@Composable
fun WeightedWeightScreen() {
  val nav = LocalNavController.current
  val context = LocalContext.current
  val theme = LocalTheme.current
  val songs by libraryViewModel.songs.collectAsStateWithLifecycle()

  // 权重表整体加载一次，批量修改后重新读
  var weights by remember { mutableStateOf(ManualWeightPrefs.all(context)) }
  var categoryName by rememberSaveable { mutableStateOf(WeightCategory.ALL.name) }
  var query by rememberSaveable { mutableStateOf("") }
  var collapsedKeys by remember { mutableStateOf(setOf<String>()) }
  var pendingGroup by remember { mutableStateOf<WeightGroup?>(null) }
  val selectedIds = remember { mutableStateListOf<Long>() }

  val category = WeightCategory.valueOf(categoryName)
  val unknownArtist = stringResource(R.string.unknown_artist)
  val unknownAlbum = stringResource(R.string.unknown_album)

  val filtered = remember(songs, query) {
    val keyword = query.trim()
    if (keyword.isEmpty()) songs else songs.filter {
      it.showName.contains(keyword, true) ||
        it.artist.contains(keyword, true) ||
        it.album.contains(keyword, true)
    }
  }

  val groups = remember(filtered, category, weights, unknownArtist, unknownAlbum) {
    buildGroups(filtered, category, weights, unknownArtist, unknownAlbum)
  }

  val allSelected = filtered.isNotEmpty() && filtered.all { selectedIds.contains(it.id) }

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
                filtered.forEach { song ->
                  if (!selectedIds.contains(song.id)) selectedIds.add(song.id)
                }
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
    Column(
      modifier = Modifier
        .padding(contentPadding)
        .fillMaxSize()
    ) {
      SearchField(query = query, onQueryChange = { query = it })

      LazyRow(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        items(WeightCategory.entries.toList(), key = { it.name }) { item ->
          val isSelected = item == category
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(16.dp))
              .background(if (isSelected) theme.primary else theme.libraryBackground)
              .clickable { categoryName = item.name }
              .padding(horizontal = 14.dp, vertical = 7.dp)
          ) {
            Text(
              text = stringResource(item.label),
              color = if (isSelected) theme.primaryReverse else theme.textPrimary,
              fontSize = 13.sp
            )
          }
        }
      }

      TextSecondary(
        text = stringResource(R.string.weighted_weight_group_count, filtered.size),
        modifier = Modifier.padding(start = 16.dp, bottom = 4.dp)
      )

      LazyColumn(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
      ) {
        if (filtered.isEmpty()) {
          item {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(top = 64.dp),
              contentAlignment = Alignment.Center
            ) {
              TextSecondary(
                stringResource(
                  if (songs.isEmpty()) R.string.weighted_weight_no_song
                  else R.string.weighted_weight_no_match
                )
              )
            }
          }
        }

        groups.forEach { group ->
          if (category != WeightCategory.ALL) {
            item(key = "h:${group.key}") {
              GroupHeader(
                group = group,
                category = category,
                weights = weights,
                selectedCount = group.songs.count { selectedIds.contains(it.id) },
                collapsed = collapsedKeys.contains(group.key),
                onToggleCollapse = {
                  collapsedKeys = if (collapsedKeys.contains(group.key)) {
                    collapsedKeys - group.key
                  } else {
                    collapsedKeys + group.key
                  }
                },
                onToggleSelect = {
                  val ids = group.songs.map { it.id }
                  if (ids.all { selectedIds.contains(it) }) {
                    selectedIds.removeAll(ids.toSet())
                  } else {
                    ids.forEach { if (!selectedIds.contains(it)) selectedIds.add(it) }
                  }
                },
                onSetGroup = { pendingGroup = group }
              )
            }
          }

          if (category == WeightCategory.ALL || !collapsedKeys.contains(group.key)) {
            items(group.songs, key = { "s:${it.id}" }) { song ->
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
          }
        }

        item { Spacer(Modifier.height(16.dp)) }
      }
    }
  }

  pendingGroup?.let { group ->
    GroupWeightDialog(
      title = if (category == WeightCategory.WEIGHT) {
        stringResource(R.string.weighted_weight_group_weight, group.level)
      } else {
        group.title
      },
      onDismiss = { pendingGroup = null },
      onPick = { level ->
        ManualWeightPrefs.setMany(context, group.songs.map { it.id }, level)
        weights = ManualWeightPrefs.all(context)
        MessageNotifier.show(R.string.weighted_weight_saved)
        pendingGroup = null
      }
    )
  }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit) {
  val theme = LocalTheme.current
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 12.dp, vertical = 8.dp)
      .clip(RoundedCornerShape(10.dp))
      .background(theme.libraryBackground)
      .padding(horizontal = 12.dp, vertical = 9.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Box(modifier = Modifier.weight(1f)) {
      BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = TextStyle(color = theme.textPrimary, fontSize = 14.sp),
        cursorBrush = SolidColor(theme.primary),
        modifier = Modifier.fillMaxWidth()
      )
      if (query.isEmpty()) {
        TextSecondary(stringResource(R.string.weighted_weight_search_hint))
      }
    }
    if (query.isNotEmpty()) {
      Text(
        text = "✕",
        color = theme.textSecondary,
        modifier = Modifier
          .clickable { onQueryChange("") }
          .padding(start = 8.dp)
      )
    }
  }
}

@Composable
private fun GroupHeader(
  group: WeightGroup,
  category: WeightCategory,
  weights: Map<Long, Int>,
  selectedCount: Int,
  collapsed: Boolean,
  onToggleCollapse: () -> Unit,
  onToggleSelect: () -> Unit,
  onSetGroup: () -> Unit
) {
  val theme = LocalTheme.current
  val changed = group.songs.count {
    (weights[it.id] ?: ManualWeightPrefs.DEFAULT_WEIGHT) != ManualWeightPrefs.DEFAULT_WEIGHT
  }
  val countText = stringResource(R.string.weighted_weight_group_count, group.songs.size)
  val subtitle = if (changed > 0) {
    countText + " · " + stringResource(R.string.weighted_weight_diff_count, changed)
  } else {
    countText
  }

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .height(44.dp)
      .background(theme.dialogBackground)
      .clickable(onClick = onToggleCollapse)
      .padding(start = 8.dp, end = 8.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Checkbox(
      checked = selectedCount > 0 && selectedCount == group.songs.size,
      onCheckedChange = { onToggleSelect() },
      colors = CheckboxDefaults.colors(checkedColor = theme.primary)
    )
    Column(modifier = Modifier.weight(1f)) {
      TextPrimary(
        text = if (category == WeightCategory.WEIGHT) {
          stringResource(R.string.weighted_weight_group_weight, group.level)
        } else {
          group.title
        },
        fontSize = 13.sp
      )
      TextSecondary(text = subtitle)
    }
    Text(
      text = stringResource(R.string.weighted_weight_group_set),
      color = theme.primary,
      fontSize = 12.sp,
      modifier = Modifier
        .clip(RoundedCornerShape(8.dp))
        .clickable(onClick = onSetGroup)
        .padding(horizontal = 8.dp, vertical = 6.dp)
    )
    Spacer(Modifier.width(4.dp))
    Text(
      text = if (collapsed) "▸" else "▾",
      color = theme.textSecondary,
      fontSize = 12.sp
    )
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
private fun GroupWeightDialog(
  title: String,
  onDismiss: () -> Unit,
  onPick: (Int) -> Unit
) {
  val theme = LocalTheme.current
  AlertDialog(
    containerColor = theme.dialogBackground,
    onDismissRequest = onDismiss,
    title = {
      Text(text = stringResource(R.string.weighted_weight_title), color = theme.textPrimary)
    },
    text = {
      Column {
        Text(text = title, color = theme.textSecondary)
        Spacer(Modifier.height(4.dp))
        Text(text = stringResource(R.string.weighted_weight_desc), color = theme.textSecondary)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          ManualWeightPrefs.LEVELS.forEach { level ->
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(theme.libraryBackground)
                .clickable { onPick(level) }
                .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
              Text(text = level.toString(), color = theme.textPrimary)
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.cancel), color = theme.primary)
      }
    }
  )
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
