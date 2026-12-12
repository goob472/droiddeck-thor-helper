package com.goob.ddhelper

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Root through Shizuku, when Shizuku itself runs as root (started from a root shell or a root manager).
 * Shizuku started with wireless debugging runs as the adb user instead, which can't change other apps'
 * files, so ThorFixer only uses it when its uid is 0.
 */
object ShizukuRoot {
    const val REQUEST = 4721

    /** Shizuku is installed and running (its binder answers). */
    fun running(): Boolean = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)

    fun granted(): Boolean = running() && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    /** Shizuku's own user id: 0 = root, 2000 = adb shell; null if unknown. */
    fun uid(): Int? = if (running()) runCatching { Shizuku.getUid() }.getOrNull() else null

    /** Running as root and ThorFixer may use it. */
    fun ready(): Boolean = granted() && uid() == 0

    fun request() { runCatching { Shizuku.requestPermission(REQUEST) } }

    /**
     * Runs `sh -c [cmd]` in Shizuku's process with [stdin]; its output, or null if it failed or timed out.
     * Shizuku's process API is private in its current library, so it's called the way other root tools do.
     */
    fun sh(cmd: String, stdin: String = "", timeoutS: Long = 30): String? = runCatching {
        if (!ready()) { android.util.Log.w("ThorFixer", "Shizuku not ready: running=${running()} granted=${granted()} uid=${uid()}"); return null }
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", "$cmd 2>&1"), null, null) as rikka.shizuku.ShizukuRemoteProcess
        p.outputStream.use { it.write(stdin.toByteArray()) }
        var out = ""
        val reader = Thread { out = p.inputStream.bufferedReader().readText() }.apply { start() }
        // Shizuku's process signals "still running" differently from Android's, so use its own timed wait.
        if (!p.waitForTimeout(timeoutS, TimeUnit.SECONDS)) { p.destroy(); return null }
        reader.join(5000)
        val rc = p.exitValue()
        if (rc != 0) android.util.Log.w("ThorFixer", "Shizuku sh exit $rc: ${cmd.take(80)}: ${out.take(300)}")
        out.takeIf { rc == 0 }
    }.onFailure { android.util.Log.w("ThorFixer", "Shizuku sh failed: ${cmd.take(80)}", it) }.getOrNull()
}
