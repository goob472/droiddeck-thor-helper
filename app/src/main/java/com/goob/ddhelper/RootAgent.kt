package com.goob.ddhelper

import android.content.Context
import java.io.File

/**
 * ThorFixer's root helper for Thors without Magisk. It's installed once with AYN's Run Script and
 * started as root at every boot from /data/boot_start.sh. It then runs jobs ThorFixer drops into its own
 * Android/data folder (other apps can't write there): see assets/launcherfix/tfx_agent.sh.
 */
object RootAgent {
    const val SCRIPT = "${RamFix.TMP}/tfx_agent.sh"
    const val SETUP_FILE = "tfx_setup_root_helper.sh"
    private val SCRIPTS = listOf("tfx_agent.sh", "tfx_owner.sh", "tfx_neoforge.sh")

    /** /data/media/0/Android/data/com.goob.ddhelper/files/root, as this app sees it. */
    fun dir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "root").apply { mkdirs() }

    fun asset(ctx: Context, name: String) = ctx.assets.open("launcherfix/$name").bufferedReader().readText()

    /** Puts the current scripts where the helper picks them up (it updates itself from there too). */
    fun refreshScripts(ctx: Context) {
        val d = dir(ctx)
        for (n in SCRIPTS) {
            val text = asset(ctx, n)
            val f = File(d, n)
            if (!f.isFile || f.readText() != text) File(d, "$n.part").apply { writeText(text); renameTo(f) }
        }
    }

    /** Run Script lines that install the helper, add it to boot and start it. */
    fun setupLines(ctx: Context): List<String> =
        OwnerFix.bundle(listOf(SCRIPT to asset(ctx, "tfx_agent.sh")), "sh $SCRIPT install > /dev/null 2>&1 &")

    /** Hands a job to the helper. Values must be plain words (the helper rejects anything else). */
    fun submit(ctx: Context, action: String, args: List<Pair<String, String>>) {
        refreshScripts(ctx)
        val d = dir(ctx)
        val text = args.filter { it.second.isNotEmpty() }.joinToString("") { "${it.first}=${it.second}\n" }
        File(d, "job_$action.part").apply { writeText(text); renameTo(File(d, "job_$action.args")) }
    }

    /** Whether the helper is running: it's busy, or it picks up a ping within [waitMs]. */
    fun alive(ctx: Context, waitMs: Long = 7000): Boolean {
        val d = dir(ctx)
        if (File(d, "agent_busy").isFile) return true
        refreshScripts(ctx)
        val ping = File(d, "job_ping.args")
        ping.writeText("")
        val end = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < end) {
            if (!ping.exists()) return true
            Thread.sleep(250)
        }
        ping.delete()
        return false
    }

    /**
     * Waits for a report to show a finished run started after [since] (ms), calling [progress] with
     * the elapsed minutes now and then. Returns the report, or null after [timeoutMin].
     */
    fun await(ctx: Context, report: String, since: Long, timeoutMin: Int, progress: (Int) -> Unit): String? {
        val f = File(dir(ctx), report)
        val end = since + timeoutMin * 60_000L
        var lastMin = 0
        while (System.currentTimeMillis() < end) {
            if (f.isFile && f.lastModified() >= since - 2000) {
                val text = runCatching { f.readText() }.getOrNull()
                if (text != null && "RESULT: " in text && "RESULT: still running" !in text) return text
            }
            val min = ((System.currentTimeMillis() - since) / 60_000).toInt()
            if (min > lastMin) { lastMin = min; progress(min) }
            Thread.sleep(1000)
        }
        return null
    }
}
