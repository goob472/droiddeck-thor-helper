package com.goob.ddhelper

import android.content.Context

/** Which root route ThorFixer can use right now, for the Root access row. */
object RootCheck {
    enum class Route { SU, SHIZUKU, HELPER, NONE }

    /**
     * [next]: what would make root work, when it doesn't yet: "shizuku_allow" (Shizuku is running and
     * ThorFixer may ask), "shizuku_adb" (Shizuku runs as the adb user), "su_denied" (a su is there but
     * refused), or null.
     */
    data class State(val route: Route, val line: String, val next: String? = null)

    @Volatile var last: State? = null
        private set

    /** Slow (runs su, may ping the root helper for a few seconds): call off the main thread. */
    @Synchronized
    fun check(ctx: Context): State {
        val su = RamFix.probeSu()
        val shz = ShizukuRoot.running()
        val granted = shz && ShizukuRoot.granted()
        val uid = if (granted) ShizukuRoot.uid() else null
        val s = when {
            su == true -> State(Route.SU, "su (Magisk or another root manager)")
            granted && uid == 0 -> State(Route.SHIZUKU, "Shizuku, running as root")
            RootAgent.alive(ctx, waitMs = 4000) -> State(Route.HELPER, "ThorFixer's root helper (set up with Run Script)",
                when { shz && !granted -> "shizuku_allow"; granted -> "shizuku_adb"; else -> null })
            shz && !granted -> State(Route.NONE, "Shizuku is running, but ThorFixer isn't allowed yet", "shizuku_allow")
            granted -> State(Route.NONE, "Shizuku runs as the adb user (uid $uid), not as root", "shizuku_adb")
            su == false -> State(Route.NONE, "A su was found, but it refused ThorFixer", "su_denied")
            else -> State(Route.NONE, "No root found yet")
        }
        last = s
        return s
    }
}
