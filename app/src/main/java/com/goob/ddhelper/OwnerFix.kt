package com.goob.ddhelper

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/**
 * Gives an app back its own files in Android/data/<package>. Files copied there by a PC, a file
 * manager or another app keep that copier as their owner, so the app can read but not write them:
 * Minecraft launchers then crash when mods can't save their configs (FerriteCore stops at Bootstrap).
 *
 * As root, tfx_owner.sh sets owner and group to the app's, adds read/write bits, and restores the
 * SELinux labels on everything in that folder. Like [RamFix], it runs through su when there is one,
 * otherwise through the Thor's Run Script (as Root), which takes one short line at a time.
 */
object OwnerFix {
    /** [family]: package prefix the developer's other builds share; [label]: launcher name to match as a last resort. */
    data class Target(val pkg: String, val name: String, val family: String = pkg, val label: String = "")

    val DROIDBRIDGE = Target("ca.dnamobile.droidbridgelauncher", "DroidBridge Launcher", "ca.dnamobile.droidbridge", "DroidBridge Launcher")

    /**
     * The installed copy of [base], or null. Besides the store package name this accepts the developer's other
     * builds (".debug", ".obfdebug" and the like, any package starting with [Target.family]) and an app whose
     * name contains [Target.label]. Needs QUERY_ALL_PACKAGES to see every installed app.
     */
    fun findInstalled(ctx: Context, base: Target): Target? {
        val pm = ctx.packageManager
        if (runCatching { pm.getPackageInfo(base.pkg, 0) }.isSuccess) return base
        val apps = runCatching {
            pm.getInstalledApplications(0).map { it.packageName to it.loadLabel(pm).toString() }
        }.getOrDefault(emptyList())
        return pick(apps, base)?.let { base.copy(pkg = it) }
    }

    /** What Android tells this app about [base], for the details when it isn't found. */
    fun diagnose(ctx: Context, base: Target): String = buildString {
        val pm = ctx.packageManager
        append("Looking for ${base.pkg}\n")
        runCatching { pm.getPackageInfo(base.pkg, 0) }.fold(
            { append("Package lookup: found, version ${it.versionName}, enabled ${it.applicationInfo?.enabled}\n") },
            { append("Package lookup: ${it.javaClass.simpleName} ${it.message ?: ""}\n") },
        )
        val granted = ctx.checkSelfPermission("android.permission.QUERY_ALL_PACKAGES") == android.content.pm.PackageManager.PERMISSION_GRANTED
        append("See all apps permission: ${if (granted) "granted" else "not granted"}\n")
        val apps = runCatching { pm.getInstalledApplications(0) }.getOrElse { append("App list: ${it.message}\n"); emptyList() }
        append("Apps visible to ThorFixer: ${apps.size}\n")
        val near = apps.filter { a ->
            listOf("bridge", "dnamobile").any { a.packageName.contains(it, true) || a.loadLabel(pm).toString().contains(it, true) }
        }
        append("Similar apps: " + if (near.isEmpty()) "none" else near.joinToString { "${it.loadLabel(pm)} (${it.packageName})" })
    }

    /** [apps] are (package, label) pairs: an exact package first, then a variant of it, then a label match. */
    fun pick(apps: List<Pair<String, String>>, base: Target): String? =
        apps.firstOrNull { it.first == base.pkg }?.first
            ?: apps.firstOrNull { it.first.startsWith(base.family) }?.first
            ?: apps.firstOrNull { base.label.isNotEmpty() && it.second.contains(base.label, ignoreCase = true) }?.first

    const val SCRIPT = "${RamFix.TMP}/tfx_owner.sh"
    private const val PIECE = 76

    fun script(ctx: Context) = ctx.assets.open("launcherfix/tfx_owner.sh").bufferedReader().readText()

    fun runFile(t: Target) = "tfx_fix_${t.pkg.substringAfterLast('.')}.sh"
    fun reportName(t: Target) = "owner_fix_${t.pkg}.txt"

    fun dataDir(t: Target) = "/data/media/0/Android/data/${t.pkg}"

    /** Script arguments: the package, its user id and ThorFixer's own, from Android (root may not see /data/data). */
    fun args(ctx: Context, t: Target): String {
        val uid = runCatching { ctx.packageManager.getApplicationInfo(t.pkg, 0).uid }.getOrNull()
        return listOfNotNull(t.pkg, uid?.toString(), uid?.let { ctx.applicationInfo.uid.toString() }).joinToString(" ")
    }

    /** Lines for AYN's Run Script: rebuild the script in /data/local/tmp from base64 pieces, then run it. */
    fun lines(script: String, t: Target, args: String = t.pkg): List<String> =
        bundle(listOf(SCRIPT to script), "sh $SCRIPT $args > /dev/null 2>&1 &")

    /**
     * Run Script lines that write each of [files] (path to content) from base64 pieces, one short
     * command per line, then run [command]. Pieces of the first file are p000…, the second q000…, and so on.
     */
    fun bundle(files: List<Pair<String, String>>, command: String): List<String> {
        val h = MessageDigest.getInstance("SHA-256").digest(files.joinToString("\u0000") { it.second }.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(8)
        val dir = "${RamFix.TMP}/tfx/$h"
        val out = arrayListOf("mkdir -p $dir")
        files.forEachIndexed { f, (_, text) ->
            val prefix = 'p' + f
            Base64.getEncoder().encodeToString(text.toByteArray()).chunked(PIECE).forEachIndexed { i, p ->
                out += "echo $p > $dir/$prefix%03d".format(i)
            }
        }
        files.forEachIndexed { f, (path, _) -> out += "cat $dir/${'p' + f}* | base64 -d > $path" }
        out += command
        return out
    }

    // ---------- NeoForge repair: run the official installer as root with the launcher's Java ----------

    const val NF_SCRIPT = "${RamFix.TMP}/tfx_neoforge.sh"
    const val NF_ARGS = "${RamFix.TMP}/tfx_nf.args"
    const val NF_RUN_FILE = "tfx_repair_neoforge.sh"
    const val NF_DEFAULT = "21.1.268"
    private const val NF_MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge"

    fun nfScript(ctx: Context) = ctx.assets.open("launcherfix/tfx_neoforge.sh").bufferedReader().readText()
    fun nfReportName(t: Target) = "neoforge_repair_${t.pkg}.txt"
    fun validVersion(v: String) = Regex("""\d+\.\d+\.\d+(\.\d+)?(-beta)?""").matches(v)
    fun installerName(v: String) = "neoforge-$v-installer.jar"
    fun installerUrl(v: String) = "$NF_MAVEN/$v/${installerName(v)}"

    /**
     * Downloads NeoForge's installer from its official maven into files/launcherfix, checked against the
     * maven's own SHA-256. Returns null when it's there, or what went wrong.
     */
    fun downloadInstaller(ctx: Context, v: String): String? {
        if (!validVersion(v)) return "\"$v\" isn't a NeoForge version like $NF_DEFAULT."
        val dir = File(ctx.filesDir, "launcherfix").apply { mkdirs(); setExecutable(true, false); setReadable(true, false) }
        val out = File(dir, installerName(v))
        return try {
            fun get(url: String): ByteArray? {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 60000; c.setRequestProperty("User-Agent", "ThorFixer")
                return try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null } finally { c.disconnect() }
            }
            val want = get(installerUrl(v) + ".sha256")?.toString(Charsets.US_ASCII)?.trim()?.take(64)?.lowercase()
                ?: return "NeoForge $v wasn't found on maven.neoforged.net. Check the version number."
            if (out.isFile && ModDownload.sha256(out.readBytes()) == want) return null
            val bytes = get(installerUrl(v)) ?: return "Couldn't download the NeoForge $v installer."
            if (ModDownload.sha256(bytes) != want) return "The NeoForge $v installer download didn't match its checksum."
            File(dir, out.name + ".part").apply { writeBytes(bytes); renameTo(out) }
            out.setReadable(true, false)
            null
        } catch (e: Exception) {
            "Couldn't download the NeoForge $v installer: ${e.message}"
        }
    }

    /** NeoForge version, the launcher's package, then its user id and ThorFixer's when Android knows them. */
    fun nfArgs(ctx: Context, v: String, t: Target): List<String> {
        val uid = runCatching { ctx.packageManager.getApplicationInfo(t.pkg, 0).uid }.getOrNull()
        return listOfNotNull(v, t.pkg, uid?.toString(), uid?.let { ctx.applicationInfo.uid.toString() })
    }

    /** Run Script lines: both scripts and the arguments as a small file, so every line stays short. */
    fun nfLines(owner: String, repair: String, args: List<String>): List<String> {
        val names = listOf("NV", "DP", "DU", "ME")
        val argFile = args.mapIndexed { i, v -> "${names[i]}=$v" }.joinToString("\n", postfix = "\n")
        return bundle(listOf(SCRIPT to owner, NF_SCRIPT to repair, NF_ARGS to argFile), "sh $NF_SCRIPT > /dev/null 2>&1 &")
    }

    /** Runs the repair through su and returns its report, or null if su is missing or refused. */
    fun runRepairWithSu(owner: String, repair: String, args: List<String>): String? {
        RamFix.su("cat > $SCRIPT", owner) ?: return null
        RamFix.su("cat > $NF_SCRIPT", repair) ?: return null
        return RamFix.su("sh $NF_SCRIPT ${args.joinToString(" ")}", timeoutS = 2000)
    }

    /** A report the root scripts left in this app's folder, or null. */
    fun readReport(ctx: Context, name: String): String? =
        runCatching { File(File(ctx.filesDir, "launcherfix"), name).readText() }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Runs the fix through su and returns its report, or null if su is missing or refused. */
    fun runWithSu(script: String, args: String): String? {
        RamFix.su("cat > $SCRIPT", script) ?: return null
        return RamFix.su("sh $SCRIPT $args", timeoutS = 300)
    }

    /** The last report the root script left in this app's folder, or null if it hasn't run. */
    fun report(ctx: Context, t: Target): String? =
        runCatching { File(File(ctx.filesDir, "launcherfix"), reportName(t)).readText() }.getOrNull()?.takeIf { it.isNotBlank() }

    /** "RESULT: …" from a report, with its time. */
    fun summary(report: String?): String {
        if (report.isNullOrBlank()) return "Not run yet."
        val lines = report.lines()
        val time = lines.firstOrNull()?.take(14)?.trim() ?: ""
        val result = lines.lastOrNull { it.startsWith("RESULT: ") }?.removePrefix("RESULT: ") ?: "no result line (see the report)"
        return "Last run $time: $result"
    }
}
