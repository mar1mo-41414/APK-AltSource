package sh.markun.apkaltsource.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** ソースURLの永続化 + AltSource JSON の取得/パース */
class SourceRepository(context: Context) {
    private val prefs = context.getSharedPreferences("sources", Context.MODE_PRIVATE)

    fun urls(): List<String> {
        val arr = JSONArray(prefs.getString("urls", "[]"))
        return List(arr.length()) { arr.getString(it) }
    }

    fun saveUrls(urls: List<String>) {
        prefs.edit().putString("urls", JSONArray(urls).toString()).apply()
    }

    fun cached(url: String): Source? =
        prefs.getString("cache:$url", null)?.let { runCatching { parse(url, it) }.getOrNull() }

    suspend fun fetch(url: String): Source = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("Accept", "application/json")
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val src = parse(url, text)
            prefs.edit().putString("cache:$url", text).apply()
            src
        } finally {
            conn.disconnect()
        }
    }

    fun forget(url: String) {
        prefs.edit().remove("cache:$url").apply()
    }

    companion object {
        private fun JSONObject.str(key: String): String? =
            if (has(key) && !isNull(key)) optString(key).ifBlank { null } else null

        fun parse(sourceUrl: String, text: String): Source {
            val root = JSONObject(text)
            val apps = root.optJSONArray("apps") ?: JSONArray()
            val items = ArrayList<AppItem>()
            for (i in 0 until apps.length()) {
                val a = apps.getJSONObject(i)
                val pkg = a.str("bundleIdentifier") ?: continue
                // 新形式 versions[0] を優先、無ければトップレベル(旧形式)
                val v = a.optJSONArray("versions")?.optJSONObject(0) ?: a
                val dl = v.str("downloadURL") ?: a.str("downloadURL") ?: continue
                items += AppItem(
                    name = a.str("name") ?: pkg,
                    packageName = pkg,
                    version = v.str("version") ?: "?",
                    versionCode = v.str("buildVersion")?.toLongOrNull() ?: 0L,
                    subtitle = a.str("subtitle") ?: pkg,
                    iconUrl = a.str("iconURL"),
                    downloadUrl = dl,
                    size = v.optLong("size", 0L),
                    sha256 = v.str("sha256"),
                    sourceUrl = sourceUrl,
                )
            }
            return Source(
                url = sourceUrl,
                name = root.str("name") ?: sourceUrl,
                subtitle = root.str("subtitle") ?: root.str("description") ?: "",
                iconUrl = root.str("iconURL") ?: items.firstOrNull()?.iconUrl,
                apps = items,
            )
        }
    }
}
