package remix.myplayer.data.db.room.entity

/** 加权随机用的轻量投影：某首歌被播放过多少次 */
data class PlayCountRow(
  val audio_id: Long,
  val play_count: Int
)
