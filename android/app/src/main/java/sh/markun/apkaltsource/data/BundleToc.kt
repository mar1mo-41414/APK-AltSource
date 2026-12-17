package sh.markun.apkaltsource.data

/**
 * bundletool が作る .apks の目次 `toc.pb` (BuildApksResult, protobuf) の最小リーダー。
 *
 * .apks には SDK 範囲ごとの「バリアント」があり (例: base-master.apk は SDK 26-28 用、
 * base-master_2.apk は SDK 29+ 用)、全部入れるとベースが重複して失敗する。
 * そこで端末の SDK に合うバリアントのファイルパスだけを返す。
 *
 * 使うフィールド (apk_set.proto):
 *   BuildApksResult.variant(1) -> Variant
 *   Variant.targeting(1).sdk_version_targeting(1).value(1).min(1).value(1) = 最小SDK
 *   Variant.apk_set(2).apk_description(2).path(2) = APK パス
 * ライブラリを足さないために必要な分だけ手で読む。
 */
object BundleToc {
    data class Variant(val minSdk: Int, val paths: List<String>)

    private class Reader(val b: ByteArray, var i: Int = 0, val end: Int = b.size) {
        fun more() = i < end
        fun varint(): Long {
            var r = 0L; var s = 0
            while (true) {
                val x = b[i++].toInt() and 0xff
                r = r or ((x and 0x7f).toLong() shl s)
                if (x and 0x80 == 0) return r
                s += 7
            }
        }
        /** 次のフィールド。length-delimited なら (field, 範囲) 、varint なら (field, 値) */
        fun next(): Field {
            val k = varint(); val f = (k shr 3).toInt()
            return when ((k and 7).toInt()) {
                0 -> Field(f, varint(), null)
                1 -> { i += 8; Field(f, 0, null) }
                5 -> { i += 4; Field(f, 0, null) }
                2 -> { val len = varint().toInt(); val sub = Reader(b, i, i + len); i += len; Field(f, 0, sub) }
                else -> error("unsupported wire type")
            }
        }
    }

    private class Field(val num: Int, val value: Long, val sub: Reader?)

    private inline fun Reader.forEachField(block: (Field) -> Unit) { while (more()) block(next()) }

    fun parse(toc: ByteArray): List<Variant> {
        val out = mutableListOf<Variant>()
        Reader(toc).forEachField { top ->
            if (top.num == 1 && top.sub != null) out += parseVariant(top.sub)
        }
        return out
    }

    private fun parseVariant(r: Reader): Variant {
        var minSdk = 0
        val paths = mutableListOf<String>()
        r.forEachField { f ->
            when {
                f.num == 1 && f.sub != null -> minSdk = parseMinSdk(f.sub)
                f.num == 2 && f.sub != null -> f.sub.forEachField { d ->      // ApkSet
                    if (d.num == 2 && d.sub != null) d.sub.forEachField { x ->  // ApkDescription
                        if (x.num == 2 && x.sub != null) paths += String(x.sub.b, x.sub.i, x.sub.end - x.sub.i, Charsets.UTF_8)
                    }
                }
            }
        }
        return Variant(minSdk, paths)
    }

    /** VariantTargeting -> sdk_version_targeting -> value -> min -> value */
    private fun parseMinSdk(targeting: Reader): Int {
        var min = 0
        targeting.forEachField { t ->
            if (t.num == 1 && t.sub != null) t.sub.forEachField { sdkT ->              // SdkVersionTargeting
                if (sdkT.num == 1 && sdkT.sub != null) sdkT.sub.forEachField { sv ->    // SdkVersion
                    if (sv.num == 1 && sv.sub != null) sv.sub.forEachField { i32 -> if (i32.num == 1) min = i32.value.toInt() }
                }
            }
        }
        return min
    }

    /** 端末 SDK に合うバリアント (minSdk <= sdk で最大) のパス。バリアントが無ければ null */
    fun pathsFor(toc: ByteArray, sdk: Int): List<String>? =
        runCatching { parse(toc) }.getOrNull()
            ?.filter { it.minSdk <= sdk && it.paths.isNotEmpty() }
            ?.maxByOrNull { it.minSdk }
            ?.paths
}
