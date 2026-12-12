package com.goob.ddhelper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Base64

class RamFixTest {
    private val scripts = RamFix.Scripts(
        File("src/main/assets/ramfix/dropcache_body.sh").readText(),
        File("src/main/assets/ramfix/ddh_ramfix.sh").readText(),
        File("src/main/assets/ramfix/dropcache_tuning.sh").readText(),
        RamFix.conf(listOf("com.droiddeck.launcher", "ca.dnamobile.droidbridgelauncher")),
    )

    /** AynRamScript 9.0's auto package, unchanged (asa07-salihg/AynRamScript, auto/AYNRAMSCRIPT). */
    @Test fun bundledScriptIsAynRamScript90Unchanged() {
        fun sha(t: String) = MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("9bb48c3f3d37f1ca8a459f5499b1b253280b19145c5ce4698a7d3bf6a7717d1e", sha(scripts.body))
        assertEquals("ee60071204124093e0088ea3bc6af75d75ed09775ef0832e6c632b3660a378b4", sha(scripts.tuning))
        assertTrue(scripts.body.contains("VERSION=9.0"))
        assertTrue(File("src/main/assets/ramfix/LICENSE-AYNRAMSCRIPT.txt").readText().contains("MIT License"))
    }

    /** AYN's Run Script sends one line at a time, so each must be short and complete, and the pieces must rebuild both files. */
    @Test fun runScriptLinesRebuildBothScripts() {
        val lines = RamFix.startLines(scripts)
        assertTrue(lines.all { it.length <= 120 && '\n' !in it && '\'' !in it && '"' !in it })
        assertTrue(lines.first().startsWith("mkdir -p /data/local/tmp/tfx/"))
        assertEquals("sh /data/local/tmp/ddh_ramfix.sh > /dev/null 2>&1 &", lines.last())
        fun raw(prefix: String) = lines.filter { it.startsWith("echo ") && Regex("/$prefix\\d{3}$").containsMatchIn(it) }
            .sortedBy { it.substringAfterLast('/') }
            .joinToString("") { it.removePrefix("echo ").substringBefore(" >") }
            .let { Base64.getDecoder().decode(it) }
        fun rebuild(prefix: String) = String(raw(prefix))
        fun gunzip(prefix: String) = String(java.util.zip.GZIPInputStream(raw(prefix).inputStream()).readBytes())
        assertEquals(scripts.body, gunzip("p"))
        assertEquals(scripts.wrapper, rebuild("q"))
        assertEquals(scripts.tuning, gunzip("r"))
        assertEquals(scripts.conf, rebuild("s"))
        val dir = lines.first().removePrefix("mkdir -p ")
        assertTrue(lines.contains("cat $dir/p* | base64 -d | gzip -d > /data/local/tmp/dropcache_body.sh"))
        assertTrue(lines.contains("cat $dir/s* | base64 -d > /data/local/tmp/dropcache.conf.tfx"))
        assertTrue("${lines.size} lines", lines.size < 330)
    }

    /** The conf passes AynRamScript's own checks: only APPS and NOTIFY, plain package names. */
    @Test fun confIsWhatTheScriptAccepts() {
        assertEquals("# Written by ThorFixer.\nAPPS=com.droiddeck.launcher,ca.dnamobile.droidbridgelauncher\nNOTIFY=off\n", scripts.conf)
        assertTrue(scripts.body.contains("NOTIFY)       case \$value in on|off)"))
    }

    @Test fun bootLinesAddOneLineAndCanTakeItOut() {
        val lines = RamFix.startLines(scripts, boot = true)
        assertTrue(lines.all { it.length <= 120 && '\'' !in it && '"' !in it })
        assertEquals(RamFix.startLines(scripts).last(), lines.last())
        val add = lines.single { it.startsWith("grep -q ddh_ramfix.sh /data/boot_start.sh || ") }
        assertEquals("grep -q ddh_ramfix.sh /data/boot_start.sh || cat /data/local/tmp/ddh_boot.line >> /data/boot_start.sh", add)
        assertTrue(lines.indexOf(add) < lines.size - 1)
        val x = lines.filter { Regex("/t\\d{3}$").containsMatchIn(it) }.joinToString("") { it.removePrefix("echo ").substringBefore(" >") }
        assertEquals("\n${RamFix.BOOT_LINE}\n", String(Base64.getDecoder().decode(x)))
        assertEquals(listOf("sed -i /ddh_ramfix.sh/d /data/boot_start.sh"), RamFix.bootOffLines)
        assertTrue(RamFix.startLines(scripts).none { it.contains("boot_start") })
    }

    @Test fun summaryReadsTheScriptsOwnLines() {
        val log = "11-30 10:00:01 start v7.2 uid=0 pid=5\n" +
            "11-30 10:00:04 DroidDeck started (pid 9): onlined 16 blocks as Movable, offline now 0\n" +
            "11-30 10:01:04 hb free 1258291kB filecache 2000000kB psi_full10 0.12 stall 3ms drops 0 offline_blocks 0\n" +
            "11-30 10:01:07 drop(cache): free 900000kB -> 1800000kB  filecache 3000000kB -> 1300000kB  psi_full10 0.20\n"
        val s = RamFix.summary(log)
        assertTrue(s, s.contains("1 cache drop(s)"))
        assertTrue(s, s.contains("onlined 16 blocks"))
        assertTrue(s, s.contains("1.2 GB free") && s.contains("stall 0.12%"))
        assertEquals("No log yet.", RamFix.summary(""))
    }
}
