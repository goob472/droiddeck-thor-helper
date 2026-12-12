package com.goob.ddhelper

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * The AYN Thor RAM fix from DroidDeck issue #3324: AynRamScript's dropcache_body.sh (9.0, MIT) keeps
 * the page cache small while DroidDeck runs and switches Qualcomm's parked RAM on first, so a GPU
 * allocation burst on a loading screen doesn't stall memory long enough for lmkd to kill DroidDeck.
 *
 * It needs root. With Magisk-style `su` the app starts it directly. Otherwise the app writes a script
 * for the Thor's Settings > Handheld Settings > Run Script (as Root), which sends a file to AYN's root
 * service one line at a time: so every line is a short command on its own, and the two scripts reach
 * /data/local/tmp as base64 pieces that the last lines put back together.
 */
object RamFix {
    const val TMP = "/data/local/tmp"
    const val BODY = "$TMP/dropcache_body.sh"
    const val WRAPPER = "$TMP/ddh_ramfix.sh"
    const val LOG = "$TMP/dropcache_log.txt"
    const val STOP = "$TMP/dropcache_stop"
    const val START_FILE = "ddh_ramfix_start.sh"
    const val STOP_FILE = "ddh_ramfix_stop.sh"
    const val BOOT_ON_FILE = "ddh_ramfix_boot_on.sh"
    const val BOOT_OFF_FILE = "ddh_ramfix_boot_off.sh"
    /** AYN's pservice runs `sh /data/boot_start.sh &` as root at every boot. */
    const val BOOT = "/data/boot_start.sh"
    /** The line this app adds to it; the leading newline keeps it off a last line with no newline. */
    const val BOOT_LINE = "sh $WRAPPER > /dev/null 2>&1 &"
    const val DOWNLOAD_DIR = "Download/ThorFixer"
    private const val PIECE = 76

    const val TUNING = "$TMP/dropcache_tuning.sh"
    /** ThorFixer's part of dropcache.conf; the wrapper merges it into the shared file. */
    const val CONF = "$TMP/dropcache.conf.tfx"

    /** AynRamScript's engine and tuning, ThorFixer's wrapper, and the dropcache.conf it writes. */
    data class Scripts(val body: String, val wrapper: String, val tuning: String, val conf: String)

    /** Apps the script watches: DroidDeck, and DroidBridge Launcher when it's installed. */
    fun apps(ctx: Context): List<String> =
        listOf("com.droiddeck.launcher") + listOfNotNull(OwnerFix.findInstalled(ctx, OwnerFix.DROIDBRIDGE)?.pkg)

    /**
     * dropcache.conf: the apps to watch, and no notification of its own (that needs AynRamScript's
     * window program, which ThorFixer doesn't ship; ThorFixer shows the state instead).
     */
    fun conf(apps: List<String>) = "# Written by ThorFixer.\nAPPS=${apps.joinToString(",")}\nNOTIFY=off\n"

    fun scripts(ctx: Context) = Scripts(
        ctx.assets.open("ramfix/dropcache_body.sh").bufferedReader().readText(),
        ctx.assets.open("ramfix/ddh_ramfix.sh").bufferedReader().readText(),
        ctx.assets.open("ramfix/dropcache_tuning.sh").bufferedReader().readText(),
        conf(apps(ctx)),
    ).also { RootAgent.dir(ctx) }   // the folder the wrapper also copies its state and log to

    private fun hash(s: Scripts) = MessageDigest.getInstance("SHA-256")
        .digest(listOf(s.body, s.wrapper, s.tuning, s.conf).joinToString("\u0000").toByteArray()).joinToString("") { "%02x".format(it) }.take(8)

    /**
     * Lines for AYN's Run Script: each one a complete, short command. With [boot], the start line is
     * also added to /data/boot_start.sh, once, keeping whatever else that file runs.
     */
    fun startLines(s: Scripts, boot: Boolean = false): List<String> {
        val dir = "$TMP/ddh/${hash(s)}"
        val out = arrayListOf("mkdir -p $dir")
        fun pieces(prefix: String, bytes: ByteArray) =
            Base64.getEncoder().encodeToString(bytes).chunked(PIECE).forEachIndexed { i, p ->
                out += "echo $p > $dir/$prefix%03d".format(i)
            }
        fun pieces(prefix: String, text: String) = pieces(prefix, text.toByteArray())
        // AynRamScript 9.0's engine is about 35 KB: gzipped, the Run Script file is about a third as long.
        pieces("b", gzip(s.body))
        pieces("w", s.wrapper)
        pieces("t", gzip(s.tuning))
        pieces("c", s.conf)
        if (boot) pieces("x", "\n$BOOT_LINE\n")
        out += "cat $dir/b* | base64 -d | gzip -d > $BODY"
        out += "cat $dir/w* | base64 -d > $WRAPPER"
        out += "cat $dir/t* | base64 -d | gzip -d > $TUNING"
        out += "cat $dir/c* | base64 -d > $CONF"
        if (boot) out += "grep -q ddh_ramfix.sh $BOOT || cat $dir/x* | base64 -d >> $BOOT"
        out += "sh $WRAPPER > /dev/null 2>&1 &"
        return out
    }

    val stopLines = listOf("touch $STOP")

    fun gzip(text: String): ByteArray = java.io.ByteArrayOutputStream().also { b ->
        java.util.zip.GZIPOutputStream(b).use { it.write(text.toByteArray()) }
    }.toByteArray()

    /** Takes this app's line out of /data/boot_start.sh and leaves the rest of it alone. */
    val bootOffLines = listOf("sed -i /ddh_ramfix.sh/d $BOOT")

    // ---------- root through su ----------

    private val suPaths = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/su/bin/su")

    /** Whether "su -c id -u" gave 0 (null = not tried yet). Some root managers only show su to apps they
     *  allowed, so it's tried even when none of the usual paths exists. */
    @Volatile private var suWorks: Boolean? = null

    private fun suBinary() = suWorks == true || suPaths.any { File(it).exists() }

    /** Tries su: true = root, false = a su refused or failed, null = there's no su at all. */
    fun probeSu(): Boolean? {
        val out = runCatching {
            val p = ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
            p.outputStream.close()
            val o = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(30, TimeUnit.SECONDS)) { p.destroy(); "" } else o.takeIf { p.exitValue() == 0 } ?: ""
        }.getOrNull() ?: run { suWorks = false; return null }   // no su binary to start
        suWorks = out.trim() == "0"
        return suWorks
    }

    /** A root route is there: Magisk-style su, or Shizuku running as root and allowed for ThorFixer. */
    fun suInstalled() = suBinary() || ShizukuRoot.ready()

    /** Runs [cmd] as root with [stdin], through su or else root Shizuku; null if neither works. */
    fun su(cmd: String, stdin: String = "", timeoutS: Long = 30): String? =
        (if (suBinary()) suOnly(cmd, stdin, timeoutS) else null) ?: ShizukuRoot.sh(cmd, stdin, timeoutS)

    private fun suOnly(cmd: String, stdin: String, timeoutS: Long): String? = runCatching {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        p.outputStream.use { it.write(stdin.toByteArray()) }
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroy(); return null }
        out.takeIf { p.exitValue() == 0 }
    }.getOrNull()

    fun hasRoot() = su("id -u")?.trim() == "0"

    fun startWithSu(s: Scripts): Boolean {
        su("cat > $BODY", s.body) ?: return false
        su("cat > $WRAPPER", s.wrapper) ?: return false
        su("cat > $TUNING", s.tuning) ?: return false
        su("cat > $CONF", s.conf) ?: return false
        return su("setsid sh $WRAPPER < /dev/null > /dev/null 2>&1 &") != null
    }

    /** Stops it now, the way AynRamScript's own stop does: the stop file, then TERM so it needn't wait out a 30 s sleep. */
    fun stopWithSu() = su("touch $STOP; p=\$(cat $TMP/dropcache.lock/pid 2>/dev/null); [ -n \"\$p\" ] && kill -TERM \$p && pkill -P \$p sleep; true") != null

    fun bootWithSu(on: Boolean): Boolean = if (on) {
        su("grep -q ddh_ramfix.sh $BOOT 2>/dev/null || cat >> $BOOT", "\n$BOOT_LINE\n") != null
    } else su("sed -i /ddh_ramfix.sh/d $BOOT 2>/dev/null; true") != null

    // ---------- scripts for AYN's Run Script ----------

    /** Writes [name] into Download/ThorFixer and returns the name it got there. */
    fun saveToDownloads(ctx: Context, name: String, lines: List<String>): String {
        val cr = ctx.contentResolver
        val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val sel = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        val existing = cr.query(coll, arrayOf(MediaStore.MediaColumns._ID), sel, arrayOf(name, "$DOWNLOAD_DIR/"), null)?.use { c ->
            if (c.moveToFirst()) android.content.ContentUris.withAppendedId(coll, c.getLong(0)) else null
        }
        val uri = existing ?: cr.insert(coll, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/x-sh")
            put(MediaStore.MediaColumns.RELATIVE_PATH, DOWNLOAD_DIR)
        }) ?: error("could not create $name in Downloads")
        cr.openOutputStream(uri, "wt")!!.use { it.write((lines.joinToString("\n") + "\n").toByteArray()) }
        return cr.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: name
    }

    // ---------- status and log ----------

    /** [boot]: whether /data/boot_start.sh starts the fix, as the root script last saw it (null = unknown). */
    /** [upstream]: AynRamScript's own copy is installed too (they share /data/local/tmp). */
    data class Status(val running: Boolean?, val updated: Long?, val detail: String, val log: String?, val source: String, val boot: Boolean? = null, val upstream: Boolean = false)

    /** Reads the copies the root script keeps in this app's folder, else the original log. */
    fun status(ctx: Context, allowSu: Boolean): Status {
        // The wrapper keeps copies in this app's private folder and in its Android/data folder (the only
        // one some root runners can write); the newer one counts.
        val dir = listOfNotNull(File(ctx.filesDir, "ramfix"), ctx.getExternalFilesDir(null)?.let { File(it, "root/ramfix") })
            .filter { File(it, "state.txt").isFile }.maxByOrNull { File(it, "state.txt").lastModified() }
        val state = dir?.let { d -> runCatching { File(d, "state.txt").readText().trim() }.getOrNull() }
        val log = dir?.let { d -> runCatching { File(d, "log.txt").readText() }.getOrNull() }
        if (state != null) {
            val f = state.split('|')
            val boot = f.firstOrNull { it.startsWith("boot=") }?.removePrefix("boot=")?.let { it == "1" }
            val up = f.any { it == "upstream=1" }
            return Status(f[0].startsWith("running"), f.getOrNull(1)?.toLongOrNull(), f[0], log, "copied from $LOG", boot, up)
        }
        runCatching { File(LOG).readText() }.getOrNull()?.let { return Status(null, null, "log readable, state unknown", it, LOG) }
        if (allowSu) su("tail -c 65536 $LOG")?.let { return Status(null, null, "log read through su", it, LOG) }
        return Status(null, null, "no log yet", null, "")
    }

    /** "start …", "hb …" and "drop(…)" lines from the script, summarised for the card. */
    fun summary(log: String?): String {
        if (log.isNullOrBlank()) return "No log yet."
        val lines = log.lines().filter { it.isNotBlank() }
        val drops = lines.count { it.contains(" drop(") }
        val start = lines.lastOrNull { it.contains(" start v") }
        val hb = lines.lastOrNull { it.contains(" hb free ") }
        val onl = lines.lastOrNull { it.contains("onlined") }
        return buildString {
            start?.let { append("Started ").append(it.substringBefore(" start")).append(". ") }
            append("$drops cache drop(s) in the log.")
            onl?.let { append("\n").append(it.substringAfter(": ", it)) }
            hb?.let { l ->
                val free = Regex("hb free (\\d+)kB").find(l)?.groupValues?.get(1)?.toLongOrNull()
                val psi = Regex("psi_full10 (\\S+)").find(l)?.groupValues?.get(1)
                append("\nLast check ").append(l.substringBefore(" hb")).append(": ")
                free?.let { append("%.1f GB free".format(it / 1048576.0)) }
                psi?.let { append(", memory stall $it%") }
            }
            lines.lastOrNull()?.takeIf { it.contains("stopped") || it.contains("giving up") }?.let { append("\nLast line: ").append(it) }
        }
    }
}
