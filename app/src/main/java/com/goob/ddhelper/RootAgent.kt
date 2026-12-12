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

    /**
     * Run Script lines that install the helper, add it to boot and start it. ThorFixer's user id goes with
     * them: the helper only takes jobs from the app that set it up.
     */
    fun setupLines(ctx: Context): List<String> =
        RunScript.bundle(listOf(RunScript.Part(SCRIPT, asset(ctx, "tfx_agent.sh"))), "sh $SCRIPT install ${ctx.applicationInfo.uid} > /dev/null 2>&1 &")

    /** Asks the helper to take itself out of boot and stop. True once it has. */
    fun remove(ctx: Context): Boolean {
        val last = File(dir(ctx), "agent_last")
        val since = System.currentTimeMillis()
        submit(ctx, "uninstall", emptyList())
        val end = since + 15_000
        while (System.currentTimeMillis() < end) {
            if (last.isFile && last.lastModified() >= since - 2000 && last.readText().startsWith("uninstall ")) return true
            Thread.sleep(500)
        }
        File(dir(ctx), "job_uninstall.args").delete()
        return false
    }

    /** Hands a job to the helper. Values must be plain words (the helper rejects anything else). */
    fun submit(ctx: Context, action: String, args: List<Pair<String, String>>) {
        refreshScripts(ctx)
        val d = dir(ctx)
        val text = args.filter { it.second.isNotEmpty() }.joinToString("") { "${it.first}=${it.second}\n" }
        File(d, "job_$action.part").apply { writeText(text); renameTo(File(d, "job_$action.args")) }
    }

    /** Whether the helper is running: it's busy, or it picks up a ping within [waitMs]. */
    @Synchronized   // two checks at once would answer each other's ping
    fun alive(ctx: Context, waitMs: Long = 7000): Boolean {
        val d = dir(ctx)
        // Busy with a job (it can't answer a ping then). A busy file older than the longest job is left over
        // from a job a reboot cut short, with no helper running any more.
        File(d, "agent_busy").let { if (it.isFile && System.currentTimeMillis() - it.lastModified() < 45 * 60_000L) return true }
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
    fun await(ctx: Context, action: String, report: String, since: Long, timeoutMin: Int, progress: (Int) -> Unit): String? {
        val f = File(dir(ctx), report)
        val last = File(dir(ctx), "agent_last")
        var doneAt = 0L
        val end = since + timeoutMin * 60_000L
        var lastMin = 0
        while (System.currentTimeMillis() < end) {
            if (f.isFile && f.lastModified() >= since - 2000) {
                val text = runCatching { f.readText() }.getOrNull()
                if (text != null && "RESULT: " in text && "RESULT: still running" !in text) return text
            }
            // The helper finished this job (or refused it) without a new report: don't wait out the timeout.
            if (last.isFile && last.lastModified() >= since - 2000) {
                val line = runCatching { last.readText().trim() }.getOrDefault("")
                if (line.startsWith("$action ")) {
                    val note = line.substringAfter(" done", "").trim()
                    if ("rejected" in note) return "The root helper refused the job: $note\nRESULT: refused by the root helper ($note)"
                    if (doneAt == 0L) doneAt = System.currentTimeMillis()
                    else if (System.currentTimeMillis() - doneAt > 5000)
                        return "The root helper finished but left no report.${if (note.isNotEmpty()) "\n$note" else ""}\nRESULT: finished without a report"
                }
            }
            val min = ((System.currentTimeMillis() - since) / 60_000).toInt()
            if (min > lastMin) { lastMin = min; progress(min) }
            Thread.sleep(1000)
        }
        return null
    }
}
