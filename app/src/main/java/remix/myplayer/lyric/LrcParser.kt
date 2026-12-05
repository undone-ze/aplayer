package remix.myplayer.lyric

import android.annotation.SuppressLint
import androidx.core.text.HtmlCompat
import remix.myplayer.util.EncodingDetect
import timber.log.Timber
import java.nio.charset.Charset
import kotlin.math.roundToLong

object LrcParser {
  private const val TAG = "LrcParser"
  private const val PLAIN_TEXT_DEFAULT_INTERVAL_MS = 5000L

  /** 整行就是制作/致谢信息，直接丢弃 */
  private val STAFF_ONLY_LINES = setOf(
    "感谢聆听", "感谢收听", "感谢你的聆听", "网易云音乐", "QQ音乐", "酷狗音乐",
    "未经许可不得翻唱", "未经授权不得翻唱或使用", "版权所有"
  )

  /** 「作词：xxx」这类带字段名的制作信息 */
  private val STAFF_FIELD_REGEX = Regex(
    "^(作词|作曲|编曲|制作人|监制|出品|发行|企划|策划|统筹|混音|母带|录音|吉他|贝斯|鼓|键盘|和声|" +
        "调校|曲绘|PV|动画|视频|演唱|原唱|翻唱|后期|封面|美术|母带工程)\\s*[:：].*$",
    RegexOption.IGNORE_CASE
  )

  // 增强型LRC：<mm:ss.xx>
  private val ENHANCED_WORD_TIME_TAG_REGEX = """<(\d+:){1,2}\d+(\.\d*)?>""".toRegex()
  // 逐字LRC：[mm:ss.xx]
  private val VERBATIM_WORD_TIME_TAG_REGEX = """\[(\d+:){1,2}\d+(\.\d*)?]""".toRegex()
  private val EMPTY_LINE_WITH_TIME_REGEX = """(\[(\d+:){1,2}\d+(\.\d*)?])*""".toRegex()

  /**
   * 一般格式: `mm:ss.xx`, `mm:ss.xxx`
   *
   * @param offset 正数表示更早，负数表示更晚
   * @return 以毫秒为单位；失败返回 null
   */
  private fun parseTime(timeStr: String, offset: Long): Long? {
    try {
      val parts = timeStr.split(':')
      val minutes = when (parts.size) {
        2 -> parts[0].toLong()
        3 -> parts[0].toLong() * 60 + parts[1].toLong()
        else -> throw Exception("Unknown time format")
      }
      val seconds = minutes * 60 + parts.last().toDouble()
      return (seconds * 1000).roundToLong() - offset
    } catch (t: Throwable) {
      Timber.tag(TAG).w(t, "Failed to parse time: $timeStr")
    }
    return null
  }

  /**
   * 解析增强型精确到字歌词（word<time>）
   *
   * @param time 整行的开始时间
   */
  private fun parseEnhancedWords(time: Long, offset: Long, content: String): LyricLine {
    val words = ArrayList<Word>()
    var currentTime = time
    var lastStart = 0
    var match =
      ENHANCED_WORD_TIME_TAG_REGEX.find(content) ?: return SimpleLyricLine(time, decodeEntities(content))
    while (true) {
      words.add(
        Word(
          currentTime,
          decodeEntities(content.substring(lastStart, match.range.first))
        )
      )
      parseTime(match.value.substring(1, match.value.lastIndex), offset)?.let {
        // 确保同一 LyricsLine 内 time 单调不减
        if (it > currentTime) {
          currentTime = it
        }
      }
      lastStart = match.range.last + 1
      match = match.next() ?: break
    }
    words.add(Word(currentTime, decodeEntities(content.substring(lastStart))))
    return PerWordLyricLine(time, words)
  }

  /**
   * 解析逐字LRC（word[time]）
   *
   * 例如：`你[00:12.34]好[00:12.56]`
   */
  private fun parseVerbatimWords(time: Long, offset: Long, content: String): LyricLine {
    val words = ArrayList<Word>()
    var currentTime = time
    var lastStart = 0
    var match =
      VERBATIM_WORD_TIME_TAG_REGEX.find(content) ?: return SimpleLyricLine(time, decodeEntities(content))
    while (true) {
      val word = decodeEntities(content.substring(lastStart, match.range.first))
      if (word.isNotEmpty()) {
        words.add(Word(currentTime, word))
      }
      parseTime(match.value.substring(1, match.value.lastIndex), offset)?.let {
        // 确保同一 LyricsLine 内 time 单调不减
        if (it > currentTime) {
          currentTime = it
        }
      }
      lastStart = match.range.last + 1
      match = match.next() ?: break
    }
    val tail = decodeEntities(content.substring(lastStart))
    if (tail.isNotEmpty() || words.isEmpty()) {
      words.add(Word(currentTime, tail))
    }
    return PerWordLyricLine(time, words)
  }

  /**
   * 判断是不是制作人员/版权信息行，而不是真正的歌词。
   *
   * 只处理「 key：value 」这种明确带字段名的行，以及少数固定的致谢/版权整行，
   * 避免误杀歌词正文（歌词里几乎不会出现"发行："这种写法）。
   */
  private fun isStaffLine(content: String): Boolean {
    val text = content.trim()
    if (text.isEmpty()) return false
    if (text in STAFF_ONLY_LINES) return true
    // "本期P主：BiliBili@xxx" 这类投稿信息
    if (text.contains("P主") && (text.contains("@") || text.contains("："))) return true
    if (text.contains("虚拟歌姬") && text.contains("合辑")) return true
    return STAFF_FIELD_REGEX.matches(text)
  }

  fun parse(data: ByteArray, totalDurationMs: Long = 0L): ArrayList<LyricLine> {
    val encoding = runCatching { EncodingDetect.getJavaEncode(data) }.getOrDefault("UTF-8")
    val content = runCatching { String(data, Charset.forName(encoding)) }
      .getOrElse {
        Timber.tag(TAG).w(it, "Failed to decode lyrics with detected encoding: $encoding")
        String(data)
      }
    return parse(content, totalDurationMs)
  }

  fun parse(data: String, totalDurationMs: Long = 0L): ArrayList<LyricLine> {
    val lines = ArrayList<LyricLine>()
    // 纯文本歌词（整行没有时间戳）先收集，整个文件都无时间戳时再统一分配时间轴
    val plainTextLines = ArrayList<String>()
    var offset = 0L

    data.lines().forEach {
      if (it.isBlank()) {
        return@forEach
      }
      if (!it.startsWith('[')) {
        plainTextLines.add(it.trim())
        return@forEach
      }

      // [xxx] 标签行。仅当整行只有一个 [] 包裹时才按标签处理，
      // 避免误判 `词[00:12.34]` 这种逐字LRC行为 tag。
      if (it.endsWith(']')) {
        val firstClosing = it.indexOf(']')
        if (firstClosing == it.lastIndex) {
          val tag = it.substring(1, it.lastIndex)
          // [offset:+/-xxx]
          if (tag.startsWith("offset:")) {
            try {
              offset = tag.substring(7).trim().toLong()
            } catch (t: Throwable) {
              Timber.tag(TAG).w("Failed to parse offset, raw tag: $tag")
            }
            return@forEach
          }
          if (!EMPTY_LINE_WITH_TIME_REGEX.matches(it)) {
            // 形如 [ti:xxx] 的元信息，或纯文本里的 [段落标记]，按纯文本歌词收集
            plainTextLines.add(it.trim())
            return@forEach
          }
        }
      }

      var index = 0

      // 解析时间戳
      val times = ArrayList<Long>()
      while (it.startsWith("[", index)) {
        val closing = it.indexOf(']', index)
        if (closing == -1) break
        parseTime(it.substring(index + 1, closing), offset)?.let { time ->
          times.add(time)
        }
        index = closing + 1
      }

      val rawLineContent = it.substring(index)
      val lineContent = decodeEntities(rawLineContent)
      // 制作人员名单（作词/发行/企划/…）常常带时间戳混在歌词里，不该当歌词滚出来
      if (isStaffLine(lineContent)) {
        return@forEach
      }
      if (times.size == 1) {
        lines.add(
          when {
            ENHANCED_WORD_TIME_TAG_REGEX.containsMatchIn(rawLineContent) ->
              parseEnhancedWords(times[0], offset, rawLineContent)
            VERBATIM_WORD_TIME_TAG_REGEX.containsMatchIn(rawLineContent) ->
              parseVerbatimWords(times[0], offset, rawLineContent)
            else -> SimpleLyricLine(times[0], lineContent)
          }
        )
      } else {
        times.forEach { time ->
          lines.add(SimpleLyricLine(time, lineContent))
        }
      }
    }
    // 整个文件都没有时间戳 => 纯文本歌词，按时长与字数比例分配时间轴
    if (lines.isEmpty() && plainTextLines.isNotEmpty()) {
      return buildPlainTextLines(plainTextLines, totalDurationMs)
    }
    return lines
  }

  /**
   * 为无时间轴的纯文本歌词生成近似时间轴。
   *
   * 各行按其字数占比分摊 [3%, 95%] 的时长区间，长句停留更久；
   * 时长未知时退化为每行 5 秒，保证能顺序显示。
   */
  private fun buildPlainTextLines(
    contents: List<String>,
    totalDurationMs: Long
  ): ArrayList<LyricLine> {
    val result = ArrayList<LyricLine>()
    if (contents.isEmpty()) {
      return result
    }
    if (totalDurationMs <= 0L) {
      contents.forEachIndexed { i, c ->
        result.add(SimpleLyricLine(i * PLAIN_TEXT_DEFAULT_INTERVAL_MS, decodeEntities(c)))
      }
      return result
    }
    val startMs = (totalDurationMs * 0.03).toLong()
    val endMs = (totalDurationMs * 0.95).toLong()
    val span = (endMs - startMs).coerceAtLeast(1000L)
    val weights = contents.map { it.length.coerceAtLeast(4) }
    val totalWeight = weights.sum().coerceAtLeast(1)
    var acc = 0
    var time = startMs
    contents.forEachIndexed { i, c ->
      result.add(SimpleLyricLine(time, decodeEntities(c)))
      acc += weights[i]
      time = startMs + span * acc / totalWeight
    }
    return result
  }

  /**
   * 合并翻译行。
   *
   * 相同时间戳的两行，认为第二行是第一行的翻译；关闭翻译时忽略后续同时间戳行。
   */
  fun mergeTranslations(lines: List<LyricLine>, translationEnabled: Boolean): ArrayList<LyricLine> {
    val combinedLines = ArrayList<LyricLine>()

    lines.sortedBy { it.time }.forEach { line ->
      val lastLine = combinedLines.lastOrNull()
      if (lastLine?.time == line.time) {
        if (translationEnabled && lastLine.translation == null) {
          combinedLines[combinedLines.lastIndex] = lastLine.withTranslation(line.content)
        }
      } else {
        combinedLines.add(line)
      }
    }

    return combinedLines
  }

  /**
   * 毫秒转 mm:ss.xx（两位小数）
   */
  @SuppressLint("DefaultLocale")
  fun formatMs(ms: Int): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val hundredths = (ms % 1000) / 10
    return String.format("%02d:%02d.%02d", minutes, seconds, hundredths)
  }

  /**
   * 处理歌词中的 HTML 转义字符（如 &apos;），保证逐词歌词显示正常
   */
  private fun decodeEntities(text: String): String {
    if (!text.contains('&')) return text
    return HtmlCompat.fromHtml(text, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
  }
}
