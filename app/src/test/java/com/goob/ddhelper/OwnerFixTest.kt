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
        val withIds = OwnerFix.lines(script, t, "ca.dnamobile.droidbridgelauncher 10158 10234")
        assertEquals("sh /data/local/tmp/tfx_owner.sh ca.dnamobile.droidbridgelauncher 10158 10234 > /dev/null 2>&1 &", withIds.last())
        assertTrue(withIds.all { it.length <= 120 })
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

    /** Store build, the developer's other builds, and a launcher label; unrelated apps named DroidBridge are ignored. */
    @Test fun findsDroidBridgeUnderOtherPackageNames() {
        fun pick(vararg apps: Pair<String, String>) = OwnerFix.pick(apps.toList(), t)
        assertEquals("ca.dnamobile.droidbridgelauncher", pick("x.y" to "Other", "ca.dnamobile.droidbridgelauncher" to "DroidBridge Launcher"))
        assertEquals("ca.dnamobile.droidbridgelauncher.debug", pick("ca.dnamobile.droidbridgelauncher.debug" to "DroidBridge Launcher Debug"))
        assertEquals("ca.dnamobile.droidbridgelauncher.obfdebug", pick("ca.dnamobile.droidbridgelauncher.obfdebug" to "DBL"))
        assertEquals("com.example.dbl", pick("com.example.dbl" to "DroidBridge Launcher (fork)"))
        assertEquals(null, pick("com.zephyr.droidbridge" to "DroidBridge", "net.kdt.pojavlaunch" to "PojavLauncher"))
    }

    /** The root helper's setup is one Run Script file that must rebuild the helper exactly. */
    @Test fun rootHelperSetupLinesRebuildTheHelper() {
        val agent = File("src/main/assets/launcherfix/tfx_agent.sh").readText()
        val lines = RunScript.bundle(listOf(RunScript.Part(RootAgent.SCRIPT, agent)), "sh ${RootAgent.SCRIPT} install 10192 > /dev/null 2>&1 &")
        assertTrue(lines.all { it.length <= 120 && '\n' !in it && '\'' !in it && '"' !in it })
        assertEquals("sh /data/local/tmp/tfx_agent.sh install 10192 > /dev/null 2>&1 &", lines.last())
        val rebuilt = lines.filter { Regex("/p\\d{3}$").containsMatchIn(it) }
            .joinToString("") { it.removePrefix("echo ").substringBefore(" >") }
            .let { String(Base64.getDecoder().decode(it)) }
        assertEquals(agent, rebuilt)
        for (f in listOf("tfx_agent.sh", "tfx_owner.sh", "tfx_neoforge.sh"))
            assertTrue(f, !File("src/main/assets/launcherfix/$f").readText().contains("\r"))
    }

    @Test fun neoForgeVersionsAndInstallerUrl() {
        assertTrue(OwnerFix.validVersion("21.1.268"))
        assertTrue(OwnerFix.validVersion("21.4.0-beta"))
        assertTrue(!OwnerFix.validVersion("21.1.268; rm -rf /"))
        assertTrue(!OwnerFix.validVersion(""))
        assertEquals("https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.268/neoforge-21.1.268-installer.jar",
            OwnerFix.installerUrl("21.1.268"))
        assertEquals("arm64", OwnerFix.jreFor(arrayOf("arm64-v8a"))?.abi)
        assertEquals(null, OwnerFix.jreFor(arrayOf("riscv64")))
    }

    @Test fun summaryShowsTheResultLine() {
        val r = "12-11 10:00:01 file access fix for x (uid=0)\napp owner: 10158:1078\nRESULT: done. 12 item(s) given back to the app; everything in the folder is now its own.\n"
        assertEquals("Last run 12-11 10:00:01: done. 12 item(s) given back to the app; everything in the folder is now its own.", OwnerFix.summary(r))
        assertEquals("Not run yet.", OwnerFix.summary(null))
    }
}
