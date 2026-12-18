package remix.myplayer.misc.update

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import remix.myplayer.data.model.github.Release
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 版本清单：仓库根目录 latest.json，发版时更新即可让旧版本发现新包。
 */
@kotlinx.serialization.Serializable
data class UpdateManifest(
  val versionCode: Int = 0,
  val versionName: String = "",
  val url: String = "",
  val size: Long = 0,
  val notes: String = ""
)

/**
 * 从自建清单拉取最新版本信息，并转换成更新器复用的 Release 结构。
 * 多源依次尝试，任何一源成功即可（jsDelivr / raw / 代理）。
 */
@Singleton
class HotUpdater @Inject constructor(
  @param:ApplicationContext private val context: Context
) {

  private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
  }

  suspend fun fetchManifest(): UpdateManifest? = withContext(Dispatchers.IO) {
    for (source in buildSources()) {
      try {
        val conn = (URL(source).openConnection() as HttpURLConnection).apply {
          connectTimeout = 6000
          readTimeout = 6000
          instanceFollowRedirects = true
          setRequestProperty("Accept", "application/json")
          setRequestProperty("Cache-Control", "no-cache")
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        val manifest = json.decodeFromString<UpdateManifest>(text)
        if (manifest.versionCode > 0 && manifest.url.isNotBlank()) {
          return@withContext manifest
        }
      } catch (e: Exception) {
        Timber.tag(TAG).v("manifest source failed: $source, e: $e")
      }
    }
    null
  }

  /** 清单转成下载器认识的 Release（name 形如 Release-2.1.62-21458） */
  fun toRelease(manifest: UpdateManifest): Release = Release(
    url = null,
    assets_url = null,
    upload_url = null,
    html_url = null,
    node_id = null,
    tag_name = manifest.versionName,
    target_commitish = null,
    name = "Release-${manifest.versionName}-${manifest.versionCode}",
    created_at = null,
    published_at = null,
    tarball_url = "",
    zipball_url = null,
    body = manifest.notes,
    assets = arrayListOf(
      Release.AssetsBean(
        url = null,
        node_id = null,
        name = "aplayer-normal-release.apk",
        label = null,
        content_type = null,
        state = null,
        size = manifest.size,
        created_at = null,
        updated_at = null,
        browser_download_url = manifest.url
      )
    )
  )

  companion object {
    private const val TAG = "HotUpdater"

    /**
     * 依次尝试的清单地址。jsDelivr 带分钟级时间戳，避免 CDN 缓存导致看不到新版本。
     */
    private fun buildSources(): List<String> {
      val stamp = System.currentTimeMillis() / 60_000L
      return listOf(
        "https://cdn.jsdelivr.net/gh/undone-ze/aplayer@main/latest.json?t=$stamp",
        "https://raw.githubusercontent.com/undone-ze/aplayer/main/latest.json?t=$stamp",
        "https://ghproxy.net/https://raw.githubusercontent.com/undone-ze/aplayer/main/latest.json"
      )
    }
  }
}
