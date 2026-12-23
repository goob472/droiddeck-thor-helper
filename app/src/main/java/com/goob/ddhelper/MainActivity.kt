package com.goob.ddhelper

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.R as MR
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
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
    /** The setup banner's button: choose DroidDeck's folder, or grant a Steam library folder. */
    private lateinit var grantBtn: MaterialButton

    /** Android's folder picker. Opens on DroidDeck's folder, or on a Steam library that needs a grant. */
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        android.util.Log.i("DDHelper", "folder picker returned: $uri")
        if (uri != null) onFolderPicked(uri)
    }

    private lateinit var accessText: TextView
    /** Top-bar buttons that only mean something with DroidDeck installed. */
    private val ddButtons = ArrayList<View>()
    private var folderBtn: View? = null
    private lateinit var logText: TextView
    private val rows = ArrayList<Row>()

    /** The views of one game's row in the list. */
    private inner class Row(
        val game: Game,
        val art: ImageView,
        val letter: TextView,
        val status: TextView,
    )

    private val dp get() = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        games = GameDb.parse(assets.open("games.json").bufferedReader().readText())
        savedInstanceState?.getString("selected")?.let { selected = it }
        setContentView(buildUi())
        refreshButtons()
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuResult)
        // Shizuku hands its connection over a moment after the app starts (or whenever Shizuku starts later), so
        // this waits for it. Not allowed yet: ask once, so every root fix can use it.
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(shizukuReady)
        loadArt()
        if (twoPane) select(selected)
        requestAccess()
        thread { log("DroidBridge detection:\n" + OwnerFix.diagnose(this, OwnerFix.DROIDBRIDGE).prependIndent("  ")) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("selected", selected)
    }

    override fun onDestroy() {
        runCatching { rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuResult) }
        runCatching { rikka.shizuku.Shizuku.removeBinderReceivedListener(shizukuReady) }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refreshRam()
        refreshOwner()
        refreshRoot()
        resumePendingRoot()
        checkBuild()
    }

    // ---------- UI construction ----------
    // Settings-style layout (Material 3): grouped list rows on the left, the selected item's details and
    // actions in a pane on the right. On a narrow screen the details open in a bottom sheet instead.

    /** Landscape on the Thor's main screen; the bottom screen and portrait get one column. */
    private val twoPane get() = resources.configuration.screenWidthDp >= 600
    /** What the details show: "ram", "owner" or a game id. */
    private var selected = "ram"
    private val listRows = HashMap<String, View>()
    private lateinit var root: View
    private lateinit var detailBox: LinearLayout
    private var detailScroll: ScrollView? = null
    private var sheet: BottomSheetDialog? = null
    private var sheetBox: LinearLayout? = null
    private lateinit var banner: View
    private lateinit var bannerText: TextView
    private val artBitmaps = HashMap<Long, Bitmap>()
    /** Current-state text per game id, read from DroidDeck's files when the game is selected. */
    private val stateCache = HashMap<String, String>()
    /** True while switches are set from code, so their listeners don't act. */
    private var quiet = false

    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private val match = ViewGroup.LayoutParams.MATCH_PARENT

    private fun col(attr: Int) = MaterialColors.getColor(this, attr, Color.MAGENTA)

    private fun text(t: CharSequence, style: Int, colorAttr: Int = MR.attr.colorOnSurface) = TextView(this).apply {
        setTextAppearance(style); text = t; setTextColor(col(colorAttr))
    }

    private fun support(t: String = "") = text(t, MR.style.TextAppearance_Material3_BodyMedium, MR.attr.colorOnSurfaceVariant)

    /** Plain text for dialogs. */
    private fun body(t: String = "", size: Float = 14f) =
        TextView(this).apply { text = t; textSize = size; setLineSpacing(0f, 1.15f); setTextColor(col(MR.attr.colorOnSurface)) }

    private fun rounded(color: Int, radiusDp: Int = 16) =
        GradientDrawable().apply { cornerRadius = px(radiusDp).toFloat(); setColor(color) }

    private fun vertical(vararg children: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; children.forEach { addView(it) }
    }

    private enum class Tone { GOOD, INFO, NEUTRAL }

    /** A small status label. Always text plus colour, never colour alone. */
    private fun chip(t: String, tone: Tone) = text(t, MR.style.TextAppearance_Material3_LabelLarge).apply {
        val (bg, fg) = when (tone) {
            Tone.GOOD -> MR.attr.colorPrimaryContainer to MR.attr.colorOnPrimaryContainer
            Tone.INFO -> MR.attr.colorTertiaryContainer to MR.attr.colorOnTertiaryContainer
            Tone.NEUTRAL -> MR.attr.colorSurfaceContainerHighest to MR.attr.colorOnSurfaceVariant
        }
        background = rounded(col(bg), 8); setTextColor(col(fg))
        setPadding(px(10), px(3), px(10), px(3))
        lead(when (tone) { Tone.GOOD -> Glyph.CHECK; Tone.INFO -> Glyph.INFO; Tone.NEUTRAL -> Glyph.INFO }, 16, 6)
    }

    private fun wrapLp(top: Int = 0) = LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = px(top) }

    /** Row background: ripple, a filled highlight when selected, and a clear outline when the D-pad is on it. */
    private fun rowBackground(): Drawable {
        val r = px(12).toFloat()
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                cornerRadius = r; setColor(col(MR.attr.colorSecondaryContainer)); setStroke(px(2), col(MR.attr.colorPrimary))
            })
            addState(intArrayOf(android.R.attr.state_activated), GradientDrawable().apply {
                cornerRadius = r; setColor(col(MR.attr.colorSecondaryContainer))
            })
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
        val ripple = (col(MR.attr.colorOnSurface) and 0x00FFFFFF) or 0x1F000000
        return RippleDrawable(ColorStateList.valueOf(ripple), states, rounded(Color.WHITE, 12))
    }

    private fun leadIcon(g: Glyph) = ImageView(this).apply {
        setImageDrawable(g.drawable(this@MainActivity, px(24))); imageTintList = ColorStateList.valueOf(col(MR.attr.colorPrimary))
        layoutParams = LinearLayout.LayoutParams(px(ICON), px(ICON))
    }

    private fun chevron() = ImageView(this).apply {
        setImageDrawable(Glyph.CHEVRON.drawable(this@MainActivity, px(20)))
        imageTintList = ColorStateList.valueOf(col(MR.attr.colorOnSurfaceVariant))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** One list row: leading icon or art, title and status, and an optional switch or chevron. */
    private fun listRow(key: String?, lead: View, title: String, status: TextView, trail: View?, onClick: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64)
            setPadding(px(14), px(10), px(14), px(10))
            background = rowBackground()
            isFocusable = true; isClickable = true
            setOnClickListener { onClick() }
            val texts = vertical(text(title, MR.style.TextAppearance_Material3_TitleMedium), status)
            addView(lead, (lead.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(wrap, wrap)).apply { marginEnd = px(ICON_GAP) })
            addView(texts, LinearLayout.LayoutParams(0, wrap, 1f))
            trail?.let { addView(it, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = px(12) }) }
            if (key != null) listRows[key] = this
        }

    /** Rows grouped on one rounded surface, like Android's Settings. */
    private fun group(vararg rowViews: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(col(MR.attr.colorSurfaceContainer), 20)
        setPadding(px(4), px(4), px(4), px(4))
        rowViews.forEach { addView(it, LinearLayout.LayoutParams(match, wrap)) }
    }

    private fun section(t: String, g: Glyph) = text(t, MR.style.TextAppearance_Material3_TitleSmall, MR.attr.colorPrimary).apply {
        setPadding(px(18), px(20), 0, px(8))   // the same column as the rows below
        lead(g)
    }

    private fun iconBtn(g: Glyph, desc: String, onClick: () -> Unit) =
        MaterialButton(this, null, MR.attr.materialIconButtonStyle).apply {
            icon = g.drawable(this@MainActivity, px(24)); iconSize = px(24)
            iconTint = ColorStateList.valueOf(col(MR.attr.colorOnSurfaceVariant))
            contentDescription = desc; tooltipText = desc
            setOnClickListener { onClick() }
        }

    private fun filled(label: String, icon: Glyph, tag: String, onClick: () -> Unit) =
        MaterialButton(this).apply { text = label; withIcon(icon); this.tag = tag; setOnClickListener { onClick() } }

    private fun outlined(label: String, icon: Glyph, tag: String, onClick: () -> Unit) =
        MaterialButton(this, null, MR.attr.materialButtonOutlinedStyle).apply {
            text = label; withIcon(icon); this.tag = tag; setOnClickListener { onClick() }
        }

    /** Whether something is in place. Shown by a button's colour, and always in its words and icon too. */
    private enum class Mark(val color: Int, val glyph: Glyph) {
        ON(0xFF2E7D32.toInt(), Glyph.CHECK),
        OFF(0xFFC62828.toInt(), Glyph.CROSS),
        /** Applied but not complete or current, or still changing. */
        PARTLY(0xFF8A5A00.toInt(), Glyph.WARN),
        UNKNOWN(0xFF4A524C.toInt(), Glyph.HELP),
    }

    /** A button that shows a state: green when in place, red when not. [hint] says what a tap does. */
    private fun stateButton(mark: Mark, label: String, hint: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) =
        MaterialButton(this).apply {
            text = "$label\n$hint"
            backgroundTintList = ColorStateList.valueOf(mark.color)
            setTextColor(Color.WHITE)
            withIcon(mark.glyph)
            // A clear outline when the D-pad is on it.
            strokeColor = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Color.WHITE, Color.TRANSPARENT))
            strokeWidth = px(3)
            this.tag = tag; isEnabled = enabled
            alpha = if (enabled) 1f else 0.6f   // still shows its state
            setOnClickListener { onClick() }
        }

    /** A dialog with an icon beside its title. */
    private fun dialog(g: Glyph, title: String) = MaterialAlertDialogBuilder(this).setTitle(title)
        .setIcon(g.drawable(this, px(24)).apply { setTint(col(MR.attr.colorPrimary)) })

    /** Puts a small icon in front of a heading or label, in the text's own colour. */
    private fun TextView.lead(g: Glyph, sizeDp: Int = ICON, gapDp: Int = ICON_GAP) = apply {
        setCompoundDrawablesRelative(g.drawable(this@MainActivity, px(sizeDp)).apply { setBounds(0, 0, px(sizeDp), px(sizeDp)); setTint(currentTextColor) }, null, null, null)
        compoundDrawablePadding = px(gapDp)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
    }

    private fun buildUi(): View {
        accessText = text("Checking access…", MR.style.TextAppearance_Material3_BodySmall, MR.attr.colorOnSurfaceVariant).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(20), px(8), px(8), px(4))
            addView(vertical(text(getString(R.string.app_name), MR.style.TextAppearance_Material3_TitleLarge), accessText), LinearLayout.LayoutParams(0, wrap, 1f))
            addView(iconBtn(Glyph.OPEN, "Open DroidDeck") { openDroidDeck() }.also { ddButtons += it })
            addView(iconBtn(Glyph.FOLDER, "Choose DroidDeck folder") { onGrantButton() }.also { ddButtons += it; folderBtn = it })
            addView(iconBtn(Glyph.LOG, "Log") { showLog() })
        }

        logText = TextView(this).apply {
            setTextAppearance(MR.style.TextAppearance_Material3_BodySmall); textSize = 11.5f; typeface = Typeface.MONOSPACE
            setTextColor(col(MR.attr.colorOnSurface)); setTextIsSelectable(true)
        }

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(4), px(12), px(24))
            addView(banner())
            addView(group(rootRow()).apply { layoutParams = LinearLayout.LayoutParams(match, wrap).apply { topMargin = px(12) } })
            addView(section("Thor fixes", Glyph.LIGHTNING))
            addView(group(ramRow(), bootRow()))
            addView(section(OwnerFix.DROIDBRIDGE.name, Glyph.CUBE))
            addView(group(ownerRow(), loaderRow()))
            addView(section("DroidDeck games", Glyph.GAMEPAD))
            addView(group(*games.map { gameRow(it) }.toTypedArray()))
        }
        val listScroll = ScrollView(this).apply { addView(list) }
        detailBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(20), px(20), px(20)) }
        val content: View = if (twoPane) LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(listScroll, LinearLayout.LayoutParams(0, match, 1.15f))
            val pane = ScrollView(this@MainActivity).apply {
                background = rounded(col(MR.attr.colorSurfaceContainerLow), 24)
                addView(detailBox)
            }
            detailScroll = pane
            addView(pane, LinearLayout.LayoutParams(0, match, 1f).apply { setMargins(px(4), px(8), px(16), px(16)) })
        } else listScroll
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar)
            addView(content, LinearLayout.LayoutParams(match, 0, 1f))
        }
        return root
    }

    private fun banner(): View {
        bannerText = text("", MR.style.TextAppearance_Material3_BodyMedium, MR.attr.colorOnPrimaryContainer)
        grantBtn = MaterialButton(this).apply { text = "Choose folder"; withIcon(Glyph.FOLDER); setOnClickListener { onGrantButton() } }
        banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(col(MR.attr.colorPrimaryContainer), 20)
            setPadding(px(18), px(12), px(12), px(12))
            addView(bannerText, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(grantBtn, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = px(12) })
            visibility = View.GONE
        }
        return FrameLayout(this).apply { setPadding(0, px(8), 0, 0); addView(banner) }
    }

    /** The line under the title; null hides it (when the banner already says the same). */
    private fun status(t: String?) {
        accessText.text = t ?: ""
        accessText.visibility = if (t == null) View.GONE else View.VISIBLE
    }

    /** Shows the setup banner with [msg] (null hides it), and its button labelled [button] (null hides that). */
    private fun setBanner(msg: String?, button: String? = "Choose folder") {
        banner.visibility = if (msg == null) View.GONE else View.VISIBLE
        bannerText.text = msg ?: ""
        grantBtn.visibility = if (msg == null || button == null) View.GONE else View.VISIBLE
        button?.let { grantBtn.text = it }
        // The top bar's folder button does the same as the banner's: show one of them.
        if (dd != null) folderBtn?.visibility = if (grantBtn.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun gameRow(g: Game): View {
        val w = px(40); val h = px(60)
        val letter = TextView(this).apply {
            text = g.name.first().uppercase()
            setTextAppearance(MR.style.TextAppearance_Material3_TitleMedium); gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(colorFor(g.id), 8)
        }
        val art = coverView()
        val thumb = FrameLayout(this).apply {
            addView(letter, FrameLayout.LayoutParams(w, h)); addView(art, FrameLayout.LayoutParams(w, h))
            layoutParams = LinearLayout.LayoutParams(w, h)
        }
        val status = support()
        val row = listRow(g.id, thumb, g.name, status, chevron()) { select(g.id) }
        rows += Row(g, art, letter, status)
        return row
    }

    private fun coverView() = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = View.GONE
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, px(8).toFloat())
        }
    }

    // ---------- details (pane or bottom sheet) ----------

    private fun select(key: String) {
        selected = key
        listRows.forEach { (k, v) -> v.isActivated = twoPane && k == key }
        games.firstOrNull { it.id == key }?.let { loadState(it) }
        if (twoPane) {
            renderInto(detailBox, keepFocus = false)
            detailScroll?.scrollTo(0, 0)
        } else {
            sheet?.dismiss()
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(4), px(20), px(28)) }
            sheetBox = box
            renderInto(box, keepFocus = false)
            sheet = BottomSheetDialog(this).apply {
                setContentView(vertical(
                    com.google.android.material.bottomsheet.BottomSheetDragHandleView(this@MainActivity),
                    ScrollView(this@MainActivity).apply { addView(box) },
                ))
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
                setOnDismissListener { if (sheet === this) { sheet = null; sheetBox = null } }
                show()
            }
        }
    }

    /** Rebuilds the details for what is selected, keeping the D-pad on the same button. */
    private fun refreshDetail() {
        if (!::detailBox.isInitialized) return
        if (twoPane) renderInto(detailBox) else sheetBox?.let { if (sheet?.isShowing == true) renderInto(it) }
    }

    private fun renderInto(box: LinearLayout, keepFocus: Boolean = true) {
        val focusTag = if (keepFocus) box.findFocus()?.tag else null
        box.removeAllViews()
        when (selected) {
            "ram" -> ramDetail(box)
            "root" -> rootDetail(box)
            "owner" -> ownerDetail(box)
            "loader" -> loaderDetail(box)
            else -> games.firstOrNull { it.id == selected }?.let { gameDetail(box, it) } ?: ramDetail(box)
        }
        focusTag?.let { box.findViewWithTag<View>(it)?.requestFocus() }
    }

    private fun detailTitle(box: LinearLayout, title: String, chipText: String, tone: Tone, line: String?) {
        box.addView(text(title, MR.style.TextAppearance_Material3_HeadlineSmall))
        box.addView(chip(chipText, tone), wrapLp(8))
        line?.let { box.addView(support(it).apply { setPadding(0, px(8), 0, 0) }) }
    }

    private fun detailButtons(box: LinearLayout, vararg buttons: MaterialButton) {
        box.addView(View(this), LinearLayout.LayoutParams(1, px(12)))
        buttons.forEach { box.addView(it, LinearLayout.LayoutParams(match, wrap)) }
    }

    private fun detailSection(box: LinearLayout, title: String, body: String, g: Glyph = Glyph.INFO) {
        box.addView(text(title, MR.style.TextAppearance_Material3_TitleSmall, MR.attr.colorPrimary).apply { setPadding(px(EDGE), px(20), px(EDGE), px(6)); lead(g) })
        box.addView(text(body, MR.style.TextAppearance_Material3_BodyMedium, MR.attr.colorOnSurfaceVariant).apply { setPadding(px(EDGE), 0, px(EDGE), 0); setTextIsSelectable(true) })
    }

    private fun gameDetail(box: LinearLayout, g: Game) {
        val scanned = installs.containsKey(g.id)
        val install = installs[g.id]
        val w = px(84); val h = px(126)
        val cover = FrameLayout(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = g.name.first().uppercase(); setTextAppearance(MR.style.TextAppearance_Material3_HeadlineMedium)
                gravity = Gravity.CENTER; setTextColor(Color.WHITE); background = rounded(colorFor(g.id), 10)
            }, FrameLayout.LayoutParams(w, h))
            artBitmaps[g.steamAppId]?.let { bmp ->
                addView(coverView().apply { setImageBitmap(bmp); visibility = View.VISIBLE }, FrameLayout.LayoutParams(w, h))
            }
        }
        val (chipText, tone) = when {
            !scanned -> "Not checked yet" to Tone.NEUTRAL
            install != null -> "Installed" to Tone.GOOD
            else -> "Not installed in DroidDeck" to Tone.NEUTRAL
        }
        val head = vertical(
            text(g.name, MR.style.TextAppearance_Material3_HeadlineSmall),
            chip(chipText, tone).also { it.layoutParams = wrapLp(8) },
            support(g.summary).apply { setPadding(0, px(8), 0, 0) },
        )
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(cover, LinearLayout.LayoutParams(w, h))
            addView(head, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = px(16) })
        })
        g.needsBuild?.let { buildSection(box, g, it) }
        detailButtons(box, *g.packs.map { packButton(g, it) }.toTypedArray())
        if (!connected) box.addView(support(
            if (dd == null) "Install DroidDeck to apply these. The settings below show what they change."
            else "Choose DroidDeck's folder (the folder button at the top) to check the install and apply settings."
        ).apply { setPadding(0, px(4), 0, 0) })
        detailSection(box, "Best settings", describe(g.settings), Glyph.TUNE)
        (listOfNotNull(g.ui) + g.extras).forEach { detailSection(box, it.name, it.manual ?: describe(it), glyphFor(it)) }
        if (g.notes.isNotEmpty()) detailSection(box, "Notes", g.notes.joinToString("\n\n") { "• $it" }, Glyph.NOTE)
        scanReports[g.id]?.let { detailSection(box, "Install check", it, Glyph.SEARCH) }
        detailSection(
            box, "Current state",
            when { dd == null -> "DroidDeck isn't installed."; !connected -> "Choose DroidDeck's folder to read its current settings."; else -> stateCache[g.id] ?: "Reading…" },
            Glyph.LIST,
        )
    }

    /** Whether the installed DroidDeck has the fix a game depends on, per game id; absent = not checked yet. */
    private val buildFix = HashMap<String, Pair<DroidDeckBuild.Fix, String?>>()
    private var buildCheck = 0

    /** Checks the installed DroidDeck build against what the games need. Needs no folder access. */
    private fun checkBuild() {
        val d = dd ?: return
        val run = ++buildCheck
        thread {
            for (g in games) {
                val needs = g.needsBuild ?: continue
                val result = DroidDeckBuild.check(this, d, needs)
                main.post { if (run == buildCheck && buildFix.put(g.id, result) != result) refreshButtons() }
            }
        }
    }

    private fun buildSection(box: LinearLayout, g: Game, needs: NeedsBuild) {
        if (dd == null) return
        val (fix, label) = buildFix[g.id] ?: (null to null)
        val name = label ?: "This DroidDeck"
        detailSection(box, needs.title, when (fix) {
            null -> "Checking which DroidDeck build is installed…"
            DroidDeckBuild.Fix.HAS -> "$name has the fix. ${needs.why}"
            DroidDeckBuild.Fix.MISSING -> "$name doesn't have the fix. ${needs.why} Preview builds of DroidDeck have it."
            DroidDeckBuild.Fix.UNKNOWN -> "Couldn't tell whether this DroidDeck has the fix (offline, or a test build). ${needs.why} " +
                "The newest Preview build of DroidDeck has it."
        }, Glyph.WIFI)
        detailButtons(box, when (fix) {
            null -> stateButton(Mark.UNKNOWN, "${needs.title}: checking…", "Reading DroidDeck's version", "build", enabled = false) {}
            DroidDeckBuild.Fix.HAS -> stateButton(Mark.ON, "${needs.title}: installed", "DroidDeck has it", "build") { say("$name has the fix. Nothing to do.") }
            DroidDeckBuild.Fix.MISSING -> stateButton(Mark.OFF, "${needs.title}: not installed", "Tap to get it in DroidDeck", "build") { openPreviewUpdate(needs) }
            DroidDeckBuild.Fix.UNKNOWN -> stateButton(Mark.UNKNOWN, "${needs.title}: can't tell", "Tap to get it in DroidDeck", "build") { openPreviewUpdate(needs) }
        })
    }

    private fun openPreviewUpdate(needs: NeedsBuild) {
        val d = dd ?: return
        dialog(Glyph.WIFI, "${needs.title}: update DroidDeck")
            .setMessage(
                "This opens DroidDeck. On its Updates page, choose Preview, then install the build it offers. " +
                    "It installs over your current DroidDeck and keeps your games and settings.\n\n" +
                    "Preview builds are newer and less tested than Stable. To leave Preview later, choose Stable on the same page; " +
                    "you move over at the next Stable release.",
            )
            .setPositiveButton("Open DroidDeck") { _, _ ->
                // Newer builds open their Updates page for this link. 0.8.0085 doesn't know it, but opens
                // that page for the extra its own update notification sends.
                val opened = listOfNotNull(
                    Intent(Intent.ACTION_VIEW, Uri.parse("droiddeck://update/preview")).setPackage(d.pkg),
                    packageManager.getLaunchIntentForPackage(d.pkg)?.putExtra("droiddeck.nav", "updates"),
                ).any { runCatching { startActivity(it) }.isSuccess }
                if (!opened) say("Couldn't open DroidDeck. Open it yourself and go to Updates > Preview.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Reads the game's current DroidDeck settings in the background for the details. */
    private fun loadState(g: Game) {
        val d = dd ?: return
        if (!connected) return
        thread {
            val s = runCatching { applier(d).status(g) }.getOrElse { "Could not read status: ${it.message}" }
            main.post { stateCache[g.id] = s; if (selected == g.id) refreshDetail() }
        }
    }

    private fun showLog() {
        (logText.parent as? ViewGroup)?.removeView(logText)
        logText.setPadding(px(24), px(8), px(24), px(8))
        val scroll = ScrollView(this).apply { addView(logText) }
        dialog(Glyph.LOG, "Log · v${BuildConfig.VERSION_NAME}")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .show()
        if (logText.text.isEmpty()) logText.text = "Nothing logged yet."
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** Logs [msg] and shows it briefly at the bottom of the screen. */
    private fun say(msg: String) {
        log(msg)
        main.post { Snackbar.make(root, msg, Snackbar.LENGTH_LONG).setAction("Log") { showLog() }.show() }
    }

    // ---------- RAM fix (root) ----------

    private lateinit var ramStatus: TextView
    private lateinit var ramSwitch: MaterialSwitch
    private lateinit var ramBoot: MaterialSwitch
    /** Start at boot as the root script last reported it; null until it has run. */
    private var ramBootOn: Boolean? = null
    private var ramState: RamFix.Status? = null
    /** Started or stopped but not seen yet: the wanted state, and what's being waited for. */
    private var ramPending: Pair<Boolean, String>? = null

    // ---------- root access ----------

    private lateinit var rootStatus: TextView

    private fun rootRow(): View {
        rootStatus = support("Checking…")
        return listRow("root", leadIcon(Glyph.KEY), "Root access", rootStatus, chevron()) { select("root") }
    }

    /** Checks the root routes again (off the main thread) and updates the row and its details. */
    private fun refreshRoot() {
        if (!::rootStatus.isInitialized) return
        thread {
            val st = RootCheck.check(this)
            log("Root: ${st.line}")
            if (st.route == RootCheck.Route.HELPER) prefs.edit().putBoolean("agent_seen", true).apply()
            main.post {
                rootStatus.text = when (st.route) {
                    RootCheck.Route.SU -> "Available · su"
                    RootCheck.Route.SHIZUKU -> "Available · Shizuku"
                    RootCheck.Route.HELPER -> "Available · ThorFixer's root helper"
                    RootCheck.Route.NONE -> st.line
                }
                refreshRam()
                if (selected == "root") refreshDetail()
            }
        }
    }

    private fun rootDetail(box: LinearLayout) {
        val st = RootCheck.last
        val ok = st != null && st.route != RootCheck.Route.NONE
        detailTitle(box, "Root access", when { st == null -> "Checking"; ok -> "Available"; else -> "Not available" },
            if (ok) Tone.GOOD else Tone.NEUTRAL, st?.line ?: "Checking…")
        val buttons = arrayListOf(outlined("Check again", Glyph.REFRESH, "root:check") { refreshRoot() })
        when (st?.next) {
            "shizuku_allow" -> buttons.add(0, filled("Allow in Shizuku", Glyph.KEY, "root:shizuku") {
                pendingShizuku = { refreshRoot() }; ShizukuRoot.request()
            })
        }
        if (st?.route == RootCheck.Route.NONE && st.next != "shizuku_allow") buttons.add(0, filled("Set up root helper", Glyph.WRENCH, "root:helper") {
            thread { offerRootSetup { refreshRoot() } }
        })
        detailButtons(box, *buttons.toTypedArray())
        st?.next?.let { n ->
            detailSection(box, "What to do", when (n) {
                "shizuku_allow" -> "Tap Allow in Shizuku and choose Allow all the time."
                "shizuku_adb" -> "Shizuku was started with wireless debugging, so it runs as the adb user, which can't " +
                    "change other apps' files. Start Shizuku as root instead (from a root shell or your root manager), " +
                    "or use ThorFixer's root helper."
                "su_denied" -> "Your root manager has a su, but it refused ThorFixer. Allow ThorFixer in it (Magisk, " +
                    "KernelSU or APatch), then tap Check again."
                else -> ""
            }, Glyph.TIP)
        }
        detailSection(box, "How ThorFixer gets root",
            "It uses the first of these that works:\n" +
                "1. su from Magisk, KernelSU, APatch or another root manager (allow ThorFixer when it asks)\n" +
                "2. Shizuku, when Shizuku itself runs as root\n" +
                "3. ThorFixer's root helper: set up once with the Thor's Run Script (as Root), then it starts at every boot\n\n" +
                "Root is used for the RAM fix and the DroidBridge fixes. Without any of these, the RAM fix still works: " +
                "ThorFixer writes a file for you to run with Run Script each time. The DroidDeck game settings don't need root.")
        rootHelperSection(box)
    }

    private fun ramRow(): View {
        ramStatus = support("Checking…")
        ramSwitch = MaterialSwitch(this).apply {
            contentDescription = "RAM fix"
            setOnCheckedChangeListener { _, on ->
                if (quiet) return@setOnCheckedChangeListener
                // Turned back while still waiting for a Run Script file: just stop waiting.
                val p = ramPending
                if (p != null && p.first != on && p.second.startsWith("Waiting")) { ramPending = null; refreshRam(); return@setOnCheckedChangeListener }
                if (on) onRamStart() else onRamStop()
            }
        }
        return listRow("ram", leadIcon(Glyph.MEMORY), "RAM fix", ramStatus, ramSwitch) { select("ram") }
    }

    private fun bootRow(): View {
        ramBoot = MaterialSwitch(this).apply {
            contentDescription = "Start RAM fix at boot"
            setOnCheckedChangeListener { _, on -> if (!quiet && on != (ramBootOn == true)) onRamBoot() }
        }
        return listRow(null, leadIcon(Glyph.ROCKET), "Start RAM fix at boot", support("Starts it again after every reboot"), ramBoot) {
            ramBoot.toggle()
        }
    }

    private fun ramRunning(st: RamFix.Status?): Boolean {
        val age = st?.updated?.let { System.currentTimeMillis() / 1000 - it } ?: return false
        return st.running == true && age < 90
    }

    /** One line for the row: running or not, and how fresh the log copy is. */
    private fun ramLine(st: RamFix.Status): String {
        val age = st.updated?.let { System.currentTimeMillis() / 1000 - it }
        val drops = st.log?.lines()?.count { it.contains(" drop(") } ?: 0
        return when {
            ramRunning(st) -> "Running · log updated ${age}s ago · " + dropsText(drops)
            st.running == true && age != null -> "Not running (last seen ${age / 60} min ago)"
            st.running == false -> "Stopped"
            st.log != null -> "Log found (${dropsText(drops)}), running state unknown"
            else -> "Off"
        }
    }

    private fun dropsText(n: Int) = when (n) { 0 -> "no cache drops yet"; 1 -> "1 cache drop"; else -> "$n cache drops" }

    private fun refreshRam() {
        if (!::ramStatus.isInitialized) return
        thread {
            val st = RamFix.status(this, allowSu = false)
            main.post {
                ramState = st
                ramPending?.let { (want, _) -> if (ramRunning(st) == want) ramPending = null }
                ramStatus.text = ramPending?.second ?: ramLine(st)
                ramBootOn = st.boot
                quiet = true
                ramSwitch.isChecked = ramPending?.first ?: ramRunning(st)
                ramBoot.isChecked = st.boot == true
                quiet = false
                if (selected == "ram") refreshDetail()
            }
        }
    }

    private fun ramDetail(box: LinearLayout) {
        val st = ramState
        val running = ramRunning(st)
        val pending = ramPending
        val line = when {
            pending != null -> pending.second
            running -> ramLine(st!!).removePrefix("Running · ").replaceFirstChar { it.uppercase() }   // the chip says Running
            st?.log == null -> null   // the chip already says Off
            else -> ramLine(st)
        }.let { l -> listOfNotNull(l, if (ramBootOn == true) "Starts at boot." else null).joinToString("\n").ifEmpty { null } }
        val chip = when { pending?.first == true -> "Starting"; pending != null -> "Stopping"; running -> "Running"; else -> "Off" }
        detailTitle(box, "RAM fix", chip, if (running) Tone.GOOD else Tone.NEUTRAL, line)
        detailButtons(
            box,
            when {
                pending != null -> stateButton(Mark.PARTLY, if (pending.first) "RAM fix: starting" else "RAM fix: stopping", if (pending.first) "Tap to start again" else "Tap to stop again",
                    "ram:toggle") { if (pending.first) onRamStart() else onRamStop() }
                running -> stateButton(Mark.ON, "RAM fix: on", "Tap to stop", "ram:toggle") { onRamStop() }
                else -> stateButton(Mark.OFF, "RAM fix: off", "Tap to start", "ram:toggle") { onRamStart() }
            },
            outlined("View log", Glyph.LOG, "ram:log") { showRamLog() },
        )
        detailSection(box, "Recent activity", RamFix.summary(st?.log), Glyph.HISTORY)
        if (st?.upstream == true) detailSection(box, "AynRamScript is installed too",
            "AynRamScript's own copy is also set up on this Thor. Both use the same files, so only one runs at a " +
                "time, and whichever started last decides which apps are watched. ThorFixer keeps any other settings " +
                "you made for AynRamScript (limits and so on).")
        detailSection(
            box, "What it does",
            "On the AYN Thor, DroidDeck can be killed by Android's memory guard (lmkd) on loading screens even with " +
                "RAM free: the GPU asks for memory faster than Android can clear its file cache, and Qualcomm keeps " +
                "2–3 GB of RAM switched off until pressure has already started (DroidDeck issue #3324).\n\n" +
                "This runs that issue's script, AynRamScript 9.0 (MIT licence), as root while ${RamFix.apps(this).joinToString(" or ") { if (it.startsWith("ca.dnamobile")) "DroidBridge" else "DroidDeck" }} is open:\n" +
                "• it drops clean file cache before it piles up (only when it would free something), with limits that " +
                "fit how much RAM the Thor has (8, 12 or 16 GB)\n" +
                "• it switches the parked RAM on as memory the GPU can use (plus mode), and gives it back about 30 s " +
                "after the game closes, or when you stop it, so the power saving can park it again during sleep\n\n" +
                "It changes no settings and writes only its log. It keeps running when this app is closed. A reboot " +
                "stops it and undoes everything, unless Start at boot is on: that adds one line to /data/boot_start.sh, " +
                "which the Thor runs as root at boot. Starting it again replaces a copy that's already running.",
        )
    }

    /** Tells the user to run a file from Downloads with the Thor's Run Script, with a button to Settings. */
    private fun runScriptDialog(title: String, message: String) {
        dialog(Glyph.GEAR, title).setMessage(message)
            .setPositiveButton("Open Settings") { _, _ -> startActivity(Intent(Settings.ACTION_SETTINGS)) }
            .setNegativeButton("Later", null).show()
    }

    /** Off the main thread: writes the root helper's setup to Downloads and shows how to run it; [then] runs once it's up. */
    private fun offerRootSetup(then: () -> Unit) {
        val name = runCatching { RamFix.saveToDownloads(this, RootAgent.SETUP_FILE, RootAgent.setupLines(this)) }
            .getOrElse { say("Couldn't write the setup script to Downloads: ${it.message}"); return }
        pendingRoot = then
        main.post { showRootSetup(name) }
    }

    /** The root helper is set up and answering (only asked when it has been seen before). */
    private fun helperUp() = (prefs.getBoolean("agent_seen", false) || RootCheck.last?.route == RootCheck.Route.HELPER) &&
        RootAgent.alive(this, waitMs = 5000)

    /**
     * Runs a RAM fix action without Run Script when there's a root route: su or Shizuku ([viaSu]), else
     * ThorFixer's root helper ([mode] of its ram job). False when there's neither. Call off the main thread.
     */
    private fun ramWithRoot(want: Boolean?, mode: String, scripts: RamFix.Scripts?, done: String, viaSu: () -> Boolean): Boolean {
        val ok = when {
            RamFix.rootNow() -> viaSu()
            helperUp() -> { scripts?.let { RamFix.stageForHelper(this, it) }; RootAgent.submit(this, "ram", listOf("RM" to mode)); true }
            else -> return false
        }
        if (ok) {
            if (want != null) main.post { ramPending = want to if (want) "Starting…" else "Stopping…"; refreshRam() }
            say(done)
        } else say("RAM fix: root refused or failed.")
        main.postDelayed({ refreshRam() }, 12000)
        main.postDelayed({ refreshRam() }, 35000)
        return true
    }

    /** No root route: after the Run Script file is written, the row says what it's waiting for. */
    private fun ramWaitFor(want: Boolean, file: String) = main.post {
        ramPending = want to "Waiting for you to run $file with Run Script"
        refreshRam()
    }

    private fun onRamStart() {
        thread {
            val scripts = RamFix.scripts(this)
            if (ramWithRoot(true, "start", scripts, "RAM fix: starting. The log shows up within about 15 seconds.") { RamFix.startWithSu(scripts) }) return@thread
            val name = runCatching {
                RamFix.saveToDownloads(this, RamFix.STOP_FILE, RamFix.stopLines)
                RamFix.saveToDownloads(this, RamFix.START_FILE, RamFix.startLines(scripts))
            }.getOrElse { say("Couldn't write the script to Downloads: ${it.message}"); return@thread }
            log("RAM fix: wrote ${RamFix.DOWNLOAD_DIR}/$name")
            ramWaitFor(true, name)
            main.post {
                runScriptDialog("Start it with the Thor's Run Script",
                    "ThorFixer has no root route yet (see Root access), so use the Thor's own root runner:\n\n" +
                        "1. Open Settings > Handheld Settings (Thor Settings) > Run Script (as Root).\n" +
                        "2. Pick ${RamFix.DOWNLOAD_DIR}/$name.\n" +
                        "3. Come back here: the RAM fix row says Running within about 15 seconds. View log shows what it does.\n\n" +
                        "Do this again after every reboot, or turn on Start RAM fix at boot so it starts by itself. " +
                        "Setting up the root helper (Root access) does away with Run Script for this.")
            }
        }
    }

    /** Adds the fix to /data/boot_start.sh (and starts it now), or takes it out again. */
    private fun onRamBoot() {
        val on = ramBootOn != true
        thread {
            val scripts = RamFix.scripts(this)
            if (on && ramWithRoot(true, "boot", scripts, "RAM fix: started, and starts at every boot from now on.") {
                    RamFix.startWithSu(scripts) && RamFix.bootWithSu(true) }) return@thread
            if (!on && ramWithRoot(null, "unboot", null,
                    "RAM fix: no longer starts at boot (it keeps running until it is stopped or the device reboots).") {
                    RamFix.bootWithSu(false) }) return@thread
            val name = runCatching {
                if (on) RamFix.saveToDownloads(this, RamFix.BOOT_ON_FILE, RamFix.startLines(scripts, boot = true))
                else RamFix.saveToDownloads(this, RamFix.BOOT_OFF_FILE, RamFix.bootOffLines)
            }.getOrElse { say("Couldn't write the script to Downloads: ${it.message}"); return@thread }
            log("RAM fix: wrote ${RamFix.DOWNLOAD_DIR}/$name")
            main.post {
                quiet = true; ramBoot.isChecked = ramBootOn == true; quiet = false   // until the script has run
                runScriptDialog(if (on) "Start the RAM fix at every boot" else "Stop starting it at boot",
                    "1. Open Settings > Handheld Settings (Thor Settings) > Run Script (as Root).\n" +
                        "2. Pick ${RamFix.DOWNLOAD_DIR}/$name.\n\n" +
                        if (on) "This starts the fix now and adds one line to ${RamFix.BOOT}, the script the Thor runs as root " +
                            "at boot, so it starts by itself after every reboot. Anything else in that file is kept. " +
                            "The Start at boot switch turns on within about 15 seconds."
                        else "This removes this app's line from ${RamFix.BOOT} and leaves the rest of the file alone. " +
                            "The fix keeps running until you stop it or reboot. The switch updates the next time the fix runs.")
            }
        }
    }

    private fun onRamStop() {
        thread {
            if (ramWithRoot(false, "stop", null, "RAM fix: stopping (within 30 seconds).") { RamFix.stopWithSu() }) return@thread
            val name = runCatching { RamFix.saveToDownloads(this, RamFix.STOP_FILE, RamFix.stopLines) }
                .getOrElse { say("Couldn't write the script to Downloads: ${it.message}"); return@thread }
            ramWaitFor(false, name)
            main.post {
                runScriptDialog("Stop the RAM fix", "In Settings > Handheld Settings > Run Script (as Root), pick " +
                    "${RamFix.DOWNLOAD_DIR}/$name. It stops within 30 seconds." + if (ramBootOn == true) " Start at boot is on, " +
                    "so it starts again after the next reboot; turn off Start RAM fix at boot to change that." else " A reboot also stops it.")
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
        val dlg = dialog(Glyph.LOG, "RAM fix log").setView(scroll)
            .setPositiveButton("Close", null)
            .setNeutralButton("Refresh", null)
            .show()
        dlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener { text.text = "Reading…"; load(); refreshRam() }
        dlg.setOnDismissListener { refreshRam() }
        load()
        refreshRam()
    }

    // ---------- launcher file access fix (root) ----------

    /** DroidBridge as found on this device (its package can differ between builds); the store id until found. */
    private var ownerFound: OwnerFix.Target? = null
    private val ownerTarget get() = ownerFound ?: OwnerFix.DROIDBRIDGE
    private lateinit var ownerStatus: TextView

    private fun ownerRow(): View {
        ownerStatus = support("Checking…")
        return listRow("owner", leadIcon(Glyph.FOLDER_USER), "Fix file access", ownerStatus, chevron()) { select("owner") }
    }

    private fun ownerInstalled(): Boolean {
        ownerFound = OwnerFix.findInstalled(this, OwnerFix.DROIDBRIDGE)
        return ownerFound != null
    }

    private fun ownerLine() = if (!ownerInstalled()) "Not detected (it can still run and checks as root)"
        else OwnerFix.summary(OwnerFix.report(this, ownerTarget))

    private fun refreshOwner() {
        if (!::ownerStatus.isInitialized) return
        ownerStatus.text = ownerLine()
        if (::loaderStatus.isInitialized) loaderStatus.text = loaderLine()
        if (selected == "owner" || selected == "loader") refreshDetail()
    }

    /** For a fix that is run, not switched on: green when its last run succeeded, red when it hasn't run or failed. */
    private fun lastRunButton(name: String, report: String?, tag: String, onClick: () -> Unit) = when {
        report.isNullOrBlank() -> stateButton(Mark.OFF, "$name: not run yet", "Tap to run", tag, onClick = onClick)
        OwnerFix.succeeded(report) -> stateButton(Mark.ON, "$name: done", "Tap to run again", tag, onClick = onClick)
        else -> stateButton(Mark.OFF, "$name: didn't finish", "Tap to try again", tag, onClick = onClick)
    }

    private fun ownerDetail(box: LinearLayout) {
        val installed = ownerInstalled()
        val t = ownerTarget
        val line = ownerLine() + "\nPackage: ${t.pkg}" + if (installed) "" else " (expected; Android didn't list it)"
        detailTitle(box, "${t.name} file access", if (installed) "Installed" else "Not detected", if (installed) Tone.GOOD else Tone.NEUTRAL, line)
        detailButtons(
            box,
            lastRunButton("File access", OwnerFix.report(this, t), "owner:fix") { onOwnerFix() },
            outlined("View result", Glyph.LOG, "owner:result") { showOwnerReport() },
        )
        if (!installed) detailSection(box, "Detection", OwnerFix.diagnose(this, OwnerFix.DROIDBRIDGE), Glyph.SEARCH)
        detailSection(
            box, "What it does",
            "Files you copy into ${t.name}'s folder (Android/data/${t.pkg}) with a PC, a file manager or another app " +
                "keep the copier as their owner. The launcher can read them but not write them, so mods can't save " +
                "their configs: you see \"Permission denied\" in the log, and packs with FerriteCore crash at Bootstrap.\n\n" +
                "This gives every file in that folder back to the launcher, as root:\n" +
                "• owner and group set to the launcher's (chown)\n" +
                "• read/write turned on for it (chmod)\n" +
                "• Android's security labels restored (restorecon)\n\n" +
                "It deletes and moves nothing. Close the launcher first, and run it again whenever you copy more files in.",
        )
    }

    private fun onOwnerFix() {
        val t = ownerTarget
        thread {
            val script = OwnerFix.script(this)
            val args = OwnerFix.args(this, t)
            log("${t.name} file fix: arguments $args")
            val parts = args.split(" ")
            rootJob(
                "${t.name} file fix", "owner",
                listOf("DP" to t.pkg, "DU" to parts.getOrElse(1) { "" }, "ME" to parts.getOrElse(2) { "" }),
                OwnerFix.reportName(t), timeoutMin = 10,
                viaSu = { OwnerFix.runWithSu(script, args) },
            ) { showOwnerReport() }
        }
    }

    // ---------- root jobs: Magisk su, or ThorFixer's root helper (set up once with Run Script) ----------

    /** A job waiting for the root helper's one-time setup; it starts when ThorFixer sees the helper running. */
    @Volatile private var pendingRoot: (() -> Unit)? = null
    @Volatile private var rootBusy = false
    /** A job waiting for Shizuku's permission prompt. */
    @Volatile private var pendingShizuku: (() -> Unit)? = null
    private val shizukuReady = rikka.shizuku.Shizuku.OnBinderReceivedListener {
        thread {
            ShizukuRoot.uid()?.let { log("Shizuku: running as uid $it, ${if (ShizukuRoot.granted()) "allowed" else "not allowed yet"}") }
            if (ShizukuRoot.running() && !ShizukuRoot.granted() && !prefs.getBoolean("shizuku_asked", false)) {
                prefs.edit().putBoolean("shizuku_asked", true).apply()
                main.post { ShizukuRoot.request() }
            }
            refreshRoot()
        }
    }
    private val shizukuResult = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code != ShizukuRoot.REQUEST) return@OnRequestPermissionResultListener
        val job = pendingShizuku.also { pendingShizuku = null }
        if (result == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            log("Shizuku: allowed")
            refreshRam(); refreshRoot(); job?.invoke()
        } else {
            say("Shizuku permission denied. Allow ThorFixer in Shizuku to use it for root.")
        }
    }

    /**
     * Runs a root job and shows its report when it's done. Uses su when Magisk is there; otherwise hands it to
     * the root helper, and if that isn't set up yet, asks for the one-time Run Script setup and continues after it.
     * Call from a background thread.
     */
    private fun rootJob(
        label: String, action: String, args: List<Pair<String, String>>, report: String, timeoutMin: Int,
        viaSu: () -> String?, show: () -> Unit,
    ) {
        if (ShizukuRoot.running() && !ShizukuRoot.granted()) {
            log("$label: asking Shizuku for permission")
            pendingShizuku = { thread { rootJob(label, action, args, report, timeoutMin, viaSu, show) } }
            main.post { ShizukuRoot.request() }
            return
        }
        if (ShizukuRoot.granted() && ShizukuRoot.uid() != 0 && !RamFix.suInstalled()) {
            say("Shizuku is running as the adb user, not root, so it can't do this. Using the root helper instead.")
        }
        if (RamFix.rootNow()) {
            // One root job at a time on every route: two NeoForge runs would share a work folder.
            if (rootBusy) { say("Another root job is still running. Try again when it's done."); return }
            rootBusy = true
            try {
                log("$label: running as root (${if (ShizukuRoot.ready()) "Shizuku" else "su"})…")
                say("$label is running…")
                val out = viaSu()
                say(out?.lines()?.lastOrNull { it.startsWith("RESULT: ") }?.let { "$label: ${it.removePrefix("RESULT: ")}" }
                    ?: "$label: su refused or failed.")
                main.post { refreshOwner(); if (out != null) show() }
            } finally { rootBusy = false }
            return
        }
        if (rootBusy) { say("Another root job is still running. Try again when it's done."); return }
        if (RootAgent.alive(this)) prefs.edit().putBoolean("agent_seen", true).apply()
        else {
            log("$label: the root helper isn't running; asking for its one-time setup")
            offerRootSetup { thread { rootJob(label, action, args, report, timeoutMin, viaSu, show) } }
            return
        }
        rootBusy = true
        try {
            val since = System.currentTimeMillis()
            RootAgent.submit(this, action, args)
            log("$label: handed to the root helper")
            say("$label is running…")
            main.post { refreshOwner() }
            val out = RootAgent.await(this, action, report, since, timeoutMin) { min -> say("$label is still running ($min min)…") }
            if (out == null) {
                say("$label hasn't finished after $timeoutMin minutes. Tap View result later.")
            } else {
                say(out.lines().lastOrNull { it.startsWith("RESULT: ") }?.let { "$label: ${it.removePrefix("RESULT: ")}" } ?: "$label finished.")
                main.post { refreshOwner(); show() }
            }
        } finally { rootBusy = false }
    }

    /** "Root helper" section with a Remove button, once this app has used the helper. */
    private fun rootHelperSection(box: LinearLayout) {
        if (!prefs.getBoolean("agent_seen", false)) return
        detailSection(box, "Root helper",
            "Set up on this Thor: it runs ThorFixer's root jobs and starts at every boot. Remove it if you stop " +
                "using ThorFixer's root fixes.", Glyph.SHIELD)
        detailButtons(box, outlined("Remove root helper", Glyph.TRASH, "agent:remove") {
            thread {
                say("Removing the root helper…")
                if (RootAgent.remove(this)) {
                    prefs.edit().putBoolean("agent_seen", false).apply()
                    say("Root helper removed. It no longer starts at boot.")
                    main.post { refreshDetail() }
                } else say("The root helper didn't answer. If it isn't running, there's nothing to remove.")
            }
        })
    }

    private fun showRootSetup(name: String) {
        dialog(Glyph.SHIELD, "One-time setup")
            .setMessage(
                "ThorFixer found no su or Shizuku root, so it uses a small root helper started by the Thor's own root runner. " +
                    "Set it up once:\n\n" +
                    "1. Open Settings > Handheld Settings (Thor Settings) > Run Script (as Root).\n" +
                    "2. Pick ${RamFix.DOWNLOAD_DIR}/$name.\n" +
                    "3. Come back to ThorFixer. It carries on by itself.\n\n" +
                    "The helper also starts at every boot, so you won't need Run Script again. It only runs ThorFixer's own " +
                    "fixes, from ThorFixer's private folder."
            )
            .setPositiveButton("Open Settings") { _, _ -> startActivity(Intent(Settings.ACTION_SETTINGS)) }
            .setNegativeButton("Cancel") { _, _ -> pendingRoot = null }.show()
    }

    /** After the one-time setup: start the waiting job once the helper answers. */
    private fun resumePendingRoot() {
        val job = pendingRoot ?: return
        thread {
            if (RootAgent.alive(this, waitMs = 8000)) {
                if (pendingRoot === job) { pendingRoot = null; say("Root helper is running. Continuing…"); job() }
            } else {
                say("The root helper isn't running yet. Run ${RamFix.DOWNLOAD_DIR}/${RootAgent.SETUP_FILE} with Run Script.")
            }
        }
    }

    private fun showOwnerReport() {
        val r = OwnerFix.report(this, ownerTarget)
        val text = body(r ?: "No result yet. Tap Fix file access, and if it uses Run Script, run that first.", 11.5f).apply {
            typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(px(24), px(8), px(24), px(8))
        }
        dialog(Glyph.FOLDER_USER, "${ownerTarget.name} file fix")
            .setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton("Close", null).show()
        refreshOwner()
    }

    // ---------- NeoForge repair for DroidBridge (root) ----------

    private lateinit var loaderStatus: TextView
    private val prefs get() = getSharedPreferences(OwnerFix.PREFS, MODE_PRIVATE)
    private var nfVersion: String
        get() = prefs.getString("nf_version", null) ?: OwnerFix.NF_DEFAULT
        set(v) = prefs.edit().putString("nf_version", v).apply()

    private fun loaderRow(): View {
        loaderStatus = support("Checking…")
        return listRow("loader", leadIcon(Glyph.CUBE), "Repair NeoForge install", loaderStatus, chevron()) { select("loader") }
    }

    private fun loaderLine() = OwnerFix.summary(OwnerFix.readReport(this, OwnerFix.nfReportName(ownerTarget)))

    private fun loaderDetail(box: LinearLayout) {
        val installed = ownerInstalled()
        val t = ownerTarget
        detailTitle(box, "Repair NeoForge install", if (installed) "Installed" else "Not detected",
            if (installed) Tone.GOOD else Tone.NEUTRAL, loaderLine() + "\nNeoForge $nfVersion · ${t.pkg}")
        detailButtons(
            box,
            lastRunButton("NeoForge repair", OwnerFix.readReport(this, OwnerFix.nfReportName(t)), "loader:run") { askNeoForgeVersion() },
            outlined("View result", Glyph.LOG, "loader:result") { showLoaderReport() },
        )
        detailSection(
            box, "What it does",
            "NeoForge's installer has to build some files on the device itself: the patched Minecraft client jars " +
                "(libraries/net/minecraft/client/<version>) and NeoForge's client jar. When ${t.name}'s own install or " +
                "\"update loader\" fails, those never appear. Every mod then reports minecraft and neoforge as [MISSING], and " +
                "the game stops at the loading screen with \"No value present\".\n\n" +
                "This does that install properly, as root:\n" +
                "• downloads the official NeoForge installer from maven.neoforged.net, and the same Android build of Java 21 " +
                "${t.name} uses (both checked against their SHA-256, about 36 MB, deleted again once the repair succeeds)\n" +
                "• runs the installer with that Java, straight into ${t.name}'s .minecraft folder, outside the app's restrictions\n" +
                "• removes the desktop-launcher leftovers it adds, then gives ${t.name} ownership of everything\n\n" +
                "Use the NeoForge version your instance uses. Close ${t.name} first. It downloads a few files and can take " +
                "several minutes; ThorFixer shows the result when it's done.",
        )
    }

    private fun askNeoForgeVersion() {
        val input = EditText(this).apply {
            setText(nfVersion); setSingleLine(); inputType = android.text.InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        val wrap = FrameLayout(this).apply { setPadding(px(24), px(8), px(24), 0); addView(input) }
        dialog(Glyph.CUBE, "NeoForge version")
            .setMessage("The NeoForge version of your ${ownerTarget.name} instance, for example ${OwnerFix.NF_DEFAULT}.")
            .setView(wrap)
            .setPositiveButton("Repair") { _, _ ->
                val v = input.text.toString().trim()
                if (!OwnerFix.validVersion(v)) say("\"$v\" isn't a NeoForge version like ${OwnerFix.NF_DEFAULT}.")
                else { nfVersion = v; onNeoForgeRepair(v) }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun onNeoForgeRepair(v: String) {
        ownerInstalled()
        val t = ownerTarget
        thread {
            val files = OwnerFix.prepare(this, v) { say(it) }.getOrElse { say(it.message ?: "Download failed: $it"); return@thread }
            log("NeoForge repair: ${files.installer} and ${files.jre} are ready")
            log("NeoForge repair: ${OwnerFix.copyNoTag(this, t)}")
            val owner = OwnerFix.script(this)
            val repair = OwnerFix.nfScript(this)
            val args = OwnerFix.nfArgs(this, v, t, files)
            log("NeoForge repair: arguments ${args.joinToString(" ")}")
            rootJob(
                "NeoForge repair", "neoforge",
                listOf("NV", "DP", "DU", "ME", "IJ", "JA").zip(args),
                OwnerFix.nfReportName(t), timeoutMin = 40,
                viaSu = { OwnerFix.runRepairWithSu(owner, repair, args) },
            ) { OwnerFix.cleanupIfDone(this, t); showLoaderReport() }
        }
    }

    private fun showLoaderReport() {
        val r = OwnerFix.readReport(this, OwnerFix.nfReportName(ownerTarget))
        val text = body(r ?: "No result yet. Tap Repair NeoForge, and if it uses Run Script, run that first.", 11.5f).apply {
            typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(px(24), px(8), px(24), px(8))
        }
        dialog(Glyph.CUBE, "NeoForge repair")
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

    /** Updates each game's row from this app's records and the install scan, and the details if a game is shown. */
    private fun refreshButtons() {
        for (r in rows) {
            val scanned = installs.containsKey(r.game.id)
            val installed = installs[r.game.id] != null
            // Only what's been done (or needs an update); "not applied" for every pack was noise.
            val states = r.game.packs.filter { it.manual == null && isApplied(r.game, it) }.map { pack ->
                val label = if (pack.kind == Pack.SETTINGS) "Settings" else pack.short.replaceFirstChar { it.uppercase() }
                "$label " + when { missed(r.game, pack) -> "partly applied"; isOutdated(r.game, pack) -> "update available"; else -> "applied" }
            }
            val install = when {
                dd == null -> "Needs DroidDeck"
                !scanned -> "Not checked yet"
                installed -> "Installed"
                else -> "Not installed"
            }
            val needs = if (installed && buildFix[r.game.id]?.first == DroidDeckBuild.Fix.MISSING) listOf("needs a newer DroidDeck") else emptyList()
            r.status.text = (listOf(install) + needs + states).joinToString(" · ")
        }
        if (games.any { it.id == selected }) refreshDetail()
    }

    /** Whether [pack] is in place: applied in full, in part, an older version of it, or not at all. */
    private fun packMark(g: Game, pack: Pack): Mark = when {
        !isApplied(g, pack) -> Mark.OFF
        missed(g, pack) || isOutdated(g, pack) -> Mark.PARTLY
        else -> Mark.ON
    }

    private fun packButton(g: Game, pack: Pack): MaterialButton {
        val name = pack.short.replaceFirstChar { it.uppercase() }
        val tag = "pack:${pack.kind}"
        if (pack.manual != null) return outlined("$name: how-to", Glyph.INFO, tag) { onPack(g, pack) }.apply { isEnabled = packEnabled(g, pack) }
        val mark = packMark(g, pack)
        val enabled = packEnabled(g, pack)
        val (state, hint) = when {
            mark == Mark.OFF -> "not applied" to "Tap to apply"
            mark == Mark.ON -> "applied" to "Tap to revert"
            missed(g, pack) -> "partly applied" to "Tap to try again"
            else -> "update available" to "Tap to update"
        }
        val why = when {
            enabled -> hint
            working -> "Working…"
            !installs.containsKey(g.id) -> if (dd == null) "Needs DroidDeck" else "Choose DroidDeck's folder first"
            else -> "Game not installed"
        }
        return stateButton(mark, "$name: $state", why, tag, enabled) { onPack(g, pack) }
    }

    /**
     * Applying needs the game's install folder in DroidDeck. Reverting stays possible after an uninstall so
     * changes can always be undone, and a how-to only shows text.
     */
    private fun packEnabled(g: Game, pack: Pack): Boolean {
        val scanned = installs.containsKey(g.id)
        return !working && (pack.manual != null || installs[g.id] != null || (scanned && isApplied(g, pack)))
    }

    /**
     * True when the applied version of [p] differs from the one bundled now (or predates fingerprints),
     * so the button offers to update it.
     */
    private fun isOutdated(g: Game, p: Pack) = record(g, p)?.optString("fingerprint") != p.fingerprint()

    /** True when the last apply couldn't do every step. */
    private fun missed(g: Game, p: Pack) = (record(g, p)?.optJSONArray(Applier.MISSED)?.length() ?: 0) > 0

    private fun recordFile(g: Game, p: Pack) =
        File(filesDir, "applied/" + if (p.kind == Pack.SETTINGS) "${g.id}.json" else "${g.id}.${p.kind}.json")

    private fun record(g: Game, p: Pack) = runCatching { org.json.JSONObject(recordFile(g, p).readText()) }.getOrNull()

    /** Icon for a pack's section. */
    private fun glyphFor(p: Pack): Glyph = when (p.kind) {
        Pack.UI -> Glyph.TEXT_SIZE
        "controller" -> Glyph.GAMEPAD
        "audio" -> Glyph.AUDIO
        "loading" -> Glyph.WAIT
        "cores" -> Glyph.LIGHTNING
        else -> Glyph.TUNE
    }

    /** Leading icon at the button's start edge, text lined up beside it; tinted like the button's text (so it greys out with it). */
    private fun MaterialButton.withIcon(g: Glyph) {
        icon = g.drawable(this@MainActivity, px(ICON))
        iconGravity = MaterialButton.ICON_GRAVITY_START
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        textAlignment = View.TEXT_ALIGNMENT_GRAVITY
        iconSize = px(ICON)
        iconPadding = px(ICON_GAP)
        setPaddingRelative(px(EDGE), paddingTop, px(EDGE), paddingBottom)
        iconTint = textColors
        // Every button with an icon is the same height, whether it has one line of text or two.
        minHeight = px(BUTTON); cornerRadius = px(20)
    }

    private fun isApplied(g: Game, p: Pack) = recordFile(g, p).isFile

    private fun busy(b: Boolean) = main.post { working = b; refreshButtons() }

    private val accessPrefs get() = getSharedPreferences("access", MODE_PRIVATE)

    private fun hasPersistedGrant(uri: Uri) =
        contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }

    /** Reconnects with a remembered grant, or explains and opens the picker on DroidDeck's folder. */
    private fun requestAccess() {
        val d = DroidDeck.detect(this).firstOrNull()
        if (d == null) {
            // Nothing to do here but install it, so no banner: one line under the title says it.
            status("DroidDeck isn't installed · needed for the game settings")
            ddButtons.forEach { it.visibility = View.GONE }
            setBanner(null)
            return
        }
        dd = d
        checkBuild()
        ddButtons.forEach { it.visibility = View.VISIBLE }
        val saved = accessPrefs.getString("tree:${d.pkg}", null)?.let(Uri::parse)
        if (saved != null && hasPersistedGrant(saved)) {
            connect(d, saved); return
        }
        status(null)   // the banner says it, with its button
        setBanner("Connect DroidDeck's folder to check installs and change game settings. No root needed.")
    }

    /** Explains the folder grant, then opens the picker on DroidDeck's folder. */
    private fun explainAndPick(d: DroidDeck) {
        dialog(Glyph.FOLDER, "Choose DroidDeck's folder")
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
            dialog(Glyph.FOLDER, "Grant a Steam library folder")
                .setMessage("DroidDeck has a Steam library at:\n\n$lib\n\nIn the picker, open that folder, then tap \"Use this folder\" and \"Allow\".")
                .setPositiveButton("Open picker") { _, _ ->
                    pickFolder.launch(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", docId))
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else if (!connected) {
            explainAndPick(d)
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
            else -> dialog(Glyph.WARN, "That's not DroidDeck's folder")
                .setMessage("Pick the folder called \"DroidDeck\" (from the picker's ☰ menu) itself, not a folder inside it or somewhere else.")
                .setPositiveButton("Try again") { _, _ -> pickFolder.launch(d.providerRoot) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** Sets up storage from the saved grants, then checks which games are installed. */
    private fun connect(d0: DroidDeck, tree: Uri) {
        status("Connecting to DroidDeck's folder…")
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
                    status(null)
                    setBanner("Access was granted, but DroidDeck's files folder can't be read. Choose the folder called \"DroidDeck\" itself.")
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
                setBanner(null)
                status("DroidDeck ${d.versionName ?: ""} · folder access · checking installs…")
            }
            scanInstalls(d)
            main.post {
                val n = installs.values.count { it != null }
                status("DroidDeck ${d.versionName ?: ""} · folder access · $n of ${games.size} games found")
                setBanner(
                    missingLibraries.firstOrNull()?.let { "DroidDeck also has a Steam library at $it. Grant that folder so games there are found too." },
                    "Grant folder",
                )
                games.firstOrNull { it.id == selected }?.let { loadState(it) }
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
        artBitmaps[r.game.steamAppId] = bmp
        r.art.setImageBitmap(bmp); r.art.visibility = View.VISIBLE
        if (selected == r.game.id) refreshDetail()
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
            MaterialAlertDialogBuilder(this).setMessage("Choose DroidDeck's folder first (the folder button at the top), so the app can reach DroidDeck's settings.")
                .setPositiveButton("OK", null).show()
            return null
        }
        return d
    }

    // ---------- actions ----------

    private fun onPack(g: Game, pack: Pack) {
        if (pack.manual != null) {
            dialog(Glyph.INFO, "${g.name}: ${pack.name}").setMessage(pack.manual)
                .setPositiveButton("OK", null).show()
            return
        }
        val d = requireReady() ?: return
        if (packMark(g, pack) == Mark.PARTLY) {
            val retry = missed(g, pack)
            // A newer profile is bundled: re-applying reverts the old one first, then applies the new one.
            dialog(Glyph.REFRESH, if (retry) "Try ${pack.short} again for ${g.name}?" else "Update ${pack.short} for ${g.name}?")
                .setMessage((if (retry) "Not everything could be applied last time. If the game has never been started, start it once and quit " +
                    "first, so it creates its settings files. The log says what was missing." else
                    "This version of the app has a newer ${pack.name.lowercase()} profile. Updating puts back what the " +
                    "old one changed, then applies the new one.") + "\n\n" + describe(pack) + "\n\n$CLOSE_FIRST")
                .setPositiveButton(if (retry) "Try again" else "Update") { _, _ -> run(d, g, pack) { it.apply(g, pack) } }
                .setNegativeButton("Revert instead") { _, _ -> run(d, g) { it.revert(g, pack) } }
                .setNeutralButton("Force stop DroidDeck") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${d.pkg}")))
                }
                .show()
        } else if (isApplied(g, pack)) confirm(
            "Revert ${pack.short} for ${g.name}?",
            "Puts back exactly what this app changed for ${pack.name}.\n\n$CLOSE_FIRST",
            "Revert", d,
        ) { run(d, g) { it.revert(g, pack) } }
        else confirm(
            if (pack.kind == Pack.SETTINGS) "Apply the best settings for ${g.name}?" else "${pack.name} for ${g.name}?",
            describe(pack) + "\n\n$CLOSE_FIRST\n\nYour files are backed up, and tapping again reverts everything.",
            "Apply", d,
        ) { run(d, g, pack) { it.apply(g, pack) } }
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
        dialog(Glyph.TUNE, title).setMessage(msg)
            .setPositiveButton(ok) { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            // Without root this app can't close DroidDeck itself; Android's App info page can.
            .setNeutralButton("Force stop DroidDeck") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${d.pkg}")))
            }
            .show()
    }

    private companion object {
        /** One icon layout for rows, headings and buttons, in dp: start edge, icon size, gap to the text. */
        const val EDGE = 16
        const val ICON = 24
        const val ICON_GAP = 16
        const val BUTTON = 72
        const val CLOSE_FIRST = "Close DroidDeck first: if a Steam session is running, Steam rewrites its config when it " +
            "exits and can undo the change. Tap Force stop DroidDeck to open its App info page, tap Force stop, " +
            "then come back here."
    }

    private fun run(d: DroidDeck, g: Game, pack: Pack? = null, action: (Applier) -> Unit) {
        logText.text = ""
        busy(true)
        thread {
            var failed = false
            try {
                action(applier(d))
            } catch (e: Exception) {
                failed = true
                log("ERROR: ${e.message}")
            } finally {
                busy(false)
                say(when {
                    failed -> "${g.name}: something went wrong. Open the log for details."
                    pack != null && missed(g, pack) -> "${g.name}: only partly applied. The log says what was missing."
                    else -> "${g.name}: done"
                })
                main.post { refreshButtons(); loadState(g) }
            }
        }
    }

    private fun openDroidDeck() {
        val pkg = dd?.pkg ?: DroidDeck.PACKAGES.first()
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) log("Could not open $pkg") else startActivity(intent)
    }
}
