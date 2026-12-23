package com.goob.ddhelper

import android.content.Context
import org.json.JSONObject
import java.io.File

/** A DroidDeck fix a game depends on: which builds have it, and why it matters. */
data class NeedsBuild(
    val title: String,
    /** The last Stable without the fix. Any later Stable has it. */
    val afterStable: String,
    /** When the first published Preview with the fix was committed (ms). */
    val since: Long,
    val why: String,
)

/**
 * Tells whether the installed DroidDeck has a given fix. Preview builds carry the same version name and
 * code as the Stable before them, so the APK's checksum is looked up in DroidDeck's public build catalog
 * (the one its own Updates page uses). Only the catalog is downloaded; nothing about the device is sent.
 */
object DroidDeckBuild {
    enum class Fix { HAS, MISSING, UNKNOWN }

    data class Installed(val label: String, val committedAt: Long)

    private const val CATALOG = "https://raw.githubusercontent.com/Droid-Deck/DroidDeck-CI/main/catalog.json"

    fun check(ctx: Context, d: DroidDeck, needs: NeedsBuild): Pair<Fix, String?> {
        val byVersion = newerThan(d.versionName, needs.afterStable)
        if (byVersion != null && byVersion > 0) return Fix.HAS to "DroidDeck ${d.versionName}"
        val installed = identify(ctx, d)
        return verdict(byVersion, installed, needs) to installed?.label
    }

    /** [byVersion]: the installed version against the last Stable without the fix; null when unreadable. */
    fun verdict(byVersion: Int?, installed: Installed?, needs: NeedsBuild): Fix = when {
        byVersion != null && byVersion > 0 -> Fix.HAS
        installed != null -> if (installed.committedAt >= needs.since) Fix.HAS else Fix.MISSING
        byVersion != null && byVersion < 0 -> Fix.MISSING
        else -> Fix.UNKNOWN
    }

    private var cached: Pair<Long, String>? = null

    /** The catalog, downloaded at most once in 10 minutes. */
    @Synchronized private fun catalog(): String? {
        val now = android.os.SystemClock.elapsedRealtime()
        cached?.takeIf { now - it.first < 600_000 }?.let { return it.second }
        return Net.get(CATALOG)?.let { String(it) }?.also { cached = now to it }
    }

    /** Which published build this is, or null (offline, a test build, or one no longer listed). */
    private fun identify(ctx: Context, d: DroidDeck): Installed? = runCatching {
        val info = ctx.packageManager.getPackageInfo(d.pkg, 0)
        val apk = info.applicationInfo?.sourceDir ?: return null
        val prefs = ctx.getSharedPreferences("ddbuild", Context.MODE_PRIVATE)
        val stamp = "${d.pkg}:${info.lastUpdateTime}"
        val sha = prefs.getString("sha", null)?.takeIf { prefs.getString("stamp", null) == stamp }
            ?: Net.sha256(File(apk)).also { prefs.edit().putString("stamp", stamp).putString("sha", it).apply() }
        find(catalog() ?: return null, d.pkg, sha)
    }.getOrNull()

    /** The Stable or Preview build in [catalog] whose APK for [pkg] has checksum [sha]. */
    fun find(catalog: String, pkg: String, sha: String): Installed? {
        val root = JSONObject(catalog)
        val previews = root.optJSONArray("previews")
        val builds = listOfNotNull(root.optJSONObject("stable"), root.optJSONObject("preview")) +
            (0 until (previews?.length() ?: 0)).mapNotNull { previews!!.optJSONObject(it) }
        val b = builds.firstOrNull {
            it.optJSONObject("apks")?.optJSONObject(pkg)?.optString("sha256").equals(sha, ignoreCase = true)
        } ?: return null
        val at = b.optLong("committedAt")
        if (at <= 0) return null
        val name = if (b.isNull("version")) "Preview ${b.optString("commit").take(7)}" else b.optString("version")
        return Installed("DroidDeck $name", at)
    }

    /**
     * Above 0 when [version] is newer than [than], below 0 when older, null when it isn't a plain version.
     * Parts compare as DroidDeck numbers them: 0.8.0085 comes after 0.8.0 and before 0.8.1.
     */
    fun newerThan(version: String?, than: String): Int? {
        fun parts(v: String) = v.split('.').takeIf { p -> p.all { it.isNotEmpty() && it.all(Char::isDigit) } }
        val a = parts(version ?: return null) ?: return null
        val b = parts(than) ?: return null
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { "0" }; val y = b.getOrElse(i) { "0" }
            // A leading zero makes the part a decimal fraction (0085 = 0.0085), not the number 85.
            val c = if (x.startsWith("0") || y.startsWith("0")) fraction(x).compareTo(fraction(y)) else x.toInt().compareTo(y.toInt())
            if (c != 0) return c
        }
        return 0
    }

    private fun fraction(p: String) = if (p.length > 1 && p.startsWith("0")) "0.$p".toDouble() else p.toDouble()
}
