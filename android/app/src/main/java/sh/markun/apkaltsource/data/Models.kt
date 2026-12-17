package sh.markun.apkaltsource.data

data class AppItem(
    val name: String,
    val packageName: String,
    val version: String,
    val versionCode: Long,
    val subtitle: String,
    val iconUrl: String?,
    val downloadUrl: String,
    val size: Long,
    val sha256: String?,
    val sourceUrl: String,
)

data class Source(
    val url: String,
    val name: String,
    val subtitle: String,
    val iconUrl: String?,
    val apps: List<AppItem>,
)

/** 取得失敗でもURLだけは一覧に出すためのラッパ */
data class SourceEntry(
    val url: String,
    val source: Source? = null,
    val loading: Boolean = false,
    val error: String? = null,
)
