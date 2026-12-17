package sh.markun.apkaltsource.data

/**
 * split APK バンドル (.xapk / .apks / .apkm) の中身から、端末に入れる APK を選ぶ。
 *
 * 命名の慣習 (どれも「接頭辞を外した残り = 設定名 (token)」で判定する):
 *   bundletool  splits/base-arm64_v8a.apk, base-xxhdpi.apk, base-ja.apk, base-master.apk
 *   APKPure     <package>.apk, config.arm64_v8a.apk, config.ja.apk, config.xxhdpi.apk
 *   APKMirror   base.apk, split_config.arm64_v8a.apk, split_config.ja.apk
 * 設定名が ABI / 解像度 / 言語ならその端末に合う 1 つ(言語は複数)だけ、
 * それ以外 (ベース、master、機能分割) は全部入れる。
 */
object SplitSelector {
    private val ABIS = setOf("arm64_v8a", "armeabi_v7a", "armeabi", "x86", "x86_64", "mips", "mips64", "riscv64")
    private val DENSITIES = mapOf(
        "ldpi" to 120, "mdpi" to 160, "tvdpi" to 213, "hdpi" to 240,
        "xhdpi" to 320, "xxhdpi" to 480, "xxxhdpi" to 640,
    )
    private val LANG = Regex("^[a-z]{2,3}(_r?[a-z0-9]{2,4})?$")
    private val SKIP_DIRS = listOf("standalones/", "instant/", "asset-slices/", "archive/")

    enum class Kind { Always, Abi, Density, Language }

    data class Item(val entry: String, val kind: Kind, val token: String)

    data class Result(val entries: List<String>, val warnings: List<String>)

    /** 設定名。ベース/機能分割のように設定を持たないものは null */
    fun token(entry: String): String? {
        var b = entry.substringAfterLast('/').lowercase().removeSuffix(".apk")
        b = b.removePrefix("split_").removePrefix("split-")
        return when {
            b.startsWith("config.") -> b.removePrefix("config.")
            b.startsWith("base-") -> b.removePrefix("base-")
            else -> null
        }?.replace('-', '_')
    }

    fun classify(entry: String): Item {
        val t = token(entry) ?: return Item(entry, Kind.Always, "")
        val kind = when {
            t in ABIS -> Kind.Abi
            t in DENSITIES -> Kind.Density
            t.startsWith("master") -> Kind.Always
            LANG.matches(t) -> Kind.Language
            else -> Kind.Always
        }
        return Item(entry, kind, t)
    }

    /**
     * @param abis 端末の ABI (優先順、Build.SUPPORTED_ABIS)
     * @param densityDpi 端末の densityDpi
     * @param languages 端末の言語 (例 "ja", "en")
     * @param allowed toc.pb から決めた、このバリアントで使えるパス。null なら名前だけで判断する
     */
    fun select(
        entries: List<String>, abis: List<String>, densityDpi: Int, languages: List<String>,
        allowed: Set<String>? = null,
    ): Result {
        val items = entries
            .filter { it.endsWith(".apk", ignoreCase = true) }
            .filter { if (allowed != null) it in allowed else SKIP_DIRS.none { d -> it.startsWith(d, true) } }
            .map(::classify)
        val warnings = mutableListOf<String>()
        val out = mutableListOf<String>()

        out += items.filter { it.kind == Kind.Always }.map { it.entry }

        // ABI: 端末の優先順で最初に見つかった 1 つだけ
        val abiItems = items.filter { it.kind == Kind.Abi }
        if (abiItems.isNotEmpty()) {
            val prefs = abis.map { it.lowercase().replace('-', '_') }
            val pick = prefs.firstNotNullOfOrNull { a -> abiItems.firstOrNull { it.token == a } }
            if (pick != null) out += pick.entry else warnings += "対応するABIの分割がありません"
        }

        // 解像度: 端末以上で最も近いもの、無ければ最大のもの
        val denItems = items.filter { it.kind == Kind.Density }
        if (denItems.isNotEmpty()) {
            val withDpi = denItems.map { it to (DENSITIES[it.token] ?: 160) }
            val pick = withDpi.filter { it.second >= densityDpi }.minByOrNull { it.second }
                ?: withDpi.maxByOrNull { it.second }
            if (pick != null) out += pick.first.entry
        }

        // 言語: 端末の言語 + 英語
        val want = (languages.map { it.lowercase() } + "en").toSet()
        out += items.filter { it.kind == Kind.Language && it.token.substringBefore('_') in want }.map { it.entry }

        if (out.isEmpty()) warnings += "インストール対象のAPKが見つかりません"
        return Result(out, warnings)
    }
}
