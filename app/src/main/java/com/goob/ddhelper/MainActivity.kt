package com.goob.ddhelper

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.io.File
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var games: List<Game>
    private var dd: DroidDeck? = null
    /** True once DroidDeck's folder is granted and readable. */
    private var connected = false
    /** Steam libraries DroidDeck registered on shared/SD storage that haven't been granted yet. */
    private var missingLibraries: List<String> = emptyList()
    private val scanReports = HashMap<String, String>()
    private lateinit var grantBtn: MaterialButton

    /** Android's folder picker. Opens on DroidDeck's folder, or on a Steam library that needs a grant. */
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        android.util.Log.i("DDHelper", "folder picker returned: $uri")
        if (uri != null) onFolderPicked(uri)
    }

    private lateinit var accessText: TextView
    private lateinit var logText: TextView
    private val rows = ArrayList<Row>()

    /** The views of one game card. */
    private inner class Row(
        val game: Game,
        val art: ImageView,
        val letter: TextView,
        val status: TextView,
        /** One button per pack (settings, UI mod, extras), keyed by pack kind. */
        val buttons: LinkedHashMap<String, MaterialButton>,
    )

    private val dp get() = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        games = GameDb.parse(assets.open("games.json").bufferedReader().readText())
        setContentView(buildUi())
        refreshButtons()
        loadArt()
        requestAccess()
    }

    override fun onResume() {
        super.onResume()
        refreshRam()
        refreshOwner()
    }

    // ---------- UI construction ----------

    private fun card(vararg children: View, padV: Int = 12): MaterialCardView {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(padV), px(14), px(padV))
            children.forEach { addView(it) }
        }
        return MaterialCardView(this).apply {
            radius = px(16).toFloat()
            useCompatPadding = true
            addView(inner)
        }
    }

    private fun body(t: String = "", size: Float = 14f) =
        TextView(this).apply { text = t; textSize = size; setLineSpacing(0f, 1.15f) }

    private fun section(t: String) = body(t, 13f).apply {
        setTypeface(typeface, Typeface.BOLD); alpha = 0.7f; isAllCaps = true; setPadding(px(10), px(10), 0, px(2))
    }

    private fun outlined(label: String) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { text = label }

    private fun buildUi(): View {
        // Compact top bar: title and root status on the left, the two app-level buttons on the right.
        val header = TextView(this).apply {
            text = "ThorFixer"
            textSize = 19f; setTypeface(typeface, Typeface.BOLD)
        }
        accessText = body("Checking access…", 12.5f).apply { alpha = 0.8f; maxLines = 3 }
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header); addView(accessText)
        }
        grantBtn = outlined("Choose DroidDeck folder").apply { withIcon(R.drawable.ic_lock_open); setOnClickListener { onGrantButton() } }
        val openBtn = outlined("Open DroidDeck").apply { withIcon(R.drawable.ic_launch); setOnClickListener { openDroidDeck() } }
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        // Landscape (the Thor's main screen): title left, buttons right. Narrow/portrait: buttons go
        // under the title as a row of two, so the title never gets squeezed.
        val narrow = resources.configuration.screenWidthDp < 600
        val topBar = LinearLayout(this).apply {
            orientation = if (narrow) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (narrow) Gravity.START else Gravity.CENTER_VERTICAL
            setPadding(px(8), px(4), px(4), px(4))
            if (narrow) {
                addView(titleBlock)
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(grantBtn, LinearLayout.LayoutParams(0, wrap, 1f))
                    addView(openBtn, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = px(8) })
                })
            } else {
                addView(titleBlock, LinearLayout.LayoutParams(0, wrap, 1f))
                addView(grantBtn, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = px(8) })
                addView(openBtn, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = px(8) })
            }
        }

        logText = body("", 11.5f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
        val logTitle = body("Log · v${BuildConfig.VERSION_NAME}", 14f).apply { setTypeface(typeface, Typeface.BOLD) }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(10), px(6), px(10), px(24))
            addView(topBar)
            addView(section("Thor fixes"))
            addView(ramCard())
            addView(ownerCard())
            addView(section("DroidDeck games"))
            games.forEach { addView(gameCard(it)) }
            addView(card(logTitle, logText))
        }
        return ScrollView(this).apply {
            isFillViewport = true
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun gameCard(g: Game): View {
        // Left: cover art (portrait capsule from Steam's cache) with a letter placeholder underneath.
        val artW = px(64); val artH = px(96)
        val letter = TextView(this).apply {
            text = g.name.first().uppercase()
            textSize = 30f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = px(10).toFloat(); setColor(colorFor(g.id)) }
        }
        val art = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, px(10).toFloat())
            }
        }
        val artBox = FrameLayout(this).apply {
            addView(letter, FrameLayout.LayoutParams(artW, artH))
            addView(art, FrameLayout.LayoutParams(artW, artH))
        }

        // Middle: title and status. Tapping it opens the details.
        val title = body(g.name, 17f).apply { setTypeface(typeface, Typeface.BOLD) }
        val status = body("", 12.5f).apply { alpha = 0.8f }
        val details = body("Details ›", 12.5f).apply { setTextColor(Color.parseColor("#4FC3F7")); setPadding(0, px(4), 0, 0) }
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), 0, px(8), 0)
            addView(title); addView(status); addView(details)
            isClickable = true
            setOnClickListener { showDetails(g) }
        }

        // Right: the two actions.
        val buttons = LinkedHashMap<String, MaterialButton>()
        g.packs.forEachIndexed { i, pack ->
            buttons[pack.kind] = (if (i == 0) MaterialButton(this) else outlined("")).apply { setOnClickListener { onPack(g, pack) } }
        }
        // ~176dp on the Thor's landscape screen, narrower in portrait so the title keeps room.
        val btnW = px((resources.configuration.screenWidthDp * 0.36f).toInt().coerceIn(128, 190))
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            buttons.values.forEach { addView(it, LinearLayout.LayoutParams(btnW, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        }

        val rowLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(artBox, LinearLayout.LayoutParams(artW, artH))
            addView(middle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(right)
        }
        rows += Row(g, art, letter, status, buttons)
        return card(rowLayout, padV = 10)
    }

    // ---------- RAM fix (root) ----------

    private lateinit var ramStatus: TextView
    private lateinit var ramBoot: MaterialButton
    /** Start at boot as the root script last reported it; null until it has run. */
    private var ramBootOn: Boolean? = null

    private fun ramCard(): View {
        val title = body("RAM fix: stop loading-screen kills (root)", 16f).apply { setTypeface(typeface, Typeface.BOLD) }
        ramStatus = body("Status: checking…", 12.5f).apply { alpha = 0.85f }
        val details = body("What it does ›", 12.5f).apply { setTextColor(Color.parseColor("#4FC3F7")); setPadding(0, px(4), 0, 0) }
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), 0, px(8), 0)
            addView(title); addView(ramStatus); addView(details)
            isClickable = true
            setOnClickListener { showRamInfo() }
        }
        val start = MaterialButton(this).apply { text = "Start RAM fix"; withIcon(R.drawable.ic_launch); setOnClickListener { onRamStart() } }
        val stop = outlined("Stop RAM fix").apply { withIcon(R.drawable.ic_undo); setOnClickListener { onRamStop() } }
        val logBtn = outlined("View log").apply { withIcon(R.drawable.ic_info); setOnClickListener { showRamLog() } }
        ramBoot = outlined("Start at boot").apply { withIcon(R.drawable.ic_refresh); setOnClickListener { onRamBoot() } }
        val btnW = px((resources.configuration.screenWidthDp * 0.36f).toInt().coerceIn(128, 190))
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            listOf(start, stop, ramBoot, logBtn).forEach { addView(it, LinearLayout.LayoutParams(btnW, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(middle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(right)
        }
        return card(row, padV = 10)
    }

    /** One line for the card: running or not, and how fresh the log copy is. */
    private fun ramLine(st: RamFix.Status): String {
        val age = st.updated?.let { System.currentTimeMillis() / 1000 - it }
        val drops = st.log?.lines()?.count { it.contains(" drop(") } ?: 0
        val boot = when (st.boot) { true -> " · starts at boot"; false -> " · not at boot"; null -> "" }
        return when {
            st.running == true && age != null && age < 90 -> "Running ✓ · log updated ${age}s ago · $drops cache drop(s)$boot"
            st.running == true && age != null -> "Not running now (last seen ${age / 60} min ago)$boot. Tap Start RAM fix."
            st.running == false -> "Stopped$boot. Tap Start RAM fix."
            st.log != null -> "Log found ($drops cache drop(s)); running state unknown. Tap View log."
            else -> "Not started. Needs root: Magisk, or the Thor's Run Script (as Root)."
        }
    }

    private fun refreshRam() {
        if (!::ramStatus.isInitialized) return
        thread {
            val st = RamFix.status(this, allowSu = false)
            main.post {
                ramStatus.text = ramLine(st)
                ramBootOn = st.boot
                ramBoot.text = if (st.boot == true) "Don't start at boot" else "Start at boot"
            }
        }
    }

    private fun showRamInfo() {
        AlertDialog.Builder(this).setTitle("RAM fix")
            .setMessage(
                "On the AYN Thor, DroidDeck can be killed by Android's memory guard (lmkd) on loading screens even with " +
                    "RAM free: the GPU asks for memory faster than Android can clear its file cache, and Qualcomm keeps " +
                    "2–3 GB of RAM switched off until pressure has already started (DroidDeck issue #3324).\n\n" +
                    "This runs that issue's script (AYNRAMSCRIPT v7.2, MIT licence) as root while DroidDeck is open:\n" +
                    "• it drops clean file cache before it piles up (only when it would free something)\n" +
                    "• it switches the parked RAM on when DroidDeck starts\n\n" +
                    "It changes no settings and writes only its log. A reboot stops it and undoes everything, unless " +
                    "Start at boot is on: that adds one line to /data/boot_start.sh, which the Thor runs as root at boot. Tested by its author for 1 h 48 min of play on a 16 GB Thor with no kill."
            )
            .setPositiveButton("OK", null).show()
    }

    private fun onRamStart() {
        thread {
            val scripts = RamFix.scripts(this)
            if (RamFix.suInstalled() && RamFix.hasRoot()) {
                val ok = RamFix.startWithSu(scripts)
                log(if (ok) "RAM fix started as root (su). The log shows up within 10 seconds." else "RAM fix: su refused or failed.")
                main.postDelayed({ refreshRam() }, 12000)
                return@thread
            }
            val name = runCatching {
                RamFix.saveToDownloads(this, RamFix.STOP_FILE, RamFix.stopLines)
                RamFix.saveToDownloads(this, RamFix.START_FILE, RamFix.startLines(scripts))
            }.getOrElse { log("RAM fix: could not write to Downloads: ${it.message}"); return@thread }
            log("RAM fix: wrote ${RamFix.DOWNLOAD_DIR}/$name")
            main.post {
                AlertDialog.Builder(this).setTitle("Start it with the Thor's Run Script")
                    .setMessage(
                        "No Magisk root here, so use the Thor's own root runner:\n\n" +
                            "1. Open Settings > Handheld Settings (Thor Settings) > Run Script (as Root).\n" +
                            "2. Pick ${RamFix.DOWNLOAD_DIR}/$name.\n" +
                            "3. Come back here: the card says Running within about 15 seconds. View log shows what it does.\n\n" +
                            "Do this again after every reboot, or tap Start at boot so it starts by itself."
                    )
                    .setPositiveButton("Open Settings") { _, _ -> startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    .setNegativeButton("Later", null).show()
            }
        }
    }

    /** Adds the fix to /data/boot_start.sh (and starts it now), or takes it out again. */
    private fun onRamBoot() {
        val on = ramBootOn != true
        thread {
            val scripts = RamFix.scripts(this)
            if (RamFix.suInstalled() && RamFix.hasRoot()) {
                val ok = if (on) RamFix.startWithSu(scripts) && RamFix.bootWithSu(true) else RamFix.bootWithSu(false)
                log(
                    when {
                        !ok -> "RAM fix: su refused or failed."
                        on -> "RAM fix: started, and starts at every boot from now on."
                        else -> "RAM fix: no longer starts at boot (it keeps running until it is stopped or the device reboots)."
                    }
                )
                main.postDelayed({ refreshRam() }, 12000)
                return@thread
            }
            val name = runCatching {
                if (on) RamFix.saveToDownloads(this, RamFix.BOOT_ON_FILE, RamFix.startLines(scripts, boot = true))
                else RamFix.saveToDownloads(this, RamFix.BOOT_OFF_FILE, RamFix.bootOffLines)
            }.getOrElse { log("RAM fix: could not write to Downloads: ${it.message}"); return@thread }
            log("RAM fix: wrote ${RamFix.DOWNLOAD_DIR}/$name")
            main.post {
                AlertDialog.Builder(this).setTitle(if (on) "Start the RAM fix at every boot" else "Stop starting it at boot")
                    .setMessage(
                        "1. Open Settings > Handheld Settings (Thor Settings) > Run Script (as Root).\n" +
                            "2. Pick ${RamFix.DOWNLOAD_DIR}/$name.\n\n" +
                            if (on) "This starts the fix now and adds one line to ${RamFix.BOOT}, the script the Thor runs as root " +
                                "at boot, so it starts by itself after every reboot. Anything else in that file is kept. " +
                                "The card shows \"starts at boot\" within about 15 seconds."
                            else "This removes this app's line from ${RamFix.BOOT} and leaves the rest of the file alone. " +
                                "The fix keeps running until you stop it or reboot. The card updates the next time the fix runs."
                    )
                    .setPositiveButton("Open Settings") { _, _ -> startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    .setNegativeButton("Later", null).show()
            }
        }
    }

    private fun onRamStop() {
        thread {
            if (RamFix.suInstalled() && RamFix.hasRoot()) {
                log(if (RamFix.stopWithSu()) "RAM fix: stopping (within 30 seconds)." else "RAM fix: su refused or failed.")
                main.postDelayed({ refreshRam() }, 35000)
                return@thread
            }
            val name = runCatching { RamFix.saveToDownloads(this, RamFix.STOP_FILE, RamFix.stopLines) }
                .getOrElse { log("RAM fix: could not write to Downloads: ${it.message}"); return@thread }
            main.post {
                AlertDialog.Builder(this).setTitle("Stop the RAM fix")
                    .setMessage("In Settings > Handheld Settings > Run Script (as Root), pick ${RamFix.DOWNLOAD_DIR}/$name. " +
                        "It stops within 30 seconds." + if (ramBootOn == true) " Start at boot is on, so it starts again " +
                        "after the next reboot; tap Don't start at boot to change that." else " A reboot also stops it.")
                    .setPositiveButton("Open Settings") { _, _ -> startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    .setNegativeButton("Close", null).show()
            }
        }
    }

    private fun showRamLog() {
        val text = body("Reading…", 11.5f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(px(18), px(8), px(18), px(8)) }
        val scroll = ScrollView(this).apply { addView(text) }
        fun load() = thread {
            val st = RamFix.status(this, allowSu = RamFix.suInstalled())
            val tail = st.log?.lines()?.filter { it.isNotBlank() }?.takeLast(80)?.joinToString("\n")
            val out = buildString {
                append(ramLine(st)).append("\n\n").append(RamFix.summary(st.log))
                append("\n\nLINES: start = script began · hb = check once a minute (free RAM, file cache, memory stall) · " +
                    "drop(…) = cache cleared and how much it freed · onlined = parked RAM switched on")
                append("\n\nLAST ${tail?.lines()?.size ?: 0} LINES" + (if (st.source.isNotEmpty()) " (${st.source})" else "") + "\n")
                append(tail ?: "Nothing yet. After starting, the log appears within about 15 seconds.")
                append("\n\nAlso in ${RamFix.DOWNLOAD_DIR}/ramfix_log.txt (any file manager) and ${RamFix.LOG} (adb).")
            }
            main.post { text.text = out; scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }
        }
        val dlg = AlertDialog.Builder(this).setTitle("RAM fix log").setView(scroll)
            .setPositiveButton("Close", null)
            .setNeutralButton("Refresh", null)
            .show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { text.text = "Reading…"; load(); refreshRam() }
        dlg.setOnDismissListener { refreshRam() }
        load()
        refreshRam()
    }

    // ---------- launcher file access fix (root) ----------

    private val ownerTarget = OwnerFix.DROIDBRIDGE
    private lateinit var ownerStatus: TextView
    private lateinit var ownerBtn: MaterialButton

    private fun ownerCard(): View {
        val t = ownerTarget
        val title = body("${t.name}: fix copied-in files (root)", 16f).apply { setTypeface(typeface, Typeface.BOLD) }
        ownerStatus = body("Status: checking…", 12.5f).apply { alpha = 0.85f }
        val details = body("What it does ›", 12.5f).apply { setTextColor(Color.parseColor("#4FC3F7")); setPadding(0, px(4), 0, 0) }
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), 0, px(8), 0)
            addView(title); addView(ownerStatus); addView(details)
            isClickable = true
            setOnClickListener { showOwnerInfo() }
        }
        ownerBtn = MaterialButton(this).apply { text = "Fix file access"; withIcon(R.drawable.ic_launch); setOnClickListener { onOwnerFix() } }
        val report = outlined("View result").apply { withIcon(R.drawable.ic_info); setOnClickListener { showOwnerReport() } }
        val btnW = px((resources.configuration.screenWidthDp * 0.36f).toInt().coerceIn(128, 190))
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            listOf(ownerBtn, report).forEach { addView(it, LinearLayout.LayoutParams(btnW, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(middle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(right)
        }
        return card(row, padV = 10)
    }

    private fun ownerInstalled() = runCatching { packageManager.getPackageInfo(ownerTarget.pkg, 0); true }.getOrDefault(false)

    private fun refreshOwner() {
        if (!::ownerStatus.isInitialized) return
        val installed = ownerInstalled()
        ownerBtn.isEnabled = installed
        ownerStatus.text = if (!installed) "${ownerTarget.name} isn't installed."
        else OwnerFix.summary(OwnerFix.report(this, ownerTarget))
    }

    private fun showOwnerInfo() {
        AlertDialog.Builder(this).setTitle("Fix copied-in files")
            .setMessage(
                "Files you copy into ${ownerTarget.name}'s folder (Android/data/${ownerTarget.pkg}) with a PC, a file " +
                    "manager or another app keep the copier as their owner. The launcher can read them but not write " +
                    "them, so mods can't save their configs: you see \"Permission denied\" in the log, and packs with " +
                    "FerriteCore crash at Bootstrap.\n\n" +
                    "This gives every file in that folder back to the launcher, as root:\n" +
                    "• owner and group set to the launcher's (chown)\n" +
                    "• read/write turned on for it (chmod)\n" +
                    "• Android's security labels restored (restorecon)\n\n" +
                    "It deletes and moves nothing. Run it again whenever you copy more files in. Close the launcher first."
            )
            .setPositiveButton("OK", null).show()
    }

    private fun onOwnerFix() {
        val t = ownerTarget
        thread {
            val script = OwnerFix.script(this)
            if (RamFix.suInstalled() && RamFix.hasRoot()) {
                log("${t.name} file fix: running as root (su)…")
                val out = OwnerFix.runWithSu(script, t)
                log(out?.lines()?.lastOrNull { it.startsWith("RESULT: ") }?.let { "${t.name} file fix: ${it.removePrefix("RESULT: ")}" }
                    ?: "${t.name} file fix: su refused or failed.")
                main.post { refreshOwner(); if (out != null) showOwnerReport() }
                return@thread
            }
            val name = runCatching { RamFix.saveToDownloads(this, OwnerFix.runFile(t), OwnerFix.lines(script, t)) }
                .getOrElse { log("${t.name} file fix: could not write to Downloads: ${it.message}"); return@thread }
            log("${t.name} file fix: wrote ${RamFix.DOWNLOAD_DIR}/$name")
            main.post {
                AlertDialog.Builder(this).setTitle("Run it with the Thor's Run Script")
                    .setMessage(
                        "No Magisk root here, so use the Thor's own root runner:\n\n" +
                            "1. Close ${t.name}.\n" +
                            "2. Open Settings > Handheld Settings (Thor Settings) > Run Script (as Root).\n" +
                            "3. Pick ${RamFix.DOWNLOAD_DIR}/$name.\n" +
                            "4. Come back here and tap View result. A big folder can take a minute.\n\n" +
                            "The result is also saved as ${RamFix.DOWNLOAD_DIR}/${OwnerFix.reportName(t)}."
                    )
                    .setPositiveButton("Open Settings") { _, _ -> startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    .setNegativeButton("Later", null).show()
            }
        }
    }

    private fun showOwnerReport() {
        val r = OwnerFix.report(this, ownerTarget)
        val text = body(r ?: "No result yet. Tap Fix file access, and if it uses Run Script, run that first.", 11.5f).apply {
            typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(px(18), px(8), px(18), px(8))
        }
        AlertDialog.Builder(this).setTitle("${ownerTarget.name} file fix")
            .setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton("Close", null).show()
        refreshOwner()
    }

    private fun colorFor(id: String): Int {
        val palette = intArrayOf(0xFF0B5A7A.toInt(), 0xFF6A3D9A.toInt(), 0xFF8A3B12.toInt(), 0xFF1E6B3A.toInt(), 0xFF7A1E3A.toInt())
        return palette[(id.hashCode() and 0x7fffffff) % palette.size]
    }

    // ---------- state ----------

    private fun log(msg: String) = main.post { logText.append(msg + "\n") }

    private fun applier(d: DroidDeck) = Applier(this, d, ::log)

    /**
     * Install state per game id, from scanning DroidDeck's Steam libraries: absent from the map =
     * not scanned yet (no access), null = this game's install folder isn't in DroidDeck.
     */
    private val installs = HashMap<String, DroidDeck.Install?>()
    @Volatile private var working = false

    /** Labels come from this app's own records; enabled state comes from the install scan. */
    private fun refreshButtons() {
        val records = File(filesDir, "applied")
        for (r in rows) {
            val scanned = installs.containsKey(r.game.id)
            val install = installs[r.game.id]
            val installed = install != null
            val states = ArrayList<String>()
            for (pack in r.game.packs) {
                val btn = r.buttons[pack.kind] ?: continue
                val on = isApplied(r.game, pack)
                val outdated = on && isOutdated(r.game, pack)
                btn.text = when {
                    pack.manual != null -> "${pack.short.replaceFirstChar { it.uppercase() }}: how-to"
                    outdated -> if (pack.kind == Pack.SETTINGS) "Update settings" else "Update ${pack.short}"
                    pack.kind == Pack.SETTINGS -> if (on) "Revert settings" else "Apply best settings"
                    on -> "Revert ${pack.short}"
                    else -> "Apply ${pack.short}"
                }
                btn.withIcon(if (outdated) R.drawable.ic_refresh else iconFor(pack, on))
                // Applying needs the game's install folder in DroidDeck. Reverting stays possible after an
                // uninstall so changes can always be undone, and a how-to only shows text.
                btn.isEnabled = !working && (pack.manual != null || installed || (scanned && on))
                val label = if (pack.kind == Pack.SETTINGS) "Settings" else pack.short.replaceFirstChar { it.uppercase() }
                states += "$label: " + when {
                    pack.manual != null -> "in-game"
                    outdated -> "older version applied"
                    on -> "applied ✓"
                    else -> if (pack.kind == Pack.SETTINGS) "not applied" else "off"
                }
            }
            r.status.text = buildString {
                append(
                    when {
                        !scanned -> "Install: choose DroidDeck's folder to check"
                        installed -> "Installed ✓ " + install!!.gameDir.substringAfter("/steamapps/common/")
                        else -> "Not installed in DroidDeck"
                    }
                )
                append("\n").append(states.joinToString(" · "))
            }
            r.status.alpha = if (scanned && !installed) 0.55f else 0.8f
        }
    }

    /**
     * True when the applied version of [p] differs from the one bundled now (or predates fingerprints),
     * so the button offers to update it.
     */
    private fun isOutdated(g: Game, p: Pack): Boolean {
        val f = File(filesDir, "applied/" + if (p.kind == Pack.SETTINGS) "${g.id}.json" else "${g.id}.${p.kind}.json")
        val saved = runCatching { org.json.JSONObject(f.readText()).optString("fingerprint") }.getOrDefault("")
        return saved != p.fingerprint()
    }

    /** Glyph for a pack button: what it will do next (apply something, revert, or show a how-to). */
    private fun iconFor(p: Pack, applied: Boolean): Int = when {
        p.manual != null -> R.drawable.ic_info
        applied -> R.drawable.ic_undo
        p.kind == Pack.SETTINGS -> R.drawable.ic_tune
        p.kind == Pack.UI -> R.drawable.ic_format_size
        p.kind == "controller" -> R.drawable.ic_gamepad
        else -> R.drawable.ic_tune
    }

    /** Leading icon, tinted like the button's text (so it greys out with it). */
    private fun MaterialButton.withIcon(res: Int) {
        setIconResource(res)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        iconSize = px(18)
        iconPadding = px(6)
        iconTint = textColors
    }

    private fun isApplied(g: Game, p: Pack) =
        File(filesDir, "applied/" + if (p.kind == Pack.SETTINGS) "${g.id}.json" else "${g.id}.${p.kind}.json").isFile

    private fun busy(b: Boolean) = main.post { working = b; refreshButtons() }

    private val accessPrefs get() = getSharedPreferences("access", MODE_PRIVATE)

    private fun hasPersistedGrant(uri: Uri) =
        contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }

    /** Reconnects with a remembered grant, or explains and opens the picker on DroidDeck's folder. */
    private fun requestAccess() {
        val d = DroidDeck.detect(this).firstOrNull()
        if (d == null) {
            accessText.text = "DroidDeck isn't installed. Install it and set up its Linux runtime first."
            return
        }
        dd = d
        val saved = accessPrefs.getString("tree:${d.pkg}", null)?.let(Uri::parse)
        if (saved != null && hasPersistedGrant(saved)) {
            connect(d, saved); return
        }
        accessText.text = "No access yet. Tap Choose DroidDeck folder."
        AlertDialog.Builder(this)
            .setTitle("Choose DroidDeck's folder")
            .setMessage(
                "This app reads and changes DroidDeck's settings through Android's file picker. No root is needed.\n\n" +
                    "Next, the picker opens on DroidDeck's folder. If it doesn't, tap the menu (☰) and pick \"DroidDeck\". " +
                    "Then tap \"Use this folder\" and \"Allow\".\n\n" +
                    "Android only lets this app into the folder you choose: DroidDeck's settings, its Steam config and the " +
                    "games installed inside it. If you keep Steam games on shared storage or an SD card, the app asks for " +
                    "that library folder separately."
            )
            .setPositiveButton("Open picker") { _, _ -> pickFolder.launch(d.providerRoot) }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun onGrantButton() {
        val d = dd ?: return requestAccess()
        val lib = missingLibraries.firstOrNull()
        if (connected && lib != null) {
            val docId = if (lib.startsWith("/storage/emulated/0")) "primary:" + lib.removePrefix("/storage/emulated/0").trimStart('/')
            else lib.removePrefix("/storage/").substringBefore('/') + ":" + lib.removePrefix("/storage/").substringAfter('/', "")
            AlertDialog.Builder(this)
                .setTitle("Grant a Steam library folder")
                .setMessage("DroidDeck has a Steam library at:\n\n$lib\n\nIn the picker, open that folder, then tap \"Use this folder\" and \"Allow\".")
                .setPositiveButton("Open picker") { _, _ ->
                    pickFolder.launch(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", docId))
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            pickFolder.launch(d.providerRoot)
        }
    }

    private fun onFolderPicked(uri: Uri) {
        // The screen may have been rebuilt while the picker was open (Android can kill the app then).
        val d = dd ?: DroidDeck.detect(this).firstOrNull()?.also { dd = it } ?: return
        val base = Storage.basePathOf(uri)
        android.util.Log.i("DDHelper", "picked authority=${uri.authority} base=$base expected=${d.authority}")
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        when {
            uri.authority == d.authority && base != null && (base.endsWith("/${d.pkg}") || base.endsWith("/${d.pkg}/files")) -> {
                runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                accessPrefs.edit().putString("tree:${d.pkg}", uri.toString()).apply()
                connect(d, uri)
            }
            uri.authority == "com.android.externalstorage.documents" && base != null && connected -> {
                runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                val libs = accessPrefs.getStringSet("libraries", emptySet())!!.toMutableSet().apply { add(uri.toString()) }
                accessPrefs.edit().putStringSet("libraries", libs).apply()
                connect(d, Uri.parse(accessPrefs.getString("tree:${d.pkg}", null)!!))
            }
            else -> AlertDialog.Builder(this)
                .setTitle("That's not DroidDeck's folder")
                .setMessage("Pick the folder called \"DroidDeck\" (from the picker's ☰ menu) itself, not a folder inside it or somewhere else.")
                .setPositiveButton("Try again") { _, _ -> pickFolder.launch(d.providerRoot) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** Sets up storage from the saved grants, then checks which games are installed. */
    private fun connect(d0: DroidDeck, tree: Uri) {
        accessText.text = "Connecting to DroidDeck's folder…"
        thread {
            val base = Storage.basePathOf(tree)!!
            val data = if (base.endsWith("/files")) base.removeSuffix("/files") else base
            val d = d0.withData(data)
            val libTrees = accessPrefs.getStringSet("libraries", emptySet())!!.map(Uri::parse).filter(::hasPersistedGrant)
            val mounts = listOf(Storage.Mount(base, tree)) + libTrees.mapNotNull { t -> Storage.basePathOf(t)?.let { Storage.Mount(it, t) } }
            Scope.setDroidDeck(d.pkg, data)
            Storage.init(this, mounts)
            if (!Storage.isDir(d.files)) {
                main.post {
                    connected = false
                    accessText.text = "Access was granted, but DroidDeck's files folder can't be read. Tap Choose DroidDeck folder and pick the \"DroidDeck\" folder itself."
                    grantBtn.text = "Choose DroidDeck folder"
                }
                return@thread
            }
            // Registered Steam libraries on shared/SD storage: usable only once their folder is granted too.
            val external = d.externalLibraries()
            val granted = external.filter { Storage.isGranted(it) }
            Scope.setLibraries(granted)
            main.post {
                dd = d; connected = true
                missingLibraries = external - granted.toSet()
                grantBtn.text = if (missingLibraries.isEmpty()) "Change folder" else "Grant library folder"
                accessText.text = "Access: DroidDeck ${d.versionName ?: ""} folder (no root)\nChecking which games are installed…"
            }
            scanInstalls(d)
            main.post {
                val n = installs.values.count { it != null }
                accessText.text = buildString {
                    append("Access: DroidDeck ${d.versionName ?: ""} folder (no root) · $n of ${games.size} games found")
                    if (missingLibraries.isNotEmpty()) append("\nDroidDeck also has a Steam library at ${missingLibraries.first()}. Tap Grant library folder so games there are found too.")
                }
            }
            loadArtFromDroidDeck(d)
        }
    }

    /** Looks for each game's own install (appmanifest + folder + executable) and keeps the reasons. */
    private fun scanInstalls(d: DroidDeck) {
        for (g in games) {
            val report = DroidDeck.ScanReport()
            val install = runCatching { d.findInstall(g, report) }.getOrElse { report.add("Error: ${it.message}"); null }
            scanReports[g.id] = report.toString()
            log("${g.name}: " + (if (install != null) "found" else "not found") + "\n  " + report.lines.joinToString("\n  "))
            main.post { installs[g.id] = install; refreshButtons() }
        }
    }

    private val artShown = HashSet<Long>()

    private fun showArt(r: Row, bmp: android.graphics.Bitmap) = main.post {
        artShown += r.game.steamAppId
        r.art.setImageBitmap(bmp); r.art.visibility = View.VISIBLE
    }

    /** Cover art: cached copy first, then Steam's public CDN. Needs no root, so it runs at startup. */
    private fun loadArt() {
        for (r in rows) CoverArt.cached(this, r.game.steamAppId)?.let { showArt(r, it) }
        thread {
            for (r in rows) {
                if (CoverArt.cached(this, r.game.steamAppId) != null) continue
                CoverArt.download(this, r.game.steamAppId)?.let { showArt(r, it) }
            }
        }
    }

    /** Offline fallback: art from DroidDeck's own Steam cache, for anything the CDN didn't supply. */
    private fun loadArtFromDroidDeck(d: DroidDeck) {
        for (r in rows) {
            if (r.game.steamAppId in artShown || CoverArt.cached(this, r.game.steamAppId) != null) continue
            CoverArt.fromDroidDeck(this, d, r.game.steamAppId)?.let { showArt(r, it) }
        }
    }

    private fun requireReady(): DroidDeck? {
        val d = dd
        if (!connected || d == null) {
            AlertDialog.Builder(this).setMessage("Tap Choose DroidDeck folder first so the app can reach DroidDeck's settings.")
                .setPositiveButton("OK", null).show()
            return null
        }
        return d
    }

    // ---------- actions ----------

    private fun onPack(g: Game, pack: Pack) {
        if (pack.manual != null) {
            AlertDialog.Builder(this).setTitle("${g.name}: ${pack.name}").setMessage(pack.manual)
                .setPositiveButton("OK", null).show()
            return
        }
        val d = requireReady() ?: return
        if (isApplied(g, pack) && isOutdated(g, pack)) {
            // A newer profile is bundled: re-applying reverts the old one first, then applies the new one.
            AlertDialog.Builder(this)
                .setTitle("Update ${pack.short} for ${g.name}?")
                .setMessage("This version of the app has a newer ${pack.name.lowercase()} profile. Updating puts back what the " +
                    "old one changed, then applies the new one.\n\n" + describe(pack) + "\n\n$CLOSE_FIRST")
                .setPositiveButton("Update") { _, _ -> run(d) { it.apply(g, pack) } }
                .setNegativeButton("Revert instead") { _, _ -> run(d) { it.revert(g, pack) } }
                .setNeutralButton("Force stop DroidDeck") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${d.pkg}")))
                }
                .show()
        } else if (isApplied(g, pack)) confirm(
            "Revert ${pack.short} for ${g.name}?",
            "Puts back exactly what this app changed for ${pack.name}.\n\n$CLOSE_FIRST",
            "Revert", d,
        ) { run(d) { it.revert(g, pack) } }
        else confirm(
            if (pack.kind == Pack.SETTINGS) "Apply the best settings for ${g.name}?" else "${pack.name} for ${g.name}?",
            describe(pack) + "\n\n$CLOSE_FIRST\n\nYour files are backed up, and tapping again reverts everything.",
            "Apply", d,
        ) { run(d) { it.apply(g, pack) } }
    }

    private fun describe(p: Pack) = buildString {
        append(p.description)
        val env = p.env.filterKeys { !it.startsWith("FEX_") }
        if (env.isNotEmpty() || p.launchOptions != null || p.tweaks.isNotEmpty()) append("\n\nAlso applies:")
        env.forEach { (k, v) -> append("\n• $k=${v ?: "(unset)"}") }
        p.launchOptions?.let { append("\n• Steam launch options: $it") }
        p.tweaks.forEach { append("\n• ${it.name}") }
    }

    private fun confirm(title: String, msg: String, ok: String, d: DroidDeck, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton(ok) { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            // Without root this app can't close DroidDeck itself; Android's App info page can.
            .setNeutralButton("Force stop DroidDeck") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${d.pkg}")))
            }
            .show()
    }

    private companion object {
        const val CLOSE_FIRST = "Close DroidDeck first: if a Steam session is running, Steam rewrites its config when it " +
            "exits and can undo the change. Tap Force stop DroidDeck to open its App info page, tap Force stop, " +
            "then come back here."
    }

    private fun run(d: DroidDeck, action: (Applier) -> Unit) {
        logText.text = ""
        busy(true)
        thread {
            try {
                action(applier(d))
            } catch (e: Exception) {
                log("ERROR: ${e.message}")
            } finally {
                busy(false); main.post { refreshButtons() }
            }
        }
    }

    private fun showDetails(g: Game) {
        val text = body("", 13.5f).apply { setPadding(px(22), px(8), px(22), px(8)); setTextIsSelectable(true) }
        val base = buildString {
            append("Steam app ${g.steamAppId}\n${g.summary}\n\n")
            append("BEST SETTINGS\n").append(describe(g.settings))
            (listOfNotNull(g.ui) + g.extras).forEach { append("\n\n${it.name.uppercase()}\n").append(it.manual ?: describe(it)) }
            append("\n\nNOTES\n").append(g.notes.joinToString("\n\n") { "• $it" })
        }
        text.text = base + "\n\nCURRENT STATE\nReading…"
        AlertDialog.Builder(this).setTitle(g.name)
            .setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton("Close", null).show()
        val d = dd
        if (!connected || d == null) {
            text.text = base + "\n\nCURRENT STATE\nChoose DroidDeck's folder to read its current settings."
            return
        }
        val scan = scanReports[g.id]?.let { "\n\nINSTALL CHECK\n$it" }.orEmpty()
        thread {
            val s = runCatching { applier(d).status(g) }.getOrElse { "Could not read status: ${it.message}" }
            main.post { text.text = base + scan + "\n\nCURRENT STATE\n" + s }
        }
    }

    private fun openDroidDeck() {
        val pkg = dd?.pkg ?: DroidDeck.PACKAGES.first()
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) log("Could not open $pkg") else startActivity(intent)
    }
}
