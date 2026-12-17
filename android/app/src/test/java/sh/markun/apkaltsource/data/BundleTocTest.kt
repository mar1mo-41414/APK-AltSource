package sh.markun.apkaltsource.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** resources/toc.pb は bundletool 1.18.1 が作った実物 (base-master=SDK26-28, base-master_2=SDK29+) */
class BundleTocTest {
    private val toc = javaClass.getResourceAsStream("/toc.pb")!!.readBytes()

    @Test fun parses_two_sdk_variants() {
        val v = BundleToc.parse(toc)
        assertEquals(listOf(26, 29), v.map { it.minSdk }.sorted())
    }

    @Test fun sdk35_uses_master_2() {
        val p = BundleToc.pathsFor(toc, 35)!!
        assertTrue("splits/base-master_2.apk" in p)
        assertTrue("splits/base-master.apk" !in p)
        assertTrue("splits/base-x86_64.apk" in p)
    }

    @Test fun sdk27_uses_master() {
        val p = BundleToc.pathsFor(toc, 27)!!
        assertTrue("splits/base-master.apk" in p)
        assertTrue("splits/base-master_2.apk" !in p)
    }

    @Test fun below_all_variants_is_null() = assertNull(BundleToc.pathsFor(toc, 25))

    @Test fun garbage_is_null_not_crash() = assertNull(BundleToc.pathsFor(byteArrayOf(0x0a, 0x7f, 1, 2), 35))

    @Test fun selection_with_toc_has_single_base() {
        val names = listOf("splits/base-master.apk", "splits/base-master_2.apk", "splits/base-x86_64.apk",
            "splits/base-xxhdpi.apk", "splits/base-ja.apk", "splits/base-en.apk")
        val allowed = BundleToc.pathsFor(toc, 35)!!.toSet()
        val r = SplitSelector.select(names, listOf("x86_64"), 420, listOf("ja"), allowed)
        assertEquals(
            setOf("splits/base-master_2.apk", "splits/base-x86_64.apk", "splits/base-xxhdpi.apk",
                "splits/base-ja.apk", "splits/base-en.apk"),
            r.entries.toSet(),
        )
    }
}
