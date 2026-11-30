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
    )

    @Test fun bundledScriptIsTheIssuesV72Unchanged() {
        val sha = MessageDigest.getInstance("SHA-256").digest(scripts.body.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("b4d416485a6f666419482673b1f9feb7b2a50001cbc3867cb2b25844cbd88283", sha)
        assertTrue(File("src/main/assets/ramfix/LICENSE-AYNRAMSCRIPT.txt").readText().contains("MIT License"))
    }

    /** AYN's Run Script sends one line at a time, so each must be short and complete, and the pieces must rebuild both files. */
    @Test fun runScriptLinesRebuildBothScripts() {
        val lines = RamFix.startLines(scripts)
        assertTrue(lines.all { it.length <= 120 && '\n' !in it && '\'' !in it && '"' !in it })
        assertTrue(lines.first().startsWith("mkdir -p /data/local/tmp/ddh/"))
        assertEquals("sh /data/local/tmp/ddh_ramfix.sh > /dev/null 2>&1 &", lines.last())
        fun rebuild(prefix: String) = lines.filter { it.startsWith("echo ") && Regex("/$prefix\\d{3}$").containsMatchIn(it) }
            .sortedBy { it.substringAfterLast('/') }
            .joinToString("") { it.removePrefix("echo ").substringBefore(" >") }
            .let { String(Base64.getDecoder().decode(it)) }
        assertEquals(scripts.body, rebuild("b"))
        assertEquals(scripts.wrapper, rebuild("w"))
    }

    @Test fun bootLinesAddOneLineAndCanTakeItOut() {
        val lines = RamFix.startLines(scripts, boot = true)
        assertTrue(lines.all { it.length <= 120 && '\'' !in it && '"' !in it })
        assertEquals(RamFix.startLines(scripts).last(), lines.last())
        val add = lines.single { it.startsWith("grep -q ddh_ramfix.sh /data/boot_start.sh || ") }
        assertTrue(add.endsWith(">> /data/boot_start.sh"))
        val x = lines.filter { Regex("/x\\d{3}$").containsMatchIn(it) }.joinToString("") { it.removePrefix("echo ").substringBefore(" >") }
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
