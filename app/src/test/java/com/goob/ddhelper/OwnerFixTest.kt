package com.goob.ddhelper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class OwnerFixTest {
    private val script = File("src/main/assets/launcherfix/tfx_owner.sh").readText()
    private val t = OwnerFix.DROIDBRIDGE

    /** AYN's Run Script sends one line at a time, so each must be short and complete, and the pieces must rebuild the script. */
    @Test fun runScriptLinesRebuildTheScript() {
        val lines = OwnerFix.lines(script, t)
        assertTrue(lines.all { it.length <= 120 && '\n' !in it && '\'' !in it && '"' !in it })
        assertTrue(lines.first().startsWith("mkdir -p /data/local/tmp/tfx/"))
        assertEquals("cat ${lines.first().removePrefix("mkdir -p ")}/p* | base64 -d > /data/local/tmp/tfx_owner.sh", lines[lines.size - 2])
        assertEquals("sh /data/local/tmp/tfx_owner.sh ca.dnamobile.droidbridgelauncher > /dev/null 2>&1 &", lines.last())
        val rebuilt = lines.filter { Regex("/p\\d{3}$").containsMatchIn(it) }
            .joinToString("") { it.removePrefix("echo ").substringBefore(" >") }
        assertEquals(script, String(Base64.getDecoder().decode(rebuilt)))
    }

    @Test fun scriptFixesOwnerModeAndLabelsOfTheWholeFolder() {
        assertTrue(script.contains("D=/data/media/0/Android/data/\$P"))
        assertTrue(script.contains("chown -R \"\$u:\$g\" \"\$D\""))
        assertTrue(script.contains("chmod -R u+rwX,g+rwX \"\$D\""))
        assertTrue(script.contains("restorecon -R \"\$D\""))
        assertTrue(!script.contains("\r"))
    }

    @Test fun summaryShowsTheResultLine() {
        val r = "12-11 10:00:01 file access fix for x (uid=0)\napp owner: 10158:1078\nRESULT: done. 12 item(s) given back to the app; everything in the folder is now its own.\n"
        assertEquals("Last run 12-11 10:00:01: done. 12 item(s) given back to the app; everything in the folder is now its own.", OwnerFix.summary(r))
        assertEquals("Not run yet.", OwnerFix.summary(null))
    }
}
