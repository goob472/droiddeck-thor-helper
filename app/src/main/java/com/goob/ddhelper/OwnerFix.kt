package com.goob.ddhelper

import android.content.Context
import java.io.File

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

    /** ThorFixer's settings. */
    const val PREFS = "thorfixer"

    const val SCRIPT = "${RamFix.TMP}/tfx_owner.sh"

    fun script(ctx: Context) = RootAgent.asset(ctx, "tfx_owner.sh")

    fun reportName(t: Target) = "owner_fix_${t.pkg}.txt"

    /** Script arguments: the package, its user id and ThorFixer's own, from Android (root may not see /data/data). */
    fun args(ctx: Context, t: Target): String {
        val uid = runCatching { ctx.packageManager.getApplicationInfo(t.pkg, 0).uid }.getOrNull()
        return listOfNotNull(t.pkg, uid?.toString(), uid?.let { ctx.applicationInfo.uid.toString() }).joinToString(" ")
    }

    /** Lines for AYN's Run Script: rebuild the script in /data/local/tmp from base64 pieces, then run it. */
    fun lines(script: String, t: Target, args: String = t.pkg): List<String> =
        RunScript.bundle(listOf(RunScript.Part(SCRIPT, script)), "sh $SCRIPT $args > /dev/null 2>&1 &")

    // ---------- NeoForge repair: run the official installer as root with the launcher's Java ----------

    const val NF_SCRIPT = "${RamFix.TMP}/tfx_neoforge.sh"
    const val NF_DEFAULT = "21.1.268"
    private const val NF_MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge"

    fun nfScript(ctx: Context) = RootAgent.asset(ctx, "tfx_neoforge.sh")
    fun nfReportName(t: Target) = "neoforge_repair_${t.pkg}.txt"
    fun validVersion(v: String) = Regex("""\d+\.\d+\.\d+(\.\d+)?(-beta)?""").matches(v)
    fun installerName(v: String) = "neoforge-$v-installer.jar"
    fun installerUrl(v: String) = "$NF_MAVEN/$v/${installerName(v)}"

    /**
     * Java for the installer: the Android build of OpenJDK 21 that PojavLauncher-family launchers (DroidBridge
     * included) run, from AngelAuraMC's release, pinned by SHA-256. Android has no xz, so it's repacked as .tar.gz.
     */
    class Jre(val abi: String, val sha256: String) {
        val url get() = "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/download_jre21/jre21-android-$abi.tar.xz"
        val file get() = "tfx_jre21-$abi.tar.gz"
    }
    val JRES = listOf(
        Jre("arm64", "8d41ec401ee59f7722df60ed991f81ad146e130452804bfdd8a05d3436f7bbfe"),
        Jre("x86_64", "cb88723961f5f9ad63afa1f212eb199816c27cabfd7dc66567bde1d8fb69713b"),
    )
    fun jreFor(abis: Array<String> = android.os.Build.SUPPORTED_64_BIT_ABIS): Jre? = abis.firstNotNullOfOrNull { a ->
        JRES.firstOrNull { it.abi == a.replace("arm64-v8a", "arm64") }
    }

    /** What the repair downloads, as named in ThorFixer's Android/data/…/files/root folder. */
    data class Files(val installer: String, val jre: String)

    /**
     * Puts NeoForge's installer (checked against its maven's SHA-256) and Java (pinned SHA-256) in this
     * app's Android/data folder, where root can read them and other apps can't change them. Earlier
     * downloads are reused. Returns the file names, or the error.
     */
    fun prepare(ctx: Context, v: String, status: (String) -> Unit): Result<Files> = runCatching {
        if (!validVersion(v)) error("\"$v\" isn't a NeoForge version like $NF_DEFAULT.")
        val dir = RootAgent.dir(ctx)
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val inst = File(dir, installerName(v))
        // Already downloaded and checked: no network needed.
        val kept = prefs.getString("nf_sha_$v", null)?.takeIf { inst.isFile && Net.sha256(inst) == it }
        val want = kept ?: Net.get(installerUrl(v) + ".sha256")?.toString(Charsets.US_ASCII)?.trim()?.take(64)?.lowercase()
            ?: error("NeoForge $v wasn't found on maven.neoforged.net (or there's no internet). Check the version number.")
        if (kept == null && (!inst.isFile || Net.sha256(inst) != want)) {
            status("Downloading the NeoForge $v installer…")
            val bytes = Net.get(installerUrl(v)) ?: error("Couldn't download the NeoForge $v installer.")
            if (Net.sha256(bytes) != want) error("The NeoForge $v installer download didn't match its checksum.")
            File(dir, inst.name + ".part").apply { writeBytes(bytes); renameTo(inst) }
        }
        prefs.edit().putString("nf_sha_$v", want).apply()
        val jre = jreFor() ?: error("No Java build for this device's CPU.")
        val jf = File(dir, jre.file)
        // The repacked .tar.gz has no published checksum; remember the one this app wrote.
        if (!jf.isFile || prefs.getString("jre_gz_${jre.sha256}", null) != Net.sha256(jf)) {
            status("Downloading Java 21 for the installer (about 29 MB)…")
            val tmp = File(ctx.cacheDir, "jre21.tar.xz")
            val c = Net.open(jre.url)
            try {
                if (c.responseCode != 200) error("Couldn't download Java (HTTP ${c.responseCode}).")
                c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 16) } }
            } finally { c.disconnect() }
            try {
                val got = Net.sha256(tmp)
                if (got != jre.sha256) {
                    // The publisher has replaced this file under the same release before. Accept a new one only
                    // if it matches the checksum GitHub itself publishes for the asset.
                    val gh = githubDigest(jre)
                    if (gh == null || got != gh) error("The Java download didn't match its checksum.")
                    status("Java was updated by its publisher; it matches GitHub's checksum.")
                }
                status("Unpacking Java…")
                val part = File(dir, jf.name + ".part")
                org.tukaani.xz.XZInputStream(tmp.inputStream().buffered(1 shl 16)).use { xz ->
                    java.util.zip.GZIPOutputStream(part.outputStream(), 1 shl 16).use { gz -> xz.copyTo(gz, 1 shl 16) }
                }
                part.renameTo(jf)
                prefs.edit().putString("jre_gz_${jre.sha256}", Net.sha256(jf)).apply()
            } finally { tmp.delete() }
        }
        Files(inst.name, jf.name)
    }

    const val NOTAG = "libdisable_heap_tagging.so"

    /**
     * Copies DroidBridge's own heap-tagging preload library into this app's root folder. On arm64, Android
     * tags heap pointers in programs started from a shell, and OpenJDK aborts on them ("Pointer tag … was
     * truncated", exit code 134 or 135). DroidBridge preloads this library into its own installer run to turn
     * that off; the repair does the same. Taken from the installed launcher (APKs are readable by any app),
     * so nothing of DroidBridge's is redistributed. Returns a line for the log.
     */
    fun copyNoTag(ctx: Context, t: Target): String = runCatching {
        val out = File(RootAgent.dir(ctx), NOTAG)
        val ai = ctx.packageManager.getApplicationInfo(t.pkg, 0)
        val abi = android.os.Build.SUPPORTED_64_BIT_ABIS.firstOrNull() ?: return "no 64-bit ABI"
        File(ai.nativeLibraryDir ?: "", NOTAG).takeIf { it.canRead() }?.let { f ->
            f.inputStream().use { i -> out.outputStream().use { i.copyTo(it) } }
            return "copied $NOTAG from ${t.name}'s native libraries"
        }
        for (apk in listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())) {
            java.util.zip.ZipFile(apk).use { z ->
                z.getEntry("lib/$abi/$NOTAG")?.let { e ->
                    z.getInputStream(e).use { i -> out.outputStream().use { i.copyTo(it) } }
                    return "copied $NOTAG from ${File(apk).name}"
                }
            }
        }
        out.delete()
        "${t.name} has no $NOTAG for $abi"
    }.getOrElse { "couldn't copy $NOTAG: ${it.message}" }

    /** The SHA-256 GitHub publishes for the Java release asset, or null. */
    private fun githubDigest(jre: Jre): String? = runCatching {
        val json = Net.get("https://api.github.com/repos/AngelAuraMC/angelauramc-openjdk-build/releases/tags/download_jre21")
            ?.toString(Charsets.UTF_8) ?: return null
        val assets = org.json.JSONObject(json).getJSONArray("assets")
        (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name") == "jre21-android-${jre.abi}.tar.xz" }
            ?.optString("digest")?.removePrefix("sha256:")?.lowercase()?.takeIf { it.length == 64 }
    }.getOrNull()

    /**
     * After a successful repair: deletes the installer, Java and the preload library from this app's folder
     * (about 56 MB). A later repair downloads them again.
     */
    fun cleanupIfDone(ctx: Context, t: Target) {
        val r = readReport(ctx, nfReportName(t)) ?: return
        if (r.lines().lastOrNull { it.startsWith("RESULT: ") }?.startsWith("RESULT: done") != true) return
        RootAgent.dir(ctx).listFiles()?.filter {
            it.name.endsWith("-installer.jar") || it.name.startsWith("tfx_jre21-") || it.name == NOTAG
        }?.forEach { it.delete() }
    }

    /** NeoForge version, the launcher's package, its user id and ThorFixer's (when Android knows them), then the files. */
    fun nfArgs(ctx: Context, v: String, t: Target, f: Files): List<String> {
        val uid = runCatching { ctx.packageManager.getApplicationInfo(t.pkg, 0).uid }.getOrNull()
        return listOf(v, t.pkg, uid?.toString() ?: "", uid?.let { ctx.applicationInfo.uid.toString() } ?: "", f.installer, f.jre)
    }

    /** Runs the repair through su and returns its report, or null if su is missing or refused. */
    fun runRepairWithSu(owner: String, repair: String, args: List<String>): String? {
        RamFix.su("cat > $SCRIPT", owner) ?: return null
        RamFix.su("cat > $NF_SCRIPT", repair) ?: return null
        return RamFix.su("sh $NF_SCRIPT ${args.joinToString(" ") { it.ifEmpty { "-" } }}", timeoutS = 2000)
    }

    /** A report the root scripts left in this app's folder, or null. */
    fun readReport(ctx: Context, name: String): String? =
        listOf(File(RootAgent.dir(ctx), name), File(File(ctx.filesDir, "launcherfix"), name))
            .filter { it.isFile }.maxByOrNull { it.lastModified() }
            ?.let { runCatching { it.readText() }.getOrNull() }?.takeIf { it.isNotBlank() }

    /** Runs the fix through su and returns its report, or null if su is missing or refused. */
    fun runWithSu(script: String, args: String): String? {
        RamFix.su("cat > $SCRIPT", script) ?: return null
        return RamFix.su("sh $SCRIPT $args", timeoutS = 300)
    }

    /** The last report the root script left in this app's folder, or null if it hasn't run. */
    fun report(ctx: Context, t: Target): String? = readReport(ctx, reportName(t))

    /** True when a report's last result says the job was done. */
    fun succeeded(report: String) = report.lines().lastOrNull { it.startsWith("RESULT: ") }?.startsWith("RESULT: done") == true

    /** "RESULT: …" from a report, with its time. */
    fun summary(report: String?): String {
        if (report.isNullOrBlank()) return "Not run yet."
        val lines = report.lines()
        val time = lines.firstOrNull()?.take(14)?.trim() ?: ""
        val result = lines.lastOrNull { it.startsWith("RESULT: ") }?.removePrefix("RESULT: ") ?: "no result line (see the report)"
        return "Last run $time: $result"
    }
}
