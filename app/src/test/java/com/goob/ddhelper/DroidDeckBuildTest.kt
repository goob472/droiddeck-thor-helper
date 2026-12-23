package com.goob.ddhelper

import com.goob.ddhelper.DroidDeckBuild.Fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DroidDeckBuildTest {
    private val sky = GameDb.parse(File("src/main/assets/games.json").readText()).single { it.id == "sky" }
    private val needs = sky.needsBuild!!
    private val pkg = "com.droiddeck.launcher"

    private fun build(version: String?, commit: String, at: Long, sha: String) =
        """{"version":${version?.let { "\"$it\"" }},"commit":"$commit","committedAt":$at,"apks":{"$pkg":{"sha256":"$sha"}}}"""

    // Real commit times: 0.8.0085, the last Preview before the fix was complete, and the first with it.
    private val catalog = """{"stable":${build("0.8.0085", "2934f5b96a00", 1797020757000, "aa")},
        "preview":${build(null, "8271e38f0000", 1797953317000, "cc")},
        "previews":[${build(null, "8271e38f0000", 1797953317000, "cc")},${build(null, "43406def0000", 1797938792000, "bb")}],
        "tests":[${build(null, "ffffffff0000", 1799000000000, "dd")}]}"""

    private fun verdict(version: String, sha: String) =
        DroidDeckBuild.verdict(DroidDeckBuild.newerThan(version, needs.afterStable), DroidDeckBuild.find(catalog, pkg, sha), needs)

    @Test fun tellsPreviewsApartByChecksum() {
        assertEquals(Fix.MISSING, verdict("0.8.0085", "aa"))
        assertEquals(Fix.MISSING, verdict("0.8.0085", "bb"))
        assertEquals(Fix.HAS, verdict("0.8.0085", "CC"))
        assertEquals("DroidDeck Preview 8271e38", DroidDeckBuild.find(catalog, pkg, "cc")!!.label)
        assertEquals("DroidDeck 0.8.0085", DroidDeckBuild.find(catalog, pkg, "aa")!!.label)
    }

    @Test fun unknownBuildsAreNotGuessed() {
        assertEquals(Fix.UNKNOWN, verdict("0.8.0085", "dd"))   // a test build may or may not include it
        assertEquals(Fix.UNKNOWN, verdict("0.8.0085", "zz"))
        assertEquals(Fix.UNKNOWN, verdict("fake-for-tests", "zz"))
        assertNull(DroidDeckBuild.find(catalog, "com.tencent.ig", "aa"))
    }

    @Test fun olderAndNewerStablesNeedNoCatalog() {
        for (v in listOf("0.8.0090", "0.8.1", "0.9", "1.0.0")) assertEquals(v, Fix.HAS, verdict(v, "zz"))
        for (v in listOf("0.8.0", "0.7.11", "0.8.0080")) assertEquals(v, Fix.MISSING, verdict(v, "zz"))
        assertEquals(0, DroidDeckBuild.newerThan("0.8.0085", "0.8.0085"))
    }

    @Test fun skyEntry() {
        assertEquals(2325290L, sky.steamAppId)
        assertEquals(listOf("Sky.exe"), sky.detectFiles)
        assertEquals("1", sky.settings.env["FEX_TSOENABLED"])
        assertTrue(sky.notes.any { it.contains("Connect to the internet to continue playing") })
    }
}
