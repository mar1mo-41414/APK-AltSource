package sh.markun.apkaltsource.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitSelectorTest {
    private val bundletool = listOf(
        "toc.pb", "splits/base-master.apk", "splits/base-master_2.apk",
        "splits/base-arm64_v8a.apk", "splits/base-armeabi_v7a.apk", "splits/base-x86_64.apk",
        "splits/base-ldpi.apk", "splits/base-mdpi.apk", "splits/base-hdpi.apk", "splits/base-xhdpi.apk",
        "splits/base-xxhdpi.apk", "splits/base-xxxhdpi.apk", "splits/base-tvdpi.apk",
        "splits/base-en.apk", "splits/base-ja.apk", "splits/base-fr.apk",
    )
    private val apkpure = listOf(
        "com.x.apk", "config.arm64_v8a.apk", "config.armeabi_v7a.apk", "config.xxhdpi.apk",
        "config.xhdpi.apk", "config.ja.apk", "config.fr.apk", "config.zh_rCN.apk", "manifest.json", "icon.png",
    )
    private val apkmirror = listOf(
        "base.apk", "split_config.arm64_v8a.apk", "split_config.x86_64.apk",
        "split_config.xxhdpi.apk", "split_config.ja.apk", "split_feature_video.apk", "info.json",
    )

    @Test fun bundletool_arm64_xxhdpi_ja() {
        val r = SplitSelector.select(bundletool, listOf("arm64-v8a", "armeabi-v7a"), 440, listOf("ja"))
        assertEquals(
            setOf("splits/base-master.apk", "splits/base-master_2.apk", "splits/base-arm64_v8a.apk",
                "splits/base-xxhdpi.apk", "splits/base-ja.apk", "splits/base-en.apk"),
            r.entries.toSet(),
        )
        assertTrue(r.warnings.isEmpty())
    }

    @Test fun density_picks_nearest_higher_else_largest() {
        fun pick(dpi: Int) = SplitSelector.select(bundletool, listOf("x86_64"), dpi, listOf("en")).entries
            .first { SplitSelector.classify(it).kind == SplitSelector.Kind.Density }
        assertEquals("splits/base-mdpi.apk", pick(160))
        assertEquals("splits/base-hdpi.apk", pick(200 + 30))      // 230 -> 240
        assertEquals("splits/base-xxxhdpi.apk", pick(560))
        assertEquals("splits/base-xxxhdpi.apk", pick(700))        // 上限超えは最大
    }

    @Test fun abi_follows_device_preference_order() {
        val r = SplitSelector.select(apkpure, listOf("armeabi-v7a"), 480, listOf("en"))
        assertTrue("config.armeabi_v7a.apk" in r.entries)
        assertTrue("config.arm64_v8a.apk" !in r.entries)
    }

    @Test fun apkpure_layout() {
        val r = SplitSelector.select(apkpure, listOf("arm64-v8a"), 480, listOf("zh", "ja"))
        assertEquals(
            setOf("com.x.apk", "config.arm64_v8a.apk", "config.xxhdpi.apk", "config.ja.apk", "config.zh_rCN.apk"),
            r.entries.toSet(),
        )
    }

    @Test fun apkmirror_layout_installs_feature_splits() {
        val r = SplitSelector.select(apkmirror, listOf("arm64-v8a"), 420, listOf("en"))
        assertEquals(
            setOf("base.apk", "split_config.arm64_v8a.apk", "split_config.xxhdpi.apk", "split_feature_video.apk"),
            r.entries.toSet(),
        )
    }

    @Test fun missing_abi_is_warned() {
        val r = SplitSelector.select(apkmirror, listOf("riscv64"), 420, listOf("en"))
        assertTrue(r.warnings.any { "ABI" in it })
    }

    @Test fun standalones_and_asset_slices_are_ignored() {
        val r = SplitSelector.select(
            listOf("universal.apk", "standalones/standalone-hdpi.apk", "asset-slices/pack.apk"), listOf("arm64-v8a"), 320, listOf("en"),
        )
        assertEquals(listOf("universal.apk"), r.entries)
    }

    // ---- APKPure の実物 (.xapk) の中身より ----
    @Test fun real_genshin_feature_split_without_config_prefix() {
        val names = listOf("com.miHoYo.GenshinImpact.apk", "icon.png", "AssetBundles.apk", "config.arm64_v8a.apk", "manifest.json")
        val r = SplitSelector.select(names, listOf("arm64-v8a", "armeabi-v7a"), 440, listOf("ja"))
        assertEquals(setOf("com.miHoYo.GenshinImpact.apk", "AssetBundles.apk", "config.arm64_v8a.apk"), r.entries.toSet())
        assertTrue(r.warnings.isEmpty())
    }

    @Test fun real_chrome_on_demand_and_chrome_splits_are_installed() {
        val names = listOf("com.android.chrome.apk", "chrome.apk", "config.en.apk", "on_demand.apk", "manifest.json")
        val r = SplitSelector.select(names, listOf("arm64-v8a"), 440, listOf("ja"))
        assertEquals(setOf("com.android.chrome.apk", "chrome.apk", "config.en.apk", "on_demand.apk"), r.entries.toSet())
    }

    @Test fun real_x_single_density_even_if_device_is_denser() {
        val names = listOf("com.twitter.android.apk", "icon.png", "config.arm64_v8a.apk", "config.en.apk", "config.mdpi.apk", "manifest.json")
        val r = SplitSelector.select(names, listOf("arm64-v8a"), 440, listOf("ja"))
        assertEquals(setOf("com.twitter.android.apk", "config.arm64_v8a.apk", "config.en.apk", "config.mdpi.apk"), r.entries.toSet())
    }

    @Test fun real_instagram_no_abi_split_is_not_a_warning() {
        val names = listOf("com.instagram.android.apk", "icon.png", "config.xxhdpi.apk", "manifest.json")
        val r = SplitSelector.select(names, listOf("arm64-v8a"), 440, listOf("ja"))
        assertEquals(setOf("com.instagram.android.apk", "config.xxhdpi.apk"), r.entries.toSet())
        assertTrue(r.warnings.isEmpty())
    }
}
