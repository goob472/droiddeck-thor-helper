package com.goob.ddhelper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PatchTest {
    private val games = GameDb.parse(File("src/main/assets/games.json").readText()).associateBy { it.id }

    @Test fun patchKeepsSizeAndUndoesExactly() {
        val find = "blob_vo_inkd".toByteArray(); val with = "blob_vo_none".toByteArray()
        val raw = byteArrayOf(0, -1) + find + "_01".toByteArray() + byteArrayOf(-128, 0) + find
        val at = Patch.find(raw, find)
        assertEquals(listOf(2, 19), at)
        val out = Patch.put(raw, at, with)
        assertEquals(raw.size, out.size)
        assertTrue(Patch.find(out, find).isEmpty()); assertEquals(at, Patch.find(out, with))
        assertArrayEquals(raw, Patch.put(out, at, find))
        assertFalse(Patch.matches(raw, raw.size - 3, find))
        assertTrue(Patch.find(byteArrayOf(1), find).isEmpty())
    }

    @Test fun deBlobEntries() {
        assertEquals(532320L, games.getValue("deblob").steamAppId)
        val two = games.getValue("deblob2")
        assertEquals(563190L, two.steamAppId)
        for (g in listOf(games.getValue("deblob"), two)) {
            assertEquals("dxgi.maxFrameRate = 60", g.settings.env["DXVK_CONFIG"])
            assertEquals("renameFiles", g.tweaks.single().type)
        }
        val t = two.extras.single().tweaks.single().json
        assertEquals("replaceBytes", two.extras.single().tweaks.single().type)
        // A different length would corrupt the sound index.
        assertEquals(t.getString("find").length, t.getString("with").length)
    }
}
